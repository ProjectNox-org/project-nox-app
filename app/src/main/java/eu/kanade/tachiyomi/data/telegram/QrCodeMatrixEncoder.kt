package eu.kanade.tachiyomi.data.telegram

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, Error Correction Level L, Versions 1–6)
 * so TDLib `tg://login?token=...` links render directly on Compose Canvas with zero extra libs.
 */
object QrCodeMatrixEncoder {

    data class QrMatrix(
        val size: Int,
        val modules: BooleanArray,
    ) {
        fun get(x: Int, y: Int): Boolean = modules[y * size + x]

        override fun equals(other: Any?): Boolean =
            this === other || (other is QrMatrix && size == other.size && modules.contentEquals(other.modules))

        override fun hashCode(): Int = 31 * size + modules.contentHashCode()
    }

    // (version, size, totalDataCodewords, ecCodewordsPerBlock, alignmentCenters)
    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val dataBytes: Int,
        val ecBytes: Int,
        val alignCenter: Int?,
    )

    private val versions = listOf(
        VersionSpec(version = 1, size = 21, dataBytes = 19, ecBytes = 7, alignCenter = null),
        VersionSpec(version = 2, size = 25, dataBytes = 34, ecBytes = 10, alignCenter = 18),
        VersionSpec(version = 3, size = 29, dataBytes = 55, ecBytes = 15, alignCenter = 22),
        VersionSpec(version = 4, size = 33, dataBytes = 80, ecBytes = 20, alignCenter = 26),
        VersionSpec(version = 5, size = 37, dataBytes = 108, ecBytes = 26, alignCenter = 30),
        // Version 6 ECC-L splits into 2 blocks of 68 data + 18 EC bytes
        VersionSpec(version = 6, size = 41, dataBytes = 136, ecBytes = 18, alignCenter = 34),
    )

    fun encode(text: String): QrMatrix {
        val rawBytes = text.toByteArray(Charsets.UTF_8)
        // Byte mode overhead: 4 mode bits + 8 length bits + terminator (up to 4)
        val spec = versions.firstOrNull { 2 + rawBytes.size <= it.dataBytes }
            ?: throw IllegalArgumentException("Payload too large for Versions 1..6 (${rawBytes.size} bytes)")

        val totalBits = spec.dataBytes * 8
        val bitBuf = ArrayList<Int>(totalBits)
        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bitBuf.add((value ushr i) and 1)
            }
        }

        // Byte mode indicator (0100) + 8-bit character count (always 8 bits for Versions 1..9)
        appendBits(0b0100, 4)
        appendBits(rawBytes.size, 8)
        for (b in rawBytes) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        val terminator = minOf(4, totalBits - bitBuf.size)
        appendBits(0, terminator)
        while (bitBuf.size % 8 != 0) bitBuf.add(0)

        val dataCodewords = IntArray(spec.dataBytes)
        var cwIdx = 0
        var i = 0
        while (i < bitBuf.size && cwIdx < dataCodewords.size) {
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or bitBuf[i + b]
            }
            dataCodewords[cwIdx++] = v
            i += 8
        }
        var padToggle = true
        while (cwIdx < dataCodewords.size) {
            dataCodewords[cwIdx++] = if (padToggle) 0xEC else 0x11
            padToggle = !padToggle
        }

        val stream = buildInterleavedStream(spec, dataCodewords)
        val n = spec.size
        val baseModules = BooleanArray(n * n)
        val isFunction = BooleanArray(n * n)

        fun setFunc(x: Int, y: Int, black: Boolean) {
            if (x in 0 until n && y in 0 until n) {
                baseModules[y * n + x] = black
                isFunction[y * n + x] = true
            }
        }

        fun drawFinder(ox: Int, oy: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) {
                    val x = ox + dx
                    val y = oy + dy
                    if (x !in 0 until n || y !in 0 until n) continue
                    val dist = maxOf(kotlin.math.abs(dx - 3), kotlin.math.abs(dy - 3))
                    val dark = dist == 3 || dist <= 1
                    setFunc(x, y, dark && dx in 0..6 && dy in 0..6)
                }
            }
        }

        drawFinder(0, 0)
        drawFinder(n - 7, 0)
        drawFinder(0, n - 7)

        // Timing patterns
        for (k in 8 until n - 8) {
            val bit = (k % 2 == 0)
            setFunc(k, 6, bit)
            setFunc(6, k, bit)
        }

        // Alignment pattern (Versions 2..6 have single center at (alignCenter, alignCenter))
        spec.alignCenter?.let { ac ->
            for (dy in -2..2) {
                for (dx in -2..2) {
                    val d = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(ac + dx, ac + dy, d == 2 || d == 0)
                }
            }
        }

        // Dark module
        setFunc(8, n - 8, true)

        // Reserve format info strips before placing data bits
        for (k in 0..8) {
            if (k != 6) {
                isFunction[8 * n + k] = true
                isFunction[k * n + 8] = true
            }
        }
        for (k in n - 8 until n) {
            isFunction[8 * n + k] = true
        }
        for (k in n - 7 until n) {
            isFunction[k * n + 8] = true
        }

        // Zigzag data placement
        var bitIdx = 0
        var totalStreamBits = stream.size * 8
        var right = n - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until n) {
                val upward = ((right + 1) and 2) == 0
                val y = if (upward) (n - 1 - vert) else vert
                for (j in 0..1) {
                    val x = right - j
                    if (!isFunction[y * n + x] && bitIdx < totalStreamBits) {
                        val b = (stream[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1
                        baseModules[y * n + x] = (b == 1)
                        bitIdx++
                    }
                }
            }
            right -= 2
        }

        // Evaluate all 8 masks and select lowest penalty
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = baseModules
        for (mask in 0 until 8) {
            val masked = baseModules.copyOf()
            applyMask(masked, isFunction, n, mask)
            writeFormatBits(masked, n, mask)
            val pen = penaltyScore(masked, n)
            if (pen < bestPenalty) {
                bestPenalty = pen
                bestMask = mask
                bestGrid = masked
            }
        }
        // Keep bestMask used cleanly
        if (bestMask < 0) error("Impossible mask")
        return QrMatrix(n, bestGrid)
    }

    private fun buildInterleavedStream(spec: VersionSpec, dataCodewords: IntArray): IntArray {
        val blockCount = if (spec.version == 6) 2 else 1
        val blockDataLen = dataCodewords.size / blockCount
        val dataBlocks = Array(blockCount) { b ->
            dataCodewords.copyOfRange(b * blockDataLen, (b + 1) * blockDataLen)
        }
        val ecBlocks = Array(blockCount) { b -> reedSolomonComputeRemainder(dataBlocks[b], spec.ecBytes) }
        val result = IntArray(dataCodewords.size + blockCount * spec.ecBytes)
        var pos = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until blockCount) result[pos++] = dataBlocks[b][i]
        }
        for (i in 0 until spec.ecBytes) {
            for (b in 0 until blockCount) result[pos++] = ecBlocks[b][i]
        }
        return result
    }

    private fun reedSolomonComputeRemainder(data: IntArray, degree: Int): IntArray {
        val gen = IntArray(degree)
        gen[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                gen[j] = gfMul(gen[j], root)
                if (j + 1 < degree) gen[j] = gen[j] xor gen[j + 1]
            }
            root = gfMul(root, 0x02)
        }
        val result = IntArray(degree)
        for (b in data) {
            val factor = b xor result[0]
            System.arraycopy(result, 1, result, 0, degree - 1)
            result[degree - 1] = 0
            for (j in 0 until degree) {
                result[j] = result[j] xor gfMul(gen[j], factor)
            }
        }
        return result
    }

    private fun gfMul(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun applyMask(modules: BooleanArray, isFunction: BooleanArray, n: Int, mask: Int) {
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (isFunction[y * n + x]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    else -> false
                }
                if (invert) modules[y * n + x] = !modules[y * n + x]
            }
        }
    }

    private fun writeFormatBits(modules: BooleanArray, n: Int, mask: Int) {
        // ECC Level L = 01
        val data = (0b01 shl 3) or mask
        var rem = data
        for (i in 0 until 10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412
        for (i in 0..5) modules[8 * n + i] = ((bits ushr i) and 1) != 0
        modules[8 * n + 7] = ((bits ushr 6) and 1) != 0
        modules[8 * n + 8] = ((bits ushr 7) and 1) != 0
        modules[7 * n + 8] = ((bits ushr 8) and 1) != 0
        for (i in 9..14) modules[(14 - i) * n + 8] = ((bits ushr i) and 1) != 0

        for (i in 0..7) modules[(n - 1 - i) * n + 8] = ((bits ushr i) and 1) != 0
        for (i in 8..14) modules[8 * n + (n - 15 + i)] = ((bits ushr i) and 1) != 0
        modules[(n - 8) * n + 8] = true
    }

    private fun penaltyScore(modules: BooleanArray, n: Int): Int {
        var score = 0
        for (y in 0 until n) {
            var runColor = modules[y * n]
            var runLen = 1
            for (x in 1 until n) {
                val c = modules[y * n + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (x in 0 until n) {
            var runColor = modules[x]
            var runLen = 1
            for (y in 1 until n) {
                val c = modules[y * n + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (y in 0 until n - 1) {
            for (x in 0 until n - 1) {
                val c = modules[y * n + x]
                if (c == modules[y * n + x + 1] &&
                    c == modules[(y + 1) * n + x] &&
                    c == modules[(y + 1) * n + x + 1]
                ) {
                    score += 3
                }
            }
        }
        return score
    }
}
