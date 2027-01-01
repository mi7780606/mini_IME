package io.github.miniime.keyboard

import io.github.miniime.keyboard.data.ConvertKeyBehavior
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.KeyTouchCalibration
import io.github.miniime.keyboard.data.LearnedConversionEntity
import io.github.miniime.keyboard.data.LongPressDakutenMode
import io.github.miniime.keyboard.data.MiniImeBackupPayload
import io.github.miniime.keyboard.data.PostFlickDakutenMode
import io.github.miniime.keyboard.data.RecommendedAiModelCatalog
import io.github.miniime.keyboard.data.SettingsRepository
import io.github.miniime.keyboard.data.ToolbarActionId
import io.github.miniime.keyboard.data.TouchCalibrationProfile
import io.github.miniime.keyboard.data.TouchCalibrationStore
import io.github.miniime.keyboard.data.TsvDictionaryCodec
import io.github.miniime.keyboard.data.ZenzaiPromptFormat
import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.engine.EnglishPredictionEngine
import io.github.miniime.keyboard.engine.FallbackJapaneseEngine
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.KanaVoicingModifier
import io.github.miniime.keyboard.engine.KeyboardInputMode
import io.github.miniime.keyboard.engine.LearningEngine
import io.github.miniime.keyboard.engine.UserDictWord
import io.github.miniime.keyboard.engine.ZenzaiPromptFormatter
import io.github.miniime.keyboard.engine.ZenzaiStatus
import io.github.miniime.keyboard.ime.BracketAndEmojiHelper
import io.github.miniime.keyboard.ime.ConversionCycler
import io.github.miniime.keyboard.ime.ExperimentalDakutenTuning
import io.github.miniime.keyboard.ime.FlickDakutenGesturePhysics
import io.github.miniime.keyboard.ime.InputConnectionController
import io.github.miniime.keyboard.ime.JapaneseEnglishCandidateHelper
import io.github.miniime.keyboard.ime.JapaneseNumberCandidateHelper
import io.github.miniime.keyboard.ime.KeyAction
import io.github.miniime.keyboard.ime.KeyboardLayouts
import io.github.miniime.keyboard.ime.LiveConversionHelper
import io.github.miniime.keyboard.ime.LiveMirrorSegmentHelper
import io.github.miniime.keyboard.ime.MiniImeService
import io.github.miniime.keyboard.ime.PostFlickDakutenTracker
import io.github.miniime.keyboard.ime.ShiftState
import io.github.miniime.keyboard.ime.SpatialKeyCandidate
import io.github.miniime.keyboard.ime.TouchFlickPhysics
import io.github.miniime.keyboard.ime.TouchSample
import io.github.miniime.keyboard.ime.UnifiedKanaDisambiguator
import io.github.miniime.keyboard.ime.view.CandidateAndToolbarStripView
import io.github.miniime.keyboard.ime.view.ToolbarDropMode
import io.github.miniime.keyboard.ime.view.ToolbarOrderHelper
import io.github.miniime.keyboard.theme.ThemeRepository
import io.github.miniime.keyboard.ui.settings.AiRecommendationBannerState
import io.github.miniime.keyboard.ui.settings.resolveAiRecommendationState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AuditFixesVerificationTest {

    @Test
    fun zenzaiCleanOutputPreservesChoonExpandedVowelsWhileStrippingStutter() {
        // Chōon 'ー' legitimately expands to vowel sequences like とうとう / そうそう / ああ / おう
        assertEquals("とうとう", ZenzaiPromptFormatter.cleanOutput("とうとう", "とーとー"))
        assertEquals("そうそう", ZenzaiPromptFormatter.cleanOutput("そうそう", "そーそー"))
        assertEquals("ああ", ZenzaiPromptFormatter.cleanOutput("ああ", "あー"))
        assertEquals("おお", ZenzaiPromptFormatter.cleanOutput("おお", "おー"))
        assertEquals("おう", ZenzaiPromptFormatter.cleanOutput("おう", "おー"))

        // Genuine LLM tail stutter not backed by preedit still gets cleaned
        assertEquals("ありがとう", ZenzaiPromptFormatter.cleanOutput("ありがとうう", "ありがとう"))
        assertEquals("変換した", ZenzaiPromptFormatter.cleanOutput("変換したした", "へんかんした"))
    }

    @Test
    fun learningEngineProtectsAiFromRawHiraganaKeepsUserDictTopAndSupportsSuppression() = runBlocking {
        val engine = LearningEngine(dao = null)
        val t0 = 1_700_000_000_000L

        // Raw Hiragana must NEVER be accepted as a Meltype AI correction override
        assertFalse(LearningEngine.isValidCorrectionTarget("きょう", "きょう", "今日"))
        assertTrue(LearningEngine.isValidCorrectionTarget("きょう", "京", "今日"))

        // Exact user dictionary entries stay at #1 even when another word is heavily learned
        engine.recordJapaneseConversion("てすと", "テスト", prevContext = "", wasCorrection = false, nowMs = t0)
        engine.recordJapaneseConversion("てすと", "テスト", prevContext = "", wasCorrection = false, nowMs = t0 + 100L)
        engine.recordJapaneseConversion("てすと", "テスト", prevContext = "", wasCorrection = false, nowMs = t0 + 200L)
        val withUserDict = listOf(
            CandidateItem(-5000, "ユーザー登録語", reading = "てすと", isFromUserDictionary = true, isSynthetic = true),
            CandidateItem(0, "テスト", reading = ""),
            CandidateItem(1, "てすと", reading = "")
        )
        val rerankedDict = engine.rerankJapaneseCandidates("てすと", "", withUserDict, nowMs = t0 + 500L)
        assertEquals("ユーザー登録語", rerankedDict[0].value)

        // aiCandidateInsertTop = false keeps AI at index 1 rather than overriding #0
        val aiAtSecond = listOf(
            CandidateItem(0, "東京", reading = ""),
            CandidateItem(-30000, "特許", reading = "とうきょう", annotation = "AI", isSynthetic = true),
            CandidateItem(1, "闘競", reading = "")
        )
        val rerankedAi2 = engine.rerankJapaneseCandidates("とうきょう", "", aiAtSecond, nowMs = t0 + 1000L)
        assertEquals("東京", rerankedAi2[0].value)
        assertEquals("特許", rerankedAi2[1].value)

        // Prefix-learned synthetic items keep their FULL registered reading (not truncated prefix)
        engine.recordJapaneseConversion("おりんぴっく", "オリンピック", prevContext = "", wasCorrection = false, nowMs = t0 + 2000L)
        val prefixRes = engine.rerankJapaneseCandidates("おりんぴ", "", listOf(CandidateItem(0, "オリンピ", reading = "")), nowMs = t0 + 2500L)
        val olympic = prefixRes.firstOrNull { it.value == "オリンピック" }
        assertNotNull(olympic)
        assertEquals("おりんぴっく", olympic!!.reading)

        // Suppression query API works cleanly and resets upon re-learning
        assertFalse(engine.isSuppressed("おりんぴっく", "オリンピック"))
        engine.forgetCandidate("おりんぴっく", "オリンピック", LearningEngine.LANG_JA, suppress = true, nowMs = t0 + 3000L)
        assertTrue(engine.isSuppressed("おりんぴっく", "オリンピック"))
        engine.recordJapaneseConversion("おりんぴっく", "オリンピック", nowMs = t0 + 4000L)
        assertFalse(engine.isSuppressed("おりんぴっく", "オリンピック"))

        // mergeImported preserves higher counts cleanly for both JA & EN
        val mergedEn = engine.mergeImported(
            listOf(
                LearnedConversionEntity(
                    reading = "てすと",
                    value = "試験",
                    language = LearningEngine.LANG_JA,
                    useCount = 20,
                    lastUsedAt = t0 + 5000L,
                    createdAt = t0
                ),
                LearnedConversionEntity(
                    reading = "docker",
                    value = "docker",
                    language = LearningEngine.LANG_EN,
                    useCount = 10,
                    lastUsedAt = t0 + 5000L,
                    createdAt = t0
                )
            )
        )
        assertEquals(10, mergedEn["docker"])
        val afterImport = engine.rerankJapaneseCandidates(
            "てすと",
            "",
            listOf(CandidateItem(0, "テスト", reading = ""), CandidateItem(1, "試験", reading = "")),
            nowMs = t0 + 6000L
        )
        assertEquals("試験", afterImport[0].value)
    }

    @Test
    fun cursorSplitCycleAndTrailingRecoveryNeverDuplicateSuffix() {
        val candidates = listOf(
            CandidateItem(0, "クリぼっち", reading = "くりぼっち"),
            CandidateItem(1, "栗", reading = "くり"),
            CandidateItem(2, "クリ", reading = "くり"),
            CandidateItem(3, "くり", reading = "くり")
        )
        val segmentSteps = ConversionCycler.buildCycle(
            preedit = "くり",
            candidates = candidates,
            segmentOnly = true
        )
        assertEquals(listOf("くり", "クリ", "kuri", "KURI", "ｸﾘ"), segmentSteps.map { it.value })
        assertFalse(segmentSteps.any { it.value == "クリぼっち" })
        assertFalse(segmentSteps.any { it.value == "栗" })
        val segmentRow1 = ConversionCycler.buildCycleCandidates("くり", segmentSteps, candidates)
        assertTrue(segmentRow1.all { it.reading == "くり" })

        // Even with hasExplicitCursorSplit = true, if committedText already ends with trailingRemainder,
        // recovery MUST return false so "ぼっち" is never duplicated ("クリぼっちぼっち")!
        assertFalse(
            MiniImeService.shouldRecoverTrailingRemainder(
                hasExplicitCursorSplit = true,
                isSyntheticCandidate = false,
                isNativeMozcActive = true,
                mozcReturnedPreedit = "",
                committedText = "クリぼっち",
                trailingRemainder = "ぼっち"
            )
        )
        // Normal partial commit ("クリ" with remainder "ぼっち") still recovers "ぼっち"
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
    fun inputConnectionHelpersHandleExtendedGraphemesAndMidPreeditCursor() {
        // Grapheme-cluster lengths & safe deletion
        assertEquals(1, InputConnectionController.lastGraphemeLength("abc"))
        assertEquals(2, InputConnectionController.lastGraphemeLength("a😀"))
        assertEquals("a", InputConnectionController.dropLastGrapheme("a😀"))

        // Variation selector emoji (❤️ = U+2764 + U+FE0F -> 2 UTF-16 code units)
        val heart = "\u2764\uFE0F"
        assertEquals(2, InputConnectionController.lastGraphemeLength("hi$heart"))
        assertEquals("hi", InputConnectionController.dropLastGrapheme("hi$heart"))

        // Regional-indicator flag (🇯🇵 = 4 UTF-16 code units) & ZWJ family emoji (👨‍👩‍👧 = 8 UTF-16 code units)
        val jpFlag = "\uD83C\uDDEF\uD83C\uDDF5"
        assertEquals(4, InputConnectionController.lastGraphemeLength("go$jpFlag"))
        assertEquals("go", InputConnectionController.dropLastGrapheme("go$jpFlag"))
        assertEquals(4, InputConnectionController.firstGraphemeLength("${jpFlag}ok"))
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(family.length, InputConnectionController.lastGraphemeLength("x$family"))
        assertEquals("x", InputConnectionController.dropLastGrapheme("x$family"))
        assertEquals(family.length, InputConnectionController.firstGraphemeLength("${family}y"))

        // Mid-preedit cursor stripping for Zenzai left context
        assertEquals(
            "今日は",
            InputConnectionController.stripComposingSuffix(
                rawBeforeCursor = "今日はくり",
                composingText = "くりぼっち",
                maxChars = 40,
                cursorInComposing = 2
            )
        )
    }

    @Test
    fun fallbackEngineSupportsMidPreeditCursorSuppressionPosAndFixedKatakana() {
        val engine = FallbackJapaneseEngine()
        engine.initialize()
        engine.configureMode(KeyboardInputMode.JA_12KEY, flickOnly = true, incognito = false)

        // 1. Mid-preedit cursor movement & insertion
        engine.inputText("あ")
        engine.inputText("い")
        engine.inputText("う")
        val moved = engine.movePreeditCursor(-1)
        assertEquals("あいう", moved.preedit)
        assertEquals(2, moved.cursor)
        val inserted = engine.inputText("え")
        assertEquals("あいえう", inserted.preedit)
        assertEquals(3, inserted.cursor)
        engine.resetContext()

        // 2. 抑制単語 user dictionary POS must suppress instead of promoting
        engine.syncUserDictionary(
            listOf(
                UserDictWord(reading = "てすと", word = "テスト", pos = "抑制単語")
            )
        )
        engine.inputText("て")
        engine.inputText("す")
        val supRes = engine.inputText("と")
        assertFalse(supRes.candidates.any { it.value == "テスト" })
        engine.resetContext()

        // 3. Fixed Katakana dictionary key ("でーた" -> "データ")
        engine.syncUserDictionary(emptyList())
        engine.inputText("で")
        engine.inputText("ー")
        val dataRes = engine.inputText("た")
        assertTrue(dataRes.candidates.any { it.value == "データ" })
    }

    @Test
    fun tsvCodecSanitizesEmbeddedNewlinesAndTabsInAllFields() {
        val dirty = listOf(
            UserDictWord(
                reading = "て\tすと\n",
                word = "単\r\n語",
                pos = "名\n詞\t固定",
                comment = "備\r考\tあり"
            )
        )
        val out = ByteArrayOutputStream()
        TsvDictionaryCodec.writeTsv(dirty, out)
        val serialized = out.toString(Charsets.UTF_8.name())
        // Must serialize as a single TSV data line (excluding # header comment)
        val nonEmptyDataLines = serialized.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertEquals(1, nonEmptyDataLines.size)

        val reparsed = TsvDictionaryCodec.parseTsv(ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, reparsed.size)
        assertFalse(reparsed[0].pos.contains('\n'))
        assertFalse(reparsed[0].pos.contains('\r'))
        assertFalse(reparsed[0].comment.contains('\t'))
    }

    @Test
    fun themeIdSanitizerAndSettingsSanitizerRejectUnsafeOrOutOfRangeValues() {
        val evil = ThemeRepository.sanitizeThemeId("../../etc/passwd")
        assertFalse(evil.contains(".."))
        assertFalse(evil.contains('/'))
        assertFalse(evil.contains('\\'))

        val dotOnly = ThemeRepository.sanitizeThemeId("..")
        assertTrue(dotOnly.startsWith("theme_"))

        val clamped = SettingsRepository.sanitize(
            ImeSettings(
                keyboardHeightScale = 99f,
                backgroundOpacity = -5f,
                frostedGlassBlurRadius = 999,
                aiThreads = 0,
                aiContextMaxChars = 5000,
                aiDebounceMs = -50,
                clipboardMaxItems = -10,
                flickSensitivityDp = 2f
            )
        )
        assertEquals(1.35f, clamped.keyboardHeightScale, 0.001f)
        assertEquals(0.15f, clamped.backgroundOpacity, 0.001f)
        assertEquals(100, clamped.frostedGlassBlurRadius)
        assertEquals(1, clamped.aiThreads)
        assertEquals(120, clamped.aiContextMaxChars)
        assertEquals(0, clamped.aiDebounceMs)
        assertEquals(5, clamped.clipboardMaxItems)
        assertEquals(8f, clamped.flickSensitivityDp, 0.001f)
    }

    @Test
    fun enQwertyYKeyCombinesBadgesAndEmojiInsertionPreservesEnBlock() {
        val layout = KeyboardLayouts.build(
            mode = KeyboardInputMode.EN_QWERTY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "English",
            showLongPressEditBadges = true,
            enTopRowUpFlickNumber = true
        )
        val yKey = layout.keys.first { (it.action as? KeyAction.CharKey)?.primary == "y" }
        assertEquals("6·進", yKey.subLabel)

        // Emoji injection must not split a contiguous EN block
        val withEn = listOf(
            CandidateItem(0, "猫", reading = ""),
            CandidateItem(1, "ねこ", reading = ""),
            CandidateItem(-20000, "cat", reading = "ねこ", annotation = "EN", isSynthetic = true),
            CandidateItem(-20001, "kitty", reading = "ねこ", annotation = "EN", isSynthetic = true),
            CandidateItem(2, "ネコ", reading = "")
        )
        val withEmoji = BracketAndEmojiHelper.injectEmojiCandidates("ねこ", withEn)
        val catIdx = withEmoji.indexOfFirst { it.value == "cat" }
        val kittyIdx = withEmoji.indexOfFirst { it.value == "kitty" }
        assertEquals(catIdx + 1, kittyIdx)
        assertTrue(withEmoji.any { it.value == "🐱" && it.isSynthetic })
    }

    @Test
    fun liveConversionAllowsMozcDateAnnotationAndBlocksMultiWordAsciiForwardPrediction() {
        val dateCand = LiveConversionHelper.selectLiveCandidate(
            preedit = "きょう",
            candidates = listOf(
                CandidateItem(0, "2026/12/24", reading = "", annotation = "今日の日付")
            ),
            preferAi = false
        )
        assertEquals("2026/12/24", dateCand?.value)

        val forwardAscii = LiveConversionHelper.selectLiveCandidate(
            preedit = "あぷり",
            candidates = listOf(
                CandidateItem(0, "App Store Download", reading = "")
            ),
            preferAi = false
        )
        assertEquals(null, forwardAscii)
    }

    @Test
    fun boundarySafeCursorMovementClampsEdgesSupports2dLinesAndPreservesColumn() {
        // Horizontal grapheme stepping clamps strictly at 0 and length (never escapes focus)
        val jpFlag = "\uD83C\uDDEF\uD83C\uDDF5"
        val sample = "あ${jpFlag}い" // UTF-16 length = 1 + 4 + 1 = 6
        assertEquals(1, InputConnectionController.advanceGraphemes(sample, 0, +1))
        assertEquals(5, InputConnectionController.advanceGraphemes(sample, 1, +1))
        assertEquals(6, InputConnectionController.advanceGraphemes(sample, 5, +1))
        assertEquals(6, InputConnectionController.advanceGraphemes(sample, 5, +99))
        assertEquals(0, InputConnectionController.advanceGraphemes(sample, 6, -99))
        assertEquals(1, InputConnectionController.advanceGraphemes(sample, 5, -1))

        // Vertical movement across explicit newline lines with sticky preferred column
        val multi = "あいうえおかきくけこ\nさし\nたちつてとなにぬねの"
        // Line 1 col 7 ("あいうえおかき|くけこ", offset = 7)
        val (down1, col1) = InputConnectionController.moveVerticallyInText(multi, pos = 7, dy = +1, preferredCol = -1, isMultiLine = true)
        assertEquals(7, col1)
        assertEquals(13, down1) // Line 2 end ("さし|", line2 starts at 11, len 2 -> offset 13)

        val (down2, col2) = InputConnectionController.moveVerticallyInText(multi, pos = down1, dy = +1, preferredCol = col1, isMultiLine = true)
        assertEquals(7, col2)
        assertEquals(21, down2) // Line 3 col 7 (line3 starts at 14, +7 -> offset 21)

        // Past last line stays clamped cleanly on line 3 (no focus escape)
        val (downClamped, _) = InputConnectionController.moveVerticallyInText(multi, pos = down2, dy = +1, preferredCol = col2, isMultiLine = true)
        assertEquals(down2, downClamped)

        // Back up to line 2 then line 1, and clamping on line 1
        val (up1, colU1) = InputConnectionController.moveVerticallyInText(multi, pos = down2, dy = -1, preferredCol = col2, isMultiLine = true)
        assertEquals(13, up1)
        val (up2, colU2) = InputConnectionController.moveVerticallyInText(multi, pos = up1, dy = -1, preferredCol = colU1, isMultiLine = true)
        assertEquals(7, up2)
        val (upClamped, _) = InputConnectionController.moveVerticallyInText(multi, pos = up2, dy = -1, preferredCol = colU2, isMultiLine = true)
        assertEquals(7, upClamped)

        // Single-line field without newlines is a safe no-op
        val (singleNoop, _) = InputConnectionController.moveVerticallyInText("あぷり", pos = 2, dy = +1, preferredCol = -1, isMultiLine = false)
        assertEquals(2, singleNoop)

        // Soft-wrapped long paragraph inside multi-line field steps smoothly up/down
        val wrapped = "あ".repeat(50)
        val (wrapUp, _) = InputConnectionController.moveVerticallyInText(wrapped, pos = 45, dy = -1, preferredCol = -1, isMultiLine = true, softWrapCols = 18)
        assertEquals(27, wrapUp)
        val (wrapDown, _) = InputConnectionController.moveVerticallyInText(wrapped, pos = 10, dy = +1, preferredCol = -1, isMultiLine = true, softWrapCols = 18)
        assertEquals(28, wrapDown)
    }

    @Test
    fun landscapeOrientationUsesQwertyRomajiAndIncludesChoonKey() {
        // Default settings preserve 12-key in portrait & QWERTY Romaji in landscape
        val defaults = ImeSettings()
        assertEquals(io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY, defaults.jaPortraitLayout)
        assertEquals(io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI, defaults.jaLandscapeLayout)

        // All 4 configurable (portrait, landscape) combinations resolve cleanly
        assertEquals(
            KeyboardInputMode.JA_QWERTY,
            MiniImeService.resolveJapaneseModeForOrientation(
                isLandscape = true,
                portraitLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY,
                landscapeLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI
            )
        )
        assertEquals(
            KeyboardInputMode.JA_12KEY,
            MiniImeService.resolveJapaneseModeForOrientation(
                isLandscape = false,
                portraitLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY,
                landscapeLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI
            )
        )
        assertEquals(
            KeyboardInputMode.JA_QWERTY,
            MiniImeService.resolveJapaneseModeForOrientation(
                isLandscape = false,
                portraitLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI,
                landscapeLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI
            )
        )
        assertEquals(
            KeyboardInputMode.JA_12KEY,
            MiniImeService.resolveJapaneseModeForOrientation(
                isLandscape = true,
                portraitLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI,
                landscapeLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY
            )
        )

        // Enum <-> KeyboardInputMode conversion and JSON backup round-trip
        assertEquals(
            io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY,
            io.github.miniime.keyboard.data.JapaneseKeyboardLayout.fromInputMode(KeyboardInputMode.JA_12KEY)
        )
        assertEquals(
            io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI,
            io.github.miniime.keyboard.data.JapaneseKeyboardLayout.fromInputMode(KeyboardInputMode.JA_QWERTY)
        )
        assertEquals(null, io.github.miniime.keyboard.data.JapaneseKeyboardLayout.fromInputMode(KeyboardInputMode.EN_QWERTY))

        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val customSettings = ImeSettings(
            jaPortraitLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI,
            jaLandscapeLayout = io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY
        )
        val decodedCustom = json.decodeFromString(
            ImeSettings.serializer(),
            json.encodeToString(ImeSettings.serializer(), customSettings)
        )
        assertEquals(io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI, decodedCustom.jaPortraitLayout)
        assertEquals(io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY, decodedCustom.jaLandscapeLayout)
        val decodedLegacy = json.decodeFromString(ImeSettings.serializer(), "{}")
        assertEquals(io.github.miniime.keyboard.data.JapaneseKeyboardLayout.TWELVE_KEY, decodedLegacy.jaPortraitLayout)
        assertEquals(io.github.miniime.keyboard.data.JapaneseKeyboardLayout.QWERTY_ROMAJI, decodedLegacy.jaLandscapeLayout)

        val jaQwerty = KeyboardLayouts.build(
            mode = KeyboardInputMode.JA_QWERTY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "日本語",
            showLongPressEditBadges = false,
            isComposing = true
        )
        val choonKey = jaQwerty.keys.firstOrNull { it.label == "ー" }
        assertNotNull(choonKey)
        assertEquals("-", (choonKey!!.action as KeyAction.CharKey).primary)
        val spaceKey = jaQwerty.keys.first { it.action is KeyAction.SpaceKey }
        assertEquals("変換", spaceKey.label)

        // Verify row 3 weights sum exactly to 10.0f
        val row3WeightSum = jaQwerty.keys.filter { it.row == 3 }.sumOf { it.weight.toDouble() }
        assertEquals(10.0, row3WeightSum, 0.001)
    }

    @Test
    fun liveConversionEditorDisplayReflectsAiWithoutFlickerForAppSendButton() {
        // Default keeps input field strictly Hiragana until Enter / keyboard close / deselect
        assertTrue(ImeSettings().liveConversionMirrorToEditor)
        val mozcGuess = CandidateItem(0, "アプリ", reading = "")
        val aiResult = CandidateItem(-30000, "アプリ", reading = "あぷり", annotation = "AI", isSynthetic = true)
        val bridge = CandidateItem(-31000, "今日h", reading = "きょうh", annotation = LiveConversionHelper.ANNOTATION_LIVE_BRIDGE, isSynthetic = true)

        // With AI enabled: before AI finishes (Mozc candidate only), editor stays Hiragana (zero flicker)
        assertEquals(
            "あぷり",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "あぷり",
                liveCandidate = mozcGuess,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true
            )
        )
        // Once AI finishes, editor receives converted AI text so app-side Send button sends "アプリ"!
        assertEquals(
            "アプリ",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "あぷり",
                liveCandidate = aiResult,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true,
                staleAiPreview = "アプリ"
            )
        )
        // While typing subsequent chars before next AI finishes, editor holds previous AI text (zero flicker!)
        assertEquals(
            "アプリ",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "あぷりをいれる",
                liveCandidate = null,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true,
                staleAiPreview = "アプリ"
            )
        )
        // Mid-preedit cursor split still switches back to Hiragana immediately even with staleAiPreview
        assertEquals(
            "あぷりをいれる",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "あぷりをいれる",
                liveCandidate = null,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = false,
                staleAiPreview = "アプリ"
            )
        )
        // With AI disabled (Mozc-only live conversion), Mozc exact match reflects into editor
        assertEquals(
            "アプリ",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "あぷり",
                liveCandidate = mozcGuess,
                applyLiveToEditor = true,
                aiEnabled = false,
                cursorAtEnd = true
            )
        )
        // Disabled toggle, mid-preedit split cursor, or Romaji bridge always stay Hiragana
        assertEquals(
            "あぷり",
            MiniImeService.resolveEditorComposingDisplayText("あぷり", aiResult, applyLiveToEditor = false, aiEnabled = true, cursorAtEnd = true)
        )
        assertEquals(
            "あぷり",
            MiniImeService.resolveEditorComposingDisplayText("あぷり", aiResult, applyLiveToEditor = true, aiEnabled = true, cursorAtEnd = false)
        )
        assertEquals(
            "きょうh",
            MiniImeService.resolveEditorComposingDisplayText("きょうh", bridge, applyLiveToEditor = true, aiEnabled = false, cursorAtEnd = true)
        )
    }

    @Test
    fun learningEngineSkipsLongSentencesAndHeavilyLearnsConciseWords() = runBlocking {
        val engine = LearningEngine(dao = null)
        val t0 = 1_700_000_000_000L

        // Long sentences & multi-clause / punctuated utterances are NOT learned
        assertFalse(LearningEngine.shouldLearnJapanese("きょうはてんきがいいのでこうえんにいく", "今日は天気がいいので公園に行く"))
        assertFalse(LearningEngine.shouldLearnJapanese("きょうはあめがふる", "今日は雨が降る"))
        assertFalse(LearningEngine.shouldLearnJapanese("ごはんをたべにいく", "ご飯を食べに行く"))
        assertFalse(LearningEngine.shouldLearnJapanese("きょうは、ありがとう", "今日は、ありがとう"))
        assertFalse(LearningEngine.shouldLearnJapanese("あしたもよろしくね！", "明日もよろしくね！"))

        // Concise words, loanwords, and proper nouns ARE learned with heavier weights
        assertTrue(LearningEngine.shouldLearnJapanese("はし", "橋"))
        assertTrue(LearningEngine.shouldLearnJapanese("にんてんどう", "Nintendo"))
        assertTrue(LearningEngine.shouldLearnJapanese("しんげきのきょじん", "進撃の巨人"))
        assertTrue(LearningEngine.shouldLearnJapanese("すくりーんしょっと", "screenshot"))
        assertEquals(3, LearningEngine.computeWordLearningWeight("はし", "橋"))
        assertEquals(2, LearningEngine.computeWordLearningWeight("すたーばっくす", "Starbucks"))
        assertEquals(4, LearningEngine.computeWordLearningWeight("はし", "橋", wasCorrection = true))

        // Long sentence returns false and is not stored
        assertFalse(engine.recordJapaneseConversion("きょうはてんきがいいのでこうえんにいく", "今日は天気がいいので公園に行く", nowMs = t0))
        val longRes = engine.rerankJapaneseCandidates(
            "きょうはてんきがいいのでこうえんにいく",
            "",
            listOf(CandidateItem(0, "今日は天気がいいので公演に行く", reading = "")),
            nowMs = t0 + 100L
        )
        assertFalse(longRes.any { it.value == "今日は天気がいいので公園に行く" })

        // Choosing a concise word twice (2 * 3 = 6 weighted uses) promotes it strongly ahead of generic AI!
        assertTrue(engine.recordJapaneseConversion("にんてんどう", "Nintendo", wasCorrection = false, nowMs = t0))
        assertTrue(engine.recordJapaneseConversion("にんてんどう", "Nintendo", wasCorrection = false, nowMs = t0 + 100L))
        val withAi = listOf(
            CandidateItem(-30000, "任天堂", reading = "にんてんどう", annotation = "AI", isSynthetic = true),
            CandidateItem(-20001, "Nintendo", reading = "にんてんどう", annotation = "EN", isSynthetic = true)
        )
        val boosted = engine.rerankJapaneseCandidates("にんてんどう", "", withAi, nowMs = t0 + 500L)
        assertEquals("Nintendo", boosted[0].value)
        assertEquals("任天堂", boosted[1].value)

        // Shorter words score higher than long phrases at equal useCount
        val wordScore = LearningEngine.computeScore(3, 0, t0, t0 + 1000L, isBigramMatch = false, readingLength = 4)
        val longScore = LearningEngine.computeScore(3, 0, t0, t0 + 1000L, isBigramMatch = false, readingLength = 14)
        assertTrue(wordScore > longScore * 1.5)
    }

    @Test
    fun zenzV35FilenameDetectionAndPromptFormatMatchSpec() {
        assertEquals(ZenzaiPromptFormat.V3, ZenzaiPromptFormatter.detectFormatFromFilename("zenz-v3.5-xsmall-Q8_0.gguf"))
        assertEquals(ZenzaiPromptFormat.V3, ZenzaiPromptFormatter.detectFormatFromFilename("ggml-model-Q8_0.gguf"))
        assertEquals(ZenzaiPromptFormat.V3, ZenzaiPromptFormatter.detectFormatFromFilename("zenz-hc4-xsmall.gguf"))
        assertEquals(ZenzaiPromptFormat.SWEET_ZENZ, ZenzaiPromptFormatter.detectFormatFromFilename("sweet-zenz-v1.2-xsmall-Q8_0.gguf"))

        assertEquals(
            "\uEE00キョウトデハタラク\uEE01",
            ZenzaiPromptFormatter.buildPrompt(
                preedit = "きょうとではたらく",
                leftContext = "",
                format = ZenzaiPromptFormat.V3
            )
        )
        assertEquals(
            "\uEE02今日は天気がいいので\uEE00コウエンニサンポニイキタイ\uEE01",
            ZenzaiPromptFormatter.buildPrompt(
                preedit = "こうえんにさんぽにいきたい",
                leftContext = "今日は天気がいいので",
                format = ZenzaiPromptFormat.V3
            )
        )
    }

    @Test
    fun mirrorOnlyOptimizationAffectsOnlyMirrorOnAndProtectsMirrorOff() {
        // Proposal 4: Mirror OFF preserves configured debounce verbatim (even on punctuation!)
        assertEquals(140L, MiniImeService.resolveAiDebounceMs(140, mirrorModeActive = false, preedit = "きょうは"))
        assertEquals(140L, MiniImeService.resolveAiDebounceMs(140, mirrorModeActive = false, preedit = "きょうは。"))

        // Proposal 4: Mirror ON fires 0ms on sentence punctuation and caps normal debounce to <=70ms
        assertEquals(0L, MiniImeService.resolveAiDebounceMs(140, mirrorModeActive = true, preedit = "きょうは。"))
        assertEquals(0L, MiniImeService.resolveAiDebounceMs(140, mirrorModeActive = true, preedit = "ほんとう？"))
        assertEquals(0L, MiniImeService.resolveAiDebounceMs(140, mirrorModeActive = true, preedit = "すごーい！"))
        assertEquals(70L, MiniImeService.resolveAiDebounceMs(140, mirrorModeActive = true, preedit = "きょうは"))
        assertEquals(50L, MiniImeService.resolveAiDebounceMs(50, mirrorModeActive = true, preedit = "きょうは"))

        // Proposal 1: Mirror editor settle delay separates editor rewrite from background inference
        assertEquals(280L, MiniImeService.resolveMirrorEditorSettleMs(280, "きょうとではたらく"))
        assertEquals(0L, MiniImeService.resolveMirrorEditorSettleMs(280, "きょうとではたらく。"))
        // Fast model (zenz-v3.5 finished at 95ms) waits remaining 185ms so continuous typing never flickers
        assertEquals(185L, MiniImeService.computeRemainingMirrorDelayMs(settleMs = 280L, elapsedSinceEditMs = 95L))
        // Slower model (sweet-zenz-small finished at 320ms) flushes IMMEDIATELY (0ms extra wait!)
        assertEquals(0L, MiniImeService.computeRemainingMirrorDelayMs(settleMs = 280L, elapsedSinceEditMs = 320L))

        // Proposal 2: Mirror Enter fallback prefers AI, falls back to exact Mozc candidate, avoids raw Hiragana
        val mozcOnly = listOf(
            CandidateItem(0, "公園に散歩", reading = ""),
            CandidateItem(1, "こうえんにさんぽ", reading = "")
        )
        assertEquals("公園に散歩", MiniImeService.selectMirrorEnterFallbackCandidate("こうえんにさんぽ", mozcOnly)?.value)
        val withAi = listOf(
            CandidateItem(-30000, "公園に散歩", reading = "こうえんにさんぽ", annotation = "AI", isSynthetic = true),
            CandidateItem(0, "講演に散歩", reading = "")
        )
        assertEquals("公園に散歩", MiniImeService.selectMirrorEnterFallbackCandidate("こうえんにさんぽ", withAi)?.value)
        val rawOnly = listOf(CandidateItem(0, "あいう", reading = ""))
        assertEquals(null, MiniImeService.selectMirrorEnterFallbackCandidate("あいう", rawOnly))

        // Settings sanitizer clamps liveMirrorSettleDelayMs cleanly to 0..600
        assertEquals(0, SettingsRepository.sanitize(ImeSettings(liveMirrorSettleDelayMs = -100)).liveMirrorSettleDelayMs)
        assertEquals(600, SettingsRepository.sanitize(ImeSettings(liveMirrorSettleDelayMs = 2000)).liveMirrorSettleDelayMs)
        // English candidate selection defaults to NOT inserting trailing spaces automatically
        assertFalse(ImeSettings().englishAutoSpaceAfterWord)

        // Single-character preedits (e.g. "あ", "。") must NEVER be auto-converted in Mirror ON mode
        assertEquals(
            null,
            MiniImeService.selectMirrorEnterFallbackCandidate(
                "あ",
                listOf(CandidateItem(0, "ア", reading = ""), CandidateItem(1, "亜", reading = ""))
            )
        )
        assertEquals(
            null,
            MiniImeService.selectMirrorEnterFallbackCandidate(
                "。",
                listOf(CandidateItem(0, "．", reading = ""), CandidateItem(1, "。", reading = ""))
            )
        )
        assertEquals(
            "あ",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "あ",
                liveCandidate = CandidateItem(0, "ア", reading = ""),
                applyLiveToEditor = true,
                aiEnabled = false,
                cursorAtEnd = true
            )
        )
        assertEquals(
            "。",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "。",
                liveCandidate = CandidateItem(-30000, "．", reading = "。", annotation = "AI", isSynthetic = true),
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true
            )
        )

        // Numpad layout has +, -, *, / stacked on col 0 above あa, and `,` in row 3 col 1
        val numpad = KeyboardLayouts.build(
            mode = KeyboardInputMode.NUMPAD,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "",
            showLongPressEditBadges = false
        )
        val leftOps = numpad.keys.filter { it.colStartWeight == 0f && it.rowStart < 3f }.map { it.label }
        assertEquals(listOf("+", "-", "*", "/"), leftOps)
        val commaAtOldSlashSpot = numpad.keys.firstOrNull { it.row == 3 && it.colStartWeight == 1f }
        assertEquals(",", commaAtOldSlashSpot?.label)
    }

    @Test
    fun auditV2MirrorSuffixPreservationZenzaiPromptsAndSurrogateSafety() {
        // B-02: Mirror ON appends unmirrored trailing Hiragana suffix while keeping confirmed AI prefix intact
        assertEquals(
            "今日はいいてんき",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "きょうはいいてんき",
                liveCandidate = null,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true,
                staleAiPreview = "今日は",
                staleAiPreedit = "きょうは"
            )
        )

        // B-14: Symmetric chōon expansion preserves "ようよう" -> "ヨーヨー" without chopping to "ヨー"
        assertEquals("ヨーヨー", ZenzaiPromptFormatter.cleanOutput("ヨーヨー", "ようよう"))
        assertEquals("とうきょう", ZenzaiPromptFormatter.cleanOutput("とうきょう", "とうきょう"))

        // B-07: Trailing Romaji 'n' after Kana normalizes to 'ン' in prompt, while non-'n' consonants are flagged pending
        assertEquals(
            "\uEE00ニホン\uEE01",
            ZenzaiPromptFormatter.buildPrompt(preedit = "にほn", leftContext = "", format = ZenzaiPromptFormat.V3)
        )
        assertTrue(ZenzaiPromptFormatter.hasPendingNonNRomajiSuffix("きょうk"))
        assertFalse(ZenzaiPromptFormatter.hasPendingNonNRomajiSuffix("にほn"))
        assertFalse(ZenzaiPromptFormatter.hasPendingNonNRomajiSuffix("にほん"))

        // B-14: Surrogate-safe slicing never splits UTF-16 emoji surrogate pairs
        val withEmoji = "a\uD83D\uDE00b" // len 4: 'a', hi, lo, 'b'
        val head2 = ZenzaiPromptFormatter.takeSurrogateSafe(withEmoji, 2)
        assertEquals("a", head2)
        assertFalse(Character.isHighSurrogate(head2.last()))
        val tail2 = ZenzaiPromptFormatter.takeLastSurrogateSafe(withEmoji, 2)
        assertEquals("b", tail2)
        assertFalse(Character.isLowSurrogate(tail2.first()))

        // B-13: stripComposingSuffix respects surrogate boundaries
        val stripped = InputConnectionController.stripComposingSuffix(
            rawBeforeCursor = "X\uD83D\uDE00Yあいう",
            composingText = "あいう",
            maxChars = 2
        )
        assertEquals("Y", stripped)
        assertFalse(Character.isLowSurrogate(stripped.first()))

        // Verify updated public-release default settings
        val defaults = ImeSettings()
        assertTrue(defaults.jaFlickOnly)
        assertEquals(23f, defaults.flickSensitivityDp, 0.001f)
        assertFalse(defaults.englishAutoCapitalize)
        assertEquals(3, defaults.aiThreads)
        assertFalse(defaults.spacebarTrackpadHorizontal)
        assertFalse(defaults.backspaceSwipeDeleteWord)
        assertEquals(0xFF3B82F6L, defaults.flickIndicatorColorArgb)
        assertEquals(0.50f, defaults.flickIndicatorLengthRatio, 0.001f)
        assertFalse(defaults.showCharKeyPopup)
    }

    @Test
    fun auditV2EnglishContractionsSafeShortAutocorrectAndSuppression() {
        val en = EnglishPredictionEngine()
        // Use a minimal word set missing "am" / "put" / "man" to verify short-word deletion guard
        en.loadWordListForTest(listOf("a", "an", "but", "the", "sad", "want", "hello", "world", "don't", "it's", "I'm"))

        // B-06: Short 2-3 letter words must NOT be destructively autocorrected by arbitrary 1-char deletion/substitution
        en.appendChar("a"); en.appendChar("m")
        assertEquals("am ", en.commitOnSeparator(" ", autoCorrect = true, incognito = false).committedText)

        en.appendChar("m"); en.appendChar("a"); en.appendChar("n")
        assertEquals("man ", en.commitOnSeparator(" ", autoCorrect = true, incognito = false).committedText)

        // Adjacent transposition ("teh" -> "the") still works safely
        en.appendChar("t"); en.appendChar("e"); en.appendChar("h")
        val tehRes = en.commitOnSeparator(" ", autoCorrect = true, incognito = false)
        assertEquals("the ", tehRes.committedText)

        // Contractions & pronoun capitalization work cleanly
        assertEquals("I", en.suggest("i", maxCount = 3).first())
        assertTrue(en.suggest("dont", maxCount = 4).contains("don't"))
        assertTrue(en.suggest("im", maxCount = 4).contains("I'm"))
        en.appendChar("i")
        assertEquals("I ", en.commitOnSeparator(" ", autoCorrect = true, incognito = false).committedText)

        // Suppression predicate blocks forgotten words from suggestions
        en.suppressionPredicate = { word -> word.equals("hello", ignoreCase = true) }
        assertFalse(en.suggest("hel", maxCount = 5).any { it.equals("hello", ignoreCase = true) })

        // Verify expanded asset dictionary exists and includes common words/contractions
        val dictFile = java.io.File("src/main/assets/en_words.txt")
        if (dictFile.exists()) {
            val words = dictFile.readLines().map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
            assertTrue("Expected >= 5000 unique English words, got ${words.size}", words.size >= 5000)
            for (required in listOf("am", "put", "said", "went", "don't", "it's", "i'm", "can't")) {
                assertTrue("Missing essential word '$required' in en_words.txt", required in words)
            }
        }
    }

    @Test
    fun auditV2LearningZeroQueryRecoveryAndCompoundNounFiltering() = runBlocking {
        val engine = LearningEngine(dao = null)
        val t0 = 1_700_000_000_000L

        // UX-08: Compound nouns containing "たい" or leading "から" MUST be learned (no false sentence rejection)
        assertTrue(LearningEngine.shouldLearnJapanese("たいやきやさん", "たい焼き屋さん"))
        assertTrue(LearningEngine.shouldLearnJapanese("からあげていしょく", "から揚げ定食"))
        assertFalse(LearningEngine.shouldLearnJapanese("おそいからかえりたい", "遅いから帰りたい"))

        // B-04: Zero-query suggestion retains reading; re-selecting clears BOTH (reading, value) and global ("", value) suppressions
        engine.recordJapaneseConversion("おはよう", "おはようございます", prevContext = "朝", nowMs = t0)
        val zq = engine.getZeroQueryNextWords("朝", limit = 4, nowMs = t0 + 100L)
        assertTrue(zq.any { it.value == "おはようございます" && it.reading == "おはよう" })

        // Simulate global empty-reading suppression (e.g. legacy forgotten zero-query)
        engine.forgetCandidate("", "おはようございます", LearningEngine.LANG_JA, suppress = true, nowMs = t0 + 200L)
        assertTrue(engine.isSuppressed("おはよう", "おはようございます"))
        // Manually picking the word again clears BOTH reading-scoped and global suppression!
        engine.recordJapaneseConversion("おはよう", "おはようございます", prevContext = "朝", nowMs = t0 + 300L)
        assertFalse(engine.isSuppressed("おはよう", "おはようございます"))
        assertFalse(engine.isSuppressed("", "おはようございます"))
    }

    @Test
    fun auditV2GboardZipImportKatakanaNormalizationSinglePassLoanwordAndQwertyLayout() {
        // B-15: Gboard .zip PersonalDictionary import + locale column + Katakana reading normalization
        val gboardContent = buildString {
            appendLine("# Gboard Dictionary version:1")
            appendLine("テスト\t試験\tja-JP")
            appendLine("めあど\tuser@example.com\tja-JP\t短縮よみ")
            appendLine("\tKubernetes\ten-US")
        }
        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("dictionary.txt"))
                zos.write(gboardContent.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }.toByteArray()

        val parsed = TsvDictionaryCodec.parseTsv(ByteArrayInputStream(zipBytes))
        assertEquals(3, parsed.size)
        assertEquals("てすと", parsed[0].reading)
        assertEquals("試験", parsed[0].word)
        assertEquals("名詞", parsed[0].pos)
        assertEquals("めあど", parsed[1].reading)
        assertEquals("短縮よみ", parsed[1].pos)
        assertEquals("kubernetes", parsed[2].reading)
        assertEquals("Kubernetes", parsed[2].word)

        // P-06: Single-pass normalizeLoanReading preserves all variant mappings
        assertEquals("さーば", JapaneseEnglishCandidateHelper.normalizeLoanReading("サーバー"))
        assertEquals("びでお", JapaneseEnglishCandidateHelper.normalizeLoanReading("ゔぃでお"))
        assertEquals("へっどほん", JapaneseEnglishCandidateHelper.normalizeLoanReading("ヘッドフォン"))
        assertEquals("へっどほん", JapaneseEnglishCandidateHelper.normalizeLoanReading("へっどふおん"))
        assertEquals("こんぴゅーた", JapaneseEnglishCandidateHelper.normalizeLoanReading("コンピューター"))

        // P-01: O(L) grapheme stepping works accurately on large mixed Japanese + emoji documents
        val jpFlag = "\uD83C\uDDEF\uD83C\uDDF5"
        val bigText = "あいうえお".repeat(400) + jpFlag + "かきくけこ"
        assertEquals(2006, InputConnectionController.countGraphemes(bigText))
        assertEquals(2004, InputConnectionController.advanceGraphemes(bigText, 2000, +1))
        assertEquals(2000, InputConnectionController.advanceGraphemes(bigText, 2004, -1))

        // B-08 & UX-07: LayoutGrid carries mode + isComposing, and JA_QWERTY supports top-row up-flick digits
        val jaQwerty = KeyboardLayouts.build(
            mode = KeyboardInputMode.JA_QWERTY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "日本語",
            showLongPressEditBadges = false,
            isComposing = true,
            enTopRowUpFlickNumber = true
        )
        assertEquals(KeyboardInputMode.JA_QWERTY, jaQwerty.mode)
        assertTrue(jaQwerty.isComposing)
        val qKey = jaQwerty.keys.first { (it.action as? KeyAction.CharKey)?.primary == "q" }
        assertEquals("1", (qKey.action as KeyAction.CharKey).upFlick)
    }

    @Test
    fun cautiousLiveConversionLearningThresholdsOverridesAndGuardsMatchSpec() = runBlocking {
        val engine = LearningEngine(dao = null)
        val t0 = 1_700_000_000_000L

        // Default toggle is ON
        assertTrue(ImeSettings().liveConversionLearningEnabled)

        // 1. Correction learning requires >= 2 manual corrections (cautious threshold)
        engine.recordJapaneseConversion("はし", "橋", wasCorrection = true, nowMs = t0)
        assertEquals(null, engine.getPreferredLiveConversion("はし", nowMs = t0 + 100L))
        engine.recordJapaneseConversion("はし", "橋", wasCorrection = true, nowMs = t0 + 200L)
        assertEquals("橋", engine.getPreferredLiveConversion("はし", nowMs = t0 + 300L))

        // Exact reading match only: longer sentence containing "はし" returns null (delegated to AI)
        assertEquals(null, engine.getPreferredLiveConversion("きょうははしをわたる", nowMs = t0 + 300L))

        // Two-tier LiveConversionHelper honors learned preference with ANNOTATION_LIVE_LEARNED
        val twoTierWithAi = listOf(
            CandidateItem(-30000, "箸", reading = "はし", annotation = "AI", isSynthetic = true),
            CandidateItem(0, "橋", reading = ""),
            CandidateItem(1, "はし", reading = "")
        )
        val livePicked = LiveConversionHelper.selectLiveCandidate(
            preedit = "はし",
            candidates = twoTierWithAi,
            preferAi = true,
            preferredCorrectionValue = "橋",
            strictAiOnly = true
        )
        assertEquals("橋", livePicked?.value)
        assertEquals(LiveConversionHelper.ANNOTATION_LIVE_LEARNED, livePicked?.annotation)
        assertEquals(
            "橋",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "はし",
                liveCandidate = livePicked,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true
            )
        )

        // 2. Switching away requires 2 manual re-selections (1st softens, 2nd switches cleanly)
        engine.recordLiveOverride("はし", "橋")
        engine.recordJapaneseConversion("はし", "箸", wasCorrection = true, nowMs = t0 + 400L)
        assertEquals("橋", engine.getPreferredLiveConversion("はし", nowMs = t0 + 500L))

        engine.recordLiveOverride("はし", "橋")
        engine.recordJapaneseConversion("はし", "箸", wasCorrection = true, nowMs = t0 + 600L)
        assertEquals("箸", engine.getPreferredLiveConversion("はし", nowMs = t0 + 700L))

        // Long-press forget immediately removes live conversion preference in 1 step
        engine.forgetCandidate("はし", "箸", LearningEngine.LANG_JA, suppress = true, nowMs = t0 + 800L)
        assertEquals(null, engine.getPreferredLiveConversion("はし", nowMs = t0 + 900L))

        // 3. Regular word learning thresholds:
        //    - 2..4 chars (short standalone, weight 3/pick): >= 2 picks (useCount >= 6)
        engine.recordJapaneseConversion("おけ", "OK", wasCorrection = false, nowMs = t0 + 950L)
        assertEquals(null, engine.getPreferredLiveConversion("おけ", nowMs = t0 + 960L))
        engine.recordJapaneseConversion("おけ", "OK", wasCorrection = false, nowMs = t0 + 970L)
        assertEquals("OK", engine.getPreferredLiveConversion("おけ", nowMs = t0 + 980L))

        engine.recordJapaneseConversion("おおきい", "大きい", wasCorrection = false, nowMs = t0 + 985L)
        assertEquals(null, engine.getPreferredLiveConversion("おおきい", nowMs = t0 + 990L))
        engine.recordJapaneseConversion("おおきい", "大きい", wasCorrection = false, nowMs = t0 + 992L)
        assertEquals("大きい", engine.getPreferredLiveConversion("おおきい", nowMs = t0 + 995L))

        //    - 5..6 chars (weight 3/pick): >= 3 picks (useCount >= 9)
        engine.recordJapaneseConversion("にんてんどう", "Nintendo", wasCorrection = false, nowMs = t0 + 1000L)
        engine.recordJapaneseConversion("にんてんどう", "Nintendo", wasCorrection = false, nowMs = t0 + 1100L)
        assertEquals(null, engine.getPreferredLiveConversion("にんてんどう", nowMs = t0 + 1200L))
        engine.recordJapaneseConversion("にんてんどう", "Nintendo", wasCorrection = false, nowMs = t0 + 1300L)
        assertEquals("Nintendo", engine.getPreferredLiveConversion("にんてんどう", nowMs = t0 + 1400L))

        //    - 7..10 chars (weight 2/pick): >= 4 picks (useCount >= 8)
        repeat(3) { i ->
            engine.recordJapaneseConversion("すくりーんしょっと", "screenshot", wasCorrection = false, nowMs = t0 + 2000L + i * 100L)
        }
        assertEquals(null, engine.getPreferredLiveConversion("すくりーんしょっと", nowMs = t0 + 2500L))
        engine.recordJapaneseConversion("すくりーんしょっと", "screenshot", wasCorrection = false, nowMs = t0 + 2600L)
        assertEquals("screenshot", engine.getPreferredLiveConversion("すくりーんしょっと", nowMs = t0 + 2700L))

        // 4. Safety guards: 1-char readings, emoji-only values, and passive raw Hiragana NEVER hijack live conversion
        repeat(5) { i ->
            engine.recordJapaneseConversion("き", "木", wasCorrection = true, nowMs = t0 + 3000L + i * 100L)
            engine.recordJapaneseConversion("ねこ", "🐱", wasCorrection = true, nowMs = t0 + 4000L + i * 100L)
            engine.recordJapaneseConversion("てすと", "てすと", wasCorrection = false, nowMs = t0 + 5000L + i * 100L)
        }
        assertEquals(null, engine.getPreferredLiveConversion("き", nowMs = t0 + 6000L))
        assertEquals(null, engine.getPreferredLiveConversion("ねこ", nowMs = t0 + 6000L))
        assertEquals(null, engine.getPreferredLiveConversion("てすと", nowMs = t0 + 6000L))
    }

    @Test
    fun shortStandaloneExplicitHiraganaLearningOverridesAiCautiouslyAndRevertsCleanly() = runBlocking {
        val engine = LearningEngine(dao = null)
        val t0 = 1_700_000_100_000L

        // Passive raw Hiragana is always blocked; explicit Hiragana correction is allowed ONLY for 2..4 chars
        assertFalse(LearningEngine.isValidCorrectionTarget("うん", "うん", "運", allowExplicitHiragana = false))
        assertTrue(LearningEngine.isValidCorrectionTarget("うん", "うん", "運", allowExplicitHiragana = true))
        assertTrue(LearningEngine.isValidCorrectionTarget("はい", "はい", "肺", allowExplicitHiragana = true))
        assertTrue(LearningEngine.isValidCorrectionTarget("まじで", "まじで", "本気で", allowExplicitHiragana = true))
        assertTrue(LearningEngine.isValidCorrectionTarget("おおきい", "おおきい", "大きい", allowExplicitHiragana = true))
        assertFalse(LearningEngine.isValidCorrectionTarget("ありがとう", "ありがとう", "有難う", allowExplicitHiragana = true))
        assertFalse(LearningEngine.isValidCorrectionTarget("う", "う", "鵜", allowExplicitHiragana = true))

        // Even 5 passive raw-Hiragana Enter commits (wasCorrection=false) NEVER lock "うん" in Live Conversion
        repeat(5) { i ->
            engine.recordJapaneseConversion("うん", "うん", wasCorrection = false, nowMs = t0 + i * 50L)
        }
        assertEquals(null, engine.getPreferredLiveConversion("うん", nowMs = t0 + 500L))

        // 1st explicit correction over AI "運": still cautious in Live Conversion (needs 2),
        // but already lifts "うん" to #1 in candidate reranking for effortless 2nd tap
        engine.recordJapaneseConversion("うん", "うん", wasCorrection = true, nowMs = t0 + 600L)
        assertEquals(null, engine.getPreferredLiveConversion("うん", nowMs = t0 + 650L))
        val unCandidates = listOf(
            CandidateItem(-30000, "運", reading = "うん", annotation = "AI", isSynthetic = true),
            CandidateItem(0, "うん", reading = "")
        )
        val rerankedAfterFirst = engine.rerankJapaneseCandidates("うん", "", unCandidates, nowMs = t0 + 660L)
        assertEquals("うん", rerankedAfterFirst.first().value)

        // 2nd explicit correction: Live Conversion now keeps "うん" as Hiragana & overrides AI "運"
        engine.recordJapaneseConversion("うん", "うん", wasCorrection = true, nowMs = t0 + 700L)
        assertEquals("うん", engine.getPreferredLiveConversion("うん", nowMs = t0 + 750L))

        // Exact reading match only: never affects compound words or longer sentences
        assertEquals(null, engine.getPreferredLiveConversion("うんてん", nowMs = t0 + 750L))
        assertEquals(null, engine.getPreferredLiveConversion("きょうはうんがいい", nowMs = t0 + 750L))

        // LiveConversionHelper returns ANNOTATION_LIVE_LEARNED ("うん"), blocking AI "運" in both 2-tier and mirror mode
        val livePicked = LiveConversionHelper.selectLiveCandidate(
            preedit = "うん",
            candidates = unCandidates,
            preferAi = true,
            preferredCorrectionValue = "うん",
            strictAiOnly = true
        )
        assertEquals("うん", livePicked?.value)
        assertEquals(LiveConversionHelper.ANNOTATION_LIVE_LEARNED, livePicked?.annotation)
        assertEquals(
            "うん",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "うん",
                liveCandidate = livePicked,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true
            )
        )

        // Overriding learned Hiragana "うん" back to "運": 1st tap keeps "うん" (1 exception), 2nd tap switches cleanly
        engine.recordLiveOverride("うん", "うん")
        engine.recordJapaneseConversion("うん", "運", wasCorrection = true, nowMs = t0 + 800L)
        assertEquals("うん", engine.getPreferredLiveConversion("うん", nowMs = t0 + 850L))

        engine.recordLiveOverride("うん", "うん")
        engine.recordJapaneseConversion("うん", "運", wasCorrection = true, nowMs = t0 + 900L)
        assertEquals("運", engine.getPreferredLiveConversion("うん", nowMs = t0 + 950L))

        // 5-char reading with explicit Hiragana correction is still blocked from Live Conversion Hiragana lock
        repeat(3) { i ->
            engine.recordJapaneseConversion("ありがとう", "ありがとう", wasCorrection = true, nowMs = t0 + 1000L + i * 50L)
        }
        assertEquals(null, engine.getPreferredLiveConversion("ありがとう", nowMs = t0 + 1300L))
    }

    @Test
    fun allEnterKeyActionLabelsAlwaysResolveToMonotoneIconsAcrossModes() {
        val expectedIcons = mapOf(
            "検索" to R.drawable.ic_ime_search,
            "移動" to R.drawable.ic_ime_go,
            "送信" to R.drawable.ic_ime_send,
            "次へ" to R.drawable.ic_ime_tab,
            "前へ" to R.drawable.ic_ime_previous,
            "完了" to R.drawable.ic_ime_done,
            "↵" to R.drawable.ic_ime_enter,
            "不明ラベル" to R.drawable.ic_ime_enter
        )
        for ((label, expectedIcon) in expectedIcons) {
            assertEquals(expectedIcon, KeyboardLayouts.resolveEnterIcon(label))
            for (mode in KeyboardInputMode.entries) {
                val grid = KeyboardLayouts.build(
                    mode = mode,
                    shiftState = ShiftState.OFF,
                    symbolsPage = 0,
                    enterLabel = label,
                    spaceLabel = "空白",
                    showLongPressEditBadges = false
                )
                val enterKey = grid.keys.first { it.action == KeyAction.EnterKey }
                assertEquals(
                    "Mode $mode with enterLabel='$label' must render icon",
                    expectedIcon,
                    enterKey.iconRes
                )
            }
        }
    }

    @Test
    fun liveMirrorSegmentHelperPartiallyUnconvertsTailAndSnapshotsWithoutRevertingWholeSentence() {
        // 1. Anchor alignment with repeated Hiragana ("はははげんき" -> "母は元気") picks proportional match
        val hahaSegs = LiveMirrorSegmentHelper.alignReadingAndSurface("はははげんき", "母は元気")
        assertEquals(
            listOf("はは" to "母", "は" to "は", "げんき" to "元気"),
            hahaSegs.map { it.reading to it.surface }
        )

        // 2. Trailing Hiragana BS ("今日は天気がいい" -> BS -> "今日は天気がい") keeps entire front converted
        val weatherSegs = LiveMirrorSegmentHelper.buildRefinedSegments("きょうはてんきがいい", "今日は天気がいい")
        val afterTailHiraBs = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうはてんきがいい",
            oldSegments = weatherSegs,
            newPreedit = "きょうはてんきがい",
            newCursor = 9
        )
        assertEquals("今日は天気がい", afterTailHiraBs.displayText)
        assertEquals(7, afterTailHiraBs.displayCursor)
        assertFalse(afterTailHiraBs.isFullyConverted)

        // 3. Trailing Kanji word BS ("今日はいい天気" -> BS -> "今日はいいてん" -> BS -> "今日はいいて")
        val snapshots = mapOf(
            "きょうは" to "今日は",
            "きょうはいい" to "今日はいい",
            "きょうはいいてんき" to "今日はいい天気",
            "きょうはいいてんきだ" to "今日はいい天気だ"
        )
        val segs1 = LiveMirrorSegmentHelper.buildRefinedSegments("きょうはいいてんき", "今日はいい天気", snapshots)
        assertEquals(
            listOf("きょう" to "今日", "はいい" to "はいい", "てんき" to "天気"),
            segs1.map { it.reading to it.surface }
        )
        val bs1 = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうはいいてんき",
            oldSegments = segs1,
            newPreedit = "きょうはいいてん",
            newCursor = 8,
            snapshots = snapshots
        )
        assertEquals("今日はいいてん", bs1.displayText)
        assertEquals(7, bs1.displayCursor)
        assertFalse(bs1.isFullyConverted)

        val bs2 = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうはいいてん",
            oldSegments = bs1.updatedSegments,
            newPreedit = "きょうはいいて",
            newCursor = 7,
            snapshots = snapshots
        )
        assertEquals("今日はいいて", bs2.displayText)
        assertFalse(bs2.isFullyConverted)

        val bs3 = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうはいいて",
            oldSegments = bs2.updatedSegments,
            newPreedit = "きょうはいい",
            newCursor = 6,
            snapshots = snapshots
        )
        assertEquals("今日はいい", bs3.displayText)
        assertTrue(bs3.isFullyConverted)

        // 4. Exact snapshot hit for compound nouns without Hiragana boundaries ("東京都" -> BS -> "東京")
        val compoundSnaps = mapOf("とうきょう" to "東京", "とうきょうと" to "東京都")
        val tokyoSegs = LiveMirrorSegmentHelper.buildRefinedSegments("とうきょうと", "東京都", compoundSnaps)
        assertEquals(listOf("とうきょう" to "東京", "と" to "都"), tokyoSegs.map { it.reading to it.surface })
        val tokyoBs = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "とうきょうと",
            oldSegments = tokyoSegs,
            newPreedit = "とうきょう",
            newCursor = 5,
            snapshots = compoundSnaps
        )
        assertEquals("東京", tokyoBs.displayText)
        assertTrue(tokyoBs.isFullyConverted)

        // 5. Dakuten mutation on tail word keeps prefix converted ("今日は橋" -> ゛ -> "今日ははじ")
        val hashiSegs = LiveMirrorSegmentHelper.buildRefinedSegments("きょうははし", "今日は橋")
        val dakutenEdit = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうははし",
            oldSegments = hashiSegs,
            newPreedit = "きょうははじ",
            newCursor = 6
        )
        assertEquals("今日ははじ", dakutenEdit.displayText)
    }

    @Test
    fun liveMirrorMidCursorNavigationEditAndBackspaceTimingWorkAccurately() {
        val segs = LiveMirrorSegmentHelper.buildRefinedSegments("きょうはいいてんき", "今日はいい天気")

        // Moving cursor inside "今日" (reading idx 2: きょ|うはいい天気) unconverts ONLY "今日", keeping "はいい天気"
        val cursorInFirst = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうはいいてんき",
            oldSegments = segs,
            newPreedit = "きょうはいいてんき",
            newCursor = 2
        )
        assertEquals("きょうはいい天気", cursorInFirst.displayText)
        assertEquals(2, cursorInFirst.displayCursor)
        assertEquals(segs, cursorInFirst.updatedSegments)

        // Moving cursor out to boundary (idx 3: 今日|はいい天気) restores "今日" automatically
        val cursorAtBoundary = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうはいいてんき",
            oldSegments = cursorInFirst.updatedSegments,
            newPreedit = "きょうはいいてんき",
            newCursor = 3
        )
        assertEquals("今日はいい天気", cursorAtBoundary.displayText)
        assertEquals(2, cursorAtBoundary.displayCursor)

        // Deleting & inserting inside "今日" ("きょ|うはいい天気" -> BS -> "き|うはいい天気" -> insert の -> "きの|うはいい天気")
        val midBs = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きょうはいいてんき",
            oldSegments = segs,
            newPreedit = "きうはいいてんき",
            newCursor = 1
        )
        assertEquals("きうはいい天気", midBs.displayText)
        assertEquals(1, midBs.displayCursor)

        val midInsert = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = "きうはいいてんき",
            oldSegments = midBs.updatedSegments,
            newPreedit = "きのうはいいてんき",
            newCursor = 2
        )
        assertEquals("きのうはいい天気", midInsert.displayText)
        assertEquals(2, midInsert.displayCursor)

        // Backspace settle delay extends to at least 550ms (~500-600ms) while preserving normal speed otherwise
        assertEquals(
            MiniImeService.MIRROR_BACKSPACE_SETTLE_DELAY_MS,
            MiniImeService.resolveMirrorEditorSettleMs(220, "きょうはいいてん", afterBackspace = true)
        )
        assertEquals(
            600L,
            MiniImeService.resolveMirrorEditorSettleMs(600, "きょうはいいてん", afterBackspace = true)
        )
        assertEquals(
            220L,
            MiniImeService.resolveMirrorEditorSettleMs(220, "きょうはいいてん", afterBackspace = false)
        )
        assertEquals(
            MiniImeService.MIRROR_BACKSPACE_DEBOUNCE_MS,
            MiniImeService.resolveAiDebounceMs(200, mirrorModeActive = true, preedit = "きょうはいいてん", afterBackspace = true)
        )
        assertEquals(
            MiniImeService.MIRROR_BACKGROUND_DEBOUNCE_CAP_MS,
            MiniImeService.resolveAiDebounceMs(200, mirrorModeActive = true, preedit = "きょうはいいてん", afterBackspace = false)
        )
    }

    @Test
    fun experimentalTypoPreventionPhysicsCalibrationProbableKeysAndAiAssistWorkSafely() {
        // 0. All 4 experimental toggles default ON and can be toggled OFF independently
        val defaults = ImeSettings()
        assertTrue(defaults.spatialTypoCorrectionEnabled)
        assertTrue(defaults.liftoffDriftFilterEnabled)
        assertTrue(defaults.autoFlickAngleCalibrationEnabled)
        assertTrue(defaults.autoHitboxCalibrationEnabled)

        // 1. TouchCalibrationStore clamps offsets (±4.5dp) & flick angles (±15°), ignores outliers, resets cleanly
        val store = TouchCalibrationStore(storageFile = null)
        repeat(20) {
            store.recordConfirmed12KeySample(
                groupIndex = 0,
                rawDxDp = 9.0f,
                rawDyDp = 12.0f,
                flickAngleErrorDeg = -22f,
                learnHitbox = true,
                learnFlickAngle = true
            )
        }
        val cal0 = store.current().twelveKey[0]!!
        assertEquals(20, cal0.tapSamples)
        assertEquals(20, cal0.flickSamples)
        assertTrue(cal0.offsetXdp in 3.5f..TouchCalibrationStore.MAX_HITBOX_OFFSET_DP)
        assertTrue(cal0.offsetYdp in 3.5f..TouchCalibrationStore.MAX_HITBOX_OFFSET_DP)
        assertTrue(cal0.flickAngleDeg in -TouchCalibrationStore.MAX_FLICK_ANGLE_DEG..-12f)

        // Outliers (> 18dp offset or > 30° angle) are ignored
        val beforeOutlier = store.current().twelveKey[0]!!
        store.recordConfirmed12KeySample(0, rawDxDp = 25f, rawDyDp = 25f, flickAngleErrorDeg = 48f, learnHitbox = true, learnFlickAngle = true)
        assertEquals(beforeOutlier, store.current().twelveKey[0])

        // Disabled flag returns exact ergonomic baseline (0dp, 2.5dp) and 0° angle
        assertEquals(0f to TouchFlickPhysics.THUMB_Y_BIAS_DP, TouchFlickPhysics.effective12KeyBiasDp(cal0, autoHitboxEnabled = false))
        assertEquals(0f, TouchFlickPhysics.effectiveFlickAngleDeg(cal0, autoAngleEnabled = false), 0.001f)

        store.resetAll()
        assertEquals(0, store.current().totalTapSamples)
        assertEquals(0, store.current().totalFlickSamples)

        // 2. Lift-off drift filter suppresses final-18ms roll-off on taps & keeps ultra-fast flicks
        val density = 3f
        val tapRollOff = TouchFlickPhysics.filterLiftoffPoint(
            downX = 100f, downY = 100f, downTimeMs = 1000L,
            upX = 165f, upY = 102f, upTimeMs = 1090L, // jumped +21.6dp sideways in final 16ms!
            recentSamples = listOf(
                TouchSample(100f, 100f, 1000L),
                TouchSample(104f, 101f, 1074L) // settled in center 16ms earlier
            ),
            baseThresholdDp = 19f,
            density = density
        )
        assertEquals(104f, tapRollOff.first, 0.01f)

        val fastGenuineFlick = TouchFlickPhysics.filterLiftoffPoint(
            downX = 100f, downY = 100f, downTimeMs = 1000L,
            upX = 175f, upY = 100f, upTimeMs = 1034L, // 34ms ultra-fast flick -> untouched!
            recentSamples = listOf(TouchSample(100f, 100f, 1000L)),
            baseThresholdDp = 19f,
            density = density
        )
        assertEquals(175f, fastGenuineFlick.first, 0.01f)

        // 3. Learned right-thumb flick angle (-12°) turns a tilted UP flick back to UP
        val tiltedDxPx = -22f * density
        val tiltedDyPx = -20f * density
        assertEquals(
            FlickDirection.LEFT,
            TouchFlickPhysics.evaluateFlickDirection(tiltedDxPx, tiltedDyPx, 100L, FlickDirection.CENTER, 19f, density, groupIndex = 0, angleCompensationDeg = 0f)
        )
        assertEquals(
            FlickDirection.UP,
            TouchFlickPhysics.evaluateFlickDirection(tiltedDxPx, tiltedDyPx, 100L, FlickDirection.CENTER, 19f, density, groupIndex = 0, angleCompensationDeg = -12f)
        )

        // 4. Mozc ProbableKeyEvent spatial probability calculation (12-key diagonal + QWERTY)
        val diagProbs = TouchFlickPhysics.compute12KeyProbableKeys(
            groupIndex = 0, // あ row: UP=';', RIGHT=':'
            primaryDirection = FlickDirection.UP,
            dxPx = 22f * density,
            dyPx = -26f * density,
            baseThresholdDp = 19f,
            density = density,
            angleCompensationDeg = 0f,
            touchAdjX = 150f,
            touchAdjY = 150f,
            keyWidthPx = 100f,
            keyHeightPx = 100f,
            neighborGroups = emptyList()
        )
        assertTrue(diagProbs.size >= 2)
        assertEquals(';'.code, diagProbs[0].keyCode) // primary UP
        assertTrue(diagProbs.any { it.keyCode == ':'.code }) // secondary RIGHT
        assertTrue(diagProbs.sumOf { it.probability } <= 0.991)

        val qwertyProbs = TouchFlickPhysics.computeQwertyProbableKeys(
            primaryKeyCode = 't'.code,
            touchAdjX = 95f, // right edge of 't' [0..100], 5px from 'y' [100..200]
            touchAdjY = 50f,
            keyWidthPx = 100f,
            neighborKeys = listOf(
                SpatialKeyCandidate('r'.code, -100f, 0f, 0f, 100f),
                SpatialKeyCandidate('t'.code, 0f, 0f, 100f, 100f),
                SpatialKeyCandidate('y'.code, 100f, 0f, 200f, 100f)
            )
        )
        assertTrue(qwertyProbs.size >= 2)
        assertEquals('t'.code, qwertyProbs[0].keyCode)
        assertTrue(qwertyProbs.any { it.keyCode == 'y'.code })
        assertTrue(qwertyProbs.sumOf { it.probability } <= 0.991)

        // 5. Live Conversion AI typo assist adopts #1 Mozc TYPING_CORRECTION reading & respects all guards
        val mozcTypoCands = listOf(
            CandidateItem(0, "マンション", reading = "まんしょん", isTypingCorrection = true),
            CandidateItem(1, "やんしょん", reading = "")
        )
        assertEquals(
            "まんしょん",
            MiniImeService.resolveAiInputReading("やんしょん", mozcTypoCands, spatialTypoCorrectionEnabled = true, hasLearnedPreference = false)
        )
        assertEquals(
            "やんしょん",
            MiniImeService.resolveAiInputReading("やんしょん", mozcTypoCands, spatialTypoCorrectionEnabled = false, hasLearnedPreference = false)
        )
        assertEquals(
            "やんしょん",
            MiniImeService.resolveAiInputReading("やんしょん", mozcTypoCands, spatialTypoCorrectionEnabled = true, hasLearnedPreference = true)
        )
        val forwardTypoCand = listOf(
            CandidateItem(0, "マンション管理", reading = "まんしょんかんり", isTypingCorrection = true)
        )
        assertEquals(
            "やんしょん",
            MiniImeService.resolveAiInputReading("やんしょん", forwardTypoCand, spatialTypoCorrectionEnabled = true, hasLearnedPreference = false)
        )
        val shortTypoCand = listOf(
            CandidateItem(0, "運", reading = "うん", isTypingCorrection = true)
        )
        assertEquals(
            "えん",
            MiniImeService.resolveAiInputReading("えん", shortTypoCand, spatialTypoCorrectionEnabled = true, hasLearnedPreference = false)
        )
    }

    @Test
    fun liveMirrorSplitAtCursorCommitsPrefixOnlyAndPreservesTrailingConvertedSegments() {
        val segs = LiveMirrorSegmentHelper.buildRefinedSegments("きょうはいいてんき", "今日はいい天気")

        // 0. Cursor at start (0) or end returns null -> full-sentence commit
        assertEquals(null, LiveMirrorSegmentHelper.splitAtCursor("きょうはいいてんき", segs, 0))
        assertEquals(null, LiveMirrorSegmentHelper.splitAtCursor("きょうはいいてんき", segs, 9))

        // 1. Cursor at clean segment boundary ("今日はいい|天気", cursor=6): 0ms commit "今日はいい", keep "天気"
        val cleanSplit = LiveMirrorSegmentHelper.splitAtCursor("きょうはいいてんき", segs, 6)!!
        assertEquals("きょうはいい", cleanSplit.prefixReading)
        assertEquals("今日はいい", cleanSplit.prefixDisplayText)
        assertFalse(cleanSplit.prefixNeedsConversion)
        assertEquals("てんき", cleanSplit.suffixReading)
        assertEquals("天気", cleanSplit.suffixDisplayText)
        assertFalse(cleanSplit.suffixNeedsConversion)

        // Backspace on the preserved trailing "天気" still partially unconverts cleanly to "てん"
        val afterTrailingBs = LiveMirrorSegmentHelper.projectEdit(
            oldPreedit = cleanSplit.suffixReading,
            oldSegments = cleanSplit.suffixSegments,
            newPreedit = "てん",
            newCursor = 2
        )
        assertEquals("てん", afterTrailingBs.displayText)

        // 2. Edited prefix ("きのう|はいい天気"): prefix needs AI conversion, trailing "はいい天気" stays converted!
        val midBs = LiveMirrorSegmentHelper.projectEdit("きょうはいいてんき", segs, "きうはいいてんき", 1)
        val midEdited = LiveMirrorSegmentHelper.projectEdit("きうはいいてんき", midBs.updatedSegments, "きのうはいいてんき", 3)
        val editedSplit = LiveMirrorSegmentHelper.splitAtCursor("きのうはいいてんき", midEdited.updatedSegments, 3)!!
        assertEquals("きのう", editedSplit.prefixReading)
        assertEquals("きのう", editedSplit.prefixDisplayText)
        assertTrue(editedSplit.prefixNeedsConversion)
        assertEquals("はいいてんき", editedSplit.suffixReading)
        assertEquals("はいい天気", editedSplit.suffixDisplayText)
        assertFalse(editedSplit.suffixNeedsConversion)

        // 3. Split inside converted word ("きょ|うはいい天気", cursor=2): prefix converts, suffix keeps "はいい天気"
        val innerSplit = LiveMirrorSegmentHelper.splitAtCursor("きょうはいいてんき", segs, 2)!!
        assertEquals("きょ", innerSplit.prefixReading)
        assertEquals("きょ", innerSplit.prefixDisplayText)
        assertTrue(innerSplit.prefixNeedsConversion)
        assertEquals("うはいいてんき", innerSplit.suffixReading)
        assertEquals("うはいい天気", innerSplit.suffixDisplayText)
        assertTrue(innerSplit.suffixNeedsConversion)

        // 4. 1-char prefix ("き|ょうはいい天気", cursor=1): 1-char commits raw without conversion
        val oneCharSplit = LiveMirrorSegmentHelper.splitAtCursor("きょうはいいてんき", segs, 1)!!
        assertEquals("き", oneCharSplit.prefixReading)
        assertEquals("き", oneCharSplit.prefixDisplayText)
        assertFalse(oneCharSplit.prefixNeedsConversion)
        assertEquals("ょうはいいてんき", oneCharSplit.suffixReading)
        assertEquals("ょうはいい天気", oneCharSplit.suffixDisplayText)
        assertTrue(oneCharSplit.suffixNeedsConversion)
    }

    @Test
    fun englishUserDictionaryAndBottomRowCustomKeysAndLongPressPrefillWorkCleanly() {
        // 1. Default EN_QWERTY Row 3 uses `, Space . ! ?` order summing cleanly to 10.0
        val defaultSettings = ImeSettings()
        assertEquals("!", defaultSettings.enBottomCustomKey1)
        assertEquals("?", defaultSettings.enBottomCustomKey2)

        val enDefaultGrid = KeyboardLayouts.build(
            mode = KeyboardInputMode.EN_QWERTY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "English",
            showLongPressEditBadges = false
        )
        val row3Default = enDefaultGrid.keys.filter { it.row == 3 }.sortedBy { it.colStartWeight }
        assertEquals(listOf("あa", "123", ",", "English", ".", "!", "?", "↵"), row3Default.map { it.label })
        assertEquals(10.0, row3Default.sumOf { it.weight.toDouble() }, 0.001)
        assertEquals("!", (row3Default[5].action as KeyAction.CharKey).primary)
        assertEquals("?", (row3Default[6].action as KeyAction.CharKey).primary)

        // Customizing EN_QWERTY bottom keys (e.g. swapping to '@' and '/') preserves `, Space . [k1] [k2]` order
        val enCustomGrid = KeyboardLayouts.build(
            mode = KeyboardInputMode.EN_QWERTY,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = "English",
            showLongPressEditBadges = false,
            enBottomCustomKey1 = "@",
            enBottomCustomKey2 = "/"
        )
        val row3Custom = enCustomGrid.keys.filter { it.row == 3 }.sortedBy { it.colStartWeight }
        assertEquals(listOf("あa", "123", ",", "English", ".", "@", "/", "↵"), row3Custom.map { it.label })
        assertEquals(10.0, row3Custom.sumOf { it.weight.toDouble() }, 0.001)
        assertEquals("@", (row3Custom[5].action as KeyAction.CharKey).primary)
        assertEquals("/", (row3Custom[6].action as KeyAction.CharKey).primary)

        // Sanitizer strips control/whitespace, caps length safely, and falls back when empty
        assertEquals("!", SettingsRepository.sanitizeEnBottomKey("   \n\t ", "!"))
        assertEquals("@", SettingsRepository.sanitizeEnBottomKey(" @ ", "!"))
        assertEquals("()", SettingsRepository.sanitizeEnBottomKey("()abc", "?"))

        // 2. English mode User Dictionary lookup: case-insensitive exact & forward match, preserves word casing,
        //    blocks 1-char hijacks, and recognizes symbol/digit shortcut readings via hasMatchingReading.
        val userDict = listOf(
            UserDictWord("mail", "taro@example.com", "短縮よみ"),
            UserDictWord("g", "gmail.com", "短縮よみ"),
            UserDictWord("myaddr", "123 Example St", "名詞"),
            UserDictWord("@g", "@gmail.com", "記号"),
            UserDictWord("tel1", "090-1234-5678", "名詞")
        )
        val baseEn = listOf(
            CandidateItem(0, "Mail", reading = "Mail"),
            CandidateItem(1, "Mailed", reading = "Mail")
        )
        val rankedExact = io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.filterAndRank(
            preedit = "Mail",
            candidates = baseEn,
            userDictEntries = userDict
        )
        assertEquals("taro@example.com", rankedExact[0].value)
        assertTrue(rankedExact[0].isFromUserDictionary)
        assertTrue(io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.hasExactReading("MAIL", userDict))

        // 1-char English reading "g" must trigger on "g" but NOT hijack "go"
        val rankedG = io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.filterAndRank(
            preedit = "g",
            candidates = listOf(CandidateItem(0, "g", reading = "g")),
            userDictEntries = userDict
        )
        assertEquals("gmail.com", rankedG[0].value)
        val rankedGo = io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.filterAndRank(
            preedit = "go",
            candidates = listOf(CandidateItem(0, "go", reading = "go")),
            userDictEntries = userDict
        )
        assertFalse(rankedGo.any { it.value == "gmail.com" })

        // Forward match for 50%+ typed English reading ("mya" -> "myaddr")
        val rankedForward = io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.filterAndRank(
            preedit = "mya",
            candidates = listOf(CandidateItem(0, "mya", reading = "mya")),
            userDictEntries = userDict
        )
        assertTrue(rankedForward.any { it.value == "123 Example St" && it.reading == "myaddr" })

        // Symbol & digit readings trigger hasMatchingReading only when registered
        assertTrue(io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.hasMatchingReading("@", userDict))
        assertTrue(io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.hasMatchingReading("@g", userDict))
        assertTrue(io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.hasMatchingReading("tel1", userDict))
        assertFalse(io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.hasMatchingReading("/", userDict))
        assertFalse(io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.hasMatchingReading("1", userDict))

        // 3. Long-press dictionary prefill normalizes composing reading cleanly
        val (jaReading, jaWord) = MiniImeService.resolveDictionaryPrefill(
            currentPreedit = "すいーと",
            candidate = CandidateItem(0, "Sweet", reading = "")
        )
        assertEquals("すいーと", jaReading)
        assertEquals("Sweet", jaWord)

        val (enReading, enWord) = MiniImeService.resolveDictionaryPrefill(
            currentPreedit = "Mail",
            candidate = CandidateItem(0, "taro@example.com", reading = "")
        )
        assertEquals("mail", enReading)
        assertEquals("taro@example.com", enWord)

        val (zeroQueryReading, zeroQueryWord) = MiniImeService.resolveDictionaryPrefill(
            currentPreedit = "",
            candidate = CandidateItem(0, "おはよう", reading = "おは")
        )
        assertEquals("おは", zeroQueryReading)
        assertEquals("おはよう", zeroQueryWord)
    }

    @Test
    fun toolbarInsertBetweenVisibleHiddenSeparationAndRetiredOneHandedWorkCleanly() {
        // 1. Edge vs center drop-mode classification
        assertEquals(ToolbarDropMode.INSERT_BEFORE, ToolbarOrderHelper.classifySlotDropMode(0.05f))
        assertEquals(ToolbarDropMode.INSERT_BEFORE, ToolbarOrderHelper.classifySlotDropMode(0.27f))
        assertEquals(ToolbarDropMode.SWAP, ToolbarOrderHelper.classifySlotDropMode(0.28f))
        assertEquals(ToolbarDropMode.SWAP, ToolbarOrderHelper.classifySlotDropMode(0.50f))
        assertEquals(ToolbarDropMode.SWAP, ToolbarOrderHelper.classifySlotDropMode(0.72f))
        assertEquals(ToolbarDropMode.INSERT_AFTER, ToolbarOrderHelper.classifySlotDropMode(0.73f))
        assertEquals(ToolbarDropMode.INSERT_AFTER, ToolbarOrderHelper.classifySlotDropMode(0.98f))

        // 2. Retired ONE_HANDED is always excluded from normalized, visible, and hidden lists even if restored from backup
        val legacySettings = ImeSettings(
            toolbarItems = listOf(ToolbarActionId.ONE_HANDED) + ImeSettings.defaultToolbarItems(),
            hiddenToolbarItems = ImeSettings.defaultHiddenToolbarItems() + ToolbarActionId.ONE_HANDED
        )
        assertFalse(ToolbarActionId.ONE_HANDED in legacySettings.normalizedToolbarItems())
        assertFalse(ToolbarActionId.ONE_HANDED in legacySettings.visibleToolbarItems())
        assertFalse(ToolbarActionId.ONE_HANDED in legacySettings.hiddenToolbarItemsList())

        // 3. Insert-between inside top row shifts following items smoothly instead of swapping
        val base = ImeSettings()
        val top0 = base.visibleToolbarItems().take(6)
        // Insert slot #4 (top0[4]) BEFORE slot #1 (top0[1]) -> [top0[0], top0[4], top0[1], top0[2], top0[3], top0[5]]
        val insertedBefore = ToolbarOrderHelper.reorderOnDrop(
            settings = base,
            dragged = top0[4],
            target = top0[1],
            targetIsTopBar = true,
            dropMode = ToolbarDropMode.INSERT_BEFORE
        )
        assertEquals(
            listOf(top0[0], top0[4], top0[1], top0[2], top0[3], top0[5]),
            insertedBefore.visibleToolbarItems().take(6)
        )

        // Insert a previously hidden item AFTER slot #0 -> unhides it and shifts slot #1..#4 right, bumping slot #5 to row 2
        val hiddenAction = ToolbarActionId.LINE_START
        assertTrue(hiddenAction in base.hiddenToolbarItems)
        val insertedHiddenAfter = ToolbarOrderHelper.reorderOnDrop(
            settings = base,
            dragged = hiddenAction,
            target = top0[0],
            targetIsTopBar = true,
            dropMode = ToolbarDropMode.INSERT_AFTER
        )
        assertFalse(hiddenAction in insertedHiddenAfter.hiddenToolbarItems)
        assertEquals(
            listOf(top0[0], hiddenAction, top0[1], top0[2], top0[3], top0[4]),
            insertedHiddenAfter.visibleToolbarItems().take(6)
        )
        assertEquals(top0[5], insertedHiddenAfter.visibleToolbarItems()[6])

        // 4. Settings screen separated visible/hidden helpers: moveVisibleItem & setItemVisible
        val movedVisible = ToolbarOrderHelper.moveVisibleItem(base, fromVisibleIndex = 5, toVisibleIndex = 1)
        val movedTop = movedVisible.visibleToolbarItems().take(6)
        assertEquals(listOf(top0[0], top0[5], top0[1], top0[2], top0[3], top0[4]), movedTop)

        val afterHide = ToolbarOrderHelper.setItemVisible(base, top0[0], visible = false)
        assertFalse(top0[0] in afterHide.visibleToolbarItems())
        assertTrue(top0[0] in afterHide.hiddenToolbarItemsList())

        val afterReShow = ToolbarOrderHelper.setItemVisible(afterHide, top0[0], visible = true)
        assertTrue(top0[0] in afterReShow.visibleToolbarItems())
        assertFalse(top0[0] in afterReShow.hiddenToolbarItemsList())
        assertEquals(top0[0], afterReShow.visibleToolbarItems().last())
    }

    @Test
    fun recommendedAiModelCatalogResolvesCuratedModelsAndFallbackCleanly() {
        val models = RecommendedAiModelCatalog.models
        assertEquals(3, models.size)
        assertTrue(models.all { it.downloadUrl.startsWith("https://huggingface.co/") && it.downloadUrl.endsWith(".gguf?download=true") })

        // Exact byte-size auto-identification restores friendly name & format for generic ggml-model-Q8_0.gguf
        val (v35Name, v35Fmt) = RecommendedAiModelCatalog.resolveDisplayNameAndFormat("ggml-model-Q8_0.gguf", 58_415_808L)
        assertEquals("zenz-v3.5-xsmall (Q8_0)", v35Name)
        assertEquals(ZenzaiPromptFormat.V3, v35Fmt)

        val (xsmallName, xsmallFmt) = RecommendedAiModelCatalog.resolveDisplayNameAndFormat("ggml-model-Q8_0 (1).gguf", 25_775_008L)
        assertEquals("sweet-zenz-v1.2-xsmall (Q8_0)", xsmallName)
        assertEquals(ZenzaiPromptFormat.SWEET_ZENZ, xsmallFmt)

        val (smallName, smallFmt) = RecommendedAiModelCatalog.resolveDisplayNameAndFormat("ggml-model-Q8_0.gguf", 98_970_144L)
        assertEquals("sweet-zenz-v1.2-small (Q8_0)", smallName)
        assertEquals(ZenzaiPromptFormat.SWEET_ZENZ, smallFmt)

        // Unknown custom GGUF preserves filename & falls back to filename-based format detection
        val (customName, customFmt) = RecommendedAiModelCatalog.resolveDisplayNameAndFormat("my-custom-zenz-v2.gguf", 12_345_678L)
        assertEquals("my-custom-zenz-v2.gguf", customName)
        assertEquals(ZenzaiPromptFormat.V2, customFmt)
    }

    @Test
    fun backupPayloadIncludesAndSanitizesTouchCalibrationData() {
        val raw = TouchCalibrationProfile(
            twelveKey = mapOf(
                0 to KeyTouchCalibration(offsetXdp = 2.1f, offsetYdp = -1.4f, tapSamples = 42, flickAngleDeg = -6.5f, flickSamples = 18),
                5 to KeyTouchCalibration(offsetXdp = 99f, offsetYdp = Float.NaN, tapSamples = 10, flickAngleDeg = -80f, flickSamples = 5),
                99 to KeyTouchCalibration(offsetXdp = 1f, offsetYdp = 1f, tapSamples = 10, flickAngleDeg = 1f, flickSamples = 10)
            )
        )
        val sanitized = TouchCalibrationStore.sanitizeProfile(raw)
        assertEquals(2, sanitized.twelveKey.size)
        assertFalse(99 in sanitized.twelveKey)
        assertEquals(2.1f, sanitized.twelveKey[0]!!.offsetXdp, 0.001f)
        assertEquals(-6.5f, sanitized.twelveKey[0]!!.flickAngleDeg, 0.001f)
        assertEquals(TouchCalibrationStore.MAX_HITBOX_OFFSET_DP, sanitized.twelveKey[5]!!.offsetXdp, 0.001f)
        assertEquals(0f, sanitized.twelveKey[5]!!.offsetYdp, 0.001f)
        assertEquals(-TouchCalibrationStore.MAX_FLICK_ANGLE_DEG, sanitized.twelveKey[5]!!.flickAngleDeg, 0.001f)

        // Round-trip through MiniImeBackupPayload JSON
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val payload = MiniImeBackupPayload(touchCalibration = sanitized)
        val encoded = json.encodeToString(MiniImeBackupPayload.serializer(), payload)
        val decoded = json.decodeFromString(MiniImeBackupPayload.serializer(), encoded)
        assertEquals(4, decoded.formatVersion)
        assertNotNull(decoded.touchCalibration)
        assertEquals(52, decoded.touchCalibration!!.totalTapSamples)
        assertEquals(23, decoded.touchCalibration!!.totalFlickSamples)

        // Store replaceAll persists cleanly to disk and reloads identically
        val tmpFile = java.io.File.createTempFile("touch_cal_backup_test", ".json")
        try {
            val writerStore = TouchCalibrationStore(storageFile = tmpFile)
            writerStore.replaceAll(raw)
            assertEquals(52, writerStore.current().totalTapSamples)

            val readerStore = TouchCalibrationStore(storageFile = tmpFile)
            readerStore.loadFromDisk()
            assertEquals(52, readerStore.current().totalTapSamples)
            assertEquals(23, readerStore.current().totalFlickSamples)
            assertEquals(2.1f, readerStore.current().twelveKey[0]!!.offsetXdp, 0.001f)
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun userDictionaryLiveConversionOptionDefaultsOffAndRespectsExactMatchWhenOn() {
        // 1. Default setting MUST be OFF
        assertFalse(ImeSettings().liveConversionUserDictionaryEnabled)

        val userDict = listOf(
            UserDictWord("めあど", "taro@example.com", "短縮よみ"),
            UserDictWord("じゅうしょ", "東京都渋谷区神南1-2-3", "短縮よみ"),
            UserDictWord("く", "クリスマス", "名詞")
        )

        // Exact match lookup works for registered readings
        assertEquals("taro@example.com", io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findExactMatch("めあど", userDict))
        assertEquals("東京都渋谷区神南1-2-3", io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findExactMatch("じゅうしょ", userDict))
        assertEquals(null, io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findExactMatch("めあ", userDict))

        val candidatesWithUserAndAi = listOf(
            CandidateItem(-30000, "目アド", reading = "めあど", annotation = "AI", isSynthetic = true),
            CandidateItem(0, "taro@example.com", reading = "めあど", isFromUserDictionary = true, isSynthetic = false),
            CandidateItem(1, "メアド", reading = "めあど", isFromUserDictionary = false, isSynthetic = false)
        )

        // 2. When option is OFF (default): live conversion picks AI (or non-user-dict native Mozc), NEVER user dictionary
        val offWithAi = LiveConversionHelper.selectLiveCandidate(
            preedit = "めあど",
            candidates = candidatesWithUserAndAi,
            preferAi = true,
            preferredUserDictValue = null,
            allowUserDictionaryInNativeFallback = false,
            strictAiOnly = true
        )
        assertEquals("目アド", offWithAi?.value)

        val offMozcOnly = LiveConversionHelper.selectLiveCandidate(
            preedit = "めあど",
            candidates = listOf(
                CandidateItem(0, "taro@example.com", reading = "めあど", isFromUserDictionary = true, isSynthetic = false),
                CandidateItem(1, "メアド", reading = "めあど", isFromUserDictionary = false, isSynthetic = false)
            ),
            preferAi = false,
            preferredUserDictValue = null,
            allowUserDictionaryInNativeFallback = false,
            strictAiOnly = false
        )
        assertEquals("メアド", offMozcOnly?.value)

        val fallbackOff = MiniImeService.selectMirrorEnterFallbackCandidate(
            preedit = "めあど",
            candidates = listOf(
                CandidateItem(0, "taro@example.com", reading = "めあど", isFromUserDictionary = true, isSynthetic = false),
                CandidateItem(1, "メアド", reading = "めあど", isFromUserDictionary = false, isSynthetic = false)
            ),
            allowUserDictionary = false
        )
        assertEquals("メアド", fallbackOff?.value)

        // 3. When option is ON: exact 2+ char registered reading overrides AI & 2-tier strictAiOnly (including long abbreviations)
        val onEmail = LiveConversionHelper.selectLiveCandidate(
            preedit = "めあど",
            candidates = candidatesWithUserAndAi,
            preferAi = true,
            preferredUserDictValue = "taro@example.com",
            allowUserDictionaryInNativeFallback = true,
            strictAiOnly = true
        )
        assertNotNull(onEmail)
        assertEquals("taro@example.com", onEmail!!.value)
        assertEquals(LiveConversionHelper.ANNOTATION_LIVE_USER_DICT, onEmail.annotation)
        assertTrue(onEmail.isFromUserDictionary)

        val onLongAddress = LiveConversionHelper.selectLiveCandidate(
            preedit = "じゅうしょ",
            candidates = listOf(CandidateItem(-30000, "住所", reading = "じゅうしょ", annotation = "AI", isSynthetic = true)),
            preferAi = true,
            preferredUserDictValue = "東京都渋谷区神南1-2-3",
            allowUserDictionaryInNativeFallback = true,
            strictAiOnly = true
        )
        assertEquals("東京都渋谷区神南1-2-3", onLongAddress?.value)
        assertEquals(LiveConversionHelper.ANNOTATION_LIVE_USER_DICT, onLongAddress?.annotation)

        // Editor mirroring accepts ANNOTATION_LIVE_USER_DICT just like AI / LEARNED
        assertEquals(
            "taro@example.com",
            MiniImeService.resolveEditorComposingDisplayText(
                preedit = "めあど",
                liveCandidate = onEmail,
                applyLiveToEditor = true,
                aiEnabled = true,
                cursorAtEnd = true
            )
        )

        // 4. 1-char registered reading ("く" -> "クリスマス") must NOT fire premature 1-char live conversion
        val onOneChar = LiveConversionHelper.selectLiveCandidate(
            preedit = "く",
            candidates = listOf(CandidateItem(0, "クリスマス", reading = "く", isFromUserDictionary = true)),
            preferAi = true,
            preferredUserDictValue = "クリスマス",
            allowUserDictionaryInNativeFallback = true,
            strictAiOnly = false
        )
        assertEquals(null, onOneChar)
    }

    @Test
    fun homeAiRecommendationBannerStateCoversAllLifecycleStatesCleanly() {
        val defaultSettings = ImeSettings()
        val emptyStatus = ZenzaiStatus()

        // 1. Before DataStore finishes initial load -> HIDDEN (prevents startup flash)
        assertEquals(
            AiRecommendationBannerState.HIDDEN,
            resolveAiRecommendationState(settingsLoaded = false, settings = defaultSettings, zenzaiStatus = emptyStatus)
        )

        // 2. Fresh install (no AI model configured) -> SETUP_MODEL recommendation
        assertEquals(
            AiRecommendationBannerState.SETUP_MODEL,
            resolveAiRecommendationState(settingsLoaded = true, settings = defaultSettings, zenzaiStatus = emptyStatus)
        )

        // 3. Model configured & enabled, actively loading or queued -> HIDDEN
        val enabledSettings = defaultSettings.copy(aiConversionEnabled = true, aiModelPath = "/data/user/0/model.gguf")
        assertEquals(
            AiRecommendationBannerState.HIDDEN,
            resolveAiRecommendationState(settingsLoaded = true, settings = enabledSettings, zenzaiStatus = emptyStatus)
        )
        assertEquals(
            AiRecommendationBannerState.HIDDEN,
            resolveAiRecommendationState(settingsLoaded = true, settings = enabledSettings, zenzaiStatus = ZenzaiStatus(isLoadingModel = true))
        )

        // 4. Model loaded & enabled -> HIDDEN
        assertEquals(
            AiRecommendationBannerState.HIDDEN,
            resolveAiRecommendationState(settingsLoaded = true, settings = enabledSettings, zenzaiStatus = ZenzaiStatus(modelLoaded = true))
        )

        // 5. Model configured but switch turned OFF -> ENABLE_TOGGLE recommendation
        val disabledWithModel = defaultSettings.copy(aiConversionEnabled = false, aiModelPath = "/data/user/0/model.gguf")
        assertEquals(
            AiRecommendationBannerState.ENABLE_TOGGLE,
            resolveAiRecommendationState(settingsLoaded = true, settings = disabledWithModel, zenzaiStatus = emptyStatus)
        )

        // 6. Configured model failed to load (missing file / error) -> SETUP_MODEL recommendation
        assertEquals(
            AiRecommendationBannerState.SETUP_MODEL,
            resolveAiRecommendationState(
                settingsLoaded = true,
                settings = enabledSettings,
                zenzaiStatus = ZenzaiStatus(modelLoaded = false, lastError = "モデルファイルが見つかりません")
            )
        )
    }

    @Test
    fun phase1SecurityHardeningBlocksBackupPathInjectionAndPathTraversal() {
        val tempRoot = java.nio.file.Files.createTempDirectory("mini_ime_sec_test").toFile()
        try {
            val modelsDir = java.io.File(tempRoot, "zenzai_models").apply { mkdirs() }
            val evilSiblingDir = java.io.File(tempRoot, "zenzai_models_evil").apply { mkdirs() }
            val dbFile = java.io.File(tempRoot, "mini_ime.db").apply { writeText("sqlite") }
            val validModel = java.io.File(modelsDir, "model.gguf").apply { writeText("GGUF") }
            val evilSiblingModel = java.io.File(evilSiblingDir, "spoof.gguf").apply { writeText("GGUF") }
            val traversalPath = java.io.File(modelsDir, "../mini_ime.db").path

            // H-1: Directory containment check
            assertTrue(io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, validModel.path))
            assertFalse(io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, dbFile.path))
            assertFalse(io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, evilSiblingModel.path))
            assertFalse(io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, traversalPath))
            assertFalse(io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, null))
            assertFalse(io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, "   "))

            // I-4: Filename sanitization blocks dot-only / hidden / traversal names
            assertEquals("zenzai_model.gguf", io.github.miniime.keyboard.engine.ZenzaiAiEngine.sanitizeImportedFileName(".."))
            assertEquals("zenzai_model.gguf", io.github.miniime.keyboard.engine.ZenzaiAiEngine.sanitizeImportedFileName("."))
            assertEquals("zenzai_model.gguf", io.github.miniime.keyboard.engine.ZenzaiAiEngine.sanitizeImportedFileName("..."))
            assertEquals("hidden.gguf", io.github.miniime.keyboard.engine.ZenzaiAiEngine.sanitizeImportedFileName("..hidden.gguf"))
            assertTrue(io.github.miniime.keyboard.engine.ZenzaiAiEngine.sanitizeImportedFileName("a".repeat(300)).length <= 128)

            // H-1: BackupManager NEVER adopts aiModelPath or backgroundImagePath from untrusted backup JSON
            val maliciousBackup = ImeSettings(
                aiConversionEnabled = true,
                aiModelPath = dbFile.absolutePath,
                aiModelDisplayName = "evil",
                backgroundImagePath = dbFile.absolutePath
            )
            val restoredEmptyDevice = io.github.miniime.keyboard.data.BackupManager.resolveRestoredSettings(
                imported = maliciousBackup,
                existingLocal = ImeSettings(),
                isSafeModelPath = { io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, it) },
                isSafeBackgroundPath = { false }
            )
            assertEquals(null, restoredEmptyDevice.aiModelPath)
            assertEquals(null, restoredEmptyDevice.aiModelDisplayName)
            assertFalse(restoredEmptyDevice.aiConversionEnabled)
            assertEquals(null, restoredEmptyDevice.backgroundImagePath)

            // Valid local device paths ARE preserved when restoring backup JSON on the same device
            val localDevice = ImeSettings(
                aiModelPath = validModel.absolutePath,
                aiModelDisplayName = "zenz-v3.5-xsmall (Q8_0)",
                backgroundImagePath = "/safe/backgrounds/bg_1.img"
            )
            val restoredSameDevice = io.github.miniime.keyboard.data.BackupManager.resolveRestoredSettings(
                imported = maliciousBackup,
                existingLocal = localDevice,
                isSafeModelPath = { io.github.miniime.keyboard.engine.ZenzaiAiEngine.isPathWithinDirectory(modelsDir, it) },
                isSafeBackgroundPath = { it == "/safe/backgrounds/bg_1.img" }
            )
            assertEquals(validModel.absolutePath, restoredSameDevice.aiModelPath)
            assertEquals("zenz-v3.5-xsmall (Q8_0)", restoredSameDevice.aiModelDisplayName)
            assertTrue(restoredSameDevice.aiConversionEnabled)
            assertEquals("/safe/backgrounds/bg_1.img", restoredSameDevice.backgroundImagePath)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun phase1SecurityHardeningVerifiesModelSha256SearchUrlsZipEntriesAndIntentPrefill() {
        // M-3: Curated model catalog verifies SHA-256 strictly and rejects size-only spoofing
        for (model in RecommendedAiModelCatalog.models) {
            assertEquals(64, model.sha256.length)
            val (name, fmt) = RecommendedAiModelCatalog.resolveDisplayNameAndFormat(
                rawDisplayName = "ggml-model-Q8_0.gguf",
                sizeBytes = model.exactSizeBytes,
                sha256Hex = model.sha256.uppercase()
            )
            assertEquals(model.displayName, name)
            assertEquals(model.promptFormat, fmt)
        }
        val spoofedSha = "0".repeat(64)
        val (spoofName, _) = RecommendedAiModelCatalog.resolveDisplayNameAndFormat(
            rawDisplayName = "untrusted-custom.gguf",
            sizeBytes = 58_415_808L, // Same byte size as zenz-v3.5-xsmall, wrong SHA-256
            sha256Hex = spoofedSha
        )
        assertEquals("untrusted-custom.gguf", spoofName)

        // L-1: Web search URL scheme & host validation
        for (preset in io.github.miniime.keyboard.data.SearchEnginePreset.entries) {
            assertTrue(SettingsRepository.isValidSearchUrlTemplate(preset.urlTemplate))
        }
        assertTrue(SettingsRepository.isValidSearchUrlTemplate("https://search.brave.com/search?q=%s"))
        assertTrue(SettingsRepository.isValidSearchUrlTemplate("http://localhost:8080/search?q=%s"))
        assertTrue(SettingsRepository.isValidWebSearchUrl("https://www.google.com/search?q=%E6%97%A5%E6%9C%AC%E8%AA%9E"))

        val badUrls = listOf(
            "",
            "   ",
            "javascript:alert(1)",
            "file:///data/data/io.github.miniime.keyboard/databases/mini_ime.db",
            "intent://scan/#Intent;scheme=zxing;end",
            "tel:09012345678",
            "content://settings/secure",
            "https://",
            "https:///path?q=%s",
            "https://example.com/search?q=%s\nX-Injected: 1"
        )
        for (bad in badUrls) {
            assertFalse("Expected invalid template: $bad", SettingsRepository.isValidSearchUrlTemplate(bad))
            assertEquals(
                io.github.miniime.keyboard.data.SearchEnginePreset.GOOGLE.urlTemplate,
                SettingsRepository.sanitize(ImeSettings(customSearchUrlTemplate = bad)).customSearchUrlTemplate
            )
        }

        // L-3: Gboard ZIP dictionary enforces MAX_ZIP_ENTRIES limit
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            for (i in 1..(TsvDictionaryCodec.MAX_ZIP_ENTRIES + 1)) {
                zos.putNextEntry(java.util.zip.ZipEntry("entry_$i.txt"))
                zos.write("てすと\tテスト\tja-JP\n".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        var threwTooManyEntries = false
        try {
            TsvDictionaryCodec.parseTsv(baos.toByteArray().inputStream())
        } catch (_: IllegalArgumentException) {
            threwTooManyEntries = true
        }
        assertTrue("ZIP exceeding MAX_ZIP_ENTRIES must be rejected", threwTooManyEntries)

        // I-3: SettingsActivity intent prefill strips control chars & caps length surrogate-safely
        assertEquals("めあど", io.github.miniime.keyboard.ui.settings.SettingsActivity.sanitizeIntentPrefill(" \nめあど\r\t\u0000 ", 64))
        assertEquals(64, io.github.miniime.keyboard.ui.settings.SettingsActivity.sanitizeIntentPrefill("あ".repeat(200), 64).length)
        assertEquals(128, io.github.miniime.keyboard.ui.settings.SettingsActivity.sanitizeIntentPrefill("漢".repeat(300), 128).length)
        // Surrogate pair boundary: 63 ASCII chars + 2-char emoji = 65 UTF-16 units; cap at 64 must not leave orphan high surrogate
        val emojiBoundary = "a".repeat(63) + "\uD83D\uDE00"
        val truncatedEmoji = io.github.miniime.keyboard.ui.settings.SettingsActivity.sanitizeIntentPrefill(emojiBoundary, 64)
        assertEquals(63, truncatedEmoji.length)
    }

    @Test
    fun dedicatedAiRowNeverDoubleFocusesWhenConvertCycleSelectsHiraganaOrLowerRow() {
        // Mirror ON (2nd row shows Hiragana): selecting Hiragana (index 0) via 変換 must NEVER focus 2nd row
        assertFalse(
            CandidateAndToolbarStripView.shouldFocusDedicatedAiRow(
                mirrorHiragana = true,
                lowerRowHandlesFocus = true,
                entryIndex = 0,
                focusedIndex = 0
            )
        )
        assertFalse(
            CandidateAndToolbarStripView.shouldFocusDedicatedAiRow(
                mirrorHiragana = true,
                lowerRowHandlesFocus = false,
                entryIndex = 0,
                focusedIndex = 0
            )
        )
        // Mirror OFF (2nd row shows AI text): when 変換 cycling focuses Row 1 (even if text matches AI), never focus 2nd row
        assertFalse(
            CandidateAndToolbarStripView.shouldFocusDedicatedAiRow(
                mirrorHiragana = false,
                lowerRowHandlesFocus = true,
                entryIndex = 0,
                focusedIndex = 0
            )
        )
        // Idle (no focus index) -> false
        assertFalse(
            CandidateAndToolbarStripView.shouldFocusDedicatedAiRow(
                mirrorHiragana = false,
                lowerRowHandlesFocus = false,
                entryIndex = 0,
                focusedIndex = -1
            )
        )
        // Only when an upper-only AI entry is explicitly focused without a Row 1 match
        assertTrue(
            CandidateAndToolbarStripView.shouldFocusDedicatedAiRow(
                mirrorHiragana = false,
                lowerRowHandlesFocus = false,
                entryIndex = 0,
                focusedIndex = 0
            )
        )
    }

    @Test
    fun keyboardHeightVisualDragAndPercentInputPreserveExactBoundsAndScale() {
        // Exact multiplier bounds remain unchanged (80% .. 130%)
        assertEquals(0.80f, io.github.miniime.keyboard.ime.view.KeyboardCanvasView.MIN_HEIGHT_SCALE_UI, 0.0001f)
        assertEquals(1.30f, io.github.miniime.keyboard.ime.view.KeyboardCanvasView.MAX_HEIGHT_SCALE_UI, 0.0001f)

        // Portrait real height math: (58dp * 4 * scale + 8dp) * density
        val density = 3.0f
        assertEquals(
            720, // (58*4*1.0 + 8) * 3 = 240 * 3
            io.github.miniime.keyboard.ime.view.KeyboardCanvasView.computeKeyboardHeightPx(
                rowCount = 4,
                heightScale = 1.0f,
                isLandscape = false,
                density = density,
                screenHeightPx = 2400
            )
        )
        assertEquals(
            581, // ((58*4*0.80) + 8) * 3 = 193.6 * 3 = 580.8 -> 581
            io.github.miniime.keyboard.ime.view.KeyboardCanvasView.computeKeyboardHeightPx(
                rowCount = 4,
                heightScale = 0.80f,
                isLandscape = false,
                density = density,
                screenHeightPx = 2400
            )
        )

        // Dragging UP (negative dy) increases scale 1:1; dragging DOWN decreases scale; clamped strictly to 0.80..1.30
        val upScale = io.github.miniime.keyboard.ime.view.KeyboardCanvasView.computeHeightScaleFromDragDelta(
            currentScale = 1.0f,
            dragDyPx = -(58f * 4f * density * 0.15f), // drag up by +15% height
            rowCount = 4,
            isLandscape = false,
            density = density
        )
        assertEquals(1.15f, upScale, 0.001f)

        val clampedMax = io.github.miniime.keyboard.ime.view.KeyboardCanvasView.computeHeightScaleFromDragDelta(
            currentScale = 1.25f,
            dragDyPx = -500f,
            rowCount = 4,
            isLandscape = false,
            density = density
        )
        assertEquals(1.30f, clampedMax, 0.0001f)

        val clampedMin = io.github.miniime.keyboard.ime.view.KeyboardCanvasView.computeHeightScaleFromDragDelta(
            currentScale = 0.85f,
            dragDyPx = +500f,
            rowCount = 4,
            isLandscape = false,
            density = density
        )
        assertEquals(0.80f, clampedMin, 0.0001f)

        // Direct numeric percent input accepts 80..130 and rejects out-of-range / invalid strings
        assertEquals(0.80f, io.github.miniime.keyboard.ui.settings.parseKeyboardHeightPercentInput("80")!!, 0.0001f)
        assertEquals(1.00f, io.github.miniime.keyboard.ui.settings.parseKeyboardHeightPercentInput("100%")!!, 0.0001f)
        assertEquals(1.30f, io.github.miniime.keyboard.ui.settings.parseKeyboardHeightPercentInput("130")!!, 0.0001f)
        assertEquals(null, io.github.miniime.keyboard.ui.settings.parseKeyboardHeightPercentInput("79"))
        assertEquals(null, io.github.miniime.keyboard.ui.settings.parseKeyboardHeightPercentInput("131"))
        assertEquals(null, io.github.miniime.keyboard.ui.settings.parseKeyboardHeightPercentInput(""))
        assertEquals(null, io.github.miniime.keyboard.ui.settings.parseKeyboardHeightPercentInput("abc"))
    }

    @Test
    fun katakanaOnlyLoanwordDictLoadsLowercaseAndPreservesProperNouns() {
        val properFile = java.io.File("src/main/assets/ja_en_proper_dict.tsv")
        val kataFile = java.io.File("src/main/assets/katakana_en_dict.tsv")
        assertTrue("ja_en_proper_dict.tsv must exist", properFile.exists())
        assertTrue("katakana_en_dict.tsv must exist (plain .tsv so Android AAPT2 never strips .gz)", kataFile.exists())

        val properCount = properFile.inputStream().use { JapaneseEnglishCandidateHelper.loadFromStream(it) }
        val kataCount = kataFile.inputStream().use { JapaneseEnglishCandidateHelper.loadKatakanaDictFromStream(it) }
        assertTrue("Proper dict should load > 2000 entries, got $properCount", properCount > 2000)
        assertTrue("Katakana dict should load > 20000 entries, got $kataCount", kataCount > 20000)

        // Common Katakana loanwords must default to lowercase & exact phonetic matches (no false EJDict glosses!)
        val lowercaseChecks = listOf(
            "ぼーい" to "boy",
            "がーる" to "girl",
            "ぼーど" to "board",
            "たいむ" to "time",
            "ないと" to "night",
            "さいん" to "sign",
            "いーすと" to "east",
            "うえすと" to "west",
            "しんく" to "think",
            "ぴーぷる" to "people",
            "こんぴゅーたー" to "computer",
            "あぷりけーしょん" to "application",
            "すけじゅーる" to "schedule",
            "ぱふぉーまんす" to "performance",
            "えれべーたー" to "elevator",
            "れすとらん" to "restaurant",
            "ちょこれーと" to "chocolate",
            "すとろべりー" to "strawberry",
            "てくのろじー" to "technology",
            "まいくろふぉん" to "microphone",
            "あーきてくちゃ" to "architecture",
            "しんくろないず" to "synchronize"
        )
        for ((reading, expectedWord) in lowercaseChecks) {
            val res = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
                preedit = reading,
                rawAscii = "",
                baseCandidates = listOf(CandidateItem(0, reading))
            )
            assertTrue(
                "Expected '$expectedWord' (lowercase) for '$reading', got ${res.map { it.value }}",
                res.any { it.value == expectedWord }
            )
        }

        // Regression guard: ぼーい must return "boy", NEVER semantic false glosses "page" / "porter"
        val boyRes = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
            preedit = "ぼーい",
            rawAscii = "",
            baseCandidates = listOf(CandidateItem(0, "ボーイ"))
        )
        assertEquals("boy", boyRes.firstOrNull { it.annotation == "EN" }?.value)
        assertFalse("ぼーい must never suggest 'page'", boyRes.any { it.value == "page" })
        assertFalse("ぼーい must never suggest 'porter'", boyRes.any { it.value == "porter" })

        // Regression guard: native non-loanword Japanese (including 2-char stems of XXー words) must NOT emit false EN glosses
        for (nativeWord in listOf("へり", "はり", "あり", "そり", "たり", "あらう", "りてん")) {
            val res = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
                preedit = nativeWord,
                rawAscii = "",
                baseCandidates = listOf(CandidateItem(0, nativeWord))
            )
            assertTrue(
                "Native Japanese '$nativeWord' must not emit false EN candidates, got ${res.filter { it.annotation == "EN" }.map { it.value }}",
                res.none { it.annotation == "EN" }
            )
        }

        // Curated proper nouns preserve proper capitalization at the front of EN suggestions
        val properChecks = listOf(
            "ぐーぐる" to "Google",
            "あんどろいど" to "Android",
            "ぎっとはぶ" to "GitHub"
        )
        for ((reading, expectedProper) in properChecks) {
            val res = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
                preedit = reading,
                rawAscii = "",
                baseCandidates = listOf(CandidateItem(0, reading))
            )
            assertEquals(
                "Proper noun '$expectedProper' must remain top EN candidate for '$reading'",
                expectedProper,
                res.firstOrNull { it.annotation == "EN" }?.value
            )
        }
    }

    @Test
    fun compoundKatakanaDpLooseVariantsAndLoanwordSlot2BoostWorkCleanly() {
        val properFile = java.io.File("src/main/assets/ja_en_proper_dict.tsv")
        val kataFile = java.io.File("src/main/assets/katakana_en_dict.tsv")
        properFile.inputStream().use { JapaneseEnglishCandidateHelper.loadFromStream(it) }
        kataFile.inputStream().use { JapaneseEnglishCandidateHelper.loadKatakanaDictFromStream(it) }

        // 1. Loose Katakana variant normalization (omitted internal ー / っ)
        val looseComputer = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
            preedit = "こんぴゅた",
            rawAscii = "",
            baseCandidates = listOf(CandidateItem(0, "コンピュータ"))
        )
        assertTrue(
            "Loose variant 'こんぴゅた' should match 'computer', got ${looseComputer.map { it.value }}",
            looseComputer.any { it.value == "computer" }
        )

        // 2. Compound Katakana DP segmentation for unseen multi-word Katakana compounds
        val wirelessMouse = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
            preedit = "わいやれすまうす",
            rawAscii = "",
            baseCandidates = listOf(CandidateItem(0, "ワイヤレスマウス"))
        )
        assertTrue(
            "Compound DP should split 'わいやれすまうす' -> 'wireless mouse', got ${wirelessMouse.map { it.value }}",
            wirelessMouse.any { it.value == "wireless mouse" }
        )

        val quickSearch = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
            preedit = "くいっくさーち",
            rawAscii = "",
            baseCandidates = listOf(CandidateItem(0, "クイックサーチ"))
        )
        assertTrue(
            "Compound DP should split 'くいっくさーち' -> 'quick search', got ${quickSearch.map { it.value }}",
            quickSearch.any { it.value == "quick search" }
        )

        // 3. Context-adaptive slot-2 boost: Katakana top candidate promotes English right to index 1
        val kataBase = listOf(
            CandidateItem(0, "コンピューター"),
            CandidateItem(1, "コンピュータ"),
            CandidateItem(2, "こんぴゅーたー"),
            CandidateItem(3, "コンピュタ")
        )
        val boosted = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
            preedit = "こんぴゅーたー",
            rawAscii = "",
            baseCandidates = kataBase
        )
        assertEquals("コンピューター", boosted[0].value)
        assertEquals("computer", boosted[1].value)

        // Ordinary Japanese keeps English non-intrusive at index 3 (slot 4)
        val nativeBase = listOf(
            CandidateItem(0, "ありがとう"),
            CandidateItem(1, "有難う"),
            CandidateItem(2, "アリガトウ"),
            CandidateItem(3, "有り難う")
        )
        val nonBoosted = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
            preedit = "ありがとう",
            rawAscii = "",
            baseCandidates = nativeBase
        )
        assertEquals("ありがとう", nonBoosted[0].value)
        assertEquals("有難う", nonBoosted[1].value)
        assertEquals("アリガトウ", nonBoosted[2].value)
        assertEquals("thank you", nonBoosted[3].value)

        // 4. Frequency-ranked prefix completion
        val prefixComp = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
            preedit = "こんぴゅー",
            rawAscii = "",
            baseCandidates = listOf(CandidateItem(0, "コンピュー"))
        )
        assertTrue(
            "Prefix 'こんぴゅー' should suggest 'computer', got ${prefixComp.map { it.value }}",
            prefixComp.any { it.value == "computer" }
        )
    }

    @Test
    fun japaneseNumberCandidateHelperConvertsNumbersAndRejectsFalsePositives() {
        val expectedMatches = listOf(
            "だいいちもん" to "第1問",
            "だいじゅうにわ" to "第12話",
            "だいさんかい" to "第3回",
            "ぜんじゅうもん" to "全10問",
            "ごごさんじはん" to "午後3時半",
            "ごぜんじゅうじじゅうごふん" to "午前10時15分",
            "れいわはちねん" to "令和8年",
            "さんがついつか" to "3月5日",
            "じゅうにがつにじゅうごにち" to "12月25日",
            "いっかいめ" to "1回目",
            "せんえん" to "1000円",
            "せんえん" to "1,000円",
            "ごじゅうぱーせんと" to "50%",
            "にひゃくぐらむ" to "200g",
            "みっかかん" to "3日間",
            "さんてんいちよん" to "3.14",
            "だいさんしゃ" to "第3者"
        )
        for ((reading, expected) in expectedMatches) {
            val cands = JapaneseNumberCandidateHelper.generateNumberCandidates(reading)
            assertTrue(
                "Expected '$expected' for '$reading', got $cands",
                expected in cands
            )
        }

        // Inject places 第1問 cleanly into candidate bar without duplicates
        val injected = JapaneseNumberCandidateHelper.injectNumberCandidates(
            preedit = "だいいちもん",
            baseCandidates = listOf(
                CandidateItem(0, "第一問"),
                CandidateItem(1, "だいいちもん")
            )
        )
        assertEquals("第一問", injected[0].value)
        assertEquals("第1問", injected[1].value)

        // False-positive guard: everyday non-number Japanese words must return empty
        val falsePositives = listOf(
            "いちご", "にほん", "いちば", "さんぽ", "しごと", "いっしょ",
            "せんせい", "まんが", "だいじ", "ぜんぶ", "やくそく", "ごぜん", "ごご"
        )
        for (word in falsePositives) {
            val cands = JapaneseNumberCandidateHelper.generateNumberCandidates(word)
            assertTrue(
                "Non-number word '$word' must not produce number candidates, got $cands",
                cands.isEmpty()
            )
        }
    }

    @Test
    fun convertKeyBehaviorDefaultsToCandidateCycleAndKeepsScriptCycleForRow2Button() {
        // Default setting MUST be classic candidate cycling
        assertEquals(ConvertKeyBehavior.CANDIDATE_CYCLE, ImeSettings().convertKeyBehavior)

        // Candidate cycle skips dedicated top-row AI candidate when 2-tier AI bar is visible
        // and maps each step back to its exact index inside currentCandidates
        val candidates = listOf(
            CandidateItem(-30000, "今日は晴れ", reading = "きょうははれ", annotation = "AI", isSynthetic = true),
            CandidateItem(0, "今日は晴れ", reading = "きょうははれ"),
            CandidateItem(1, "きょうは晴れ", reading = "きょうははれ"),
            CandidateItem(2, "今日ははれ", reading = "きょうははれ"),
            CandidateItem(3, "きょうははれ", reading = "きょうははれ")
        )
        val stepsWithDedicatedAi = ConversionCycler.buildCandidateCycle(
            candidates = candidates,
            skipDedicatedAiRow = true
        )
        assertEquals(
            listOf("今日は晴れ", "きょうは晴れ", "今日ははれ", "きょうははれ"),
            stepsWithDedicatedAi.map { it.value }
        )
        // Crucial: candidateIndex points to the non-AI Row-1 item (index 1, NOT AI index 0)
        assertEquals(listOf(1, 2, 3, 4), stepsWithDedicatedAi.map { it.candidateIndex })

        // Script cycle (used unconditionally by 2nd-row right-end button & SCRIPT_CYCLE option)
        val scriptSteps = ConversionCycler.buildCycle(
            preedit = "あいう",
            candidates = emptyList()
        )
        assertEquals(
            listOf("あいう", "アイウ", "aiu", "AIU", "ｱｲｳ"),
            scriptSteps.map { it.value }
        )
    }

    @Test
    fun perWordUserDictionaryLiveToggleAndLegacyTwoRowToolbarJsonCompatibilityWork() {
        val entries = listOf(
            UserDictWord(reading = "めーる", word = "user@example.com", applyToLiveConversion = true),
            UserDictWord(reading = "じゅうしょ", word = "東京都渋谷区1-2-3", applyToLiveConversion = false),
            UserDictWord(reading = "あいさつ", word = "いつもお世話になっております", applyToLiveConversion = false),
            UserDictWord(reading = "あいさつ", word = "お疲れ様です！", applyToLiveConversion = true)
        )

        // When global user-dict live conversion is OFF, ONLY individually opted-in words match
        assertEquals(
            "user@example.com",
            io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findLiveExactMatch(
                preedit = "めーる",
                userDictEntries = entries,
                globalEnabled = false
            )
        )
        assertEquals(
            null,
            io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findLiveExactMatch(
                preedit = "じゅうしょ",
                userDictEntries = entries,
                globalEnabled = false
            )
        )
        // Multiple words under the same reading: per-word live-enabled word wins cleanly
        assertEquals(
            "お疲れ様です！",
            io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findLiveExactMatch(
                preedit = "あいさつ",
                userDictEntries = entries,
                globalEnabled = false
            )
        )

        // When global user-dict live conversion is ON, all registered words match (with per-word opted-in preferred)
        assertEquals(
            "東京都渋谷区1-2-3",
            io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findLiveExactMatch(
                preedit = "じゅうしょ",
                userDictEntries = entries,
                globalEnabled = true
            )
        )
        assertEquals(
            "お疲れ様です！",
            io.github.miniime.keyboard.ime.UserDictionaryCandidateHelper.findLiveExactMatch(
                preedit = "あいさつ",
                userDictEntries = entries,
                globalEnabled = true
            )
        )

        // Mirror Enter fallback also honors per-word preferredUserDictValue when global allowUserDictionary is OFF
        val fallbackPicked = MiniImeService.selectMirrorEnterFallbackCandidate(
            preedit = "めーる",
            candidates = listOf(
                CandidateItem(0, "user@example.com", reading = "めーる", isFromUserDictionary = true),
                CandidateItem(1, "メール", reading = "めーる")
            ),
            allowUserDictionary = false,
            preferredUserDictValue = "user@example.com"
        )
        assertEquals("user@example.com", fallbackPicked?.value)

        // Legacy backup JSON containing removed 2-row toolbar keys & old UserDictionaryEntity without applyToLiveConversion
        val legacyJson = """
            {
              "formatVersion": 4,
              "settings": {
                "twoRowToolbarEnabled": true,
                "toolbarPinnedOpen": true,
                "toolbarAutoCloseAfterTap": false,
                "liveConversionUserDictionaryEnabled": false
              },
              "userDictionary": [
                { "reading": "てすと", "word": "TEST_OLD" },
                { "reading": "めーる", "word": "user@example.com", "applyToLiveConversion": true }
              ]
            }
        """.trimIndent()
        val codec = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val decoded = codec.decodeFromString<MiniImeBackupPayload>(legacyJson)
        assertEquals(2, decoded.userDictionary.size)
        assertFalse(decoded.userDictionary[0].applyToLiveConversion)
        assertTrue(decoded.userDictionary[1].applyToLiveConversion)
    }

    @Test
    fun experimentalFlickDakutenTablesAndDefaultSettings() {
        // Experimental dakuten features MUST default to OFF
        val defaults = ImeSettings()
        assertFalse(defaults.experimentalLongPressDakutenEnabled)
        assertEquals(PostFlickDakutenMode.OFF, defaults.experimentalPostFlickDakutenMode)

        // Dakuten / handakuten / small-kana mappings across all rows
        assertEquals("が", FlickAndRomajiTables.applyVoicing("か", KanaVoicingModifier.DAKUTEN))
        assertEquals("ぎ", FlickAndRomajiTables.applyVoicing("き", KanaVoicingModifier.HANDAKUTEN)) // single-stage falls back to Stage 1
        assertEquals("ば", FlickAndRomajiTables.applyVoicing("は", KanaVoicingModifier.DAKUTEN))
        assertEquals("ぱ", FlickAndRomajiTables.applyVoicing("は", KanaVoicingModifier.HANDAKUTEN))
        assertEquals("ぴ", FlickAndRomajiTables.applyVoicing("ひ", KanaVoicingModifier.HANDAKUTEN))
        assertEquals("ぷ", FlickAndRomajiTables.applyVoicing("ふ", KanaVoicingModifier.HANDAKUTEN))

        // Overlapping dakuten + small-kana chars MUST follow: Stage 1 = dakuten -> Stage 2 = small-kana!
        assertEquals("ゔ", FlickAndRomajiTables.applyVoicing("う", KanaVoicingModifier.DAKUTEN))
        assertEquals("ぅ", FlickAndRomajiTables.applyVoicing("う", KanaVoicingModifier.HANDAKUTEN))
        assertEquals("づ", FlickAndRomajiTables.applyVoicing("つ", KanaVoicingModifier.DAKUTEN))
        assertEquals("っ", FlickAndRomajiTables.applyVoicing("つ", KanaVoicingModifier.HANDAKUTEN))
        assertTrue(FlickAndRomajiTables.hasSecondaryKanaModifier("う"))
        assertTrue(FlickAndRomajiTables.hasSecondaryKanaModifier("つ"))
        assertTrue(FlickAndRomajiTables.hasSecondaryKanaModifier("ほ"))
        assertFalse(FlickAndRomajiTables.hasSecondaryKanaModifier("か"))
        assertFalse(FlickAndRomajiTables.hasSecondaryKanaModifier("あ"))

        // Small-kana-only chars activate directly at Stage 1 (and remain small-kana at Stage 2)
        assertEquals("ぁ", FlickAndRomajiTables.applyVoicing("あ", KanaVoicingModifier.DAKUTEN))
        assertEquals("ぃ", FlickAndRomajiTables.applyVoicing("い", KanaVoicingModifier.DAKUTEN))
        assertEquals("ぃ", FlickAndRomajiTables.applyVoicing("い", KanaVoicingModifier.HANDAKUTEN))
        assertEquals("ぇ", FlickAndRomajiTables.applyVoicing("え", KanaVoicingModifier.DAKUTEN))
        assertEquals("ぉ", FlickAndRomajiTables.applyVoicing("お", KanaVoicingModifier.DAKUTEN))
        assertEquals("ゃ", FlickAndRomajiTables.applyVoicing("や", KanaVoicingModifier.DAKUTEN))
        assertEquals("ゅ", FlickAndRomajiTables.applyVoicing("ゆ", KanaVoicingModifier.DAKUTEN))
        assertEquals("ょ", FlickAndRomajiTables.applyVoicing("よ", KanaVoicingModifier.DAKUTEN))
        assertEquals("ゎ", FlickAndRomajiTables.applyVoicing("わ", KanaVoicingModifier.DAKUTEN))
        assertTrue(FlickAndRomajiTables.hasPrimaryKanaModifier("あ"))
        assertTrue(FlickAndRomajiTables.hasPrimaryKanaModifier("ゆ"))
        assertTrue(FlickAndRomajiTables.hasPrimaryKanaModifier("わ"))

        // Non-modifiable characters stay unchanged
        assertFalse(FlickAndRomajiTables.hasPrimaryKanaModifier("な"))
        assertFalse(FlickAndRomajiTables.hasPrimaryKanaModifier("「"))
        assertFalse(FlickAndRomajiTables.hasPrimaryKanaModifier("ん"))
        assertEquals("な", FlickAndRomajiTables.applyVoicing("な", KanaVoicingModifier.DAKUTEN))
        assertEquals("ん", FlickAndRomajiTables.applyVoicing("ん", KanaVoicingModifier.HANDAKUTEN))

        // Granular filter for low-frequency characters (あ行 / ゔ / ゎ / ゃゅょ / っ)
        val noLowFreq = ImeSettings(
            experimentalGestureSmallVowelRowEnabled = false,
            experimentalGestureVuDakutenEnabled = false,
            experimentalGestureSmallWaEnabled = false
        ).experimentalKanaModifierFilter()
        assertFalse(FlickAndRomajiTables.hasPrimaryKanaModifier("あ", noLowFreq))
        assertFalse(FlickAndRomajiTables.hasPrimaryKanaModifier("い", noLowFreq))
        assertFalse(FlickAndRomajiTables.hasPrimaryKanaModifier("う", noLowFreq))
        assertFalse(FlickAndRomajiTables.hasPrimaryKanaModifier("わ", noLowFreq))
        assertEquals("あ", FlickAndRomajiTables.applyVoicing("あ", KanaVoicingModifier.DAKUTEN, noLowFreq))
        assertEquals("う", FlickAndRomajiTables.applyVoicing("う", KanaVoicingModifier.DAKUTEN, noLowFreq))
        assertEquals("わ", FlickAndRomajiTables.applyVoicing("わ", KanaVoicingModifier.DAKUTEN, noLowFreq))
        // High-frequency modifiers (か行 / は行 / ゃゅょ / っ) remain active!
        assertEquals("が", FlickAndRomajiTables.applyVoicing("か", KanaVoicingModifier.DAKUTEN, noLowFreq))
        assertEquals("ぱ", FlickAndRomajiTables.applyVoicing("は", KanaVoicingModifier.HANDAKUTEN, noLowFreq))
        assertEquals("ゅ", FlickAndRomajiTables.applyVoicing("ゆ", KanaVoicingModifier.DAKUTEN, noLowFreq))
        assertEquals("っ", FlickAndRomajiTables.applyVoicing("つ", KanaVoicingModifier.HANDAKUTEN, noLowFreq))

        // Disabling ゔ alone promotes う -> ぅ directly to Stage 1
        val vuOffOnly = ImeSettings(
            experimentalGestureVuDakutenEnabled = false,
            experimentalGestureSmallVowelRowEnabled = true
        ).experimentalKanaModifierFilter()
        assertTrue(FlickAndRomajiTables.hasPrimaryKanaModifier("う", vuOffOnly))
        assertFalse(FlickAndRomajiTables.hasSecondaryKanaModifier("う", vuOffOnly))
        assertEquals("ぅ", FlickAndRomajiTables.applyVoicing("う", KanaVoicingModifier.DAKUTEN, vuOffOnly))

        // Disabling っ alone keeps つ -> づ as single-stage dakuten
        val smallTsuOff = ImeSettings(experimentalGestureSmallTsuEnabled = false).experimentalKanaModifierFilter()
        assertFalse(FlickAndRomajiTables.hasSecondaryKanaModifier("つ", smallTsuOff))
        assertEquals("づ", FlickAndRomajiTables.applyVoicing("つ", KanaVoicingModifier.HANDAKUTEN, smallTsuOff))
    }

    @Test
    fun experimentalPostFlickCircularTurnDetectsClockwiseAndCounterClockwise() {
        val density = 3f
        val px = { dp: Float -> dp * density }
        val tracker = PostFlickDakutenTracker()

        // 1) Flick UP (ふ), then orbit CLOCKWISE (右回り) -> DAKUTEN (ぶ)
        tracker.lock(FlickDirection.UP, px(0f), px(-28f))
        assertTrue(tracker.isLocked)
        val cwSteps = listOf(
            px(10f) to px(-26f),
            px(20f) to px(-20f),
            px(26f) to px(-10f)
        )
        var lastRes = PostFlickDakutenTracker.UpdateResult()
        for ((x, y) in cwSteps) {
            lastRes = tracker.update(PostFlickDakutenMode.CIRCULAR_TURN, x, y, density, 23f)
        }
        assertFalse(lastRes.unlockedToCenter)
        assertEquals(FlickDirection.UP, tracker.lockedDirection)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)

        // 2) Flick LEFT (ひ), then orbit COUNTER-CLOCKWISE (左回り) -> HANDAKUTEN (ぴ)
        tracker.lock(FlickDirection.LEFT, px(-28f), px(0f))
        val ccwSteps = listOf(
            px(-26f) to px(10f),
            px(-20f) to px(20f),
            px(-10f) to px(26f)
        )
        for ((x, y) in ccwSteps) {
            tracker.update(PostFlickDakutenMode.CIRCULAR_TURN, x, y, density, 23f)
        }
        assertEquals(FlickDirection.LEFT, tracker.lockedDirection)
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)

        // 3) Compact clockwise loop at the tip of an UP flick -> DAKUTEN
        tracker.lock(FlickDirection.UP, px(0f), px(-30f))
        val tipLoop = listOf(
            px(9f) to px(-35f),
            px(15f) to px(-28f),
            px(12f) to px(-19f),
            px(3f) to px(-18f)
        )
        for ((x, y) in tipLoop) {
            tracker.update(PostFlickDakutenMode.CIRCULAR_TURN, x, y, density, 23f)
        }
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)

        // 4) Straight UP flick with tiny jitter and straight-back recoil -> stays NONE (no false trigger)
        tracker.lock(FlickDirection.UP, px(0f), px(-26f))
        val straightRecoil = listOf(
            px(1f) to px(-34f),
            px(-1f) to px(-40f),
            px(0f) to px(-28f),
            px(0f) to px(-16f)
        )
        for ((x, y) in straightRecoil) {
            tracker.update(PostFlickDakutenMode.CIRCULAR_TURN, x, y, density, 23f)
        }
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)

        // 5) Returning all the way back to touch-down center unlocks back to CENTER
        val backToCenter = tracker.update(PostFlickDakutenMode.CIRCULAR_TURN, px(2f), px(-3f), density, 23f)
        assertTrue(backToCenter.unlockedToCenter)
        assertFalse(tracker.isLocked)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
    }

    @Test
    fun experimentalPostFlickPerpendicularSlideRequiresRoundTripForDakutenAndTwoForHandakuten() {
        val density = 3f
        val px = { dp: Float -> dp * density }
        val tracker = PostFlickDakutenTracker()

        // 1) UP flick (ふ): single outbound RIGHT slide alone stays NONE;
        //    completing 1 round-trip -> DAKUTEN (ぶ); completing 2 round-trips -> HANDAKUTEN (ぷ)
        tracker.lock(FlickDirection.UP, px(0f), px(-26f))
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(2f), px(-34f), density, 23f) // straight outward advances apex
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
        // Outbound leg 1 only (single direction) -> MUST stay NONE!
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(22f), px(-34f), density, 23f)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
        // Return leg 1 (1 round-trip complete) -> DAKUTEN!
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(2f), px(-34f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        assertEquals(FlickDirection.UP, tracker.lockedDirection)
        // Outbound leg 2 -> stays DAKUTEN
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(20f), px(-34f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        // Return leg 2 (2 round-trips complete) -> HANDAKUTEN!
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(3f), px(-34f), density, 23f)
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)

        // 2) DOWN flick (ほ) with side-to-side Pattern B (0 -> -18 -> +18 -> -18 -> +18)
        tracker.lock(FlickDirection.DOWN, px(0f), px(26f))
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(-18f), px(28f), density, 23f)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(18f), px(28f), density, 23f) // 1 round-trip
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(-18f), px(28f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(18f), px(28f), density, 23f) // 2 round-trips
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)

        // 3) LEFT flick (ひ) -> UP/DOWN vertical round-trips
        tracker.lock(FlickDirection.LEFT, px(-26f), px(0f))
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(-32f), px(-18f), density, 23f) // up only
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(-32f), px(-1f), density, 23f) // 1 round-trip
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(-32f), px(-18f), density, 23f)
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(-32f), px(-1f), density, 23f) // 2 round-trips
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)

        // 4) RIGHT flick (へ) -> DOWN/UP vertical round-trip
        tracker.lock(FlickDirection.RIGHT, px(26f), px(0f))
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(30f), px(18f), density, 23f)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
        tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(30f), px(2f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)

        // 5) Naturally angled (~22°) straight flick UP-RIGHT stays NONE because apex tracks the straight ray!
        tracker.lock(FlickDirection.UP, px(8f), px(-22f))
        val angledStraight = listOf(
            px(11f) to px(-30f),
            px(15f) to px(-40f),
            px(19f) to px(-50f),
            px(23f) to px(-60f)
        )
        for ((x, y) in angledStraight) {
            tracker.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, x, y, density, 23f)
        }
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
    }

    @Test
    fun aiRowTrackpadSensitivityAndDoubleTapSelectionHelper() {
        val defaults = ImeSettings()
        assertEquals(14f, defaults.aiRowTrackpadSensitivityDp, 0.001f)
        val sanitizedLow = SettingsRepository.sanitize(defaults.copy(aiRowTrackpadSensitivityDp = 2f))
        val sanitizedHigh = SettingsRepository.sanitize(defaults.copy(aiRowTrackpadSensitivityDp = 80f))
        assertEquals(6f, sanitizedLow.aiRowTrackpadSensitivityDp, 0.001f)
        assertEquals(36f, sanitizedHigh.aiRowTrackpadSensitivityDp, 0.001f)

        val density = 3f
        val (fastX, fastY) = CandidateAndToolbarStripView.computeAiTrackpadStepPx(8f, density)
        val (slowX, slowY) = CandidateAndToolbarStripView.computeAiTrackpadStepPx(24f, density)
        assertTrue(fastX < slowX)
        assertTrue(fastY < slowY)

        // Double-tap within 340ms and 40dp activates selection mode
        assertTrue(
            CandidateAndToolbarStripView.isAiTrackpadDoubleTap(
                prevTapUpTimeMs = 1000L,
                prevTapUpX = 120f,
                prevTapUpY = 30f,
                downTimeMs = 1200L,
                downX = 150f,
                downY = 36f,
                density = density
            )
        )
        // Too slow (> 340ms) -> normal cursor move, not double-tap selection
        assertFalse(
            CandidateAndToolbarStripView.isAiTrackpadDoubleTap(
                prevTapUpTimeMs = 1000L,
                prevTapUpX = 120f,
                prevTapUpY = 30f,
                downTimeMs = 1450L,
                downX = 125f,
                downY = 30f,
                density = density
            )
        )
        // Too far apart (> 40dp = 120px) -> normal cursor move
        assertFalse(
            CandidateAndToolbarStripView.isAiTrackpadDoubleTap(
                prevTapUpTimeMs = 1000L,
                prevTapUpX = 120f,
                prevTapUpY = 30f,
                downTimeMs = 1150L,
                downX = 300f,
                downY = 30f,
                density = density
            )
        )
    }

    @Test
    fun experimentalDeepFlickDetectsStage1Stage2WithHysteresisAndCancel() {
        val density = 3f
        val px = { dp: Float -> dp * density }
        val tracker = PostFlickDakutenTracker()

        // Flick UP (ふ): normal 28dp -> NONE; deep 50dp -> DAKUTEN (ぶ); deeper 76dp -> HANDAKUTEN (ぷ)
        tracker.lock(FlickDirection.UP, px(0f), px(-25f))
        tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(0f), px(-34f), density, 23f)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)

        tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(0f), px(-50f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        assertEquals(FlickDirection.UP, tracker.lockedDirection)

        // Hysteresis holds DAKUTEN at 42dp (> 39dp exit), clears cleanly below 39dp
        tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(0f), px(-42f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(0f), px(-32f), density, 23f)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)

        // Push all the way to 76dp -> HANDAKUTEN (ぷ / っ / ぅ)
        tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(0f), px(-76f), density, 23f)
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)

        // Returning all the way to center unlocks cleanly
        val unlock = tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(1f), px(-2f), density, 23f)
        assertTrue(unlock.unlockedToCenter)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)

        // Also verify LEFT flick axis (ひ -> び -> ぴ)
        tracker.lock(FlickDirection.LEFT, px(-25f), px(0f))
        tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(-50f), px(2f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        tracker.update(PostFlickDakutenMode.DEEP_FLICK, px(-78f), px(2f), density, 23f)
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)
    }

    @Test
    fun experimentalReturnFlickDetectsSingleAndDoublePistonReturns() {
        val density = 3f
        val px = { dp: Float -> dp * density }
        val tracker = PostFlickDakutenTracker()

        // Flick UP (つ): stay out -> NONE; snap back to center -> DAKUTEN (づ); push out & snap back -> HANDAKUTEN (っ)
        tracker.lock(FlickDirection.UP, px(0f), px(-26f))
        tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(0f), px(-32f), density, 23f)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)

        // Return 1 to center (MUST NOT unlock to CENTER — returning IS the trigger!)
        val ret1 = tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(1f), px(-4f), density, 23f)
        assertFalse(ret1.unlockedToCenter)
        assertTrue(tracker.isLocked)
        assertEquals(FlickDirection.UP, tracker.lockedDirection)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)

        // Push out 2nd time -> stays DAKUTEN while out
        tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(0f), px(-24f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)

        // Return 2 (even slightly overshooting center to +3dp) -> HANDAKUTEN!
        val ret2 = tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(0f), px(3f), density, 23f)
        assertFalse(ret2.unlockedToCenter)
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)

        // Verify RIGHT flick axis (へ -> べ -> ぺ)
        tracker.lock(FlickDirection.RIGHT, px(26f), px(0f))
        tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(30f), px(0f), density, 23f)
        assertEquals(KanaVoicingModifier.NONE, tracker.voicing)
        tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(5f), px(0f), density, 23f)
        assertEquals(KanaVoicingModifier.DAKUTEN, tracker.voicing)
        tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(25f), px(0f), density, 23f)
        tracker.update(PostFlickDakutenMode.RETURN_FLICK, px(2f), px(0f), density, 23f)
        assertEquals(KanaVoicingModifier.HANDAKUTEN, tracker.voicing)
    }

    @Test
    fun experimentalHoldSlideDirectionalModifierSelectsDakutenHandakutenAndSmallKana() {
        val density = 3f
        val px = { dp: Float -> dp * density }
        val filter = ImeSettings().experimentalKanaModifierFilter()

        // は row: Right = ば (DAKUTEN), Up = ぱ (HANDAKUTEN), Left = NONE (no small は), Center/Down = NONE
        assertEquals(
            KanaVoicingModifier.DAKUTEN,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(20f), px(0f), KanaVoicingModifier.NONE, "は", filter, density)
        )
        assertEquals(
            KanaVoicingModifier.HANDAKUTEN,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(0f), px(-20f), KanaVoicingModifier.NONE, "は", filter, density)
        )
        assertEquals(
            KanaVoicingModifier.NONE,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(-20f), px(0f), KanaVoicingModifier.NONE, "は", filter, density)
        )
        assertEquals(
            KanaVoicingModifier.NONE,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(0f), px(20f), KanaVoicingModifier.DAKUTEN, "は", filter, density)
        )

        // つ: Right = づ (DAKUTEN), Left = っ (SMALL_KANA), Up = NONE
        assertEquals(
            KanaVoicingModifier.DAKUTEN,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(20f), px(0f), KanaVoicingModifier.NONE, "つ", filter, density)
        )
        assertEquals(
            KanaVoicingModifier.SMALL_KANA,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(-20f), px(0f), KanaVoicingModifier.NONE, "つ", filter, density)
        )
        assertEquals("っ", FlickAndRomajiTables.applyVoicing("つ", KanaVoicingModifier.SMALL_KANA, filter))
        assertEquals("づ", FlickAndRomajiTables.applyVoicing("つ", KanaVoicingModifier.DAKUTEN, filter))

        // あ: Left = ぁ (SMALL_KANA), Right = NONE; returning to center clears back to NONE
        assertEquals(
            KanaVoicingModifier.SMALL_KANA,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(-20f), px(0f), KanaVoicingModifier.NONE, "あ", filter, density)
        )
        assertEquals(
            KanaVoicingModifier.NONE,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(-3f), px(0f), KanaVoicingModifier.SMALL_KANA, "あ", filter, density)
        )
        assertEquals("ぁ", FlickAndRomajiTables.applyVoicing("あ", KanaVoicingModifier.SMALL_KANA, filter))

        // Legacy boolean backward compatibility: experimentalLongPressDakutenEnabled=true maps to AUTO_CYCLE
        assertEquals(LongPressDakutenMode.OFF, ImeSettings().effectiveLongPressDakutenMode())
        assertEquals(LongPressDakutenMode.AUTO_CYCLE, ImeSettings(experimentalLongPressDakutenEnabled = true).effectiveLongPressDakutenMode())
        assertEquals(LongPressDakutenMode.HOLD_SLIDE, ImeSettings(experimentalLongPressDakutenMode = LongPressDakutenMode.HOLD_SLIDE).effectiveLongPressDakutenMode())

        // Disable-on-flick option restricts long-press strictly to CENTER taps
        val lpAll = ImeSettings(
            experimentalLongPressDakutenMode = LongPressDakutenMode.AUTO_CYCLE,
            experimentalLongPressDisableOnFlick = false
        )
        assertTrue(lpAll.isLongPressModifierAllowedForDirection(FlickDirection.CENTER))
        assertTrue(lpAll.isLongPressModifierAllowedForDirection(FlickDirection.UP))

        val lpTapOnly = lpAll.copy(experimentalLongPressDisableOnFlick = true)
        assertTrue(lpTapOnly.isLongPressModifierAllowedForDirection(FlickDirection.CENTER))
        assertFalse(lpTapOnly.isLongPressModifierAllowedForDirection(FlickDirection.LEFT))
        assertFalse(lpTapOnly.isLongPressModifierAllowedForDirection(FlickDirection.UP))
        assertFalse(lpTapOnly.isLongPressModifierAllowedForDirection(FlickDirection.RIGHT))
        assertFalse(lpTapOnly.isLongPressModifierAllowedForDirection(FlickDirection.DOWN))
    }

    @Test
    fun experimentalUnifiedModifierAiDisambiguatorGeneratesAndRanksCorrectWords() {
        assertFalse(ImeSettings().experimentalUnifiedModifierAiJudgeEnabled)

        // Ambiguous pairs & preview labels
        assertEquals('ば' to 'ぱ', FlickAndRomajiTables.unifiedAmbiguousPair("は"))
        assertEquals('っ' to 'づ', FlickAndRomajiTables.unifiedAmbiguousPair("つ"))
        assertEquals('ぅ' to 'ゔ', FlickAndRomajiTables.unifiedAmbiguousPair("う"))
        assertEquals(null, FlickAndRomajiTables.unifiedAmbiguousPair("か"))
        assertEquals("ば/ぱ", FlickAndRomajiTables.unifiedPreviewLabel("は"))
        assertEquals("っ/づ", FlickAndRomajiTables.unifiedPreviewLabel("つ"))
        assertEquals("が", FlickAndRomajiTables.unifiedPreviewLabel("か"))

        // Slot tracking across insert & backspace
        val slots = mutableListOf<UnifiedKanaDisambiguator.AmbiguousSlot>()
        UnifiedKanaDisambiguator.onCharInserted(slots, 0, 'ば' to 'ぱ') // ば
        UnifiedKanaDisambiguator.onCharInserted(slots, 1, null)        // ばそ
        UnifiedKanaDisambiguator.onCharInserted(slots, 2, null)        // ばそこ
        UnifiedKanaDisambiguator.onCharInserted(slots, 3, null)        // ばそこん
        val readings = UnifiedKanaDisambiguator.generateCandidateReadings("ばそこん", slots)
        assertTrue("ばそこん" in readings)
        assertTrue("ぱそこん" in readings)
        assertEquals(2, readings.size)

        // AI disambiguation: パソコン (known dict + katakana) beats raw ばそこん echo
        val pcRes = UnifiedKanaDisambiguator.selectBestAiConversion(
            basePreedit = "ばそこん",
            variants = listOf(
                UnifiedKanaDisambiguator.EvaluatedAiVariant("ばそこん", "ばそこん", isKnownDictionary = false),
                UnifiedKanaDisambiguator.EvaluatedAiVariant("ぱそこん", "パソコン", isKnownDictionary = true)
            )
        )
        assertNotNull(pcRes)
        assertEquals("ぱそこん", pcRes!!.bestReading)
        assertEquals("パソコン", pcRes.bestOutput)

        // AI disambiguation: つづく -> 続く (Kanji + dzu stem) beats つっく -> つっく
        val tsuzukuSlots = mutableListOf(UnifiedKanaDisambiguator.AmbiguousSlot(1, 'っ', 'づ'))
        val tsuzukuReadings = UnifiedKanaDisambiguator.generateCandidateReadings("つっく", tsuzukuSlots)
        assertEquals("つづく", tsuzukuReadings.first()) // phonotactic scoring ranks つづく ahead of つっく
        val tsuzukuRes = UnifiedKanaDisambiguator.selectBestAiConversion(
            basePreedit = "つっく",
            variants = listOf(
                UnifiedKanaDisambiguator.EvaluatedAiVariant("つっく", "つっく"),
                UnifiedKanaDisambiguator.EvaluatedAiVariant("つづく", "続く")
            )
        )
        assertEquals("つづく", tsuzukuRes!!.bestReading)
        assertEquals("続く", tsuzukuRes.bestOutput)

        // Genuinely dual-valid pair (気付く vs キック) preserves runner-up for 1-tap selection
        val dualRes = UnifiedKanaDisambiguator.selectBestAiConversion(
            basePreedit = "きっく",
            variants = listOf(
                UnifiedKanaDisambiguator.EvaluatedAiVariant("きづく", "気付く"),
                UnifiedKanaDisambiguator.EvaluatedAiVariant("きっく", "キック")
            )
        )
        assertNotNull(dualRes)
        assertEquals("気付く", dualRes!!.bestOutput)
        assertEquals("キック", dualRes.runnerUpOutput)

        // Deletion updates indices cleanly
        UnifiedKanaDisambiguator.onCharDeleted(slots, 0)
        assertTrue(slots.isEmpty())
    }

    @Test
    fun backspaceSwipeDeletePreviewExpandsShrinksAndCancelsCleanly() {
        // 1) English words: step left selects word by word, step right shrinks back to exact boundaries & cancels
        val enText = "hello world mini ime"
        val enStops = mutableListOf(enText.length)
        assertTrue(InputConnectionController.stepPreviewStops(enText, enStops, 1))
        assertEquals("ime", enText.substring(enStops.last(), enText.length))
        assertTrue(InputConnectionController.stepPreviewStops(enText, enStops, 1))
        assertEquals("mini ime", enText.substring(enStops.last(), enText.length))
        assertTrue(InputConnectionController.stepPreviewStops(enText, enStops, 1))
        assertEquals("world mini ime", enText.substring(enStops.last(), enText.length))
        // Overshot! Slide right 1 step -> shrinks cleanly back to "mini ime"
        assertTrue(InputConnectionController.stepPreviewStops(enText, enStops, -1))
        assertEquals("mini ime", enText.substring(enStops.last(), enText.length))
        // Slide right 2 more steps -> cancels completely back to 0 chars selected!
        assertTrue(InputConnectionController.stepPreviewStops(enText, enStops, -2))
        assertEquals(1, enStops.size)
        assertEquals(enText.length, enStops.last())
        assertFalse(InputConnectionController.stepPreviewStops(enText, enStops, -1))

        // 2) Japanese text with punctuation & emojis: respects punctuation and never splits surrogate pairs
        val jaText = "今日は、いい天気😀🎉"
        val jaStops = mutableListOf(jaText.length)
        assertTrue(InputConnectionController.stepPreviewStops(jaText, jaStops, 1))
        val selected1 = jaText.substring(jaStops.last(), jaText.length)
        assertTrue(selected1.contains("😀🎉"))
        assertFalse(Character.isLowSurrogate(selected1.first()))
        // Step further left across punctuation
        assertTrue(InputConnectionController.stepPreviewStops(jaText, jaStops, 2))
        assertEquals(0, jaStops.last())
        // Shrink all the way back -> cancelled cleanly
        assertTrue(InputConnectionController.stepPreviewStops(jaText, jaStops, -jaStops.size))
        assertEquals(jaText.length, jaStops.last())

        // 3) Single newline is treated as its own chunk so previous paragraph isn't swallowed unexpectedly
        val multiLine = "一行目\n"
        val mlStops = mutableListOf(multiLine.length)
        assertTrue(InputConnectionController.stepPreviewStops(multiLine, mlStops, 1))
        assertEquals("\n", multiLine.substring(mlStops.last(), multiLine.length))
    }

    @Test
    fun experimentalDakutenCustomTuningScalesAngleDistancesAndSanitizesSafely() {
        val density = 3f
        val px = { dp: Float -> dp * density }
        val filter = ImeSettings().experimentalKanaModifierFilter()

        // 1) Custom circular turn angle: 30° triggers on a ~36° clockwise turn where 70° stays NONE
        val sensitiveTurn = ExperimentalDakutenTuning(circularTurnAngleDeg = 30f)
        val heavyTurn = ExperimentalDakutenTuning(circularTurnAngleDeg = 70f)
        val t1 = PostFlickDakutenTracker().apply { lock(FlickDirection.UP, px(0f), px(-28f)) }
        t1.update(PostFlickDakutenMode.CIRCULAR_TURN, px(18f), px(-22f), density, 23f, sensitiveTurn)
        assertEquals(KanaVoicingModifier.DAKUTEN, t1.voicing)
        val t2 = PostFlickDakutenTracker().apply { lock(FlickDirection.UP, px(0f), px(-28f)) }
        t2.update(PostFlickDakutenMode.CIRCULAR_TURN, px(18f), px(-22f), density, 23f, heavyTurn)
        assertEquals(KanaVoicingModifier.NONE, t2.voicing)

        // 2) Custom deep-flick extra distance: +14dp triggers at 40dp, whereas +36dp does NOT
        val shortDeep = ExperimentalDakutenTuning(deepFlickExtraDistanceDp = 14f)
        val longDeep = ExperimentalDakutenTuning(deepFlickExtraDistanceDp = 36f)
        val d1 = PostFlickDakutenTracker().apply { lock(FlickDirection.UP, px(0f), px(-24f)) }
        d1.update(PostFlickDakutenMode.DEEP_FLICK, px(0f), px(-40f), density, 23f, shortDeep)
        assertEquals(KanaVoicingModifier.DAKUTEN, d1.voicing)
        val d2 = PostFlickDakutenTracker().apply { lock(FlickDirection.UP, px(0f), px(-24f)) }
        d2.update(PostFlickDakutenMode.DEEP_FLICK, px(0f), px(-40f), density, 23f, longDeep)
        assertEquals(KanaVoicingModifier.NONE, d2.voicing)

        // 3) Custom round-trip slide distance: 9dp triggers on 10dp round-trip, whereas 24dp stays NONE
        val shortSlide = ExperimentalDakutenTuning(slideRoundTripDistanceDp = 9f)
        val wideSlide = ExperimentalDakutenTuning(slideRoundTripDistanceDp = 24f)
        val s1 = PostFlickDakutenTracker().apply { lock(FlickDirection.UP, px(0f), px(-28f)) }
        s1.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(11f), px(-28f), density, 23f, shortSlide)
        s1.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(1f), px(-28f), density, 23f, shortSlide)
        assertEquals(KanaVoicingModifier.DAKUTEN, s1.voicing)
        val s2 = PostFlickDakutenTracker().apply { lock(FlickDirection.UP, px(0f), px(-28f)) }
        s2.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(11f), px(-28f), density, 23f, wideSlide)
        s2.update(PostFlickDakutenMode.PERPENDICULAR_SLIDE, px(1f), px(-28f), density, 23f, wideSlide)
        assertEquals(KanaVoicingModifier.NONE, s2.voicing)

        // 4) Custom hold-slide distance: 10dp triggers at 12dp slide, whereas 26dp stays NONE
        assertEquals(
            KanaVoicingModifier.DAKUTEN,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(12f), 0f, KanaVoicingModifier.NONE, "は", filter, density, enterDistanceDp = 10f)
        )
        assertEquals(
            KanaVoicingModifier.NONE,
            FlickDakutenGesturePhysics.evaluateHoldSlideModifier(px(12f), 0f, KanaVoicingModifier.NONE, "は", filter, density, enterDistanceDp = 26f)
        )

        // 5) SettingsRepository.sanitize clamps out-of-range experimental tuning values safely
        val clamped = SettingsRepository.sanitize(
            ImeSettings(
                experimentalLongPressDelayMs = 20,
                experimentalHoldSlideDistanceDp = 2f,
                experimentalCircularTurnAngleDeg = 180f,
                experimentalSlideRoundTripDistanceDp = 100f,
                experimentalDeepFlickExtraDistanceDp = 1f,
                experimentalReturnFlickPullbackDp = 99f
            )
        )
        assertEquals(150, clamped.experimentalLongPressDelayMs)
        assertEquals(8f, clamped.experimentalHoldSlideDistanceDp, 0.001f)
        assertEquals(90f, clamped.experimentalCircularTurnAngleDeg, 0.001f)
        assertEquals(32f, clamped.experimentalSlideRoundTripDistanceDp, 0.001f)
        assertEquals(12f, clamped.experimentalDeepFlickExtraDistanceDp, 0.001f)
        assertEquals(28f, clamped.experimentalReturnFlickPullbackDp, 0.001f)
    }
}
