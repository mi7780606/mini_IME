package io.github.miniime.keyboard.ime

import io.github.miniime.keyboard.engine.CandidateItem
import java.text.NumberFormat
import java.util.Locale

/**
 * Pure-Kotlin offline Japanese spoken number + prefix + counter/unit converter.
 *
 * Examples:
 * - だいいちもん -> 第1問
 * - だいじゅうにわ -> 第12話
 * - だいさんかい -> 第3回
 * - ぜんじゅうもん -> 全10問
 * - ごごさんじはん -> 午後3時半
 * - ごぜんはちじさんじゅっぷん -> 午前8時30分
 * - れいわはちねん -> 令和8年
 * - さんがついつか -> 3月5日
 * - いっかいめ -> 1回目
 * - せんえん -> 1000円, 1,000円
 * - ごじゅうぱーせんと -> 50%
 * - にひゃくぐらむ -> 200g
 * - みっかかん -> 3日間
 *
 * Includes strict false-positive guards so everyday non-number words
 * (いちご, にほん, いちば, さんぽ, しごと, いっしょ, せんせい, まんが, etc.) are never polluted.
 */
object JapaneseNumberCandidateHelper {

    private const val ANNOTATION_NUM = "NUM"

    private data class PrefixSpec(
        val reading: String,
        val surface: String,
        val requireOrdinalCounter: Boolean = false,
        val timeOnly: Boolean = false,
        val eraOnly: Boolean = false
    )

    private data class CounterSpec(
        val reading: String,
        val surfaces: List<String>,
        val allowNativeNum: Boolean = false,
        val ordinalFriendly: Boolean = false,
        val timeCounter: Boolean = false,
        val commaFormat: Boolean = false,
        val eraCounter: Boolean = false
    )

    private val PREFIXES: List<PrefixSpec> = listOf(
        PrefixSpec("だい", "第", requireOrdinalCounter = true),
        PrefixSpec("ぜん", "全"),
        PrefixSpec("やく", "約"),
        PrefixSpec("ごぜん", "午前", timeOnly = true),
        PrefixSpec("ごご", "午後", timeOnly = true),
        PrefixSpec("れいわ", "令和", eraOnly = true),
        PrefixSpec("へいせい", "平成", eraOnly = true),
        PrefixSpec("しょうわ", "昭和", eraOnly = true),
        PrefixSpec("たいしょう", "大正", eraOnly = true),
        PrefixSpec("めいじ", "明治", eraOnly = true),
        PrefixSpec("さいだい", "最大"),
        PrefixSpec("さいてい", "最低"),
        PrefixSpec("べすと", "ベスト"),
        PrefixSpec("とっぷ", "トップ"),
        PrefixSpec("あと", "あと"),
        PrefixSpec("もう", "もう")
    ).sortedByDescending { it.reading.length }

    // Special irregular Japanese date/age/people/object readings
    private val SPECIAL_FULL_NUMBERS: Map<String, List<String>> = mapOf(
        "ついたち" to listOf("1日"),
        "ふつか" to listOf("2日"),
        "みっか" to listOf("3日"),
        "よっか" to listOf("4日"),
        "いつか" to listOf("5日"),
        "むいか" to listOf("6日"),
        "なのか" to listOf("7日"),
        "ようか" to listOf("8日"),
        "ここのか" to listOf("9日"),
        "とおか" to listOf("10日"),
        "じゅうよっか" to listOf("14日"),
        "はつか" to listOf("20日"),
        "にじゅうよっか" to listOf("24日"),
        "ふつかかん" to listOf("2日間"),
        "みっかかん" to listOf("3日間"),
        "よっかかん" to listOf("4日間"),
        "いつかかん" to listOf("5日間"),
        "むいかかん" to listOf("6日間"),
        "なのかかん" to listOf("7日間"),
        "ようかかん" to listOf("8日間"),
        "ここのかかん" to listOf("9日間"),
        "とおかかん" to listOf("10日間"),
        "ふつかめ" to listOf("2日目"),
        "みっかめ" to listOf("3日目"),
        "よっかめ" to listOf("4日目"),
        "いつかめ" to listOf("5日目"),
        "むいかめ" to listOf("6日目"),
        "なのかめ" to listOf("7日目"),
        "ようかめ" to listOf("8日目"),
        "ここのかめ" to listOf("9日目"),
        "とおかめ" to listOf("10日目"),
        "はつかかん" to listOf("20日間"),
        "はたち" to listOf("20歳"),
        "ひとり" to listOf("1人"),
        "ふたり" to listOf("2人"),
        "ひとりめ" to listOf("1人目"),
        "ふたりめ" to listOf("2人目"),
        "ひとつ" to listOf("1つ"),
        "ふたつ" to listOf("2つ"),
        "みっつ" to listOf("3つ"),
        "よっつ" to listOf("4つ"),
        "いつつ" to listOf("5つ"),
        "むっつ" to listOf("6つ"),
        "ななつ" to listOf("7つ"),
        "やっつ" to listOf("8つ"),
        "ここのつ" to listOf("9つ"),
        "ひとつめ" to listOf("1つ目"),
        "ふたつめ" to listOf("2つ目"),
        "みっつめ" to listOf("3つ目"),
        "よっつめ" to listOf("4つ目"),
        "いつつめ" to listOf("5つ目"),
        "むっつめ" to listOf("6つ目"),
        "ななつめ" to listOf("7つ目"),
        "やっつめ" to listOf("8つ目"),
        "ここのつめ" to listOf("9つ目"),
        "がんねん" to listOf("元年")
    )

    private val SPECIAL_DAY_NUMBER: Map<String, Int> = mapOf(
        "ついたち" to 1,
        "ふつか" to 2,
        "みっか" to 3,
        "よっか" to 4,
        "いつか" to 5,
        "むいか" to 6,
        "なのか" to 7,
        "ようか" to 8,
        "ここのか" to 9,
        "とおか" to 10,
        "じゅうよっか" to 14,
        "はつか" to 20,
        "にじゅうよっか" to 24
    )

    private val COUNTERS: List<CounterSpec> = listOf(
        // Multi-syllable counters & suffixed counters (matched longest-first)
        CounterSpec("みりりっとる", listOf("mL")),
        CounterSpec("きろめーとる", listOf("km")),
        CounterSpec("きろぐらむ", listOf("kg")),
        CounterSpec("せんちめーとる", listOf("cm")),
        CounterSpec("みりめーとる", listOf("mm")),
        CounterSpec("ぱーせんと", listOf("%")),
        CounterSpec("じかんはん", listOf("時間半"), timeCounter = true),
        CounterSpec("じかんまえ", listOf("時間前"), timeCounter = true),
        CounterSpec("じかんめ", listOf("時間目"), ordinalFriendly = true),
        CounterSpec("しゅうかん", listOf("週間")),
        CounterSpec("ねんせい", listOf("年生")),
        CounterSpec("ねんかん", listOf("年間")),
        CounterSpec("ねんまえ", listOf("年前")),
        CounterSpec("ねんめ", listOf("年目"), ordinalFriendly = true),
        CounterSpec("にちかん", listOf("日間")),
        CounterSpec("にちまえ", listOf("日前")),
        CounterSpec("にちめ", listOf("日目"), ordinalFriendly = true),
        CounterSpec("かげつかん", listOf("ヶ月間", "か月間")),
        CounterSpec("かげつめ", listOf("ヶ月目", "か月目"), ordinalFriendly = true),
        CounterSpec("かげつ", listOf("ヶ月", "か月")),
        CounterSpec("ごうしつ", listOf("号室")),
        CounterSpec("ちょうめ", listOf("丁目")),
        CounterSpec("めーとる", listOf("m")),
        CounterSpec("りっとる", listOf("L")),
        CounterSpec("ぐらむ", listOf("g")),
        CounterSpec("せんち", listOf("cm")),
        CounterSpec("ぺーじ", listOf("ページ"), ordinalFriendly = true),
        CounterSpec("じかん", listOf("時間"), timeCounter = true),
        CounterSpec("じはん", listOf("時半"), timeCounter = true),
        CounterSpec("ふんまえ", listOf("分前"), timeCounter = true),
        CounterSpec("ぷんまえ", listOf("分前"), timeCounter = true),
        CounterSpec("ふんご", listOf("分後"), timeCounter = true),
        CounterSpec("ぷんご", listOf("分後"), timeCounter = true),
        CounterSpec("にちご", listOf("日後")),
        CounterSpec("ねんご", listOf("年後")),
        CounterSpec("もんめ", listOf("問目"), ordinalFriendly = true),
        CounterSpec("かいめ", listOf("回目"), ordinalFriendly = true),
        CounterSpec("ばんめ", listOf("番目"), ordinalFriendly = true),
        CounterSpec("ばんち", listOf("番地")),
        CounterSpec("にんめ", listOf("人目"), ordinalFriendly = true),
        CounterSpec("しゅうめ", listOf("週目"), ordinalFriendly = true),
        CounterSpec("しゃめ", listOf("社目"), ordinalFriendly = true),
        CounterSpec("だんめ", listOf("段目", "弾目"), ordinalFriendly = true),
        CounterSpec("しょうめ", listOf("章目"), ordinalFriendly = true),
        CounterSpec("わめ", listOf("話目"), ordinalFriendly = true),
        CounterSpec("こめ", listOf("個目"), ordinalFriendly = true),
        CounterSpec("まいめ", listOf("枚目"), ordinalFriendly = true),
        CounterSpec("ほんめ", listOf("本目"), ordinalFriendly = true),
        CounterSpec("ぼんめ", listOf("本目"), ordinalFriendly = true),
        CounterSpec("ぽんめ", listOf("本目"), ordinalFriendly = true),
        CounterSpec("さつめ", listOf("冊目"), ordinalFriendly = true),
        CounterSpec("けんめ", listOf("件目"), ordinalFriendly = true),
        CounterSpec("だいめ", listOf("台目", "代目"), ordinalFriendly = true),
        CounterSpec("はいめ", listOf("杯目"), ordinalFriendly = true),
        CounterSpec("ばいめ", listOf("杯目"), ordinalFriendly = true),
        CounterSpec("ぱいめ", listOf("杯目"), ordinalFriendly = true),
        CounterSpec("きろ", listOf("kg", "km")),
        CounterSpec("みり", listOf("mm")),
        CounterSpec("どる", listOf("ドル"), commaFormat = true),
        CounterSpec("がつ", listOf("月")),
        CounterSpec("ねん", listOf("年"), eraCounter = true),
        CounterSpec("にち", listOf("日"), ordinalFriendly = true),
        CounterSpec("しゅう", listOf("週"), ordinalFriendly = true),
        CounterSpec("びょう", listOf("秒"), timeCounter = true),
        CounterSpec("ふん", listOf("分"), timeCounter = true),
        CounterSpec("ぷん", listOf("分"), timeCounter = true),
        CounterSpec("もん", listOf("問"), ordinalFriendly = true),
        CounterSpec("かい", listOf("回", "階"), ordinalFriendly = true),
        CounterSpec("がい", listOf("階", "回"), ordinalFriendly = true),
        CounterSpec("しょう", listOf("章", "勝"), ordinalFriendly = true),
        CounterSpec("じょう", listOf("条"), ordinalFriendly = true),
        CounterSpec("だん", listOf("弾", "段"), ordinalFriendly = true),
        CounterSpec("ばん", listOf("番"), ordinalFriendly = true),
        CounterSpec("にん", listOf("人")),
        CounterSpec("ほん", listOf("本")),
        CounterSpec("ぼん", listOf("本")),
        CounterSpec("ぽん", listOf("本")),
        CounterSpec("まい", listOf("枚")),
        CounterSpec("ひき", listOf("匹")),
        CounterSpec("びき", listOf("匹")),
        CounterSpec("ぴき", listOf("匹")),
        CounterSpec("さつ", listOf("冊")),
        CounterSpec("けん", listOf("件")),
        CounterSpec("てん", listOf("点")),
        CounterSpec("えん", listOf("円"), commaFormat = true),
        CounterSpec("さい", listOf("歳")),
        CounterSpec("くみ", listOf("組"), ordinalFriendly = true),
        CounterSpec("ごう", listOf("号"), ordinalFriendly = true),
        CounterSpec("だい", listOf("台", "代")),
        CounterSpec("そく", listOf("足")),
        CounterSpec("はい", listOf("杯", "敗")),
        CounterSpec("ばい", listOf("倍", "杯")),
        CounterSpec("ぱい", listOf("杯", "敗")),
        CounterSpec("はく", listOf("泊")),
        CounterSpec("ぱく", listOf("泊")),
        CounterSpec("しゃ", listOf("社", "者"), ordinalFriendly = true),
        CounterSpec("わり", listOf("割")),
        CounterSpec("かん", listOf("巻"), ordinalFriendly = true),
        CounterSpec("せつ", listOf("節"), ordinalFriendly = true),
        CounterSpec("こう", listOf("項"), ordinalFriendly = true),
        CounterSpec("まく", listOf("幕"), ordinalFriendly = true),
        CounterSpec("せん", listOf("戦"), ordinalFriendly = true),
        CounterSpec("きょく", listOf("局", "曲"), ordinalFriendly = true),
        CounterSpec("ぎょく", listOf("局")),
        CounterSpec("わ", listOf("話"), ordinalFriendly = true),
        CounterSpec("ぶ", listOf("部"), ordinalFriendly = true),
        CounterSpec("い", listOf("位"), ordinalFriendly = true),
        CounterSpec("き", listOf("期"), ordinalFriendly = true),
        CounterSpec("じ", listOf("時", "次"), ordinalFriendly = true, timeCounter = true),
        CounterSpec("こ", listOf("個")),
        CounterSpec("ど", listOf("度", "℃")),
        CounterSpec("は", listOf("波"), ordinalFriendly = true)
    ).sortedByDescending { it.reading.length }

    // Words that happen to start/end like Japanese number + counter but are ordinary non-number words
    private val FALSE_POSITIVE_BLOCKLIST: Set<String> = hashSetOf(
        "いちご", "にほん", "にっぽん", "いちば", "いちばん",
        "いっしょ", "いっしょう", "いっき", "いっせん",
        "さんぽ", "さんか", "さんこう", "さんせい", "さんかく", "さんぎょう", "さんび",
        "しごと", "しぜん", "しあわせ", "しっぱい", "しけん", "しゅう", "しょう", "しだい", "しき", "しわ", "しぶ",
        "ごぜん", "ごご", "ごかい", "ごう", "ごみ", "ごま", "ごむ", "ごろ", "ごい", "ごき", "ごじ",
        "ろくに", "ろっく", "くろう", "くすり", "くつ", "くも", "くび", "くに", "くさ", "くり", "くろ", "くら", "くみ", "くう",
        "よる", "よこ", "よい", "よし", "よわ", "よぶ", "よじ", "よき", "よこく", "よてい", "よそう",
        "にいさん", "にし", "にわ", "にく", "にじ", "にもつ", "にどと", "にぶ", "にき", "にこ", "にわとり",
        "ひとまず", "ひとこと", "ひとつぶ", "ひとりごと", "ひときわ", "ひとごみ",
        "じゅうぶん", "じゅうよう", "じゅうしょ", "じゅうたい", "じゅうでん", "じゅうなん", "じゅうらい", "じゅうどう",
        "せんせい", "せんたく", "せんもん", "せんしゅ", "せんぱい", "せんそう", "せんきょ", "せんたくき", "せんざい",
        "まんが", "まんぞく", "まんじゅう", "まんなか", "まんねん", "まんいん", "まんてん",
        "だいじ", "だいじょうぶ", "だいたい", "だいぶ", "だいがく", "だいどころ", "だいきらい", "だいすき",
        "だいひょう", "だいめい", "だいほん", "だいとうりょう", "だいにんき", "だいせいこう",
        "ぜんぶ", "ぜんたい", "ぜんぜん", "ぜんこく", "ぜんいん", "ぜんはん", "ぜんご", "ぜんかい",
        "やくそく", "やくわり", "やくにたつ", "やくひん", "やくしゃ", "やくば",
        "はちみつ", "はちまき", "ななめ", "ななつぼし", "きゅうけい", "きゅうり", "きゅうしゅう", "きゅうこう", "きゅうきゅう"
    )

    private val DIGIT_TOKENS: List<Pair<String, Int>> = listOf(
        "きゅう" to 9,
        "なな" to 7,
        "しち" to 7,
        "いち" to 1,
        "いっ" to 1,
        "さん" to 3,
        "よん" to 4,
        "ろく" to 6,
        "ろっ" to 6,
        "はち" to 8,
        "はっ" to 8,
        "ぜろ" to 0,
        "れい" to 0,
        "にー" to 2,
        "に" to 2,
        "よ" to 4,
        "し" to 4,
        "ご" to 5,
        "く" to 9
    )

    /**
     * Parses a pure Sino-Japanese spoken integer reading (0..999,999,999).
     * Returns null if the string cannot be cleanly parsed as a valid Japanese numeral.
     */
    fun parseJapaneseNumber(reading: String): Long? {
        if (reading.isEmpty() || reading.length > 30) return null
        if (reading == "ぜろ" || reading == "れい") return 0L

        var remaining = reading
        var total = 0L

        // Handle おく (10^8)
        val okuIdx = remaining.indexOf("おく")
        if (okuIdx >= 0) {
            val left = remaining.substring(0, okuIdx)
            val leftVal = if (left.isEmpty()) 1L else parseUnder10000(left) ?: return null
            if (leftVal <= 0L) return null
            total += leftVal * 100_000_000L
            remaining = remaining.substring(okuIdx + 2)
        }

        // Handle まん (10^4)
        val manIdx = remaining.indexOf("まん")
        if (manIdx >= 0) {
            val left = remaining.substring(0, manIdx)
            val leftVal = if (left.isEmpty()) 1L else parseUnder10000(left) ?: return null
            if (leftVal <= 0L) return null
            total += leftVal * 10_000L
            remaining = remaining.substring(manIdx + 2)
        }

        if (remaining.isNotEmpty()) {
            val remVal = parseUnder10000(remaining) ?: return null
            total += remVal
        }
        return total
    }

    private fun parseUnder10000(s: String): Long? {
        if (s.isEmpty()) return null
        var i = 0
        val n = s.length
        var acc = 0L
        var usedThousand = false
        var usedHundred = false
        var usedTen = false
        var usedUnit = false

        while (i < n) {
            // Check standalone multiplier (せん, ひゃく, じゅう, じゅっ, じっ)
            val multMatch = matchMultiplier(s, i)
            if (multMatch != null) {
                val (mult, len) = multMatch
                if (!canUseMultiplier(mult, usedThousand, usedHundred, usedTen, usedUnit)) return null
                acc += mult
                when (mult) {
                    1000L -> usedThousand = true
                    100L -> usedHundred = true
                    10L -> usedTen = true
                }
                i += len
                continue
            }

            // Otherwise expect a digit 1..9
            val digitMatch = matchDigit(s, i) ?: return null
            val (digit, dLen) = digitMatch
            if (digit == 0) return null
            i += dLen

            // Check if followed by a multiplier
            val nextMult = matchMultiplier(s, i)
            if (nextMult != null) {
                val (mult, mLen) = nextMult
                if (!canUseMultiplier(mult, usedThousand, usedHundred, usedTen, usedUnit)) return null
                // Disallow invalid "いちじゅう" / "いちひゃく" / "いちせん"
                if (digit == 1 && (mult == 10L || mult == 100L || mult == 1000L)) return null
                acc += digit * mult
                when (mult) {
                    1000L -> usedThousand = true
                    100L -> usedHundred = true
                    10L -> usedTen = true
                }
                i += mLen
            } else {
                if (usedUnit) return null
                acc += digit
                usedUnit = true
            }
        }
        return if (acc > 0L) acc else null
    }

    private fun canUseMultiplier(
        mult: Long,
        usedThousand: Boolean,
        usedHundred: Boolean,
        usedTen: Boolean,
        usedUnit: Boolean
    ): Boolean = when (mult) {
        1000L -> !usedThousand && !usedHundred && !usedTen && !usedUnit
        100L -> !usedHundred && !usedTen && !usedUnit
        10L -> !usedTen && !usedUnit
        else -> false
    }

    private fun matchMultiplier(s: String, pos: Int): Pair<Long, Int>? {
        val rem = s.length - pos
        if (rem >= 3) {
            val sub3 = s.substring(pos, pos + 3)
            when (sub3) {
                "ひゃく", "びゃく", "ぴゃく" -> return 100L to 3
                "じゅう", "じゅっ" -> return 10L to 3
            }
        }
        if (rem >= 2) {
            val sub2 = s.substring(pos, pos + 2)
            when (sub2) {
                "せん", "ぜん" -> return 1000L to 2
                "じっ" -> return 10L to 2
            }
        }
        return null
    }

    private fun matchDigit(s: String, pos: Int): Pair<Int, Int>? {
        for ((tok, value) in DIGIT_TOKENS) {
            if (s.startsWith(tok, startIndex = pos)) {
                return value to tok.length
            }
        }
        return null
    }

    /**
     * Generates Japanese number/date/time/counter candidates for [preedit].
     * Pure function suitable for unit testing and hot-path execution.
     */
    fun generateNumberCandidates(preedit: String): List<String> {
        val hira = katakanaToHiragana(preedit.trim())
        if (hira.length < 2 || hira.length > 28) return emptyList()
        if (hira in FALSE_POSITIVE_BLOCKLIST) return emptyList()

        val results = LinkedHashSet<String>(4)

        // 1. Special irregular full matches (ついたち -> 1日, みっかかん -> 3日間, ひとり -> 1人, はたち -> 20歳, etc.)
        SPECIAL_FULL_NUMBERS[hira]?.let { list ->
            results.addAll(list)
        }

        // 2. Compound Month + Day (e.g. さんがついつか -> 3月5日, じゅうにがつにじゅうごにち -> 12月25日)
        tryParseMonthDay(hira)?.let { results.add(it) }

        // 3. Compound Time (e.g. ごごさんじじゅうごふん -> 午後3時15分, はちじはん -> 8時半)
        tryParseCompoundTime(hira)?.let { results.add(it) }

        // 4. Optional Prefix + Number + Counter/Unit (e.g. だいいちもん -> 第1問, だいじゅうにわ -> 第12話, れいわはちねん -> 令和8年, せんえん -> 1000円)
        var matchedPrefix = false
        for (prefix in PREFIXES) {
            if (hira.startsWith(prefix.reading) && hira.length > prefix.reading.length + 1) {
                val rest = hira.substring(prefix.reading.length)
                // Special: れいわがんねん -> 令和元年
                if (prefix.eraOnly && rest == "がんねん") {
                    results.add("${prefix.surface}元年")
                    matchedPrefix = true
                    continue
                }
                // Check special day/counter after prefix (e.g. だいみっか -> 第3日, ぜんみっかかん -> 全3日間)
                SPECIAL_FULL_NUMBERS[rest]?.forEach { sp ->
                    if (!prefix.timeOnly && !prefix.eraOnly) {
                        results.add("${prefix.surface}$sp")
                        matchedPrefix = true
                    }
                }
                val sub = parseNumberWithCounter(rest, prefix)
                if (sub.isNotEmpty()) {
                    results.addAll(sub)
                    matchedPrefix = true
                }
                // Also support Prefix + bare number for ベスト/トップ (べすとてん -> ベスト10, とっぷすりー handled by EN; べすとご -> ベスト5)
                if (!prefix.requireOrdinalCounter && !prefix.timeOnly && !prefix.eraOnly &&
                    (prefix.reading == "べすと" || prefix.reading == "とっぷ")
                ) {
                    val num = parseJapaneseNumber(rest)
                    if (num != null && num in 1L..100L) {
                        results.add("${prefix.surface}$num")
                        matchedPrefix = true
                    }
                }
                if (matchedPrefix) break
            }
        }

        // 5. Bare Number + Counter/Unit without prefix (e.g. せんえん -> 1000円, ごじゅうぱーせんと -> 50%, にひゃくぐらむ -> 200g, いっかいめ -> 1回目)
        if (!matchedPrefix) {
            results.addAll(parseNumberWithCounter(hira, prefix = null))
        }

        // 6. Decimal number (e.g. さんてんいちよん -> 3.14, にーてんご -> 2.5)
        tryParseDecimal(hira)?.let { results.add(it) }

        return results.toList()
    }

    private fun parseNumberWithCounter(rest: String, prefix: PrefixSpec?): List<String> {
        val out = LinkedHashSet<String>(4)
        for (counter in COUNTERS) {
            if (!rest.endsWith(counter.reading)) continue
            val numPart = rest.substring(0, rest.length - counter.reading.length)
            if (numPart.isEmpty()) continue
            if (prefix != null) {
                if (prefix.timeOnly && !counter.timeCounter) continue
                if (prefix.eraOnly && !counter.eraCounter) continue
                if (prefix.requireOrdinalCounter && !counter.ordinalFriendly) continue
            }
            // Guard against ultra-short ambiguous 1-char number + 1-char counter without prefix (e.g. にわ, しわ, ごい, きこ, しじ, よき)
            if (prefix == null && numPart.length == 1 && counter.reading.length == 1) {
                continue
            }
            // Guard against single-syllable "し" or "く" or "よ" or "ご" with non-standard counters without prefix
            if (prefix == null && (numPart == "し" || numPart == "く" || numPart == "よ") &&
                counter.reading !in setOf("がつ", "じ", "じはん", "ねん", "かい", "かいめ", "ばん", "ばんめ", "さい", "にち", "ふん", "ぷん", "びょう", "にん", "えん", "もん", "わ", "ぱーせんと")
            ) {
                continue
            }

            val num = parseJapaneseNumber(numPart) ?: continue
            // Sanity range bounds
            if (counter.reading == "がつ" && num !in 1L..12L) continue
            if (counter.reading == "にち" && num !in 1L..31L) continue
            if (counter.reading == "じ" && prefix?.timeOnly == true && num !in 0L..12L) continue
            if (counter.reading == "じはん" && num !in 0L..24L) continue
            if (prefix?.eraOnly == true && num !in 1L..99L) continue

            val prefixStr = prefix?.surface.orEmpty()
            val orderedSurfaces = resolveSurfacesForContext(counter, prefix, numPart)
            for (surface in orderedSurfaces) {
                out.add("$prefixStr$num$surface")
                if (counter.commaFormat && num >= 1000L) {
                    val formatted = NumberFormat.getIntegerInstance(Locale.US).format(num)
                    out.add("$prefixStr$formatted$surface")
                }
            }
            // Stop after the longest matching counter so e.g. "もんめ" doesn't also try "め"
            if (out.isNotEmpty()) break
        }
        return out.toList()
    }

    private fun resolveSurfacesForContext(
        counter: CounterSpec,
        prefix: PrefixSpec?,
        numPart: String
    ): List<String> {
        if (counter.reading == "しゃ" && prefix?.reading == "だい") {
            return listOf("者", "社")
        }
        if (counter.reading == "じ" && prefix?.reading == "だい") {
            return listOf("次", "時")
        }
        if (counter.reading == "かい" && prefix?.reading == "だい") {
            return listOf("回")
        }
        if (counter.reading == "しょう" && prefix?.reading == "だい") {
            return listOf("章")
        }
        if (counter.reading == "だい" && prefix?.reading == "だい") {
            return listOf("代")
        }
        // "さんがい" -> 3階 first; "さんかい" -> 3回, 3階
        if (counter.reading == "がい" && numPart == "さん") {
            return listOf("階", "回")
        }
        return counter.surfaces
    }

    private fun tryParseMonthDay(hira: String): String? {
        val gatsuIdx = hira.indexOf("がつ")
        if (gatsuIdx <= 0 || gatsuIdx + 2 >= hira.length) return null
        val monthPart = hira.substring(0, gatsuIdx)
        val dayPart = hira.substring(gatsuIdx + 2)
        val month = parseJapaneseNumber(monthPart) ?: return null
        if (month !in 1L..12L) return null

        val day: Long? = SPECIAL_DAY_NUMBER[dayPart]?.toLong() ?: run {
            if (dayPart.endsWith("にち") && dayPart.length > 2) {
                parseJapaneseNumber(dayPart.removeSuffix("にち"))
            } else {
                null
            }
        }
        if (day == null || day !in 1L..31L) return null
        return "${month}月${day}日"
    }

    private fun tryParseCompoundTime(hira: String): String? {
        var prefixStr = ""
        var rest = hira
        when {
            rest.startsWith("ごぜん") -> { prefixStr = "午前"; rest = rest.removePrefix("ごぜん") }
            rest.startsWith("ごご") -> { prefixStr = "午後"; rest = rest.removePrefix("ごご") }
        }
        val maxHour = if (prefixStr.isNotEmpty()) 12L else 24L
        var searchFrom = 1
        while (searchFrom < rest.length - 1) {
            val jiIdx = rest.indexOf('じ', startIndex = searchFrom)
            if (jiIdx <= 0 || jiIdx + 1 >= rest.length) break
            searchFrom = jiIdx + 1
            val hourPart = rest.substring(0, jiIdx)
            val minPart = rest.substring(jiIdx + 1)
            val hour = parseJapaneseNumber(hourPart) ?: continue
            if (hour !in 0L..maxHour) continue

            if (minPart == "はん") {
                return "${prefixStr}${hour}時半"
            }
            val minNumPart = when {
                minPart.endsWith("ふん") && minPart.length > 2 -> minPart.removeSuffix("ふん")
                minPart.endsWith("ぷん") && minPart.length > 2 -> minPart.removeSuffix("ぷん")
                else -> continue
            }
            val min = parseJapaneseNumber(minNumPart) ?: continue
            if (min !in 1L..59L) continue
            return "${prefixStr}${hour}時${min}分"
        }
        return null
    }

    private fun tryParseDecimal(hira: String): String? {
        val tenIdx = hira.indexOf("てん")
        if (tenIdx <= 0 || tenIdx + 2 >= hira.length) return null
        val intPart = hira.substring(0, tenIdx)
        val fracPart = hira.substring(tenIdx + 2)
        val intVal = parseJapaneseNumber(intPart) ?: return null
        if (intVal > 9999L) return null
        // Parse fractional digits sequentially (いちよん -> 14, ご -> 5)
        val fracSb = StringBuilder()
        var pos = 0
        while (pos < fracPart.length) {
            val d = matchDigit(fracPart, pos) ?: return null
            fracSb.append(d.first)
            pos += d.second
            if (fracSb.length > 6) return null
        }
        if (fracSb.isEmpty()) return null
        return "$intVal.$fracSb"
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
     * Injects high-confidence Japanese numeral/counter candidates into [baseCandidates].
     * Promotes strong prefixed/compound expressions (like 第1問, 午後3時半, 令和8年) near the top
     * when Mozc has not already placed them first.
     */
    fun injectNumberCandidates(
        preedit: String,
        baseCandidates: List<CandidateItem>,
        maxInjected: Int = 3
    ): List<CandidateItem> {
        val generated = generateNumberCandidates(preedit)
        if (generated.isEmpty()) return baseCandidates

        val existing = baseCandidates.mapTo(HashSet(baseCandidates.size)) { it.value }
        val toAdd = generated
            .filter { it !in existing }
            .take(maxInjected)
            .mapIndexed { idx, value ->
                CandidateItem(
                    id = -26000 - idx,
                    value = value,
                    reading = preedit,
                    annotation = ANNOTATION_NUM,
                    isSynthetic = true
                )
            }
        if (toAdd.isEmpty()) return baseCandidates

        // If the primary Mozc candidate already contains a digit, place right behind it (slot 2);
        // if Mozc failed to produce any digit for a clear prefixed/compound number (e.g. 第1問, 午後3時半),
        // promote to slot 1 (or slot 2 behind #1) so it's immediately selectable.
        val topHasDigit = baseCandidates.firstOrNull()?.value?.any { it in '0'..'9' } == true
        val topIsExactNumber = baseCandidates.firstOrNull()?.value in generated
        val insertPos = when {
            baseCandidates.isEmpty() -> 0
            topIsExactNumber || topHasDigit -> minOf(1, baseCandidates.size)
            else -> minOf(1, baseCandidates.size)
        }

        val merged = ArrayList<CandidateItem>(baseCandidates.size + toAdd.size)
        merged.addAll(baseCandidates.subList(0, insertPos))
        merged.addAll(toAdd)
        merged.addAll(baseCandidates.subList(insertPos, baseCandidates.size))
        return merged
    }
}
