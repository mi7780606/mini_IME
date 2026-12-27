package io.github.miniime.keyboard.engine

import io.github.miniime.keyboard.data.ZenzaiPromptFormat

/**
 * Formats input prompts and cleans outputs for Zenzai & sweet-zenz Japanese neural Kana-Kanji
 * GGUF models (zenz-v3.5-xsmall `zenz-hc4`, sweet-zenz-v1 / v1.1 / v1.2 small & xsmall,
 * zenz-v3 / v3.1 / v3.2, zenz-v2 / v2.5, zenz-v1).
 *
 * Matches official AzooKeyKanaKanjiConverter `ZenzPromptBuilder` & `ZenzContext.preprocessText`:
 * - U+EE00: Start of Katakana reading input
 * - U+EE01: Start of converted Kanji/Kana output
 * - U+EE02: Start of left context (preceding committed text, up to 40 chars)
 * - U+EE07: Start of right context (optional)
 * - Half-width ASCII space (' ') is normalized to full-width ideographic space (U+3000) and
 *   newlines are stripped for the `gpt2-small-japanese-char` tokenizer.
 */
object ZenzaiPromptFormatter {

    const val INPUT_TAG: Char = '\uEE00'
    const val OUTPUT_TAG: Char = '\uEE01'
    const val CONTEXT_TAG: Char = '\uEE02'
    const val RIGHT_CONTEXT_TAG: Char = '\uEE07'

    /**
     * Builds the exact Zenzai / sweet-zenz prompt string for [preedit] and optional [leftContext].
     */
    fun buildPrompt(
        preedit: String,
        leftContext: String,
        format: ZenzaiPromptFormat,
        maxContextChars: Int = 40,
        rightContext: String = ""
    ): String {
        val normalizedPreedit = normalizeTrailingRomajiN(preedit.trim())
        val katakanaInput = preprocessForZenzTokenizer(
            FlickAndRomajiTables.hiraganaToKatakana(normalizedPreedit)
        )
        val cleanedLeft = sanitizeContext(leftContext, maxContextChars, fromEnd = true)
        val cleanedRight = sanitizeContext(rightContext, maxContextChars, fromEnd = false)

        return when (format) {
            ZenzaiPromptFormat.V3,
            ZenzaiPromptFormat.SWEET_ZENZ -> {
                buildString {
                    if (cleanedLeft.isNotEmpty()) {
                        append(CONTEXT_TAG).append(cleanedLeft)
                    }
                    if (cleanedRight.isNotEmpty()) {
                        append(RIGHT_CONTEXT_TAG).append(cleanedRight)
                    }
                    append(INPUT_TAG).append(katakanaInput).append(OUTPUT_TAG)
                }
            }
            ZenzaiPromptFormat.V2 -> {
                if (cleanedLeft.isNotEmpty()) {
                    "$INPUT_TAG$katakanaInput$CONTEXT_TAG$cleanedLeft$OUTPUT_TAG"
                } else {
                    "$INPUT_TAG$katakanaInput$OUTPUT_TAG"
                }
            }
            ZenzaiPromptFormat.V1 -> {
                "$INPUT_TAG$katakanaInput$OUTPUT_TAG"
            }
        }
    }

    /**
     * Normalizes a single trailing Romaji `'n'` / `'N'` right after Kana (e.g. `JA_QWERTY`
     * `"にほn"` / `"こうえn"`) into `'ん'` so Zenzai receives `"ニホン"` instead of `"ニホn"`.
     */
    fun normalizeTrailingRomajiN(preedit: String): String {
        if (preedit.length < 2) return preedit
        val last = preedit.last()
        if (last != 'n' && last != 'N') return preedit
        val prev = preedit[preedit.length - 2]
        val prevIsKana = prev in '\u3041'..'\u3096' || prev in '\u30A1'..'\u30F6' || prev == 'ー'
        return if (prevIsKana) preedit.dropLast(1) + 'ん' else preedit
    }

    /**
     * Returns true when [preedit] ends with an incomplete non-'n' ASCII Romaji consonant sequence
     * immediately after Kana (e.g. `"きょうk"`, `"きょうsh"`), where firing Zenzai AI inference
     * would only produce degraded intermediate guesses while `LiveConversionHelper` already bridges it.
     */
    fun hasPendingNonNRomajiSuffix(preedit: String): Boolean {
        if (preedit.length < 2) return false
        var asciiTailLen = 0
        var idx = preedit.length - 1
        while (idx >= 0 && preedit[idx] in 'a'..'z' || (idx >= 0 && preedit[idx] in 'A'..'Z')) {
            asciiTailLen++
            idx--
        }
        if (asciiTailLen !in 1..3 || idx < 0) return false
        val prev = preedit[idx]
        val prevIsKana = prev in '\u3041'..'\u3096' || prev in '\u30A1'..'\u30F6' || prev == 'ー'
        if (!prevIsKana) return false
        val suffix = preedit.substring(idx + 1).lowercase()
        // Single 'n' is normalized to 'ん' above, so it SHOULD run AI conversion!
        if (suffix == "n") return false
        return suffix.none { it == 'a' || it == 'i' || it == 'u' || it == 'e' || it == 'o' }
    }

    /**
     * Surrogate-pair-safe slice helpers so emoji / non-BMP characters at boundaries never produce
     * unpaired UTF-16 surrogates (which would encode as U+FFFD and corrupt prompts/DB text).
     */
    fun takeSurrogateSafe(text: String, maxChars: Int): String {
        if (maxChars <= 0 || text.isEmpty()) return ""
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end)
    }

    fun takeLastSurrogateSafe(text: String, maxChars: Int): String {
        if (maxChars <= 0 || text.isEmpty()) return ""
        if (text.length <= maxChars) return text
        var start = text.length - maxChars
        if (start < text.length && Character.isLowSurrogate(text[start])) {
            start++
        }
        return text.substring(start)
    }

    /**
     * Official Zenzai tokenizer text normalization (matches `ZenzContext.preprocessText`):
     * maps ASCII space ' ' to ideographic space '\u3000' and strips newlines/PUA tags.
     */
    fun preprocessForZenzTokenizer(raw: String): String {
        if (raw.isEmpty()) return ""
        return buildString(raw.length) {
            for (ch in raw) {
                when {
                    ch in '\uEE00'..'\uEE0F' -> Unit
                    ch == '\n' || ch == '\r' -> Unit
                    ch == ' ' || ch == '\t' -> append('\u3000')
                    ch.code >= 0x20 -> append(ch)
                }
            }
        }
    }

    /**
     * Auto-detects the likely Zenzai / sweet-zenz prompt format from the imported GGUF filename.
     * Note: `sweet-zenz-v1` / `v1.1` / `v1.2` are fine-tuned from `zenz-v3.1` and MUST use
     * `SWEET_ZENZ` (v3 context format), NOT legacy `zenz-v1`!
     */
    fun detectFormatFromFilename(filename: String): ZenzaiPromptFormat {
        val lower = filename.lowercase()
        return when {
            lower.contains("sweet") -> ZenzaiPromptFormat.SWEET_ZENZ
            lower.contains("v3") || lower.contains("hc4") -> ZenzaiPromptFormat.V3
            lower.contains("v2") -> ZenzaiPromptFormat.V2
            lower.contains("v1") -> ZenzaiPromptFormat.V1
            else -> ZenzaiPromptFormat.V3
        }
    }

    /**
     * Cleans raw decoded text returned by llama.cpp and filters out degenerate/empty outputs.
     */
    fun cleanOutput(rawOutput: String?, originalPreedit: String): String? {
        if (rawOutput.isNullOrBlank()) return null

        val sb = StringBuilder(rawOutput.length)
        for (ch in rawOutput) {
            // Stop at any Zenzai PUA tag or newline
            if (ch in '\uEE00'..'\uEE0F' || ch == '\n' || ch == '\r') break
            if (ch == '\uFFFD') continue // Skip replacement char from partial byte edge
            if (ch.code < 0x20) continue // Skip ASCII control chars
            sb.append(ch)
        }

        val cleaned = deduplicateSpuriousTrailingSuffix(
            output = sb.toString()
                .replace("\u2581", "") // SentencePiece space prefix if ever emitted
                .trim(),
            originalPreedit = originalPreedit
        )

        if (cleaned.isEmpty()) return null
        val maxReasonableLen = (originalPreedit.length * 3).coerceAtLeast(24)
        if (cleaned.length > maxReasonableLen) return null

        return cleaned
    }

    /**
     * Strips greedy-decoding tail repetitions occasionally emitted by small Zenzai / sweet-zenz
     * models (e.g. "ありがとうう" -> "ありがとう", "変換したた" -> "変換した", "お願いしますます" -> "お願いします")
     * while preserving genuine repeated endings present in [originalPreedit] (e.g. "ますます", "かわいい", "いろいろ").
     */
    fun deduplicateSpuriousTrailingSuffix(output: String, originalPreedit: String): String {
        if (output.length < 2 || originalPreedit.isEmpty()) return output
        val preeditHira = katakanaToHiragana(normalizeTrailingRomajiN(originalPreedit.trim()))
        val preeditLongVowels = expandChoonToVowels(preeditHira, oRowToU = true)
        val preeditExactVowels = expandChoonToVowels(preeditHira, oRowToU = false)
        var result = output

        // Iterate up to 3 times to peel multi-token trailing stutters cleanly
        repeat(3) {
            var trimmed = false
            val maxUnit = minOf(4, result.length / 2)
            for (unitLen in maxUnit downTo 1) {
                val tail = result.substring(result.length - unitLen)
                val prev = result.substring(result.length - unitLen * 2, result.length - unitLen)
                if (tail != prev) continue
                if (!isPureKanaOrPunct(tail)) continue

                val tailHira = katakanaToHiragana(tail)
                val tailLongVowels = expandChoonToVowels(tailHira, oRowToU = true)
                val tailExactVowels = expandChoonToVowels(tailHira, oRowToU = false)
                val resultHira = katakanaToHiragana(result)
                val repeatInResult = countTrailingRepeats(resultHira, tailHira)
                val repeatInPreedit = maxOf(
                    countTrailingRepeats(preeditHira, tailHira),
                    countTrailingRepeats(preeditLongVowels, tailHira),
                    countTrailingRepeats(preeditExactVowels, tailHira),
                    countTrailingRepeats(preeditHira, tailLongVowels),
                    countTrailingRepeats(preeditLongVowels, tailLongVowels),
                    countTrailingRepeats(preeditHira, tailExactVowels),
                    countTrailingRepeats(preeditExactVowels, tailExactVowels)
                )
                if (repeatInResult > repeatInPreedit && repeatInResult >= 2) {
                    result = result.dropLast(unitLen)
                    trimmed = true
                    break
                }
            }
            if (!trimmed) return result
        }
        return result
    }

    private fun expandChoonToVowels(hira: String, oRowToU: Boolean): String {
        if (!hira.contains('ー')) return hira
        val sb = StringBuilder(hira.length)
        var prev: Char = '\u0000'
        for (ch in hira) {
            if (ch == 'ー' && prev != '\u0000') {
                val expanded = vowelForHiragana(prev, oRowToU)
                sb.append(expanded)
                prev = expanded
            } else {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    private fun vowelForHiragana(ch: Char, oRowToU: Boolean): Char = when (ch) {
        in "あぁかがさざただなはばぱまやゃらわゎ" -> 'あ'
        in "いぃきぎしじちぢにひびぴみり" -> 'い'
        in "うぅくぐすずつづぬふぶぷむゆゅるゔ" -> 'う'
        in "えぇけげせぜてでねへべぺめれ" -> if (oRowToU) 'い' else 'え'
        in "おぉこごそぞとどのほぼぽもよょろを" -> if (oRowToU) 'う' else 'お'
        else -> 'ー'
    }

    private fun isPureKanaOrPunct(s: String): Boolean {
        if (s.isEmpty()) return false
        return s.all { ch ->
            ch in '\u3041'..'\u3096' || // Hiragana
                ch in '\u30A1'..'\u30F6' || // Katakana
                ch == 'ー' ||
                ch == '。' || ch == '、' || ch == '！' || ch == '？' || ch == '!' || ch == '?'
        }
    }

    private fun katakanaToHiragana(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            if (ch in '\u30A1'..'\u30F6') {
                sb.append((ch.code - 0x60).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun countTrailingRepeats(text: String, unit: String): Int {
        if (unit.isEmpty() || text.length < unit.length) return 0
        var count = 0
        var end = text.length
        while (end >= unit.length && text.regionMatches(end - unit.length, unit, 0, unit.length)) {
            count++
            end -= unit.length
        }
        return count
    }

    private fun sanitizeContext(raw: String, maxChars: Int, fromEnd: Boolean): String {
        if (raw.isBlank() || maxChars <= 0) return ""
        val normalized = preprocessForZenzTokenizer(raw).trim('\u3000')
        return if (normalized.length > maxChars) {
            if (fromEnd) takeLastSurrogateSafe(normalized, maxChars) else takeSurrogateSafe(normalized, maxChars)
        } else {
            normalized
        }
    }
}
