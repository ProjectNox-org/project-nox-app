package eu.kanade.tachiyomi.data.telegram

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import tachiyomi.domain.telegram.TelegramPreferences
import java.util.Locale

@Serializable
data class TelegramWorkDestination(
    val mangaId: Long = 0L,
    val mangaTitle: String = "",
    val chatId: String = "",
    val topicId: Long? = null,
    val topicTitle: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
)

@Serializable
data class TelegramKnownTopic(
    val chatId: String,
    val topicId: Long,
    val title: String,
    val lastUsedEpochMs: Long = System.currentTimeMillis(),
    val isClosed: Boolean = false,
)

data class ResolvedTelegramDestination(
    val chatId: Long,
    val topicId: Long?,
    val topicTitle: String?,
    val isWorkOverride: Boolean,
)

@kotlinx.serialization.Serializable
data class ParsedTelegramTopicLink(
    val chatIdHint: String?,
    val topicId: Long,
)

enum class TelegramTopicOrganizeMode {
    MANUAL,
    AUTO_BY_WORK,
    AUTO_BY_MEDIA,
    ;

    companion object {
        fun fromPref(raw: String): TelegramTopicOrganizeMode =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: MANUAL
    }
}

enum class TelegramTranslationUploadMode {
    TRANSLATED_WHEN_AUTO,
    ORIGINAL,
    TRANSLATED,
    BOTH,
    ;

    companion object {
        fun fromPref(raw: String): TelegramTranslationUploadMode =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: TRANSLATED_WHEN_AUTO
    }
}

/**
 * Stores and resolves per-work Telegram Cloud destinations (`chatId` + optional `topicId` / forum thread),
 * parses `t.me` topic URLs, caches known topics, and offers Bot API forum topic creation.
 *
 * Hierarchy: work override (matched by `mangaId > 0` or normalized `mangaTitle`) -> global `preferences.chatId`.
 * Note: Uploads targeted at a specific `topicId` fail strictly on error without falling back silently
 * to the main group or another topic.
 */
object TelegramCloudDestination {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun normTitle(title: String): String {
        val decomposed = java.text.Normalizer.normalize(title.trim(), java.text.Normalizer.Form.NFD)
        val noDiacritics = decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noDiacritics
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{Alnum}\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun loadWorkDestinations(preferences: TelegramPreferences): List<TelegramWorkDestination> {
        val raw = preferences.cloudWorkDestinationsJson.get().trim()
        if (raw.isBlank() || raw == "[]") return emptyList()
        return runCatching { json.decodeFromString<List<TelegramWorkDestination>>(raw) }
            .getOrDefault(emptyList())
    }

    fun saveWorkDestinations(preferences: TelegramPreferences, items: List<TelegramWorkDestination>) {
        preferences.cloudWorkDestinationsJson.set(json.encodeToString(items))
    }

    fun upsertWorkDestination(
        preferences: TelegramPreferences,
        destination: TelegramWorkDestination,
    ): List<TelegramWorkDestination> {
        val current = loadWorkDestinations(preferences).toMutableList()
        val norm = normTitle(destination.mangaTitle)
        current.removeAll {
            (destination.mangaId > 0L && it.mangaId == destination.mangaId) ||
                (norm.isNotEmpty() && normTitle(it.mangaTitle) == norm)
        }
        val clean = destination.copy(
            chatId = destination.chatId.trim(),
            topicTitle = destination.topicTitle?.trim()?.takeIf { it.isNotEmpty() },
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        current.add(clean)
        saveWorkDestinations(preferences, current)
        val effectiveChat = clean.chatId.ifBlank { preferences.chatId.get().trim() }
        val tid = clean.topicId
        if (effectiveChat.isNotBlank() && tid != null && tid > 0L) {
            recordKnownTopic(
                preferences = preferences,
                chatId = effectiveChat,
                topicId = tid,
                title = clean.topicTitle ?: "Tópico #$tid",
            )
        }
        return current
    }

    fun clearWorkDestination(
        preferences: TelegramPreferences,
        mangaId: Long = 0L,
        mangaTitle: String = "",
    ): List<TelegramWorkDestination> {
        val norm = normTitle(mangaTitle)
        val updated = loadWorkDestinations(preferences).filterNot {
            (mangaId > 0L && it.mangaId == mangaId) ||
                (norm.isNotEmpty() && normTitle(it.mangaTitle) == norm)
        }
        saveWorkDestinations(preferences, updated)
        return updated
    }

    fun findWorkDestination(
        preferences: TelegramPreferences,
        mangaId: Long = 0L,
        mangaTitle: String = "",
    ): TelegramWorkDestination? {
        val all = loadWorkDestinations(preferences)
        if (mangaId > 0L) {
            all.firstOrNull { it.mangaId == mangaId }?.let { return it }
        }
        val norm = normTitle(mangaTitle)
        if (norm.isNotEmpty()) {
            all.firstOrNull { normTitle(it.mangaTitle) == norm }?.let { return it }
        }
        return null
    }

    fun resolveDestination(
        preferences: TelegramPreferences,
        mangaId: Long = 0L,
        mangaTitle: String = "",
    ): ResolvedTelegramDestination? {
        val override = findWorkDestination(preferences, mangaId, mangaTitle)
        val globalChat = preferences.chatId.get().trim()
        val chosenChatStr = override?.chatId?.trim()?.takeIf { it.isNotEmpty() } ?: globalChat
        val chatId = chosenChatStr.toLongOrNull()?.takeIf { it != 0L } ?: return null
        val topicId = override?.topicId?.takeIf { it > 0L }
        return ResolvedTelegramDestination(
            chatId = chatId,
            topicId = topicId,
            topicTitle = override?.topicTitle,
            isWorkOverride = override != null && (override.chatId.isNotBlank() || topicId != null),
        )
    }

    /**
     * Parses `t.me` forum topic links:
     * - Private supergroup: `https://t.me/c/1234567890/42` -> `chatId = -1001234567890`, `topicId = 42`
     * - Public group: `https://t.me/groupname/42` -> `chatIdHint = "@groupname"`, `topicId = 42`
     * - Plain numeric topic id: `"42"` -> `chatIdHint = null`, `topicId = 42`
     */
    fun parseTopicInput(raw: String): ParsedTelegramTopicLink? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        clean.toLongOrNull()?.takeIf { it > 0L }?.let { id ->
            return ParsedTelegramTopicLink(chatIdHint = null, topicId = id)
        }
        val privateMatch = Regex("""(?:https?://)?t\.me/c/(\d+)/(\d+)""", RegexOption.IGNORE_CASE).find(clean)
        if (privateMatch != null) {
            val internalId = privateMatch.groupValues[1]
            val topicId = privateMatch.groupValues[2].toLongOrNull()?.takeIf { it > 0L } ?: return null
            return ParsedTelegramTopicLink(chatIdHint = "-100$internalId", topicId = topicId)
        }
        val publicMatch = Regex("""(?:https?://)?t\.me/([A-Za-z0-9_]+)/(\d+)""", RegexOption.IGNORE_CASE).find(clean)
        if (publicMatch != null) {
            val username = publicMatch.groupValues[1]
            // Never misparse partial private supergroup prefix `t.me/c/6...` while the user is typing `t.me/c/<chat>/<topic>`.
            if (username.equals("c", ignoreCase = true)) return null
            val topicId = publicMatch.groupValues[2].toLongOrNull()?.takeIf { it > 0L } ?: return null
            return ParsedTelegramTopicLink(chatIdHint = "@$username", topicId = topicId)
        }
        return null
    }

    sealed interface TopicTitleMatchResult {
        data class Matched(val topic: TelegramKnownTopic) : TopicTitleMatchResult
        data object NotFound : TopicTitleMatchResult
        data class Ambiguous(val candidates: List<TelegramKnownTopic>) : TopicTitleMatchResult
    }

    fun loadKnownTopics(preferences: TelegramPreferences): List<TelegramKnownTopic> {
        val raw = preferences.cloudKnownTopicsJson.get().trim()
        if (raw.isBlank() || raw == "[]") return emptyList()
        return runCatching { json.decodeFromString<List<TelegramKnownTopic>>(raw) }
            .getOrDefault(emptyList())
            .sortedByDescending { it.lastUsedEpochMs }
    }

    fun loadKnownTopicsForChat(preferences: TelegramPreferences, chatId: String): List<TelegramKnownTopic> {
        val cleanChat = chatId.trim()
        if (cleanChat.isEmpty()) return emptyList()
        return loadKnownTopics(preferences).filter { it.chatId.trim() == cleanChat }
    }

    fun isTopicClosed(
        preferences: TelegramPreferences,
        chatId: String,
        topicId: Long?,
    ): Boolean {
        if (topicId == null || topicId <= 0L) return false
        return loadKnownTopicsForChat(preferences, chatId)
            .firstOrNull { it.topicId == topicId }
            ?.isClosed == true
    }

    fun recordKnownTopic(
        preferences: TelegramPreferences,
        chatId: String,
        topicId: Long,
        title: String,
        isClosed: Boolean? = null,
    ) {
        val cleanChat = chatId.trim()
        if (cleanChat.isBlank() || topicId <= 0L) return
        val existing = loadKnownTopics(preferences).toMutableList()
        val prev = existing.firstOrNull { it.chatId.trim() == cleanChat && it.topicId == topicId }
        val resolvedTitle = title.trim().ifBlank {
            prev?.title?.takeIf { it.isNotBlank() } ?: "Tópico #$topicId"
        }
        val resolvedClosed = isClosed ?: prev?.isClosed ?: false
        existing.removeAll { it.chatId.trim() == cleanChat && it.topicId == topicId }
        existing.add(
            0,
            TelegramKnownTopic(
                chatId = cleanChat,
                topicId = topicId,
                title = resolvedTitle,
                lastUsedEpochMs = System.currentTimeMillis(),
                isClosed = resolvedClosed,
            ),
        )
        // Preserve up to 256 topics per chat so multi-group forums do not evict each other.
        val perChatCounts = HashMap<String, Int>()
        val bounded = existing.filter { entry ->
            val count = perChatCounts[entry.chatId] ?: 0
            if (count >= 256) false
            else {
                perChatCounts[entry.chatId] = count + 1
                true
            }
        }
        preferences.cloudKnownTopicsJson.set(json.encodeToString(bounded))

        // Sync renamed topic label across persisted per-work associations while preserving topicId identity.
        if (!resolvedTitle.startsWith("Tópico #")) {
            val works = loadWorkDestinations(preferences)
            var changed = false
            val updatedWorks = works.map { dest ->
                val effChat = dest.chatId.trim().ifBlank { preferences.chatId.get().trim() }
                if (effChat == cleanChat && dest.topicId == topicId && dest.topicTitle != resolvedTitle) {
                    changed = true
                    dest.copy(topicTitle = resolvedTitle)
                } else {
                    dest
                }
            }
            if (changed) {
                saveWorkDestinations(preferences, updatedWorks)
            }
        }
    }

    /**
     * Authoritatively reconciles all known topics for [chatId] from a complete TDLib
     * `GetForumTopics` listing: updates titles/closed status by numeric `topicId`, removes
     * deleted/stale topics from [chatId], and updates renamed topic titles in work bindings
     * without ever silently falling back or deleting user work associations.
     */
    fun reconcileKnownTopicsFromTdlib(
        preferences: TelegramPreferences,
        chatId: String,
        authoritativeTopics: List<TelegramKnownTopic>,
    ) {
        val cleanChat = chatId.trim()
        if (cleanChat.isBlank()) return
        val now = System.currentTimeMillis()
        val otherChats = loadKnownTopics(preferences).filterNot { it.chatId.trim() == cleanChat }
        val deduped = LinkedHashMap<Long, TelegramKnownTopic>(authoritativeTopics.size)
        for (item in authoritativeTopics) {
            if (item.topicId <= 0L) continue
            val cleanTitle = item.title.trim().ifBlank {
                if (item.topicId == 1L) "General" else "Tópico #${item.topicId}"
            }
            deduped[item.topicId] = TelegramKnownTopic(
                chatId = cleanChat,
                topicId = item.topicId,
                title = cleanTitle,
                lastUsedEpochMs = now,
                isClosed = item.isClosed,
            )
        }
        val merged = (deduped.values.toList() + otherChats)
        preferences.cloudKnownTopicsJson.set(json.encodeToString(merged))

        val works = loadWorkDestinations(preferences)
        var changed = false
        val updatedWorks = works.map { dest ->
            val effChat = dest.chatId.trim().ifBlank { preferences.chatId.get().trim() }
            if (effChat == cleanChat && dest.topicId != null) {
                val auth = deduped[dest.topicId]
                if (auth != null && !auth.title.startsWith("Tópico #") && dest.topicTitle != auth.title) {
                    changed = true
                    dest.copy(topicTitle = auth.title)
                } else {
                    dest
                }
            } else {
                dest
            }
        }
        if (changed) {
            saveWorkDestinations(preferences, updatedWorks)
        }
    }

    fun mediaTopicName(
        isNovel: Boolean,
        isAnime: Boolean = false,
        isTranslated: Boolean = false,
    ): String = when {
        isNovel -> if (isTranslated) "Novels Traduzidas" else "Novels"
        isAnime -> "Animes"
        isTranslated -> "Mangás Traduzidos"
        else -> "Mangás"
    }

    fun findUniqueTopicByNormalizedTitle(
        preferences: TelegramPreferences,
        chatId: String,
        title: String,
    ): TopicTitleMatchResult {
        val normTarget = normTitle(title)
        if (normTarget.isEmpty()) return TopicTitleMatchResult.NotFound
        val cleanChat = chatId.trim()
        val matches = loadKnownTopics(preferences).filter { topic ->
            topic.topicId > 1L &&
                (cleanChat.isEmpty() || topic.chatId.trim() == cleanChat) &&
                normTitle(topic.title) == normTarget
        }
        return when (matches.size) {
            0 -> TopicTitleMatchResult.NotFound
            1 -> TopicTitleMatchResult.Matched(matches.first())
            else -> TopicTitleMatchResult.Ambiguous(matches)
        }
    }

    fun findTopicByNormalizedTitle(
        preferences: TelegramPreferences,
        chatId: String,
        title: String,
    ): TelegramKnownTopic? =
        (findUniqueTopicByNormalizedTitle(preferences, chatId, title) as? TopicTitleMatchResult.Matched)?.topic

    /**
     * Extracts forum topics visible in a Bot API `getUpdates` JSON response (`message`,
     * `edited_message`, `channel_post` bearing `message_thread_id`, `forum_topic_created`,
     * or `forum_topic_edited`), deduplicating by `(chatId, topicId)` and persisting when
     * [preferences] is supplied.
     */
    fun discoverTopicsFromUpdatesJson(
        chatIdFilter: Long?,
        updatesJson: String,
        preferences: TelegramPreferences? = null,
    ): List<TelegramKnownTopic> {
        val root = runCatching { JSONObject(updatesJson) }.getOrNull() ?: return emptyList()
        if (!root.optBoolean("ok", true)) return emptyList()
        val results = root.optJSONArray("result") ?: return emptyList()
        val discovered = LinkedHashMap<Pair<String, Long>, TelegramKnownTopic>()

        fun inspectMessage(msgObj: JSONObject?) {
            if (msgObj == null) return
            val chatObj = msgObj.optJSONObject("chat") ?: return
            val msgChatId = chatObj.optLong("id", 0L)
            if (msgChatId == 0L) return
            if (chatIdFilter != null && msgChatId != chatIdFilter) return
            val threadId = msgObj.optLong("message_thread_id", 0L)
            if (threadId <= 0L) return

            val createdTitle = msgObj.optJSONObject("forum_topic_created")?.optString("name").orEmpty().trim()
            val replyCreatedTitle = msgObj.optJSONObject("reply_to_message")
                ?.optJSONObject("forum_topic_created")
                ?.optString("name")
                .orEmpty()
                .trim()
            val editedTitle = msgObj.optJSONObject("forum_topic_edited")?.optString("name").orEmpty().trim()
            val rawTitle = listOf(editedTitle, createdTitle, replyCreatedTitle).firstOrNull { it.isNotBlank() }.orEmpty()
            val chatStr = msgChatId.toString()
            val key = chatStr to threadId
            val existing = discovered[key]
            val resolvedClosed = when {
                msgObj.has("forum_topic_closed") -> true
                msgObj.has("forum_topic_reopened") -> false
                else -> existing?.isClosed ?: false
            }
            val resolvedTitle = when {
                rawTitle.isNotBlank() -> rawTitle
                existing != null && !existing.title.startsWith("Tópico #") -> existing.title
                else -> "Tópico #$threadId"
            }
            discovered[key] = TelegramKnownTopic(
                chatId = chatStr,
                topicId = threadId,
                title = resolvedTitle,
                isClosed = resolvedClosed,
            )
        }

        for (i in 0 until results.length()) {
            val upd = results.optJSONObject(i) ?: continue
            inspectMessage(upd.optJSONObject("message"))
            inspectMessage(upd.optJSONObject("edited_message"))
            inspectMessage(upd.optJSONObject("channel_post"))
        }

        val list = discovered.values.toList()
        if (preferences != null) {
            list.forEach { topic ->
                val existing = loadKnownTopics(preferences).firstOrNull {
                    it.chatId == topic.chatId && it.topicId == topic.topicId
                }
                val titleToSave = if (topic.title.startsWith("Tópico #") && existing != null && !existing.title.startsWith("Tópico #")) {
                    existing.title
                } else {
                    topic.title
                }
                recordKnownTopic(
                    preferences = preferences,
                    chatId = topic.chatId,
                    topicId = topic.topicId,
                    title = titleToSave,
                    isClosed = topic.isClosed,
                )
            }
        }
        return list
    }

    /**
     * Calls official Bot API `createForumTopic` to create a named thread in a forum supergroup
     * and persists it in known topics. Returns `(topicId, topicName)` or failure with reason.
     */
    suspend fun createForumTopicViaBotApi(
        client: OkHttpClient,
        botToken: String,
        chatId: Long,
        name: String,
        preferences: TelegramPreferences? = null,
        baseUrl: String = "https://api.telegram.org",
    ): Result<TelegramKnownTopic> = withContext(Dispatchers.IO) {
        val cleanToken = botToken.trim()
        val cleanName = name.trim().take(128)
        if (cleanToken.isBlank() || chatId == 0L || cleanName.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Token, chatId e nome do tópico são obrigatórios."))
        }
        runCatching {
            val body = FormBody.Builder()
                .add("chat_id", chatId.toString())
                .add("name", cleanName)
                .build()
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/bot$cleanToken/createForumTopic")
                .post(body)
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body.string()
                val jsonObj = JSONObject(raw)
                if (!resp.isSuccessful || !jsonObj.optBoolean("ok", false)) {
                    val desc = jsonObj.optString("description").ifBlank { "HTTP ${resp.code}" }
                    error("Falha ao criar tópico no fórum: $desc")
                }
                val res = jsonObj.getJSONObject("result")
                val threadId = res.getLong("message_thread_id")
                val topicName = res.optString("name", cleanName)
                val topic = TelegramKnownTopic(
                    chatId = chatId.toString(),
                    topicId = threadId,
                    title = topicName,
                )
                if (preferences != null) {
                    recordKnownTopic(preferences, chatId.toString(), threadId, topicName)
                }
                topic
            }
        }
    }
}
