package io.github.miniime.keyboard.engine

import android.content.Context
import kotlin.math.abs
import kotlin.math.min

/**
 * Offline English word prediction and autocorrect engine.
 * Uses a frequency-ranked dictionary from `assets/en_words.txt` indexed by first character,
 * explicit contraction/pronoun expansion (`i` -> `I`, `dont` -> `don't`, `im` -> `I'm`),
 * safe Damerau-Levenshtein fuzzy correction (preventing short-word false deletions like
 * `am` -> `a` or `man` -> `an`), capitalization matching, suppression awareness, and
 * on-device personal frequency learning.
 */
class EnglishPredictionEngine(
    private val context: Context? = null
) {
    companion object {
        /**
         * Explicit high-confidence pronoun & contraction expansions for natural mobile English typing.
         */
        private val CONTRACTION_EXPANSIONS: Map<String, String> = mapOf(
            "i" to "I",
            "im" to "I'm",
            "i'm" to "I'm",
            "ive" to "I've",
            "i've" to "I've",
            "i'll" to "I'll",
            "i'd" to "I'd",
            "dont" to "don't",
            "cant" to "can't",
            "wont" to "won't",
            "thats" to "that's",
            "didnt" to "didn't",
            "doesnt" to "doesn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "havent" to "haven't",
            "hasnt" to "hasn't",
            "hadnt" to "hadn't",
            "wouldnt" to "wouldn't",
            "couldnt" to "couldn't",
            "shouldnt" to "shouldn't",
            "youre" to "you're",
            "theyre" to "they're",
            "shes" to "she's",
            "youve" to "you've",
            "weve" to "we've",
            "theyve" to "they've",
            "youll" to "you'll",
            "theyll" to "they'll",
            "whats" to "what's",
            "whos" to "who's",
            "wheres" to "where's",
            "hows" to "how's",
            "theres" to "there's",
            "heres" to "here's",
            "lets" to "let's",
            "teh" to "the",
            "nad" to "and",
            "taht" to "that",
            "wiht" to "with",
            "hte" to "the",
            "adn" to "and"
        )

        private val QWERTY_ADJACENT: Map<Char, String> = mapOf(
            'q' to "wa", 'w' to "qase", 'e' to "wsdr", 'r' to "edft", 't' to "rfgy",
            'y' to "tghu", 'u' to "yhji", 'i' to "ujko", 'o' to "iklp", 'p' to "ol",
            'a' to "qwsz", 's' to "qwedxz", 'd' to "erfcxs", 'f' to "rtgvcd", 'g' to "tyhbvf",
            'h' to "yujnbg", 'j' to "uikmnh", 'k' to "iolmj", 'l' to "opk",
            'z' to "asx", 'x' to "zsdc", 'c' to "xdfv", 'v' to "cfgb", 'b' to "vghn",
            'n' to "bhjm", 'm' to "njk"
        )

        /**
         * Returns true when replacing short 2..3 char [typedLower] with [candidateLower] is a safe
         * single adjacent transposition (e.g. "teh" -> "the") or same-length QWERTY-neighbor slip.
         * Never allows single-character deletion/insertion on 2..3 char words (preventing
         * destructive corrections like "am" -> "a", "man" -> "an", "put" -> "but").
         */
        internal fun isSafeShortWordAutocorrect(typedLower: String, candidateLower: String): Boolean {
            // Never fuzzy-autocorrect 1..2 letter tokens (prevents "am"->"an", "ok"->"on", "id"->"is");
            // high-confidence short expansions like "i"->"I" / "im"->"I'm" are handled by CONTRACTION_EXPANSIONS.
            if (typedLower.length < 3 || typedLower.length != candidateLower.length) return false
            val len = typedLower.length
            var diff1 = -1
            var diff2 = -1
            for (i in 0 until len) {
                if (typedLower[i] != candidateLower[i]) {
                    if (diff1 == -1) {
                        diff1 = i
                    } else if (diff2 == -1) {
                        diff2 = i
                    } else {
                        return false
                    }
                }
            }
            if (diff1 == -1) return false
            // Adjacent transposition (e.g. "teh" -> "the", "hte" -> "the")
            if (diff2 != -1) {
                return diff2 == diff1 + 1 &&
                    typedLower[diff1] == candidateLower[diff2] &&
                    typedLower[diff2] == candidateLower[diff1]
            }
            // Single-char substitution only when keys are physically adjacent on QWERTY
            return QWERTY_ADJACENT[typedLower[diff1]]?.contains(candidateLower[diff1]) == true
        }
    }

    private val lock = Any()

    @Volatile
    private var loaded = false

    @Volatile
    private var wordsWithRank: List<Pair<String, Int>> = emptyList()

    @Volatile
    private var wordsByFirstChar: Map<Char, List<Pair<String, Int>>> = emptyMap()

    @Volatile
    private var wordSet: Set<String> = emptySet()

    @Volatile
    var suppressionPredicate: ((String) -> Boolean)? = null

    private val learnedFreq = HashMap<String, Int>()
    private val currentWord = StringBuilder()

    fun loadIfNeeded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val localWords = ArrayList<Pair<String, Int>>(4000)
            val localSet = HashSet<String>(5000)
            val localBuckets = HashMap<Char, MutableList<Pair<String, Int>>>(32)
            try {
                val ctx = context ?: throw IllegalStateException("No Context provided")
                ctx.assets.open("en_words.txt").bufferedReader().useLines { lines ->
                    var rank = 0
                    lines.forEach { raw ->
                        val w = raw.trim().lowercase()
                        if (w.isNotEmpty() && !w.startsWith("#") && localSet.add(w)) {
                            val pair = w to rank++
                            localWords += pair
                            localBuckets.getOrPut(w[0]) { ArrayList(128) }.add(pair)
                        }
                    }
                }
            } catch (_: Throwable) {
                listOf("the", "be", "to", "of", "and", "a", "in", "that", "have", "i", "it", "for", "not", "on", "with", "hello", "world", "am", "put", "said", "went")
                    .forEachIndexed { i, w ->
                        val low = w.lowercase()
                        if (localSet.add(low)) {
                            val pair = low to i
                            localWords += pair
                            localBuckets.getOrPut(low[0]) { ArrayList(16) }.add(pair)
                        }
                    }
            }
            wordsWithRank = localWords
            wordsByFirstChar = localBuckets
            wordSet = localSet
            loaded = true
        }
    }

    /**
     * Test-only dictionary injection so JVM unit tests can verify autocorrect & bucketing without Android Assets.
     */
    internal fun loadWordListForTest(words: List<String>) = synchronized(lock) {
        val localWords = ArrayList<Pair<String, Int>>(words.size)
        val localSet = HashSet<String>(words.size * 2)
        val localBuckets = HashMap<Char, MutableList<Pair<String, Int>>>(32)
        var rank = 0
        for (raw in words) {
            val w = raw.trim().lowercase()
            if (w.isNotEmpty() && localSet.add(w)) {
                val pair = w to rank++
                localWords += pair
                localBuckets.getOrPut(w[0]) { ArrayList() }.add(pair)
            }
        }
        wordsWithRank = localWords
        wordsByFirstChar = localBuckets
        wordSet = localSet
        loaded = true
    }

    fun composingWord(): String = synchronized(lock) { currentWord.toString() }

    /**
     * O(1) dictionary membership check (lock-free against immutable [wordSet]).
     */
    fun containsWord(word: String): Boolean {
        val lower = word.trim().lowercase()
        return lower.isNotEmpty() && lower in wordSet
    }

    fun appendChar(ch: String): EngineResult {
        loadIfNeeded()
        synchronized(lock) {
            currentWord.append(ch)
            return buildResultLocked()
        }
    }

    fun backspace(): EngineResult = synchronized(lock) {
        if (currentWord.isEmpty()) return@synchronized EngineResult(consumed = false)
        currentWord.deleteCharAt(currentWord.length - 1)
        buildResultLocked()
    }

    fun reset(): EngineResult = synchronized(lock) {
        currentWord.clear()
        EngineResult(preedit = "", candidates = emptyList(), consumed = true)
    }

    /**
     * Commits current word on space/punctuation.
     * - Applies explicit pronoun/contraction expansion (`i` -> `I`, `dont` -> `don't`, `im` -> `I'm`)
     * - If autoCorrect is true and the word is unknown, applies high-confidence distance-1 correction
     *   while guarding short 2..3 char words against destructive deletion/substitution mistakes.
     * - Only increments [learnedFreq] when the word was NOT involuntarily replaced by autocorrect.
     */
    fun commitOnSeparator(separator: String, autoCorrect: Boolean, incognito: Boolean): EngineResult {
        loadIfNeeded()
        return synchronized(lock) {
            val typed = currentWord.toString()
            currentWord.clear()
            if (typed.isEmpty()) {
                return@synchronized EngineResult(committedText = separator, consumed = true)
            }
            val lower = typed.lowercase()
            var wasAutoCorrected = false
            val finalWord = if (autoCorrect) {
                val explicit = CONTRACTION_EXPANSIONS[lower]
                when {
                    explicit != null -> {
                        wasAutoCorrected = !explicit.equals(typed, ignoreCase = false)
                        applyCaseToExpansion(typed, explicit)
                    }
                    typed.length >= 2 && lower !in wordSet && learnedFreq[lower] == null && !lower.contains('\'') -> {
                        val candidate = findBestAutocorrect(typed)
                        if (candidate != null) {
                            wasAutoCorrected = true
                            candidate
                        } else {
                            typed
                        }
                    }
                    else -> typed
                }
            } else {
                typed
            }
            if (!incognito && !wasAutoCorrected) {
                val key = finalWord.lowercase()
                learnedFreq[key] = (learnedFreq[key] ?: 0) + 1
            }
            return@synchronized EngineResult(
                preedit = "",
                committedText = finalWord + separator,
                candidates = emptyList(),
                consumed = true
            )
        }
    }

    fun commitCandidate(candidateValue: String, appendSpace: Boolean, incognito: Boolean): EngineResult = synchronized(lock) {
        currentWord.clear()
        if (!incognito && candidateValue.isNotBlank()) {
            val key = candidateValue.lowercase()
            learnedFreq[key] = (learnedFreq[key] ?: 0) + 2
        }
        val text = if (appendSpace) "$candidateValue " else candidateValue
        EngineResult(
            preedit = "",
            committedText = text,
            candidates = emptyList(),
            consumed = true
        )
    }

    fun clearHistory() = synchronized(lock) {
        learnedFreq.clear()
    }

    fun restoreLearnedFrequencies(frequencies: Map<String, Int>) = synchronized(lock) {
        learnedFreq.clear()
        for ((word, count) in frequencies) {
            val key = word.trim().lowercase()
            if (key.isNotEmpty() && count > 0) {
                learnedFreq[key] = count
            }
        }
    }

    fun removeLearnedWord(word: String) = synchronized(lock) {
        learnedFreq.remove(word.trim().lowercase())
    }

    private fun buildResultLocked(): EngineResult {
        val typed = currentWord.toString()
        if (typed.isEmpty()) return EngineResult(preedit = "", candidates = emptyList(), consumed = true)
        val suggestions = suggestLocked(typed, maxCount = 8, allowFuzzy = true)
        return EngineResult(
            preedit = typed,
            cursor = typed.length,
            candidates = suggestions.mapIndexed { idx, w -> CandidateItem(id = idx, value = w, reading = typed) },
            consumed = true
        )
    }

    fun suggest(typed: String, maxCount: Int = 8, allowFuzzy: Boolean = true): List<String> {
        loadIfNeeded()
        return synchronized(lock) {
            suggestLocked(typed, maxCount, allowFuzzy)
        }
    }

    private fun isAllCapsWord(typed: String): Boolean {
        // Require at least 2 letter characters so contractions like "I'" don't turn into "I'M".
        var letterCount = 0
        for (ch in typed) {
            if (ch.isLetter()) {
                if (!ch.isUpperCase()) return false
                letterCount++
            }
        }
        return letterCount >= 2
    }

    private fun applyCaseToExpansion(typed: String, expansion: String): String = when {
        isAllCapsWord(typed) -> expansion.uppercase()
        typed.firstOrNull()?.isUpperCase() == true -> expansion.replaceFirstChar { it.uppercaseChar() }
        else -> expansion
    }

    private fun isSuppressedWord(lowerWord: String): Boolean {
        return suppressionPredicate?.invoke(lowerWord) == true
    }

    private fun suggestLocked(typed: String, maxCount: Int, allowFuzzy: Boolean): List<String> {
        val lower = typed.lowercase()
        val results = LinkedHashSet<String>()
        val dict = wordSet

        val isAllCaps = isAllCapsWord(typed)
        val isCapitalized = typed.firstOrNull()?.isUpperCase() == true

        fun applyCase(word: String): String = when {
            isAllCaps -> word.uppercase()
            isCapitalized -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }

        // Explicit pronoun / contraction suggestion first (e.g. "im" -> "I'm", "dont" -> "don't")
        CONTRACTION_EXPANSIONS[lower]?.let { exp ->
            if (!isSuppressedWord(exp.lowercase())) {
                results += applyCaseToExpansion(typed, exp)
            }
        }

        // Exact dictionary match
        if (lower in dict && !isSuppressedWord(lower)) {
            results += applyCase(lower)
        }

        // Learned words starting with prefix
        if (learnedFreq.isNotEmpty()) {
            learnedFreq.entries
                .asSequence()
                .filter { it.key.startsWith(lower) && !isSuppressedWord(it.key) }
                .sortedByDescending { it.value }
                .take(3)
                .forEach { results += applyCase(it.key) }
        }

        // Fast first-char bucketed prefix completions by frequency rank (~26x fewer comparisons)
        if (results.size < maxCount && lower.isNotEmpty()) {
            val bucket = wordsByFirstChar[lower[0]].orEmpty()
            for ((word, _) in bucket) {
                if (word.startsWith(lower) && !isSuppressedWord(word)) {
                    results += applyCase(word)
                    if (results.size >= maxCount) break
                }
            }
        }

        // Fuzzy autocorrect candidates (Damerau-Levenshtein <= 2) using zero-allocation flat DP rows.
        if (allowFuzzy && results.size < maxCount && lower.length >= 2) {
            val maxDist = if (lower.length <= 4) 1 else 2
            val fuzzy = ArrayList<Pair<String, Int>>(16)
            val scratch = DpScratch(lower.length + maxDist + 4)
            val words = wordsWithRank
            for ((word, rank) in words) {
                val lenDiff = abs(word.length - lower.length)
                if (lenDiff > maxDist) continue
                val firstMismatch = word.isNotEmpty() && word[0] != lower[0] && (word.length <= 1 || word[1] != lower[0])
                val effectiveMaxDist = if (firstMismatch && lower.length > 3) 1 else maxDist
                if (lenDiff > effectiveMaxDist) continue
                if (lower.length <= 3 && !isSafeShortWordAutocorrect(lower, word)) continue
                if (isSuppressedWord(word)) continue
                val dist = damerauLevenshtein(lower, word, effectiveMaxDist, scratch)
                if (dist in 1..effectiveMaxDist) {
                    val score = dist * 10000 + rank
                    fuzzy += word to score
                }
            }
            fuzzy.sortBy { it.second }
            for ((word, _) in fuzzy) {
                results += applyCase(word)
                if (results.size >= maxCount) break
            }
        }

        // Ensure literal typed text is always selectable (placed right after explicit pronoun/contraction expansion)
        val finalList = results.toMutableList()
        if (typed !in finalList) {
            val hasExplicitExpansion = CONTRACTION_EXPANSIONS.containsKey(lower) && finalList.isNotEmpty()
            finalList.add(if (hasExplicitExpansion) 1 else 0, typed)
        }
        return finalList.take(maxCount)
    }

    private fun findBestAutocorrect(typed: String): String? {
        val lower = typed.lowercase()
        var bestWord: String? = null
        var bestScore = Int.MAX_VALUE
        val scratch = DpScratch(lower.length + 3)
        val isShort = lower.length <= 3
        for ((word, rank) in wordsWithRank) {
            if (isShort) {
                if (!isSafeShortWordAutocorrect(lower, word)) continue
            } else {
                if (abs(word.length - lower.length) > 1) continue
            }
            if (isSuppressedWord(word)) continue
            val dist = damerauLevenshtein(lower, word, 1, scratch)
            if (dist == 1 && rank < bestScore) {
                bestScore = rank
                bestWord = word
            }
        }
        if (bestWord == null) return null
        val isAllCaps = isAllCapsWord(typed)
        val isCapitalized = typed.firstOrNull()?.isUpperCase() == true
        return when {
            isAllCaps -> bestWord.uppercase()
            isCapitalized -> bestWord.replaceFirstChar { it.uppercaseChar() }
            else -> bestWord
        }
    }

    private class DpScratch(initialCap: Int) {
        var prev2 = IntArray(initialCap)
        var prev1 = IntArray(initialCap)
        var curr = IntArray(initialCap)

        fun ensureCapacity(minSize: Int) {
            if (curr.size < minSize) {
                val cap = maxOf(minSize, curr.size * 2)
                prev2 = IntArray(cap)
                prev1 = IntArray(cap)
                curr = IntArray(cap)
            }
        }
    }

    private fun damerauLevenshtein(a: String, b: String, maxDist: Int, scratch: DpScratch): Int {
        val m = a.length
        val n = b.length
        if (abs(m - n) > maxDist) return maxDist + 1
        scratch.ensureCapacity(n + 1)
        var prev2 = scratch.prev2
        var prev1 = scratch.prev1
        var curr = scratch.curr
        for (j in 0..n) prev1[j] = j
        for (i in 1..m) {
            curr[0] = i
            var rowMin = i
            val ai = a[i - 1]
            for (j in 1..n) {
                val bj = b[j - 1]
                val cost = if (ai == bj) 0 else 1
                var value = min(
                    min(prev1[j] + 1, curr[j - 1] + 1),
                    prev1[j - 1] + cost
                )
                if (i > 1 && j > 1 && ai == b[j - 2] && a[i - 2] == bj) {
                    value = min(value, prev2[j - 2] + 1)
                }
                curr[j] = value
                if (value < rowMin) rowMin = value
            }
            if (rowMin > maxDist) return maxDist + 1
            val tmp = prev2
            prev2 = prev1
            prev1 = curr
            curr = tmp
        }
        scratch.prev2 = prev2
        scratch.prev1 = prev1
        scratch.curr = curr
        return prev1[n]
    }
}
