package io.github.miniime.keyboard.ime

import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.engine.LearningEngine

/**
 * SweetIME / azooKey-style real-time Live Conversion candidate selector.
 *
 * Picks the best live conversion for the exact active reading ([preedit]) while strictly avoiding
 * forward-completion predictions or partial-prefix suggestions:
 * 1. On-device AI candidate (Zenzai / sweet-zenz) matching [preedit] — highest context accuracy.
 * 2. Native Mozc exact-reading conversion (`reading.isEmpty() || reading == preedit`).
 *    Per Mozc's `CandidateWord` proto, `key` (`reading`) is only populated when the candidate's
 *    reading differs from the active composition (such as forward predictions or partial segments).
 * 3. Anti-flicker Romaji bridge for `JA_QWERTY` mid-syllable consonants (`きょう` -> `今日`,
 *    then typing `h` keeps `今日h` instead of flickering back to `きょうh`).
 */
object LiveConversionHelper {

    const val ANNOTATION_LIVE_BRIDGE = "LIVE_BRIDGE"
    const val ANNOTATION_LIVE_LEARNED = "LIVE_LEARNED"
    const val ANNOTATION_LIVE_USER_DICT = "LIVE_USER_DICT"

    fun selectLiveCandidate(
        preedit: String,
        candidates: List<CandidateItem>,
        preferAi: Boolean = true,
        previousPreedit: String = "",
        previousValue: String? = null,
        preferredCorrectionValue: String? = null,
        preferredUserDictValue: String? = null,
        allowUserDictionaryInNativeFallback: Boolean = false,
        strictAiOnly: Boolean = false
    ): CandidateItem? {
        if (preedit.isEmpty()) return null

        // -1. Optional User Dictionary exact-reading override (opt-in; default OFF):
        //     Allows abbreviations/phrases of any output length since the user explicitly registered
        //     this exact reading (>= 2 chars to prevent 1-char mid-word misfires).
        if (!preferredUserDictValue.isNullOrBlank() && preedit.length >= 2) {
            val matchedUserCand = candidates.firstOrNull { cand ->
                cand.value == preferredUserDictValue &&
                    (cand.reading.isEmpty() || cand.reading == preedit)
            }
            return matchedUserCand?.copy(
                annotation = ANNOTATION_LIVE_USER_DICT,
                isFromUserDictionary = true
            ) ?: CandidateItem(
                id = -33500,
                value = preferredUserDictValue,
                reading = preedit,
                annotation = ANNOTATION_LIVE_USER_DICT,
                isFromUserDictionary = true,
                isSynthetic = true
            )
        }

        // 0. Cautious personal learning override (works in both single-row and two-tier modes):
        //    Strictly exact-reading matches >= 2 chars; allows explicitly learned Hiragana ONLY for
        //    short standalone readings (2..4 chars, e.g. "うん" -> "うん"), never forward predictions.
        if (!preferredCorrectionValue.isNullOrBlank() &&
            preedit.length >= 2 &&
            (preferredCorrectionValue != preedit || preedit.length <= LearningEngine.SHORT_STANDALONE_MAX_CHARS) &&
            !looksLikeForwardPrediction(preedit, preferredCorrectionValue)
        ) {
            val matchedCand = candidates.firstOrNull { cand ->
                cand.value == preferredCorrectionValue &&
                    (cand.reading.isEmpty() || cand.reading == preedit)
            }
            return matchedCand?.copy(annotation = ANNOTATION_LIVE_LEARNED)
                ?: CandidateItem(
                    id = -34000,
                    value = preferredCorrectionValue,
                    reading = preedit,
                    annotation = ANNOTATION_LIVE_LEARNED,
                    isSynthetic = true
                )
        }

        // Two-tier dedicated AI row mode: Live Conversion commits ONLY the confirmed AI
        // candidate displayed in the upper row (never a lower-row Mozc/prediction candidate).
        if (strictAiOnly) {
            return candidates.firstOrNull { cand ->
                cand.annotation == "AI" &&
                    cand.value.isNotBlank() &&
                    (cand.reading.isEmpty() || cand.reading == preedit)
            }
        }

        // 1. Prefer Zenzai / sweet-zenz AI candidate (exact full-sentence context conversion)
        if (preferAi) {
            val aiCand = candidates.firstOrNull { cand ->
                cand.annotation == "AI" &&
                    cand.value.isNotBlank() &&
                    (cand.reading.isEmpty() || cand.reading == preedit)
            }
            if (aiCand != null) return aiCand
        }

        // Avoid jumpy 1-character conversions on the very first kana (e.g. き -> 木 while starting きょう)
        if (preedit.length < 2) return null

        // 2. Native Mozc exact-reading conversion (never forward completion or partial suggestion)
        val exactNative = candidates.filter { cand ->
            !cand.isSynthetic &&
                (allowUserDictionaryInNativeFallback || !cand.isFromUserDictionary) &&
                cand.value.isNotBlank() &&
                (cand.reading.isEmpty() || cand.reading == preedit) &&
                (!looksLikeForwardPrediction(preedit, cand.value) || isExactDateOrTimeAnnotation(cand.annotation))
        }
        val bestNative = exactNative.firstOrNull { !isEmojiLikeAnnotation(it.annotation) }
            ?: exactNative.firstOrNull()
        if (bestNative != null) return bestNative

        // 3. Anti-flicker Romaji bridge for JA_QWERTY mid-syllable typing (e.g. "きょう" -> "今日", + "h" -> "今日h")
        if (previousPreedit.isNotEmpty() &&
            !previousValue.isNullOrEmpty() &&
            preedit.length > previousPreedit.length &&
            preedit.startsWith(previousPreedit)
        ) {
            val suffix = preedit.substring(previousPreedit.length)
            if (suffix.length <= 2 && suffix.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                return CandidateItem(
                    id = -35000,
                    value = previousValue + suffix,
                    reading = preedit,
                    annotation = ANNOTATION_LIVE_BRIDGE,
                    isSynthetic = true
                )
            }
        }

        return null
    }

    /**
     * Guards against Mozc forward-completion predictions (e.g. reading "あぷり" -> "アプリストア")
     * whose protobuf `key` field was left empty. Exact Japanese conversions are never longer
     * than their hiragana reading by >= 2 Japanese characters, and multi-word ASCII completions
     * much longer than the reading are also rejected.
     */
    fun looksLikeForwardPrediction(reading: String, value: String): Boolean {
        if (reading.isEmpty() || value.isEmpty()) return false
        val hasJapanese = value.any { it.code >= 0x3000 }
        if (hasJapanese) {
            return value.length > reading.length + 1
        }
        // Catch pure-ASCII multi-word forward predictions (e.g. "あんど" -> "Android Studio")
        return value.contains(' ') && value.length > reading.length * 2 + 2
    }

    private fun isExactDateOrTimeAnnotation(annotation: String): Boolean {
        if (annotation.isEmpty()) return false
        return annotation.contains("日付") || annotation.contains("時刻") || annotation.contains("曜日")
    }

    private fun isEmojiLikeAnnotation(annotation: String): Boolean {
        if (annotation.isEmpty()) return false
        return annotation.contains("絵文字") || annotation.equals("emoji", ignoreCase = true)
    }
}
