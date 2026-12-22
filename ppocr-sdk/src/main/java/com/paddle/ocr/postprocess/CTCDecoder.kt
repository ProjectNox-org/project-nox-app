// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.paddle.ocr.postprocess

object CTCDecoder {
    private const val BLANK_IDX = 0

    fun decode(
        output: FloatArray,
        shape: LongArray,
        characterList: List<String>,
        reverseRtl: Boolean = false,
    ): List<Pair<String, Float>> {
        val batchSize = shape[0].toInt()
        val timeSteps = shape[1].toInt()
        val numClasses = shape[2].toInt()

        val results = mutableListOf<Pair<String, Float>>()
        for (b in 0 until batchSize) {
            val baseOffset = b * timeSteps * numClasses

            val indices = IntArray(timeSteps)
            val probs = FloatArray(timeSteps)
            for (t in 0 until timeSteps) {
                val offset = baseOffset + t * numClasses
                var maxIdx = 0
                var maxVal = output[offset]
                for (c in 1 until numClasses) {
                    val v = output[offset + c]
                    if (v > maxVal) {
                        maxVal = v
                        maxIdx = c
                    }
                }
                indices[t] = maxIdx
                probs[t] = maxVal
            }

            val keptProbs = mutableListOf<Float>()
            val sb = StringBuilder()
            var prevIdx = -1
            for (t in 0 until timeSteps) {
                val idx = indices[t]
                if (idx != BLANK_IDX && idx != prevIdx) {
                    val charIdx = idx - 1
                    if (charIdx >= 0 && charIdx < characterList.size) {
                        sb.append(characterList[charIdx])
                        keptProbs.add(probs[t])
                    }
                }
                prevIdx = idx
            }

            val rawText = sb.toString()
            val finalText = if (reverseRtl) predReverse(rawText) else rawText
            val confidence = if (keptProbs.isNotEmpty()) keptProbs.average().toFloat() else 0f
            results.add(Pair(finalText, confidence))
        }
        return results
    }

    /**
     * Official PaddleOCR `BaseRecLabelDecode.pred_reverse` for RTL recognition models (e.g.
     * `arabic_PP-OCRv5_mobile_rec`), reversing RTL glyph order from visual LTR output to logical
     * Unicode order while preserving LTR runs (ASCII Latin, digits, Arabic-Indic/Persian digits,
     * and inline math/URL punctuation). Spaces adjacent to RTL characters stay standalone tokens
     * so word boundaries are never shifted across LTR/RTL transitions.
     */
    fun predReverse(pred: String): String {
        if (pred.length <= 1) return pred
        val tokens = ArrayList<String>(pred.length)
        var i = 0
        while (i < pred.length) {
            val c = pred[i]
            if (isLtrCoreChar(c)) {
                val start = i
                var end = i + 1
                while (end < pred.length) {
                    val nc = pred[end]
                    if (isLtrCoreChar(nc)) {
                        end++
                    } else if (nc == ' ') {
                        var look = end + 1
                        while (look < pred.length && pred[look] == ' ') look++
                        if (look < pred.length && isLtrCoreChar(pred[look])) {
                            end = look + 1
                        } else {
                            break
                        }
                    } else {
                        break
                    }
                }
                tokens.add(pred.substring(start, end))
                i = end
            } else {
                tokens.add(c.toString())
                i++
            }
        }
        val out = StringBuilder(pred.length)
        for (idx in tokens.lastIndex downTo 0) {
            out.append(tokens[idx])
        }
        return out.toString()
    }

    private fun isLtrCoreChar(c: Char): Boolean {
        return c in 'a'..'z' ||
            c in 'A'..'Z' ||
            c in '0'..'9' ||
            c in '\u0660'..'\u0669' ||
            c in '\u06F0'..'\u06F9' ||
            c == ':' || c == '*' || c == '.' || c == '/' || c == '%' || c == '+' || c == '-'
    }
}
