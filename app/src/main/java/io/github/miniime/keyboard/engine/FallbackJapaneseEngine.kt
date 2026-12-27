package io.github.miniime.keyboard.engine

/**
 * Lightweight offline Japanese conversion fallback used automatically whenever
 * native libmozc.so / mozc.data have not yet been bundled into the APK.
 * Supports 12-key flick & toggle-tap, Romaji-to-Hiragana, dakuten/small-kana cycling,
 * built-in core dictionary, user dictionary entries, and frequency learning.
 */
class FallbackJapaneseEngine(
    private val reason: String? = null
) : JapaneseConversionEngine {

    private val lock = Any()

    private var mode: KeyboardInputMode = KeyboardInputMode.JA_12KEY
    private var flickOnly: Boolean = false
    private var incognito: Boolean = false
    private var learningEnabled: Boolean = true

    private val committedKana = StringBuilder()
    private var romajiPending = StringBuilder()
    private var kanaCursor: Int = 0
    private var lastToggleGroupIndex: Int = -1
    private var lastToggleCycleIndex: Int = 0
    private var lastToggleTimeMs: Long = 0L

    private var lastUndoState: Pair<String, String>? = null
    private var currentCandidates: List<CandidateItem> = emptyList()

    private val userDictMap = mutableMapOf<String, MutableList<String>>()
    private val suppressedUserDict = mutableMapOf<String, MutableSet<String>>()
    private val learnedFrequency = mutableMapOf<String, Int>()

    override val status: EngineStatus
        get() = EngineStatus(
            isNativeMozcActive = false,
            dataVersion = "fallback-builtin",
            fallbackReason = reason ?: "libmozc.so 未配置のため内蔵フォールバックエンジンで稼働中"
        )

    override fun initialize(): Boolean = true

    override fun configureMode(
        mode: KeyboardInputMode,
        flickOnly: Boolean,
        incognito: Boolean,
        learningEnabled: Boolean,
        spatialTypoCorrectionEnabled: Boolean
    ) = synchronized(lock) {
        this.mode = mode
        this.flickOnly = flickOnly
        this.incognito = incognito
        this.learningEnabled = learningEnabled
    }

    override fun inputText(
        text: String,
        isToggleTap: Boolean,
        keyCodeHint: Int?,
        precedingText: String,
        probableKeys: List<ProbableKey>
    ): EngineResult = synchronized(lock) {
        val now = System.currentTimeMillis()
        kanaCursor = kanaCursor.coerceIn(0, committedKana.length)
        if (mode == KeyboardInputMode.JA_QWERTY) {
            // Preserve shifted uppercase ASCII letters verbatim (matching native Mozc JA_QWERTY)
            if (text.length == 1 && text[0] in 'A'..'Z') {
                if (romajiPending.isNotEmpty()) {
                    val flushed = if (romajiPending.toString() == "n") "ん" else romajiPending.toString()
                    committedKana.insert(kanaCursor, flushed)
                    kanaCursor += flushed.length
                    romajiPending.clear()
                }
                committedKana.insert(kanaCursor, text)
                kanaCursor += text.length
                lastToggleGroupIndex = -1
            } else {
                romajiPending.append(text)
                val (converted, pending) = FlickAndRomajiTables.convertRomajiBuffer(romajiPending.toString())
                if (converted.isNotEmpty()) {
                    committedKana.insert(kanaCursor, converted)
                    kanaCursor += converted.length
                }
                romajiPending = StringBuilder(pending)
                lastToggleGroupIndex = -1
            }
        } else {
            // 12-key flick or toggle
            if (!flickOnly && isToggleTap && keyCodeHint != null) {
                val groupIdx = FlickAndRomajiTables.twelveKeyGroups.indexOfFirst { it.mozcKeyCode.code == keyCodeHint }
                if (groupIdx >= 0) {
                    val group = FlickAndRomajiTables.twelveKeyGroups[groupIdx]
                    if (groupIdx == lastToggleGroupIndex &&
                        now - lastToggleTimeMs < 950L &&
                        kanaCursor > 0
                    ) {
                        lastToggleCycleIndex = (lastToggleCycleIndex + 1) % group.toggleCycle.size
                        committedKana.setCharAt(kanaCursor - 1, group.toggleCycle[lastToggleCycleIndex][0])
                    } else {
                        lastToggleGroupIndex = groupIdx
                        lastToggleCycleIndex = 0
                        committedKana.insert(kanaCursor, group.center)
                        kanaCursor += group.center.length
                    }
                    lastToggleTimeMs = now
                } else {
                    committedKana.insert(kanaCursor, text)
                    kanaCursor += text.length
                    lastToggleGroupIndex = -1
                }
            } else {
                committedKana.insert(kanaCursor, text)
                kanaCursor += text.length
                lastToggleGroupIndex = -1
            }
        }
        buildStateResult(consumed = true)
    }

    override fun toggleKanaModifier(): EngineResult = synchronized(lock) {
        val pos = kanaCursor.coerceIn(0, committedKana.length)
        if (pos <= 0) return@synchronized EngineResult(consumed = false)
        val targetChar = committedKana[pos - 1]
        val cycled = FlickAndRomajiTables.toggleKanaModifier(targetChar) ?: return@synchronized EngineResult(consumed = true)
        committedKana.setCharAt(pos - 1, cycled)
        lastToggleGroupIndex = -1
        buildStateResult(consumed = true)
    }

    override fun backspace(): EngineResult = synchronized(lock) {
        if (romajiPending.isNotEmpty()) {
            romajiPending.deleteCharAt(romajiPending.length - 1)
            return@synchronized buildStateResult(consumed = true)
        }
        val pos = kanaCursor.coerceIn(0, committedKana.length)
        if (pos > 0) {
            committedKana.deleteCharAt(pos - 1)
            kanaCursor = pos - 1
            lastToggleGroupIndex = -1
            return@synchronized buildStateResult(consumed = true)
        }
        EngineResult(consumed = false)
    }

    override fun commitCandidate(candidateId: Int): EngineResult = synchronized(lock) {
        val chosen = currentCandidates.firstOrNull { it.id == candidateId }
            ?: return@synchronized commitRaw()
        val rawReading = currentPreedit()
        val normalizedReading = normalizeReading(rawReading)
        if (!incognito && learningEnabled && normalizedReading.isNotEmpty()) {
            val key = "$normalizedReading\t${chosen.value}"
            learnedFrequency[key] = (learnedFrequency[key] ?: 0) + 1
        }
        lastUndoState = normalizedReading to chosen.value
        committedKana.clear()
        romajiPending.clear()
        kanaCursor = 0
        lastToggleGroupIndex = -1
        currentCandidates = emptyList()
        EngineResult(
            preedit = "",
            cursor = 0,
            committedText = chosen.value,
            candidates = emptyList(),
            consumed = true
        )
    }

    override fun commitRaw(): EngineResult = synchronized(lock) {
        val raw = flushPendingRomaji()
        if (raw.isEmpty()) return@synchronized EngineResult(consumed = false)
        lastUndoState = raw to raw
        committedKana.clear()
        romajiPending.clear()
        kanaCursor = 0
        lastToggleGroupIndex = -1
        currentCandidates = emptyList()
        EngineResult(
            preedit = "",
            cursor = 0,
            committedText = raw,
            candidates = emptyList(),
            consumed = true
        )
    }

    override fun movePreeditCursor(delta: Int): EngineResult = synchronized(lock) {
        val hasPreedit = committedKana.isNotEmpty() || romajiPending.isNotEmpty()
        if (!hasPreedit) return@synchronized EngineResult(consumed = false)
        if (romajiPending.isNotEmpty()) {
            val flushed = if (romajiPending.toString() == "n") "ん" else romajiPending.toString()
            committedKana.insert(kanaCursor.coerceIn(0, committedKana.length), flushed)
            kanaCursor = (kanaCursor + flushed.length).coerceIn(0, committedKana.length)
            romajiPending.clear()
        }
        kanaCursor = (kanaCursor + delta).coerceIn(0, committedKana.length)
        lastToggleGroupIndex = -1
        buildStateResult(consumed = true)
    }

    override fun undo(): EngineResult = synchronized(lock) {
        val prev = lastUndoState ?: return@synchronized EngineResult(consumed = false)
        lastUndoState = null
        committedKana.clear()
        romajiPending.clear()
        committedKana.append(prev.first)
        kanaCursor = committedKana.length
        val result = buildStateResult(consumed = true)
        result.copy(
            deletionRangeOffset = -prev.second.length,
            deletionRangeLength = prev.second.length
        )
    }

    override fun stopKeyToggling() = synchronized(lock) {
        lastToggleGroupIndex = -1
    }

    override fun resetContext(): EngineResult = synchronized(lock) {
        committedKana.clear()
        romajiPending.clear()
        kanaCursor = 0
        lastToggleGroupIndex = -1
        currentCandidates = emptyList()
        EngineResult(consumed = true)
    }

    override fun requestZeroQuerySuggestions(precedingText: String): EngineResult = synchronized(lock) {
        if (currentPreedit().isNotEmpty()) return@synchronized buildStateResult(consumed = false)
        val trimmed = precedingText.trimEnd()
        val nextWords = when {
            trimmed.endsWith("ありがとう") -> listOf("ございます", "ございました", "！")
            trimmed.endsWith("よろしく") -> listOf("お願いします", "お願いいたします")
            trimmed.endsWith("お疲れ様") -> listOf("です", "でした")
            trimmed.endsWith("おはよう") -> listOf("ございます", "！")
            trimmed.endsWith("今日") -> listOf("は", "の", "も", "から")
            trimmed.endsWith("明日") -> listOf("は", "の", "も", "から")
            else -> emptyList()
        }
        currentCandidates = nextWords.mapIndexed { idx, w ->
            CandidateItem(id = idx, value = w)
        }
        EngineResult(candidates = currentCandidates, consumed = false)
    }

    override fun syncUserDictionary(entries: List<UserDictWord>) = synchronized(lock) {
        userDictMap.clear()
        suppressedUserDict.clear()
        for (entry in entries) {
            val r = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(entry.reading)
            val w = entry.word.trim()
            if (r.isEmpty() || w.isEmpty()) continue
            if (entry.pos.substringBefore(":").trim() == "抑制単語") {
                suppressedUserDict.getOrPut(r) { mutableSetOf() }.add(w)
            } else {
                userDictMap.getOrPut(r) { mutableListOf() }.add(w)
            }
        }
    }

    override fun deleteCandidateFromHistory(candidateId: Int): EngineResult = synchronized(lock) {
        val chosen = currentCandidates.firstOrNull { it.id == candidateId }
        val normalizedReading = normalizeReading(currentPreedit())
        if (chosen != null && normalizedReading.isNotEmpty()) {
            learnedFrequency.remove("$normalizedReading\t${chosen.value}")
        }
        buildStateResult(consumed = true)
    }

    override fun addUserHistory(reading: String, value: String) = synchronized(lock) {
        if (incognito || !learningEnabled || reading.isBlank() || value.isBlank()) return@synchronized
        val key = "${normalizeReading(reading.trim())}\t${value.trim()}"
        learnedFrequency[key] = (learnedFrequency[key] ?: 0) + 1
    }

    override fun clearUserHistory() = synchronized(lock) {
        learnedFrequency.clear()
    }

    override fun syncData() {}

    override fun shutdown() {
        resetContext()
    }

    private fun currentPreedit(): String {
        val pos = kanaCursor.coerceIn(0, committedKana.length)
        if (romajiPending.isEmpty()) return committedKana.toString()
        return buildString(committedKana.length + romajiPending.length) {
            append(committedKana, 0, pos)
            append(romajiPending)
            append(committedKana, pos, committedKana.length)
        }
    }

    private fun normalizeReading(reading: String): String {
        return if (reading.endsWith("n") && mode == KeyboardInputMode.JA_QWERTY) {
            reading.dropLast(1) + "ん"
        } else {
            reading
        }
    }

    private fun flushPendingRomaji(): String {
        val pos = kanaCursor.coerceIn(0, committedKana.length)
        val tail = if (romajiPending.toString() == "n") "ん" else romajiPending.toString()
        return buildString(committedKana.length + tail.length) {
            append(committedKana, 0, pos)
            append(tail)
            append(committedKana, pos, committedKana.length)
        }
    }

    private fun buildStateResult(consumed: Boolean): EngineResult {
        val preedit = currentPreedit()
        val cursor = (kanaCursor.coerceIn(0, committedKana.length) + romajiPending.length).coerceIn(0, preedit.length)
        val candidates = if (preedit.isEmpty()) emptyList() else generateCandidates(preedit)
        currentCandidates = candidates
        return EngineResult(
            preedit = preedit,
            cursor = cursor,
            candidates = candidates,
            consumed = consumed
        )
    }

    private fun generateCandidates(reading: String): List<CandidateItem> {
        val normalized = normalizeReading(reading)
        val suppressed = suppressedUserDict[normalized].orEmpty()
        val ordered = LinkedHashMap<String, Boolean>()

        // 1. User dictionary exact matches first
        userDictMap[normalized]?.forEach { if (it !in suppressed) ordered[it] = true }

        // 2. Built-in exact matches
        builtInDictionary[normalized]?.forEach { if (it !in suppressed) ordered.putIfAbsent(it, false) }

        // 3. Learned frequency sort boost for exact matches
        val exactSorted = ordered.entries.sortedByDescending { (word, isUser) ->
            val userBonus = if (isUser) 1000 else 0
            val freq = learnedFrequency["$normalized\t$word"] ?: 0
            userBonus + freq * 10
        }

        val finalMap = LinkedHashMap<String, Boolean>()
        exactSorted.forEach { finalMap[it.key] = it.value }

        // 4. Prefix predictions from user dictionary (strict coverage) & built-in dictionary
        if (normalized.length >= 2) {
            userDictMap.entries
                .filter {
                    it.key.startsWith(normalized) &&
                        it.key.length > normalized.length &&
                        (it.key.length <= 4 || normalized.length * 10 >= it.key.length * 5)
                }
                .take(3)
                .forEach { entry ->
                    entry.value.forEach { word ->
                        if (word !in suppressed) finalMap.putIfAbsent(word, true)
                    }
                }

            builtInDictionary.entries
                .filter { it.key.startsWith(normalized) && it.key != normalized }
                .take(8)
                .forEach { entry ->
                    entry.value.take(2).forEach { word ->
                        if (word !in suppressed) finalMap.putIfAbsent(word, false)
                    }
                }
        }

        // 5. Always provide Hiragana, Katakana, Half-width Katakana transliterations (respecting 抑制単語)
        if (normalized !in suppressed || finalMap.isEmpty()) {
            finalMap.putIfAbsent(normalized, false)
        }
        val katakana = FlickAndRomajiTables.hiraganaToKatakana(normalized)
        if (katakana != normalized && katakana !in suppressed) {
            finalMap.putIfAbsent(katakana, false)
        }
        val halfKata = FlickAndRomajiTables.hiraganaToHalfWidthKatakana(normalized)
        if (halfKata != normalized && halfKata != katakana && halfKata !in suppressed) {
            finalMap.putIfAbsent(halfKata, false)
        }

        return finalMap.entries.take(24).mapIndexed { idx, (value, isUser) ->
            CandidateItem(
                id = idx,
                value = value,
                reading = reading,
                isFromUserDictionary = isUser
            )
        }
    }

    companion object {
        private val builtInDictionary: Map<String, List<String>> = mapOf(
            "あ" to listOf("あ", "亜", "阿"),
            "あい" to listOf("愛", "会い", "合い", "AI"),
            "あいさつ" to listOf("挨拶"),
            "あした" to listOf("明日"),
            "あさ" to listOf("朝"),
            "あさって" to listOf("明後日"),
            "あたらしい" to listOf("新しい"),
            "あと" to listOf("後", "跡"),
            "あなた" to listOf("あなた", "貴方"),
            "あめ" to listOf("雨", "飴"),
            "ありがとう" to listOf("ありがとう", "ありがとうございます", "有難う"),
            "ありがとうございます" to listOf("ありがとうございます", "有難うございます"),
            "ある" to listOf("ある", "有る", "在る"),
            "いい" to listOf("いい", "良い"),
            "いう" to listOf("言う", "いう"),
            "いえ" to listOf("家"),
            "いく" to listOf("行く", "いく"),
            "いっしょ" to listOf("一緒"),
            "いっしょに" to listOf("一緒に"),
            "いつ" to listOf("いつ", "何時"),
            "いつも" to listOf("いつも", "何時も"),
            "いま" to listOf("今", "居間"),
            "いみ" to listOf("意味"),
            "いる" to listOf("いる", "居る", "要る"),
            "いろいろ" to listOf("色々", "いろいろ"),
            "うえ" to listOf("上"),
            "うごかす" to listOf("動かす"),
            "うごく" to listOf("動く"),
            "えいご" to listOf("英語"),
            "えき" to listOf("駅"),
            "えらぶ" to listOf("選ぶ"),
            "おおい" to listOf("多い"),
            "おおきい" to listOf("大きい"),
            "おかえり" to listOf("おかえり", "お帰り"),
            "おかね" to listOf("お金"),
            "おく" to listOf("置く", "奥", "億"),
            "おくる" to listOf("送る", "贈る"),
            "おしえる" to listOf("教える"),
            "おつかれ" to listOf("お疲れ", "お疲れ様です", "お疲れ様でした"),
            "おつかれさま" to listOf("お疲れ様", "お疲れ様です", "お疲れ様でした"),
            "おつかれさまです" to listOf("お疲れ様です"),
            "おねがい" to listOf("お願い", "お願いします"),
            "おねがいします" to listOf("お願いします", "お願いいたします"),
            "おはよう" to listOf("おはよう", "おはようございます"),
            "おはようございます" to listOf("おはようございます"),
            "おもう" to listOf("思う"),
            "おやすみ" to listOf("おやすみ", "おやすみなさい", "お休み"),
            "おわる" to listOf("終わる"),
            "かいぎ" to listOf("会議"),
            "かいしゃ" to listOf("会社"),
            "かう" to listOf("買う", "飼う"),
            "かえす" to listOf("返す"),
            "かえる" to listOf("帰る", "変える", "替える", "カエル"),
            "かく" to listOf("書く", "描く", "欠く"),
            "かくにん" to listOf("確認"),
            "かぞく" to listOf("家族"),
            "かた" to listOf("方", "型", "肩"),
            "かっこ" to listOf("（）", "「」", "()", "『』", "【】", "カッコ"),
            "かぎかっこ" to listOf("「」", "『』"),
            "がっこう" to listOf("学校"),
            "かな" to listOf("かな", "仮名"),
            "かならず" to listOf("必ず"),
            "かばん" to listOf("鞄", "カバン"),
            "かみ" to listOf("紙", "髪", "神"),
            "から" to listOf("から", "空", "辛"),
            "かれ" to listOf("彼"),
            "かんがえる" to listOf("考える"),
            "かんじ" to listOf("漢字", "感じ", "幹事"),
            "かんたん" to listOf("簡単"),
            "き" to listOf("気", "木", "期"),
            "きく" to listOf("聞く", "聴く", "効く"),
            "きのう" to listOf("昨日"),
            "きもち" to listOf("気持ち"),
            "きょう" to listOf("今日", "強", "教"),
            "きょうは" to listOf("今日は"),
            "きょねん" to listOf("去年"),
            "きる" to listOf("切る", "着る"),
            "きれい" to listOf("綺麗", "きれい"),
            "ぎんこう" to listOf("銀行"),
            "くる" to listOf("来る"),
            "くるま" to listOf("車"),
            "けいたい" to listOf("携帯", "形態"),
            "けっか" to listOf("結果"),
            "げつようび" to listOf("月曜日"),
            "げんき" to listOf("元気"),
            "けんさく" to listOf("検索"),
            "こ" to listOf("子", "個", "小"),
            "ご" to listOf("語", "後", "五"),
            "こうしん" to listOf("更新"),
            "こえ" to listOf("声"),
            "ここ" to listOf("ここ", "此処"),
            "ごご" to listOf("午後"),
            "こころ" to listOf("心"),
            "ごぜん" to listOf("午前"),
            "こたえ" to listOf("答え", "回答"),
            "こと" to listOf("こと", "事", "言"),
            "ことし" to listOf("今年"),
            "ことば" to listOf("言葉"),
            "こども" to listOf("子ども", "子供"),
            "この" to listOf("この"),
            "ごはん" to listOf("ご飯", "ごはん"),
            "ごめん" to listOf("ごめん", "ごめんなさい"),
            "これ" to listOf("これ", "此れ"),
            "これから" to listOf("これから"),
            "こんしゅう" to listOf("今週"),
            "こんげつ" to listOf("今月"),
            "こんにちは" to listOf("こんにちは", "今日は"),
            "こんばんは" to listOf("こんばんは", "今晩は"),
            "さいきん" to listOf("最近"),
            "さいご" to listOf("最後"),
            "さいしょ" to listOf("最初"),
            "さき" to listOf("先", "咲"),
            "さくせい" to listOf("作成"),
            "さくじょ" to listOf("削除"),
            "さがす" to listOf("探す", "捜す"),
            "さむい" to listOf("寒い"),
            "し" to listOf("市", "氏", "死", "詩"),
            "じかん" to listOf("時間"),
            "しごと" to listOf("仕事"),
            "じしょ" to listOf("辞書"),
            "した" to listOf("下", "舌"),
            "しつもん" to listOf("質問"),
            "じぶん" to listOf("自分"),
            "しまう" to listOf("しまう"),
            "しゃしん" to listOf("写真"),
            "しゅう" to listOf("週", "集"),
            "じゅうしょ" to listOf("住所"),
            "しゅうせい" to listOf("修正"),
            "しゅくだい" to listOf("宿題"),
            "じゅんび" to listOf("準備"),
            "しょうかい" to listOf("紹介", "照会"),
            "しょうち" to listOf("承知", "承知しました"),
            "じょうほう" to listOf("情報"),
            "しょくじ" to listOf("食事"),
            "しらべる" to listOf("調べる"),
            "しる" to listOf("知る"),
            "しろ" to listOf("白", "城"),
            "しんぱい" to listOf("心配"),
            "すいようび" to listOf("水曜日"),
            "すうじ" to listOf("数字"),
            "すき" to listOf("好き", "隙"),
            "すぐ" to listOf("すぐ", "直ぐ"),
            "すこし" to listOf("少し"),
            "すごい" to listOf("すごい", "凄い"),
            "すすむ" to listOf("進む"),
            "すべて" to listOf("すべて", "全て"),
            "すみません" to listOf("すみません", "済みません"),
            "する" to listOf("する"),
            "せいかつ" to listOf("生活"),
            "せいこう" to listOf("成功"),
            "せかい" to listOf("世界"),
            "せつめい" to listOf("説明"),
            "せってい" to listOf("設定"),
            "せんしゅう" to listOf("先週"),
            "せんせい" to listOf("先生"),
            "せんたく" to listOf("選択", "洗濯"),
            "ぜんぶ" to listOf("全部"),
            "そう" to listOf("そう", "層", "総"),
            "そうだん" to listOf("相談"),
            "そこ" to listOf("そこ", "其処"),
            "そと" to listOf("外"),
            "その" to listOf("その"),
            "それ" to listOf("それ", "其れ"),
            "だいじょうぶ" to listOf("大丈夫"),
            "たいへん" to listOf("大変"),
            "たかい" to listOf("高い"),
            "たくさん" to listOf("たくさん", "沢山"),
            "たしか" to listOf("確か"),
            "だす" to listOf("出す"),
            "ただしい" to listOf("正しい"),
            "たのしい" to listOf("楽しい"),
            "たのしみ" to listOf("楽しみ"),
            "たべる" to listOf("食べる"),
            "ため" to listOf("ため", "為"),
            "ちいさい" to listOf("小さい"),
            "ちかい" to listOf("近い"),
            "ちがう" to listOf("違う"),
            "ちから" to listOf("力"),
            "ちゅうい" to listOf("注意"),
            "ちょっと" to listOf("ちょっと", "一寸"),
            "つかう" to listOf("使う"),
            "つぎ" to listOf("次"),
            "つくる" to listOf("作る", "造る", "創る"),
            "つづける" to listOf("続ける"),
            "て" to listOf("手"),
            "でーた" to listOf("データ"),
            "ていけいぶん" to listOf("定型文"),
            "できる" to listOf("できる", "出来る"),
            "てんき" to listOf("天気"),
            "でんしゃ" to listOf("電車"),
            "でんわ" to listOf("電話"),
            "とうきょう" to listOf("東京"),
            "どう" to listOf("どう", "同", "道"),
            "どうが" to listOf("動画"),
            "とき" to listOf("時", "とき"),
            "とくべつ" to listOf("特別"),
            "ところ" to listOf("ところ", "所"),
            "とし" to listOf("年", "都市"),
            "とても" to listOf("とても", "迚も"),
            "ともだち" to listOf("友達", "友だち"),
            "どようび" to listOf("土曜日"),
            "とる" to listOf("取る", "撮る", "採る"),
            "なか" to listOf("中", "仲"),
            "ながい" to listOf("長い"),
            "なつ" to listOf("夏"),
            "なに" to listOf("何", "なに"),
            "なまえ" to listOf("名前"),
            "なる" to listOf("なる", "成る", "鳴る"),
            "にちようび" to listOf("日曜日"),
            "にほん" to listOf("日本"),
            "にほんご" to listOf("日本語"),
            "にゅうりょく" to listOf("入力"),
            "ねる" to listOf("寝る"),
            "ねん" to listOf("年"),
            "のむ" to listOf("飲む"),
            "のる" to listOf("乗る", "載る"),
            "はい" to listOf("はい", "灰", "杯"),
            "はいる" to listOf("入る"),
            "はじめる" to listOf("始める"),
            "ばしょ" to listOf("場所"),
            "はしる" to listOf("走る"),
            "はたらく" to listOf("働く"),
            "はなし" to listOf("話", "話し"),
            "はなす" to listOf("話す", "離す"),
            "はやい" to listOf("早い", "速い"),
            "はる" to listOf("春", "貼る", "張る"),
            "ばんごう" to listOf("番号"),
            "ひ" to listOf("日", "火", "灯"),
            "ひかり" to listOf("光"),
            "ひつよう" to listOf("必要"),
            "ひと" to listOf("人"),
            "ひま" to listOf("暇"),
            "びょういん" to listOf("病院"),
            "ひる" to listOf("昼"),
            "ひろい" to listOf("広い"),
            "ふゆ" to listOf("冬"),
            "ぶろぐ" to listOf("ブログ"),
            "へや" to listOf("部屋"),
            "へんかん" to listOf("変換"),
            "へんこう" to listOf("変更"),
            "へんしゅう" to listOf("編集"),
            "へんしん" to listOf("返信"),
            "べんきょう" to listOf("勉強"),
            "べんり" to listOf("便利"),
            "ほうほう" to listOf("方法"),
            "ほか" to listOf("他", "ほか"),
            "ほしい" to listOf("欲しい", "ほしい"),
            "ほん" to listOf("本"),
            "ほんとう" to listOf("本当", "本当に"),
            "ほんとうに" to listOf("本当に"),
            "まえ" to listOf("前"),
            "また" to listOf("また", "又"),
            "まち" to listOf("町", "街"),
            "まつ" to listOf("待つ", "松"),
            "まど" to listOf("窓"),
            "みぎ" to listOf("右"),
            "みず" to listOf("水"),
            "みせ" to listOf("店"),
            "みち" to listOf("道"),
            "みな" to listOf("皆", "みんな"),
            "みんな" to listOf("みんな", "皆"),
            "みる" to listOf("見る", "観る", "診る"),
            "むずかしい" to listOf("難しい"),
            "め" to listOf("目", "芽"),
            "めーる" to listOf("メール"),
            "もくようび" to listOf("木曜日"),
            "もし" to listOf("もし", "若し"),
            "もじ" to listOf("文字"),
            "もつ" to listOf("持つ"),
            "もっと" to listOf("もっと"),
            "もの" to listOf("もの", "物", "者"),
            "もんだい" to listOf("問題"),
            "やくそく" to listOf("約束"),
            "やすい" to listOf("安い", "易い"),
            "やすみ" to listOf("休み"),
            "やすむ" to listOf("休む"),
            "やま" to listOf("山"),
            "やる" to listOf("やる", "遣る"),
            "ゆうがた" to listOf("夕方"),
            "ゆうめい" to listOf("有名"),
            "ゆき" to listOf("雪"),
            "ゆめ" to listOf("夢"),
            "よう" to listOf("用", "様"),
            "よく" to listOf("よく", "良く"),
            "よてい" to listOf("予定"),
            "よむ" to listOf("読む"),
            "よる" to listOf("夜", "寄る"),
            "よろしく" to listOf("よろしく", "よろしくお願いします", "宜しくお願いします"),
            "よろしくおねがいします" to listOf("よろしくお願いします", "宜しくお願いします"),
            "らいしゅう" to listOf("来週"),
            "らいげつ" to listOf("来月"),
            "らいねん" to listOf("来年"),
            "りゆう" to listOf("理由"),
            "りょうかい" to listOf("了解", "了解しました", "了解です"),
            "りょうり" to listOf("料理"),
            "りょこう" to listOf("旅行"),
            "れんしゅう" to listOf("練習"),
            "れんらく" to listOf("連絡"),
            "わかる" to listOf("分かる", "わかる", "解る"),
            "わかりました" to listOf("わかりました", "分かりました"),
            "わすれる" to listOf("忘れる"),
            "わたし" to listOf("私", "わたし"),
            "わたす" to listOf("渡す"),
            "わるい" to listOf("悪い"),
            "きーぼーど" to listOf("キーボード"),
            "くりっぷぼーど" to listOf("クリップボード"),
            "すりがらす" to listOf("すりガラス", "擦りガラス"),
            "てーま" to listOf("テーマ"),
            "ふりっく" to listOf("フリック"),
            "あぷり" to listOf("アプリ"),
            "あんどろいど" to listOf("Android", "アンドロイド"),
            "すまほ" to listOf("スマホ"),
            "てすと" to listOf("テスト")
        )
    }
}
