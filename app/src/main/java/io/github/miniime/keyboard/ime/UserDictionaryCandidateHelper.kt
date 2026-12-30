package io.github.miniime.keyboard.ime

import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.engine.UserDictWord

/**
 * Enforces tight, predictable matching for User Dictionary (単語登録) entries so short registered
 * readings (e.g. "く" -> "〇〇") ONLY trigger when actually typing that reading — never hijacking
 * longer unrelated words like "くりすますぷれぜんと" via Mozc partial suggestions or lattice splits.
 *
 * Caches pre-indexed maps per immutable [userDictEntries] snapshot so per-keystroke filtering
 * does zero redundant dictionary scans.
 */
object UserDictionaryCandidateHelper {

    private class CachedIndex(
        val source: List<UserDictWord>,
        val wordsByExactReading: Map<String, List<String>>,
        val liveWordsByExactReading: Map<String, List<String>>,
        val readingsByWord: Map<String, List<String>>,
        val singleCharUserWords: Set<String>,
        val entriesByFirstChar: Map<Char, List<Pair<String, String>>>
    )

    @Volatile
    private var cachedIndex: CachedIndex? = null

    private fun indexFor(entries: List<UserDictWord>): CachedIndex {
        val current = cachedIndex
        if (current != null && current.source === entries) {
            return current
        }
        val wordsByReading = HashMap<String, MutableList<String>>()
        val liveWordsByReading = HashMap<String, MutableList<String>>()
        val readingsByWord = HashMap<String, MutableList<String>>()
        val singleCharWords = HashSet<String>()
        val byFirstChar = HashMap<Char, MutableList<Pair<String, String>>>()

        for (entry in entries) {
            val r = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(entry.reading)
            val w = entry.word.trim()
            if (r.isEmpty() || w.isEmpty()) continue
            if (entry.pos.substringBefore(":").trim() == "抑制単語") continue

            wordsByReading.getOrPut(r) { mutableListOf() }.let { list ->
                if (w !in list) list += w
            }
            if (entry.applyToLiveConversion) {
                liveWordsByReading.getOrPut(r) { mutableListOf() }.let { list ->
                    if (w !in list) list += w
                }
            }
            readingsByWord.getOrPut(w) { mutableListOf() }.let { list ->
                if (r !in list) list += r
            }
            if (r.length == 1) {
                singleCharWords += w
            }
            byFirstChar.getOrPut(r[0]) { mutableListOf() }.add(r to w)
        }

        return CachedIndex(
            source = entries,
            wordsByExactReading = wordsByReading,
            liveWordsByExactReading = liveWordsByReading,
            readingsByWord = readingsByWord,
            singleCharUserWords = singleCharWords,
            entriesByFirstChar = byFirstChar
        ).also { cachedIndex = it }
    }

    fun hasExactReading(
        preedit: String,
        userDictEntries: List<UserDictWord>
    ): Boolean {
        return findExactMatch(preedit, userDictEntries) != null
    }

    /**
     * Returns the top registered word whose normalized reading matches [preedit] exactly, or null.
     * Uses the pre-indexed cached map (O(1) per keystroke, zero scan).
     */
    fun findExactMatch(
        preedit: String,
        userDictEntries: List<UserDictWord>
    ): String? {
        if (userDictEntries.isEmpty()) return null
        val lookupKey = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(preedit)
        if (lookupKey.isEmpty()) return null
        return indexFor(userDictEntries).wordsByExactReading[lookupKey]?.firstOrNull()
    }

    /**
     * Resolves an exact-reading User Dictionary match eligible for Live Conversion.
     * - When [globalEnabled] is true, any registered entry matches.
     * - When [globalEnabled] is false, ONLY entries with individual [UserDictWord.applyToLiveConversion]
     *   enabled match (allowing per-word live conversion opt-in while keeping global OFF).
     */
    fun findLiveExactMatch(
        preedit: String,
        userDictEntries: List<UserDictWord>,
        globalEnabled: Boolean
    ): String? {
        if (userDictEntries.isEmpty()) return null
        val lookupKey = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(preedit)
        if (lookupKey.isEmpty()) return null
        val idx = indexFor(userDictEntries)
        return if (globalEnabled) {
            idx.liveWordsByExactReading[lookupKey]?.firstOrNull()
                ?: idx.wordsByExactReading[lookupKey]?.firstOrNull()
        } else {
            idx.liveWordsByExactReading[lookupKey]?.firstOrNull()
        }
    }

    /**
     * Returns true when [preedit] (after reading normalization) exactly matches or is a prefix
     * of any registered User Dictionary reading. Used in English mode so registered shortcuts
     * containing symbols or digits (e.g. `@`, `@g`, `tel1`, `/s`) compose and surface candidates
     * without interfering with normal punctuation/digit typing when no such entry exists.
     */
    fun hasMatchingReading(
        preedit: String,
        userDictEntries: List<UserDictWord>
    ): Boolean {
        if (userDictEntries.isEmpty()) return false
        val lookupKey = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(preedit)
        if (lookupKey.isEmpty()) return false
        val idx = indexFor(userDictEntries)
        if (idx.wordsByExactReading.containsKey(lookupKey)) return true
        val bucket = idx.entriesByFirstChar[lookupKey[0]] ?: return false
        return bucket.any { (r, _) -> r.startsWith(lookupKey) }
    }

    fun filterAndRank(
        preedit: String,
        candidates: List<CandidateItem>,
        userDictEntries: List<UserDictWord>
    ): List<CandidateItem> {
        val cleanPreedit = preedit.trim()
        if (cleanPreedit.isEmpty()) return candidates
        val lookupKey = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(cleanPreedit)
        if (lookupKey.isEmpty()) return candidates

        val idx = indexFor(userDictEntries)
        val exactWords = LinkedHashSet<String>()
        idx.wordsByExactReading[lookupKey]?.let { exactWords.addAll(it) }

        // Map forward word -> its full registered reading so synthetic forward entries store the
        // full reading (never mislearned as an exact match for the truncated prefix!).
        val validForwardWordToReading = LinkedHashMap<String, String>()
        if (lookupKey.length >= 2) {
            val bucket = idx.entriesByFirstChar[lookupKey[0]]
            if (bucket != null) {
                for ((r, w) in bucket) {
                    if (r != lookupKey && isValidForwardMatch(lookupKey, r)) {
                        validForwardWordToReading.putIfAbsent(w, r)
                    }
                }
            }
        }

        val readingsByWord = idx.readingsByWord
        val singleCharUserWords = idx.singleCharUserWords
        val filtered = ArrayList<CandidateItem>(candidates.size)

        for (cand in candidates) {
            val candReading = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(cand.reading)
            val isPartialPrefix = candReading.isNotEmpty() &&
                candReading != lookupKey &&
                lookupKey.startsWith(candReading)

            // 1. Drop 1-char partial suggestions from Mozc when user is typing a 2+ char word
            if (isPartialPrefix && candReading.length == 1 && lookupKey.length >= 2) {
                continue
            }

            // 2. Drop partial-prefix User Dictionary candidates (registered reading shorter than preedit)
            if (isPartialPrefix && (cand.isFromUserDictionary || cand.value in readingsByWord)) {
                continue
            }

            // 3. Check all candidates flagged USER_DICTIONARY or matching a user-dict word
            val registeredReadings = readingsByWord[cand.value]
            if (cand.isFromUserDictionary) {
                if (registeredReadings != null) {
                    val matchesExact = cand.value in exactWords
                    val matchesForward = cand.value in validForwardWordToReading
                    if (!matchesExact && !matchesForward) {
                        continue
                    }
                } else if (candReading.isNotEmpty() && candReading != lookupKey) {
                    if (!isValidForwardMatch(lookupKey, candReading)) {
                        continue
                    }
                } else if (lookupKey.length >= 2 && singleCharUserWords.any {
                        it.length >= 2 && cand.value.startsWith(it) && cand.value.length > it.length
                    }
                ) {
                    continue
                }
            } else if (registeredReadings != null && candReading.isNotEmpty() && candReading != lookupKey) {
                if (lookupKey.startsWith(candReading) || !isValidForwardMatch(lookupKey, candReading)) {
                    continue
                }
            }

            filtered += cand
        }

        if (exactWords.isEmpty() && validForwardWordToReading.isEmpty()) {
            return filtered
        }

        val byValue = LinkedHashMap<String, CandidateItem>(filtered.size)
        for (c in filtered) {
            byValue.putIfAbsent(c.value, c)
        }

        val result = ArrayList<CandidateItem>(filtered.size + exactWords.size)
        val emitted = HashSet<String>(filtered.size + exactWords.size)

        val firstIsAi = filtered.firstOrNull()?.annotation == "AI"
        if (firstIsAi) {
            val ai = filtered[0]
            if (emitted.add(ai.value)) {
                result += ai
            }
        }

        // 1. Place exact-reading user dictionary matches right at the top
        var synthId = -25000
        for (word in exactWords) {
            if (!emitted.add(word)) continue
            val existing = byValue[word]
            result += existing?.copy(isFromUserDictionary = true) ?: CandidateItem(
                id = synthId--,
                value = word,
                reading = cleanPreedit,
                isFromUserDictionary = true,
                isSynthetic = true
            )
        }

        // 2. Emit non-forward-user-dict candidates first, keeping forward user-dict entries after top 2 exact conversions
        val deferredForward = ArrayList<CandidateItem>(4)
        for (c in filtered) {
            if (c.value in emitted) continue
            val isForwardOnlyUser = c.value in validForwardWordToReading && c.value !in exactWords
            if (isForwardOnlyUser) {
                deferredForward += c
            } else if (emitted.add(c.value)) {
                result += c
            }
        }

        // Also ensure valid forward user-dict entries are available even if Mozc didn't surface them
        for ((word, fullReading) in validForwardWordToReading) {
            if (word in emitted || deferredForward.any { it.value == word }) continue
            deferredForward += CandidateItem(
                id = synthId--,
                value = word,
                reading = fullReading,
                isFromUserDictionary = true,
                isSynthetic = true
            )
        }

        if (deferredForward.isNotEmpty()) {
            val insertPos = minOf(2, result.size)
            val toAdd = deferredForward.filter { emitted.add(it.value) }.take(3)
            result.addAll(insertPos, toAdd)
        }

        return result
    }

    /**
     * Strict forward-prefix match rule for User Dictionary entries:
     * - Requires at least 2 characters typed (`preedit.length >= 2`) so 1-char typing is never flooded.
     * - For short registered readings (3-4 chars), 2+ chars suffice (e.g. "めー" -> "めーる").
     * - For longer registered readings (5+ chars), requires at least 50% of the reading typed.
     */
    fun isValidForwardMatch(preedit: String, registeredReading: String): Boolean {
        if (preedit.length < 2) return false
        if (registeredReading.length <= preedit.length) return false
        if (!registeredReading.startsWith(preedit)) return false
        if (registeredReading.length <= 4) return true
        return preedit.length * 10 >= registeredReading.length * 5
    }
}
