package io.github.miniime.keyboard.ime

import kotlin.math.abs

/**
 * A single aligned reading <-> surface segment within an active Live Mirror composing span.
 * - When [reading] == [surface], characters map 1-to-1 (unconverted Hiragana/punctuation) and can
 *   be sliced or edited at any character boundary without disturbing adjacent segments.
 * - When [reading] != [surface], the segment represents an atomic converted word/clause (Kanji,
 *   Katakana, or English) that stays converted until an edit or cursor lands inside it.
 */
data class MirrorSegment(
    val reading: String,
    val surface: String,
    val needsReconversion: Boolean = false
) {
    val isConverted: Boolean get() = reading != surface
}

/**
 * Result of splitting an active Mirror ON composing span at a mid-sentence cursor position
 * (`1 <= cursor < preedit.length`) for partial Enter commit.
 */
data class PartialCommitSplit(
    val prefixReading: String,
    val prefixDisplayText: String,
    val prefixNeedsConversion: Boolean,
    val suffixReading: String,
    val suffixDisplayText: String,
    val suffixSegments: List<MirrorSegment>,
    val suffixNeedsConversion: Boolean
)

/**
 * Result of projecting a preedit edit or cursor movement onto the active Mirror ON display text.
 */
data class PartialMirrorProjection(
    val displayText: String,
    val displayCursor: Int,
    /** True when every segment matches a known converted snapshot/boundary with no newly unconverted tail. */
    val isFullyConverted: Boolean,
    /** Segment list whose readings concatenate to the new preedit (kept intact across pure cursor moves). */
    val updatedSegments: List<MirrorSegment>
)

/**
 * Pure, stateless alignment & partial-unconversion helper for Live Conversion Mirror ON mode.
 *
 * Combines:
 * 1. In-session AI conversion snapshots (e.g. `とうきょう` -> `東京`, `とうきょうと` -> `東京都`)
 *    so compound nouns with zero Hiragana boundaries split cleanly on Backspace.
 * 2. Optimal-skew Hiragana/symbol anchor alignment DP so multi-clause sentences
 *    (e.g. `きょうはいいてんき` -> `今日はいい天気`) split into atomic converted words plus
 *    1-to-1 unconverted Hiragana anchors (`今日` + `はいい` + `天気`).
 * 3. Unified edit-diff & cursor projection:
 *    - Trailing Backspace inside a converted word unconverts ONLY that tail word (`今日はいいてん`).
 *    - Trailing Backspace on Hiragana or back to an exact snapshot keeps preceding conversion intact.
 *    - Moving the cursor inside a converted segment unconverts ONLY that segment (`きょ|うはいい天気`)
 *      and restores it automatically if the cursor leaves without editing.
 */
object LiveMirrorSegmentHelper {

    private const val MAX_DP_LEN = 80
    private const val ANCHOR_MATCH_REWARD = 1000
    private const val CONTIGUOUS_RUN_BONUS = 20

    private fun isAnchorChar(ch: Char): Boolean {
        return ch in '\u3041'..'\u3096' || // Hiragana
            ch == 'ー' ||
            ch == '、' || ch == '。' || ch == '！' || ch == '？' ||
            ch == '「' || ch == '」' || ch == '（' || ch == '）' ||
            ch == '・' || ch == '　' ||
            ch.code in 0x20..0x7E // ASCII letters, digits, punctuation
    }

    /**
     * Aligns [reading] with [surface] using shared Hiragana/punctuation anchors and length-proportionality DP.
     */
    fun alignReadingAndSurface(reading: String, surface: String): List<MirrorSegment> {
        if (reading.isEmpty()) return emptyList()
        if (surface.isEmpty() || reading == surface) {
            return listOf(MirrorSegment(reading, reading))
        }
        val n = reading.length
        val m = surface.length
        if (n > MAX_DP_LEN || m > MAX_DP_LEN) {
            return listOf(MirrorSegment(reading, surface))
        }

        // Collect all candidate anchor pairs (rIdx, sIdx) where reading[rIdx] == surface[sIdx]
        // and surface[sIdx] is an anchor character (Hiragana / punctuation / ASCII).
        val anchorR = IntArray(n * 4 + 16)
        val anchorS = IntArray(n * 4 + 16)
        var pairCount = 0
        for (j in 0 until m) {
            val sch = surface[j]
            if (!isAnchorChar(sch)) continue
            for (i in 0 until n) {
                if (reading[i] != sch) continue
                if (pairCount >= anchorR.size) break
                anchorR[pairCount] = i
                anchorS[pairCount] = j
                pairCount++
            }
        }
        if (pairCount == 0) {
            return listOf(MirrorSegment(reading, surface))
        }

        // DP over anchor pairs: node 0..pairCount-1 are real pairs; start is virtual (-1, -1), end is (n, m).
        fun isValidGap(dr: Int, ds: Int): Boolean {
            if (dr < 0 || ds < 0) return false
            if (dr == 0 && ds == 0) return true
            if (dr == 0 || ds == 0) return false
            // Guard against absurdly skewed false matches while allowing 1-char Kanji with 4-5 kana reading (e.g. 承る)
            if (dr > ds * 5 + 3) return false
            if (ds > dr * 3 + 2) return false
            return true
        }

        fun gapPenalty(dr: Int, ds: Int): Int {
            if (dr == 0 && ds == 0) return 0
            // Typical Japanese converted surface char corresponds to ~1.6 reading chars
            return abs(dr * 10 - ds * 16)
        }

        val negInf = Int.MIN_VALUE / 4
        val dp = IntArray(pairCount) { negInf }
        val parent = IntArray(pairCount) { -1 }

        for (k in 0 until pairCount) {
            val r = anchorR[k]
            val s = anchorS[k]
            // Transition from virtual start (-1, -1)
            if (isValidGap(r, s)) {
                dp[k] = ANCHOR_MATCH_REWARD - gapPenalty(r, s)
            }
            for (p in 0 until k) {
                if (dp[p] == negInf) continue
                val pr = anchorR[p]
                val ps = anchorS[p]
                val dr = r - pr - 1
                val ds = s - ps - 1
                if (!isValidGap(dr, ds)) continue
                val contiguousBonus = if (dr == 0 && ds == 0) CONTIGUOUS_RUN_BONUS else 0
                val candScore = dp[p] + ANCHOR_MATCH_REWARD + contiguousBonus - gapPenalty(dr, ds)
                if (candScore > dp[k]) {
                    dp[k] = candScore
                    parent[k] = p
                }
            }
        }

        var bestLast = -1
        var bestFinalScore = negInf
        for (k in 0 until pairCount) {
            if (dp[k] == negInf) continue
            val dr = n - anchorR[k] - 1
            val ds = m - anchorS[k] - 1
            if (!isValidGap(dr, ds)) continue
            val finalScore = dp[k] - gapPenalty(dr, ds)
            if (finalScore > bestFinalScore) {
                bestFinalScore = finalScore
                bestLast = k
            }
        }

        if (bestLast < 0) {
            return listOf(MirrorSegment(reading, surface))
        }

        val chain = ArrayList<Int>(16)
        var cur = bestLast
        while (cur >= 0) {
            chain += cur
            cur = parent[cur]
        }
        chain.reverse()

        val rawSegments = ArrayList<MirrorSegment>(chain.size + 2)
        var prevR = 0
        var prevS = 0
        for (idx in chain) {
            val r = anchorR[idx]
            val s = anchorS[idx]
            if (r > prevR || s > prevS) {
                rawSegments += MirrorSegment(reading.substring(prevR, r), surface.substring(prevS, s))
            }
            val chStr = reading.substring(r, r + 1)
            rawSegments += MirrorSegment(chStr, chStr)
            prevR = r + 1
            prevS = s + 1
        }
        if (prevR < n || prevS < m) {
            rawSegments += MirrorSegment(reading.substring(prevR, n), surface.substring(prevS, m))
        }
        return coalesceUnconverted(rawSegments)
    }

    /**
     * Combines in-session prefix [snapshots] with Hiragana/symbol anchor alignment to produce
     * fine-grained segments (splitting compound nouns like `とうきょうと` -> `東京` + `都` whenever
     * an earlier prefix snapshot `とうきょう` -> `東京` matches).
     */
    fun buildRefinedSegments(
        reading: String,
        surface: String,
        snapshots: Map<String, String> = emptyMap()
    ): List<MirrorSegment> {
        if (reading.isEmpty()) return emptyList()
        if (surface.isEmpty() || reading == surface) {
            return listOf(MirrorSegment(reading, reading))
        }
        if (snapshots.isEmpty()) {
            return alignReadingAndSurface(reading, surface)
        }

        // Collect all strictly-prefix snapshot boundaries consistent with both reading and surface
        val boundaries = ArrayList<Pair<Int, Int>>(8)
        for ((snapR, snapS) in snapshots) {
            if (snapR.length in 1 until reading.length &&
                snapS.length in 1 until surface.length &&
                reading.startsWith(snapR) &&
                surface.startsWith(snapS)
            ) {
                boundaries += (snapR.length to snapS.length)
            }
        }
        if (boundaries.isEmpty()) {
            return alignReadingAndSurface(reading, surface)
        }
        boundaries.sortWith(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })

        val result = ArrayList<MirrorSegment>(boundaries.size + 4)
        var prevR = 0
        var prevS = 0
        for ((rEnd, sEnd) in boundaries) {
            if (rEnd <= prevR || sEnd <= prevS) continue
            result += alignReadingAndSurface(
                reading.substring(prevR, rEnd),
                surface.substring(prevS, sEnd)
            )
            prevR = rEnd
            prevS = sEnd
        }
        if (prevR < reading.length && prevS < surface.length) {
            result += alignReadingAndSurface(
                reading.substring(prevR),
                surface.substring(prevS)
            )
        }
        return coalesceUnconverted(result)
    }

    /**
     * Projects a pure cursor move inside [segments] WITHOUT altering the stored segments:
     * - If [cursor] lies strictly inside a converted segment (`rStart < cursor < rEnd`), ONLY that
     *   segment renders as Hiragana so the cursor maps 1-to-1 to the exact reading character.
     * - Adjacent converted segments stay converted, and once the cursor leaves the segment it
     *   automatically displays converted again.
     */
    fun projectCursorOnly(
        segments: List<MirrorSegment>,
        cursor: Int
    ): PartialMirrorProjection {
        if (segments.isEmpty()) {
            return PartialMirrorProjection("", 0, isFullyConverted = false, updatedSegments = emptyList())
        }
        val totalReadingLen = segments.sumOf { it.reading.length }
        val clampedCursor = cursor.coerceIn(0, totalReadingLen)

        val sb = StringBuilder(totalReadingLen)
        var rPos = 0
        var displayCursor = -1
        var anyUnconvertedByCursor = false

        for (seg in segments) {
            val rStart = rPos
            val rEnd = rPos + seg.reading.length
            val surfaceStart = sb.length

            if (seg.isConverted && clampedCursor in (rStart + 1) until rEnd) {
                // Cursor sits inside a converted Kanji/Katakana word -> temporarily unconvert ONLY this word
                sb.append(seg.reading)
                displayCursor = surfaceStart + (clampedCursor - rStart)
                anyUnconvertedByCursor = true
            } else {
                sb.append(seg.surface)
                if (displayCursor < 0 && clampedCursor in rStart..rEnd) {
                    displayCursor = when {
                        clampedCursor == rStart -> surfaceStart
                        clampedCursor == rEnd -> sb.length
                        else -> surfaceStart + (clampedCursor - rStart) // unconverted 1-to-1 segment
                    }
                }
            }
            rPos = rEnd
        }

        val finalDisplay = sb.toString()
        val finalCursor = if (displayCursor >= 0) displayCursor else finalDisplay.length
        return PartialMirrorProjection(
            displayText = finalDisplay,
            displayCursor = finalCursor.coerceIn(0, finalDisplay.length),
            isFullyConverted = !anyUnconvertedByCursor && segments.any { it.isConverted },
            updatedSegments = segments
        )
    }

    /**
     * Projects an edit (`oldPreedit` -> `newPreedit` with `newCursor`) onto [oldSegments]:
     * - Preserves all converted segments strictly before and after the edited region.
     * - Unconverts ONLY segments overlapping the edit (e.g. `今日はいい天気` -> BS -> `今日はいいてん`,
     *   or mid-sentence `きょ|うはいい天気` -> BS -> `き|うはいい天気`).
     * - When [newCursor] == [newPreedit].length and [newPreedit] matches an exact snapshot in
     *   [snapshots] (e.g. `東京都` -> BS -> `東京`, `今日はいい天気だ` -> BS -> `今日はいい天気`),
     *   restores that exact converted snapshot immediately with `isFullyConverted = true`.
     */
    fun projectEdit(
        oldPreedit: String,
        oldSegments: List<MirrorSegment>,
        newPreedit: String,
        newCursor: Int,
        snapshots: Map<String, String> = emptyMap()
    ): PartialMirrorProjection {
        val clampedCursor = newCursor.coerceIn(0, newPreedit.length)
        if (newPreedit.length < 2) {
            return PartialMirrorProjection(
                displayText = newPreedit,
                displayCursor = clampedCursor,
                isFullyConverted = false,
                updatedSegments = emptyList()
            )
        }

        // Exact snapshot hit at end of preedit (e.g. "今日はいい天気だ" -> BS -> "今日はいい天気", "東京都" -> BS -> "東京")
        if (clampedCursor == newPreedit.length) {
            val snapSurface = snapshots[newPreedit]
            if (!snapSurface.isNullOrEmpty() && (newPreedit != oldPreedit || oldSegments.isEmpty())) {
                val refined = buildRefinedSegments(newPreedit, snapSurface, snapshots)
                return PartialMirrorProjection(
                    displayText = snapSurface,
                    displayCursor = snapSurface.length,
                    isFullyConverted = true,
                    updatedSegments = refined
                )
            }
        }

        if (oldSegments.isEmpty() || oldSegments.sumOf { it.reading.length } != oldPreedit.length) {
            return PartialMirrorProjection(
                displayText = newPreedit,
                displayCursor = clampedCursor,
                isFullyConverted = false,
                updatedSegments = emptyList()
            )
        }

        // Pure cursor movement (no text change): preserve stored segments and temporarily unconvert only cursor's segment
        if (newPreedit == oldPreedit) {
            return projectCursorOnly(oldSegments, clampedCursor)
        }

        // Locate minimal changed range [oldEditStart, oldEditEnd) -> [newEditStart, newEditEnd) anchored near newCursor
        val maxPrefix = minOf(oldPreedit.length, newPreedit.length, clampedCursor)
        var commonPrefix = 0
        while (commonPrefix < maxPrefix && oldPreedit[commonPrefix] == newPreedit[commonPrefix]) {
            commonPrefix++
        }
        val maxSuffix = minOf(
            oldPreedit.length - commonPrefix,
            newPreedit.length - commonPrefix,
            newPreedit.length - clampedCursor
        ).coerceAtLeast(0)
        var commonSuffix = 0
        while (commonSuffix < maxSuffix &&
            oldPreedit[oldPreedit.length - 1 - commonSuffix] == newPreedit[newPreedit.length - 1 - commonSuffix]
        ) {
            commonSuffix++
        }

        val oldEditStart = commonPrefix
        val oldEditEnd = oldPreedit.length - commonSuffix

        // Classify segments into untouched prefix, affected middle (becomes Hiragana), and untouched suffix
        val prefixSegments = ArrayList<MirrorSegment>(oldSegments.size)
        val suffixSegments = ArrayList<MirrorSegment>(oldSegments.size)
        var prefixCoveredReading = 0
        var suffixStartInOld = oldPreedit.length
        var rPos = 0

        for (seg in oldSegments) {
            val rStart = rPos
            val rEnd = rPos + seg.reading.length
            when {
                // Segment ends at or before the edit start -> completely untouched prefix
                rEnd <= oldEditStart -> {
                    prefixSegments += seg
                    prefixCoveredReading = rEnd
                }
                // Segment starts at or after the edit end -> completely untouched suffix
                rStart >= oldEditEnd -> {
                    if (suffixSegments.isEmpty()) {
                        suffixStartInOld = rStart
                    }
                    suffixSegments += seg
                }
                // Unconverted segment (1-to-1) overlapping the edit -> keep untouched left/right slices verbatim
                !seg.isConverted -> {
                    if (rStart < oldEditStart) {
                        val leftSlice = seg.reading.substring(0, oldEditStart - rStart)
                        if (leftSlice.isNotEmpty()) {
                            prefixSegments += MirrorSegment(leftSlice, leftSlice, needsReconversion = seg.needsReconversion)
                            prefixCoveredReading = oldEditStart
                        }
                    }
                    if (rEnd > oldEditEnd) {
                        val rightSlice = seg.reading.substring(oldEditEnd - rStart)
                        if (rightSlice.isNotEmpty()) {
                            if (suffixSegments.isEmpty()) {
                                suffixStartInOld = oldEditEnd
                            }
                            suffixSegments += MirrorSegment(rightSlice, rightSlice, needsReconversion = seg.needsReconversion)
                        }
                    }
                }
                // Converted segment overlapping the edit -> dropped into middle unconverted Hiragana region
                else -> Unit
            }
            rPos = rEnd
        }

        val suffixLen = oldPreedit.length - suffixStartInOld
        val middleEndInNew = (newPreedit.length - suffixLen).coerceIn(prefixCoveredReading, newPreedit.length)
        val middleReading = newPreedit.substring(prefixCoveredReading, middleEndInNew)

        val rebuilt = ArrayList<MirrorSegment>(prefixSegments.size + suffixSegments.size + 1)
        rebuilt.addAll(prefixSegments)
        if (middleReading.isNotEmpty()) {
            rebuilt += MirrorSegment(middleReading, middleReading, needsReconversion = true)
        }
        rebuilt.addAll(suffixSegments)
        val updatedSegments = coalesceUnconverted(rebuilt)

        // Check whether the edit landed cleanly on a snapshot boundary (e.g. deleting a trailing unconverted char)
        val projected = projectCursorOnly(updatedSegments, clampedCursor)
        val exactSnap = if (clampedCursor == newPreedit.length) snapshots[newPreedit] else null
        val isExactCleanBoundary = exactSnap != null && exactSnap == projected.displayText
        return projected.copy(isFullyConverted = isExactCleanBoundary)
    }

    /**
     * Splits an active composing span at a mid-sentence reading [cursor] (`1 until preedit.length`):
     * - Everything before [cursor] becomes the prefix to commit (0ms when already converted or 1-char;
     *   marked `prefixNeedsConversion = true` when edited or split inside a converted word).
     * - Everything after [cursor] remains composing with untouched converted segments preserved.
     * - Returns `null` if [cursor] is at 0 or at the end of [preedit] (full-sentence commit).
     */
    fun splitAtCursor(
        preedit: String,
        segments: List<MirrorSegment>,
        cursor: Int
    ): PartialCommitSplit? {
        if (preedit.isEmpty() || cursor !in 1 until preedit.length) return null
        val prefixReading = preedit.substring(0, cursor)
        val suffixReading = preedit.substring(cursor)

        if (segments.isEmpty() || segments.sumOf { it.reading.length } != preedit.length) {
            val rawSuffixSegs = listOf(MirrorSegment(suffixReading, suffixReading, needsReconversion = suffixReading.length >= 2))
            return PartialCommitSplit(
                prefixReading = prefixReading,
                prefixDisplayText = prefixReading,
                prefixNeedsConversion = prefixReading.length >= 2,
                suffixReading = suffixReading,
                suffixDisplayText = suffixReading,
                suffixSegments = rawSuffixSegs,
                suffixNeedsConversion = suffixReading.length >= 2
            )
        }

        val prefixSegs = ArrayList<MirrorSegment>(segments.size)
        val suffixSegs = ArrayList<MirrorSegment>(segments.size)
        var rPos = 0
        for (seg in segments) {
            val rStart = rPos
            val rEnd = rPos + seg.reading.length
            when {
                rEnd <= cursor -> prefixSegs += seg
                rStart >= cursor -> suffixSegs += seg
                else -> {
                    val splitOffset = cursor - rStart
                    val leftR = seg.reading.substring(0, splitOffset)
                    val rightR = seg.reading.substring(splitOffset)
                    // Splitting inside a converted Kanji/Katakana word marks both fragments for reconversion;
                    // splitting inside an AI-approved Hiragana segment preserves its approval state.
                    val fragmentNeedsReconv = seg.isConverted || seg.needsReconversion
                    if (leftR.isNotEmpty()) {
                        prefixSegs += MirrorSegment(leftR, leftR, needsReconversion = fragmentNeedsReconv)
                    }
                    if (rightR.isNotEmpty()) {
                        suffixSegs += MirrorSegment(rightR, rightR, needsReconversion = fragmentNeedsReconv)
                    }
                }
            }
            rPos = rEnd
        }

        val cleanPrefixSegs = coalesceUnconverted(prefixSegs)
        val cleanSuffixSegs = coalesceUnconverted(suffixSegs)
        val prefixDisplay = cleanPrefixSegs.joinToString("") { it.surface }
        val suffixDisplay = cleanSuffixSegs.joinToString("") { it.surface }
        return PartialCommitSplit(
            prefixReading = prefixReading,
            prefixDisplayText = prefixDisplay,
            prefixNeedsConversion = prefixReading.length >= 2 && cleanPrefixSegs.any { it.needsReconversion },
            suffixReading = suffixReading,
            suffixDisplayText = suffixDisplay,
            suffixSegments = cleanSuffixSegs,
            suffixNeedsConversion = suffixReading.length >= 2 && cleanSuffixSegs.any { it.needsReconversion }
        )
    }

    private fun coalesceUnconverted(segments: List<MirrorSegment>): List<MirrorSegment> {
        if (segments.size <= 1) return segments
        val out = ArrayList<MirrorSegment>(segments.size)
        for (seg in segments) {
            if (seg.reading.isEmpty() && seg.surface.isEmpty()) continue
            val prev = out.lastOrNull()
            if (prev != null && !prev.isConverted && !seg.isConverted && prev.needsReconversion == seg.needsReconversion) {
                val merged = prev.reading + seg.reading
                out[out.lastIndex] = MirrorSegment(merged, merged, needsReconversion = prev.needsReconversion)
            } else {
                out += seg
            }
        }
        return out
    }
}
