package eu.kanade.tachiyomi.ui.setting.track

import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.comick.ComickMissingScopesException
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.track_oauth_cancelled
import tachiyomi.i18n.track_oauth_error
import tachiyomi.i18n.track_oauth_failed
import tachiyomi.i18n.track_oauth_missing_token

class TrackLoginActivity : BaseOAuthLoginActivity() {

    override fun handleResult(uri: Uri) {
        val data = parseOAuthParams(uri)

        lifecycleScope.launch {
            val oauthError = data["error_description"] ?: data["error"]
            if (!oauthError.isNullOrBlank()) {
                logcat(LogPriority.WARN) { "OAuth callback returned error for ${uri.host}: $oauthError" }
                showToastOnMain(stringResource(MR.strings.track_oauth_cancelled, oauthError))
                returnToSettings()
                return@launch
            }

            try {
                when (uri.host) {
                    "anilist-auth" -> handleAniList(data["access_token"])
                    "comick-auth" -> handleComick(data["code"], data["state"])
                    "bangumi-auth" -> handleBangumi(data["code"])
                    "mangabaka-auth" -> handleMangaBaka(data["code"], data["state"])
                    "myanimelist-auth" -> handleMyAnimeList(data["code"])
                    "shikimori-auth" -> handleShikimori(data["code"])
                    "hikka-auth" -> handleHikka(data["reference"])
                    else -> {
                        logcat(LogPriority.WARN) { "Unhandled OAuth host: ${uri.host}" }
                    }
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Unexpected error during OAuth login for ${uri.host}" }
                showToastOnMain(e.message ?: stringResource(MR.strings.track_oauth_error))
            }
            returnToSettings()
        }
    }

    private suspend fun executeTrackerTokenLogin(
        tracker: Tracker,
        tokenOrCode: String?,
        action: suspend () -> Unit,
    ) {
        if (tokenOrCode.isNullOrBlank()) {
            tracker.logout()
            showToastOnMain(stringResource(MR.strings.track_oauth_missing_token, tracker.name))
            return
        }
        action()
        if (!tracker.isLoggedIn) {
            showToastOnMain(stringResource(MR.strings.track_oauth_failed, tracker.name))
        }
    }

    private suspend fun showToastOnMain(message: String) {
        withContext(Dispatchers.Main) {
            this@TrackLoginActivity.toast(message, Toast.LENGTH_LONG)
        }
    }

    private suspend fun handleAniList(accessToken: String?) {
        executeTrackerTokenLogin(trackerManager.aniList, accessToken) {
            trackerManager.aniList.login(accessToken!!)
        }
    }

    private suspend fun handleBangumi(code: String?) {
        executeTrackerTokenLogin(trackerManager.bangumi, code) {
            trackerManager.bangumi.login(code!!)
        }
    }

    private suspend fun handleComick(code: String?, state: String?) {
        if (state == null) {
            logcat(LogPriority.WARN) { "Did not receive state parameter from Comick OAuth" }
            return
        }
        if (code != null) {
            if (!trackerManager.comick.verifyOAuthState(state)) {
                logcat(LogPriority.WARN) { "Received wrong OAuth state back from Comick" }
                return
            }
            try {
                trackerManager.comick.login(code)
            } catch (e: ComickMissingScopesException) {
                showToastOnMain(e.message ?: "Comick missing scopes")
                return
            }
        } else {
            trackerManager.comick.logout()
        }
    }

    private suspend fun handleMangaBaka(code: String?, state: String?) {
        if (state == null) {
            logcat(LogPriority.WARN) { "Did not receive state parameter from MangaBaka OAuth" }
            return
        }
        if (code != null) {
            if (!trackerManager.mangaBaka.verifyOAuthState(state)) {
                logcat(LogPriority.WARN) { "Received wrong OAuth state back from MangaBaka" }
                return
            }
            executeTrackerTokenLogin(trackerManager.mangaBaka, code) {
                trackerManager.mangaBaka.login(code)
            }
        } else {
            trackerManager.mangaBaka.logout()
        }
    }

    private suspend fun handleMyAnimeList(code: String?) {
        executeTrackerTokenLogin(trackerManager.myAnimeList, code) {
            trackerManager.myAnimeList.login(code!!)
        }
    }

    private suspend fun handleShikimori(code: String?) {
        executeTrackerTokenLogin(trackerManager.shikimori, code) {
            trackerManager.shikimori.login(code!!)
        }
    }

    private suspend fun handleHikka(reference: String?) {
        executeTrackerTokenLogin(trackerManager.hikka, reference) {
            trackerManager.hikka.login(reference!!)
        }
    }

    companion object {
        fun parseOAuthParams(uri: Uri): Map<String, String> {
            return parseOAuthRawParams(
                encodedQuery = uri.encodedQuery,
                encodedFragment = uri.encodedFragment,
            )
        }

        fun parseOAuthRawParams(encodedQuery: String?, encodedFragment: String?): Map<String, String> {
            val merged = buildList {
                if (!encodedQuery.isNullOrBlank()) add(encodedQuery)
                if (!encodedFragment.isNullOrBlank()) add(encodedFragment)
            }.joinToString("&")

            if (merged.isBlank()) return emptyMap()

            return merged
                .split("&")
                .filter { it.isNotBlank() }
                .mapNotNull { entry ->
                    val parts = entry.split("=", limit = 2)
                    val key = runCatching { Uri.decode(parts[0]) }.getOrDefault(parts[0]).trim()
                    if (key.isEmpty()) return@mapNotNull null
                    val rawVal = parts.getOrNull(1).orEmpty()
                    val decodedVal = runCatching { Uri.decode(rawVal) }.getOrDefault(rawVal)
                    key to decodedVal
                }
                .toMap()
        }
    }
}
