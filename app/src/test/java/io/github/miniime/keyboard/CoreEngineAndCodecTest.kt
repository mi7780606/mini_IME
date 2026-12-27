package io.github.miniime.keyboard

import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.LearnedConversionEntity
import io.github.miniime.keyboard.data.MiniImeBackupPayload
import io.github.miniime.keyboard.data.ToolbarActionId
import io.github.miniime.keyboard.data.TsvDictionaryCodec
import io.github.miniime.keyboard.data.ZenzaiPromptFormat
import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.engine.FallbackJapaneseEngine
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.KeyboardInputMode
import io.github.miniime.keyboard.engine.LearningEngine
import io.github.miniime.keyboard.engine.UserDictWord
import io.github.miniime.keyboard.engine.ZenzaiPromptFormatter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import io.github.miniime.keyboard.ime.BracketAndEmojiHelper
import io.github.miniime.keyboard.ime.ConversionCycler
import io.github.miniime.keyboard.ime.InputConnectionController
import io.github.miniime.keyboard.ime.JapaneseEnglishCandidateHelper
import io.github.miniime.keyboard.ime.KeyAction
import io.github.miniime.keyboard.ime.KeyboardLayouts
import io.github.miniime.keyboard.ime.LiveConversionHelper
import io.github.miniime.keyboard.ime.MiniImeService
import io.github.miniime.keyboard.ime.ShiftState
import io.github.miniime.keyboard.ime.TouchFlickPhysics
import io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper
import io.github.miniime.keyboard.ime.view.ToolbarOrderHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class CoreEngineAndCodecTest {

    @Test
    fun romajiConversionHandlesDigraphsSokuonAndN() {
        val (kana1, pending1) = FlickAndRomajiTables.convertRomajiBuffer("konnnichiha")
        assertEquals("こんにちは", kana1)
        assertEquals("", pending1)

        val (kana2, pending2) = FlickAndRomajiTables.convertRomajiBuffer("gakkou")
        assertEquals("がっこう", kana2)
        assertEquals("", pending2)

        val (kana3, pending3) = FlickAndRomajiTables.convertRomajiBuffer("shashin")
        assertEquals("しゃし", kana3)
        assertEquals("n", pending3)
    }

    @Test
    fun kanaModifierCyclesDakutenHandakutenAndSmallKana() {
        assertEquals('が', FlickAndRomajiTables.toggleKanaModifier('か'))
        assertEquals('か', FlickAndRomajiTables.toggleKanaModifier('が'))
        assertEquals('ば', FlickAndRomajiTables.toggleKanaModifier('は'))
        assertEquals('ぱ', FlickAndRomajiTables.toggleKanaModifier('ば'))
        assertEquals('は', FlickAndRomajiTables.toggleKanaModifier('ぱ'))
        assertEquals('っ', FlickAndRomajiTables.toggleKanaModifier('つ'))
        assertEquals('づ', FlickAndRomajiTables.toggleKanaModifier('っ'))
    }

    @Test
    fun fallbackEnginePrioritizesUserDictionaryAndSupportsUndo() {
        val engine = FallbackJapaneseEngine()
        engine.initialize()
        engine.configureMode(KeyboardInputMode.JA_12KEY, flickOnly = true, incognito = false)
        engine.syncUserDictionary(listOf(UserDictWord("みに", "Mini IME", "固有名詞")))

        engine.inputText("み")
        val res = engine.inputText("に")
        assertEquals("みに", res.preedit)
        assertTrue(res.candidates.isNotEmpty())
        assertEquals("Mini IME", res.candidates.first().value)
        assertTrue(res.candidates.first().isFromUserDictionary)

        val committed = engine.commitCandidate(res.candidates.first().id)
        assertEquals("Mini IME", committed.committedText)

        val undone = engine.undo()
        assertEquals("みに", undone.preedit)
        assertEquals(-"Mini IME".length, undone.deletionRangeOffset)
    }

    @Test
    fun tsvCodecRoundTripsGboardFormatWithBomAndLocalePos() {
        val input = "\uFEFF# Comment line\nてすと\tテスト単語\t名詞:ja\t備考\nあい\t愛\t名詞\nてすと\tテスト単語\t名詞\n"
        val parsed = TsvDictionaryCodec.parseTsv(ByteArrayInputStream(input.toByteArray(Charsets.UTF_8)))
        assertEquals(2, parsed.size)
        assertEquals("てすと", parsed[0].reading)
        assertEquals("テスト単語", parsed[0].word)
        assertEquals("名詞", parsed[0].pos)
        assertEquals("備考", parsed[0].comment)

        val out = ByteArrayOutputStream()
        TsvDictionaryCodec.writeTsv(parsed, out)
        val reparsed = TsvDictionaryCodec.parseTsv(ByteArrayInputStream(out.toByteArray()))
        assertEquals(parsed, reparsed)
    }

    @Test
    fun layoutsGenerateGboard12KeyPillEnterAndQwertyEditShortcuts() {
        val ja12 = KeyboardLayouts.build(
            mode = KeyboardInputMode.JA_12KEY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "空白",
            showLongPressEditBadges = false
        )
        val enterKey = ja12.keys.firstOrNull { it.action is KeyAction.EnterKey }
        assertNotNull(enterKey)
        assertEquals(3, enterKey!!.row)
        assertEquals(1, enterKey.rowSpan)
        assertTrue(ja12.isTwelveKey)

        val enQwerty = KeyboardLayouts.build(
            mode = KeyboardInputMode.EN_QWERTY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "English",
            showLongPressEditBadges = true
        )
        val cKey = enQwerty.keys.firstOrNull { (it.action as? KeyAction.CharKey)?.primary == "c" }
        assertNotNull(cKey)
        assertEquals("複", cKey!!.subLabel)

        // Verify EN_QWERTY top row (q..p) up-flick inputs digits 1..0, and NO uppercase hints/up-flick on rows 1-2
        val enDefault = KeyboardLayouts.build(
            mode = KeyboardInputMode.EN_QWERTY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "English",
            showLongPressEditBadges = false,
            enTopRowUpFlickNumber = true
        )
        val qKey = enDefault.keys.first { (it.action as? KeyAction.CharKey)?.primary == "q" }
        val pKey = enDefault.keys.first { (it.action as? KeyAction.CharKey)?.primary == "p" }
        val aKey = enDefault.keys.first { (it.action as? KeyAction.CharKey)?.primary == "a" }
        val zKey = enDefault.keys.first { (it.action as? KeyAction.CharKey)?.primary == "z" }
        assertEquals("1", (qKey.action as KeyAction.CharKey).upFlick)
        assertEquals("0", (pKey.action as KeyAction.CharKey).upFlick)
        assertNull((aKey.action as KeyAction.CharKey).upFlick)
        assertNull((zKey.action as KeyAction.CharKey).upFlick)
        assertNull(aKey.subLabel)
        assertNull(zKey.subLabel)

        val bsKey = ja12.keys.firstOrNull { it.action is KeyAction.BackspaceKey }
        assertNotNull(bsKey?.iconRes)

        val numKey = ja12.keys.firstOrNull { it.label == "123" }
        assertEquals(KeyAction.ModeSwitchKey(KeyboardInputMode.NUMPAD), numKey?.action)

        val composing12 = KeyboardLayouts.build(
            mode = KeyboardInputMode.JA_12KEY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "空白",
            showLongPressEditBadges = false,
            isComposing = true
        )
        val convertKey = composing12.keys.firstOrNull { it.action is KeyAction.SpaceKey }
        assertEquals("変換", convertKey?.label)

        val numpad = KeyboardLayouts.build(
            mode = KeyboardInputMode.NUMPAD,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "空白",
            showLongPressEditBadges = false
        )
        val langKey = numpad.keys.firstOrNull { it.action is KeyAction.LanguageSwitchKey }
        assertNotNull(langKey)
        assertEquals(3, langKey!!.row)
        assertEquals(0f, langKey.colStartWeight)

        // Verify swapped Numpad Symbols (row 1, col 4) and Spacebar (row 2, col 4)
        val symKey = numpad.keys.firstOrNull { it.action == KeyAction.ModeSwitchKey(KeyboardInputMode.SYMBOLS) }
        val spKey = numpad.keys.firstOrNull { it.action is KeyAction.SpaceKey }
        assertEquals(1, symKey?.row)
        assertEquals(2, spKey?.row)
    }

    @Test
    fun toolbarIncludesEditShortcutsAndRespectsVisibility() {
        val defaults = ImeSettings()
        val allItems = defaults.normalizedToolbarItems()
        assertTrue(ToolbarActionId.LIVE_CONVERSION in allItems)
        assertTrue(ToolbarActionId.LIVE_CONVERSION in defaults.visibleToolbarItems())
        assertTrue(ToolbarActionId.SELECT_ALL in allItems)
        assertTrue(ToolbarActionId.CUT in allItems)
        assertTrue(ToolbarActionId.COPY in allItems)
        assertTrue(ToolbarActionId.PASTE in allItems)
        assertTrue(ToolbarActionId.entries.all { it.iconRes != 0 })

        val hiddenCopy = defaults.copy(hiddenToolbarItems = defaults.hiddenToolbarItems + ToolbarActionId.COPY)
        assertTrue(ToolbarActionId.COPY !in hiddenCopy.visibleToolbarItems())
        assertTrue(ToolbarActionId.PASTE in hiddenCopy.visibleToolbarItems())
    }

    @Test
    fun conversionCyclerOrdersHiraganaKatakanaRomajiLowerUpperAndHalfWidthKatakana() {
        val candidates = listOf(
            CandidateItem(0, "日本語", reading = ""),
            CandidateItem(1, "にほんご", reading = ""),
            CandidateItem(2, "ニホンゴ", reading = "", annotation = "AI"),
            CandidateItem(3, "ﾆﾎﾝｺﾞ", reading = "")
        )
        val steps = ConversionCycler.buildCycle("にほんご", candidates)
        assertEquals(
            listOf("にほんご", "ニホンゴ", "nihongo", "NIHONGO", "ﾆﾎﾝｺﾞ"),
            steps.map { it.value }
        )
        assertEquals(1, steps[0].candidateIndex)
        assertEquals(2, steps[1].candidateIndex)
        assertNull(steps[2].candidateIndex)
        assertNull(steps[3].candidateIndex)
        assertEquals(3, steps[4].candidateIndex)

        // Row-1 cycle candidates preserve exact 5-step order, exclude Kanji, and strip "AI" so 2-tier mode never hides Katakana
        val row1Items = ConversionCycler.buildCycleCandidates("にほんご", steps, candidates)
        assertEquals(
            listOf("にほんご", "ニホンゴ", "nihongo", "NIHONGO", "ﾆﾎﾝｺﾞ"),
            row1Items.map { it.value }
        )
        assertTrue(row1Items.none { it.annotation == "AI" })
        assertTrue(row1Items.all { it.reading == "にほんご" })

        // Mixed-case rawRomaji still outputs lowercase before uppercase
        val fromRawRomaji = ConversionCycler.buildCycle("にほんご", candidates, rawRomaji = "Nihongo")
        assertEquals(
            listOf("にほんご", "ニホンゴ", "nihongo", "NIHONGO", "ﾆﾎﾝｺﾞ"),
            fromRawRomaji.map { it.value }
        )
    }

    @Test
    fun bracketHelperMovesCursorInsidePairsAndInjectsEmojis() {
        assertEquals(1, BracketAndEmojiHelper.cursorBackOffsetForBrackets("()"))
        assertEquals(1, BracketAndEmojiHelper.cursorBackOffsetForBrackets("「」"))
        assertEquals(1, BracketAndEmojiHelper.cursorBackOffsetForBrackets("（）"))
        assertEquals(1, BracketAndEmojiHelper.cursorBackOffsetForBrackets("【】"))
        assertEquals(0, BracketAndEmojiHelper.cursorBackOffsetForBrackets("こんにちは"))

        val base = listOf(CandidateItem(0, "猫"), CandidateItem(1, "ねこ"))
        val merged = BracketAndEmojiHelper.injectEmojiCandidates("ねこ", base)
        assertTrue(merged.any { it.value == "🐱" && it.isSynthetic })
    }

    @Test
    fun japaneseEnglishHelperConvertsAlphabetReadingsAcronymsWordsAndRomaji() {
        // Single-letter reading
        val aBase = listOf(CandidateItem(0, "えー"), CandidateItem(1, "エー"))
        val aMerged = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("えー", "", aBase)
        assertTrue(aMerged.any { it.value == "A" && it.isSynthetic })
        assertTrue(aMerged.any { it.value == "a" && it.isSynthetic })

        // Multi-letter alphabet sequence decoding
        assertEquals("ABC", JapaneseEnglishCandidateHelper.decodeAlphabetSequence("えーびーしー"))
        assertEquals("CPU", JapaneseEnglishCandidateHelper.decodeAlphabetSequence("しーぴーゆー"))
        assertEquals("PC", JapaneseEnglishCandidateHelper.decodeAlphabetSequence("ぴーしー"))

        // Japanese reading -> English word exact & prefix match
        val androidMerged = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("あんどろいど", "", emptyList())
        assertTrue(androidMerged.any { it.value == "Android" })

        val prefixMerged = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("ぎっとは", "", emptyList())
        assertTrue(prefixMerged.any { it.value == "GitHub" })

        // JA_QWERTY raw ASCII romaji injection
        val romajiMerged = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("ぎつはぶ", "github", emptyList())
        assertTrue(romajiMerged.any { it.value == "github" })
        assertTrue(romajiMerged.any { it.value == "Github" })

        // Load real offline asset dictionary (ja_en_proper_dict.tsv) and verify proper nouns & normalization
        val assetFile = java.io.File("src/main/assets/ja_en_proper_dict.tsv")
        assertTrue("Expected ja_en_proper_dict.tsv at ${assetFile.absolutePath}", assetFile.exists())
        val loadedCount = assetFile.inputStream().use { JapaneseEnglishCandidateHelper.loadFromStream(it) }
        assertTrue("Expected 700+ JA-EN & proper noun entries, got $loadedCount", loadedCount >= 700)

        // Proper nouns: brands, places, entertainment, sports, everyday Japanese -> English
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("すたーばっくす", "", emptyList()).any { it.value == "Starbucks" })
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("にゅーよーく", "", emptyList()).any { it.value == "New York" })
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("とよた", "", emptyList()).any { it.value == "Toyota" })
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("しんげきのきょじん", "", emptyList()).any { it.value == "Attack on Titan" })
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("おおたにしょうへい", "", emptyList()).any { it.value == "Shohei Ohtani" })
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("よろしく", "", emptyList()).any { it.value == "nice to meet you" })
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("じゃにゅありー", "", emptyList()).any { it.value == "January" })

        // Loanword variant normalization (missing trailing ー: さーば -> server, ゆーざ -> user)
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("さーば", "", emptyList()).any { it.value == "server" })
        assertTrue(JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("ゆーざ", "", emptyList()).any { it.value == "user" })

        // Strict prefix match: short 2-char "にん" must NOT spam Nintendo or ninja!
        val shortNin = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("にん", "", emptyList())
        assertFalse(shortNin.any { it.value.equals("Nintendo", ignoreCase = true) })
        assertFalse(shortNin.any { it.value.equals("ninja", ignoreCase = true) })

        // Longer prefix (>= 4 chars & >= 60% reading coverage) matches cleanly
        val longNinten = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("にんてん", "", emptyList())
        assertTrue(longNinten.any { it.value == "Nintendo" })
        val exactNinja = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("にんじゃ", "", emptyList())
        assertTrue(exactNinja.any { it.value.equals("ninja", ignoreCase = true) })

        // Plain Japanese words NOT in proper-noun dictionary must NOT show generic Romaji in prediction bar
        val plainWord = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("ねりま", "", emptyList())
        assertFalse(plainWord.any { it.value.equals("Nerima", ignoreCase = true) })

        // Explicit Romaji conversion helper still works cleanly for the 変換 key cycle
        assertEquals("nihongo", JapaneseEnglishCandidateHelper.hiraganaToRomaji("にほんご"))
        assertEquals("arigatou", JapaneseEnglishCandidateHelper.hiraganaToRomaji("ありがとう"))
        assertEquals("matcha", JapaneseEnglishCandidateHelper.hiraganaToRomaji("まっちゃ"))
        assertEquals("sapporo", JapaneseEnglishCandidateHelper.hiraganaToRomaji("さっぽろ"))
        assertEquals("shin'ichi", JapaneseEnglishCandidateHelper.hiraganaToRomaji("しんいち"))
    }

    @Test
    fun zenzaiPromptFormatterBuildsV1V2V3PromptsAndCleansOutputs() {
        // v3 format: \uEE02<context>\uEE00<KATAKANA>\uEE01
        val v3 = ZenzaiPromptFormatter.buildPrompt(
            preedit = "にほんご",
            leftContext = "今日は",
            format = ZenzaiPromptFormat.V3
        )
        assertEquals("\uEE02今日は\uEE00ニホンゴ\uEE01", v3)

        // v2 format: \uEE00<KATAKANA>\uEE02<context>\uEE01
        val v2 = ZenzaiPromptFormatter.buildPrompt(
            preedit = "にほんご",
            leftContext = "今日は",
            format = ZenzaiPromptFormat.V2
        )
        assertEquals("\uEE00ニホンゴ\uEE02今日は\uEE01", v2)

        // v1 format: \uEE00<KATAKANA>\uEE01
        val v1 = ZenzaiPromptFormatter.buildPrompt(
            preedit = "にほんご",
            leftContext = "今日は",
            format = ZenzaiPromptFormat.V1
        )
        assertEquals("\uEE00ニホンゴ\uEE01", v1)

        // Filename auto-detection (including sweet-zenz v1/v1.1/v1.2 -> SWEET_ZENZ, NOT V1!)
        assertEquals(ZenzaiPromptFormat.SWEET_ZENZ, ZenzaiPromptFormatter.detectFormatFromFilename("sweet-zenz-v1.2-small-Q8_0.gguf"))
        assertEquals(ZenzaiPromptFormat.SWEET_ZENZ, ZenzaiPromptFormatter.detectFormatFromFilename("sweet-zenz-v1.2-xsmall-Q5_K_M.gguf"))
        assertEquals(ZenzaiPromptFormat.V3, ZenzaiPromptFormatter.detectFormatFromFilename("zenz-v3.1-small-Q4_K_M.gguf"))
        assertEquals(ZenzaiPromptFormat.V2, ZenzaiPromptFormatter.detectFormatFromFilename("zenz-v2.5-small-Q5_K_M.gguf"))
        assertEquals(ZenzaiPromptFormat.V1, ZenzaiPromptFormatter.detectFormatFromFilename("zenz-v1-small.gguf"))

        // sweet-zenz uses v3 prompt layout + official Zenzai space -> U+3000 normalization
        val sweetPrompt = ZenzaiPromptFormatter.buildPrompt(
            preedit = "にほんご",
            leftContext = "Hello world\nテスト",
            format = ZenzaiPromptFormat.SWEET_ZENZ
        )
        assertEquals("\uEE02Hello\u3000worldテスト\uEE00ニホンゴ\uEE01", sweetPrompt)

        // Output cleaning stops cleanly at PUA control tags and newlines
        assertEquals("日本語", ZenzaiPromptFormatter.cleanOutput("日本語\uEE00余計な出力", "にほんご"))
        assertEquals("散歩に行きたい", ZenzaiPromptFormatter.cleanOutput("▁散歩に行きたい\n続き", "さんぽにいきたい"))
        assertNull(ZenzaiPromptFormatter.cleanOutput("   \uEE01  ", "てすと"))
    }

    @Test
    fun twelveKeyGroupsMapToExactMozcFlickKeycodesForDakuten() {
        val taGroup = FlickAndRomajiTables.twelveKeyGroups[3] // た行
        assertEquals("と", taGroup.charFor(FlickDirection.DOWN))
        assertEquals('$', taGroup.mozcKeyCodeFor(FlickDirection.DOWN))
        assertEquals('4', taGroup.mozcKeyCodeFor(FlickDirection.CENTER))
        assertEquals('g', taGroup.mozcKeyCodeFor(FlickDirection.LEFT))
        assertEquals('h', taGroup.mozcKeyCodeFor(FlickDirection.UP))
        assertEquals('i', taGroup.mozcKeyCodeFor(FlickDirection.RIGHT))

        val haGroup = FlickAndRomajiTables.twelveKeyGroups[5] // は行
        assertEquals('6', haGroup.mozcKeyCodeFor(FlickDirection.CENTER))
        assertEquals('n', haGroup.mozcKeyCodeFor(FlickDirection.UP)) // ふ
        assertEquals('&', haGroup.mozcKeyCodeFor(FlickDirection.DOWN)) // ほ

        val yaGroup = FlickAndRomajiTables.twelveKeyGroups[7] // や行
        assertEquals('8', yaGroup.mozcKeyCodeFor(FlickDirection.CENTER))
        assertNull(yaGroup.mozcKeyCodeFor(FlickDirection.LEFT)) // 「 uses keyString
        assertEquals('u', yaGroup.mozcKeyCodeFor(FlickDirection.UP)) // ゆ
        assertNull(yaGroup.mozcKeyCodeFor(FlickDirection.RIGHT)) // 」 uses keyString
        assertEquals('^', yaGroup.mozcKeyCodeFor(FlickDirection.DOWN)) // よ

        // Verify AI candidate highlight color & two-tier row defaults
        val defaults = ImeSettings()
        assertTrue(defaults.aiHighlightColorEnabled)
        assertEquals(0xFF60A5FAL, defaults.aiHighlightColorArgb)
        assertTrue(defaults.aiDedicatedTopRowEnabled)
        assertTrue(defaults.liveConversionEnabled)
        assertTrue(defaults.liveConversionMirrorToEditor)
    }

    @Test
    fun stripComposingSuffixExcludesUncommittedHiraganaFromAiLeftContext() {
        // Empty field with long uncommitted hiragana must NOT leak hiragana into left context
        assertEquals(
            "",
            InputConnectionController.stripComposingSuffix(
                rawBeforeCursor = "あしたのてんきははれなのでこうえんにいく",
                composingText = "あしたのてんきははれなのでこうえんにいく",
                maxChars = 40
            )
        )
        // Committed Kanji text + uncommitted hiragana keeps ONLY the committed Kanji text
        assertEquals(
            "今日は天気がいいので",
            InputConnectionController.stripComposingSuffix(
                rawBeforeCursor = "今日は天気がいいのでこうえんにさんぽにいきたい",
                composingText = "こうえんにさんぽにいきたい",
                maxChars = 40
            )
        )
        // Repeating the same word only strips the active composing occurrence once
        assertEquals(
            "ありがとう",
            InputConnectionController.stripComposingSuffix(
                rawBeforeCursor = "ありがとうありがとう",
                composingText = "ありがとう",
                maxChars = 40
            )
        )
        // Live-converted Kanji composing text must also be stripped cleanly for Zenzai left context
        assertEquals(
            "今日は天気がいいので",
            InputConnectionController.stripComposingSuffix(
                rawBeforeCursor = "今日は天気がいいので公園に散歩",
                composingText = "公園に散歩",
                maxChars = 40,
                secondaryComposingText = "こうえんにさんぽ"
            )
        )
    }

    @Test
    fun liveConversionHelperSelectsExactMatchesAiAndRomajiBridgeWithoutForwardPredictions() {
        // 1-char preedit stays unconverted to avoid jumpy 1st-character Kanji
        val singleChar = LiveConversionHelper.selectLiveCandidate(
            preedit = "き",
            candidates = listOf(CandidateItem(0, "木", reading = ""))
        )
        assertNull(singleChar)

        // Excludes forward predictions (reading != preedit) and partial suggestions, picks exact match (reading == "" or preedit)
        val mixedMozc = listOf(
            CandidateItem(0, "今日はありがとう", reading = "きょうはありがとう"), // forward prediction -> skip
            CandidateItem(1, "今日", reading = "きょう"), // partial suggestion -> skip
            CandidateItem(2, "今日は", reading = ""), // exact Mozc conversion -> pick!
            CandidateItem(3, "きょうは", reading = "")
        )
        val pickedMozc = LiveConversionHelper.selectLiveCandidate("きょうは", mixedMozc, preferAi = true)
        assertEquals("今日は", pickedMozc?.value)
        assertEquals(2, pickedMozc?.id)

        // Prefers Zenzai / sweet-zenz AI candidate when available
        val withAi = listOf(
            CandidateItem(-30000, "公園に散歩に行きたい", reading = "こうえんにさんぽにいきたい", annotation = "AI", isSynthetic = true),
            CandidateItem(0, "講演に散歩に行きたい", reading = "")
        )
        val pickedAi = LiveConversionHelper.selectLiveCandidate("こうえんにさんぽにいきたい", withAi, preferAi = true)
        assertEquals("公園に散歩に行きたい", pickedAi?.value)
        assertEquals("AI", pickedAi?.annotation)

        // Ignores synthetic emoji / EN candidates and Mozc emoji-annotated candidates when text exists
        val withEmoji = listOf(
            CandidateItem(-10000, "🐱", reading = "ねこ", annotation = "emoji", isSynthetic = true),
            CandidateItem(0, "🐱", reading = "", annotation = "絵文字"),
            CandidateItem(1, "猫", reading = "")
        )
        val pickedText = LiveConversionHelper.selectLiveCandidate("ねこ", withEmoji)
        assertEquals("猫", pickedText?.value)

        // Anti-flicker Romaji bridge keeps previous Kanji while typing next consonant in JA_QWERTY
        val bridged = LiveConversionHelper.selectLiveCandidate(
            preedit = "きょうh",
            candidates = listOf(CandidateItem(0, "今日は", reading = "きょうは")),
            previousPreedit = "きょう",
            previousValue = "今日"
        )
        assertEquals("今日h", bridged?.value)
        assertEquals(LiveConversionHelper.ANNOTATION_LIVE_BRIDGE, bridged?.annotation)
    }

    @Test
    fun restoredCursorAfterDeselectReplaceHandlesBeforeInsideAndAfterSpan() {
        val icCtrl = InputConnectionController()
        // Span [8..16] ("こうえんにさんぽ", len 8) replaced with "公園に散歩" (len 5, delta -3)
        assertEquals(2, icCtrl.computeRestoredCursorAfterReplace(origCursor = 2, spanStart = 8, spanEnd = 16, replacementLength = 5))
        assertEquals(13, icCtrl.computeRestoredCursorAfterReplace(origCursor = 16, spanStart = 8, spanEnd = 16, replacementLength = 5))
        assertEquals(15, icCtrl.computeRestoredCursorAfterReplace(origCursor = 18, spanStart = 8, spanEnd = 16, replacementLength = 5))
        assertEquals(13, icCtrl.computeRestoredCursorAfterReplace(origCursor = 11, spanStart = 8, spanEnd = 16, replacementLength = 5))
    }

    @Test
    fun toolbarOrderHelperSwapsWithinTopRowAndBetweenGridAndTopRow() {
        val base = ImeSettings()
        val initialTop = base.visibleToolbarItems().take(6)
        assertEquals(6, initialTop.size)

        // 1. Swap two items inside Row 1
        val swappedInTop = ToolbarOrderHelper.reorderOnDrop(
            settings = base,
            dragged = initialTop[0],
            target = initialTop[3],
            targetIsTopBar = true
        )
        val topAfter1 = swappedInTop.visibleToolbarItems().take(6)
        assertEquals(initialTop[3], topAfter1[0])
        assertEquals(initialTop[0], topAfter1[3])
        assertEquals(initialTop[1], topAfter1[1])

        // 2. Drag a previously hidden tool from All Tools grid onto Row 1 slot #2 -> un-hides & replaces slot #2
        val draggedFromGrid = ToolbarActionId.LINE_START // default hidden
        assertTrue(draggedFromGrid in base.hiddenToolbarItems)
        val replacedTop = ToolbarOrderHelper.reorderOnDrop(
            settings = base,
            dragged = draggedFromGrid,
            target = initialTop[2],
            targetIsTopBar = true
        )
        val topAfter2 = replacedTop.visibleToolbarItems().take(6)
        assertEquals(draggedFromGrid, topAfter2[2])
        assertFalse(draggedFromGrid in replacedTop.hiddenToolbarItems)
        assertTrue(initialTop[2] !in topAfter2)
        assertEquals(initialTop[0], topAfter2[0])

        // 3. Drag a Row 1 icon down onto a grid item -> grid item moves into that Row 1 slot
        val gridTarget = ToolbarActionId.SELECT_ALL
        assertTrue(gridTarget !in initialTop)
        val swappedDown = ToolbarOrderHelper.reorderOnDrop(
            settings = base,
            dragged = initialTop[1],
            target = gridTarget,
            targetIsTopBar = false
        )
        val topAfter3 = swappedDown.visibleToolbarItems().take(6)
        assertEquals(gridTarget, topAfter3[1])
        assertTrue(initialTop[1] !in topAfter3)
    }

    @Test
    fun touchFlickPhysicsHandlesFastShortFlicksHysteresisEmptyDirectionsAndRectDistance() {
        val density = 3f
        // Fast crisp 14dp left flick in 50ms (280 dp/s) MUST register as LEFT instead of collapsing to CENTER
        assertEquals(
            FlickDirection.LEFT,
            TouchFlickPhysics.evaluateFlickDirection(
                dxPx = -14f * density,
                dyPx = 0f,
                elapsedMs = 50L,
                currentDirection = FlickDirection.CENTER,
                baseThresholdDp = 19f,
                density = density,
                groupIndex = 1 // か行
            )
        )
        // Slow sloppy 14dp tap drift over 180ms stays safely CENTER
        assertEquals(
            FlickDirection.CENTER,
            TouchFlickPhysics.evaluateFlickDirection(
                dxPx = -14f * density,
                dyPx = 0f,
                elapsedMs = 180L,
                currentDirection = FlickDirection.CENTER,
                baseThresholdDp = 19f,
                density = density,
                groupIndex = 1
            )
        )
        // Diagonal 18% hysteresis keeps LEFT even when dy slightly edges past dx
        assertEquals(
            FlickDirection.LEFT,
            TouchFlickPhysics.evaluateFlickDirection(
                dxPx = -22f * density,
                dyPx = -24f * density,
                elapsedMs = 70L,
                currentDirection = FlickDirection.LEFT,
                baseThresholdDp = 19f,
                density = density,
                groupIndex = 1
            )
        )
        // Diagonal hysteresis yields to UP once dy clearly exceeds dx * 1.18
        assertEquals(
            FlickDirection.UP,
            TouchFlickPhysics.evaluateFlickDirection(
                dxPx = -15f * density,
                dyPx = -24f * density,
                elapsedMs = 70L,
                currentDirection = FlickDirection.LEFT,
                baseThresholdDp = 19f,
                density = density,
                groupIndex = 1
            )
        )
        // わ key (groupIndex 9) DOWN flick selects "〜" cleanly
        assertEquals(
            FlickDirection.DOWN,
            TouchFlickPhysics.evaluateFlickDirection(
                dxPx = -5f * density,
                dyPx = 22f * density,
                elapsedMs = 60L,
                currentDirection = FlickDirection.CENTER,
                baseThresholdDp = 19f,
                density = density,
                groupIndex = 9
            )
        )
        // Exact rect-distance eliminates center-distance bias against wide keys (e.g. Spacebar vs comma)
        assertEquals(0f, TouchFlickPhysics.distanceToRect(50f, 50f, 0f, 0f, 100f, 100f), 0.001f)
        assertEquals(5f, TouchFlickPhysics.distanceToRect(105f, 50f, 0f, 0f, 100f, 100f), 0.001f)
    }

    @Test
    fun learningEngineHandlesRecencyDecayBigramCorrectionForgettingAndPeriodClear() = runBlocking {
        val engine = LearningEngine(dao = null)
        val t0 = 1_700_000_000_000L

        // 1. Recency decay + frequency scoring (recent use beats stale equal-count use)
        val recentScore = LearningEngine.computeScore(useCount = 3, correctionCount = 0, lastUsedAt = t0 - 60_000L, nowMs = t0, isBigramMatch = false)
        val oldScore = LearningEngine.computeScore(useCount = 3, correctionCount = 0, lastUsedAt = t0 - 40L * 86_400_000L, nowMs = t0, isBigramMatch = false)
        assertTrue(recentScore > oldScore * 2.5)

        // 2. Learning synthetic proper nouns & AI outputs promotes them cleanly in reranking
        engine.recordJapaneseConversion(reading = "にんてんどう", value = "Nintendo", prevContext = "好きな", wasCorrection = false, nowMs = t0)
        val baseProper = listOf(
            CandidateItem(0, "任天堂", reading = ""),
            CandidateItem(-20001, "Nintendo", reading = "にんてんどう", annotation = "en", isSynthetic = true)
        )
        val rerankedProper = engine.rerankJapaneseCandidates("にんてんどう", "好きな", baseProper, nowMs = t0 + 1000L)
        assertEquals("Nintendo", rerankedProper.first().value)

        // 3. Bigram zero-query next-word prediction returns learned follow-up phrase
        val nextWords = engine.getZeroQueryNextWords("私が好きな", nowMs = t0 + 1000L)
        assertTrue(nextWords.any { it.value == "Nintendo" })

        // 4. Meltype-style correction learning: overriding AI suggestion puts user's choice ABOVE AI!
        engine.recordJapaneseConversion(reading = "はし", value = "橋", prevContext = "", wasCorrection = true, nowMs = t0 + 2000L)
        val withAi = listOf(
            CandidateItem(-30000, "箸", reading = "はし", annotation = "AI", isSynthetic = true),
            CandidateItem(0, "橋", reading = ""),
            CandidateItem(1, "端", reading = "")
        )
        val rerankedCorr = engine.rerankJapaneseCandidates("はし", "", withAi, correctionLearningEnabled = true, nowMs = t0 + 3000L)
        assertEquals("橋", rerankedCorr[0].value)
        assertEquals("箸", rerankedCorr[1].value)

        // LiveConversionHelper also respects the learned correction over AI
        val preferred = engine.getPreferredCorrection("はし", "", nowMs = t0 + 3000L)
        assertEquals("橋", preferred)
        val livePicked = LiveConversionHelper.selectLiveCandidate(
            preedit = "はし",
            candidates = rerankedCorr,
            preferAi = true,
            preferredCorrectionValue = preferred
        )
        assertEquals("橋", livePicked?.value)

        // 5. Individual forgetting suppresses unwanted candidate until explicitly re-learned
        engine.forgetCandidate(reading = "はし", value = "箸", language = LearningEngine.LANG_JA, suppress = true, nowMs = t0 + 4000L)
        val afterForget = engine.rerankJapaneseCandidates("はし", "", withAi, nowMs = t0 + 5000L)
        assertFalse(afterForget.any { it.value == "箸" })
        // Re-selecting clears suppression cleanly
        engine.recordJapaneseConversion(reading = "はし", value = "箸", nowMs = t0 + 6000L)
        val afterRelearn = engine.rerankJapaneseCandidates("はし", "", withAi, nowMs = t0 + 7000L)
        assertTrue(afterRelearn.any { it.value == "箸" })

        // 6. Period-based clear ("last 1 hour") removes recent entries while keeping older ones
        engine.recordEnglishWord("kubernetes", weight = 2, nowMs = t0 - 7_200_000L) // 2h ago (keep)
        engine.recordEnglishWord("terraform", weight = 2, nowMs = t0 + 8000L) // recent (clear)
        val remainingEn = engine.clearSince(sinceEpochMs = t0)
        assertTrue(remainingEn.containsKey("kubernetes"))
        assertFalse(remainingEn.containsKey("terraform"))

        // 7. Backup payload v4 serializes & deserializes learned conversions + touch calibration and stays v1/v3-compatible
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val payload = MiniImeBackupPayload(
            learnedConversions = listOf(
                LearnedConversionEntity(reading = "てすと", value = "テスト", useCount = 5, correctionCount = 1, lastUsedAt = t0, createdAt = t0)
            )
        )
        val encoded = json.encodeToString(payload)
        val decoded = json.decodeFromString<MiniImeBackupPayload>(encoded)
        assertEquals(4, decoded.formatVersion)
        assertEquals(1, decoded.learnedConversions.size)
        assertEquals("テスト", decoded.learnedConversions[0].value)

        val v1Json = """{"formatVersion":1,"exportedAtEpochMs":1000}"""
        val decodedV1 = json.decodeFromString<MiniImeBackupPayload>(v1Json)
        assertTrue(decodedV1.learnedConversions.isEmpty())
        assertTrue(decodedV1.suppressedCandidates.isEmpty())
        assertNull(decodedV1.touchCalibration)
    }

    @Test
    fun twoTierLiveConversionCommitsOnlyUpperRowAiAndNeverForwardPredictions() {
        val engine = LearningEngine(dao = null)
        val t0 = 1_700_000_000_000L

        // Forward predictions ("アプリ" -> "アプリストア" / "アプリの") must NEVER be treated as corrections
        assertFalse(LearningEngine.isValidCorrectionTarget("あぷり", "アプリストア", "アプリ"))
        assertFalse(LearningEngine.isValidCorrectionTarget("あぷり", "アプリの", "アプリ"))
        assertTrue(LearningEngine.isValidCorrectionTarget("はし", "橋", "箸"))

        // Even if an older DB already contains a stale forward-prediction correction ("あぷり" -> "アプリストア"),
        // getPreferredCorrection must ignore it so it can NEVER hijack Live Conversion
        engine.recordJapaneseConversion("あぷり", "アプリストア", wasCorrection = true, nowMs = t0)
        assertNull(engine.getPreferredCorrection("あぷり", nowMs = t0 + 1000L))

        // Two-tier strictAiOnly mode BEFORE AI finishes: must return null (never lower-row "アプリストア")
        val lowerOnlyCandidates = listOf(
            CandidateItem(0, "アプリストア", reading = ""),
            CandidateItem(1, "アプリの", reading = ""),
            CandidateItem(-20001, "app", reading = "あぷり", annotation = "en", isSynthetic = true)
        )
        assertNull(
            LiveConversionHelper.selectLiveCandidate(
                preedit = "あぷり",
                candidates = lowerOnlyCandidates,
                preferAi = true,
                strictAiOnly = true
            )
        )

        // Single-row mode also ignores forward-prediction "アプリストア" even if its reading field was empty
        assertNull(
            LiveConversionHelper.selectLiveCandidate(
                preedit = "あぷり",
                candidates = listOf(CandidateItem(0, "アプリストア", reading = "")),
                preferAi = false,
                strictAiOnly = false
            )
        )

        // Two-tier strictAiOnly mode AFTER AI finishes: strictly returns the upper-row AI item ("アプリ")
        val withUpperAi = listOf(
            CandidateItem(0, "アプリストア", reading = ""),
            CandidateItem(-30000, "アプリ", reading = "あぷり", annotation = "AI", isSynthetic = true),
            CandidateItem(1, "アプリの", reading = "")
        )
        val pickedUpper = LiveConversionHelper.selectLiveCandidate(
            preedit = "あぷり",
            candidates = withUpperAi,
            preferAi = true,
            preferredCorrectionValue = "アプリストア",
            strictAiOnly = true
        )
        assertEquals("アプリ", pickedUpper?.value)
        assertEquals("AI", pickedUpper?.annotation)
    }

    @Test
    fun userDictionaryFilterBlocksShortReadingHijackingLongWordsWhileKeepingExactMatches() {
        val dict = listOf(
            UserDictWord(reading = "く", word = "登録フレーズ", pos = "名詞"),
            UserDictWord(reading = "めーる", word = "me@example.com", pos = "短縮よみ"),
            UserDictWord(reading = "くりすますぷれぜんと", word = "XmasGift", pos = "名詞")
        )

        // 1. Typing "くりすますぷれぜんと": "く"'s registered word MUST NOT appear (even if Mozc emitted
        //    it as partial suggestion or USER_DICTIONARY candidate at index 0!)
        val mozcForXmas = listOf(
            CandidateItem(0, "登録フレーズ", reading = "く", isFromUserDictionary = true),
            CandidateItem(1, "登録フレーズ", reading = "", isFromUserDictionary = true),
            CandidateItem(2, "クリスマスプレゼント", reading = ""),
            CandidateItem(3, "くりすますぷれぜんと", reading = "")
        )
        val filteredXmas = UserDictionaryCandidateHelper.filterAndRank("くりすますぷれぜんと", mozcForXmas, dict)
        assertFalse(filteredXmas.any { it.value == "登録フレーズ" })
        assertEquals("XmasGift", filteredXmas[0].value) // exact match for "くりすますぷれぜんと"
        assertEquals("クリスマスプレゼント", filteredXmas[1].value)

        // 2. Typing exact "く": "登録フレーズ" MUST appear at #1, while 10-char "XmasGift" MUST NOT spam 1-char "く"
        val mozcForKu = listOf(
            CandidateItem(0, "XmasGift", reading = "くりすますぷれぜんと", isFromUserDictionary = true),
            CandidateItem(1, "区", reading = ""),
            CandidateItem(2, "登録フレーズ", reading = "", isFromUserDictionary = true)
        )
        val filteredKu = UserDictionaryCandidateHelper.filterAndRank("く", mozcForKu, dict)
        assertEquals("登録フレーズ", filteredKu[0].value)
        assertFalse(filteredKu.any { it.value == "XmasGift" })

        // 3. Forward match coverage: "くり" (2/10 = 20%) must NOT emit 10-char "XmasGift";
        //    "くりすます" (5/10 = 50%) cleanly suggests "XmasGift" after top exact conversions
        assertFalse(UserDictionaryCandidateHelper.isValidForwardMatch("くり", "くりすますぷれぜんと"))
        assertTrue(UserDictionaryCandidateHelper.isValidForwardMatch("くりすます", "くりすますぷれぜんと"))
        assertTrue(UserDictionaryCandidateHelper.isValidForwardMatch("めー", "めーる"))

        // 4. Typing "めーるあどれす" (longer than "めーる") must NOT let partial "me@example.com" hijack it
        val mozcForMailAddr = listOf(
            CandidateItem(0, "me@example.com", reading = "めーる", isFromUserDictionary = true),
            CandidateItem(1, "メールアドレス", reading = "")
        )
        val filteredMailAddr = UserDictionaryCandidateHelper.filterAndRank("めーるあどれす", mozcForMailAddr, dict)
        assertFalse(filteredMailAddr.any { it.value == "me@example.com" })
        assertEquals("メールアドレス", filteredMailAddr[0].value)
    }

    @Test
    fun partialConversionPreservesTrailingComposingCharacters() {
        // 1. Tapping partial suggestion "クリ" (reading="くり") while preedit="くりぼっち" keeps "ぼっち"
        assertEquals(
            "ぼっち",
            MiniImeService.computeTrailingRemainder(
                preedit = "くりぼっち",
                cursor = 5,
                candidateReading = "くり"
            )
        )
        // 2. Moving cursor via ◀ to "くり|ぼっち" (cursor=2) and converting keeps "ぼっち" even if reading is empty
        assertEquals(
            "ぼっち",
            MiniImeService.computeTrailingRemainder(
                preedit = "くりぼっち",
                cursor = 2,
                candidateReading = ""
            )
        )
        // 3. Full conversion ("くりぼっち") leaves no trailing remainder
        assertEquals(
            "",
            MiniImeService.computeTrailingRemainder(
                preedit = "くりぼっち",
                cursor = 5,
                candidateReading = ""
            )
        )
        assertEquals(
            "",
            MiniImeService.computeTrailingRemainder(
                preedit = "くりぼっち",
                cursor = 5,
                candidateReading = "くりぼっち"
            )
        )
        // 4. Forward prediction (reading longer than preedit, e.g. "あぷりすとあ" for "あぷり") leaves no remainder
        assertEquals(
            "",
            MiniImeService.computeTrailingRemainder(
                preedit = "あぷり",
                cursor = 3,
                candidateReading = "あぷりすとあ"
            )
        )

        // 5. Native Mozc full commit (empty res.preedit, cursor at end) must NOT re-insert trailing
        //    chars even when Mozc typing-correction word.key was shorter (prevents "ありがとうう"!)
        assertFalse(
            MiniImeService.shouldRecoverTrailingRemainder(
                hasExplicitCursorSplit = false,
                isSyntheticCandidate = false,
                isNativeMozcActive = true,
                mozcReturnedPreedit = "",
                committedText = "ありがとう",
                trailingRemainder = "う"
            )
        )
        // Explicit cursor split ("くり|ぼっち") DOES recover trailing "ぼっち"
        assertTrue(
            MiniImeService.shouldRecoverTrailingRemainder(
                hasExplicitCursorSplit = true,
                isSyntheticCandidate = false,
                isNativeMozcActive = true,
                mozcReturnedPreedit = "",
                committedText = "クリ",
                trailingRemainder = "ぼっち"
            )
        )
    }

    @Test
    fun zenzaiCleanOutputDeduplicatesSpuriousTrailingRepeatsWhileKeepingGenuineOnes() {
        assertEquals("ありがとう", ZenzaiPromptFormatter.cleanOutput("ありがとうう", "ありがとう"))
        assertEquals("変換した", ZenzaiPromptFormatter.cleanOutput("変換したた", "へんかんした"))
        assertEquals("変換した", ZenzaiPromptFormatter.cleanOutput("変換したした", "へんかんした"))
        assertEquals("お願いします", ZenzaiPromptFormatter.cleanOutput("お願いしますます", "おねがいします"))
        assertEquals("かわいい", ZenzaiPromptFormatter.cleanOutput("かわいいい", "かわいい"))

        // Genuine repeated endings present in preedit MUST be preserved
        assertEquals("ますます", ZenzaiPromptFormatter.cleanOutput("ますます", "ますます"))
        assertEquals("かわいい", ZenzaiPromptFormatter.cleanOutput("かわいい", "かわいい"))
        assertEquals("いろいろ", ZenzaiPromptFormatter.cleanOutput("いろいろ", "いろいろ"))
    }

    @Test
    fun katakanaToEnglishDictionaryDefaultsLowercaseForCommonWordsAndHandlesVariants() {
        val dictFile = java.io.File("src/main/assets/ja_en_proper_dict.tsv")
        if (dictFile.exists()) {
            dictFile.inputStream().use { JapaneseEnglishCandidateHelper.loadFromStream(it) }
        }
        assertTrue(JapaneseEnglishCandidateHelper.entryCount() >= 2500)

        // Everyday Katakana loanwords default to lowercase
        val coffee = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("こーひー", "", emptyList())
        assertEquals("coffee", coffee.first().value)

        val screenshot = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("すくりーんしょっと", "", emptyList())
        assertEquals("screenshot", screenshot.first().value)

        val appCand = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("あぷり", "", emptyList())
        assertEquals("app", appCand.first().value)
        assertFalse(appCand.any { it.value == "App" })

        val wordCand = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("わーど", "", emptyList())
        assertEquals("word", wordCand.first().value)

        // Katakana loanword spelling variants match cleanly (へっどふぉん/へっどほん, ゔぃでお/びでお, ふあいる/ふぁいる)
        val hp1 = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("へっどふぉん", "", emptyList())
        val hp2 = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("へっどほん", "", emptyList())
        assertEquals("headphone", hp1.first().value)
        assertEquals("headphone", hp2.first().value)

        val vid = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("ゔぃでお", "", emptyList())
        assertEquals("video", vid.first().value)

        val fileVar = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("ふあいる", "", emptyList())
        assertEquals("file", fileVar.first().value)

        // Genuine proper nouns stay properly capitalized
        val google = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("ぐーぐる", "", emptyList())
        assertEquals("Google", google.first().value)
        val nintendo = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates("にんてんどう", "", emptyList())
        assertEquals("Nintendo", nintendo.first().value)
    }
}
