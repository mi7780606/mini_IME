package io.github.miniime.keyboard.ime

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import io.github.miniime.keyboard.engine.ZenzaiPromptFormatter
import java.text.BreakIterator

/**
 * Clean abstraction over Android InputConnection providing composing text,
 * password-field detection, cursor trackpad navigation, line start/end jumps,
 * PC-style forward delete, clipboard edit shortcuts, and Backspace swipe-delete/restore.
 */
class InputConnectionController {

    private var lastSwipeDeletedText: String = ""
    private var preferredVerticalColumn: Int = -1
    var selectionModeActive: Boolean = false

    // Gesture-scoped ExtractedText cache (eliminates per-step 32KB Binder IPC during trackpad drags)
    private var cursorSessionActive: Boolean = false
    private var cursorSessionText: String? = null
    private var cursorSessionStartOffset: Int = 0
    private var cursorSessionAnchor: Int = -1
    private var cursorSessionActivePos: Int = -1

    // Live Backspace left-swipe delete preview state (select while dragging left, shrink/cancel right, commit on lift)
    data class SwipeDeletePreviewResult(
        val selectedChars: Int = 0,
        val previewSnippet: String = "",
        val changed: Boolean = false
    )

    private var swipePreviewActive: Boolean = false
    private var swipePreviewText: String? = null
    private var swipePreviewStartOffset: Int = 0
    private var swipePreviewInitialSelStart: Int = -1
    private var swipePreviewInitialSelEnd: Int = -1
    private var swipePreviewAnchorEnd: Int = -1
    private val swipePreviewStops = ArrayList<Int>(16)
    // Fallback mode when host editor does not support getExtractedText()
    private var swipePreviewFallbackTextBefore: String = ""
    private val swipePreviewFallbackLengths = ArrayList<Int>(16)

    fun beginCursorSession(ic: InputConnection?) {
        cursorSessionActive = true
        cursorSessionText = null
        cursorSessionStartOffset = 0
        cursorSessionAnchor = -1
        cursorSessionActivePos = -1
        if (ic != null) {
            fetchAndCacheExtractedText(ic)
        }
    }

    fun endCursorSession() {
        cursorSessionActive = false
        cursorSessionText = null
        cursorSessionStartOffset = 0
        cursorSessionAnchor = -1
        cursorSessionActivePos = -1
    }

    private fun invalidateCursorSession() {
        cursorSessionText = null
        cursorSessionAnchor = -1
        cursorSessionActivePos = -1
    }

    private fun fetchAndCacheExtractedText(ic: InputConnection): Boolean {
        val req = ExtractedTextRequest().apply {
            hintMaxChars = 32768
            hintMaxLines = 500
        }
        val extracted = try {
            ic.getExtractedText(req, 0)
        } catch (_: Throwable) {
            null
        } ?: return false
        val fullText = extracted.text?.toString() ?: return false
        if (extracted.selectionStart < 0 || extracted.selectionEnd < 0) return false
        val len = fullText.length
        cursorSessionText = fullText
        cursorSessionStartOffset = extracted.startOffset.coerceAtLeast(0)
        cursorSessionAnchor = extracted.selectionStart.coerceIn(0, len)
        cursorSessionActivePos = extracted.selectionEnd.coerceIn(0, len)
        return true
    }

    fun resetVerticalColumn() {
        preferredVerticalColumn = -1
    }

    fun isPasswordField(info: EditorInfo?): Boolean {
        if (info == null) return false
        val klass = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return when (klass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    fun isSensitiveField(info: EditorInfo?): Boolean {
        if (info == null) return false
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return true
        return isPasswordField(info)
    }

    fun isNoAutocorrectField(info: EditorInfo?): Boolean {
        if (info == null) return false
        if (isSensitiveField(info)) return true
        val klass = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val flags = info.inputType and InputType.TYPE_MASK_FLAGS
        if (klass == InputType.TYPE_CLASS_TEXT) {
            if ((flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) return true
            if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_FILTER
            ) {
                return true
            }
        }
        return false
    }

    private fun resolveEffectiveAction(info: EditorInfo?): Int {
        val imeOptions = info?.imeOptions ?: 0
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val isMultiLine = ((info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (noEnterAction || isMultiLine) return EditorInfo.IME_ACTION_NONE
        return action
    }

    fun resolveEnterLabel(info: EditorInfo?): String {
        return when (resolveEffectiveAction(info)) {
            EditorInfo.IME_ACTION_SEARCH -> "検索"
            EditorInfo.IME_ACTION_GO -> "移動"
            EditorInfo.IME_ACTION_SEND -> "送信"
            EditorInfo.IME_ACTION_NEXT -> "次へ"
            EditorInfo.IME_ACTION_PREVIOUS -> "前へ"
            EditorInfo.IME_ACTION_DONE -> "完了"
            else -> "↵"
        }
    }

    fun getPrecedingText(ic: InputConnection?, maxChars: Int = 64): String {
        return ic?.getTextBeforeCursor(maxChars, 0)?.toString().orEmpty()
    }

    /**
     * Returns only the committed text strictly BEFORE the active composing span.
     * Android's [InputConnection.getTextBeforeCursor] includes the uncommitted composing text itself,
     * which would otherwise pollute Zenzai / sweet-zenz's left context (\uEE02) with uncommitted
     * hiragana (or live-converted kanji) matching the current reading.
     */
    fun getCommittedTextBeforeComposing(
        ic: InputConnection?,
        composingText: String,
        maxChars: Int = 40,
        secondaryComposingText: String = "",
        cursorInComposing: Int = composingText.length
    ): String {
        if (ic == null || maxChars <= 0) return ""
        val maxCompLen = maxOf(composingText.length, secondaryComposingText.length)
        val fetchLen = maxChars + maxCompLen + 2
        val raw = ic.getTextBeforeCursor(fetchLen, 0)?.toString().orEmpty()
        return stripComposingSuffix(raw, composingText, maxChars, secondaryComposingText, cursorInComposing)
    }

    companion object {
        private val charBreakIterator: ThreadLocal<BreakIterator> =
            ThreadLocal.withInitial { BreakIterator.getCharacterInstance() }

        private const val GRAPHEME_WINDOW = 64

        /**
         * Fast O(1) standalone BMP check covering printable ASCII, Hiragana, Katakana,
         * common CJK ideographs, and fullwidth punctuation. Excludes surrogates, combining marks,
         * variation selectors, ZWJ, control chars, and CR/LF.
         */
        private fun isSimpleStandaloneChar(c: Char): Boolean {
            val code = c.code
            if (code in 0x20..0x7E) return true
            if (code in 0x3041..0x3096 || code in 0x30A1..0x30FA || code == 0x30FC || code in 0x3000..0x3002) return true
            if (code in 0x4E00..0x9FFF) return true
            if (code in 0xFF01..0xFF60) return true
            return false
        }

        /**
         * Computes the start index of the word/chunk immediately preceding [endPos] in [text]
         * for Backspace left-swipe deletion preview & commit. Never splits UTF-16 surrogate pairs
         * or grapheme clusters (emojis).
         */
        fun computePreviousDeleteChunkStart(text: CharSequence, endPos: Int): Int {
            val end = endPos.coerceIn(0, text.length)
            if (end <= 0) return 0

            var idx = end - 1
            // Single newline counts as its own chunk so blank lines don't swallow the previous paragraph
            if (text[idx] == '\n') {
                return idx
            }
            // Skip trailing horizontal spaces first
            while (idx > 0 && (text[idx] == ' ' || text[idx] == '\t' || text[idx] == '\u3000')) {
                idx--
            }
            if (text[idx] == '\n') {
                return idx + 1
            }
            val lastChar = text[idx]
            val isAsciiWord = lastChar.isLetterOrDigit() && lastChar.code < 128
            if (isAsciiWord) {
                while (idx > 0 && text[idx - 1].isLetterOrDigit() && text[idx - 1].code < 128) {
                    idx--
                }
            } else {
                // Japanese / CJK / Emoji: select up to punctuation/newline or 4 grapheme clusters per step
                val it = charBreakIterator.get()!!
                val winStart = (idx + 1 - 64).coerceAtLeast(0)
                val slice = text.subSequence(winStart, idx + 1).toString()
                it.setText(slice)
                var boundary = it.preceding(slice.length)
                if (boundary == BreakIterator.DONE) boundary = 0
                var taken = 1
                val maxStep = 4
                while (boundary > 0 && taken < maxStep) {
                    val prevBoundary = it.preceding(boundary)
                    if (prevBoundary == BreakIterator.DONE) break
                    val prevCh = slice[prevBoundary]
                    if (prevCh.isWhitespace() || prevCh in "、。！？,.!?\n") break
                    boundary = prevBoundary
                    taken++
                }
                idx = winStart + boundary
            }
            if (idx > 0 && idx < end && Character.isLowSurrogate(text[idx]) && Character.isHighSurrogate(text[idx - 1])) {
                idx--
            }
            return idx.coerceIn(0, end - 1)
        }

        /**
         * Pure-Kotlin step controller for Backspace swipe-delete preview stops (unit-testable).
         */
        fun stepPreviewStops(text: CharSequence, stops: MutableList<Int>, deltaSteps: Int): Boolean {
            if (stops.isEmpty() || deltaSteps == 0) return false
            var changed = false
            if (deltaSteps > 0) {
                repeat(deltaSteps) {
                    val cur = stops.last()
                    if (cur <= 0) return@repeat
                    val next = computePreviousDeleteChunkStart(text, cur)
                    if (next < cur) {
                        stops.add(next)
                        changed = true
                    }
                }
            } else {
                repeat(-deltaSteps) {
                    if (stops.size > 1) {
                        stops.removeAt(stops.lastIndex)
                        changed = true
                    }
                }
            }
            return changed
        }

        fun formatSwipeDeleteSnippet(selectedText: String, maxChars: Int = 10): String {
            val cleaned = selectedText.replace('\n', '⏎')
            if (cleaned.length <= maxChars) return cleaned
            return "…" + ZenzaiPromptFormatter.takeLastSurrogateSafe(cleaned, maxChars)
        }

        fun stripComposingSuffix(
            rawBeforeCursor: String,
            composingText: String,
            maxChars: Int,
            secondaryComposingText: String = "",
            cursorInComposing: Int = composingText.length
        ): String {
            if (maxChars <= 0 || rawBeforeCursor.isEmpty()) return ""
            if (composingText.isEmpty() && secondaryComposingText.isEmpty()) {
                return ZenzaiPromptFormatter.takeLastSurrogateSafe(rawBeforeCursor, maxChars)
            }
            val activePrefix = if (cursorInComposing in 1 until composingText.length) {
                composingText.substring(0, cursorInComposing)
            } else {
                ""
            }
            val stripped = when {
                activePrefix.isNotEmpty() && rawBeforeCursor.endsWith(activePrefix) -> {
                    rawBeforeCursor.dropLast(activePrefix.length)
                }
                composingText.isNotEmpty() && rawBeforeCursor.endsWith(composingText) -> {
                    rawBeforeCursor.dropLast(composingText.length)
                }
                secondaryComposingText.isNotEmpty() && rawBeforeCursor.endsWith(secondaryComposingText) -> {
                    rawBeforeCursor.dropLast(secondaryComposingText.length)
                }
                composingText.length >= 2 && rawBeforeCursor.endsWith(composingText.dropLast(1)) -> {
                    rawBeforeCursor.dropLast(composingText.length - 1)
                }
                secondaryComposingText.length >= 2 && rawBeforeCursor.endsWith(secondaryComposingText.dropLast(1)) -> {
                    rawBeforeCursor.dropLast(secondaryComposingText.length - 1)
                }
                else -> rawBeforeCursor
            }
            return ZenzaiPromptFormatter.takeLastSurrogateSafe(stripped, maxChars)
        }

        private fun isEmojiExtendCodePoint(cp: Int): Boolean =
            cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3 ||
                cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F

        private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

        private fun lastGraphemeLengthInRange(text: CharSequence, endPos: Int): Int {
            val end = endPos.coerceIn(0, text.length)
            if (end <= 0) return 0
            val lastCh = text[end - 1]
            if (isSimpleStandaloneChar(lastCh) &&
                (end == 1 || isSimpleStandaloneChar(text[end - 2]) || text[end - 2] == '\n')
            ) {
                return 1
            }
            if (lastCh == '\n' && (end == 1 || text[end - 2] != '\r')) {
                return 1
            }

            // Slice only a bounded trailing window (expanding if a ZWJ/RI sequence spans the window edge)
            var winStart = (end - GRAPHEME_WINDOW).coerceAtLeast(0)
            while (winStart > 0 && Character.isLowSurrogate(text[winStart])) {
                winStart--
            }
            val s = text.subSequence(winStart, end).toString()
            val it = charBreakIterator.get()!!
            it.setText(s)
            val localEnd = it.last()
            var start = it.previous()
            if (start == BreakIterator.DONE || start >= localEnd) {
                return if (s.length >= 2 && Character.isLowSurrogate(s.last()) && Character.isHighSurrogate(s[s.length - 2])) 2 else 1
            }

            // Extend backward across emoji modifiers, variation selectors, ZWJ chains, and RI flag pairs
            // (Android ICU handles most of these natively; this also guarantees exact behavior on desktop JVM).
            while (start > 0) {
                val firstCp = Character.codePointAt(s, start)
                val prevCp = Character.codePointBefore(s, start)
                when {
                    isEmojiExtendCodePoint(firstCp) || firstCp == 0x200D || prevCp == 0x200D -> {
                        val earlier = it.previous()
                        if (earlier == BreakIterator.DONE || earlier >= start) break
                        start = earlier
                    }
                    isRegionalIndicator(firstCp) && localEnd - start == 2 && isRegionalIndicator(prevCp) -> {
                        // Count contiguous regional indicators ending at `end` in the full text to pair accurately
                        var riRunStart = winStart + start
                        var riCount = 1
                        while (riRunStart > 0) {
                            val cp = Character.codePointBefore(text, riRunStart)
                            if (!isRegionalIndicator(cp)) break
                            riRunStart -= Character.charCount(cp)
                            riCount++
                        }
                        if (riCount % 2 == 0) {
                            start -= Character.charCount(prevCp)
                        }
                        break
                    }
                    else -> break
                }
            }
            return (localEnd - start).coerceAtLeast(1)
        }

        private fun firstGraphemeLengthInRange(text: CharSequence, startPos: Int): Int {
            val n = text.length
            val pos = startPos.coerceIn(0, n)
            if (pos >= n) return 0
            val firstCh = text[pos]
            if (isSimpleStandaloneChar(firstCh) &&
                (pos + 1 >= n || isSimpleStandaloneChar(text[pos + 1]) || text[pos + 1] == '\n' || text[pos + 1] == '\r')
            ) {
                return 1
            }
            if (firstCh == '\n') return 1

            var winEnd = (pos + GRAPHEME_WINDOW).coerceAtMost(n)
            while (winEnd < n && Character.isHighSurrogate(text[winEnd - 1])) {
                winEnd++
            }
            val s = text.subSequence(pos, winEnd).toString()
            val it = charBreakIterator.get()!!
            it.setText(s)
            val start = it.first()
            var end = it.next()
            if (end == BreakIterator.DONE || end <= start) {
                return if (s.length >= 2 && Character.isHighSurrogate(s[0]) && Character.isLowSurrogate(s[1])) 2 else 1
            }

            // Extend forward across emoji modifiers, variation selectors, ZWJ chains, and RI flag pairs
            val firstCp = Character.codePointAt(s, start)
            if (isRegionalIndicator(firstCp) && end - start == 2 && end < s.length) {
                val nextCp = Character.codePointAt(s, end)
                if (isRegionalIndicator(nextCp)) {
                    end += Character.charCount(nextCp)
                }
            }
            while (end < s.length) {
                val nextCp = Character.codePointAt(s, end)
                if (isEmojiExtendCodePoint(nextCp)) {
                    end += Character.charCount(nextCp)
                } else if (nextCp == 0x200D) {
                    end += 1
                    if (end < s.length) {
                        val afterZwj = it.following(end - 1)
                        val joinedEnd = if (afterZwj != BreakIterator.DONE && afterZwj > end) {
                            afterZwj
                        } else {
                            end + Character.charCount(Character.codePointAt(s, end))
                        }
                        end = joinedEnd
                    }
                } else {
                    break
                }
            }
            return (end - start).coerceAtLeast(1)
        }

        /**
         * Returns the UTF-16 code-unit length of the final extended grapheme cluster in [text]
         * (handles surrogate pairs, variation selectors like ❤️/☀️, flags 🇯🇵, skin tones, and ZWJ emojis).
         */
        fun lastGraphemeLength(text: CharSequence): Int = lastGraphemeLengthInRange(text, text.length)

        fun firstGraphemeLength(text: CharSequence): Int = firstGraphemeLengthInRange(text, 0)

        fun dropLastGrapheme(text: String): String {
            if (text.isEmpty()) return ""
            val cut = lastGraphemeLength(text).coerceAtMost(text.length)
            return text.dropLast(cut)
        }

        /**
         * Advances UTF-16 offset [pos] by [steps] extended grapheme clusters within [text]
         * (negative = left, positive = right), strictly clamped to `0..text.length`.
         * Runs in O(steps) with zero whole-string copies.
         */
        fun advanceGraphemes(text: CharSequence, pos: Int, steps: Int): Int {
            var cur = pos.coerceIn(0, text.length)
            if (steps == 0 || text.isEmpty()) return cur
            if (steps > 0) {
                var remaining = steps
                while (remaining > 0 && cur < text.length) {
                    val stepLen = firstGraphemeLengthInRange(text, cur)
                    cur = (cur + stepLen).coerceAtMost(text.length)
                    remaining--
                }
            } else {
                var remaining = -steps
                while (remaining > 0 && cur > 0) {
                    val stepLen = lastGraphemeLengthInRange(text, cur)
                    cur = (cur - stepLen).coerceAtLeast(0)
                    remaining--
                }
            }
            return cur
        }

        internal fun countGraphemes(text: CharSequence): Int {
            var cur = 0
            var count = 0
            val len = text.length
            while (cur < len) {
                cur += firstGraphemeLengthInRange(text, cur)
                count++
            }
            return count
        }

        /**
         * Computes a strictly boundary-safe vertical cursor move inside [text] without ever
         * sending unhandled `KEYCODE_DPAD_UP/DOWN` events that escape focus and close the IME.
         *
         * Supports:
         * - Explicit newline-separated lines with sticky [preferredCol] across shorter middle lines
         * - Soft-wrapped long paragraphs inside multi-line fields (~[softWrapCols] graphemes per visual line)
         * - Safe clamping at first/last line and no-op on single-line fields without newlines
         *
         * @return Pair(newOffset, updatedPreferredColumn)
         */
        fun moveVerticallyInText(
            text: CharSequence,
            pos: Int,
            dy: Int,
            preferredCol: Int = -1,
            isMultiLine: Boolean = true,
            softWrapCols: Int = 18
        ): Pair<Int, Int> {
            val len = text.length
            val clamped = pos.coerceIn(0, len)
            if (dy == 0 || len == 0) return clamped to preferredCol

            val s = text.toString()
            val hasNewlines = s.indexOf('\n') >= 0
            if (!isMultiLine && !hasNewlines) {
                return clamped to preferredCol
            }

            var cur = clamped
            var colPref = preferredCol
            val direction = if (dy > 0) 1 else -1
            val steps = kotlin.math.abs(dy)
            val wrapCols = softWrapCols.coerceAtLeast(8)

            repeat(steps) {
                val lineStart = s.lastIndexOf('\n', (cur - 1).coerceAtLeast(0)).let { idx ->
                    if (cur == 0 || idx < 0) 0 else idx + 1
                }
                val lineEnd = s.indexOf('\n', cur).let { if (it < 0) len else it }
                val curCol = countGraphemes(s.subSequence(lineStart, cur))
                val effectiveCol = if (colPref >= 0) colPref else curCol
                if (colPref < 0) colPref = curCol

                if (direction < 0) {
                    // Moving UP: if current paragraph is soft-wrapped well past visual line 1, step up 1 visual line
                    if (isMultiLine && curCol >= wrapCols + 4) {
                        cur = advanceGraphemes(s, cur, -wrapCols).coerceAtLeast(lineStart)
                    } else if (lineStart > 0) {
                        val prevLineEnd = lineStart - 1
                        val prevLineStart = s.lastIndexOf('\n', (prevLineEnd - 1).coerceAtLeast(0)).let { idx ->
                            if (prevLineEnd == 0 || idx < 0) 0 else idx + 1
                        }
                        val prevLineText = s.subSequence(prevLineStart, prevLineEnd)
                        val prevLineCols = countGraphemes(prevLineText)
                        val targetCol = if (isMultiLine && prevLineCols > wrapCols + 4) {
                            // Land on the last visual row of a long preceding wrapped paragraph
                            val lastRowStartCol = ((prevLineCols - 1) / wrapCols) * wrapCols
                            (lastRowStartCol + (effectiveCol % wrapCols)).coerceAtMost(prevLineCols)
                        } else {
                            effectiveCol.coerceAtMost(prevLineCols)
                        }
                        cur = advanceGraphemes(s, prevLineStart, targetCol).coerceAtMost(prevLineEnd)
                    } else {
                        // Already on the very first line -> clamp safely without escaping focus
                        return cur to colPref
                    }
                } else {
                    // Moving DOWN: if current paragraph has enough trailing text to wrap, step down 1 visual line
                    val lineTotalCols = countGraphemes(s.subSequence(lineStart, lineEnd))
                    val remainingCols = lineTotalCols - curCol
                    if (isMultiLine && remainingCols >= wrapCols + 4) {
                        cur = advanceGraphemes(s, cur, wrapCols).coerceAtMost(lineEnd)
                    } else if (lineEnd < len) {
                        val nextLineStart = lineEnd + 1
                        val nextLineEnd = s.indexOf('\n', nextLineStart).let { if (it < 0) len else it }
                        val nextLineCols = countGraphemes(s.subSequence(nextLineStart, nextLineEnd))
                        val targetCol = effectiveCol.coerceAtMost(nextLineCols)
                        cur = advanceGraphemes(s, nextLineStart, targetCol).coerceAtMost(nextLineEnd)
                    } else {
                        // Already on the very last line -> clamp safely without escaping focus
                        return cur to colPref
                    }
                }
            }
            return cur to colPref
        }
    }

    fun setComposingText(ic: InputConnection?, text: String) {
        if (ic == null) return
        invalidateCursorSession()
        if (text.isEmpty()) {
            ic.beginBatchEdit()
            ic.setComposingText("", 1)
            ic.finishComposingText()
            ic.endBatchEdit()
        } else {
            ic.setComposingText(text, 1)
        }
    }

    /**
     * Updates the composing text and positions the editor caret at [cursorInComposing] inside it
     * (e.g. when the user presses ◀ inside "くりぼっち" to split at "くり|ぼっち").
     */
    fun setComposingTextWithCursor(
        ic: InputConnection?,
        text: String,
        composingStartInEditor: Int,
        cursorInComposing: Int
    ) {
        if (ic == null) return
        invalidateCursorSession()
        if (text.isEmpty() || composingStartInEditor < 0 || cursorInComposing !in 0 until text.length) {
            setComposingText(ic, text)
            return
        }
        val targetPos = (composingStartInEditor + cursorInComposing).coerceAtLeast(0)
        ic.beginBatchEdit()
        ic.setComposingText(text, 1)
        ic.setSelection(targetPos, targetPos)
        ic.endBatchEdit()
    }

    /**
     * Atomically commits [committedText] and starts a new composing span [composingText] in a
     * single InputConnection batch edit (essential for partial conversion like "くりぼっち" ->
     * commit "クリ" + keep "ぼっち" composing without firing an intermediate no-composing
     * onUpdateSelection that would cancel the remaining preedit).
     */
    fun commitAndSetComposing(
        ic: InputConnection?,
        committedText: String,
        composingText: String,
        moveCursorBackChars: Int = 0
    ) {
        if (ic == null) return
        invalidateCursorSession()
        ic.beginBatchEdit()
        if (committedText.isNotEmpty()) {
            // Do not move cursor back inside paired brackets when trailing composing text immediately follows
            val effectiveMoveBack = if (composingText.isNotEmpty()) 0 else moveCursorBackChars
            commitTextInBatch(ic, committedText, effectiveMoveBack)
        }
        if (composingText.isNotEmpty()) {
            ic.setComposingText(composingText, 1)
        } else if (committedText.isEmpty()) {
            ic.setComposingText("", 1)
            ic.finishComposingText()
        }
        ic.endBatchEdit()
    }

    fun commitText(ic: InputConnection?, text: String, moveCursorBackChars: Int = 0) {
        if (ic == null || text.isEmpty()) return
        invalidateCursorSession()
        if (moveCursorBackChars <= 0) {
            ic.commitText(text, 1)
            return
        }
        ic.beginBatchEdit()
        commitTextInBatch(ic, text, moveCursorBackChars)
        ic.endBatchEdit()
    }

    private fun commitTextInBatch(ic: InputConnection, text: String, moveCursorBackChars: Int) {
        if (moveCursorBackChars <= 0) {
            ic.commitText(text, 1)
            return
        }
        val clampedBack = moveCursorBackChars.coerceAtMost(text.length)
        val splitAt = text.length - clampedBack
        if (splitAt <= 0) {
            // Place cursor immediately before the committed text
            ic.commitText(text, 0)
            return
        }
        // Atomic two-part commit:
        // 1. commitText(leftPart, 1) replaces any active composing span and puts cursor right after leftPart.
        // 2. commitText(rightPart, 0) inserts rightPart and puts cursor right BEFORE rightPart (i.e. inside () / 「」!).
        // Works 100% reliably on Android EditText, Jetpack Compose TextField, and Chrome/WebView without
        // relying on stale getExtractedText() inside beginBatchEdit().
        val leftPart = text.substring(0, splitAt)
        val rightPart = text.substring(splitAt)
        ic.commitText(leftPart, 1)
        ic.commitText(rightPart, 0)
    }

    fun finishComposing(ic: InputConnection?) {
        ic?.finishComposingText()
    }

    /**
     * Safely replaces an active composing span OR an already-finalized Hiragana span
     * with [replacement] without ever causing duplicate text insertion.
     *
     * Handles:
     * 1. Active composing span still open (e.g. Back / Hide keyboard before super.onFinishInputView)
     * 2. Host app already called finishComposingText() (e.g. focus loss / tap outside / Compose TextField)
     * 3. User tapped elsewhere inside the same text field to deselect (uses [knownStart]..[knownEnd])
     * 4. Host app cleared/sent the field (e.g. LINE Send / Search Clear) -> no-op, never re-inserts!
     */
    fun replaceComposingOrFinalizedText(
        ic: InputConnection?,
        expectedComposing: String,
        replacement: String,
        knownStart: Int = -1,
        knownEnd: Int = -1,
        currentCursorPos: Int = -1,
        currentSelEnd: Int = currentCursorPos
    ): Boolean {
        if (ic == null || expectedComposing.isEmpty()) return false
        invalidateCursorSession()
        if (replacement.isEmpty() || replacement == expectedComposing) {
            ic.finishComposingText()
            return true
        }

        // Case 1: Cursor is right after the expected composing text (most common: hide keyboard / tap end / unfocus).
        // Verify cursor position matches knownEnd when both are available so tapping after an earlier
        // identical occurrence in the document does NOT clobber the earlier text!
        val effectiveKnownEnd = if (knownStart >= 0) knownStart + expectedComposing.length else knownEnd
        val cursorMatchesSpanEnd = effectiveKnownEnd < 0 || currentCursorPos < 0 ||
            (currentCursorPos == effectiveKnownEnd && (currentSelEnd < 0 || currentSelEnd == currentCursorPos))
        val before = if (cursorMatchesSpanEnd) ic.getTextBeforeCursor(expectedComposing.length, 0)?.toString() else null
        if (before == expectedComposing) {
            ic.beginBatchEdit()
            ic.finishComposingText()
            ic.deleteSurroundingText(expectedComposing.length, 0)
            ic.commitText(replacement, 1)
            ic.endBatchEdit()
            return true
        }

        // Case 2: User tapped/selected another position inside the same text field to deselect composing.
        // Account for ExtractedText.startOffset in large documents and preserve non-collapsed selection ranges.
        if (knownStart >= 0) {
            val targetEnd = knownStart + expectedComposing.length
            val req = ExtractedTextRequest().apply {
                hintMaxChars = maxOf(targetEnd + 256, 2048)
                hintMaxLines = 100
            }
            val extracted = try {
                ic.getExtractedText(req, 0)
            } catch (_: Throwable) {
                null
            }
            val fullText = extracted?.text?.toString()
            if (extracted != null && fullText != null) {
                val startOffset = extracted.startOffset.coerceAtLeast(0)
                val localStart = knownStart - startOffset
                val localEnd = targetEnd - startOffset
                if (localStart >= 0 && localEnd <= fullText.length &&
                    fullText.substring(localStart, localEnd) == expectedComposing
                ) {
                    val origStart = if (currentCursorPos >= 0) currentCursorPos else (startOffset + extracted.selectionStart).coerceAtLeast(0)
                    val origEnd = if (currentSelEnd >= 0) currentSelEnd else (startOffset + extracted.selectionEnd).coerceAtLeast(0)
                    val restoredStart = computeRestoredCursorAfterReplace(
                        origCursor = origStart,
                        spanStart = knownStart,
                        spanEnd = targetEnd,
                        replacementLength = replacement.length
                    )
                    val restoredEnd = if (origEnd == origStart) {
                        restoredStart
                    } else {
                        computeRestoredCursorAfterReplace(
                            origCursor = origEnd,
                            spanStart = knownStart,
                            spanEnd = targetEnd,
                            replacementLength = replacement.length
                        )
                    }
                    ic.beginBatchEdit()
                    ic.finishComposingText()
                    ic.setSelection(knownStart, targetEnd)
                    ic.commitText(replacement, 1)
                    ic.setSelection(restoredStart, restoredEnd)
                    ic.endBatchEdit()
                    return true
                }
            }
        }

        // Case 3: Field was cleared/sent by the host app -> finalize cleanly and NEVER re-insert ghost text!
        ic.finishComposingText()
        return false
    }

    internal fun computeRestoredCursorAfterReplace(
        origCursor: Int,
        spanStart: Int,
        spanEnd: Int,
        replacementLength: Int
    ): Int {
        val delta = replacementLength - (spanEnd - spanStart)
        return when {
            origCursor >= spanEnd -> (origCursor + delta).coerceAtLeast(0)
            origCursor > spanStart -> spanStart + replacementLength
            else -> origCursor.coerceAtLeast(0)
        }
    }

    fun deleteBackwardChar(ic: InputConnection?, hasSelection: Boolean? = null) {
        if (ic == null) return
        invalidateCursorSession()
        if (hasSelection != false) {
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
                return
            }
        }
        val before = ic.getTextBeforeCursor(16, 0)
        if (before.isNullOrEmpty()) {
            sendDownUpKey(ic, KeyEvent.KEYCODE_DEL)
            return
        }
        // Delete one full grapheme cluster (handles surrogate pairs, ❤️/☀️ variation selectors, flags, ZWJ emojis)
        val count = lastGraphemeLength(before).coerceIn(1, before.length)
        ic.deleteSurroundingText(count, 0)
    }

    /**
     * GboardWu PC-style forward delete (Shift + Backspace).
     */
    fun deleteForwardChar(ic: InputConnection?, hasSelection: Boolean? = null) {
        if (ic == null) return
        invalidateCursorSession()
        if (hasSelection != false) {
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
                return
            }
        }
        val after = ic.getTextAfterCursor(16, 0)
        if (!after.isNullOrEmpty()) {
            val count = firstGraphemeLength(after).coerceIn(1, after.length)
            ic.deleteSurroundingText(0, count)
        } else {
            sendDownUpKey(ic, KeyEvent.KEYCODE_FORWARD_DEL)
        }
    }

    /**
     * Deletes one word/chunk before cursor and remembers it for Backspace right-swipe restore.
     * Respects UTF-16 surrogate pairs and grapheme clusters so emojis are never split.
     */
    fun deleteWordBackwardForSwipe(ic: InputConnection?, appendToRestoreBuffer: Boolean): Boolean {
        if (ic == null) return false
        invalidateCursorSession()
        val before = ic.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        if (before.isEmpty()) return false

        var idx = before.length - 1
        // Skip trailing spaces first
        while (idx > 0 && before[idx].isWhitespace()) {
            idx--
        }
        val lastChar = before[idx]
        val isAsciiWord = lastChar.isLetterOrDigit() && lastChar.code < 128
        if (isAsciiWord) {
            while (idx > 0 && before[idx - 1].isLetterOrDigit() && before[idx - 1].code < 128) {
                idx--
            }
        } else {
            // Japanese / CJK / Emoji: delete up to punctuation or 4 grapheme clusters per swipe step
            val it = charBreakIterator.get()!!
            it.setText(before)
            var boundary = it.preceding(idx + 1)
            if (boundary == BreakIterator.DONE) boundary = 0
            var taken = 1
            val maxStep = 4
            while (boundary > 0 && taken < maxStep) {
                val prevBoundary = it.preceding(boundary)
                if (prevBoundary == BreakIterator.DONE) break
                val prevCh = before[prevBoundary]
                if (prevCh.isWhitespace() || prevCh in "、。！？,.!?\n") break
                boundary = prevBoundary
                taken++
            }
            idx = boundary
        }
        // Extra safety: never split a UTF-16 surrogate pair
        if (idx > 0 && idx < before.length && Character.isLowSurrogate(before[idx]) && Character.isHighSurrogate(before[idx - 1])) {
            idx--
        }

        val cutLen = (before.length - idx).coerceIn(1, before.length)
        val deleted = before.takeLast(cutLen)
        ic.deleteSurroundingText(cutLen, 0)
        lastSwipeDeletedText = if (appendToRestoreBuffer) {
            deleted + lastSwipeDeletedText
        } else {
            deleted
        }
        return true
    }

    fun clearSwipeDeleteBuffer() {
        lastSwipeDeletedText = ""
    }

    /**
     * Begins a live Backspace left-swipe delete preview session.
     * Captures the current editor text & selection once so dragging left highlights the exact
     * characters to be deleted and dragging right shrinks or cancels with zero destructive edits
     * until [commitBackspaceSwipePreview] is called on finger lift.
     */
    fun beginBackspaceSwipePreview(ic: InputConnection?) {
        resetSwipePreviewState()
        if (ic == null) return
        invalidateCursorSession()
        swipePreviewActive = true

        val req = ExtractedTextRequest().apply {
            hintMaxChars = 32768
            hintMaxLines = 500
        }
        val extracted = try {
            ic.getExtractedText(req, 0)
        } catch (_: Throwable) {
            null
        }
        val fullText = extracted?.text?.toString()
        if (extracted != null && fullText != null && extracted.selectionStart >= 0 && extracted.selectionEnd >= 0) {
            val len = fullText.length
            val s0 = extracted.selectionStart.coerceIn(0, len)
            val s1 = extracted.selectionEnd.coerceIn(0, len)
            swipePreviewText = fullText
            swipePreviewStartOffset = extracted.startOffset.coerceAtLeast(0)
            swipePreviewInitialSelStart = s0
            swipePreviewInitialSelEnd = s1
            swipePreviewAnchorEnd = maxOf(s0, s1)
            swipePreviewStops.add(minOf(s0, s1))
        } else {
            swipePreviewText = null
            swipePreviewFallbackTextBefore = ic.getTextBeforeCursor(512, 0)?.toString().orEmpty()
            swipePreviewFallbackLengths.add(0)
        }
    }

    /**
     * Expands (`deltaSteps > 0`, slide left) or shrinks (`deltaSteps < 0`, slide right)
     * the live delete-preview selection in the host editor.
     */
    fun stepBackspaceSwipePreview(ic: InputConnection?, deltaSteps: Int): SwipeDeletePreviewResult {
        if (!swipePreviewActive || ic == null || deltaSteps == 0) {
            return currentSwipePreviewResult(changed = false)
        }
        val text = swipePreviewText
        if (text != null && swipePreviewStops.isNotEmpty()) {
            val changed = stepPreviewStops(text, swipePreviewStops, deltaSteps)
            if (changed) {
                val curStart = swipePreviewStops.last()
                ic.setSelection(swipePreviewStartOffset + curStart, swipePreviewStartOffset + swipePreviewAnchorEnd)
            }
            return currentSwipePreviewResult(changed = changed)
        }

        // Fallback path for editors without ExtractedText (e.g. WebViews)
        var changed = false
        val before = swipePreviewFallbackTextBefore
        if (deltaSteps > 0) {
            repeat(deltaSteps) {
                val curLen = swipePreviewFallbackLengths.lastOrNull() ?: 0
                val curPos = before.length - curLen
                if (curPos <= 0) return@repeat
                val nextPos = computePreviousDeleteChunkStart(before, curPos)
                val addChars = curPos - nextPos
                if (addChars > 0) {
                    val graphemes = countGraphemes(before.substring(nextPos, curPos))
                    repeat(graphemes.coerceAtLeast(1)) {
                        sendDownUpKey(ic, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_SHIFT_ON)
                    }
                    swipePreviewFallbackLengths.add(curLen + addChars)
                    changed = true
                }
            }
        } else {
            repeat(-deltaSteps) {
                if (swipePreviewFallbackLengths.size > 1) {
                    val prevLen = swipePreviewFallbackLengths.removeAt(swipePreviewFallbackLengths.lastIndex)
                    val newLen = swipePreviewFallbackLengths.last()
                    val shrinkChars = prevLen - newLen
                    if (shrinkChars > 0) {
                        val startPos = (before.length - prevLen).coerceAtLeast(0)
                        val endPos = (before.length - newLen).coerceIn(startPos, before.length)
                        val graphemes = countGraphemes(before.substring(startPos, endPos))
                        repeat(graphemes.coerceAtLeast(1)) {
                            sendDownUpKey(ic, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_SHIFT_ON)
                        }
                        changed = true
                    }
                }
            }
        }
        return currentSwipePreviewResult(changed = changed)
    }

    /**
     * Collapses the live delete-preview selection back to 0 (cancel state while finger is still down).
     */
    fun clearBackspaceSwipePreviewSelection(ic: InputConnection?): SwipeDeletePreviewResult {
        if (!swipePreviewActive || ic == null) {
            return SwipeDeletePreviewResult(selectedChars = 0, previewSnippet = "", changed = false)
        }
        val text = swipePreviewText
        if (text != null && swipePreviewStops.size > 1) {
            val baseStop = swipePreviewStops.first()
            swipePreviewStops.clear()
            swipePreviewStops.add(baseStop)
            ic.setSelection(swipePreviewStartOffset + swipePreviewInitialSelStart, swipePreviewStartOffset + swipePreviewInitialSelEnd)
            return currentSwipePreviewResult(changed = true)
        }
        if (text == null && swipePreviewFallbackLengths.size > 1) {
            val stepsToUndo = swipePreviewFallbackLengths.size - 1
            return stepBackspaceSwipePreview(ic, -stepsToUndo)
        }
        return currentSwipePreviewResult(changed = false)
    }

    /**
     * Commits the live delete-preview on finger release: deletes the currently selected range
     * and stores it in [lastSwipeDeletedText] for right-swipe restore. If selection was shrunk
     * back to empty (cancelled), deletes nothing.
     */
    fun commitBackspaceSwipePreview(ic: InputConnection?): Boolean {
        if (!swipePreviewActive) return false
        val text = swipePreviewText
        val deleted: Boolean
        if (ic != null && text != null && swipePreviewStops.isNotEmpty()) {
            val curStart = swipePreviewStops.last()
            val end = swipePreviewAnchorEnd
            if (curStart < end && (swipePreviewStops.size > 1 || swipePreviewInitialSelStart != swipePreviewInitialSelEnd)) {
                val removed = text.substring(curStart, end)
                ic.setSelection(swipePreviewStartOffset + curStart, swipePreviewStartOffset + end)
                ic.commitText("", 1)
                lastSwipeDeletedText = removed
                deleted = true
            } else {
                ic.setSelection(swipePreviewStartOffset + swipePreviewInitialSelStart, swipePreviewStartOffset + swipePreviewInitialSelEnd)
                deleted = false
            }
        } else if (ic != null && text == null) {
            val selLen = swipePreviewFallbackLengths.lastOrNull() ?: 0
            if (selLen > 0) {
                val removed = swipePreviewFallbackTextBefore.takeLast(selLen)
                ic.commitText("", 1)
                lastSwipeDeletedText = removed
                deleted = true
            } else {
                deleted = false
            }
        } else {
            deleted = false
        }
        resetSwipePreviewState()
        invalidateCursorSession()
        return deleted
    }

    /**
     * Aborts the live delete-preview without deleting any text (e.g. on ACTION_CANCEL).
     */
    fun cancelBackspaceSwipePreview(ic: InputConnection?) {
        if (!swipePreviewActive) return
        if (ic != null) {
            if (swipePreviewText != null && swipePreviewInitialSelStart >= 0 && swipePreviewInitialSelEnd >= 0) {
                ic.setSelection(swipePreviewStartOffset + swipePreviewInitialSelStart, swipePreviewStartOffset + swipePreviewInitialSelEnd)
            } else if (swipePreviewText == null && swipePreviewFallbackLengths.size > 1) {
                stepBackspaceSwipePreview(ic, -(swipePreviewFallbackLengths.size - 1))
            }
        }
        resetSwipePreviewState()
    }

    private fun currentSwipePreviewResult(changed: Boolean): SwipeDeletePreviewResult {
        val text = swipePreviewText
        if (text != null && swipePreviewStops.isNotEmpty()) {
            val curStart = swipePreviewStops.last()
            val end = swipePreviewAnchorEnd
            if (curStart < end && swipePreviewStops.size > 1) {
                val slice = text.substring(curStart, end)
                return SwipeDeletePreviewResult(
                    selectedChars = countGraphemes(slice),
                    previewSnippet = formatSwipeDeleteSnippet(slice),
                    changed = changed
                )
            }
            return SwipeDeletePreviewResult(selectedChars = 0, previewSnippet = "", changed = changed)
        }
        val selLen = swipePreviewFallbackLengths.lastOrNull() ?: 0
        if (selLen > 0) {
            val slice = swipePreviewFallbackTextBefore.takeLast(selLen)
            return SwipeDeletePreviewResult(
                selectedChars = countGraphemes(slice),
                previewSnippet = formatSwipeDeleteSnippet(slice),
                changed = changed
            )
        }
        return SwipeDeletePreviewResult(selectedChars = 0, previewSnippet = "", changed = changed)
    }

    private fun resetSwipePreviewState() {
        swipePreviewActive = false
        swipePreviewText = null
        swipePreviewStartOffset = 0
        swipePreviewInitialSelStart = -1
        swipePreviewInitialSelEnd = -1
        swipePreviewAnchorEnd = -1
        swipePreviewStops.clear()
        swipePreviewFallbackTextBefore = ""
        swipePreviewFallbackLengths.clear()
    }

    /**
     * GboardWu Backspace right-swipe restore: re-inserts the last swipe-deleted text.
     */
    fun restoreSwipeDeletedText(ic: InputConnection?): Boolean {
        if (ic == null || lastSwipeDeletedText.isEmpty()) return false
        invalidateCursorSession()
        ic.commitText(lastSwipeDeletedText, 1)
        lastSwipeDeletedText = ""
        return true
    }

    fun isMultiLineField(info: EditorInfo?): Boolean {
        if (info == null) return true
        val flags = info.inputType and InputType.TYPE_MASK_FLAGS
        return (flags and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 ||
            (flags and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0
    }

    /**
     * Boundary-safe 2D cursor movement.
     *
     * Uses `InputConnection.setSelection()` over `ExtractedText` whenever available so sliding the
     * cursor to the right/left/top/bottom edge NEVER sends an unhandled `KEYCODE_DPAD_*` event that
     * triggers Android focus traversal onto a neighboring Send/Mic button and closes the keyboard.
     *
     * @return `true` if the cursor position actually changed, `false` if already clamped at boundary.
     */
    fun moveCursor(
        ic: InputConnection?,
        dx: Int,
        dy: Int,
        extendSelection: Boolean = selectionModeActive,
        editorInfo: EditorInfo? = null
    ): Boolean {
        if (ic == null || (dx == 0 && dy == 0)) return false
        if (dx != 0) {
            preferredVerticalColumn = -1
        }

        // Primary path: direct setSelection() on ExtractedText — 100% immune to DPAD focus-escape IME dismissal.
        // Inside an active trackpad gesture session, reuse the cached ExtractedText to avoid per-step 32KB Binder IPC!
        val fullText: CharSequence?
        val startOffset: Int
        val selStart: Int
        val selEnd: Int
        if (cursorSessionActive) {
            if (cursorSessionText == null) {
                fetchAndCacheExtractedText(ic)
            }
            val cached = cursorSessionText
            if (cached != null && cursorSessionAnchor >= 0 && cursorSessionActivePos >= 0) {
                fullText = cached
                startOffset = cursorSessionStartOffset
                selStart = cursorSessionAnchor.coerceIn(0, cached.length)
                selEnd = cursorSessionActivePos.coerceIn(0, cached.length)
            } else {
                fullText = null
                startOffset = 0
                selStart = -1
                selEnd = -1
            }
        } else {
            val req = ExtractedTextRequest().apply {
                hintMaxChars = 32768
                hintMaxLines = 500
            }
            val extracted = try {
                ic.getExtractedText(req, 0)
            } catch (_: Throwable) {
                null
            }
            val text = extracted?.text
            if (extracted != null && text != null && extracted.selectionStart >= 0 && extracted.selectionEnd >= 0) {
                fullText = text
                startOffset = extracted.startOffset.coerceAtLeast(0)
                selStart = extracted.selectionStart.coerceIn(0, text.length)
                selEnd = extracted.selectionEnd.coerceIn(0, text.length)
            } else {
                fullText = null
                startOffset = 0
                selStart = -1
                selEnd = -1
            }
        }

        if (fullText != null && selStart >= 0 && selEnd >= 0) {
            var anchor = selStart
            var active = selEnd

            if (!extendSelection && selStart != selEnd) {
                // Collapse an existing selection to its start/end before stepping
                active = if (dx < 0 || dy < 0) minOf(selStart, selEnd) else maxOf(selStart, selEnd)
                anchor = active
                val adjDx = when {
                    dx < 0 -> dx + 1
                    dx > 0 -> dx - 1
                    else -> 0
                }
                if (adjDx != 0) {
                    active = advanceGraphemes(fullText, active, adjDx)
                    anchor = active
                }
                if (dy != 0) {
                    val (nextPos, nextCol) = moveVerticallyInText(
                        text = fullText,
                        pos = active,
                        dy = dy,
                        preferredCol = preferredVerticalColumn,
                        isMultiLine = isMultiLineField(editorInfo)
                    )
                    preferredVerticalColumn = nextCol
                    active = nextPos
                    anchor = active
                }
                if (cursorSessionActive) {
                    cursorSessionAnchor = anchor
                    cursorSessionActivePos = active
                }
                ic.setSelection(startOffset + anchor, startOffset + active)
                return true
            }

            if (dx != 0) {
                active = advanceGraphemes(fullText, active, dx)
                if (!extendSelection) anchor = active
            }
            if (dy != 0) {
                val (nextPos, nextCol) = moveVerticallyInText(
                    text = fullText,
                    pos = active,
                    dy = dy,
                    preferredCol = preferredVerticalColumn,
                    isMultiLine = isMultiLineField(editorInfo)
                )
                preferredVerticalColumn = nextCol
                active = nextPos
                if (!extendSelection) anchor = active
            }

            if (anchor == selStart && active == selEnd) {
                // Already clamped at boundary — do NOT send DPAD key (prevents focus loss & keyboard close)
                return false
            }
            if (cursorSessionActive) {
                cursorSessionAnchor = anchor
                cursorSessionActivePos = active
            }
            ic.setSelection(startOffset + anchor, startOffset + active)
            return true
        }

        // Fallback path (e.g. WebView / custom view where getExtractedText() returns null):
        // Strictly verify surrounding characters exist before dispatching any DPAD key so focus never escapes.
        val meta = if (extendSelection) KeyEvent.META_SHIFT_ON else 0
        var moved = false
        if (dx > 0) {
            val after = ic.getTextAfterCursor(32, 0)
            val avail = if (after.isNullOrEmpty()) 0 else countGraphemes(after)
            val allowed = minOf(dx, avail)
            if (allowed > 0) {
                repeat(allowed) { sendDownUpKey(ic, KeyEvent.KEYCODE_DPAD_RIGHT, meta) }
                moved = true
            }
        } else if (dx < 0) {
            val before = ic.getTextBeforeCursor(32, 0)
            val avail = if (before.isNullOrEmpty()) 0 else countGraphemes(before)
            val allowed = minOf(-dx, avail)
            if (allowed > 0) {
                repeat(allowed) { sendDownUpKey(ic, KeyEvent.KEYCODE_DPAD_LEFT, meta) }
                moved = true
            }
        }
        if (dy < 0) {
            val before = ic.getTextBeforeCursor(256, 0)?.toString().orEmpty()
            val linesAbove = before.count { it == '\n' }
            val allowed = minOf(-dy, linesAbove)
            if (allowed > 0) {
                repeat(allowed) { sendDownUpKey(ic, KeyEvent.KEYCODE_DPAD_UP, meta) }
                moved = true
            }
        } else if (dy > 0) {
            val after = ic.getTextAfterCursor(256, 0)?.toString().orEmpty()
            val linesBelow = after.count { it == '\n' }
            val allowed = minOf(dy, linesBelow)
            if (allowed > 0) {
                repeat(allowed) { sendDownUpKey(ic, KeyEvent.KEYCODE_DPAD_DOWN, meta) }
                moved = true
            }
        }
        return moved
    }

    fun moveLineStart(ic: InputConnection?, extendSelection: Boolean = selectionModeActive) {
        if (ic == null) return
        invalidateCursorSession()
        preferredVerticalColumn = -1
        val extracted = try {
            ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 32768; hintMaxLines = 500 }, 0)
        } catch (_: Throwable) {
            null
        }
        val text = extracted?.text?.toString()
        if (extracted != null && text != null && extracted.selectionEnd >= 0) {
            val startOffset = extracted.startOffset.coerceAtLeast(0)
            val cur = extracted.selectionEnd.coerceIn(0, text.length)
            val lineStart = text.lastIndexOf('\n', (cur - 1).coerceAtLeast(0)).let { idx ->
                if (cur == 0 || idx < 0) 0 else idx + 1
            }
            val anchor = if (extendSelection) extracted.selectionStart.coerceIn(0, text.length) else lineStart
            ic.setSelection(startOffset + anchor, startOffset + lineStart)
            return
        }
        val meta = if (extendSelection) KeyEvent.META_SHIFT_ON else 0
        sendDownUpKey(ic, KeyEvent.KEYCODE_MOVE_HOME, meta)
    }

    fun moveLineEnd(ic: InputConnection?, extendSelection: Boolean = selectionModeActive) {
        if (ic == null) return
        invalidateCursorSession()
        preferredVerticalColumn = -1
        val extracted = try {
            ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 32768; hintMaxLines = 500 }, 0)
        } catch (_: Throwable) {
            null
        }
        val text = extracted?.text?.toString()
        if (extracted != null && text != null && extracted.selectionEnd >= 0) {
            val startOffset = extracted.startOffset.coerceAtLeast(0)
            val cur = extracted.selectionEnd.coerceIn(0, text.length)
            val lineEnd = text.indexOf('\n', cur).let { if (it < 0) text.length else it }
            val anchor = if (extendSelection) extracted.selectionStart.coerceIn(0, text.length) else lineEnd
            ic.setSelection(startOffset + anchor, startOffset + lineEnd)
            return
        }
        val meta = if (extendSelection) KeyEvent.META_SHIFT_ON else 0
        sendDownUpKey(ic, KeyEvent.KEYCODE_MOVE_END, meta)
    }

    fun sendTab(ic: InputConnection?) {
        if (ic == null) return
        invalidateCursorSession()
        sendDownUpKey(ic, KeyEvent.KEYCODE_TAB)
    }

    fun performEditShortcut(ic: InputConnection?, shortcut: EditShortcut) {
        if (ic == null) return
        invalidateCursorSession()
        when (shortcut) {
            EditShortcut.SELECT_ALL -> ic.performContextMenuAction(android.R.id.selectAll)
            EditShortcut.COPY -> ic.performContextMenuAction(android.R.id.copy)
            EditShortcut.CUT -> ic.performContextMenuAction(android.R.id.cut)
            EditShortcut.PASTE -> ic.performContextMenuAction(android.R.id.paste)
            EditShortcut.UNDO -> {
                if (!ic.performContextMenuAction(android.R.id.undo)) {
                    sendDownUpKey(ic, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
                }
            }
            EditShortcut.REDO -> {
                if (!ic.performContextMenuAction(android.R.id.redo)) {
                    sendDownUpKey(ic, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
                }
            }
        }
    }

    fun performEnter(ic: InputConnection?, info: EditorInfo?) {
        if (ic == null) return
        invalidateCursorSession()
        val action = resolveEffectiveAction(info)
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            if (ic.performEditorAction(action)) return
        }
        sendDownUpKey(ic, KeyEvent.KEYCODE_ENTER)
    }

    fun applyDeletionRange(ic: InputConnection?, offset: Int, length: Int) {
        if (ic == null || length <= 0) return
        invalidateCursorSession()
        if (offset < 0) {
            val before = minOf(-offset, length)
            val after = (length + offset).coerceAtLeast(0)
            if (before > 0 || after > 0) {
                ic.deleteSurroundingText(before, after)
            }
        } else if (offset == 0) {
            ic.deleteSurroundingText(0, length)
        }
    }

    private fun sendDownUpKey(ic: InputConnection, keyCode: Int, metaState: Int = 0) {
        val now = android.os.SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState))
    }
}
