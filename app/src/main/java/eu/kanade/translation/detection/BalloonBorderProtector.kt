package eu.kanade.translation.detection

import java.util.ArrayDeque
import kotlin.math.abs

/**
 * Pure JVM-testable balloon border protection and post-inpaint edge clamping.
 *
 * Uses exterior-connected BFS so structural speech-bubble outlines (dark ink around light bubbles,
 * or bright strokes around dark bubbles) are strictly excluded from the inpainting mask while
 * interior text glyph ink remains 100% erasable.
 */
object BalloonBorderProtector {

    /**
     * Clears structural border pixels from [maskBytes] (0 = keep original, non-zero = inpaint).
     *
     * A border candidate pixel is only protected when it is 4-connected to the patch exterior
     * through border-like pixels, so isolated text strokes floating inside the bubble interior
     * are never mistaken for balloon walls.
     *
     * @return number of mask pixels cleared (protected).
     */
    fun subtractStructuralBalloonBorder(
        rawPixels: IntArray,
        maskBytes: ByteArray,
        width: Int,
        height: Int,
        isLightBubble: Boolean,
        ringLuma: Int = if (isLightBubble) 245 else 20,
    ): Int {
        if (width < 6 || height < 6 || rawPixels.size < width * height || maskBytes.size < width * height) {
            return 0
        }
        val total = width * height
        val isBorderCandidate = BooleanArray(total)
        val darkCutoff = (ringLuma - 72).coerceIn(55, 165)
        val lightCutoff = (ringLuma + 72).coerceIn(95, 225)

        for (i in 0 until total) {
            val px = rawPixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val luma = (r * 299 + g * 587 + b * 114) / 1000
            isBorderCandidate[i] = if (isLightBubble) luma <= darkCutoff else luma >= lightCutoff
        }

        // Seed BFS from patch boundary pixels that lie on structural border strokes (or immediately touch them).
        val protected = BooleanArray(total)
        val queue = ArrayDeque<Int>(width * 2 + height * 2)

        fun trySeed(idx: Int) {
            if (!protected[idx] && isBorderCandidate[idx]) {
                protected[idx] = true
                queue.addLast(idx)
            }
        }

        for (x in 0 until width) {
            trySeed(x)
            trySeed((height - 1) * width + x)
            // Also seed 1px inside so 2px clip margin doesn't disconnect the balloon stroke.
            if (height > 4) {
                trySeed(width + x)
                trySeed((height - 2) * width + x)
            }
        }
        for (y in 0 until height) {
            val row = y * width
            trySeed(row)
            trySeed(row + width - 1)
            if (width > 4) {
                trySeed(row + 1)
                trySeed(row + width - 2)
            }
        }

        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val x = cur % width
            val y = cur / width
            // 8-connectivity follows curved & diagonal comic balloon outlines reliably.
            for (dy in -1..1) {
                val ny = y + dy
                if (ny < 0 || ny >= height) continue
                val nRow = ny * width
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    if (nx < 0 || nx >= width) continue
                    val ni = nRow + nx
                    if (!protected[ni] && isBorderCandidate[ni]) {
                        protected[ni] = true
                        queue.addLast(ni)
                    }
                }
            }
        }

        // Protect a 1px halo directly adjacent to any exterior-connected border stroke so Telea/AOT
        // never blurs/bleeds white or black across the razor-sharp outline.
        var cleared = 0
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val i = row + x
                if (maskBytes[i] == 0.toByte()) continue
                var touchesProtected = protected[i]
                if (!touchesProtected) {
                    if (x > 0 && protected[i - 1]) touchesProtected = true
                    else if (x + 1 < width && protected[i + 1]) touchesProtected = true
                    else if (y > 0 && protected[i - width]) touchesProtected = true
                    else if (y + 1 < height && protected[i + width]) touchesProtected = true
                }
                if (touchesProtected) {
                    maskBytes[i] = 0.toByte()
                    cleared++
                }
            }
        }
        return cleared
    }

    /**
     * BooleanArray overload used by [AotPageInpainter].
     */
    fun subtractStructuralBalloonBorderBoolean(
        rawPixels: IntArray,
        mask: BooleanArray,
        width: Int,
        height: Int,
        isLightBubble: Boolean,
        ringLuma: Int = if (isLightBubble) 245 else 20,
    ): Int {
        if (width < 6 || height < 6 || rawPixels.size < width * height || mask.size < width * height) {
            return 0
        }
        val bytes = ByteArray(width * height) { i -> if (mask[i]) 255.toByte() else 0.toByte() }
        val cleared = subtractStructuralBalloonBorder(rawPixels, bytes, width, height, isLightBubble, ringLuma)
        if (cleared > 0) {
            for (i in mask.indices) {
                if (mask[i] && bytes[i] == 0.toByte()) mask[i] = false
            }
        }
        return cleared
    }

    /**
     * Post-inpaint edge clamp guard for heterogeneous portrait/artwork rings (e.g. SFX over a
     * character's face/nose/hair). Restores original pixels where Telea drifted excessively
     * on non-glyph boundary pixels, preventing blurry smudges over facial linework.
     */
    fun clampPostInpaintArtDrift(
        rawPixels: IntArray,
        outPixels: IntArray,
        maskBytes: ByteArray,
        width: Int,
        height: Int,
        maxChannelDrift: Int = 52,
    ): Int {
        val total = width * height
        if (rawPixels.size < total || outPixels.size < total || maskBytes.size < total) return 0
        var clamped = 0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x
                if (maskBytes[i] == 0.toByte()) continue
                val isBoundary = maskBytes[i - 1] == 0.toByte() ||
                    maskBytes[i + 1] == 0.toByte() ||
                    maskBytes[i - width] == 0.toByte() ||
                    maskBytes[i + width] == 0.toByte()
                if (!isBoundary) continue
                val orig = rawPixels[i]
                val out = outPixels[i]
                val dr = abs(((orig ushr 16) and 0xFF) - ((out ushr 16) and 0xFF))
                val dg = abs(((orig ushr 8) and 0xFF) - ((out ushr 8) and 0xFF))
                val db = abs((orig and 0xFF) - (out and 0xFF))
                if (maxOf(dr, dg, db) > maxChannelDrift) {
                    // Blend gently back toward original art contour instead of hard step.
                    val mr = (((orig ushr 16) and 0xFF) * 3 + ((out ushr 16) and 0xFF)) / 4
                    val mg = (((orig ushr 8) and 0xFF) * 3 + ((out ushr 8) and 0xFF)) / 4
                    val mb = ((orig and 0xFF) * 3 + (out and 0xFF)) / 4
                    outPixels[i] = (out and -0x1000000) or (mr shl 16) or (mg shl 8) or mb
                    clamped++
                }
            }
        }
        return clamped
    }
}
