package io.github.miniime.keyboard.ime

import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import java.util.Locale

data class ConvertCycleStep(
    val value: String,
    val candidateIndex: Int? // index inside currentCandidates if present, null if synthesized
)

/**
 * Builds the 変換 key character-script conversion cycle in the exact order:
 * Hiragana -> Katakana -> Romaji (lowercase) -> Romaji (uppercase) -> Half-width Katakana
 * without duplicates, and builds dedicated Row-1 candidate items shown ONLY while cycling.
 */
object ConversionCycler {

    const val ANNOTATION_CYCLE = "CYCLE"

    fun buildCycle(
        preedit: String,
        candidates: List<CandidateItem>,
        rawRomaji: String = "",
        segmentOnly: Boolean = false
    ): List<ConvertCycleStep> {
        if (preedit.isEmpty()) return emptyList()

        val hiragana = preedit
        val katakana = FlickAndRomajiTables.hiraganaToKatakana(preedit)
        val romajiBase = rawRomaji.trim().ifEmpty {
            JapaneseEnglishCandidateHelper.hiraganaToRomaji(preedit).orEmpty()
        }
        val romajiLower = romajiBase.lowercase(Locale.US)
        val romajiUpper = romajiBase.uppercase(Locale.US)
        val halfWidthKatakana = FlickAndRomajiTables.hiraganaToHalfWidthKatakana(preedit)

        val steps = mutableListOf<ConvertCycleStep>()
        val seen = HashSet<String>(5)

        fun addValue(value: String) {
            if (value.isEmpty() || !seen.add(value)) return
            val idx = candidates.indexOfFirst { cand ->
                cand.value == value &&
                    if (segmentOnly) cand.reading == preedit else (cand.reading.isEmpty() || cand.reading == preedit)
            }.takeIf { it >= 0 }
            steps += ConvertCycleStep(value = value, candidateIndex = idx)
        }

        // Exact requested order: ひらがな -> カタカナ -> ローマ字(小文字) -> ローマ字(大文字) -> 半角カタカナ
        addValue(hiragana)
        addValue(katakana)
        addValue(romajiLower)
        addValue(romajiUpper)
        addValue(halfWidthKatakana)

        return steps
    }

    /**
     * Builds a classic conversion-candidate cycle over the visible Row-1 candidates.
     * When [skipDedicatedAiRow] is true, skips the dedicated top-row `"AI"` candidate so every
     * step maps to a visible chip in Row 1 (falling back to all candidates if none remain).
     */
    fun buildCandidateCycle(
        candidates: List<CandidateItem>,
        skipDedicatedAiRow: Boolean = false
    ): List<ConvertCycleStep> {
        if (candidates.isEmpty()) return emptyList()

        val filtered = if (skipDedicatedAiRow) {
            candidates.withIndex().filter { it.value.annotation != "AI" }
                .ifEmpty { candidates.withIndex().toList() }
        } else {
            candidates.withIndex().toList()
        }

        val steps = ArrayList<ConvertCycleStep>(filtered.size)
        val seen = HashSet<String>(filtered.size)
        for ((idx, cand) in filtered) {
            if (cand.value.isNotEmpty() && seen.add(cand.value)) {
                steps += ConvertCycleStep(value = cand.value, candidateIndex = idx)
            }
        }
        return steps
    }

    /**
     * Converts [steps] into Row-1 [CandidateItem]s shown exclusively during 変換 key cycling.
     * Strips `"AI"` annotation when reusing an existing candidate so 2-tier AI filtering never hides it.
     */
    fun buildCycleCandidates(
        activeSegment: String,
        steps: List<ConvertCycleStep>,
        currentCandidates: List<CandidateItem>
    ): List<CandidateItem> {
        return steps.mapIndexed { idx, step ->
            val matched = step.candidateIndex?.let { currentCandidates.getOrNull(it) }
                ?.takeIf { it.value == step.value }
            if (matched != null) {
                val safeAnnotation = if (matched.annotation == "AI") ANNOTATION_CYCLE else matched.annotation
                matched.copy(
                    reading = matched.reading.ifEmpty { activeSegment },
                    annotation = safeAnnotation
                )
            } else {
                CandidateItem(
                    id = -36000 - idx,
                    value = step.value,
                    reading = activeSegment,
                    annotation = ANNOTATION_CYCLE,
                    isSynthetic = true
                )
            }
        }
    }
}
