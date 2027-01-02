package eu.kanade.tachiyomi.data.discord

import android.app.Activity
import android.content.Context

enum class DiscordSocialSdkStatus {
    NOT_LINKED,
    READY_AWAITING_APP_ID,
    READY_WITH_OFFICIAL_APP_ID,
}

data class DiscordSocialSdkDiagnostic(
    val status: DiscordSocialSdkStatus,
    val installedDiscordPackage: String?,
    val hasOfficialAppId: Boolean,
    val isAarLinked: Boolean,
    val isNativeJniLinked: Boolean,
    val detectedClasses: List<String>,
    val missingComponents: List<String>,
) {
    val summaryPtBr: String
        get() = when {
            isAarLinked && isNativeJniLinked && hasOfficialAppId && installedDiscordPackage != null ->
                "Social SDK oficial pronto ($installedDiscordPackage)"
            isAarLinked && isNativeJniLinked && hasOfficialAppId ->
                "Social SDK vinculado (instale o app Discord oficial)"
            missingComponents.isNotEmpty() ->
                "Social SDK pendente: ausente ${missingComponents.joinToString(", ")}"
            else ->
                "Social SDK oficial não vinculado nesta build"
        }
}

/**
 * Abstraction layer for the official Discord Social SDK (Android AAR `discord_partner_sdk.aar`,
 * distributed exclusively via the Discord Developer Portal — not published on Maven Central).
 *
 * Inspects real official classes (`DiscordSocialSdkInit`, `AuthenticationActivity`, `Client`),
 * native library availability, official Application ID, and installed Discord package honestly
 * at runtime, without user-token scraping or selfbots.
 */
object DiscordSocialSdkBridge {

    internal val SOCIAL_SDK_CLASS_CANDIDATES = listOf(
        "com.discord.socialsdk.DiscordSocialSdkInit",
        "com.discord.socialsdk.AuthenticationActivity",
        "com.discord.socialsdk.Client",
    )
    private const val INIT_CLASS = "com.discord.socialsdk.DiscordSocialSdkInit"
    private const val NATIVE_LIB_NAME = "discord_partner_sdk"

    fun detectLinkedClasses(
        classLoader: ClassLoader? = DiscordSocialSdkBridge::class.java.classLoader,
    ): List<String> = SOCIAL_SDK_CLASS_CANDIDATES.filter { className ->
        runCatching {
            Class.forName(className, false, classLoader)
            true
        }.getOrDefault(false)
    }

    fun isSocialSdkArtifactLinked(): Boolean = detectLinkedClasses().isNotEmpty()

    fun isNativeLibraryAvailable(): Boolean = runCatching {
        System.loadLibrary(NATIVE_LIB_NAME)
        true
    }.getOrDefault(false)

    /**
     * Passes the host Android [Activity] to `DiscordSocialSdkInit.setEngineActivity(activity)` when
     * the official `discord_partner_sdk.aar` is linked in this build. Returns `false` safely when
     * the AAR is absent.
     */
    fun initializeIfAvailable(activity: Activity): Boolean = runCatching {
        val initClass = Class.forName(INIT_CLASS, true, activity.classLoader)
        val method = initClass.getMethod("setEngineActivity", Activity::class.java)
        method.invoke(null, activity)
        true
    }.getOrDefault(false)

    fun diagnose(
        installedDiscordPackage: String?,
        applicationId: String,
        detectedClasses: List<String>,
        isNativeJniLinked: Boolean,
    ): DiscordSocialSdkDiagnostic {
        val officialAppInstalled = !installedDiscordPackage.isNullOrBlank()
        val hasAppId = DiscordOAuthClient.isValidApplicationId(applicationId)
        val isAarLinked = detectedClasses.isNotEmpty()
        val missing = buildList {
            if (!isAarLinked) add("discord_partner_sdk.aar")
            if (!isNativeJniLinked) add("lib$NATIVE_LIB_NAME.so")
            if (!hasAppId) add("DISCORD_APPLICATION_ID")
            if (!officialAppInstalled) add("app Discord oficial")
        }
        val status = when {
            isAarLinked && isNativeJniLinked && hasAppId && officialAppInstalled ->
                DiscordSocialSdkStatus.READY_WITH_OFFICIAL_APP_ID
            isAarLinked && isNativeJniLinked && hasAppId ->
                DiscordSocialSdkStatus.READY_AWAITING_APP_ID
            else -> DiscordSocialSdkStatus.NOT_LINKED
        }
        return DiscordSocialSdkDiagnostic(
            status = status,
            installedDiscordPackage = installedDiscordPackage,
            hasOfficialAppId = hasAppId,
            isAarLinked = isAarLinked,
            isNativeJniLinked = isNativeJniLinked,
            detectedClasses = detectedClasses,
            missingComponents = missing,
        )
    }

    fun diagnose(context: Context, applicationId: String): DiscordSocialSdkDiagnostic {
        val installedPkg = runCatching { DiscordAppDetector.detectInstalledPackage(context) }.getOrNull()
        val classes = detectLinkedClasses(context.classLoader)
        val nativeLinked = classes.isNotEmpty() && isNativeLibraryAvailable()
        return diagnose(
            installedDiscordPackage = installedPkg,
            applicationId = applicationId,
            detectedClasses = classes,
            isNativeJniLinked = nativeLinked,
        )
    }

    fun inspectStatus(context: Context, applicationId: String): DiscordSocialSdkStatus =
        diagnose(context, applicationId).status
}
