package eu.kanade.tachiyomi.data.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets

const val NOX_SYNC_PROTOCOL_VERSION = 1
const val NOX_SYNC_SERVICE_TYPE = "_projectnox._tcp."
const val MAX_NOX_SYNC_FRAME_BYTES = 16 * 1024 * 1024

@Serializable
data class PairingCode(
    val code: String,
    @SerialName("created_at_ms") val createdAtMs: Long,
    @SerialName("expires_at_ms") val expiresAtMs: Long,
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
}

@Serializable
data class QrPairingPayload(
    val version: Int = NOX_SYNC_PROTOCOL_VERSION,
    @SerialName("device_id") val deviceId: String,
    @SerialName("display_name") val displayName: String,
    val host: String,
    val port: Int,
    val code: String,
    @SerialName("expires_at_ms") val expiresAtMs: Long,
) {
    fun toUri(): String {
        val raw = noxSyncJson.encodeToString(this).toByteArray(StandardCharsets.UTF_8)
        return "projectnox://pair?v=$version&p=${NoxSyncCrypto.b64Encode(raw)}"
    }

    companion object {
        fun fromUri(uri: String, nowMs: Long = System.currentTimeMillis()): QrPairingPayload {
            val rest = uri.trim().removePrefix("projectnox://pair?")
            require(rest != uri.trim()) { "Invalid QR pairing URI scheme" }
            val p = rest.split('&').firstOrNull { it.startsWith("p=") }?.removePrefix("p=")
                ?: throw IllegalArgumentException("QR pairing URI missing payload")
            val payload = noxSyncJson.decodeFromString<QrPairingPayload>(
                NoxSyncCrypto.b64Decode(p).toString(StandardCharsets.UTF_8),
            )
            if (payload.expiresAtMs <= nowMs) throw IllegalStateException("Pairing code expired")
            return payload
        }
    }
}

@Serializable
data class EncryptedEnvelope(
    val seq: Long,
    val nonce_b64: String,
    val ciphertext_b64: String,
)

@Serializable
enum class SyncContentType {
    @SerialName("manga") MANGA,
    @SerialName("anime") ANIME,
    @SerialName("novel") NOVEL,
    @SerialName("streaming") STREAMING,
}

@Serializable
data class WorkKeyDto(
    @SerialName("content_type") val contentType: SyncContentType,
    @SerialName("source_id") val sourceId: Long,
    @SerialName("normalized_url") val normalizedUrl: String,
)

@Serializable
data class RevisionMetaDto(
    val lamport: Long,
    @SerialName("updated_at_ms") val updatedAtMs: Long,
    @SerialName("updated_by_device") val updatedByDevice: String,
    val deleted: Boolean = false,
)

@Serializable
data class WorkRecordDto(
    val key: WorkKeyDto,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("custom_cover_ref") val customCoverRef: String? = null,
    val status: Int = 0,
    val favorite: Boolean = true,
    @SerialName("category_ids") val categoryIds: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    @SerialName("source_name") val sourceName: String = "",
    @SerialName("source_lang") val sourceLang: String = "",
    val revision: RevisionMetaDto,
)

@Serializable
data class CategoryRecordDto(
    val id: String,
    @SerialName("content_type") val contentType: SyncContentType,
    val name: String,
    @SerialName("sort_order") val sortOrder: Int = 0,
    val flags: Long = 0L,
    val revision: RevisionMetaDto,
)

@Serializable
data class NovelSemanticPositionDto(
    @SerialName("chapter_anchor") val chapterAnchor: String,
    @SerialName("paragraph_index") val paragraphIndex: Int,
    @SerialName("char_offset") val charOffset: Int,
)

@Serializable
enum class ReadStateChangeDto {
    @SerialName("progress_update") PROGRESS_UPDATE,
    @SerialName("explicit_mark_read") EXPLICIT_MARK_READ,
    @SerialName("explicit_mark_unread_reset") EXPLICIT_MARK_UNREAD_RESET,
}

@Serializable
data class ChapterProgressDto(
    @SerialName("work_key") val workKey: WorkKeyDto,
    @SerialName("item_url") val itemUrl: String,
    val name: String,
    val number: Float,
    val scanlator: String? = null,
    @SerialName("read_or_watched") val readOrWatched: Boolean,
    val bookmark: Boolean = false,
    @SerialName("last_page_or_ms") val lastPageOrMs: Long = 0L,
    @SerialName("total_pages_or_ms") val totalPagesOrMs: Long = 0L,
    @SerialName("novel_pos") val novelPos: NovelSemanticPositionDto? = null,
    @SerialName("change_kind") val changeKind: ReadStateChangeDto = ReadStateChangeDto.PROGRESS_UPDATE,
    @SerialName("last_read_at_ms") val lastReadAtMs: Long = 0L,
    val revision: RevisionMetaDto,
)

@Serializable
data class HistoryRecordDto(
    @SerialName("work_key") val workKey: WorkKeyDto,
    @SerialName("item_url") val itemUrl: String,
    @SerialName("seen_at_ms") val seenAtMs: Long,
    @SerialName("duration_ms") val durationMs: Long,
    val revision: RevisionMetaDto,
)

@Serializable
data class XpEventDto(
    @SerialName("event_id") val eventId: String,
    val kind: String,
    @SerialName("delta_xp") val deltaXp: Int,
    @SerialName("occurred_at_ms") val occurredAtMs: Long,
    @SerialName("device_id") val deviceId: String,
)

@Serializable
data class RepoRefDto(
    val id: String,
    val name: String,
    val format: String,
    val url: String,
    val enabled: Boolean = true,
    val revision: RevisionMetaDto,
)

@Serializable
data class ExtensionRefDto(
    @SerialName("pkg_name") val pkgName: String,
    @SerialName("content_type") val contentType: SyncContentType,
    @SerialName("source_ids") val sourceIds: List<Long>,
    @SerialName("repo_url") val repoUrl: String,
    @SerialName("version_name") val versionName: String,
    val enabled: Boolean = true,
    val revision: RevisionMetaDto,
)

@Serializable
enum class FirstSyncChoice {
    @SerialName("prefer_device_a") PREFER_DEVICE_A,
    @SerialName("prefer_device_b") PREFER_DEVICE_B,
    @SerialName("unify") UNIFY,
}

@Serializable
enum class FirstSyncScope {
    @SerialName("full_library") FULL_LIBRARY,
    @SerialName("library_and_progress") LIBRARY_AND_PROGRESS,
}

@Serializable
data class FirstSyncDecisionDto(
    @SerialName("session_id") val sessionId: String,
    @SerialName("peer_a_id") val peerAId: String,
    @SerialName("peer_b_id") val peerBId: String,
    @SerialName("rev_a") val revA: String,
    @SerialName("rev_b") val revB: String,
    val scope: FirstSyncScope = FirstSyncScope.FULL_LIBRARY,
    val choice: FirstSyncChoice,
    @SerialName("decided_by_device") val decidedByDevice: String,
)

@Serializable
data class PairStartMsg(
    val type: String = "pair_start",
    @SerialName("protocol_version") val protocolVersion: Int = NOX_SYNC_PROTOCOL_VERSION,
    @SerialName("sender_device_id") val senderDeviceId: String,
    @SerialName("sender_display_name") val senderDisplayName: String,
    @SerialName("sender_platform") val senderPlatform: String = "android",
    @SerialName("spake_msg_b64") val spakeMsgB64: String,
)

@Serializable
data class PairReplyMsg(
    val type: String = "pair_reply",
    @SerialName("protocol_version") val protocolVersion: Int = NOX_SYNC_PROTOCOL_VERSION,
    @SerialName("responder_device_id") val responderDeviceId: String = "",
    @SerialName("responder_display_name") val responderDisplayName: String = "",
    @SerialName("responder_platform") val responderPlatform: String = "",
    @SerialName("spake_msg_b64") val spakeMsgB64: String = "",
    val code: String = "",
    val message: String = "",
)

@Serializable
data class IdentityProofPayload(
    val kind: String = "identity_proof",
    @SerialName("device_id") val deviceId: String,
    @SerialName("display_name") val displayName: String,
    val platform: String = "android",
    @SerialName("ed25519_pubkey_b64") val ed25519PubkeyB64: String,
    @SerialName("signature_b64") val signatureB64: String,
)

@Serializable
data class FirstSyncDecisionPayload(
    val kind: String = "first_sync_decision",
    val decision: FirstSyncDecisionDto,
)

@Serializable
data class SyncCategorySelectionDto(
    val library: Boolean = true,
    val categories: Boolean = true,
    val progress: Boolean = true,
    val history: Boolean = true,
    @SerialName("profile_xp") val profileXp: Boolean = true,
    @SerialName("repos_extensions") val reposExtensions: Boolean = true,
    val preferences: Boolean = true,
    @SerialName("source_prefs") val sourcePrefs: Boolean = true,
    val trackers: Boolean = true,
    @SerialName("media_assets") val mediaAssets: Boolean = true,
    @SerialName("progress_manga") val progressManga: Boolean = true,
    @SerialName("progress_anime") val progressAnime: Boolean = true,
    @SerialName("progress_novel") val progressNovel: Boolean = true,
    @SerialName("achievements_xp") val achievementsXp: Boolean = true,
    @SerialName("appearance_theme") val appearanceTheme: Boolean = true,
    @SerialName("accent_colors") val accentColors: Boolean = true,
    @SerialName("reader_prefs") val readerPrefs: Boolean = true,
    @SerialName("player_prefs") val playerPrefs: Boolean = true,
    @SerialName("feed_saved_searches") val feedSavedSearches: Boolean = true,
    val downloads: Boolean = false,
)

data class ParsedPairingTarget(
    val host: String,
    val port: Int,
    val code: String,
)

/**
 * Parses either a `projectnox://pair?host=...&port=...&code=...` URI or a pasted
 * `"192.168.1.10:49210 ABC123"` shortcut without touching external URL handlers.
 */
fun parseNoxPairingInput(raw: String): ParsedPairingTarget? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("projectnox://pair", ignoreCase = true)) {
        val qIdx = trimmed.indexOf('?')
        if (qIdx < 0) return null
        val params = trimmed.substring(qIdx + 1)
            .split('&')
            .mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) return@mapNotNull null
                val k = java.net.URLDecoder.decode(part.substring(0, eq), "UTF-8")
                val v = java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8")
                k to v
            }
            .toMap()
        val host = params["host"]?.trim().orEmpty()
        val port = params["port"]?.toIntOrNull() ?: 49210
        val code = params["code"]?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
        if (host.isEmpty() || port !in 1..65535 || code.length < 6) return null
        return ParsedPairingTarget(host, port, code)
    }
    val match = Regex("""^([A-Za-z0-9._:-]+):(\d{2,5})\s+([A-Za-z0-9]{6,16})$""").find(trimmed)
        ?: return null
    val port = match.groupValues[2].toIntOrNull() ?: return null
    if (port !in 1..65535) return null
    return ParsedPairingTarget(
        host = match.groupValues[1],
        port = port,
        code = match.groupValues[3].uppercase(java.util.Locale.ROOT),
    )
}

fun buildSelectionFromFlags(checkedCats: List<Boolean>): SyncCategorySelectionDto {
    fun at(i: Int, fallback: Boolean = true): Boolean = checkedCats.getOrNull(i) ?: fallback
    val pm = at(2)
    val pa = at(3)
    val pn = at(4)
    val appTheme = at(8)
    val accents = at(9)
    val reader = at(10)
    val player = at(11)
    val feed = at(12)
    val profile = at(6)
    val xp = at(7)
    val downloads = at(15, false)
    return SyncCategorySelectionDto(
        library = at(0),
        categories = at(1),
        progress = pm || pa || pn,
        history = at(5),
        profileXp = profile || xp,
        reposExtensions = at(13),
        preferences = appTheme || accents || reader || player || feed,
        sourcePrefs = reader || player || at(13),
        trackers = at(14),
        mediaAssets = profile || downloads,
        progressManga = pm,
        progressAnime = pa,
        progressNovel = pn,
        achievementsXp = xp,
        appearanceTheme = appTheme,
        accentColors = accents,
        readerPrefs = reader,
        playerPrefs = player,
        feedSavedSearches = feed,
        downloads = downloads,
    )
}

fun resolveLivePeerAddress(
    paired: TrustedSyncPeer,
    lanPeers: List<DiscoveredLanPeer>,
): Pair<String, Int> {
    val live = lanPeers.firstOrNull { it.deviceId == paired.deviceId && it.host.isNotBlank() && it.port in 1..65535 }
    return if (live != null) live.host to live.port else paired.lastHost to paired.lastPort
}

fun reconcileSyncPeerLists(
    pairedPeers: List<TrustedSyncPeer>,
    lanPeers: List<DiscoveredLanPeer>,
): Pair<List<TrustedSyncPeer>, List<DiscoveredLanPeer>> {
    val dedupPaired = pairedPeers.distinctBy { it.deviceId }
    val pairedIds = dedupPaired.map { it.deviceId }.toSet()
    val visibleLan = lanPeers.distinctBy { it.deviceId }.filterNot { it.deviceId in pairedIds }
    return dedupPaired to visibleLan
}

/**
 * SQLDelight triggers write `last_modified_at` in UNIX seconds (`strftime('%s', 'now')`), while
 * Nox Sync revision timestamps are milliseconds. Normalize any positive seconds-scale timestamp
 * before comparing so Android LWW merges never treat stale local rows as newer than remote ms.
 */
fun normalizeEpochMs(raw: Long): Long = when {
    raw <= 0L -> 0L
    raw < 10_000_000_000L -> raw * 1_000L
    else -> raw
}

/**
 * Resolves the authoritative local revision timestamp for a Manga export without fabricating
 * `nowMs` on untouched/newly-synced rows whose `favoriteModifiedAt` is null (prevents clobbering
 * newer peer LWW edits on responder echo).
 */
fun resolveSyncWorkUpdatedAtMs(
    favoriteModifiedAt: Long?,
    lastModifiedAt: Long,
    dateAdded: Long,
): Long {
    val bestLocalMs = maxOf(
        normalizeEpochMs(favoriteModifiedAt ?: 0L),
        normalizeEpochMs(lastModifiedAt),
    )
    return bestLocalMs.takeIf { it > 0L }
        ?: normalizeEpochMs(dateAdded).takeIf { it > 0L }
        ?: 1L
}

fun resolveSyncChapterUpdatedAtMs(
    lastModifiedAt: Long,
    dateFetch: Long,
): Long {
    return normalizeEpochMs(lastModifiedAt).takeIf { it > 0L }
        ?: normalizeEpochMs(dateFetch).takeIf { it > 0L }
        ?: 1L
}

/**
 * `history.upsert` adds `time_read` to the stored total, so a sync may only pass the missing part.
 */
fun missingHistoryDurationMs(localMs: Long, remoteMs: Long): Long = (remoteMs - localMs).coerceAtLeast(0L)

/**
 * Deterministic LWW revision comparison: updatedAtMs (normalized) -> lamport -> deviceId.
 */
fun isRemoteRevisionNewer(
    remoteAtMs: Long,
    remoteDeviceId: String,
    localAtRaw: Long,
    localDeviceId: String,
    remoteLamport: Long = 0L,
    localLamport: Long = 0L,
): Boolean {
    val remoteMs = normalizeEpochMs(remoteAtMs)
    val localMs = normalizeEpochMs(localAtRaw)
    return when {
        remoteMs != localMs -> remoteMs > localMs
        remoteLamport != localLamport -> remoteLamport > localLamport
        else -> remoteDeviceId > localDeviceId
    }
}

fun formatSyncPeerLabel(displayName: String, deviceId: String): String {
    val base = displayName.trim().ifBlank { "Dispositivo" }
    val suffix = deviceId.trim().takeLast(6)
    return if (suffix.isNotEmpty() && !base.endsWith("($suffix)")) {
        "$base ($suffix)"
    } else {
        base
    }
}

fun prefMatchesSelection(key: String, selection: SyncCategorySelectionDto): Boolean {
    return when {
        key.contains("accent", ignoreCase = true) -> selection.accentColors
        key.startsWith("pref_reader_") || key == "show_translations" || key == "pref_enable_transitions_key" ||
            key == "pref_show_page_number_key" || key == "fullscreen" || key == "pref_auto_webtoon" ||
            key == "pref_default_reading_mode_key" || key == "pref_image_scale_type_key" ||
            key == "pref_zoom_start_key" || key == "crop_borders" || key == "crop_borders_webtoon" ||
            key == "webtoon_side_padding" || key.contains("translate", ignoreCase = true) ||
            key.contains("ocr_", ignoreCase = true) || key == "deepseek_model" ||
            key == "libretranslate_url" || key.startsWith("custom_openai_") -> selection.readerPrefs
        key.startsWith("player_") || key == "pref_preserve_watching_position" ||
            key == "pref_progress_preference" || key == "pref_enable_skip_intro" ||
            key == "pref_player_speed" -> selection.playerPrefs
        key == "pref_hide_feed_tab" || key == "pref_feed_sections" ||
            key == "pref_feed_show_saved_searches" || key == "pref_feed_timeout_seconds" ||
            key == "pref_saved_searches" -> selection.feedSavedSearches
        else -> selection.appearanceTheme
    }
}

@Serializable
data class ProfileSyncPayloadDto(
    val nickname: String = "",
    val bio: String = "",
    @SerialName("avatar_rel_path") val avatarRelPath: String? = null,
    @SerialName("banner_rel_path") val bannerRelPath: String? = null,
    @SerialName("wallpaper_rel_path") val wallpaperRelPath: String? = null,
    @SerialName("privacy_hide_nsfw") val privacyHideNsfw: Boolean = false,
    @SerialName("updated_at_ms") val updatedAtMs: Long = 0L,
    @SerialName("featured_achievements") val featuredAchievements: List<String> = emptyList(),
    @SerialName("show_name") val showName: Boolean = true,
    @SerialName("show_bio") val showBio: Boolean = true,
    @SerialName("show_avatar") val showAvatar: Boolean = true,
    @SerialName("show_stats") val showStats: Boolean = true,
    @SerialName("show_level_xp") val showLevelXp: Boolean = true,
    @SerialName("show_achievements") val showAchievements: Boolean = true,
    @SerialName("gamification_enabled") val gamificationEnabled: Boolean = true,
    @SerialName("longest_streak") val longestStreak: Long = 0L,
    @SerialName("unlocked_at") val unlockedAt: Map<String, Long> = emptyMap(),
    @SerialName("connected_services_hint") val connectedServicesHint: List<String> = emptyList(),
)

@Serializable
data class SourcePrefRecordDto(
    @SerialName("source_pkg") val sourcePkg: String,
    @SerialName("content_type") val contentType: SyncContentType,
    val key: String,
    @SerialName("value_json") val valueJson: String,
    val revision: RevisionMetaDto,
)

@Serializable
data class WorkTrackerRecordDto(
    @SerialName("work_key") val workKey: WorkKeyDto,
    @SerialName("service_id") val serviceId: String,
    @SerialName("remote_id") val remoteId: String,
    @SerialName("remote_title") val remoteTitle: String,
    val status: String,
    val progress: Long,
    @SerialName("total_units") val totalUnits: Long,
    val score: Double,
    @SerialName("started_at") val startedAt: String = "",
    @SerialName("finished_at") val finishedAt: String = "",
    val revision: RevisionMetaDto,
)

@Serializable
data class SharedPreferencesPatchDto(
    val entries: Map<String, JsonElement> = emptyMap(),
    val revision: RevisionMetaDto? = null,
)

@Serializable
data class ResumeStartMsg(
    val type: String = "resume_start",
    @SerialName("protocol_version") val protocolVersion: Int = NOX_SYNC_PROTOCOL_VERSION,
    @SerialName("sender_device_id") val senderDeviceId: String,
    @SerialName("client_nonce_b64") val clientNonceB64: String,
    @SerialName("signature_b64") val signatureB64: String,
)

@Serializable
data class DeltaAckPayload(
    val kind: String = "delta_ack",
    @SerialName("batch_id") val batchId: String,
    @SerialName("applied_count") val appliedCount: Long,
    @SerialName("new_lamport") val newLamport: Long,
)

@Serializable
data class MediaManifestPayload(
    val kind: String = "media_manifest",
    @SerialName("transfer_id") val transferId: String,
    @SerialName("relative_path") val relativePath: String,
    @SerialName("total_size") val totalSize: Long,
    @SerialName("sha256_hex") val sha256Hex: String,
)

@Serializable
data class MediaResumeRequestPayload(
    val kind: String = "media_resume_request",
    @SerialName("transfer_id") val transferId: String,
    val offset: Long,
)

@Serializable
data class MediaChunkPayload(
    val kind: String = "media_chunk",
    @SerialName("transfer_id") val transferId: String,
    val offset: Long,
    @SerialName("data_b64") val dataB64: String,
    @SerialName("is_last") val isLast: Boolean,
)

@Serializable
data class MediaCompletePayload(
    val kind: String = "media_complete",
    @SerialName("transfer_id") val transferId: String,
    @SerialName("verified_sha256") val verifiedSha256: Boolean,
)

@Serializable
data class DeltaBatchPayload(
    val kind: String = "delta_batch",
    @SerialName("batch_id") val batchId: String,
    @SerialName("sender_device_id") val senderDeviceId: String,
    val lamport: Long,
    val works: List<WorkRecordDto> = emptyList(),
    val categories: List<CategoryRecordDto> = emptyList(),
    val progress: List<ChapterProgressDto> = emptyList(),
    val history: List<HistoryRecordDto> = emptyList(),
    @SerialName("xp_events") val xpEvents: List<XpEventDto> = emptyList(),
    val repos: List<RepoRefDto> = emptyList(),
    val extensions: List<ExtensionRefDto> = emptyList(),
    val prefs: SharedPreferencesPatchDto? = null,
    val selection: SyncCategorySelectionDto? = null,
    val profile: ProfileSyncPayloadDto? = null,
    @SerialName("source_prefs") val sourcePrefs: List<SourcePrefRecordDto> = emptyList(),
    @SerialName("work_trackers") val workTrackers: List<WorkTrackerRecordDto> = emptyList(),
    @SerialName("is_final") val isFinal: Boolean = true,
)

private val FORBIDDEN_SECRET_SUBSTRINGS = listOf(
    "token",
    "secret",
    "password",
    "passwd",
    "apikey",
    "api_key",
    "api_hash",
    "apihash",
    "oauth",
    "credential",
    "cookie",
    "authorization",
    "private_key",
    "keystore",
    "telegram_session",
    "tdlib_session",
    "tdlib_key",
    "tdlib_hash",
    "tdlib_phone",
    "sync_identity_key",
    "sig=",
    "x-amz-signature",
    "__private_",
    "ocr_pc_server_key",
    "mymemory_contact_email",
)

private val TR_SECRET_KEY_REGEX = Regex("(?:^|_)tr_.*_key$")

private val NOX_DOWNLOADS_REGEX = Regex(
    """^(?:/storage/emulated/\d+|/sdcard|/storage/[^/]+)/(?:Android/data/[^/]+/files/)?(?:[^/]+/)?downloads(/.*)?$""",
    RegexOption.IGNORE_CASE,
)
private val NOX_PROFILE_REGEX = Regex(
    """^(?:(?:/storage/emulated/\d+|/sdcard|/storage/[^/]+)(?:/Android/data/[^/]+/files)?(?:/[^/]+)?|/data/(?:user/\d+|data)/[^/]+/files)/(?:showcase|profile)(/.*)?$""",
    RegexOption.IGNORE_CASE,
)
private val NOX_BACKUPS_REGEX = Regex(
    """^(?:/storage/emulated/\d+|/sdcard|/storage/[^/]+)/(?:Android/data/[^/]+/files/)?(?:[^/]+/)?(?:autobackup|backups?)(/.*)?$""",
    RegexOption.IGNORE_CASE,
)
private val NOX_BASE_REGEX = Regex(
    """^(?:/storage/emulated/\d+|/sdcard|/storage/[^/]+)/(?:Android/data/[^/]+/files(?:/(?:Project[ _-]?Nox|Nox|Mihon|Tachiyomi|Aniyomi))?|(?:Project[ _-]?Nox|Nox|Mihon|Tachiyomi|Aniyomi))(/.*)?$""",
    RegexOption.IGNORE_CASE,
)
private val ANDROID_GENERIC_STORAGE_REGEX = Regex(
    """^(?:/storage/emulated/\d+|/sdcard|/data/(?:user/\d+|data)/[^/]+/files)(/.*)?$""",
    RegexOption.IGNORE_CASE,
)

fun isForbiddenSecretKey(key: String): Boolean {
    val lower = key.lowercase()
    return FORBIDDEN_SECRET_SUBSTRINGS.any { lower.contains(it) } ||
        TR_SECRET_KEY_REGEX.containsMatchIn(lower)
}

/**
 * Filters a preference map so secrets/credentials never cross Nox Sync boundaries,
 * while preserving non-secret AI model/endpoint preferences (e.g. `openai_model`, `gemini_model`).
 */
fun sanitizeSharedPrefs(map: Map<String, JsonElement>): Map<String, JsonElement> =
    map.filterKeys { !isForbiddenSecretKey(it) }

/**
 * Sanitizes a repository URL before syncing across devices: rejects embedded userinfo
 * and non-HTTP(S) schemes, strips fragment and signed/secret query parameters.
 */
fun sanitizeRepoUrl(raw: String): String? {
    val trimmed = raw.trim()
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "https" && scheme != "http") return null
    if (!uri.rawUserInfo.isNullOrEmpty()) return null
    val keptQuery = uri.rawQuery
        ?.split('&')
        ?.filter { kv ->
            if (kv.isBlank()) return@filter false
            val k = kv.substringBefore('=').lowercase()
            !isForbiddenSecretKey(k) && k != "expires" && k != "signature" && k != "sig"
        }
        ?.takeIf { it.isNotEmpty() }
        ?.joinToString("&")
    // The parts are already percent-encoded; the multi-argument URI constructor would encode `%` again.
    val authority = uri.rawAuthority ?: return null
    return buildString {
        append(scheme).append("://").append(authority).append(uri.rawPath.orEmpty())
        if (keptQuery != null) append('?').append(keptQuery)
    }
}

/**
 * Normalizes Android filesystem / `file://` Nox paths into portable `{nox_*}` tokens
 * so raw `/storage/emulated/0/...` or app-private paths never leak to desktop peers.
 */
fun normalizeCrossPlatformPath(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val decoded = if (trimmed.startsWith("file://", ignoreCase = true)) {
        runCatching { URI(trimmed).path }.getOrNull()?.takeIf { it.isNotEmpty() } ?: trimmed
    } else {
        trimmed
    }
    val slash = decoded.replace('\\', '/')
    fun formatToken(token: String, suffix: String): String {
        val cleanSuffix = if (suffix == "/") "" else suffix
        return "$token$cleanSuffix"
    }
    NOX_DOWNLOADS_REGEX.matchEntire(slash)?.let { return formatToken("{nox_downloads}", it.groupValues[1]) }
    NOX_PROFILE_REGEX.matchEntire(slash)?.let { return formatToken("{nox_profile}", it.groupValues[1]) }
    NOX_BACKUPS_REGEX.matchEntire(slash)?.let { return formatToken("{nox_backups}", it.groupValues[1]) }
    NOX_BASE_REGEX.matchEntire(slash)?.let { return formatToken("{nox_base}", it.groupValues[1]) }
    ANDROID_GENERIC_STORAGE_REGEX.matchEntire(slash)?.let { return formatToken("{nox_base}", it.groupValues[1]) }
    return trimmed
}

/**
 * Matches Rust `nox_core_domain::normalize_relative_or_abs_url` for consistent WorkKey identity.
 */
fun normalizeSyncUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val uri = runCatching { URI(trimmed) }.getOrNull()
    if (uri != null && !uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
        val scheme = uri.scheme.lowercase()
        val host = uri.host.lowercase()
        val path = uri.rawPath.orEmpty().trimEnd('/').ifEmpty { "/" }
        val portPart = if (uri.port != -1) ":${uri.port}" else ""
        val queryPart = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
        return "$scheme://$host$portPart$path$queryPart"
    }
    val noFrag = trimmed.substringBefore('#')
    return noFrag.trimEnd('/').ifEmpty { "/" }
}

val noxSyncJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

object NoxSyncFraming {
    fun writeFrame(out: DataOutputStream, bytes: ByteArray) {
        require(bytes.size <= MAX_NOX_SYNC_FRAME_BYTES) { "Frame too large: ${bytes.size}" }
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    fun readFrame(input: DataInputStream): ByteArray {
        val len = input.readInt()
        require(len in 1..MAX_NOX_SYNC_FRAME_BYTES) { "Invalid frame length: $len" }
        val buf = ByteArray(len)
        input.readFully(buf)
        return buf
    }
}
