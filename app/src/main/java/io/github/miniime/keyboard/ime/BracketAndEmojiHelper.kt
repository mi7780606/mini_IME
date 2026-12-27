package io.github.miniime.keyboard.ime

import io.github.miniime.keyboard.data.EmojiAndKaomojiCatalog
import io.github.miniime.keyboard.engine.CandidateItem

/**
 * Utility for moving cursor inside empty paired brackets (e.g. (), 「」, 『』, 【】) after commit
 * and injecting matching offline emoji candidates into the prediction strip.
 */
object BracketAndEmojiHelper {

    private val emptyBracketPairs: Set<String> = setOf(
        "()",
        "（）",
        "「」",
        "『』",
        "【】",
        "[]",
        "［］",
        "{}",
        "｛｝",
        "<>",
        "＜＞",
        "〈〉",
        "《》",
        "〔〕",
        "\"\"",
        "''",
        "“”",
        "‘’"
    )

    /**
     * Returns how many characters left to move the cursor after committing [committedText]
     * so the cursor lands cleanly inside empty paired brackets like `(|)` or `「|」`.
     */
    fun cursorBackOffsetForBrackets(committedText: String): Int {
        if (committedText.length == 2 && committedText in emptyBracketPairs) {
            return 1
        }
        return 0
    }

    /**
     * Injects matching offline emoji candidates into the candidate list based on the current reading
     * (supporting both Japanese hiragana readings and English keywords), avoiding duplicates.
     */
    fun injectEmojiCandidates(
        reading: String,
        baseCandidates: List<CandidateItem>,
        maxEmojis: Int = 4
    ): List<CandidateItem> {
        val q = reading.trim().lowercase()
        if (q.length < 2) return baseCandidates

        val matches = EmojiAndKaomojiCatalog.searchEmojisForPrediction(q, maxEmojis)
        if (matches.isEmpty()) return baseCandidates

        val existingValues = baseCandidates.mapTo(HashSet()) { it.value }
        val toAdd = matches
            .filter { it.emoji !in existingValues }
            .mapIndexed { idx, entry ->
                CandidateItem(
                    id = -10000 - idx,
                    value = entry.emoji,
                    reading = q,
                    annotation = "emoji",
                    isSynthetic = true
                )
            }
        if (toAdd.isEmpty()) return baseCandidates

        // Place emoji candidates comfortably after top text conversions without splitting a contiguous EN block
        var insertPos = minOf(3, baseCandidates.size)
        while (insertPos < baseCandidates.size && insertPos > 0 &&
            baseCandidates[insertPos - 1].annotation == "EN" &&
            baseCandidates[insertPos].annotation == "EN"
        ) {
            insertPos++
        }
        val merged = ArrayList<CandidateItem>(baseCandidates.size + toAdd.size)
        merged.addAll(baseCandidates.subList(0, insertPos))
        merged.addAll(toAdd)
        merged.addAll(baseCandidates.subList(insertPos, baseCandidates.size))
        return merged
    }
}
