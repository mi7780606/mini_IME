package io.github.miniime.keyboard.engine

import io.github.miniime.keyboard.data.LearnedConversionDao
import io.github.miniime.keyboard.data.LearnedConversionEntity
import io.github.miniime.keyboard.data.SuppressedCandidateEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ln

/**
 * Sweet IME / Meltype-inspired 100% offline personal conversion learning layer.
 *
 * Bridges the gap between fixed on-device neural models (Zenzai / sweet-zenz),
 * built-in dictionaries (ja_en_proper_dict), Mozc, and English typing by:
 * 1. Persisting (reading -> value) frequency, recency, and preceding-word bigrams in Room DB
 *    via a serialized single-thread writer + epoch guard (zero write races / resurrection).
 * 2. Indexed in-memory lookups (first-char bucket for prefix, O(1) suppression map, last-char
 *    bigram bucket) with bounded memory size matching [MAX_STORED_ENTRIES].
 * 3. Time-decay + frequency + bigram context scoring (Sweet IME style).
 * 4. Correction learning (Meltype style): overriding an AI suggestion promotes the user's
 *    preferred conversion ahead of AI, without letting raw Hiragana lock index 0.
 */
class LearningEngine(
    private val dao: LearnedConversionDao? = null,
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Executors.newSingleThreadExecutor { r ->
            Thread(r, "miniime-learning-db").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    )
) {

    companion object {
        const val LANG_JA = "ja"
        const val LANG_EN = "en"
        const val ANNOTATION_LEARNED = "learned"
        const val ANNOTATION_LEARNED_CORRECTION = "learned_correction"
        const val DEFAULT_MAX_LEARN_READING_CHARS = 10
        const val SHORT_STANDALONE_MAX_CHARS = 4
        const val LIVE_CORRECTION_MIN_COUNT = 2
        private const val MAX_STORED_ENTRIES = 5000

        /**
         * Minimum weighted [LearnedConversionEntity.useCount] required for a regularly learned word
         * (without AI correction) to automatically override Live Conversion:
         * - 2..4 chars (short standalone, weight 3/pick): >= 6 (2+ selections)
         * - 5..6 chars (weight 3/pick): >= 9 (3+ selections)
         * - 7..10 chars (weight 2/pick): >= 8 (4+ selections)
         */
        fun liveNormalMinUseCount(readingLength: Int): Int = when (readingLength) {
            in 2..SHORT_STANDALONE_MAX_CHARS -> 6
            in (SHORT_STANDALONE_MAX_CHARS + 1)..6 -> 9
            in 7..10 -> 8
            else -> Int.MAX_VALUE
        }

        /**
         * Returns true if [value] consists exclusively of emoji/pictograph/symbol/modifier codepoints
         * so emoji selections never hijack Live Conversion text output.
         */
        fun isEmojiOnlyValue(value: String): Boolean {
            if (value.isBlank()) return false
            var i = 0
            val n = value.length
            var hasEmoji = false
            while (i < n) {
                val cp = Character.codePointAt(value, i)
                i += Character.charCount(cp)
                if (cp == 0x200D || cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3 ||
                    cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F || Character.isWhitespace(cp)
                ) {
                    continue
                }
                val isEmojiCp = cp >= 0x1F000 ||
                    cp in 0x2600..0x27BF ||
                    cp in 0x2300..0x23FF ||
                    cp in 0x2B00..0x2BFF
                if (!isEmojiCp) return false
                hasEmoji = true
            }
            return hasEmoji
        }
        private const val MEMORY_EVICT_HEADROOM = 250
        private const val MAX_READING_LEN = 20
        private const val MAX_VALUE_LEN = 36
        private const val MAX_CONTEXT_LEN = 12
        private const val HOUR_MS = 3_600_000L
        private const val DAY_MS = 86_400_000L

        private val sentenceClauseMarkers = listOf(
            "ので", "けど", "けれど", "ながら", "ように",
            "ですが", "ますが", "ました", "でした",
            "ている", "ていま", "ていた", "ていて",
            "たいです", "たいと", "たいな"
        )

        private val clauseParticles = setOf('は', 'が', 'を', 'に', 'で', 'へ', 'も', 'と')

        /**
         * Determines whether a committed Japanese conversion is a reusable word / short term
         * (true) vs. a one-off long or multi-clause sentence that should NOT be learned (false).
         */
        fun shouldLearnJapanese(
            reading: String,
            value: String,
            maxReadingChars: Int = DEFAULT_MAX_LEARN_READING_CHARS
        ): Boolean {
            val r = reading.trim()
            val v = value.trim()
            if (r.isEmpty() || v.isEmpty()) return false
            val limit = maxReadingChars.coerceIn(4, MAX_READING_LEN)
            if (r.length > limit) return false

            val hasJapanese = v.any { it.code >= 0x3000 }
            val maxValLen = if (hasJapanese) (limit + 2) else (limit * 2 + 4)
            if (v.length > maxValLen || v.length > MAX_VALUE_LEN) return false

            // Reject multi-line or punctuated sentences (keep pure 1-2 char punctuation symbols)
            if (v.length >= 3 && v.any { it == '\n' || it == '、' || it == '。' }) return false

            // Reject sentence-like multi-clause utterances even below maxReadingChars
            if (r.length >= 7 && v.length >= 6) {
                val lastCh = v.last()
                if (lastCh == '！' || lastCh == '？' || lastCh == '!' || lastCh == '?' || lastCh == '.') {
                    return false
                }
                if (sentenceClauseMarkers.any { v.contains(it) }) {
                    return false
                }
                // "から" mid-word is a clause conjunction (e.g. "行くから"), while word-initial "から"
                // is a valid compound noun prefix (e.g. "から揚げ定食", "からだづくり").
                if (v.indexOf("から") > 0) {
                    return false
                }
                if (hasJapanese) {
                    // Count standalone Hiragana clause particles flanked by non-Hiragana segments
                    // (e.g. "今日は雨が降る" -> は & が => 2 particles -> sentence; "進撃の巨人" -> 0 -> word)
                    var particleHits = 0
                    for (i in 1 until v.length - 1) {
                        val ch = v[i]
                        if (ch in clauseParticles) {
                            val prevNonHira = v[i - 1] !in '\u3041'..'\u3096'
                            val nextNonHira = v[i + 1] !in '\u3041'..'\u3096'
                            if (prevNonHira || nextNonHira) {
                                particleHits++
                                if (particleHits >= 2) return false
                            }
                        }
                    }
                }
            }
            return true
        }

        /**
         * Assigns heavier learning weight to concise reusable words/terms (3x for <=6-char words,
         * 2x for 7..10-char terms) so word preferences lock in rapidly and outrank generic entries.
         */
        fun computeWordLearningWeight(
            reading: String,
            value: String,
            wasCorrection: Boolean = false
        ): Int {
            val rLen = reading.trim().length
            val baseWeight = when {
                rLen in 1..6 -> 3
                rLen in 7..10 -> 2
                else -> 1
            }
            return if (wasCorrection) baseWeight + 1 else baseWeight
        }

        /**
         * Computes a Sweet IME / Meltype-style relevance score combining frequency,
         * recency time decay, correction learning weight, bigram context match,
         * and a word-conciseness boost.
         */
        fun computeScore(
            useCount: Int,
            correctionCount: Int,
            lastUsedAt: Long,
            nowMs: Long,
            isBigramMatch: Boolean,
            readingLength: Int = 0
        ): Double {
            val ageMs = (nowMs - lastUsedAt).coerceAtLeast(0L)
            val decay = when {
                ageMs < HOUR_MS -> 2.2
                ageMs < DAY_MS -> 1.6
                ageMs < 7L * DAY_MS -> 1.2
                ageMs < 30L * DAY_MS -> 0.9
                else -> 0.6
            }
            val safeUses = useCount.coerceAtLeast(1)
            val freqScore = ln(1.0 + safeUses) * 22.0 + minOf(safeUses, 30) * 2.2
            val correctionBonus = correctionCount.coerceAtLeast(0) * 45.0
            val bigramBonus = if (isBigramMatch) 45.0 else 0.0
            val wordMultiplier = when {
                readingLength in 1..SHORT_STANDALONE_MAX_CHARS -> 1.55
                readingLength in (SHORT_STANDALONE_MAX_CHARS + 1)..6 -> 1.40
                readingLength in 7..10 -> 1.20
                readingLength > 10 -> 0.75
                else -> 1.0
            }
            return (freqScore + correctionBonus + bigramBonus) * decay * wordMultiplier
        }

        fun isLikelyForwardPrediction(reading: String, value: String): Boolean {
            if (reading.isEmpty() || value.isEmpty()) return false
            val hasJapanese = value.any { it.code >= 0x3000 }
            return hasJapanese && value.length > reading.length + 1
        }

        /**
         * Checks whether choosing [value] for [reading] counts as an explicit correction over [aiSuggested].
         * - By default (`allowExplicitHiragana = false`), committing raw Hiragana (`value == reading`) is
         *   rejected so passive Enter commits never lock Hiragana at #1.
         * - When [allowExplicitHiragana] is `true` (explicit user candidate tap / 変換 cycle), short
         *   standalone readings (2..4 chars, e.g. "うん" over AI "運", "はい" over AI "肺") are allowed.
         */
        fun isValidCorrectionTarget(
            reading: String,
            value: String,
            aiSuggested: String?,
            allowExplicitHiragana: Boolean = false
        ): Boolean {
            if (reading.isEmpty() || value.isEmpty()) return false
            if (aiSuggested.isNullOrBlank() || aiSuggested == value) return false
            if (value == reading) {
                if (!allowExplicitHiragana) return false
                if (reading.length !in 2..SHORT_STANDALONE_MAX_CHARS) return false
                return true
            }
            // Completing a longer word / suffix extension (e.g. "アプリ" -> "アプリストア" or "アプリの")
            // is a forward prediction, NOT a correction of the AI conversion for `reading`.
            if (value.startsWith(aiSuggested) && value.length > aiSuggested.length) return false
            if (isLikelyForwardPrediction(reading, value)) return false
            return true
        }

        fun normalizeContextTail(precedingText: String): String {
            if (precedingText.isBlank()) return ""
            val trimmed = precedingText.trimEnd()
            if (trimmed.isEmpty()) return ""
            val boundaryIdx = trimmed.indexOfLast {
                it == '\n' || it == '。' || it == '、' || it == '！' || it == '？' ||
                    it == '.' || it == ',' || it == '!' || it == '?'
            }
            val tail = if (boundaryIdx >= 0) trimmed.substring(boundaryIdx + 1).trim() else trimmed
            if (tail.isEmpty()) return ""
            return ZenzaiPromptFormatter.takeLastSurrogateSafe(tail, MAX_CONTEXT_LEN)
        }
    }

    private data class CacheKey(
        val reading: String,
        val value: String,
        val language: String,
        val prevContext: String
    )

    private val lock = Any()
    private val dbMutex = Mutex()
    private val clearEpoch = AtomicLong(0L)
    private val clearSinceWatermarkMs = AtomicLong(0L)

    private val entriesByKey = HashMap<CacheKey, LearnedConversionEntity>()
    private val jaByReading = HashMap<String, MutableList<LearnedConversionEntity>>()
    private val jaReadingsByFirstChar = HashMap<Char, HashSet<String>>()
    private val jaBigramsByContext = HashMap<String, MutableList<LearnedConversionEntity>>()
    private val jaBigramContextsByLastChar = HashMap<Char, HashSet<String>>()
    private val enByWord = HashMap<String, LearnedConversionEntity>()
    private val suppressedByReading = HashMap<String, HashSet<String>>()
    private val liveOverrideStrikes = HashMap<Pair<String, String>, Int>()
    private var loadedFromDb = false
    private var writeCountSinceTrim = 0

    /**
     * Loads persisted learning entries and suppressions from Room into the in-memory index.
     * Idempotent by default so duplicate startup callers never wipe live in-memory records.
     */
    suspend fun loadFromDatabase(forceReload: Boolean = false): Map<String, Int> = dbMutex.withLock {
        if (loadedFromDb && !forceReload) {
            return@withLock getEnglishFrequenciesSnapshot()
        }
        val db = dao ?: return@withLock emptyMap()
        val rows = db.getRecent(MAX_STORED_ENTRIES)
        val suppressed = db.getAllSuppressed()
        synchronized(lock) {
            if (forceReload) {
                entriesByKey.clear()
                jaByReading.clear()
                jaReadingsByFirstChar.clear()
                jaBigramsByContext.clear()
                jaBigramContextsByLastChar.clear()
                enByWord.clear()
                suppressedByReading.clear()
            }
            // Merge DB rows without wiping any newer conversions recorded before startup load completed
            for (row in rows) {
                val key = CacheKey(row.reading, row.value, row.language, row.prevContext)
                val existing = entriesByKey[key]
                val merged = if (existing != null) {
                    existing.copy(
                        useCount = maxOf(existing.useCount, row.useCount),
                        correctionCount = maxOf(existing.correctionCount, row.correctionCount),
                        lastUsedAt = maxOf(existing.lastUsedAt, row.lastUsedAt),
                        createdAt = minOf(existing.createdAt, row.createdAt)
                    )
                } else {
                    row
                }
                putInMemoryLocked(merged)
            }
            for (sup in suppressed) {
                suppressedByReading.getOrPut(sup.reading) { HashSet() }.add(sup.value)
            }
            evictIfNeededLocked()
            loadedFromDb = true
            enByWord.mapValues { it.value.useCount }
        }
    }

    fun getEnglishFrequenciesSnapshot(): Map<String, Int> {
        synchronized(lock) {
            return enByWord.mapValues { it.value.useCount }
        }
    }

    /**
     * Returns true if [value] is suppressed for [reading] (or globally suppressed).
     */
    fun isSuppressed(reading: String, value: String): Boolean {
        val cleanReading = reading.trim()
        val cleanValue = value.trim()
        if (cleanValue.isEmpty()) return false
        synchronized(lock) {
            return isSuppressedLocked(cleanReading, cleanValue)
        }
    }

    private fun isSuppressedLocked(reading: String, value: String): Boolean {
        if (suppressedByReading[reading]?.contains(value) == true) return true
        if (reading.isNotEmpty() && suppressedByReading[""]?.contains(value) == true) return true
        return false
    }

    /**
     * Records a committed Japanese conversion (Mozc, Zenzai AI, built-in proper noun, or user edit).
     * Automatically skips long / multi-clause sentences while learning concise words with heavier weight.
     *
     * @return `true` if the entry qualified and was recorded, `false` if skipped (e.g. long sentence).
     */
    fun recordJapaneseConversion(
        reading: String,
        value: String,
        prevContext: String = "",
        wasCorrection: Boolean = false,
        maxReadingChars: Int = DEFAULT_MAX_LEARN_READING_CHARS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val cleanReading = reading.trim()
        val cleanValue = value.trim()
        if (!shouldLearnJapanese(cleanReading, cleanValue, maxReadingChars)) return false

        val wordWeight = computeWordLearningWeight(cleanReading, cleanValue, wasCorrection)
        val normalizedCtx = normalizeContextTail(prevContext)
        val toPersist = ArrayList<LearnedConversionEntity>(2)
        val unsuppressed: Boolean
        val epochAtRecord = clearEpoch.get()

        synchronized(lock) {
            liveOverrideStrikes.remove(cleanReading to cleanValue)
            unsuppressed = removeSuppressionLocked(cleanReading, cleanValue)
            toPersist += upsertMemoryLocked(
                reading = cleanReading,
                value = cleanValue,
                language = LANG_JA,
                prevContext = "",
                wasCorrection = wasCorrection,
                weight = wordWeight,
                nowMs = nowMs
            )
            if (normalizedCtx.isNotEmpty()) {
                toPersist += upsertMemoryLocked(
                    reading = cleanReading,
                    value = cleanValue,
                    language = LANG_JA,
                    prevContext = normalizedCtx,
                    wasCorrection = wasCorrection,
                    weight = wordWeight,
                    nowMs = nowMs
                )
            }
            evictIfNeededLocked()
        }

        val db = dao ?: return true
        scope.launch {
            dbMutex.withLock {
                if (clearEpoch.get() != epochAtRecord) return@withLock
                if (clearSinceWatermarkMs.get() > 0L && nowMs >= clearSinceWatermarkMs.get()) return@withLock
                if (isSuppressed(cleanReading, cleanValue)) return@withLock
                if (unsuppressed) {
                    db.deleteSuppressed(cleanReading, cleanValue)
                    if (cleanReading.isNotEmpty()) {
                        db.deleteSuppressed("", cleanValue)
                    }
                }
                db.mergeAndUpsertBatch(toPersist)
                maybeTrimDbLocked(db)
            }
        }
        return true
    }

    /**
     * Records a committed English word into the persistent learning store.
     */
    fun recordEnglishWord(
        word: String,
        weight: Int = 1,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clean = word.trim().lowercase()
        if (clean.length < 2 || clean.length > MAX_VALUE_LEN) return
        if (!clean.any { it in 'a'..'z' }) return

        val entity: LearnedConversionEntity
        val unsuppressed: Boolean
        val epochAtRecord = clearEpoch.get()
        synchronized(lock) {
            unsuppressed = removeSuppressionLocked(clean, clean)
            entity = upsertMemoryLocked(
                reading = clean,
                value = clean,
                language = LANG_EN,
                prevContext = "",
                wasCorrection = false,
                weight = weight.coerceAtLeast(1),
                nowMs = nowMs
            )
            evictIfNeededLocked()
        }

        val db = dao ?: return
        scope.launch {
            dbMutex.withLock {
                if (clearEpoch.get() != epochAtRecord) return@withLock
                if (clearSinceWatermarkMs.get() > 0L && nowMs >= clearSinceWatermarkMs.get()) return@withLock
                if (isSuppressed(clean, clean)) return@withLock
                if (unsuppressed) {
                    db.deleteSuppressed(clean, clean)
                    db.deleteSuppressed("", clean)
                }
                db.mergeAndUpsertBatch(listOf(entity))
                maybeTrimDbLocked(db)
            }
        }
    }

    /**
     * Cautious Live Conversion learning lookup (exact reading match only, >= 2 chars):
     * - Never matches 1-char readings, long sentences (> [maxReadingChars]), forward predictions,
     *   emoji-only values, or suppressed candidates.
     * - Raw Hiragana (`value == reading`) is eligible ONLY for short standalone readings (2..4 chars)
     *   AND ONLY via explicit correction (`correctionCount >= 2`), never via passive Enter `useCount`.
     * - Priority 1 (Correction learning): explicit manual override of AI/live >= 2 times (`correctionCount >= 2`).
     * - Priority 2 (Frequent word learning): concise non-Hiragana word chosen repeatedly
     *   (2..4 chars: >= 2x / weighted >= 6; 5..6 chars: >= 3x / weighted >= 9; 7..10 chars: >= 4x / weighted >= 8).
     */
    fun getPreferredLiveConversion(
        reading: String,
        prevContext: String = "",
        correctionLearningEnabled: Boolean = true,
        maxReadingChars: Int = DEFAULT_MAX_LEARN_READING_CHARS,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val cleanReading = reading.trim()
        val limit = maxReadingChars.coerceIn(4, MAX_READING_LEN)
        if (cleanReading.length < 2 || cleanReading.length > limit) return null
        val ctx = normalizeContextTail(prevContext)
        val normalMinUses = liveNormalMinUseCount(cleanReading.length)
        val allowShortHiragana = cleanReading.length in 2..SHORT_STANDALONE_MAX_CHARS

        synchronized(lock) {
            val list = jaByReading[cleanReading] ?: return null
            data class Agg(
                var maxCorr: Int = 0,
                var maxUse: Int = 0,
                var bestScore: Double = 0.0
            )
            val byValue = HashMap<String, Agg>()
            for (item in list) {
                val v = item.value
                val isRawHiragana = (v == cleanReading)
                if (isRawHiragana && !allowShortHiragana) continue
                if (isLikelyForwardPrediction(cleanReading, v)) continue
                if (isEmojiOnlyValue(v)) continue
                if (!shouldLearnJapanese(cleanReading, v, limit)) continue
                if (isSuppressedLocked(cleanReading, v)) continue
                val isBigram = item.prevContext.isNotEmpty() && ctx.isNotEmpty() && ctx.endsWith(item.prevContext)
                if (item.prevContext.isNotEmpty() && !isBigram) continue
                val score = computeScore(
                    useCount = item.useCount,
                    correctionCount = item.correctionCount,
                    lastUsedAt = item.lastUsedAt,
                    nowMs = nowMs,
                    isBigramMatch = isBigram,
                    readingLength = cleanReading.length
                )
                val agg = byValue.getOrPut(v) { Agg() }
                if (item.correctionCount > agg.maxCorr) agg.maxCorr = item.correctionCount
                if (item.useCount > agg.maxUse) agg.maxUse = item.useCount
                if (score > agg.bestScore) agg.bestScore = score
            }

            var bestCorrectionVal: String? = null
            var bestCorrectionScore = 0.0
            var bestNormalVal: String? = null
            var bestNormalScore = 0.0
            for ((value, agg) in byValue) {
                val isRawHiragana = (value == cleanReading)
                if (correctionLearningEnabled && agg.maxCorr >= LIVE_CORRECTION_MIN_COUNT) {
                    if (agg.bestScore > bestCorrectionScore) {
                        bestCorrectionScore = agg.bestScore
                        bestCorrectionVal = value
                    }
                } else if (!isRawHiragana && agg.maxUse >= normalMinUses) {
                    if (agg.bestScore > bestNormalScore) {
                        bestNormalScore = agg.bestScore
                        bestNormalVal = value
                    }
                }
            }
            return bestCorrectionVal ?: bestNormalVal
        }
    }

    /**
     * Records that the user manually chose a different candidate while [overriddenValue] was being
     * applied by Live Conversion learning:
     * - 1st override: softens [overriddenValue] down to the threshold boundary (keeps preference for 1 exception).
     * - 2nd override: demotes [overriddenValue] below the Live Conversion threshold and persists to DB so
     *   Live Conversion naturally switches to the newly chosen candidate (or reverts to AI).
     */
    fun recordLiveOverride(
        reading: String,
        overriddenValue: String
    ) {
        val cleanReading = reading.trim()
        val cleanOverridden = overriddenValue.trim()
        if (cleanReading.length < 2 || cleanOverridden.isEmpty()) return

        val normalThreshold = liveNormalMinUseCount(cleanReading.length)
        val safeNormalFloor = if (normalThreshold == Int.MAX_VALUE) 1 else (normalThreshold - 1).coerceAtLeast(1)
        val safeNormalCap = if (normalThreshold == Int.MAX_VALUE) 1 else normalThreshold

        val maxCorrToPersist: Int
        val maxUseToPersist: Int
        val epochAtDemote = clearEpoch.get()

        synchronized(lock) {
            val strikeKey = cleanReading to cleanOverridden
            val strikes = (liveOverrideStrikes[strikeKey] ?: 0) + 1
            if (strikes >= 2) {
                liveOverrideStrikes.remove(strikeKey)
                maxCorrToPersist = 0
                maxUseToPersist = safeNormalFloor
            } else {
                liveOverrideStrikes[strikeKey] = strikes
                maxCorrToPersist = LIVE_CORRECTION_MIN_COUNT
                maxUseToPersist = safeNormalCap
            }

            val keysToDemote = entriesByKey.keys.filter { k ->
                k.language == LANG_JA && k.reading == cleanReading && k.value == cleanOverridden
            }
            for (k in keysToDemote) {
                val existing = entriesByKey[k] ?: continue
                val demoted = existing.copy(
                    useCount = minOf(existing.useCount, maxUseToPersist),
                    correctionCount = minOf(existing.correctionCount, maxCorrToPersist)
                )
                putInMemoryLocked(demoted)
            }
        }

        val db = dao ?: return
        scope.launch {
            dbMutex.withLock {
                if (clearEpoch.get() != epochAtDemote) return@withLock
                db.demoteCounts(
                    reading = cleanReading,
                    value = cleanOverridden,
                    language = LANG_JA,
                    maxUseCount = maxUseToPersist,
                    maxCorrectionCount = maxCorrToPersist
                )
            }
        }
    }

    /**
     * Returns the user's preferred correction for [reading] if they previously overrode an AI/live suggestion.
     */
    fun getPreferredCorrection(
        reading: String,
        prevContext: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val cleanReading = reading.trim()
        if (cleanReading.isEmpty()) return null
        val ctx = normalizeContextTail(prevContext)
        synchronized(lock) {
            val list = jaByReading[cleanReading] ?: return null
            var bestValue: String? = null
            var bestScore = 0.0
            for (item in list) {
                if (item.correctionCount <= 0) continue
                if (item.value == cleanReading && cleanReading.length !in 2..SHORT_STANDALONE_MAX_CHARS) continue
                if (isLikelyForwardPrediction(cleanReading, item.value)) continue
                if (isSuppressedLocked(cleanReading, item.value)) continue
                val isBigram = item.prevContext.isNotEmpty() && ctx.isNotEmpty() && ctx.endsWith(item.prevContext)
                if (item.prevContext.isNotEmpty() && !isBigram) continue
                val score = computeScore(
                    useCount = item.useCount,
                    correctionCount = item.correctionCount,
                    lastUsedAt = item.lastUsedAt,
                    nowMs = nowMs,
                    isBigramMatch = isBigram,
                    readingLength = cleanReading.length
                )
                if (score > bestScore) {
                    bestScore = score
                    bestValue = item.value
                }
            }
            return bestValue
        }
    }

    /**
     * Reranks and enriches Japanese candidates using learned unigram/bigram scores,
     * correction learning overrides, and individual-deletion suppressions.
     */
    fun rerankJapaneseCandidates(
        preedit: String,
        prevContext: String,
        baseCandidates: List<CandidateItem>,
        correctionLearningEnabled: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): List<CandidateItem> {
        val cleanReading = preedit.trim()
        if (cleanReading.isEmpty()) return baseCandidates

        val ctx = normalizeContextTail(prevContext)
        val katakana = FlickAndRomajiTables.hiraganaToKatakana(cleanReading)

        data class ScoredLearned(
            val value: String,
            val reading: String,
            val score: Double,
            val isCorrection: Boolean,
            val useCount: Int
        )

        val learnedScoreMap = LinkedHashMap<String, ScoredLearned>()
        val prefixLearned = ArrayList<ScoredLearned>(2)
        val suppressedForReading = HashSet<String>()

        synchronized(lock) {
            // O(1) suppression lookup for this reading + global suppressions
            suppressedByReading[cleanReading]?.let { suppressedForReading.addAll(it) }
            suppressedByReading[""]?.let { suppressedForReading.addAll(it) }

            // 1. Exact reading learned matches (unigram + matching bigram)
            val exactEntries = jaByReading[cleanReading].orEmpty()
            for (entry in exactEntries) {
                if (entry.value in suppressedForReading) continue
                val isBigram = entry.prevContext.isNotEmpty() && ctx.isNotEmpty() && ctx.endsWith(entry.prevContext)
                if (entry.prevContext.isNotEmpty() && !isBigram) continue

                val isValidCorr = correctionLearningEnabled &&
                    entry.correctionCount > 0 &&
                    (entry.value != cleanReading || cleanReading.length in 2..SHORT_STANDALONE_MAX_CHARS) &&
                    !isLikelyForwardPrediction(cleanReading, entry.value)
                val score = computeScore(
                    useCount = entry.useCount,
                    correctionCount = if (isValidCorr) entry.correctionCount else 0,
                    lastUsedAt = entry.lastUsedAt,
                    nowMs = nowMs,
                    isBigramMatch = isBigram,
                    readingLength = cleanReading.length
                )
                val prev = learnedScoreMap[entry.value]
                val combinedScore = if (prev != null) prev.score + score * 0.65 else score
                val isCorr = (prev?.isCorrection == true) || isValidCorr
                val maxUses = maxOf(prev?.useCount ?: 0, entry.useCount)
                learnedScoreMap[entry.value] = ScoredLearned(entry.value, cleanReading, combinedScore, isCorr, maxUses)
            }

            // 2. Prefix completion via first-char bucket index (strict: >= 3 chars & >= 50% coverage, max 2)
            if (cleanReading.length >= 3) {
                val bucket = jaReadingsByFirstChar[cleanReading[0]]
                if (!bucket.isNullOrEmpty()) {
                    val prefixBest = HashMap<String, ScoredLearned>()
                    for (r in bucket) {
                        if (r.length <= cleanReading.length || !r.startsWith(cleanReading)) continue
                        if (cleanReading.length * 10 < r.length * 5) continue
                        val list = jaByReading[r] ?: continue
                        for (entry in list) {
                            if (entry.prevContext.isNotEmpty()) continue
                            if (entry.value in suppressedForReading || entry.value in learnedScoreMap) continue
                            if (!shouldLearnJapanese(r, entry.value)) continue
                            val s = computeScore(
                                useCount = entry.useCount,
                                correctionCount = 0,
                                lastUsedAt = entry.lastUsedAt,
                                nowMs = nowMs,
                                isBigramMatch = false,
                                readingLength = r.length
                            ) * 0.55
                            val cur = prefixBest[entry.value]
                            if (cur == null || s > cur.score) {
                                prefixBest[entry.value] = ScoredLearned(entry.value, r, s, false, entry.useCount)
                            }
                        }
                    }
                    if (prefixBest.isNotEmpty()) {
                        prefixLearned += prefixBest.values.sortedByDescending { it.score }.take(2)
                    }
                }
            }
        }

        // Filter out explicitly suppressed candidates (except exact Hiragana / Katakana)
        val filteredBase = if (suppressedForReading.isEmpty()) {
            baseCandidates
        } else {
            baseCandidates.filter { cand ->
                cand.value == cleanReading ||
                    cand.value == katakana ||
                    cand.value !in suppressedForReading
            }
        }

        if (learnedScoreMap.isEmpty() && prefixLearned.isEmpty()) {
            return filteredBase
        }

        val byValue = LinkedHashMap<String, CandidateItem>(filteredBase.size)
        for (cand in filteredBase) {
            byValue.putIfAbsent(cand.value, cand)
        }

        val sortedExactLearned = learnedScoreMap.values.sortedByDescending { it.score }
        val result = ArrayList<CandidateItem>(filteredBase.size + sortedExactLearned.size + prefixLearned.size)
        val emitted = HashSet<String>(filteredBase.size + sortedExactLearned.size)

        val aiCandidates = filteredBase.filter { it.annotation == "AI" }
        val aiIndexInBase = filteredBase.indexOfFirst { it.annotation == "AI" }
        val topCorrection = sortedExactLearned.firstOrNull { it.isCorrection }
        // A concise word strongly learned multiple times (>= 6 weighted uses, i.e. chosen >= 2x)
        // also earns top priority ahead of generic AI suggestions.
        val strongLearnedWord = if (topCorrection == null && cleanReading.length <= 8) {
            sortedExactLearned.firstOrNull {
                it.useCount >= 6 &&
                    it.value != cleanReading &&
                    !isLikelyForwardPrediction(cleanReading, it.value)
            }
        } else {
            null
        }
        // 1. Exact user dictionary matches always stay ahead of generic learning (unless beaten by an explicit correction)
        val exactUserDict = filteredBase.filter {
            it.isFromUserDictionary && (it.reading.isEmpty() || it.reading == cleanReading)
        }

        // 2. If user explicitly corrected AI for this reading, place the corrected choice at #1
        if (topCorrection != null) {
            val existing = byValue[topCorrection.value]
            val item = existing ?: CandidateItem(
                id = -40000,
                value = topCorrection.value,
                reading = cleanReading,
                annotation = ANNOTATION_LEARNED_CORRECTION,
                isSynthetic = true
            )
            result += item
            emitted += item.value
        }

        // 3. Emit exact user-dictionary matches next so personal dictionary words aren't demoted by learning
        for (ud in exactUserDict) {
            if (emitted.add(ud.value)) {
                result += ud
            }
        }

        // 4. Heavily-learned concise words (chosen >= 2x) rank ahead of un-corrected AI & generic Mozc
        if (strongLearnedWord != null && emitted.add(strongLearnedWord.value)) {
            val existing = byValue[strongLearnedWord.value]
            val item = existing ?: CandidateItem(
                id = -40000,
                value = strongLearnedWord.value,
                reading = cleanReading,
                annotation = ANNOTATION_LEARNED,
                isSynthetic = true
            )
            result += item
        }

        // 4. Preserve AI candidate placement: index 0 when AI was top, or right after top 1 when aiCandidateInsertTop=false
        if (aiIndexInBase == 0) {
            for (ai in aiCandidates) {
                if (emitted.add(ai.value)) {
                    result += ai
                }
            }
        }

        // 5. Emit remaining exact learned candidates in descending score order (max top 4 boosted),
        //    without promoting raw Hiragana ahead of Kanji when it is not an explicit correction.
        var synthIdx = 1
        var emittedBeforeSecondaryAi = result.size
        for (learned in sortedExactLearned.take(4)) {
            if (learned.value == cleanReading && !learned.isCorrection) continue
            if (!emitted.add(learned.value)) continue
            val existing = byValue[learned.value]
            val item = existing ?: CandidateItem(
                id = -40000 - synthIdx++,
                value = learned.value,
                reading = cleanReading,
                annotation = if (learned.isCorrection) ANNOTATION_LEARNED_CORRECTION else ANNOTATION_LEARNED,
                isSynthetic = true
            )
            result += item
            emittedBeforeSecondaryAi++
            // If AI was intentionally configured at index 1 (aiCandidateInsertTop == false),
            // keep AI in slot 1 instead of pushing it behind 4 learned candidates.
            if (aiIndexInBase == 1 && emittedBeforeSecondaryAi == 1) {
                for (ai in aiCandidates) {
                    if (emitted.add(ai.value)) {
                        result += ai
                    }
                }
            }
        }

        // Ensure AI at index 1 is emitted even if fewer than 1 learned candidate preceded it
        if (aiIndexInBase == 1) {
            if (result.isEmpty()) {
                val firstNonAi = filteredBase.firstOrNull { it.annotation != "AI" }
                if (firstNonAi != null && emitted.add(firstNonAi.value)) {
                    result += firstNonAi
                }
            }
            for (ai in aiCandidates) {
                if (emitted.add(ai.value)) {
                    result += ai
                }
            }
        }

        // 6. Emit remaining base candidates in their original Mozc / AI / dictionary order
        for (cand in filteredBase) {
            if (emitted.add(cand.value)) {
                result += cand
            }
        }

        // 7. Append learned prefix completions (up to 2) storing their FULL reading so they are
        //    recognized as forward predictions and never mislearned under the short prefix!
        if (prefixLearned.isNotEmpty()) {
            val toInsert = prefixLearned
                .filter { emitted.add(it.value) }
                .mapIndexed { i, p ->
                    CandidateItem(
                        id = -40500 - i,
                        value = p.value,
                        reading = p.reading,
                        annotation = ANNOTATION_LEARNED,
                        isSynthetic = true
                    )
                }
            if (toInsert.isNotEmpty()) {
                val pos = minOf(3, result.size)
                result.addAll(pos, toInsert)
            }
        }

        return result
    }

    /**
     * Suggests learned next words based on the preceding committed phrase (Zero-query bigram NWP),
     * using the last-character bucket index to avoid scanning all stored contexts.
     */
    fun getZeroQueryNextWords(
        precedingText: String,
        limit: Int = 5,
        nowMs: Long = System.currentTimeMillis()
    ): List<CandidateItem> {
        val ctx = normalizeContextTail(precedingText)
        if (ctx.isEmpty()) return emptyList()

        val scored = HashMap<String, Pair<Double, String>>()
        synchronized(lock) {
            val matchingContexts = jaBigramContextsByLastChar[ctx.last()] ?: return emptyList()
            for (storedCtx in matchingContexts) {
                if (storedCtx.isEmpty() || !ctx.endsWith(storedCtx)) continue
                val list = jaBigramsByContext[storedCtx] ?: continue
                for (entry in list) {
                    if (isSuppressedLocked(entry.reading, entry.value)) continue
                    val s = computeScore(
                        useCount = entry.useCount,
                        correctionCount = entry.correctionCount,
                        lastUsedAt = entry.lastUsedAt,
                        nowMs = nowMs,
                        isBigramMatch = true,
                        readingLength = entry.reading.length
                    )
                    val cur = scored[entry.value]
                    if (cur == null || s > cur.first) {
                        scored[entry.value] = s to entry.reading
                    }
                }
            }
        }

        return scored.entries
            .sortedByDescending { it.value.first }
            .take(limit)
            .mapIndexed { idx, (value, scoreAndReading) ->
                CandidateItem(
                    id = -41000 - idx,
                    value = value,
                    reading = scoreAndReading.second,
                    annotation = ANNOTATION_LEARNED,
                    isSynthetic = true
                )
            }
    }

    /**
     * Individually forgets a candidate from learned history (both memory and Room DB)
     * using O(k) incremental index removal, and optionally suppresses it until re-chosen.
     */
    fun forgetCandidate(
        reading: String,
        value: String,
        language: String = LANG_JA,
        suppress: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanReading = if (language == LANG_EN) reading.trim().lowercase() else reading.trim()
        val cleanValue = if (language == LANG_EN) value.trim().lowercase() else value.trim()
        if (cleanValue.isEmpty()) return

        synchronized(lock) {
            liveOverrideStrikes.keys.removeAll { (r, v) ->
                v == cleanValue && (cleanReading.isEmpty() || r == cleanReading)
            }
            val keysToRemove = entriesByKey.keys.filter { key ->
                key.language == language &&
                    key.value == cleanValue &&
                    (cleanReading.isEmpty() || key.reading == cleanReading)
            }
            for (k in keysToRemove) {
                removeKeyIncrementalLocked(k)
            }
            if (suppress) {
                suppressedByReading.getOrPut(cleanReading) { HashSet() }.add(cleanValue)
            }
        }

        val db = dao ?: return
        scope.launch {
            dbMutex.withLock {
                if (cleanReading.isNotEmpty()) {
                    db.deleteByReadingAndValue(cleanReading, cleanValue, language)
                } else {
                    db.deleteByValueAndLanguage(cleanValue, language)
                }
                if (suppress) {
                    db.insertSuppressed(SuppressedCandidateEntity(cleanReading, cleanValue, nowMs))
                }
            }
        }
    }

    /**
     * Deletes a single learned entry by its DB row ID (used from the settings management screen),
     * and optionally suppresses it so native Mozc history does not immediately resurface it at #1.
     */
    suspend fun deleteById(
        id: Long,
        reading: String,
        value: String,
        language: String,
        suppress: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanReading = if (language == LANG_EN) reading.trim().lowercase() else reading.trim()
        val cleanValue = if (language == LANG_EN) value.trim().lowercase() else value.trim()
        synchronized(lock) {
            liveOverrideStrikes.keys.removeAll { (r, v) ->
                v == cleanValue && (cleanReading.isEmpty() || r == cleanReading)
            }
            val keysToRemove = entriesByKey.keys.filter { key ->
                key.language == language && key.reading == reading && key.value == value
            }
            for (k in keysToRemove) {
                removeKeyIncrementalLocked(k)
            }
            if (suppress && cleanValue.isNotEmpty()) {
                suppressedByReading.getOrPut(cleanReading) { HashSet() }.add(cleanValue)
            }
        }
        val db = dao ?: return
        dbMutex.withLock {
            db.deleteByReadingAndValue(reading, value, language)
            db.deleteById(id)
            if (suppress && cleanValue.isNotEmpty()) {
                db.insertSuppressed(SuppressedCandidateEntity(cleanReading, cleanValue, nowMs))
            }
        }
    }

    /**
     * Clears learned history recorded on or after [sinceEpochMs] (Meltype-style "last 1 hour" / "today").
     */
    suspend fun clearSince(sinceEpochMs: Long): Map<String, Int> {
        clearSinceWatermarkMs.set(sinceEpochMs)
        synchronized(lock) {
            val keysToRemove = entriesByKey.entries
                .filter { it.value.lastUsedAt >= sinceEpochMs }
                .map { it.key }
            for (k in keysToRemove) {
                removeKeyIncrementalLocked(k)
            }
        }
        val db = dao
        if (db != null) {
            dbMutex.withLock {
                db.deleteSince(sinceEpochMs)
            }
        }
        clearSinceWatermarkMs.compareAndSet(sinceEpochMs, 0L)
        return getEnglishFrequenciesSnapshot()
    }

    /**
     * Clears all learned history and candidate suppressions.
     */
    suspend fun clearAll() {
        clearEpoch.incrementAndGet()
        clearSinceWatermarkMs.set(0L)
        synchronized(lock) {
            entriesByKey.clear()
            jaByReading.clear()
            jaReadingsByFirstChar.clear()
            jaBigramsByContext.clear()
            jaBigramContextsByLastChar.clear()
            enByWord.clear()
            suppressedByReading.clear()
            liveOverrideStrikes.clear()
        }
        val db = dao
        if (db != null) {
            dbMutex.withLock {
                db.deleteAll()
                db.deleteAllSuppressed()
            }
        }
    }

    /**
     * Imports backed-up learned entries into memory and Room DB (merging counts in a single batch).
     */
    suspend fun mergeImported(entries: List<LearnedConversionEntity>): Map<String, Int> {
        if (entries.isEmpty()) return getEnglishFrequenciesSnapshot()
        val toPersist = ArrayList<LearnedConversionEntity>(entries.size)
        synchronized(lock) {
            for (incoming in entries) {
                if (incoming.reading.isBlank() || incoming.value.isBlank()) continue
                val key = CacheKey(incoming.reading, incoming.value, incoming.language, incoming.prevContext)
                val existing = entriesByKey[key]
                val merged = if (existing != null) {
                    existing.copy(
                        useCount = maxOf(existing.useCount, incoming.useCount),
                        correctionCount = maxOf(existing.correctionCount, incoming.correctionCount),
                        lastUsedAt = maxOf(existing.lastUsedAt, incoming.lastUsedAt),
                        createdAt = minOf(existing.createdAt, incoming.createdAt)
                    )
                } else {
                    incoming.copy(id = 0L)
                }
                putInMemoryLocked(merged)
                toPersist += merged
            }
            evictIfNeededLocked()
        }
        val db = dao
        if (db != null) {
            dbMutex.withLock {
                // Batch-merge against existing DB rows in memory then upsertAll in a single SQLite statement
                val existingRows = db.getAll()
                val existingByKey = HashMap<CacheKey, LearnedConversionEntity>(existingRows.size)
                for (row in existingRows) {
                    existingByKey[CacheKey(row.reading, row.value, row.language, row.prevContext)] = row
                }
                val batch = ArrayList<LearnedConversionEntity>(toPersist.size)
                for (item in toPersist) {
                    val key = CacheKey(item.reading, item.value, item.language, item.prevContext)
                    val existing = existingByKey[key]
                    if (existing != null) {
                        batch += existing.copy(
                            useCount = maxOf(existing.useCount, item.useCount),
                            correctionCount = maxOf(existing.correctionCount, item.correctionCount),
                            lastUsedAt = maxOf(existing.lastUsedAt, item.lastUsedAt)
                        )
                    } else {
                        batch += item.copy(id = 0L)
                    }
                }
                if (batch.isNotEmpty()) {
                    db.upsertAll(batch)
                }
                db.trimToLimit(MAX_STORED_ENTRIES)
            }
        }
        return getEnglishFrequenciesSnapshot()
    }

    /**
     * Restores backed-up candidate suppressions into memory and Room DB.
     */
    suspend fun mergeImportedSuppressed(suppressed: List<SuppressedCandidateEntity>) {
        if (suppressed.isEmpty()) return
        val valid = suppressed.filter { it.value.isNotBlank() }
        if (valid.isEmpty()) return
        synchronized(lock) {
            for (item in valid) {
                suppressedByReading.getOrPut(item.reading.trim()) { HashSet() }.add(item.value.trim())
            }
        }
        val db = dao ?: return
        dbMutex.withLock {
            db.insertAllSuppressed(valid)
        }
    }

    private suspend fun maybeTrimDbLocked(db: LearnedConversionDao) {
        writeCountSinceTrim++
        if (writeCountSinceTrim >= 50) {
            writeCountSinceTrim = 0
            db.trimToLimit(MAX_STORED_ENTRIES)
        }
    }

    private fun removeSuppressionLocked(reading: String, value: String): Boolean {
        var removed = false
        suppressedByReading[reading]?.let { set ->
            if (set.remove(value)) {
                removed = true
                if (set.isEmpty()) suppressedByReading.remove(reading)
            }
        }
        // Also lift any legacy global suppression ("") when the user explicitly selects this word again
        if (reading.isNotEmpty()) {
            suppressedByReading[""]?.let { globalSet ->
                if (globalSet.remove(value)) {
                    removed = true
                    if (globalSet.isEmpty()) suppressedByReading.remove("")
                }
            }
        }
        return removed
    }

    private fun upsertMemoryLocked(
        reading: String,
        value: String,
        language: String,
        prevContext: String,
        wasCorrection: Boolean,
        weight: Int,
        nowMs: Long
    ): LearnedConversionEntity {
        val key = CacheKey(reading, value, language, prevContext)
        val existing = entriesByKey[key]
        val updated = if (existing != null) {
            existing.copy(
                useCount = existing.useCount + weight,
                correctionCount = existing.correctionCount + if (wasCorrection) 1 else 0,
                lastUsedAt = nowMs
            )
        } else {
            LearnedConversionEntity(
                reading = reading,
                value = value,
                language = language,
                prevContext = prevContext,
                useCount = weight,
                correctionCount = if (wasCorrection) 1 else 0,
                lastUsedAt = nowMs,
                createdAt = nowMs
            )
        }
        putInMemoryLocked(updated)
        return updated
    }

    private fun putInMemoryLocked(entity: LearnedConversionEntity) {
        val key = CacheKey(entity.reading, entity.value, entity.language, entity.prevContext)
        entriesByKey[key] = entity
        if (entity.language == LANG_EN) {
            enByWord[entity.reading] = entity
        } else {
            val list = jaByReading.getOrPut(entity.reading) { mutableListOf() }
            val idx = list.indexOfFirst { it.value == entity.value && it.prevContext == entity.prevContext }
            if (idx >= 0) list[idx] = entity else list.add(entity)
            if (entity.reading.isNotEmpty()) {
                jaReadingsByFirstChar.getOrPut(entity.reading[0]) { HashSet() }.add(entity.reading)
            }
            if (entity.prevContext.isNotEmpty()) {
                val bList = jaBigramsByContext.getOrPut(entity.prevContext) { mutableListOf() }
                val bIdx = bList.indexOfFirst { it.reading == entity.reading && it.value == entity.value }
                if (bIdx >= 0) bList[bIdx] = entity else bList.add(entity)
                jaBigramContextsByLastChar.getOrPut(entity.prevContext.last()) { HashSet() }.add(entity.prevContext)
            }
        }
    }

    private fun removeKeyIncrementalLocked(key: CacheKey) {
        entriesByKey.remove(key) ?: return
        if (key.language == LANG_EN) {
            enByWord.remove(key.reading)
        } else {
            jaByReading[key.reading]?.let { list ->
                list.removeAll { it.value == key.value && it.prevContext == key.prevContext }
                if (list.isEmpty()) {
                    jaByReading.remove(key.reading)
                    if (key.reading.isNotEmpty()) {
                        jaReadingsByFirstChar[key.reading[0]]?.let { bucket ->
                            bucket.remove(key.reading)
                            if (bucket.isEmpty()) jaReadingsByFirstChar.remove(key.reading[0])
                        }
                    }
                }
            }
            if (key.prevContext.isNotEmpty()) {
                jaBigramsByContext[key.prevContext]?.let { bList ->
                    bList.removeAll { it.reading == key.reading && it.value == key.value }
                    if (bList.isEmpty()) {
                        jaBigramsByContext.remove(key.prevContext)
                        jaBigramContextsByLastChar[key.prevContext.last()]?.let { bucket ->
                            bucket.remove(key.prevContext)
                            if (bucket.isEmpty()) jaBigramContextsByLastChar.remove(key.prevContext.last())
                        }
                    }
                }
            }
        }
    }

    private fun evictIfNeededLocked() {
        if (entriesByKey.size <= MAX_STORED_ENTRIES + MEMORY_EVICT_HEADROOM) return
        val excess = entriesByKey.size - MAX_STORED_ENTRIES
        val oldestKeys = entriesByKey.entries
            .sortedBy { it.value.lastUsedAt }
            .take(excess)
            .map { it.key }
        for (k in oldestKeys) {
            removeKeyIncrementalLocked(k)
        }
    }
}
