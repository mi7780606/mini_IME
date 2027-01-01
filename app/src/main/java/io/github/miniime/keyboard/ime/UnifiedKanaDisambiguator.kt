package io.github.miniime.keyboard.ime

/**
 * Pure-Kotlin disambiguator for the experimental "unified modifier + AI auto-judgment" mode.
 *
 * When enabled, the user performs ONE single modifier gesture on any modifiable kana
 * (no need to distinguish ば vs ぱ, っ vs づ, or ぅ vs ゔ). This helper:
 * 1. Tracks ambiguous positions within the current composing preedit across inserts/backspaces.
 * 2. Generates bounded alternative readings (capped to max 4, focusing on the latest 2 ambiguous slots).
 * 3. Scores readings & on-device Zenzai AI outputs using Japanese phonotactics, loanword/user
 *    dictionaries, learning history, and conversion quality so the intended word wins automatically
 *    while exposing any plausible runner-up as a 1-tap candidate.
 */
object UnifiedKanaDisambiguator {

    data class AmbiguousSlot(
        val index: Int,
        val primary: Char,
        val alternative: Char
    )

    data class EvaluatedAiVariant(
        val reading: String,
        val output: String,
        val isKnownDictionary: Boolean = false,
        val hasLearnedPreference: Boolean = false
    )

    data class DisambiguatedAiResult(
        val bestReading: String,
        val bestOutput: String,
        val runnerUpOutput: String? = null
    )

    private val invalidAfterSmallTsu: Set<Char> = setOf(
        'あ', 'い', 'う', 'え', 'お',
        'ぁ', 'ぃ', 'ぅ', 'ぇ', 'ぉ',
        'ん', 'ー', 'っ',
        'な', 'に', 'ぬ', 'ね', 'の',
        'ま', 'み', 'む', 'め', 'も',
        'や', 'ゆ', 'よ', 'ゃ', 'ゅ', 'ょ',
        'ら', 'り', 'る', 'れ', 'ろ',
        'わ', 'を', 'ゎ'
    )

    private val commonBeforeSmallTsuTarget: Set<Char> = setOf(
        'か', 'き', 'く', 'け', 'こ',
        'さ', 'し', 'す', 'せ', 'そ',
        'た', 'ち', 'つ', 'て', 'と',
        'ぱ', 'ぴ', 'ぷ', 'ぺ', 'ぽ',
        'は', 'ひ', 'ふ', 'へ', 'ほ',
        'ば', 'び', 'ぶ', 'べ', 'ぼ',
        'が', 'ぎ', 'ぐ', 'げ', 'ご',
        'ざ', 'じ', 'ず', 'ぜ', 'ぞ',
        'だ', 'ぢ', 'づ', 'で', 'ど'
    )

    private val commonDzuPatterns: List<String> = listOf(
        "つづ", "きづ", "かづ", "みづ", "づつ", "づけ", "づき", "づく",
        "づらい", "づら", "づくり", "づめ", "づまり", "づたい", "づよい",
        "づかい", "づける", "づいた", "づいて", "づい", "たづな", "かなづち",
        "みかづき", "かたづ", "こづち", "こづかい", "うなづ", "ちかづ", "おとづ"
    )

    private val validBeforeSmallU: Set<Char> = setOf(
        'ふ', 'と', 'ど', 'う', 'く', 'す', 'つ', 'ぬ', 'む', 'ゆ', 'る', 'ぶ', 'ぷ', 'ず', 'ぐ'
    )

    private val commonAfterVu: Set<Char> = setOf(
        'ぁ', 'ぃ', 'ぇ', 'ぉ', 'あ', 'い', 'え', 'お', 'ー'
    )

    /**
     * Updates tracked ambiguous slot indices after a single-character insertion at [insertIndex].
     */
    fun onCharInserted(
        slots: MutableList<AmbiguousSlot>,
        insertIndex: Int,
        newSlotPair: Pair<Char, Char>?
    ) {
        for (i in slots.indices) {
            val s = slots[i]
            if (s.index >= insertIndex) {
                slots[i] = s.copy(index = s.index + 1)
            }
        }
        if (newSlotPair != null && insertIndex >= 0) {
            slots.removeAll { it.index == insertIndex }
            slots.add(AmbiguousSlot(insertIndex, newSlotPair.first, newSlotPair.second))
            slots.sortBy { it.index }
        }
    }

    /**
     * Updates tracked ambiguous slot indices after deleting the character at [deletedIndex].
     */
    fun onCharDeleted(slots: MutableList<AmbiguousSlot>, deletedIndex: Int) {
        if (deletedIndex < 0) return
        val iter = slots.listIterator()
        while (iter.hasNext()) {
            val s = iter.next()
            when {
                s.index == deletedIndex -> iter.remove()
                s.index > deletedIndex -> iter.set(s.copy(index = s.index - 1))
            }
        }
    }

    /**
     * Prunes any stale slots that no longer match [preedit].
     */
    fun pruneInvalidSlots(slots: MutableList<AmbiguousSlot>, preedit: String) {
        slots.removeAll { s ->
            s.index !in preedit.indices ||
                (preedit[s.index] != s.primary && preedit[s.index] != s.alternative)
        }
    }

    /**
     * Generates up to [maxReadings] candidate hiragana readings by toggling the active ambiguous
     * slots in [preedit], ordered by phonotactic naturalness.
     */
    fun generateCandidateReadings(
        preedit: String,
        slots: List<AmbiguousSlot>,
        maxReadings: Int = 4
    ): List<String> {
        if (preedit.isEmpty() || maxReadings <= 1) return listOf(preedit)
        val validSlots = slots
            .filter { s ->
                s.index in preedit.indices &&
                    (preedit[s.index] == s.primary || preedit[s.index] == s.alternative)
            }
            .sortedBy { it.index }
            .takeLast(2) // Cap combinatorial expansion to at most 2^2 = 4 readings
        if (validSlots.isEmpty()) return listOf(preedit)

        val generated = LinkedHashSet<String>(4)
        val count = 1 shl validSlots.size
        for (mask in 0 until count) {
            val chars = preedit.toCharArray()
            for (bit in validSlots.indices) {
                val slot = validSlots[bit]
                chars[slot.index] = if ((mask and (1 shl bit)) == 0) slot.primary else slot.alternative
            }
            generated.add(String(chars))
        }

        return generated
            .sortedWith(
                compareByDescending<String> { phonotacticScore(it) }
                    .thenByDescending { if (it == preedit) 1 else 0 }
            )
            .take(maxReadings)
    }

    /**
     * Heuristic Japanese phonotactic naturalness score for a hiragana reading.
     * Higher is more natural; impossible sequences (like leading っ or っ before vowel/ん/な行)
     * receive strong negative penalties.
     */
    fun phonotacticScore(reading: String): Int {
        if (reading.isEmpty()) return 0
        var score = 0
        for (i in reading.indices) {
            val c = reading[i]
            when (c) {
                'っ' -> {
                    if (i == 0) {
                        score -= 60
                    } else if (i + 1 < reading.length) {
                        val next = reading[i + 1]
                        if (next in invalidAfterSmallTsu) {
                            score -= 45
                        } else if (next in commonBeforeSmallTsuTarget) {
                            score += 14
                        }
                    } else {
                        // Trailing っ at end of word is mild (common mid-typing or exclamation "あっ")
                        score += 2
                    }
                }
                'づ' -> {
                    if (i == 0 && reading.length >= 2 && reading[1] == 'つ') {
                        score += 12
                    }
                }
                'ぅ' -> {
                    if (i == 0) {
                        score -= 50
                    } else if (reading[i - 1] !in validBeforeSmallU) {
                        score -= 24
                    } else {
                        score += 8
                    }
                }
                'ゔ' -> {
                    if (i + 1 < reading.length && reading[i + 1] in commonAfterVu) {
                        score += 24
                    } else {
                        score -= 6
                    }
                }
            }
        }
        for (pat in commonDzuPatterns) {
            if (reading.contains(pat)) {
                score += 28
            }
        }
        return score
    }

    private fun isKanji(c: Char): Boolean = c.code in 0x4E00..0x9FFF || c == '々'
    private fun isKatakana(c: Char): Boolean = c.code in 0x30A1..0x30FA || c == 'ー'
    private fun isHiragana(c: Char): Boolean = c.code in 0x3041..0x3096 || c == 'ー'

    /**
     * Scores an on-device Zenzai AI output produced from [variant.reading].
     */
    fun scoreAiVariant(basePreedit: String, variant: EvaluatedAiVariant): Int {
        val out = variant.output.trim()
        val reading = variant.reading
        if (out.isEmpty()) return Int.MIN_VALUE / 4

        var score = phonotacticScore(reading)

        if (variant.isKnownDictionary) {
            score += 90
        }
        if (variant.hasLearnedPreference) {
            score += 75
        }

        val hasKanji = out.any { isKanji(it) }
        val allKatakana = out.isNotEmpty() && out.all { isKatakana(it) }
        val isRawEcho = out == reading
        val isPureHiragana = out.all { isHiragana(it) }

        when {
            isRawEcho -> score -= 28
            hasKanji -> {
                score += 56
                // Penalize suspiciously fragmented output that left invalid raw small-kana/dzu artifacts
                if (out.startsWith("っ") || out.contains("っん") || out.contains("っあ")) {
                    score -= 35
                }
            }
            allKatakana -> score += 36
            !isPureHiragana -> score += 24
            else -> score += 6
        }

        if (out.length > reading.length * 2 + 2) {
            score -= 70
        }
        if (reading == basePreedit) {
            score += 4
        }
        return score
    }

    /**
     * Picks the winning AI conversion among all evaluated reading variants and returns an optional
     * distinct plausible runner-up so genuinely ambiguous pairs (e.g. 気付く vs キック, パン vs 番)
     * remain 1-tap selectable in the candidate strip.
     */
    fun selectBestAiConversion(
        basePreedit: String,
        variants: List<EvaluatedAiVariant>
    ): DisambiguatedAiResult? {
        val nonEmpty = variants.filter { it.output.isNotBlank() }
        if (nonEmpty.isEmpty()) return null

        val ranked = nonEmpty
            .map { it to scoreAiVariant(basePreedit, it) }
            .sortedByDescending { it.second }

        val best = ranked.first().first
        val bestScore = ranked.first().second
        val runnerUp = ranked
            .drop(1)
            .firstOrNull { (cand, candScore) ->
                cand.output != best.output &&
                    cand.output != cand.reading &&
                    candScore >= bestScore - 70
            }
            ?.first
            ?.output

        return DisambiguatedAiResult(
            bestReading = best.reading,
            bestOutput = best.output,
            runnerUpOutput = runnerUp
        )
    }
}
