package eu.kanade.tachiyomi.network

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.SolverrInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import okhttp3.logging.HttpLoggingInterceptor
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class NetworkHelper(
    private val context: Context,
    private val preferences: NetworkPreferences,
) {

    val cookieJar = AndroidCookieJar()

    /**
     * Cloudflare DoH by literal IP, used only when the configured resolver returns nothing. The
     * bootstrap hosts are IPs, so this never needs DNS itself.
     */
    private val dohFallback: Dns by lazy {
        val bootstrap = OkHttpClient.Builder()
            .connectTimeout(10.seconds)
            .readTimeout(10.seconds)
            .build()
        DnsOverHttps.Builder()
            .client(bootstrap)
            .url("https://1.1.1.1/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1"),
            )
            .build()
    }

    private val clientBuilder: OkHttpClient.Builder = run {
        val builder = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 12
                },
            )
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(30.seconds)
            .readTimeout(30.seconds)
            .callTimeout(2.minutes)
            .cache(
                Cache(
                    directory = File(context.cacheDir, "network_cache"),
                    maxSize = 5L * 1024 * 1024, // 5 MiB
                ),
            )
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))

        if (preferences.verboseLogging.get()) {
            val sanitizeSecrets = preferences.redactSensitiveHeaders.get()
            val logger = HttpLoggingInterceptor.Logger { message ->
                val safe = if (sanitizeSecrets) {
                    message.replace(Regex("""(/bot)\d+:[A-Za-z0-9_-]+"""), "$1[REDACTED_TOKEN]")
                } else {
                    message
                }
                okhttp3.internal.platform.Platform.get().log(safe)
            }
            val httpLoggingInterceptor = HttpLoggingInterceptor(logger).apply {
                level = HttpLoggingInterceptor.Level.HEADERS
                if (sanitizeSecrets) {
                    REDACTED_HEADERS.forEach(::redactHeader)
                }
            }
            builder.addNetworkInterceptor(httpLoggingInterceptor)
        }

        when (preferences.dohProvider.get()) {
            PREF_DOH_CLOUDFLARE -> builder.dohCloudflare()
            PREF_DOH_GOOGLE -> builder.dohGoogle()
            PREF_DOH_ADGUARD -> builder.dohAdGuard()
            PREF_DOH_QUAD9 -> builder.dohQuad9()
            PREF_DOH_ALIDNS -> builder.dohAliDNS()
            PREF_DOH_DNSPOD -> builder.dohDNSPod()
            PREF_DOH_360 -> builder.doh360()
            PREF_DOH_QUAD101 -> builder.dohQuad101()
            PREF_DOH_MULLVAD -> builder.dohMullvad()
            PREF_DOH_CONTROLD -> builder.dohControlD()
            PREF_DOH_NJALLA -> builder.dohNajalla()
            PREF_DOH_SHECAN -> builder.dohShecan()
            else -> builder
        }

        // Keep the configured resolver as primary and use DoH only when it fails; this fixes hosts
        // the carrier resolver cannot answer while leaving the common path untouched.
        builder.dns(FallbackDns(builder.build().dns, dohFallback))
    }

    @Volatile
    var projectNoxAuthTokenProvider: (() -> String?)? = null

    @Volatile
    var projectNoxAuthRefreshProvider: ((failedToken: String) -> String?)? = null

    @Volatile
    var projectNoxIncludeMediaAuth: (() -> Boolean)? = null

    val client = clientBuilder
        .addInterceptor(
            SolverrInterceptor(preferences, cookieJar, ::defaultUserAgentProvider),
        )
        .addInterceptor(
            CloudflareInterceptor(context, cookieJar, ::defaultUserAgentProvider),
        )
        .addInterceptor { chain ->
            val req = chain.request()
            val url = req.url
            val path = url.encodedPath
            val isNoxHost = url.scheme.equals("https", ignoreCase = true) &&
                url.host.equals("projectschicksal.org", ignoreCase = true)
            val cleanedReq = if (isNoxHost && path.startsWith("/api/mihon/")) {
                req.newBuilder()
                    .removeHeader("Cookie")
                    .removeHeader("Origin")
                    .build()
            } else {
                req
            }
            val isProtectedNoxEndpoint = (path.startsWith("/api/mihon/") && !path.startsWith("/api/mihon/v1/auth/")) ||
                path.startsWith("/api/media/") ||
                path.startsWith("/media/") ||
                path.startsWith("/midia/")
            val isSafeNoxApi = isNoxHost && isProtectedNoxEndpoint
            if (!isSafeNoxApi || cleanedReq.header("Authorization") != null) {
                return@addInterceptor chain.proceed(cleanedReq)
            }
            val bearer = projectNoxAuthTokenProvider?.invoke()?.takeIf { it.isNotBlank() }
                ?: return@addInterceptor chain.proceed(cleanedReq)
            val authedReq = cleanedReq.newBuilder()
                .header("Authorization", "Bearer $bearer")
                .build()
            val resp = chain.proceed(authedReq)
            if (resp.code == 401) {
                val refreshed = projectNoxAuthRefreshProvider?.invoke(bearer)?.takeIf { it.isNotBlank() }
                if (refreshed != null) {
                    resp.close()
                    return@addInterceptor chain.proceed(
                        cleanedReq.newBuilder()
                            .header("Authorization", "Bearer $refreshed")
                            .build(),
                    )
                }
            }
            resp
        }
        .build()

    /**
     * @deprecated Since extension-lib 1.5
     */
    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("UNUSED")
    val cloudflareClient: OkHttpClient = client

    fun defaultUserAgentProvider() = preferences.defaultUserAgent.get().trim()
}

/** Headers that carry credentials; logged as `██` when redaction is enabled. */
private val REDACTED_HEADERS = listOf(
    "Authorization",
    "Cookie",
    "Set-Cookie",
    "X-API-Token",
    "X-Auth-Token",
    "Proxy-Authorization",
)
