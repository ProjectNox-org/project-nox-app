package eu.kanade.translation.recognizer

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Geometric compartment separation for figure-8, connected, curved-divider, unequal-size,
 * and 3+ multi-lobe speech balloons.
 *
 * Combines valley-locked 1D pinch detection (preventing far outer-dome tips of a second
 * balloon from overwriting the true waist cut) with a 2D Chamfer Distance-Transform
 * marker-controlled watershed + island cleanup adapted from Cronos (`6645ff3`).
 */
internal object ConnectedBubblePartitioner {

    data class HalfPlaneCut(
        val px: Float,
        val py: Float,
        val ux: Float,
        val uy: Float,
    )

    data class SeedCluster(
        val label: Int,
        val boxes: List<IntArray>,
    )

    /**
     * Scans outward from [startCoord] toward [limitCoord] (step = -1 or +1) looking for a true
     * local waist minimum strictly followed by a second wider lobe before stopping. Once the
     * second lobe expands >= 1.32x the waist and begins tapering back down, scanning terminates
     * immediately so the outer tip of lobe 2 can never overwrite [minPos].
     */
    fun scanValleyLockedPinch(
        spans: IntArray,
        startCoord: Int,
        limitCoord: Int,
        step: Int,
        ownLobeMax: Int,
    ): Int? {
        if (ownLobeMax <= 12 || step == 0) return null
        val n = spans.size
        var minSpan = ownLobeMax
        var minPos = startCoord
        var foundPinch = false
        var expandingSecondLobe = false
        var secondLobePeak = 0

        var c = startCoord
        while (if (step < 0) c >= limitCoord else c <= limitCoord) {
            if (c !in 0 until n) break
            val s = spans[c]
            if (!expandingSecondLobe) {
                if (s < minSpan) {
                    minSpan = s
                    minPos = c
                    foundPinch = s <= ownLobeMax * 0.68f
                } else if (foundPinch && abs(c - minPos) >= 3 && s >= max(14, (minSpan * 1.32f).roundToInt())) {
                    expandingSecondLobe = true
                    secondLobePeak = s
                }
            } else {
                if (s > secondLobePeak) {
                    secondLobePeak = s
                } else if (s < secondLobePeak * 0.80f) {
                    // Entered far outer taper of the second balloon — lock and stop immediately.
                    break
                }
            }
            c += step
        }

        if (!foundPinch || !expandingSecondLobe) return null
        val minLobe = min(ownLobeMax, secondLobePeak)
        if (minLobe <= 0 || minSpan > minLobe * 0.68f) return null
        return minPos
    }

    /**
     * Partitions [connected] (w * h boolean foreground mask) across all seed clusters using
     * a 2-pass Chamfer (3,4) integer Distance Transform and multi-seed descending-distance
     * watershed. Keeps only label 1 (own cluster) pixels that remain 4-connected to own seeds,
     * pruning detached micro-islands across curved necks (Cronos `6645ff3` strategy).
     *
     * @return true if [connected] was cleanly narrowed to label 1; false otherwise.
     */
    fun partitionByDistanceWatershed(
        connected: BooleanArray,
        w: Int,
        h: Int,
        ownBounds: List<IntArray>,
        peerClusters: List<List<IntArray>>,
        left: Int,
        top: Int,
    ): Boolean {
        if (w < 6 || h < 6 || peerClusters.isEmpty() || ownBounds.isEmpty()) return false
        val size = w * h
        val dist = IntArray(size) { i -> if (connected[i]) 1_000_000 else 0 }

        // Pass 1: top-left -> bottom-right Chamfer (3, 4)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                if (dist[idx] == 0) continue
                var d = dist[idx]
                if (x > 0) d = min(d, dist[idx - 1] + 3)
                if (y > 0) d = min(d, dist[idx - w] + 3)
                if (x > 0 && y > 0) d = min(d, dist[idx - w - 1] + 4)
                if (x + 1 < w && y > 0) d = min(d, dist[idx - w + 1] + 4)
                dist[idx] = d
            }
        }
        // Pass 2: bottom-right -> top-left Chamfer (3, 4)
        var maxDist = 0
        for (y in h - 1 downTo 0) {
            val row = y * w
            for (x in w - 1 downTo 0) {
                val idx = row + x
                if (dist[idx] == 0) continue
                var d = dist[idx]
                if (x + 1 < w) d = min(d, dist[idx + 1] + 3)
                if (y + 1 < h) d = min(d, dist[idx + w] + 3)
                if (x + 1 < w && y + 1 < h) d = min(d, dist[idx + w + 1] + 4)
                if (x > 0 && y + 1 < h) d = min(d, dist[idx + w - 1] + 4)
                dist[idx] = d
                if (d < 1_000_000 && d > maxDist) maxDist = d
            }
        }
        if (maxDist <= 0) return false

        val labels = IntArray(size) // 0 = unassigned
        val clusterCount = 1 + peerClusters.size
        val seedPeakDist = IntArray(clusterCount + 1) { 12 }
        // Normalized Chamfer priority bucket [0..512] equalizes large and small unequal lobes
        // so giant chamber 1 cannot overrun small chamber 2 across a pinched saddle neck.
        val normScale = 256
        val maxBucket = 512
        val buckets = Array<ArrayList<Int>?>(maxBucket + 1) { null }
        fun push(idx: Int, label: Int) {
            val peak = seedPeakDist[label].coerceAtLeast(12)
            val norm = ((dist[idx] * normScale) / peak).coerceIn(0, maxBucket)
            var list = buckets[norm]
            if (list == null) {
                list = ArrayList()
                buckets[norm] = list
            }
            list.add(idx)
        }

        var ownSeedCount = 0
        var peerSeedCount = 0
        fun computeSeedPeakDist(boxes: List<IntArray>): Int {
            var peak = 12
            for (b in boxes) {
                val bx0 = (b[0] - left).coerceIn(0, w - 1)
                val bx1 = (b[2] - left).coerceIn(bx0, w - 1)
                val by0 = (b[1] - top).coerceIn(0, h - 1)
                val by1 = (b[3] - top).coerceIn(by0, h - 1)
                val stepX = max(1, (bx1 - bx0) / 5)
                val stepY = max(1, (by1 - by0) / 5)
                for (ry in by0..by1 step stepY) {
                    for (rx in bx0..bx1 step stepX) {
                        val idx = ry * w + rx
                        if (connected[idx] && dist[idx] < 1_000_000 && dist[idx] > peak) {
                            peak = dist[idx]
                        }
                    }
                }
                val cx = ((bx0 + bx1) / 2).coerceIn(0, w - 1)
                val cy = ((by0 + by1) / 2).coerceIn(0, h - 1)
                val cIdx = cy * w + cx
                if (connected[cIdx] && dist[cIdx] < 1_000_000 && dist[cIdx] > peak) {
                    peak = dist[cIdx]
                }
            }
            return peak
        }

        seedPeakDist[1] = computeSeedPeakDist(ownBounds)
        peerClusters.forEachIndexed { i, boxes ->
            seedPeakDist[i + 2] = computeSeedPeakDist(boxes)
        }

        fun seedBoxes(boxes: List<IntArray>, label: Int): Int {
            var count = 0
            for (b in boxes) {
                val bx0 = (b[0] - left).coerceIn(0, w - 1)
                val bx1 = (b[2] - left).coerceIn(bx0, w - 1)
                val by0 = (b[1] - top).coerceIn(0, h - 1)
                val by1 = (b[3] - top).coerceIn(by0, h - 1)
                val stepX = max(1, (bx1 - bx0) / 5)
                val stepY = max(1, (by1 - by0) / 5)
                for (ry in by0..by1 step stepY) {
                    for (rx in bx0..bx1 step stepX) {
                        val idx = ry * w + rx
                        if (connected[idx] && labels[idx] == 0) {
                            labels[idx] = label
                            push(idx, label)
                            count++
                        }
                    }
                }
                val cx = ((bx0 + bx1) / 2).coerceIn(0, w - 1)
                val cy = ((by0 + by1) / 2).coerceIn(0, h - 1)
                val cIdx = cy * w + cx
                if (connected[cIdx] && labels[cIdx] == 0) {
                    labels[cIdx] = label
                    push(cIdx, label)
                    count++
                }
            }
            return count
        }

        ownSeedCount = seedBoxes(ownBounds, 1)
        peerClusters.forEachIndexed { i, boxes ->
            peerSeedCount += seedBoxes(boxes, i + 2)
        }
        if (ownSeedCount == 0 || peerSeedCount == 0) return false

        // Pop from highest normalized basin depth down to 0: unequal bubbles drain proportionally and meet at the neck.
        for (bucket in maxBucket downTo 0) {
            val list = buckets[bucket] ?: continue
            var i = 0
            while (i < list.size) {
                val idx = list[i++]
                val lbl = labels[idx]
                val rx = idx % w
                val ry = idx / w
                val peak = seedPeakDist[lbl].coerceAtLeast(12)

                fun spread(nx: Int, ny: Int) {
                    if (nx !in 0 until w || ny !in 0 until h) return
                    val nIdx = ny * w + nx
                    if (!connected[nIdx] || labels[nIdx] != 0) return
                    labels[nIdx] = lbl
                    val nd = ((dist[nIdx] * normScale) / peak).coerceIn(0, maxBucket)
                    if (nd >= bucket) {
                        // Still inside or deeper in same basin — expand immediately in same wave
                        list.add(nIdx)
                    } else {
                        push(nIdx, lbl)
                    }
                }

                spread(rx - 1, ry)
                spread(rx + 1, ry)
                spread(rx, ry - 1)
                spread(rx, ry + 1)
            }
            buckets[bucket] = null
        }

        // Re-verify 4-connected main island from ownSeeds (prune any detached sub-island)
        val filtered = BooleanArray(size)
        val q = IntArray(size)
        var head = 0
        var tail = 0
        for (idx in 0 until size) {
            if (labels[idx] == 1 && isInsideAnySeedBox(idx % w, idx / w, ownBounds, left, top)) {
                filtered[idx] = true
                q[tail++] = idx
                break
            }
        }
        // Seed all own seed positions labeled 1
        head = 0
        tail = 0
        for (b in ownBounds) {
            val bx0 = (b[0] - left).coerceIn(0, w - 1)
            val bx1 = (b[2] - left).coerceIn(bx0, w - 1)
            val by0 = (b[1] - top).coerceIn(0, h - 1)
            val by1 = (b[3] - top).coerceIn(by0, h - 1)
            for (ry in by0..by1 step max(1, (by1 - by0) / 4)) {
                for (rx in bx0..bx1 step max(1, (bx1 - bx0) / 4)) {
                    val idx = ry * w + rx
                    if (labels[idx] == 1 && !filtered[idx]) {
                        filtered[idx] = true
                        q[tail++] = idx
                    }
                }
            }
        }
        while (head < tail) {
            val idx = q[head++]
            val rx = idx % w
            val ry = idx / w
            fun pushOwn(nx: Int, ny: Int) {
                if (nx !in 0 until w || ny !in 0 until h) return
                val nIdx = ny * w + nx
                if (labels[nIdx] == 1 && !filtered[nIdx]) {
                    filtered[nIdx] = true
                    q[tail++] = nIdx
                }
            }
            pushOwn(rx - 1, ry)
            pushOwn(rx + 1, ry)
            pushOwn(rx, ry - 1)
            pushOwn(rx, ry + 1)
        }

        if (tail < 16) return false
        System.arraycopy(filtered, 0, connected, 0, size)
        return true
    }

    /**
     * Groups peer OCR bounding boxes that sit inside [connected] and outside [ownBounds]
     * into distinct spatial clusters (so 3+ connected balloons get independent watershed labels).
     */
    fun clusterPeerSeedBoxes(
        connected: BooleanArray,
        w: Int,
        h: Int,
        left: Int,
        top: Int,
        ownBounds: List<IntArray>,
        allTextBounds: List<IntArray>,
        symHeightPx: Float,
    ): List<List<IntArray>> {
        val ownMinDist = max(8f, symHeightPx * 1.15f)
        val ownCx = ownBounds.map { (it[0] + it[2]) * 0.5f - left }.average().toFloat()
        val ownCy = ownBounds.map { (it[1] + it[3]) * 0.5f - top }.average().toFloat()

        val peerBoxes = allTextBounds.filter { tb ->
            val bx0 = tb[0] - left
            val by0 = tb[1] - top
            val bx1 = tb[2] - left
            val by1 = tb[3] - top
            if (bx1 < 0 || by1 < 0 || bx0 >= w || by0 >= h) return@filter false
            val overlapsSelf = ownBounds.any { ob ->
                bx0 <= ob[2] - left + 4 && bx1 >= ob[0] - left - 4 &&
                    by0 <= ob[3] - top + 4 && by1 >= ob[1] - top - 4
            }
            if (overlapsSelf) return@filter false
            val px = ((bx0 + bx1) * 0.5f).roundToInt().coerceIn(0, w - 1)
            val py = ((by0 + by1) * 0.5f).roundToInt().coerceIn(0, h - 1)
            if (!connected[py * w + px]) return@filter false
            kotlin.math.hypot(px - ownCx, py - ownCy) >= ownMinDist
        }
        if (peerBoxes.isEmpty()) return emptyList()

        // Union-find clusters for peer boxes belonging to distinct peer bubbles
        val n = peerBoxes.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        fun union(a: Int, b: Int) {
            val ra = find(a); val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        val maxSameParagraphGap = max(14f, symHeightPx * 1.9f)
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val a = peerBoxes[i]
                val b = peerBoxes[j]
                val hGap = max(0, max(a[0], b[0]) - min(a[2], b[2])).toFloat()
                val vGap = max(0, max(a[1], b[1]) - min(a[3], b[3])).toFloat()
                val hOverlap = max(0, min(a[2], b[2]) - max(a[0], b[0])).toFloat()
                val minW = max(1, min(a[2] - a[0], b[2] - b[0])).toFloat()
                if (vGap <= maxSameParagraphGap &&
                    (hOverlap / minW >= 0.25f || hGap <= maxSameParagraphGap) &&
                    !hasInteriorDividerOrPinch(connected, w, h, left, top, a, b)
                ) {
                    union(i, j)
                }
            }
        }
        val grouped = LinkedHashMap<Int, MutableList<IntArray>>()
        for (i in 0 until n) {
            grouped.getOrPut(find(i)) { mutableListOf() }.add(peerBoxes[i])
        }
        return grouped.values.toList()
    }

    /**
     * Splits an OCR line that visually bridges across a dark outline divider or pinch gap
     * between two side-by-side speech bubbles (Cronos `partir_linhas_de_dois_baloes`), so each
     * bubble compartment owns its own portion of the phrase.
     */
    fun splitHorizontallyBridgedOcrBlocks(
        blocks: List<OcrTextBlock>,
        bitmap: android.graphics.Bitmap,
        pageWidth: Int,
        pageHeight: Int,
    ): List<OcrTextBlock> {
        if (blocks.isEmpty() || bitmap.width <= 4 || bitmap.height <= 4) return blocks
        val scaleX = bitmap.width.toFloat() / pageWidth.coerceAtLeast(1)
        val scaleY = bitmap.height.toFloat() / pageHeight.coerceAtLeast(1)
        val out = ArrayList<OcrTextBlock>(blocks.size + 2)

        for (blk in blocks) {
            val clean = blk.text.trim()
            val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val cjkUnspaced = words.size == 1 && clean.length >= 4 && clean.any(::isCjkOrHangul)
            if ((words.size < 2 && !cjkUnspaced) || blk.width < blk.height * 1.4f || kotlin.math.abs(blk.angle) >= 20f) {
                out += blk
                continue
            }
            val bx0 = (blk.x * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
            val by0 = (blk.y * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
            val bx1 = ((blk.x + blk.width) * scaleX).roundToInt().coerceIn(bx0 + 1, bitmap.width)
            val by1 = ((blk.y + blk.height) * scaleY).roundToInt().coerceIn(by0 + 1, bitmap.height)
            val bw = bx1 - bx0
            val bh = by1 - by0
            if (bw < 24 || bh < 6) {
                out += blk
                continue
            }

            // Look for an interior column band [0.18..0.82] containing a contiguous dark ink divider
            // that ALSO continues outside the OCR box vertically (above by0 and below by1) and
            // contrasts with background fill — preventing vertical letter stems ('l', 'I', '!', Hangul 'ㅣ')
            // or word spaces in dark bubbles from ever triggering a false split.
            val extPadY = max(6, (bh * 0.25f).roundToInt())
            val extTop = (by0 - extPadY).coerceAtLeast(0)
            val extBot = (by1 + extPadY).coerceAtMost(bitmap.height)
            val extH = extBot - extTop
            val rowPixels = IntArray(bw * extH)
            bitmap.getPixels(rowPixels, 0, bw, bx0, extTop, bw, extH)
            val relTop = by0 - extTop
            val relBot = relTop + bh
            // Estimate dominant bright/dark interior background from box corners
            val cornerBg = estimateCornerBackgroundLum(rowPixels, bw, extH, relTop, relBot - 1)
            if (cornerBg < 110) {
                // Dark-filled bubbles use white/bright lettering: never split on dark word-gap columns.
                out += blk
                continue
            }
            val colDarkRatio = FloatArray(bw)
            val colTopExtDark = FloatArray(bw)
            val colBotExtDark = FloatArray(bw)
            val topExtLen = (relTop - 1).coerceAtLeast(0)
            val botExtLen = (extH - (relBot + 1)).coerceAtLeast(0)
            for (x in 0 until bw) {
                var dark = 0
                for (y in relTop until relBot) {
                    val px = rowPixels[y * bw + x]
                    val lum = ((px ushr 16 and 0xff) * 299 + (px ushr 8 and 0xff) * 587 + (px and 0xff) * 114) / 1000
                    if (lum < 105) dark++
                }
                colDarkRatio[x] = dark.toFloat() / bh

                if (topExtLen >= 3) {
                    var tDark = 0
                    for (y in 0 until topExtLen) {
                        val px = rowPixels[y * bw + x]
                        val lum = ((px ushr 16 and 0xff) * 299 + (px ushr 8 and 0xff) * 587 + (px and 0xff) * 114) / 1000
                        if (lum < 115) tDark++
                    }
                    colTopExtDark[x] = tDark.toFloat() / topExtLen
                }
                if (botExtLen >= 3) {
                    var bDark = 0
                    for (y in (relBot + 1) until extH) {
                        val px = rowPixels[y * bw + x]
                        val lum = ((px ushr 16 and 0xff) * 299 + (px ushr 8 and 0xff) * 587 + (px and 0xff) * 114) / 1000
                        if (lum < 115) bDark++
                    }
                    colBotExtDark[x] = bDark.toFloat() / botExtLen
                }
            }

            val searchL = (bw * 0.18f).roundToInt().coerceAtLeast(3)
            val searchR = (bw * 0.82f).roundToInt().coerceAtMost(bw - 4)
            var bestCutX = -1
            var bestScore = 0f
            for (x in searchL..searchR) {
                if (colDarkRatio[x] < 0.72f) continue
                val continuesOutside = (topExtLen < 3 || colTopExtDark[x] >= 0.45f) &&
                    (botExtLen < 3 || colBotExtDark[x] >= 0.45f)
                if (!continuesOutside) continue
                val leftClear = (max(0, x - 4) until x).any { colDarkRatio[it] < 0.25f }
                val rightClear = ((x + 1)..min(bw - 1, x + 4)).any { colDarkRatio[it] < 0.25f }
                if (leftClear && rightClear) {
                    val score = colDarkRatio[x] + 0.5f
                    if (score > bestScore) {
                        bestScore = score
                        bestCutX = x
                    }
                }
            }
            // Also detect a white pinched figure-8 waist between two adjacent bright chambers
            // (no interior ink stroke, just dark outer bubble walls closing in above & below an inter-word gap)
            if (bestCutX < 0 && words.size >= 2 && topExtLen >= 4 && botExtLen >= 4) {
                var pinchX = -1
                var pinchExtDark = 0f
                for (x in searchL..searchR) {
                    if (colDarkRatio[x] > 0.14f) continue
                    val leftDark = (max(0, x - 4)..x).maxOf { colTopExtDark[it] + colBotExtDark[it] }
                    val extPinch = colTopExtDark[x] + colBotExtDark[x]
                    if (colTopExtDark[x] >= 0.50f && colBotExtDark[x] >= 0.50f && leftDark > pinchExtDark) {
                        pinchExtDark = extPinch
                        pinchX = x
                    }
                }
                if (pinchX >= 0) {
                    val leftChamberOpen = (0 until pinchX - 2).any { colTopExtDark[it] < 0.25f && colBotExtDark[it] < 0.25f }
                    val rightChamberOpen = ((pinchX + 3) until bw).any { colTopExtDark[it] < 0.25f && colBotExtDark[it] < 0.25f }
                    if (leftChamberOpen && rightChamberOpen) {
                        bestCutX = pinchX
                    }
                }
            }

            if (bestCutX < 0) {
                out += blk
                continue
            }

            // Split words or unspaced CJK characters proportionally at cutFrac
            val cutFrac = (bestCutX.toFloat() / bw).coerceIn(0.20f, 0.80f)
            val (leftText, rightText) = splitTextAtFraction(words, clean, cutFrac)
            if (leftText.isBlank() || rightText.isBlank()) {
                out += blk
                continue
            }
            val splitPageX = blk.x + blk.width * cutFrac
            val gapPad = max(2f, blk.symbolWidth * 0.35f)
            val leftW = (splitPageX - blk.x - gapPad).coerceAtLeast(8f)
            val rightX = (splitPageX + gapPad).coerceAtMost(blk.x + blk.width - 8f)
            val rightW = (blk.x + blk.width - rightX).coerceAtLeast(8f)
            out += blk.copy(text = leftText, width = leftW)
            out += blk.copy(text = rightText, x = rightX, width = rightW)
        }
        return out
    }

    /**
     * Splits an OCR block that accidentally spans a dark horizontal divider between two vertically
     * stacked speech balloons so top and bottom balloons receive separate regions and translations.
     */
    fun splitVerticallyBridgedOcrBlocks(
        blocks: List<OcrTextBlock>,
        bitmap: android.graphics.Bitmap,
        pageWidth: Int,
        pageHeight: Int,
    ): List<OcrTextBlock> {
        if (blocks.isEmpty() || bitmap.width <= 4 || bitmap.height <= 4) return blocks
        val scaleX = bitmap.width.toFloat() / pageWidth.coerceAtLeast(1)
        val scaleY = bitmap.height.toFloat() / pageHeight.coerceAtLeast(1)
        val out = ArrayList<OcrTextBlock>(blocks.size + 2)

        for (blk in blocks) {
            val clean = blk.text.trim()
            val lines = clean.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val cjkUnspaced = words.size == 1 && clean.length >= 4 && clean.any(::isCjkOrHangul)
            if ((lines.size < 2 && words.size < 2 && !cjkUnspaced) || kotlin.math.abs(blk.angle) >= 20f) {
                out += blk
                continue
            }
            val bx0 = (blk.x * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
            val by0 = (blk.y * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
            val bx1 = ((blk.x + blk.width) * scaleX).roundToInt().coerceIn(bx0 + 1, bitmap.width)
            val by1 = ((blk.y + blk.height) * scaleY).roundToInt().coerceIn(by0 + 1, bitmap.height)
            val bw = bx1 - bx0
            val bh = by1 - by0
            val minBridgeHeightPx = max(24, (blk.symbolHeight * scaleY * 1.9f).roundToInt())
            if (bw < 16 || bh < minBridgeHeightPx) {
                out += blk
                continue
            }

            val extPadX = max(6, (bw * 0.15f).roundToInt())
            val extLeft = (bx0 - extPadX).coerceAtLeast(0)
            val extRight = (bx1 + extPadX).coerceAtMost(bitmap.width)
            val extW = extRight - extLeft
            val boxPixels = IntArray(extW * bh)
            bitmap.getPixels(boxPixels, 0, extW, extLeft, by0, extW, bh)
            val relLeft = bx0 - extLeft
            val relRight = relLeft + bw
            if (estimateCornerBackgroundLum(boxPixels, extW, bh, 0, bh - 1) < 110) {
                out += blk
                continue
            }
            val rowDarkRatio = FloatArray(bh)
            val rowLeftExtDark = FloatArray(bh)
            val rowRightExtDark = FloatArray(bh)
            val leftExtLen = (relLeft - 1).coerceAtLeast(0)
            val rightExtLen = (extW - (relRight + 1)).coerceAtLeast(0)
            for (y in 0 until bh) {
                val off = y * extW
                var dark = 0
                for (x in relLeft until relRight) {
                    val px = boxPixels[off + x]
                    val lum = ((px ushr 16 and 0xff) * 299 + (px ushr 8 and 0xff) * 587 + (px and 0xff) * 114) / 1000
                    if (lum < 105) dark++
                }
                rowDarkRatio[y] = dark.toFloat() / bw
                if (leftExtLen >= 3) {
                    var lDark = 0
                    for (x in 0 until leftExtLen) {
                        val px = boxPixels[off + x]
                        val lum = ((px ushr 16 and 0xff) * 299 + (px ushr 8 and 0xff) * 587 + (px and 0xff) * 114) / 1000
                        if (lum < 115) lDark++
                    }
                    rowLeftExtDark[y] = lDark.toFloat() / leftExtLen
                }
                if (rightExtLen >= 3) {
                    var rDark = 0
                    for (x in (relRight + 1) until extW) {
                        val px = boxPixels[off + x]
                        val lum = ((px ushr 16 and 0xff) * 299 + (px ushr 8 and 0xff) * 587 + (px and 0xff) * 114) / 1000
                        if (lum < 115) rDark++
                    }
                    rowRightExtDark[y] = rDark.toFloat() / rightExtLen
                }
            }

            val searchTop = (bh * 0.18f).roundToInt().coerceAtLeast(3)
            val searchBot = (bh * 0.82f).roundToInt().coerceAtMost(bh - 4)
            var bestCutY = -1
            var bestScore = 0f
            for (y in searchTop..searchBot) {
                if (rowDarkRatio[y] < 0.72f) continue
                val continuesOutside = (leftExtLen < 3 || rowLeftExtDark[y] >= 0.42f) &&
                    (rightExtLen < 3 || rowRightExtDark[y] >= 0.42f)
                if (!continuesOutside) continue
                val topClear = (max(0, y - 4) until y).any { rowDarkRatio[it] < 0.25f }
                val botClear = ((y + 1)..min(bh - 1, y + 4)).any { rowDarkRatio[it] < 0.25f }
                if (topClear && botClear) {
                    val score = rowDarkRatio[y] + 0.5f
                    if (score > bestScore) {
                        bestScore = score
                        bestCutY = y
                    }
                }
            }
            if (bestCutY < 0 && (lines.size >= 2 || words.size >= 2) && leftExtLen >= 4 && rightExtLen >= 4) {
                var pinchY = -1
                var pinchExtDark = 0f
                for (y in searchTop..searchBot) {
                    if (rowDarkRatio[y] > 0.14f) continue
                    val extPinch = rowLeftExtDark[y] + rowRightExtDark[y]
                    if (rowLeftExtDark[y] >= 0.50f && rowRightExtDark[y] >= 0.50f && extPinch > pinchExtDark) {
                        pinchExtDark = extPinch
                        pinchY = y
                    }
                }
                if (pinchY >= 0) {
                    val topChamberOpen = (0 until pinchY - 2).any { rowLeftExtDark[it] < 0.25f && rowRightExtDark[it] < 0.25f }
                    val botChamberOpen = ((pinchY + 3) until bh).any { rowLeftExtDark[it] < 0.25f && rowRightExtDark[it] < 0.25f }
                    if (topChamberOpen && botChamberOpen) {
                        bestCutY = pinchY
                    }
                }
            }

            if (bestCutY < 0) {
                out += blk
                continue
            }

            val cutFrac = (bestCutY.toFloat() / bh).coerceIn(0.20f, 0.80f)
            val (topText, botText) = if (lines.size >= 2) {
                val splitLine = (lines.size * cutFrac).roundToInt().coerceIn(1, lines.size - 1)
                lines.subList(0, splitLine).joinToString(" ") to lines.subList(splitLine, lines.size).joinToString(" ")
            } else {
                splitTextAtFraction(words, clean, cutFrac)
            }
            if (topText.isBlank() || botText.isBlank()) {
                out += blk
                continue
            }

            val splitPageY = blk.y + blk.height * cutFrac
            val gapPad = max(2f, blk.symbolHeight * 0.28f)
            val topH = (splitPageY - blk.y - gapPad).coerceAtLeast(8f)
            val botY = (splitPageY + gapPad).coerceAtMost(blk.y + blk.height - 8f)
            val botH = (blk.y + blk.height - botY).coerceAtLeast(8f)
            out += blk.copy(text = topText, height = topH)
            out += blk.copy(text = botText, y = botY, height = botH)
        }
        return out
    }

    private fun hasInteriorDividerOrPinch(
        connected: BooleanArray,
        w: Int,
        h: Int,
        left: Int,
        top: Int,
        a: IntArray,
        b: IntArray,
    ): Boolean {
        val ax = ((a[0] + a[2]) * 0.5f - left).coerceIn(0f, (w - 1).toFloat())
        val ay = ((a[1] + a[3]) * 0.5f - top).coerceIn(0f, (h - 1).toFloat())
        val bx = ((b[0] + b[2]) * 0.5f - left).coerceIn(0f, (w - 1).toFloat())
        val by = ((b[1] + b[3]) * 0.5f - top).coerceIn(0f, (h - 1).toFloat())
        val steps = max(16, kotlin.math.hypot(bx - ax, by - ay).roundToInt())
        var wallHits = 0
        for (i in 1 until steps) {
            val t = i.toFloat() / steps
            val px = (ax + (bx - ax) * t).roundToInt().coerceIn(0, w - 1)
            val py = (ay + (by - ay) * t).roundToInt().coerceIn(0, h - 1)
            if (!connected[py * w + px]) {
                wallHits++
                if (wallHits >= 2) return true
            }
        }
        return false
    }

    private fun splitTextAtFraction(words: List<String>, clean: String, cutFrac: Float): Pair<String, String> {
        if (words.size >= 2) {
            val totalChars = words.sumOf { it.length }.coerceAtLeast(1)
            var accumChars = 0
            var splitWordIdx = 1
            var bestDiff = Float.POSITIVE_INFINITY
            for (wi in 0 until words.size - 1) {
                accumChars += words[wi].length
                val charFrac = accumChars.toFloat() / totalChars
                val diff = abs(charFrac - cutFrac)
                if (diff < bestDiff) {
                    bestDiff = diff
                    splitWordIdx = wi + 1
                }
            }
            return words.subList(0, splitWordIdx).joinToString(" ") to words.subList(splitWordIdx, words.size).joinToString(" ")
        }
        val splitChar = (clean.length * cutFrac).roundToInt().coerceIn(1, (clean.length - 1).coerceAtLeast(1))
        return clean.substring(0, splitChar) to clean.substring(splitChar)
    }

    private fun estimateCornerBackgroundLum(
        pixels: IntArray,
        stride: Int,
        totalH: Int,
        rowTop: Int,
        rowBot: Int,
    ): Int {
        if (pixels.isEmpty() || stride <= 0 || totalH <= 0) return 255
        val r0 = rowTop.coerceIn(0, totalH - 1)
        val r1 = rowBot.coerceIn(0, totalH - 1)
        val coords = listOf(
            0 to r0,
            (stride - 1).coerceAtLeast(0) to r0,
            0 to r1,
            (stride - 1).coerceAtLeast(0) to r1,
        )
        val lums = coords.map { (x, y) ->
            val px = pixels[y * stride + x]
            ((px ushr 16 and 0xff) * 299 + (px ushr 8 and 0xff) * 587 + (px and 0xff) * 114) / 1000
        }.sorted()
        return lums[lums.size / 2]
    }

    private fun isCjkOrHangul(ch: Char): Boolean =
        ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF'

    private fun isInsideAnySeedBox(rx: Int, ry: Int, boxes: List<IntArray>, left: Int, top: Int): Boolean =
        boxes.any { b -> rx in (b[0] - left)..(b[2] - left) && ry in (b[1] - top)..(b[3] - top) }
}
