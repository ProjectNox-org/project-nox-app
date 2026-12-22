// Ported & adapted from Nekori (Apache-2.0) TrackerWebViewLoginActivity for Project Nox.
@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.tachiyomi.ui.webview

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.setUserAgent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.injectLazy
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_webview_back
import tachiyomi.i18n.action_webview_refresh
import tachiyomi.i18n.information_webview_required
import tachiyomi.i18n.login_success
import tachiyomi.i18n.settings_tracking_login_to
import tachiyomi.i18n.tracker_webview_complete_login_cd
import tachiyomi.i18n.tracker_webview_dialog_title_default
import tachiyomi.i18n.tracker_webview_dialog_title_novellist
import tachiyomi.i18n.tracker_webview_dialog_title_ranobedb
import tachiyomi.i18n.tracker_webview_enter_token_cd
import tachiyomi.i18n.tracker_webview_extract_failed_toast
import tachiyomi.i18n.tracker_webview_instructions_default
import tachiyomi.i18n.tracker_webview_instructions_novellist
import tachiyomi.i18n.tracker_webview_instructions_novelupdates
import tachiyomi.i18n.tracker_webview_instructions_ranobedb
import tachiyomi.i18n.tracker_webview_placeholder_default
import tachiyomi.i18n.tracker_webview_placeholder_novellist
import tachiyomi.i18n.tracker_webview_placeholder_ranobedb
import tachiyomi.i18n.tracker_webview_token_or_cookie_label
import tachiyomi.i18n.tracker_webview_use_button

/**
 * WebView-based login activity for Light Novel trackers using cookie/JWT authentication
 * (NovelUpdates, NovelList, and RanobeDB).
 */
class TrackerWebViewLoginActivity : BaseActivity() {

    private val trackerManager: TrackerManager by injectLazy()
    private val network: NetworkHelper by injectLazy()

    init {
        registerSecureActivity(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_OPEN,
                R.anim.shared_axis_x_push_enter,
                R.anim.shared_axis_x_push_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_push_enter, R.anim.shared_axis_x_push_exit)
        }

        super.onCreate(savedInstanceState)

        if (!WebViewUtil.supportsWebView(this)) {
            toast(MR.strings.information_webview_required, Toast.LENGTH_LONG)
            finish()
            return
        }

        val trackerId = intent.extras?.getLong(TRACKER_ID_KEY, -1L) ?: -1L
        val trackerName = intent.extras?.getString(TRACKER_NAME_KEY) ?: run {
            finish()
            return
        }
        val loginUrl = intent.extras?.getString(LOGIN_URL_KEY) ?: run {
            finish()
            return
        }
        val configuredUserAgent = network.defaultUserAgentProvider()

        setContent {
            TachiyomiTheme {
                TrackerWebViewLoginScreen(
                    trackerId = trackerId,
                    trackerName = trackerName,
                    loginUrl = loginUrl,
                    configuredUserAgent = configuredUserAgent,
                    onLoginSuccess = { token ->
                        val tracker = when (trackerId) {
                            TrackerManager.NOVELUPDATES -> trackerManager.novelUpdates
                            TrackerManager.NOVELLIST -> trackerManager.novelList
                            TrackerManager.RANOBEDB -> trackerManager.ranobeDb
                            else -> null
                        }
                        tracker?.let {
                            it.logout()
                            kotlinx.coroutines.runBlocking {
                                it.login("cookie_auth", token)
                            }
                            toast(MR.strings.login_success)
                            setResult(RESULT_OK)
                            finish()
                        }
                    },
                    onNavigateUp = { finish() },
                )
            }
        }
    }

    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_CLOSE,
                R.anim.shared_axis_x_pop_enter,
                R.anim.shared_axis_x_pop_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_pop_enter, R.anim.shared_axis_x_pop_exit)
        }
    }

    companion object {
        private const val TRACKER_ID_KEY = "tracker_id_key"
        private const val TRACKER_NAME_KEY = "tracker_name_key"
        private const val LOGIN_URL_KEY = "login_url_key"

        fun newIntent(context: Context, trackerId: Long, trackerName: String, loginUrl: String): Intent {
            return Intent(context, TrackerWebViewLoginActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(TRACKER_ID_KEY, trackerId)
                putExtra(TRACKER_NAME_KEY, trackerName)
                putExtra(LOGIN_URL_KEY, loginUrl)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackerWebViewLoginScreen(
    trackerId: Long,
    trackerName: String,
    loginUrl: String,
    configuredUserAgent: String,
    onLoginSuccess: (String) -> Unit,
    onNavigateUp: () -> Unit,
) {
    var currentUrl by remember { mutableStateOf(loginUrl) }
    var isLoading by remember { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var manualTokenInput by remember { mutableStateOf("") }
    var showManualTokenDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    val extractToken: () -> Unit = {
        scope.launch {
            val token = extractTokenFromCookies(trackerId, currentUrl)
            if (token != null) {
                onLoginSuccess(token)
            } else {
                context.toast(MR.strings.tracker_webview_extract_failed_toast)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.strings.settings_tracking_login_to, trackerName)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(MR.strings.action_webview_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { webView?.reload() }) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(MR.strings.action_webview_refresh),
                        )
                    }
                    if (trackerId == TrackerManager.NOVELLIST ||
                        trackerId == TrackerManager.RANOBEDB
                    ) {
                        IconButton(onClick = { showManualTokenDialog = true }) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = stringResource(MR.strings.tracker_webview_enter_token_cd),
                            )
                        }
                    }
                    IconButton(onClick = extractToken) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = stringResource(MR.strings.tracker_webview_complete_login_cd),
                        )
                    }
                },
            )
        },
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        @Suppress("DEPRECATION")
                        settings.databaseEnabled = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        setUserAgent(configuredUserAgent)

                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                isLoading = false
                                currentUrl = url ?: loginUrl
                                logcat(LogPriority.DEBUG) { "TrackerWebView page loaded: $url" }
                            }

                            override fun onPageStarted(
                                view: WebView?,
                                url: String?,
                                favicon: android.graphics.Bitmap?,
                            ) {
                                super.onPageStarted(view, url, favicon)
                                isLoading = true
                            }
                        }

                        loadUrl(loginUrl)
                        webView = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            Card(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            ) {
                val instructions = when (trackerId) {
                    TrackerManager.NOVELUPDATES -> stringResource(
                        MR.strings.tracker_webview_instructions_novelupdates,
                    )
                    TrackerManager.NOVELLIST -> stringResource(MR.strings.tracker_webview_instructions_novellist)
                    TrackerManager.RANOBEDB -> stringResource(MR.strings.tracker_webview_instructions_ranobedb)
                    else -> stringResource(MR.strings.tracker_webview_instructions_default)
                }
                Text(
                    text = instructions,
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }

            if (showManualTokenDialog &&
                (
                    trackerId == TrackerManager.NOVELLIST ||
                        trackerId == TrackerManager.RANOBEDB
                    )
            ) {
                AlertDialog(
                    onDismissRequest = { showManualTokenDialog = false },
                    title = {
                        Text(
                            when (trackerId) {
                                TrackerManager.NOVELLIST -> stringResource(
                                    MR.strings.tracker_webview_dialog_title_novellist,
                                )
                                TrackerManager.RANOBEDB -> stringResource(
                                    MR.strings.tracker_webview_dialog_title_ranobedb,
                                )
                                else -> stringResource(MR.strings.tracker_webview_dialog_title_default)
                            },
                        )
                    },
                    text = {
                        OutlinedTextField(
                            value = manualTokenInput,
                            onValueChange = { manualTokenInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(MR.strings.tracker_webview_token_or_cookie_label)) },
                            placeholder = {
                                val hint = when (trackerId) {
                                    TrackerManager.NOVELLIST -> stringResource(
                                        MR.strings.tracker_webview_placeholder_novellist,
                                    )
                                    TrackerManager.RANOBEDB -> stringResource(
                                        MR.strings.tracker_webview_placeholder_ranobedb,
                                    )
                                    else -> stringResource(MR.strings.tracker_webview_placeholder_default)
                                }
                                Text(hint)
                            },
                            singleLine = false,
                            maxLines = 4,
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val token = when (trackerId) {
                                    TrackerManager.NOVELLIST -> normalizeNovelListToken(manualTokenInput)
                                    TrackerManager.RANOBEDB -> normalizeRanobeDbCookie(manualTokenInput)
                                    else -> null
                                }
                                if (token != null) {
                                    showManualTokenDialog = false
                                    onLoginSuccess(token)
                                } else {
                                    context.toast(MR.strings.tracker_webview_extract_failed_toast)
                                }
                            },
                        ) {
                            Text(stringResource(MR.strings.tracker_webview_use_button))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showManualTokenDialog = false }) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    },
                )
            }
        }
    }
}

internal fun normalizeRanobeDbCookie(input: String): String? {
    val raw = input.trim()
    if (raw.isEmpty()) return null
    val match = Regex("(?:^|[;\\s])auth_session=([^;]+)").find(raw)
    val value = match?.groupValues?.getOrNull(1) ?: raw.removePrefix("auth_session=")
    return value.trim().ifBlank { null }?.let { "auth_session=$it" }
}

private val novelListAccessTokenRegex = Regex("\"access_token\"\\s*:\\s*\"([^\"]+)\"")
private val jwtRegex = Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")

internal fun normalizeNovelListToken(input: String): String? {
    val raw = input.trim()
    if (raw.isEmpty()) return null

    Regex("base64-([A-Za-z0-9+/=_-]+)").find(raw)?.groupValues?.get(1)?.let { blob ->
        decodeNovelListBase64(blob)?.let { decoded ->
            novelListAccessTokenRegex.find(decoded)?.groupValues?.get(1)?.let { return it }
        }
    }

    novelListAccessTokenRegex.find(raw)?.groupValues?.get(1)?.let { return it }

    return jwtRegex.find(raw)?.value
}

private fun decodeNovelListBase64(encoded: String): String? {
    var cleaned = encoded.replace('-', '+').replace('_', '/').replace("=", "")
    cleaned = cleaned.dropLast(cleaned.length % 4)
    return runCatching {
        String(android.util.Base64.decode(cleaned, android.util.Base64.NO_PADDING), Charsets.UTF_8)
    }.getOrNull()
}

private suspend fun extractTokenFromCookies(trackerId: Long, currentUrl: String): String? {
    return withContext(Dispatchers.Main) {
        val cookieManager = CookieManager.getInstance()

        when (trackerId) {
            TrackerManager.NOVELUPDATES -> {
                val cookies = cookieManager.getCookie("https://www.novelupdates.com")
                if (cookies != null && cookies.contains("wordpress_logged_in")) {
                    cookies
                } else {
                    logcat(LogPriority.WARN) { "NovelUpdates login cookie not found" }
                    null
                }
            }
            TrackerManager.NOVELLIST -> {
                val cookies = cookieManager.getCookie("https://www.novellist.co")
                if (cookies != null) {
                    val single = Regex("novellist=([^;]+)").find(cookies)?.groupValues?.get(1)
                    val chunked = Regex("novellist\\.(\\d+)=([^;]+)").findAll(cookies)
                        .sortedBy { it.groupValues[1].toInt() }
                        .joinToString("") { it.groupValues[2] }
                        .ifEmpty { null }
                    val cookieValue = single ?: chunked
                    cookieValue?.let(::normalizeNovelListToken)
                } else {
                    null
                }
            }
            TrackerManager.RANOBEDB -> {
                val cookies = cookieManager.getCookie("https://ranobedb.org")
                if (cookies != null) {
                    val authSession = Regex("auth_session=([^;]+)").find(cookies)?.groupValues?.get(1)
                    if (authSession != null) {
                        "auth_session=$authSession"
                    } else {
                        logcat(LogPriority.WARN) { "RanobeDB auth_session cookie not found" }
                        null
                    }
                } else {
                    null
                }
            }
            else -> null
        }
    }
}
