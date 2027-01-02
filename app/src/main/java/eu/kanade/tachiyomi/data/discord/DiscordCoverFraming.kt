package eu.kanade.tachiyomi.data.discord

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.roundToInt

enum class DiscordCoverMode {
    REMOTE_COVER,
    NOX_LOGO_FALLBACK,
}

enum class DiscordCoverBackdropStyle {
    AMBIENT_BLUR,
    NEUTRAL_DARK,
}

data class DiscordCoverDecision(
    val mode: DiscordCoverMode,
    val assetKeyOrUrl: String,
    val reason: String,
)

data class SquareContainRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val canvasSize: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val aspectPreserved: Boolean get() = width in 1..canvasSize && height in 1..canvasSize
}

/**
 * Resolves cover art privacy and aspect-ratio-preserving 1:1 framing for Discord Rich Presence.
 * Never distorts tall/wide covers or crops faces; uses centered letterbox framing (`AMBIENT_BLUR`
 * or `NEUTRAL_DARK`) or official Nox branding fallback for private/Telegram/local/NSFW items.
 */
object DiscordCoverFraming {

    const val NOX_LOGO_ASSET_KEY = "nox_logo"
    const val NOX_OFFICIAL_LOGO_URL =
        "https://raw.githubusercontent.com/ProjectNox-org/project-nox-app/main/app/src/main/res/drawable-nodpi/ic_nox_large.png"
    const val TARGET_SIZE = 1024

    fun isTelegramPrivateUrl(url: String?): Boolean {
        val clean = url?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return false
        return clean.startsWith("tg://") ||
            clean.startsWith("telegram://") ||
            clean.contains("tg_cloud") ||
            clean.contains("telegram_cache") ||
            clean.contains("api.telegram.org/file/bot")
    }

    fun isPrivateOrLocalCoverUrl(url: String?): Boolean {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return true
        val lower = clean.lowercase()
        if (isTelegramPrivateUrl(clean) ||
            lower.startsWith("nox-cover:") ||
            lower.startsWith("file:") ||
            lower.startsWith("content:") ||
            lower.startsWith("asset:") ||
            lower.startsWith("data:") ||
            lower.startsWith("blob:") ||
            lower.startsWith("javascript:")
        ) {
            return true
        }
        val host = runCatching { java.net.URI(clean).host?.lowercase()?.trim('[', ']') }.getOrNull()
        if (host != null && (
                host == "localhost" ||
                    host.endsWith(".localhost") ||
                    host == "127.0.0.1" ||
                    host == "::1" ||
                    host == "0.0.0.0" ||
                    host.startsWith("127.")
                )
        ) {
            return true
        }
        return false
    }

    fun resolveCoverAsset(
        coverUrl: String?,
        showCover: Boolean,
        isLocalOrPrivate: Boolean,
        isNsfw: Boolean,
        hideNsfw: Boolean,
    ): DiscordCoverDecision {
        if (!showCover) {
            return DiscordCoverDecision(DiscordCoverMode.NOX_LOGO_FALLBACK, NOX_LOGO_ASSET_KEY, "cover_disabled")
        }
        if (isNsfw && hideNsfw) {
            return DiscordCoverDecision(DiscordCoverMode.NOX_LOGO_FALLBACK, NOX_LOGO_ASSET_KEY, "nsfw_hidden")
        }
        val clean = coverUrl?.trim().orEmpty()
        if (isTelegramPrivateUrl(clean)) {
            return DiscordCoverDecision(DiscordCoverMode.NOX_LOGO_FALLBACK, NOX_LOGO_ASSET_KEY, "telegram_private_blocked")
        }
        val isHttps = clean.startsWith("https://", ignoreCase = true)
        if (isLocalOrPrivate || !isHttps || isPrivateOrLocalCoverUrl(clean)) {
            return DiscordCoverDecision(DiscordCoverMode.NOX_LOGO_FALLBACK, NOX_LOGO_ASSET_KEY, "local_or_private")
        }
        return DiscordCoverDecision(DiscordCoverMode.REMOTE_COVER, framePublicCoverUrlToSquare(clean), "public_https_cover")
    }

    /**
     * Wraps public portrait/landscape cover URLs through a 1:1 square letterbox container so
     * Discord Rich Presence displays crisp uncropped covers instead of slicing top/bottom off.
     */
    fun framePublicCoverUrlToSquare(url: String): String {
        val clean = url.trim()
        val lower = clean.lowercase()
        if (clean.isBlank() ||
            lower.startsWith("mp:") ||
            lower.contains("wsrv.nl/") ||
            lower.contains("projectnox-org/project-nox-app") ||
            lower.contains("127.0.0.1") ||
            lower.contains("localhost") ||
            lower.contains("[::1]") ||
            lower.startsWith("nox-cover:") ||
            lower.startsWith("file:") ||
            lower.startsWith("content:") ||
            lower.startsWith("data:") ||
            isTelegramPrivateUrl(clean)
        ) {
            return clean
        }
        val encoded = runCatching { URLEncoder.encode(clean, "UTF-8") }.getOrDefault(clean)
        return "https://wsrv.nl/?url=$encoded&w=$TARGET_SIZE&h=$TARGET_SIZE&fit=contain&cbg=0F1117&output=webp"
    }

    /**
     * Computes exact centered aspect-ratio-preserving bounds inside a [targetSize]x[targetSize]
     * square frame (matching Discord Rich Presence 1:1 asset slots without cropping or stretching).
     */
    fun computeContainedRect(
        srcWidth: Int,
        srcHeight: Int,
        targetSize: Int = TARGET_SIZE,
        innerPaddingRatio: Float = 0.04f,
    ): SquareContainRect {
        val safeTarget = targetSize.coerceAtLeast(64)
        val w = srcWidth.coerceAtLeast(1).toFloat()
        val h = srcHeight.coerceAtLeast(1).toFloat()
        val usable = safeTarget * (1f - 2f * innerPaddingRatio.coerceIn(0f, 0.25f))
        val scale = minOf(usable / w, usable / h)
        val outW = (w * scale).roundToInt().coerceIn(1, safeTarget)
        val outH = (h * scale).roundToInt().coerceIn(1, safeTarget)
        val left = (safeTarget - outW) / 2
        val top = (safeTarget - outH) / 2
        return SquareContainRect(
            left = left,
            top = top,
            right = left + outW,
            bottom = top + outH,
            canvasSize = safeTarget,
        )
    }

    /**
     * Renders a centered, proportionally scaled 1:1 (`1024x1024` default) cover using either
     * a soft blurred ambient cover backdrop (`AMBIENT_BLUR`) or dark slate letterbox (`NEUTRAL_DARK`),
     * preserving the full cover with 4% safe padding.
     */
    fun frameBitmapToSquare(
        source: Bitmap,
        targetSize: Int = TARGET_SIZE,
        backdropStyle: DiscordCoverBackdropStyle = DiscordCoverBackdropStyle.AMBIENT_BLUR,
        backdropColor: Int = Color.rgb(18, 20, 28),
    ): Bitmap {
        val rect = computeContainedRect(source.width, source.height, targetSize)
        val out = Bitmap.createBitmap(rect.canvasSize, rect.canvasSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        if (backdropStyle == DiscordCoverBackdropStyle.AMBIENT_BLUR && source.width >= 4 && source.height >= 4) {
            val cropScale = max(
                rect.canvasSize.toFloat() / source.width.toFloat(),
                rect.canvasSize.toFloat() / source.height.toFloat(),
            )
            val cropW = rect.canvasSize / cropScale
            val cropH = rect.canvasSize / cropScale
            val srcX = ((source.width - cropW) * 0.5f).roundToInt().coerceIn(0, source.width - 1)
            val srcY = ((source.height - cropH) * 0.5f).roundToInt().coerceIn(0, source.height - 1)
            val cropped = Bitmap.createBitmap(
                source,
                srcX,
                srcY,
                cropW.roundToInt().coerceIn(1, source.width - srcX),
                cropH.roundToInt().coerceIn(1, source.height - srcY),
            )
            // Multi-pass separable box blur at 128x128 produces smooth Gaussian-like bokeh with zero stair-stepping
            val blurSize = 128
            val small = Bitmap.createScaledBitmap(cropped, blurSize, blurSize, true)
            cropped.recycle()
            applySeparableBoxBlur(small, radius = 12, passes = 3)
            val blurredFull = Bitmap.createScaledBitmap(small, rect.canvasSize, rect.canvasSize, true)
            small.recycle()
            canvas.drawBitmap(blurredFull, 0f, 0f, paint)
            blurredFull.recycle()

            val scrim = Paint().apply {
                color = Color.argb(132, 10, 12, 18)
                style = Paint.Style.FILL
            }
            canvas.drawRect(0f, 0f, rect.canvasSize.toFloat(), rect.canvasSize.toFloat(), scrim)
        } else {
            canvas.drawColor(backdropColor)
        }

        val dstRect = RectF(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat())
        val cornerRadius = (rect.canvasSize * 0.022f).coerceIn(8f, 24f)
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(128, 0, 0, 0)
            style = Paint.Style.FILL
        }
        val shadowRect = RectF(dstRect.left + 6f, dstRect.top + 10f, dstRect.right + 6f, dstRect.bottom + 14f)
        canvas.drawRoundRect(shadowRect, cornerRadius, cornerRadius, shadowPaint)

        canvas.save()
        val clip = Path().apply { addRoundRect(dstRect, cornerRadius, cornerRadius, Path.Direction.CW) }
        canvas.clipPath(clip)
        canvas.drawBitmap(
            source,
            Rect(0, 0, source.width, source.height),
            dstRect,
            paint,
        )
        canvas.restore()
        return out
    }

    private fun applySeparableBoxBlur(bitmap: Bitmap, radius: Int, passes: Int) {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        val tmp = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val window = radius * 2 + 1
        repeat(passes) {
            for (y in 0 until h) {
                val off = y * w
                var sr = 0; var sg = 0; var sb = 0
                for (dx in -radius..radius) {
                    val p = pixels[off + dx.coerceIn(0, w - 1)]
                    sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p)
                }
                for (x in 0 until w) {
                    tmp[off + x] = Color.rgb(sr / window, sg / window, sb / window)
                    val outP = pixels[off + (x - radius).coerceIn(0, w - 1)]
                    val inP = pixels[off + (x + radius + 1).coerceIn(0, w - 1)]
                    sr += Color.red(inP) - Color.red(outP)
                    sg += Color.green(inP) - Color.green(outP)
                    sb += Color.blue(inP) - Color.blue(outP)
                }
            }
            for (x in 0 until w) {
                var sr = 0; var sg = 0; var sb = 0
                for (dy in -radius..radius) {
                    val p = tmp[dy.coerceIn(0, h - 1) * w + x]
                    sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p)
                }
                for (y in 0 until h) {
                    pixels[y * w + x] = Color.rgb(sr / window, sg / window, sb / window)
                    val outP = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                    val inP = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                    sr += Color.red(inP) - Color.red(outP)
                    sg += Color.green(inP) - Color.green(outP)
                    sb += Color.blue(inP) - Color.blue(outP)
                }
            }
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }
}

