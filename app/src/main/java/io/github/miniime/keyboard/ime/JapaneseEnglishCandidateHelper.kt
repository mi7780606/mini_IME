package io.github.miniime.keyboard.ime

import android.content.Context
import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.engine.EnglishPredictionEngine
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * High-coverage offline Japanese-to-English, Alphabet & Proper Noun candidate engine.
 *
 * Works across both 12-key Japanese flick and Japanese QWERTY Romaji input (100% offline):
 * 1. Direct raw ASCII/Romaji English prediction in JA_QWERTY mode via [EnglishPredictionEngine]
 * 2. Single-letter & DP multi-letter A-Z alphabet readings (e.g., えー -> A/a, えーびーしー -> ABC, ぴーしー -> PC)
 * 3. External 1,000+ entry asset dictionary (`assets/ja_en_proper_dict.tsv`) covering everyday English,
 *    phrases, tech/AI/SNS brands, hardware, cars, fashion, games, anime, music, countries/cities,
 *    all 47 Japanese prefectures, universities/orgs, and Japanese names
 * 4. Katakana loanword variant normalization (strips trailing ー, maps ゔ <-> ぶ, うい -> うぃ, etc.)
 * 5. Fast O(1)-bucket prefix completion (e.g., あんどろ -> Android, ぎっとは -> GitHub, にゅーよー -> New York)
 * 6. Algorithmic Modified Hepburn Romaji transliteration for arbitrary Japanese proper nouns
 *    (any surname, given name, town, station, or brand: ひろゆき -> Hiroyuki, ちよだ -> Chiyoda, まっちゃ -> Matcha)
 */
object JapaneseEnglishCandidateHelper {

    private const val ASSET_DICT_NAME = "ja_en_proper_dict.tsv"
    private const val ASSET_KATAKANA_DICT_NAME = "katakana_en_dict.tsv"
    private const val RANK_PROPER_DEFAULT = 50
    private const val RANK_LOAN_FALLBACK = 9999

    private data class ReadingEntry(
        val reading: String,
        val words: List<String>,
        val normalizedReading: String = "",
        val freqRank: Int = RANK_PROPER_DEFAULT
    )

    private class DictionaryIndex(
        val entries: List<ReadingEntry>,
        val exactMap: Map<String, List<String>>,
        val normalizedMap: Map<String, List<String>>,
        val looseMap: Map<String, List<String>>,
        val exactRankMap: Map<String, Int>,
        val normalizedRankMap: Map<String, Int>,
        val prefixBuckets: Map<String, List<ReadingEntry>>
    )

    // Single-letter English alphabet readings (hiragana -> letter)
    private val singleLetterReadings: Map<String, Char> = linkedMapOf(
        "えー" to 'A', "えい" to 'A',
        "びー" to 'B',
        "しー" to 'C',
        "でぃー" to 'D', "でー" to 'D',
        "いー" to 'E',
        "えふ" to 'F',
        "じー" to 'G',
        "えいち" to 'H', "えっち" to 'H',
        "あい" to 'I',
        "じぇい" to 'J', "じぇー" to 'J',
        "けー" to 'K', "けい" to 'K',
        "える" to 'L',
        "えむ" to 'M',
        "えぬ" to 'N',
        "おー" to 'O',
        "ぴー" to 'P',
        "きゅー" to 'Q',
        "あーる" to 'R',
        "えす" to 'S',
        "てぃー" to 'T', "てー" to 'T',
        "ゆー" to 'U',
        "ぶい" to 'V', "ゔい" to 'V',
        "だぶりゅー" to 'W', "だぶる" to 'W',
        "えっくす" to 'X',
        "わい" to 'Y',
        "ぜっと" to 'Z', "ずぃー" to 'Z'
    )

    // Compact built-in core fallback (used before asset load or in pure JVM unit tests)
    private val coreFallbackEntries: List<ReadingEntry> = listOf(
        ReadingEntry("ぐーぐる", listOf("Google", "google")),
        ReadingEntry("あんどろいど", listOf("Android", "android")),
        ReadingEntry("あっぷる", listOf("Apple", "apple")),
        ReadingEntry("あいふぉん", listOf("iPhone")),
        ReadingEntry("ぎっと", listOf("Git", "git")),
        ReadingEntry("ぎっとはぶ", listOf("GitHub", "github")),
        ReadingEntry("ゆーちゅーぶ", listOf("YouTube", "youtube")),
        ReadingEntry("ちゃっとじーぴーてぃー", listOf("ChatGPT")),
        ReadingEntry("じぇみに", listOf("Gemini")),
        ReadingEntry("くろーど", listOf("Claude")),
        ReadingEntry("らいん", listOf("LINE", "line")),
        ReadingEntry("でぃすこーど", listOf("Discord", "discord")),
        ReadingEntry("ぴーしー", listOf("PC", "pc")),
        ReadingEntry("しーぴーゆー", listOf("CPU")),
        ReadingEntry("さーばー", listOf("server")),
        ReadingEntry("ゆーざー", listOf("user")),
        ReadingEntry("ありがとう", listOf("thank you", "thanks")),
        ReadingEntry("こんにちは", listOf("hello", "Hello")),
        ReadingEntry("とうきょう", listOf("Tokyo")),
        ReadingEntry("おおさか", listOf("Osaka")),
        ReadingEntry("にほん", listOf("Japan")),
        ReadingEntry("あめりか", listOf("America", "USA")),
        ReadingEntry("にゅーよーく", listOf("New York", "NY")),
        ReadingEntry("とよた", listOf("Toyota")),
        ReadingEntry("にんてんどう", listOf("Nintendo")),
        ReadingEntry("ぽけもん", listOf("Pokemon")),
        ReadingEntry("すたーばっくす", listOf("Starbucks")),
        ReadingEntry("おおたにしょうへい", listOf("Shohei Ohtani"))
    )

    @Volatile
    private var assetLoaded: Boolean = false

    @Volatile
    private var loadedProperEntries: List<ReadingEntry> = emptyList()

    @Volatile
    private var loadedKatakanaEntries: List<ReadingEntry> = emptyList()

    @Volatile
    private var activeIndex: DictionaryIndex = buildIndex(coreFallbackEntries)

    fun ensureLoaded(context: Context) {
        if (assetLoaded) return
        synchronized(this) {
            if (assetLoaded) return
            val proper = try {
                context.assets.open(ASSET_DICT_NAME).use { parseTsvEntries(it, defaultRank = RANK_PROPER_DEFAULT) }
            } catch (_: Throwable) {
                emptyList()
            }
            val katakana = try {
                context.assets.open(ASSET_KATAKANA_DICT_NAME).use { parseTsvEntries(it, defaultRank = RANK_LOAN_FALLBACK) }
            } catch (_: Throwable) {
                emptyList()
            }
            loadedProperEntries = proper
            loadedKatakanaEntries = katakana
            if (proper.isNotEmpty() || katakana.isNotEmpty()) {
                activeIndex = buildIndex(proper + coreFallbackEntries + katakana)
                assetLoaded = true
            }
        }
    }

    /**
     * Loads `reading<TAB>word1|word2|...` proper-noun dictionary entries from an [InputStream]
     * and merges them on top of the built-in core fallback and any loaded Katakana dictionary.
     */
    fun loadFromStream(inputStream: InputStream): Int {
        val parsed = parseTsvEntries(inputStream, defaultRank = RANK_PROPER_DEFAULT)
        if (parsed.isNotEmpty()) {
            synchronized(this) {
                loadedProperEntries = parsed
                activeIndex = buildIndex(loadedProperEntries + coreFallbackEntries + loadedKatakanaEntries)
                assetLoaded = true
            }
        }
        return parsed.size
    }

    /**
     * Loads `reading<TAB>word1|word2|...[<TAB>freq_rank]` Katakana-only loanword entries from an [InputStream]
     * (plain UTF-8 TSV) beneath curated proper-noun entries so proper-noun casing stays intact.
     */
    fun loadKatakanaDictFromStream(inputStream: InputStream): Int {
        val parsed = parseTsvEntries(inputStream, defaultRank = RANK_LOAN_FALLBACK)
        if (parsed.isNotEmpty()) {
            synchronized(this) {
                loadedKatakanaEntries = parsed
                activeIndex = buildIndex(loadedProperEntries + coreFallbackEntries + loadedKatakanaEntries)
                assetLoaded = true
            }
        }
        return parsed.size
    }

    /**
     * Loads gzipped `katakana_en_dict.tsv.gz` from an [InputStream] (also useful in JVM unit tests).
     */
    fun loadKatakanaDictFromGzipStream(inputStream: InputStream): Int {
        return GZIPInputStream(inputStream).use { loadKatakanaDictFromStream(it) }
    }

    private fun parseTsvEntries(inputStream: InputStream, defaultRank: Int): List<ReadingEntry> {
        val parsed = ArrayList<ReadingEntry>(2048)
        BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).useLines { lines ->
            lines.forEachIndexed { idx, rawLine ->
                var line = rawLine
                if (idx == 0 && line.startsWith("\uFEFF")) {
                    line = line.removePrefix("\uFEFF")
                }
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
                val tab1 = trimmed.indexOf('\t')
                if (tab1 <= 0 || tab1 >= trimmed.lastIndex) return@forEachIndexed
                val reading = trimmed.substring(0, tab1).trim()
                val tab2 = trimmed.indexOf('\t', startIndex = tab1 + 1)
                val rawWords = if (tab2 > tab1) trimmed.substring(tab1 + 1, tab2).trim() else trimmed.substring(tab1 + 1).trim()
                val rank = if (tab2 > tab1 && tab2 < trimmed.lastIndex) {
                    trimmed.substring(tab2 + 1).trim().toIntOrNull() ?: defaultRank
                } else {
                    defaultRank
                }
                val words = rawWords.split('|').map { it.trim() }.filter { it.isNotEmpty() }
                if (reading.isNotEmpty() && words.isNotEmpty()) {
                    parsed += ReadingEntry(reading = reading, words = words, freqRank = rank)
                }
            }
        }
        return parsed
    }

    fun entryCount(): Int = activeIndex.exactMap.size

    /**
     * Fast O(1) check whether [reading] matches a known proper noun or katakana loanword reading
     * in the offline index (used by unified-modifier AI disambiguation).
     */
    fun hasExactKnownReading(reading: String): Boolean {
        if (reading.length < 2) return false
        val idx = activeIndex
        if (reading in idx.exactMap) return true
        val norm = normalizeLoanReading(reading)
        return norm.isNotEmpty() && norm in idx.normalizedMap
    }

    private fun buildIndex(entries: List<ReadingEntry>): DictionaryIndex {
        val exact = LinkedHashMap<String, MutableList<String>>(entries.size)
        val exactRank = HashMap<String, Int>(entries.size)
        val normalized = HashMap<String, MutableList<String>>(entries.size)
        val normalizedRank = HashMap<String, Int>(entries.size)
        val loose = HashMap<String, MutableList<String>>(entries.size)
        val buckets = HashMap<String, MutableList<ReadingEntry>>(1024)
        val dedupedEntries = ArrayList<ReadingEntry>(entries.size)

        for (entry in entries) {
            val list = exact.getOrPut(entry.reading) { mutableListOf() }
            for (w in entry.words) {
                if (w !in list) list += w
            }
            val prevExactRank = exactRank[entry.reading]
            if (prevExactRank == null || entry.freqRank < prevExactRank) {
                exactRank[entry.reading] = entry.freqRank
            }

            val normKey = normalizeLoanReading(entry.reading)
            if (normKey.isNotEmpty() && normKey != entry.reading) {
                val nList = normalized.getOrPut(normKey) { mutableListOf() }
                for (w in entry.words) {
                    if (w !in nList) nList += w
                }
                val prevNormRank = normalizedRank[normKey]
                if (prevNormRank == null || entry.freqRank < prevNormRank) {
                    normalizedRank[normKey] = entry.freqRank
                }
            }

            // Build loose phonetic index (strips internal ー/っ and collapses loanword digraphs)
            // for readings >= 4 chars so spelling variants like こんぴゅた / あぷりけしょん still resolve.
            if (entry.reading.length >= 4) {
                val looseKey = normalizeLooseLoanKey(normKey.ifEmpty { entry.reading })
                if (looseKey.length >= 3 && looseKey != entry.reading && looseKey != normKey) {
                    val lList = loose.getOrPut(looseKey) { mutableListOf() }
                    if (lList.size < 4) {
                        for (w in entry.words) {
                            if (w !in lList && lList.size < 4) lList += w
                        }
                    }
                }
            }
        }

        for ((reading, words) in exact) {
            val normKey = normalizeLoanReading(reading)
            val rank = exactRank[reading] ?: RANK_LOAN_FALLBACK
            val merged = ReadingEntry(reading, words.toList(), normKey, rank)
            dedupedEntries += merged
            if (reading.length >= 2) {
                val key2 = reading.substring(0, 2)
                buckets.getOrPut(key2) { mutableListOf() }.add(merged)
                if (normKey.length >= 2) {
                    val normKey2 = normKey.substring(0, 2)
                    if (normKey2 != key2) {
                        buckets.getOrPut(normKey2) { mutableListOf() }.add(merged)
                    }
                }
            }
        }

        // Frequency-sort each 2-char prefix bucket once so prefix completion always yields high-frequency English first
        val bucketComparator = compareBy<ReadingEntry>({ it.freqRank }, { it.reading.length })
        for (bucket in buckets.values) {
            if (bucket.size > 1) {
                bucket.sortWith(bucketComparator)
            }
        }

        return DictionaryIndex(
            entries = dedupedEntries,
            exactMap = exact,
            normalizedMap = normalized,
            looseMap = loose,
            exactRankMap = exactRank,
            normalizedRankMap = normalizedRank,
            prefixBuckets = buckets
        )
    }

    /**
     * Normalizes common Japanese katakana-loanword spelling variants:
     * - Converts any Katakana characters to Hiragana
     * - Strips trailing chōon 'ー' (e.g. さーばー -> さーば, ゆーざー -> ゆーざ, こんぴゅーたー -> こんぴゅーた)
     * - Maps 'ゔ' / 'ぶぁ/ぶぃ/ぶぇ/ぶぉ' -> 'ば/び/べ/ぼ' (e.g. ゔぃでお <-> びでお, ゔぁーじょん <-> ばーじょん)
     * - Maps 'ふぉん' -> 'ほん' (e.g. へっどふぉん <-> へっどほん, いやふぉん <-> いやほん)
     * - Normalizes common small-kana omissions (うい->うぃ, うえ->うぇ, てい->てぃ, ふあ->ふぁ, ちえ->ちぇ, しえ->しぇ, etc.)
     */
    fun normalizeLoanReading(input: String): String {
        if (input.isEmpty()) return ""
        val n = input.length
        // Fast scan: if no Katakana, no trigger chars, and no trailing chōon to strip (only for >= 4 chars so
        // 3-char loanwords like へりー/はりー/ありー/そりー never collapse into 2-char native words へり/はり/あり/そり)
        var needsWork = n >= 4 && input[n - 1] == 'ー'
        if (!needsWork) {
            for (i in 0 until n) {
                val ch = input[i]
                if (ch in '\u30A1'..'\u30F6' ||
                    ch == 'ゔ' || ch == 'う' || ch == 'て' || ch == 'で' ||
                    ch == 'ふ' || ch == 'ち' || ch == 'じ' || ch == 'し' || ch == 'く'
                ) {
                    needsWork = true
                    break
                }
            }
        }
        if (!needsWork) return input

        fun toHira(c: Char): Char = if (c in '\u30A1'..'\u30F6') (c.code - 0x60).toChar() else c

        val sb = StringBuilder(n)
        var i = 0
        while (i < n) {
            val c0 = toHira(input[i])
            val c1 = if (i + 1 < n) toHira(input[i + 1]) else '\u0000'
            when (c0) {
                'ゔ' -> {
                    when (c1) {
                        'ぁ' -> { sb.append('ば'); i += 2 }
                        'ぃ' -> { sb.append('び'); i += 2 }
                        'ぇ' -> { sb.append('べ'); i += 2 }
                        'ぉ' -> { sb.append('ぼ'); i += 2 }
                        else -> { sb.append('ぶ'); i++ }
                    }
                }
                'う' -> {
                    when (c1) {
                        'い' -> { sb.append("うぃ"); i += 2 }
                        'え' -> { sb.append("うぇ"); i += 2 }
                        'お' -> { sb.append("うぉ"); i += 2 }
                        else -> { sb.append('う'); i++ }
                    }
                }
                'て' -> {
                    if (c1 == 'い') { sb.append("てぃ"); i += 2 } else { sb.append('て'); i++ }
                }
                'で' -> {
                    if (c1 == 'い') { sb.append("でぃ"); i += 2 } else { sb.append('で'); i++ }
                }
                'ふ' -> {
                    val c2 = if (i + 2 < n) toHira(input[i + 2]) else '\u0000'
                    if ((c1 == 'ぉ' || c1 == 'お') && c2 == 'ん') {
                        sb.append("ほん")
                        i += 3
                    } else {
                        when (c1) {
                            'あ' -> { sb.append("ふぁ"); i += 2 }
                            'い' -> { sb.append("ふぃ"); i += 2 }
                            'え' -> { sb.append("ふぇ"); i += 2 }
                            'お' -> { sb.append("ふぉ"); i += 2 }
                            else -> { sb.append('ふ'); i++ }
                        }
                    }
                }
                'ち' -> {
                    if (c1 == 'え') { sb.append("ちぇ"); i += 2 } else { sb.append('ち'); i++ }
                }
                'じ' -> {
                    if (c1 == 'え') { sb.append("じぇ"); i += 2 } else { sb.append('じ'); i++ }
                }
                'し' -> {
                    if (c1 == 'え') { sb.append("しぇ"); i += 2 } else { sb.append('し'); i++ }
                }
                'く' -> {
                    if (c1 == 'お') { sb.append("くぉ"); i += 2 } else { sb.append('く'); i++ }
                }
                else -> {
                    sb.append(c0)
                    i++
                }
            }
        }
        if (sb.length >= 4 && sb[sb.length - 1] == 'ー') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }

    /**
     * Forgiving Katakana loanword normalization key (Proposal 2):
     * Strips internal chōon ('ー') and gemination ('っ'), and collapses common Japanese loanword
     * spelling variations (ゔ→ぶ, ぢ→じ, づ→ず, てぃ→ち, でぃ→じ, ふぁ/ふぃ/ふぇ/ふぉ→は/ひ/へ/ほ, etc.).
     */
    fun normalizeLooseLoanKey(input: String): String {
        if (input.isEmpty()) return ""
        val base = normalizeLoanReading(input)
        val n = base.length
        val sb = StringBuilder(n)
        var i = 0
        while (i < n) {
            val c0 = base[i]
            if (c0 == 'ー' || c0 == 'っ') {
                i++
                continue
            }
            val c1 = if (i + 1 < n) base[i + 1] else '\u0000'
            when {
                c0 == 'て' && c1 == 'ぃ' -> { sb.append('ち'); i += 2 }
                c0 == 'で' && c1 == 'ぃ' -> { sb.append('じ'); i += 2 }
                c0 == 'と' && c1 == 'ぅ' -> { sb.append('つ'); i += 2 }
                c0 == 'ど' && c1 == 'ぅ' -> { sb.append('ず'); i += 2 }
                c0 == 'ふ' && c1 == 'ぁ' -> { sb.append('は'); i += 2 }
                c0 == 'ふ' && c1 == 'ぃ' -> { sb.append('ひ'); i += 2 }
                c0 == 'ふ' && c1 == 'ぇ' -> { sb.append('へ'); i += 2 }
                c0 == 'ふ' && c1 == 'ぉ' -> { sb.append('ほ'); i += 2 }
                c0 == 'う' && c1 == 'ぃ' -> { sb.append('い'); i += 2 }
                c0 == 'う' && c1 == 'ぇ' -> { sb.append('え'); i += 2 }
                c0 == 'う' && c1 == 'ぉ' -> { sb.append('お'); i += 2 }
                c0 == 'し' && c1 == 'ぇ' -> { sb.append('せ'); i += 2 }
                c0 == 'じ' && c1 == 'ぇ' -> { sb.append('ぜ'); i += 2 }
                c0 == 'ち' && c1 == 'ぇ' -> { sb.append('て'); i += 2 }
                c0 == 'ゔ' -> { sb.append('ぶ'); i++ }
                c0 == 'ぢ' -> { sb.append('じ'); i++ }
                c0 == 'づ' -> { sb.append('ず'); i++ }
                else -> { sb.append(c0); i++ }
            }
        }
        return sb.toString()
    }

    /**
     * Compound Katakana DP segmentation (Proposal 2):
     * Splits compound Katakana loanwords like "すくりーんれこーだー" -> "screen recorder",
     * "わいやれすまうす" -> "wireless mouse", "おーとせーぶ" -> "autosave" / "auto save"
     * into 2..3 high-frequency single-word English loanword segments.
     */
    private fun segmentCompoundLoanword(
        hiragana: String,
        index: DictionaryIndex,
        englishEngine: EnglishPredictionEngine?
    ): List<String> {
        val n = hiragana.length
        if (n < 5 || n > 24) return emptyList()

        data class State(val words: List<String>, val cost: Int)

        val dp = arrayOfNulls<State>(n + 1)
        dp[0] = State(emptyList(), 0)

        for (i in 0 until n) {
            val cur = dp[i] ?: continue
            if (cur.words.size >= 3) continue
            val maxEnd = minOf(n, i + 12)
            for (end in (i + 2)..maxEnd) {
                // Skip full string (already handled by exact/normalized lookup)
                if (i == 0 && end == n) continue
                val sub = hiragana.substring(i, end)
                val exactWords = index.exactMap[sub]
                var chosenWord: String? = null
                var rank = RANK_LOAN_FALLBACK

                if (exactWords != null) {
                    val w = exactWords.firstOrNull { isCleanCompoundToken(it) }
                    if (w != null) {
                        chosenWord = w
                        rank = index.exactRankMap[sub] ?: RANK_LOAN_FALLBACK
                    }
                }
                if (chosenWord == null && sub.length >= 3) {
                    val normSub = normalizeLoanReading(sub)
                    val normWords = index.exactMap[normSub] ?: index.normalizedMap[normSub]
                    val w = normWords?.firstOrNull { isCleanCompoundToken(it) }
                    if (w != null) {
                        chosenWord = w
                        rank = index.exactRankMap[normSub] ?: index.normalizedRankMap[normSub] ?: RANK_LOAN_FALLBACK
                    }
                }
                if (chosenWord == null) continue
                // Require reasonably common loanword segments (avoid random rare splits on normal Japanese)
                if (sub.length == 2 && rank > 1500) continue
                if (rank > 8500) continue

                val stepCost = cur.cost + 400 + (rank / 20) + if (sub.length == 2) 120 else 0
                val existing = dp[end]
                if (existing == null || stepCost < existing.cost) {
                    dp[end] = State(cur.words + chosenWord, stepCost)
                }
            }
        }

        val best = dp[n] ?: return emptyList()
        if (best.words.size !in 2..3) return emptyList()

        val out = LinkedHashSet<String>(2)
        val spaced = best.words.joinToString(" ")
        if (best.words.size == 2) {
            val joined = (best.words[0] + best.words[1]).lowercase()
            if (englishEngine?.containsWord(joined) == true) {
                out += joined
            }
        }
        out += spaced
        return out.toList()
    }

    private fun isCleanCompoundToken(word: String): Boolean {
        if (word.length < 2 || word.length > 16) return false
        for (ch in word) {
            if (ch !in 'a'..'z' && ch !in 'A'..'Z') return false
        }
        return true
    }

    /**
     * Detects Katakana / loanword input context (Proposal 3):
     * True when the primary Mozc candidate is predominantly Katakana (e.g. "コンピューター", "スケジュール")
     * or when the reading contains explicit foreign loanword markers (ー, ゔ, ふぁ/てぃ/でぃ/うぃ/しぇ...).
     */
    internal fun isLoanwordContext(normalizedPreedit: String, baseCandidates: List<CandidateItem>): Boolean {
        val topVal = baseCandidates.firstOrNull()?.value.orEmpty()
        if (topVal.length >= 2) {
            var kataCount = 0
            for (ch in topVal) {
                if (ch in '\u30A1'..'\u30FC') kataCount++
            }
            if (kataCount * 10 >= topVal.length * 7) return true
        }
        if (normalizedPreedit.length >= 2) {
            for (i in normalizedPreedit.indices) {
                val c = normalizedPreedit[i]
                if (c == 'ー' || c == 'ゔ') return true
                if (i + 1 < normalizedPreedit.length) {
                    val c1 = normalizedPreedit[i + 1]
                    if ((c == 'ふ' && c1 in "ぁぃぇぉ") ||
                        (c == 'て' && c1 == 'ぃ') ||
                        (c == 'で' && c1 == 'ぃ') ||
                        (c == 'う' && c1 in "ぃぇぉ") ||
                        ((c == 'し' || c == 'じ' || c == 'ち') && c1 == 'ぇ')
                    ) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun katakanaToHiragana(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch in '\u30A1'..'\u30F6') {
                sb.append((ch.code - 0x60).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Segments a hiragana string composed of 2..6 English letter readings into uppercase ASCII letters.
     * Example: "えーびーしー" -> "ABC", "えいちてぃーえむえる" -> "HTML", "ぴーしー" -> "PC".
     */
    fun decodeAlphabetSequence(hiragana: String): String? {
        if (hiragana.length < 2 || hiragana.length > 22) return null
        val n = hiragana.length
        val dp = arrayOfNulls<String>(n + 1)
        dp[0] = ""
        for (i in 0 until n) {
            val prefix = dp[i] ?: continue
            if (prefix.length >= 6) continue
            for ((reading, letter) in singleLetterReadings) {
                val end = i + reading.length
                if (end <= n && hiragana.startsWith(reading, startIndex = i)) {
                    val candidate = prefix + letter
                    val current = dp[end]
                    if (current == null || candidate.length < current.length) {
                        dp[end] = candidate
                    }
                }
            }
        }
        val result = dp[n]
        return if (result != null && result.length in 2..6) result else null
    }

    // Modified Hepburn Romaji tables for arbitrary Japanese proper nouns (names, places, brands)
    private val hepburnDigraphs: Map<String, String> = mapOf(
        "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
        "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho", "しぇ" to "she",
        "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho", "ちぇ" to "che",
        "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
        "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
        "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
        "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
        "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
        "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo", "じぇ" to "je",
        "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
        "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
        "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
        "てぃ" to "ti", "でぃ" to "di", "とぅ" to "tu", "どぅ" to "du",
        "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo",
        "ゔぁ" to "va", "ゔぃ" to "vi", "ゔぇ" to "ve", "ゔぉ" to "vo",
        "つぁ" to "tsa", "つぃ" to "tsi", "つぇ" to "tse", "つぉ" to "tso"
    )

    private val hepburnMonographs: Map<Char, String> = mapOf(
        'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
        'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
        'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
        'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
        'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
        'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
        'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
        'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
        'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
        'わ' to "wa", 'を' to "wo", 'ん' to "n",
        'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
        'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
        'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
        'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
        'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
        'ゔ' to "vu",
        'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
        'ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo"
    )

    /**
     * Converts a Hiragana string into standard lowercase Romaji (for 変換 key Hiragana -> Katakana -> Romaji cycling).
     * Preserves standard vowel sequences (e.g., "にほんご" -> "nihongo", "ありがとう" -> "arigatou", "まっちゃ" -> "matcha").
     */
    fun hiraganaToRomaji(hiragana: String): String? {
        if (hiragana.isEmpty() || hiragana.length > 32) return null
        val sb = StringBuilder(hiragana.length * 2)
        var i = 0
        val n = hiragana.length
        while (i < n) {
            val ch = hiragana[i]
            if (ch == 'ー') {
                i++
                continue
            }
            if (ch == 'っ') {
                if (i + 1 >= n) return null
                val nextSyllable = peekHepburnSyllable(hiragana, i + 1) ?: return null
                val geminate = when {
                    nextSyllable.startsWith("ch") -> "t"
                    nextSyllable.first() in "aeiou" -> ""
                    else -> nextSyllable.first().toString()
                }
                sb.append(geminate)
                i++
                continue
            }
            if (ch == 'ん') {
                sb.append('n')
                if (i + 1 < n) {
                    val nextSyl = peekHepburnSyllable(hiragana, i + 1)
                    if (nextSyl != null && (nextSyl.first() in "aeiouy")) {
                        sb.append('\'')
                    }
                }
                i++
                continue
            }
            if (i + 1 < n) {
                val pair = hiragana.substring(i, i + 2)
                val di = hepburnDigraphs[pair]
                if (di != null) {
                    sb.append(di)
                    i += 2
                    continue
                }
            }
            val mono = hepburnMonographs[ch] ?: return null
            sb.append(mono)
            i++
        }
        val raw = sb.toString()
        return raw.takeIf { it.isNotEmpty() }
    }

    /**
     * Transliterates a pure Hiragana string into capitalized Modified Hepburn Romaji.
     * Examples: "ひろゆき" -> "Hiroyuki", "まっちゃ" -> "Matcha", "さっぽろ" -> "Sapporo", "さとう" -> "Sato".
     */
    fun hiraganaToHepburnRomaji(hiragana: String, capitalize: Boolean = true): String? {
        if (hiragana.length < 2 || hiragana.length > 14) return null
        val sb = StringBuilder(hiragana.length * 2)
        var i = 0
        val n = hiragana.length
        while (i < n) {
            val ch = hiragana[i]
            if (ch == 'ー') {
                // In Hepburn proper nouns, chōon elongates the previous vowel without doubling letters
                i++
                continue
            }
            if (ch == 'っ') {
                if (i + 1 >= n) return null
                val nextSyllable = peekHepburnSyllable(hiragana, i + 1) ?: return null
                val geminate = when {
                    nextSyllable.startsWith("ch") -> "t"
                    nextSyllable.first() in "aeiou" -> ""
                    else -> nextSyllable.first().toString()
                }
                sb.append(geminate)
                i++
                continue
            }
            if (ch == 'ん') {
                sb.append('n')
                if (i + 1 < n) {
                    val nextSyl = peekHepburnSyllable(hiragana, i + 1)
                    if (nextSyl != null && (nextSyl.first() in "aeiouy")) {
                        sb.append('\'')
                    }
                }
                i++
                continue
            }
            if (i + 1 < n) {
                val pair = hiragana.substring(i, i + 2)
                val di = hepburnDigraphs[pair]
                if (di != null) {
                    appendHepburnSyllable(sb, di)
                    i += 2
                    continue
                }
            }
            val mono = hepburnMonographs[ch] ?: return null
            appendHepburnSyllable(sb, mono)
            i++
        }
        val raw = sb.toString()
        if (raw.length < 2) return null
        return if (capitalize) raw.replaceFirstChar { it.uppercaseChar() } else raw
    }

    private fun peekHepburnSyllable(hiragana: String, idx: Int): String? {
        if (idx >= hiragana.length) return null
        if (idx + 1 < hiragana.length) {
            hepburnDigraphs[hiragana.substring(idx, idx + 2)]?.let { return it }
        }
        return hepburnMonographs[hiragana[idx]]
    }

    private fun appendHepburnSyllable(sb: StringBuilder, syl: String) {
        // Modified Hepburn long-vowel elision: o + u -> o (e.g. さとう -> Sato, とうきょう -> Tokyo),
        // o + o -> o (おおさか -> Osaka), u + u -> u (ゆうき -> Yuki)
        if (sb.isNotEmpty()) {
            val prev = sb[sb.length - 1]
            if ((prev == 'o' && (syl == "u" || syl == "o")) || (prev == 'u' && syl == "u")) {
                return
            }
        }
        sb.append(syl)
    }

    /**
     * Injects offline English, Alphabet & Proper Noun candidates into Japanese conversion results.
     *
     * Rules to keep the candidate bar clean and accurate:
     * - No generic automatic Romaji for plain Japanese words (only dictionary English/proper nouns;
     *   explicit Romaji is available via the 変換 key: ひらがな -> カタカナ -> ローマ字).
     * - Prefix completion requires >= 4 hiragana characters AND >= 60% reading coverage
     *   (so short prefixes like "にん" never prematurely flood with "Nintendo" or "ninja").
     */
    fun injectEnglishAndAlphabetCandidates(
        preedit: String,
        rawAscii: String,
        baseCandidates: List<CandidateItem>,
        englishEngine: EnglishPredictionEngine? = null,
        maxInjected: Int = 4
    ): List<CandidateItem> {
        val normalizedPreedit = katakanaToHiragana(preedit.trim())
        val normalizedAscii = rawAscii.trim()
        if (normalizedPreedit.isEmpty() && normalizedAscii.isEmpty()) return baseCandidates

        val index = activeIndex
        val suggestions = LinkedHashSet<String>()
        val loanwordContext = isLoanwordContext(normalizedPreedit, baseCandidates)
        var prioritizeHigh = false
        var hasDirectLoanwordMatch = false

        // 1. JA_QWERTY raw ASCII / English word predictions (fast prefix/exact only — no 1,048-word fuzzy scan per Japanese keystroke)
        if (normalizedAscii.length >= 2 && normalizedAscii.all { it.code in 0x21..0x7E && it.isLetterOrDigit() }) {
            val lowerAscii = normalizedAscii.lowercase()
            var hasRealEnglishMatch = false
            if (englishEngine != null) {
                val enSuggestions = englishEngine.suggest(normalizedAscii, maxCount = 4, allowFuzzy = false)
                for (w in enSuggestions) {
                    if (w.length >= 2) {
                        suggestions += w
                        if (!w.equals(normalizedAscii, ignoreCase = true)) {
                            hasRealEnglishMatch = true
                        }
                    }
                }
            }
            suggestions += normalizedAscii
            if (normalizedAscii.first().isLowerCase() && normalizedAscii.length >= 3) {
                suggestions += normalizedAscii.replaceFirstChar { it.uppercaseChar() }
            }
            if (lowerAscii != normalizedAscii) {
                suggestions += lowerAscii
            }
            if (hasRealEnglishMatch) {
                prioritizeHigh = true
            }
        }

        // 2. Single-letter alphabet reading (e.g., えー -> A, a, Ａ)
        singleLetterReadings[normalizedPreedit]?.let { letter ->
            suggestions += letter.toString()
            suggestions += letter.lowercaseChar().toString()
            suggestions += (letter.code + 0xFEE0).toChar().toString()
        }

        // 3. Exact Japanese reading -> English / Proper Noun / Katakana Loanword dictionary match
        index.exactMap[normalizedPreedit]?.let { matches ->
            matches.forEach { suggestions += it }
            if (matches.isNotEmpty()) hasDirectLoanwordMatch = true
        }

        // 4. Loanword spelling-variant fallback (compute normKey at most once across steps 4, 4b, 6)
        var cachedNormKey: String? = null
        fun getNormKey(): String {
            return cachedNormKey ?: normalizeLoanReading(normalizedPreedit).also { cachedNormKey = it }
        }
        if (suggestions.size < maxInjected && normalizedPreedit.length >= 2) {
            val normKey = getNormKey()
            if (normKey != normalizedPreedit) {
                index.exactMap[normKey]?.let { matches ->
                    matches.forEach { suggestions += it }
                    if (matches.isNotEmpty()) hasDirectLoanwordMatch = true
                }
            }
            index.normalizedMap[normKey]?.let { matches ->
                matches.forEach { suggestions += it }
                if (matches.isNotEmpty()) hasDirectLoanwordMatch = true
            }
        }

        // 4b. Loose Katakana variant fallback (strips internal ー/っ and collapses digraph variants, e.g. こんぴゅた -> computer).
        //     Restricted to Katakana/loanword contexts so ordinary Japanese words never collide with loose loanword keys.
        if (!hasDirectLoanwordMatch && loanwordContext && suggestions.size < maxInjected && normalizedPreedit.length >= 4) {
            val looseKey = normalizeLooseLoanKey(getNormKey())
            if (looseKey.length >= 3) {
                index.looseMap[looseKey]?.let { matches ->
                    matches.forEach { suggestions += it }
                    if (matches.isNotEmpty()) hasDirectLoanwordMatch = true
                }
            }
        }

        // 5. Multi-letter alphabet sequence DP decoding (e.g., えーびーしー -> ABC, しーぴーゆー -> CPU)
        if (suggestions.size < maxInjected) {
            decodeAlphabetSequence(normalizedPreedit)?.let { seq ->
                suggestions += seq
                if (seq.length <= 4) {
                    suggestions += seq.lowercase()
                }
            }
        }

        // 5b. Compound Katakana DP segmentation (Proposal 2: e.g. すくりーんれこーだー -> screen recorder, わいやれすまうす -> wireless mouse)
        if (!hasDirectLoanwordMatch && suggestions.size < maxInjected && normalizedPreedit.length >= 5 &&
            (loanwordContext || normalizedPreedit.length >= 6)
        ) {
            val compoundMatches = segmentCompoundLoanword(normalizedPreedit, index, englishEngine)
            if (compoundMatches.isNotEmpty()) {
                compoundMatches.forEach { suggestions += it }
                hasDirectLoanwordMatch = true
            }
        }

        // 6. Frequency-ranked prefix completion (Proposal 3):
        //    - Standard context: >= 4 chars AND >= 60% reading coverage
        //    - Strong Katakana loanword context: >= 3 chars AND >= 65% reading coverage (top frequent entries only)
        val allowPrefixCompletion = normalizedPreedit.length >= 4 ||
            (loanwordContext && normalizedPreedit.length >= 3)
        if (allowPrefixCompletion && suggestions.size < maxInjected) {
            val normPrefix = getNormKey()
            val bucket1 = index.prefixBuckets[normalizedPreedit.substring(0, 2)].orEmpty()
            val bucket2 = if (normPrefix.length >= 2 && normPrefix.substring(0, 2) != normalizedPreedit.substring(0, 2)) {
                index.prefixBuckets[normPrefix.substring(0, 2)].orEmpty()
            } else {
                emptyList()
            }
            val combined = if (bucket2.isEmpty()) bucket1 else (bucket1 + bucket2)
            val minCoverageTenths = if (normalizedPreedit.length == 3) 65 else 60
            val maxFreqForShort = if (normalizedPreedit.length == 3) 2000 else Int.MAX_VALUE
            var prefixAdded = 0
            for (entry in combined) {
                if (entry.freqRank > maxFreqForShort) continue
                val rawMatches = entry.reading.length > normalizedPreedit.length &&
                    entry.reading.startsWith(normalizedPreedit) &&
                    normalizedPreedit.length * 100 >= entry.reading.length * minCoverageTenths
                val normTarget = entry.normalizedReading
                val normMatches = !rawMatches && normPrefix.length >= 3 &&
                    normTarget.length > normPrefix.length &&
                    normTarget.startsWith(normPrefix) &&
                    normPrefix.length * 100 >= normTarget.length * minCoverageTenths
                if (rawMatches || normMatches) {
                    val word = entry.words.firstOrNull()
                    if (word != null && suggestions.add(word)) {
                        prefixAdded++
                    }
                    if (prefixAdded >= 2 || suggestions.size >= maxInjected) break
                }
            }
        }

        if (suggestions.isEmpty()) return baseCandidates

        val existingValues = baseCandidates.mapTo(HashSet()) { it.value }
        val toAdd = suggestions
            .filter { it.isNotBlank() && it !in existingValues }
            .take(maxInjected)
            .mapIndexed { idx, word ->
                CandidateItem(
                    id = -20000 - idx,
                    value = word,
                    reading = normalizedPreedit.ifEmpty { normalizedAscii },
                    annotation = "EN",
                    isSynthetic = true
                )
            }
        if (toAdd.isEmpty()) return baseCandidates

        // Proposal 3: Context-adaptive insertion position:
        // - Strong Katakana loanword context + direct/compound match -> slot 2 (right behind #1 Katakana)
        // - Raw JA_QWERTY English word match -> slot 3
        // - Ordinary Japanese sentence/word -> slot 4 (never intrudes on top Kanji)
        val aiOffset = if (baseCandidates.firstOrNull()?.annotation == "AI") 1 else 0
        val insertPos = when {
            loanwordContext && hasDirectLoanwordMatch -> minOf(1 + aiOffset, baseCandidates.size)
            prioritizeHigh -> minOf(2 + aiOffset, baseCandidates.size)
            else -> minOf(3 + aiOffset, baseCandidates.size)
        }
        val merged = ArrayList<CandidateItem>(baseCandidates.size + toAdd.size)
        merged.addAll(baseCandidates.subList(0, insertPos))
        merged.addAll(toAdd)
        merged.addAll(baseCandidates.subList(insertPos, baseCandidates.size))
        return merged
    }
}
