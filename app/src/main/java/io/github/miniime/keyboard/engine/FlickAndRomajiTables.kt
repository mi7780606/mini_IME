package io.github.miniime.keyboard.engine

enum class KanaVoicingModifier {
    NONE,
    DAKUTEN,
    HANDAKUTEN,
    SMALL_KANA
}

data class KanaModifierFilter(
    val allowSmallVowelRow: Boolean = true,
    val allowVuDakuten: Boolean = true,
    val allowSmallTsu: Boolean = true,
    val allowSmallYaRow: Boolean = true,
    val allowSmallWa: Boolean = true
) {
    companion object {
        val ALL = KanaModifierFilter()
    }
}

/**
 * 12-key Japanese flick/toggle mappings, dakuten/handakuten/small-kana modifiers,
 * and complete Romaji-to-Hiragana conversion tables.
 */
object FlickAndRomajiTables {

    data class FlickGroup(
        val center: String,
        val left: String,
        val up: String,
        val right: String,
        val down: String,
        val mozcKeyCode: Char,
        val mozcLeftKeyCode: Char? = null,
        val mozcUpKeyCode: Char? = null,
        val mozcRightKeyCode: Char? = null,
        val mozcDownKeyCode: Char? = null
    ) {
        fun charFor(direction: FlickDirection): String = when (direction) {
            FlickDirection.CENTER -> center
            FlickDirection.LEFT -> left
            FlickDirection.UP -> up
            FlickDirection.RIGHT -> right
            FlickDirection.DOWN -> down
        }

        /**
         * Official Mozc 12-key ASCII keycode matching google/mozc flick-hiragana.tsv
         * and toggle_flick-hiragana.tsv so dakuten/handakuten/small-kana (*) works
         * natively on EVERY flick direction without ever emitting a literal '*'.
         */
        fun mozcKeyCodeFor(direction: FlickDirection): Char? = when (direction) {
            FlickDirection.CENTER -> mozcKeyCode
            FlickDirection.LEFT -> mozcLeftKeyCode
            FlickDirection.UP -> mozcUpKeyCode
            FlickDirection.RIGHT -> mozcRightKeyCode
            FlickDirection.DOWN -> mozcDownKeyCode
        }

        val toggleCycle: List<String> = listOf(center, left, up, right, down).filter { it.isNotEmpty() }
    }

    val twelveKeyGroups: List<FlickGroup> = listOf(
        FlickGroup("あ", "い", "う", "え", "お", '1', '_', ';', ':', '@'),
        FlickGroup("か", "き", "く", "け", "こ", '2', 'a', 'b', 'c', '|'),
        FlickGroup("さ", "し", "す", "せ", "そ", '3', 'd', 'e', 'f', '~'),
        FlickGroup("た", "ち", "つ", "て", "と", '4', 'g', 'h', 'i', '$'),
        FlickGroup("な", "に", "ぬ", "ね", "の", '5', 'j', 'k', 'l', '%'),
        FlickGroup("は", "ひ", "ふ", "へ", "ほ", '6', 'm', 'n', 'o', '&'),
        FlickGroup("ま", "み", "む", "め", "も", '7', 'p', 'q', 'r', 's'),
        // Left/Right on や row are 「 and 」 (not Mozc's ( and )), so pass null to use keyString
        FlickGroup("や", "「", "ゆ", "」", "よ", '8', null, 'u', null, '^'),
        FlickGroup("ら", "り", "る", "れ", "ろ", '9', 'w', 'x', 'y', 'z'),
        FlickGroup("わ", "を", "ん", "ー", "〜", '0', '+', '/', '-', '<'),
        FlickGroup("、", "。", "？", "！", "…", '#', ',', '?', '!', '>')
    )

    private val modifierCycleMap: Map<Char, Char> = mapOf(
        // Vowels / small vowels / vu
        'あ' to 'ぁ', 'ぁ' to 'あ',
        'い' to 'ぃ', 'ぃ' to 'い',
        'う' to 'ぅ', 'ぅ' to 'ゔ', 'ゔ' to 'う',
        'え' to 'ぇ', 'ぇ' to 'え',
        'お' to 'ぉ', 'ぉ' to 'お',
        // Ka row
        'か' to 'が', 'が' to 'か',
        'き' to 'ぎ', 'ぎ' to 'き',
        'く' to 'ぐ', 'ぐ' to 'く',
        'け' to 'げ', 'げ' to 'け',
        'こ' to 'ご', 'ご' to 'こ',
        // Sa row
        'さ' to 'ざ', 'ざ' to 'さ',
        'し' to 'じ', 'じ' to 'し',
        'す' to 'ず', 'ず' to 'す',
        'せ' to 'ぜ', 'ぜ' to 'せ',
        'そ' to 'ぞ', 'ぞ' to 'そ',
        // Ta row
        'た' to 'だ', 'だ' to 'た',
        'ち' to 'ぢ', 'ぢ' to 'ち',
        'つ' to 'っ', 'っ' to 'づ', 'づ' to 'つ',
        'て' to 'で', 'で' to 'て',
        'と' to 'ど', 'ど' to 'と',
        // Ha row (dakuten + handakuten)
        'は' to 'ば', 'ば' to 'ぱ', 'ぱ' to 'は',
        'ひ' to 'び', 'び' to 'ぴ', 'ぴ' to 'ひ',
        'ふ' to 'ぶ', 'ぶ' to 'ぷ', 'ぷ' to 'ふ',
        'へ' to 'べ', 'べ' to 'ぺ', 'ぺ' to 'へ',
        'ほ' to 'ぼ', 'ぼ' to 'ぽ', 'ぽ' to 'ほ',
        // Ya row / Wa
        'や' to 'ゃ', 'ゃ' to 'や',
        'ゆ' to 'ゅ', 'ゅ' to 'ゆ',
        'よ' to 'ょ', 'ょ' to 'よ',
        'わ' to 'ゎ', 'ゎ' to 'わ'
    )

    fun toggleKanaModifier(ch: Char): Char? = modifierCycleMap[ch]

    private val dakutenMap: Map<Char, Char> = mapOf(
        'う' to 'ゔ',
        'か' to 'が', 'き' to 'ぎ', 'く' to 'ぐ', 'け' to 'げ', 'こ' to 'ご',
        'さ' to 'ざ', 'し' to 'じ', 'す' to 'ず', 'せ' to 'ぜ', 'そ' to 'ぞ',
        'た' to 'だ', 'ち' to 'ぢ', 'つ' to 'づ', 'て' to 'で', 'と' to 'ど',
        'は' to 'ば', 'ひ' to 'び', 'ふ' to 'ぶ', 'へ' to 'べ', 'ほ' to 'ぼ'
    )

    private val handakutenMap: Map<Char, Char> = mapOf(
        'は' to 'ぱ', 'ひ' to 'ぴ', 'ふ' to 'ぷ', 'へ' to 'ぺ', 'ほ' to 'ぽ'
    )

    private val smallKanaMap: Map<Char, Char> = mapOf(
        'あ' to 'ぁ', 'い' to 'ぃ', 'う' to 'ぅ', 'え' to 'ぇ', 'お' to 'ぉ',
        'つ' to 'っ',
        'や' to 'ゃ', 'ゆ' to 'ゅ', 'よ' to 'ょ',
        'わ' to 'ゎ'
    )

    fun toDakuten(ch: String, filter: KanaModifierFilter = KanaModifierFilter.ALL): String? {
        if (ch.length != 1) return null
        if (ch[0] == 'う' && !filter.allowVuDakuten) return null
        return dakutenMap[ch[0]]?.toString()
    }

    fun toHandakuten(ch: String): String? {
        if (ch.length != 1) return null
        return handakutenMap[ch[0]]?.toString()
    }

    fun toSmallKana(ch: String, filter: KanaModifierFilter = KanaModifierFilter.ALL): String? {
        if (ch.length != 1) return null
        val c = ch[0]
        val allowed = when (c) {
            'あ', 'い', 'う', 'え', 'お' -> filter.allowSmallVowelRow
            'つ' -> filter.allowSmallTsu
            'や', 'ゆ', 'よ' -> filter.allowSmallYaRow
            'わ' -> filter.allowSmallWa
            else -> false
        }
        if (!allowed) return null
        return smallKanaMap[c]?.toString()
    }

    fun hasDakuten(ch: String, filter: KanaModifierFilter = KanaModifierFilter.ALL): Boolean =
        toDakuten(ch, filter) != null

    fun hasHandakuten(ch: String): Boolean = ch.length == 1 && ch[0] in handakutenMap

    fun hasSmallKana(ch: String, filter: KanaModifierFilter = KanaModifierFilter.ALL): Boolean =
        toSmallKana(ch, filter) != null

    /**
     * Returns true if [ch] supports any 1st-stage modifier (dakuten or small-kana) under [filter].
     */
    fun hasPrimaryKanaModifier(ch: String, filter: KanaModifierFilter = KanaModifierFilter.ALL): Boolean =
        hasDakuten(ch, filter) || hasSmallKana(ch, filter)

    /**
     * Returns true if [ch] supports a distinct 2nd-stage modifier under [filter]:
     * - は行: 濁音 (Stage 1) -> 半濁音 (Stage 2)
     * - う・つ: 濁音 (Stage 1) -> 小文字 (Stage 2), when both dakuten and small-kana are enabled
     */
    fun hasSecondaryKanaModifier(ch: String, filter: KanaModifierFilter = KanaModifierFilter.ALL): Boolean =
        hasHandakuten(ch) || (hasDakuten(ch, filter) && hasSmallKana(ch, filter))

    /**
     * Applies [modifier] to a single base 12-key hiragana character respecting [filter]:
     * - [KanaVoicingModifier.DAKUTEN] (Stage 1): dakuten first, otherwise small-kana (ぁぃぇぉゃゅょゎ).
     * - [KanaVoicingModifier.HANDAKUTEN] (Stage 2): handakuten (ぱ行), or small-kana on overlapping
     *   dakuten+small-kana chars (う→ゔ→ぅ, つ→づ→っ), falling back to Stage 1 for single-stage chars.
     */
    fun applyVoicing(
        baseChar: String,
        modifier: KanaVoicingModifier,
        filter: KanaModifierFilter = KanaModifierFilter.ALL
    ): String = when (modifier) {
        KanaVoicingModifier.NONE -> baseChar
        KanaVoicingModifier.DAKUTEN -> toDakuten(baseChar, filter) ?: toSmallKana(baseChar, filter) ?: baseChar
        KanaVoicingModifier.HANDAKUTEN -> toHandakuten(baseChar) ?: toSmallKana(baseChar, filter) ?: toDakuten(baseChar, filter) ?: baseChar
        KanaVoicingModifier.SMALL_KANA -> toSmallKana(baseChar, filter) ?: baseChar
    }

    /**
     * Returns `(defaultChar, alternativeChar)` when [baseChar] has TWO enabled modified forms
     * under [filter] (は行 -> ば/ぱ, つ -> っ/づ, う -> ぅ/ゔ) for unified AI auto-judgment mode,
     * or `null` when only 0 or 1 modified form exists.
     */
    fun unifiedAmbiguousPair(
        baseChar: String,
        filter: KanaModifierFilter = KanaModifierFilter.ALL
    ): Pair<Char, Char>? {
        val d = toDakuten(baseChar, filter)?.firstOrNull()
        val h = toHandakuten(baseChar)?.firstOrNull()
        val s = toSmallKana(baseChar, filter)?.firstOrNull()
        return when {
            d != null && h != null -> d to h         // は行: ば / ぱ
            d != null && s != null -> s to d         // つ: っ / づ (っ is ~98% default), う: ぅ / ゔ
            else -> null
        }
    }

    /**
     * Default initial character emitted into the preedit in unified AI auto-judgment mode.
     */
    fun unifiedDefaultChar(
        baseChar: String,
        filter: KanaModifierFilter = KanaModifierFilter.ALL
    ): String {
        val pair = unifiedAmbiguousPair(baseChar, filter)
        if (pair != null) return pair.first.toString()
        return applyVoicing(baseChar, KanaVoicingModifier.DAKUTEN, filter)
    }

    /**
     * Compact preview label shown on the key/pill in unified AI auto-judgment mode
     * (e.g. `"ば/ぱ"`, `"っ/づ"`, `"ぅ/ゔ"` for ambiguous chars, or `"が"`, `"ゃ"` when unambiguous).
     */
    fun unifiedPreviewLabel(
        baseChar: String,
        filter: KanaModifierFilter = KanaModifierFilter.ALL
    ): String {
        val pair = unifiedAmbiguousPair(baseChar, filter)
        return if (pair != null) {
            "${pair.first}/${pair.second}"
        } else {
            applyVoicing(baseChar, KanaVoicingModifier.DAKUTEN, filter)
        }
    }

    fun hiraganaToKatakana(input: String): String = buildString(input.length) {
        for (c in input) {
            if (c in '\u3041'..'\u3096') {
                append((c.code + 0x60).toChar())
            } else {
                append(c)
            }
        }
    }

    private val halfWidthKatakanaMap: Map<Char, String> = mapOf(
        'ア' to "ｱ", 'イ' to "ｲ", 'ウ' to "ｳ", 'エ' to "ｴ", 'オ' to "ｵ",
        'カ' to "ｶ", 'キ' to "ｷ", 'ク' to "ｸ", 'ケ' to "ｹ", 'コ' to "ｺ",
        'サ' to "ｻ", 'シ' to "ｼ", 'ス' to "ｽ", 'セ' to "ｾ", 'ソ' to "ｿ",
        'タ' to "ﾀ", 'チ' to "ﾁ", 'ツ' to "ﾂ", 'テ' to "ﾃ", 'ト' to "ﾄ",
        'ナ' to "ﾅ", 'ニ' to "ﾆ", 'ヌ' to "ﾇ", 'ネ' to "ﾈ", 'ノ' to "ﾉ",
        'ハ' to "ﾊ", 'ヒ' to "ﾋ", 'フ' to "ﾌ", 'ヘ' to "ﾍ", 'ホ' to "ﾎ",
        'マ' to "ﾏ", 'ミ' to "ﾐ", 'ム' to "ﾑ", 'メ' to "ﾒ", 'モ' to "ﾓ",
        'ヤ' to "ﾔ", 'ユ' to "ﾕ", 'ヨ' to "ﾖ",
        'ラ' to "ﾗ", 'リ' to "ﾘ", 'ル' to "ﾙ", 'レ' to "ﾚ", 'ロ' to "ﾛ",
        'ワ' to "ﾜ", 'ヲ' to "ｦ", 'ン' to "ﾝ",
        'ァ' to "ｧ", 'ィ' to "ｨ", 'ゥ' to "ｩ", 'ェ' to "ｪ", 'ォ' to "ｫ",
        'ッ' to "ｯ", 'ャ' to "ｬ", 'ュ' to "ｭ", 'ョ' to "ｮ", 'ー' to "ｰ",
        'ガ' to "ｶﾞ", 'ギ' to "ｷﾞ", 'グ' to "ｸﾞ", 'ゲ' to "ｹﾞ", 'ゴ' to "ｺﾞ",
        'ザ' to "ｻﾞ", 'ジ' to "ｼﾞ", 'ズ' to "ｽﾞ", 'ゼ' to "ｾﾞ", 'ゾ' to "ｿﾞ",
        'ダ' to "ﾀﾞ", 'ヂ' to "ﾁﾞ", 'ヅ' to "ﾂﾞ", 'デ' to "ﾃﾞ", 'ド' to "ﾄﾞ",
        'バ' to "ﾊﾞ", 'ビ' to "ﾋﾞ", 'ブ' to "ﾌﾞ", 'ベ' to "ﾍﾞ", 'ボ' to "ﾎﾞ",
        'パ' to "ﾊﾟ", 'ピ' to "ﾋﾟ", 'プ' to "ﾌﾟ", 'ペ' to "ﾍﾟ", 'ポ' to "ﾎﾟ",
        'ヴ' to "ｳﾞ", '。' to "｡", '、' to "､", '「' to "｢", '」' to "｣", '・' to "･"
    )

    fun hiraganaToHalfWidthKatakana(input: String): String {
        val katakana = hiraganaToKatakana(input)
        return buildString(katakana.length) {
            for (c in katakana) {
                append(halfWidthKatakanaMap[c] ?: c.toString())
            }
        }
    }

    val romajiTable: Map<String, String> = mapOf(
        // Vowels
        "a" to "あ", "i" to "い", "u" to "う", "e" to "え", "o" to "お",
        // K
        "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
        "kya" to "きゃ", "kyi" to "きぃ", "kyu" to "きゅ", "kye" to "きぇ", "kyo" to "きょ",
        // G
        "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
        "gya" to "ぎゃ", "gyi" to "ぎぃ", "gyu" to "ぎゅ", "gye" to "ぎぇ", "gyo" to "ぎょ",
        // S
        "sa" to "さ", "si" to "し", "shi" to "し", "su" to "す", "se" to "せ", "so" to "そ",
        "sha" to "しゃ", "shu" to "しゅ", "she" to "しぇ", "sho" to "しょ",
        "sya" to "しゃ", "syi" to "しぃ", "syu" to "しゅ", "sye" to "しぇ", "syo" to "しょ",
        // Z / J
        "za" to "ざ", "zi" to "じ", "ji" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
        "ja" to "じゃ", "ju" to "じゅ", "je" to "じぇ", "jo" to "じょ",
        "jya" to "じゃ", "jyi" to "じぃ", "jyu" to "じゅ", "jye" to "じぇ", "jyo" to "じょ",
        "zya" to "じゃ", "zyi" to "じぃ", "zyu" to "じゅ", "zye" to "じぇ", "zyo" to "じょ",
        // T / C
        "ta" to "た", "ti" to "ち", "chi" to "ち", "tu" to "つ", "tsu" to "つ", "te" to "て", "to" to "と",
        "cha" to "ちゃ", "chu" to "ちゅ", "che" to "ちぇ", "cho" to "ちょ",
        "tya" to "ちゃ", "tyi" to "ちぃ", "tyu" to "ちゅ", "tye" to "ちぇ", "tyo" to "ちょ",
        "cya" to "ちゃ", "cyi" to "ちぃ", "cyu" to "ちゅ", "cye" to "ちぇ", "cyo" to "ちょ",
        "thi" to "てぃ", "thu" to "てゅ", "twu" to "とぅ",
        // D
        "da" to "だ", "di" to "ぢ", "du" to "づ", "de" to "で", "do" to "ど",
        "dya" to "ぢゃ", "dyi" to "ぢぃ", "dyu" to "ぢゅ", "dye" to "ぢぇ", "dyo" to "ぢょ",
        "dhi" to "でぃ", "dhu" to "でゅ", "dwu" to "どぅ",
        // N
        "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の",
        "nya" to "にゃ", "nyi" to "にぃ", "nyu" to "にゅ", "nye" to "にぇ", "nyo" to "にょ",
        "nn" to "ん", "n'" to "ん", "xn" to "ん",
        // H / F
        "ha" to "は", "hi" to "ひ", "hu" to "ふ", "fu" to "ふ", "he" to "へ", "ho" to "ほ",
        "hya" to "ひゃ", "hyi" to "ひぃ", "hyu" to "ひゅ", "hye" to "ひぇ", "hyo" to "ひょ",
        "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ", "fyu" to "ふゅ",
        // B
        "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
        "bya" to "びゃ", "byi" to "びぃ", "byu" to "びゅ", "bye" to "びぇ", "byo" to "びょ",
        // P
        "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
        "pya" to "ぴゃ", "pyi" to "ぴぃ", "pyu" to "ぴゅ", "pye" to "ぴぇ", "pyo" to "ぴょ",
        // M
        "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
        "mya" to "みゃ", "myi" to "みぃ", "myu" to "みゅ", "mye" to "みぇ", "myo" to "みょ",
        // Y
        "ya" to "や", "yu" to "ゆ", "yo" to "よ",
        // R
        "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
        "rya" to "りゃ", "ryi" to "りぃ", "ryu" to "りゅ", "rye" to "りぇ", "ryo" to "りょ",
        // W / V
        "wa" to "わ", "wi" to "うぃ", "we" to "うぇ", "wo" to "を",
        "va" to "ゔぁ", "vi" to "ゔぃ", "vu" to "ゔ", "ve" to "ゔぇ", "vo" to "ゔぉ",
        // Small kana
        "xa" to "ぁ", "xi" to "ぃ", "xu" to "ぅ", "xe" to "ぇ", "xo" to "ぉ",
        "la" to "ぁ", "li" to "ぃ", "lu" to "ぅ", "le" to "ぇ", "lo" to "ぉ",
        "xtu" to "っ", "xtsu" to "っ", "ltu" to "っ", "ltsu" to "っ",
        "xya" to "ゃ", "xyu" to "ゅ", "xyo" to "ょ",
        "lya" to "ゃ", "lyu" to "ゅ", "lyo" to "ょ",
        "xwa" to "ゎ", "lwa" to "ゎ",
        // Punctuation
        "-" to "ー", "," to "、", "." to "。", "[" to "「", "]" to "」", "/" to "・"
    )

    val romajiPrefixes: Set<String> = buildSet {
        for (key in romajiTable.keys) {
            for (i in 1 until key.length) {
                add(key.substring(0, i))
            }
        }
    }

    /**
     * Converts raw romaji sequence into (committedKana, pendingAsciiBuffer).
     */
    fun convertRomajiBuffer(raw: String): Pair<String, String> {
        val out = StringBuilder()
        var buf = ""
        val lower = raw.lowercase()
        for (ch in lower) {
            // Double consonant sokuon (e.g., kk -> っk, tt -> っt), except nn
            if (buf.length == 1 && buf[0] == ch && ch in 'a'..'z' && ch !in "aeiouyn") {
                out.append('っ')
                buf = ch.toString()
                continue
            }
            // Single 'n' followed by non-vowel / non-y / non-n becomes ん
            if (buf == "n" && ch !in "aeiouyn'") {
                out.append('ん')
                buf = ""
            }

            val candidate = buf + ch
            val exact = romajiTable[candidate]
            if (exact != null) {
                out.append(exact)
                buf = ""
            } else if (candidate in romajiPrefixes) {
                buf = candidate
            } else {
                // Flush pending buffer and try ch fresh
                if (buf == "n") {
                    out.append('ん')
                } else if (buf.isNotEmpty()) {
                    out.append(buf)
                }
                val single = romajiTable[ch.toString()]
                if (single != null) {
                    out.append(single)
                    buf = ""
                } else if (ch.toString() in romajiPrefixes) {
                    buf = ch.toString()
                } else {
                    out.append(ch)
                    buf = ""
                }
            }
        }
        return out.toString() to buf
    }
}
