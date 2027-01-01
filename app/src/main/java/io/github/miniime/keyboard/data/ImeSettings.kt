package io.github.miniime.keyboard.data

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import io.github.miniime.keyboard.R
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.KanaModifierFilter
import io.github.miniime.keyboard.engine.KeyboardInputMode
import io.github.miniime.keyboard.ime.ExperimentalDakutenTuning
import kotlinx.serialization.Serializable

@Serializable
enum class JapaneseKeyboardLayout(val label: String) {
    TWELVE_KEY("12キー（フリック）"),
    QWERTY_ROMAJI("QWERTY（ローマ字）");

    fun toInputMode(): KeyboardInputMode = when (this) {
        TWELVE_KEY -> KeyboardInputMode.JA_12KEY
        QWERTY_ROMAJI -> KeyboardInputMode.JA_QWERTY
    }

    companion object {
        fun fromInputMode(mode: KeyboardInputMode): JapaneseKeyboardLayout? = when (mode) {
            KeyboardInputMode.JA_12KEY -> TWELVE_KEY
            KeyboardInputMode.JA_QWERTY -> QWERTY_ROMAJI
            else -> null
        }
    }
}

@Serializable
enum class ConvertKeyBehavior(val label: String) {
    CANDIDATE_CYCLE("通常変換（候補を順に選択）"),
    SCRIPT_CYCLE("文字種切替（ひらがな→カタカナ…）")
}

@Serializable
enum class LongPressDakutenMode(val label: String) {
    OFF("オフ"),
    AUTO_CYCLE("長押しで自動切替"),
    HOLD_SLIDE("ホールド→スライド切替")
}

@Serializable
enum class PostFlickDakutenMode(val label: String) {
    OFF("オフ"),
    CIRCULAR_TURN("指を回す（右回り・左回り）"),
    PERPENDICULAR_SLIDE("往復スライド（上下↔左右）"),
    DEEP_FLICK("2段階フリック（深く伸ばす）"),
    RETURN_FLICK("フリック戻し（中央へ戻る）")
}

@Serializable
enum class OneHandedMode {
    OFF,
    LEFT,
    RIGHT
}

@Serializable
enum class FlickIndicatorStyle(val label: String) {
    EDGE_BAR("端バー表示"),
    EDGE_BAR_AND_POPUP("端バー ＋ 5方向ポップアップ"),
    FLOWER_POPUP("5方向ポップアップ"),
    NONE("非表示")
}

@Serializable
enum class ZenzaiPromptFormat(val label: String) {
    V3("zenz-v3 系（v3.5 / v3.2 / v3.1）"),
    SWEET_ZENZ("sweet-zenz 系（v1.2 / v1.1 / v1）"),
    V2("zenz-v2 系（v2.5 / v2）"),
    V1("zenz-v1")
}

@Serializable
enum class ThemeMode(val displayName: String) {
    MATERIAL_YOU("Material You"),
    LIGHT_GBOARD("標準ライト"),
    DARK_GBOARD("標準ダーク"),
    AMOLED_DARK("AMOLED 黒"),
    OCEAN_BLUE("オーシャン"),
    SAKURA_PINK("サクラ"),
    FOREST_GREEN("フォレスト"),
    LAVENDER_MIST("ラベンダー"),
    FROSTED_GLASS_LIGHT("すりガラス (明)"),
    FROSTED_GLASS_DARK("すりガラス (暗)"),
    CUSTOM("カスタム ZIP")
}

@Serializable
enum class DarkModePolicy {
    SYSTEM,
    LIGHT,
    DARK
}

@Serializable
enum class SearchEnginePreset(val label: String, val urlTemplate: String) {
    GOOGLE("Google", "https://www.google.com/search?q=%s"),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
    STARTPAGE("Startpage", "https://www.startpage.com/sp/search?query=%s"),
    YAHOO_JP("Yahoo! JAPAN", "https://search.yahoo.co.jp/search?p=%s"),
    CUSTOM("カスタムURL", "https://www.google.com/search?q=%s")
}

@Serializable
enum class ToolbarActionId(val label: String, @DrawableRes val iconRes: Int) {
    CLIPBOARD("クリップボード", R.drawable.ic_ime_clipboard),
    LIVE_CONVERSION("ライブ変換", R.drawable.ic_ime_live_convert),
    LIVE_EDITOR_MIRROR("直接反映", R.drawable.ic_ime_live_mirror),
    PRIVATE_MODE("プライベート", R.drawable.ic_ime_private_mode),
    SNIPPETS("定型文", R.drawable.ic_ime_snippets),
    TEXT_EDIT("テキスト編集", R.drawable.ic_ime_text_edit),
    WEB_SEARCH("Web検索", R.drawable.ic_ime_search),
    EMOJI("絵文字", R.drawable.ic_ime_emoji),
    KAOMOJI("顔文字", R.drawable.ic_ime_kaomoji),
    ONE_HANDED("片手モード", R.drawable.ic_ime_one_handed),
    SETTINGS("設定", R.drawable.ic_ime_settings),
    SELECT_ALL("全選択", R.drawable.ic_ime_select_all),
    CUT("切り取り", R.drawable.ic_ime_cut),
    COPY("コピー", R.drawable.ic_ime_copy),
    PASTE("貼り付け", R.drawable.ic_ime_paste),
    UNDO("元に戻す", R.drawable.ic_ime_undo),
    REDO("やり直し", R.drawable.ic_ime_redo),
    FORWARD_DELETE("前方削除 (Del)", R.drawable.ic_ime_forward_delete),
    LINE_START("行頭移動", R.drawable.ic_ime_line_start),
    LINE_END("行末移動", R.drawable.ic_ime_line_end),
    TAB_KEY("Tab", R.drawable.ic_ime_tab),
    CURSOR_LEFT("カーソル左", R.drawable.ic_ime_arrow_left),
    CURSOR_RIGHT("カーソル右", R.drawable.ic_ime_arrow_right),
    LAYOUT_SWITCH("配列切替", R.drawable.ic_ime_keyboard_layout);

    val isNavigationEditKey: Boolean
        get() = this == LINE_START ||
            this == LINE_END ||
            this == TAB_KEY ||
            this == CURSOR_LEFT ||
            this == CURSOR_RIGHT ||
            this == FORWARD_DELETE
}

@Immutable
@Serializable
data class ImeSettings(
    // --- Basic Typing & Japanese Flick ---
    val jaPortraitLayout: JapaneseKeyboardLayout = JapaneseKeyboardLayout.TWELVE_KEY,
    val jaLandscapeLayout: JapaneseKeyboardLayout = JapaneseKeyboardLayout.QWERTY_ROMAJI,
    val jaFlickOnly: Boolean = true,
    val flickSensitivityDp: Float = 23f,
    val showFlickGuidePopup: Boolean = true,
    val flickIndicatorStyle: FlickIndicatorStyle = FlickIndicatorStyle.EDGE_BAR,
    val flickIndicatorColorArgb: Long = 0xFF3B82F6L, // 0L = follow theme accent
    val flickIndicatorThicknessDp: Float = 4.5f,
    val flickIndicatorLengthRatio: Float = 0.50f,
    val emojiCandidatesEnabled: Boolean = true,
    val jaEnglishCandidatesEnabled: Boolean = true,
    val convertKeyBehavior: ConvertKeyBehavior = ConvertKeyBehavior.CANDIDATE_CYCLE,
    val jaHalfWidthSpace: Boolean = false,
    val autoCursorInsideBrackets: Boolean = true,
    val liveConversionEnabled: Boolean = true,
    val liveConversionMirrorToEditor: Boolean = true,
    val liveConversionLearningEnabled: Boolean = true,
    val liveConversionUserDictionaryEnabled: Boolean = false,
    val liveMirrorSettleDelayMs: Int = 280,
    val learningEnabled: Boolean = true,
    val correctionLearningEnabled: Boolean = true,
    val learningMaxReadingChars: Int = 10,
    val privateModeEnabled: Boolean = false,

    // --- Experimental Typo Prevention (default ON; each individually toggleable back to baseline) ---
    val spatialTypoCorrectionEnabled: Boolean = true,
    val liftoffDriftFilterEnabled: Boolean = true,
    val autoFlickAngleCalibrationEnabled: Boolean = true,
    val autoHitboxCalibrationEnabled: Boolean = true,

    // --- On-Device Zenzai AI Conversion (100% Offline, local GGUF + llama.cpp) ---
    val aiConversionEnabled: Boolean = false,
    val aiModelPath: String? = null,
    val aiModelDisplayName: String? = null,
    val aiPromptFormat: ZenzaiPromptFormat = ZenzaiPromptFormat.V3,
    val aiDebounceMs: Int = 140,
    val aiThreads: Int = 3,
    val aiContextMaxChars: Int = 40,
    val aiCandidateInsertTop: Boolean = true,
    val aiDedicatedTopRowEnabled: Boolean = true,
    val aiHighlightColorEnabled: Boolean = true,
    val aiHighlightColorArgb: Long = 0xFF60A5FAL, // 0L = follow theme accent
    val show12KeyFlickHints: Boolean = false,
    val showKeyPressHighlight: Boolean = true,
    val showCharKeyPopup: Boolean = false,
    val enTopRowUpFlickNumber: Boolean = true,
    val enBottomCustomKey1: String = "!",
    val enBottomCustomKey2: String = "?",
    val englishAutoCorrect: Boolean = true,
    val englishAutoCapitalize: Boolean = false,
    val englishAutoSpaceAfterWord: Boolean = false,
    val oneHandedMode: OneHandedMode = OneHandedMode.OFF,
    val oneHandedWidthRatio: Float = 0.82f,
    val hapticFeedbackEnabled: Boolean = true,
    val hapticStrengthMs: Int = 14,
    val soundFeedbackEnabled: Boolean = false,

    // --- GboardWu Editing, Cursor & Gestures (clean Gboard defaults; all toggleable) ---
    val spacebarTrackpadHorizontal: Boolean = false,
    val spacebarTrackpadVertical: Boolean = false,
    val trackpadSensitivityDp: Float = 14f,
    val aiRowTrackpadSensitivityDp: Float = 14f,
    val backspaceSwipeDeleteWord: Boolean = false,
    val backspaceRightSwipeRestore: Boolean = false,
    val shiftBackspaceForwardDelete: Boolean = false,
    val longPressEditShortcuts: Boolean = false,
    val toolbarEditKeysEnabled: Boolean = false,
    val candidateBarSwipeDownDismiss: Boolean = false,

    // --- Experimental 12-Key Dakuten / Handakuten / Small-Kana Gestures (default OFF) ---
    val experimentalLongPressDakutenEnabled: Boolean = false,
    val experimentalLongPressDakutenMode: LongPressDakutenMode = LongPressDakutenMode.OFF,
    val experimentalLongPressDisableOnFlick: Boolean = false,
    val experimentalPostFlickDakutenMode: PostFlickDakutenMode = PostFlickDakutenMode.OFF,
    val experimentalUnifiedModifierAiJudgeEnabled: Boolean = false,
    val experimentalGestureSmallVowelRowEnabled: Boolean = true,
    val experimentalGestureVuDakutenEnabled: Boolean = true,
    val experimentalGestureSmallTsuEnabled: Boolean = true,
    val experimentalGestureSmallYaRowEnabled: Boolean = true,
    val experimentalGestureSmallWaEnabled: Boolean = true,
    val experimentalLongPressDelayMs: Int = 300,
    val experimentalHoldSlideDistanceDp: Float = 16f,
    val experimentalCircularTurnAngleDeg: Float = 46f,
    val experimentalSlideRoundTripDistanceDp: Float = 14f,
    val experimentalDeepFlickExtraDistanceDp: Float = 24f,
    val experimentalReturnFlickPullbackDp: Float = 12f,

    // --- Toolbar & Utilities (all toggleable) ---
    val toolbarItems: List<ToolbarActionId> = defaultToolbarItems(),
    val hiddenToolbarItems: Set<ToolbarActionId> = defaultHiddenToolbarItems(),
    val clipboardEnabled: Boolean = true,
    val clipboardMaxItems: Int = 50,
    val clipboardRetentionHours: Int = 24, // -1 = unlimited
    val clipboardMaxCharsPerItem: Int = 2000,
    val clipboardPreviewLines: Int = 2,
    val snippetsEnabled: Boolean = true,
    val floatingWebSearchEnabled: Boolean = true,
    val searchEnginePreset: SearchEnginePreset = SearchEnginePreset.GOOGLE,
    val customSearchUrlTemplate: String = "https://www.google.com/search?q=%s",
    val emojiPickerEnabled: Boolean = true,
    val kaomojiPickerEnabled: Boolean = true,

    // --- Appearance & Theme Customization (clean Gboard defaults; all toggleable) ---
    val themeMode: ThemeMode = ThemeMode.MATERIAL_YOU,
    val darkModePolicy: DarkModePolicy = DarkModePolicy.SYSTEM,
    val frostedGlassEnabled: Boolean = false,
    val frostedGlassBlurRadius: Int = 42,
    val backgroundOpacity: Float = 1.0f,
    val keyboardHeightScale: Float = 1.0f,
    val horizontalMarginDp: Float = 0f,
    val bottomMarginDp: Float = 0f,
    val panelCornerRadiusDp: Float = 0f,
    val keyBorderEnabled: Boolean = false,
    val show12KeySideDividers: Boolean = true,
    val keyCornerRadiusDp: Float = 8f,
    val keyFontScale: Float = 1.0f,
    val spacebarCustomEnabled: Boolean = false,
    val spacebarCustomLabel: String = "Mini IME",
    val spacebarCustomBgArgb: Long = 0L,
    val spacebarCustomTextArgb: Long = 0L,
    val activeCustomThemeId: String? = null,
    val backgroundImagePath: String? = null,
    val backgroundImageDimAlpha: Float = 0.35f
) {
    fun effectiveLongPressDakutenMode(): LongPressDakutenMode = when {
        experimentalLongPressDakutenMode != LongPressDakutenMode.OFF -> experimentalLongPressDakutenMode
        experimentalLongPressDakutenEnabled -> LongPressDakutenMode.AUTO_CYCLE
        else -> LongPressDakutenMode.OFF
    }

    fun isLongPressModifierAllowedForDirection(direction: FlickDirection): Boolean =
        effectiveLongPressDakutenMode() != LongPressDakutenMode.OFF &&
            (!experimentalLongPressDisableOnFlick || direction == FlickDirection.CENTER)

    fun experimentalDakutenTuning(): ExperimentalDakutenTuning = ExperimentalDakutenTuning(
        longPressDelayMs = experimentalLongPressDelayMs,
        holdSlideDistanceDp = experimentalHoldSlideDistanceDp,
        circularTurnAngleDeg = experimentalCircularTurnAngleDeg,
        slideRoundTripDistanceDp = experimentalSlideRoundTripDistanceDp,
        deepFlickExtraDistanceDp = experimentalDeepFlickExtraDistanceDp,
        returnFlickPullbackDp = experimentalReturnFlickPullbackDp
    )

    fun experimentalKanaModifierFilter(): KanaModifierFilter = KanaModifierFilter(
        allowSmallVowelRow = experimentalGestureSmallVowelRowEnabled,
        allowVuDakuten = experimentalGestureVuDakutenEnabled,
        allowSmallTsu = experimentalGestureSmallTsuEnabled,
        allowSmallYaRow = experimentalGestureSmallYaRowEnabled,
        allowSmallWa = experimentalGestureSmallWaEnabled
    )

    /**
     * Ensures newly added ToolbarActionId entries are always appended to saved order lists,
     * while excluding retired actions (such as ONE_HANDED) kept only for backup deserialization.
     */
    fun normalizedToolbarItems(): List<ToolbarActionId> {
        val ordered = LinkedHashSet<ToolbarActionId>()
        for (item in toolbarItems) {
            if (item != ToolbarActionId.ONE_HANDED) ordered.add(item)
        }
        for (item in ToolbarActionId.entries) {
            if (item != ToolbarActionId.ONE_HANDED) ordered.add(item)
        }
        return ordered.toList()
    }

    /**
     * Resolves visible toolbar items respecting per-button toggles and active utility master switches.
     * Snippets / Emoji / Kaomoji are always available and controlled solely by toolbar visibility.
     */
    fun visibleToolbarItems(): List<ToolbarActionId> {
        return normalizedToolbarItems().filter { action ->
            if (action in hiddenToolbarItems) return@filter false
            when (action) {
                ToolbarActionId.CLIPBOARD -> clipboardEnabled
                ToolbarActionId.WEB_SEARCH -> floatingWebSearchEnabled
                else -> true
            }
        }
    }

    /**
     * Resolves hidden toolbar items (available to re-add in settings) in a clean separated list.
     */
    fun hiddenToolbarItemsList(): List<ToolbarActionId> {
        return normalizedToolbarItems().filter { action ->
            action in hiddenToolbarItems
        }
    }

    companion object {
        fun defaultToolbarItems(): List<ToolbarActionId> = listOf(
            ToolbarActionId.LIVE_CONVERSION,
            ToolbarActionId.CLIPBOARD,
            ToolbarActionId.SNIPPETS,
            ToolbarActionId.TEXT_EDIT,
            ToolbarActionId.EMOJI,
            ToolbarActionId.SETTINGS,
            ToolbarActionId.LIVE_EDITOR_MIRROR,
            ToolbarActionId.WEB_SEARCH,
            ToolbarActionId.SELECT_ALL,
            ToolbarActionId.CUT,
            ToolbarActionId.COPY,
            ToolbarActionId.PASTE,
            ToolbarActionId.UNDO,
            ToolbarActionId.REDO,
            ToolbarActionId.KAOMOJI,
            ToolbarActionId.LINE_START,
            ToolbarActionId.LINE_END,
            ToolbarActionId.TAB_KEY,
            ToolbarActionId.CURSOR_LEFT,
            ToolbarActionId.CURSOR_RIGHT,
            ToolbarActionId.FORWARD_DELETE,
            ToolbarActionId.LAYOUT_SWITCH,
            ToolbarActionId.PRIVATE_MODE
        )

        fun defaultHiddenToolbarItems(): Set<ToolbarActionId> = setOf(
            ToolbarActionId.LINE_START,
            ToolbarActionId.LINE_END,
            ToolbarActionId.TAB_KEY,
            ToolbarActionId.CURSOR_LEFT,
            ToolbarActionId.CURSOR_RIGHT,
            ToolbarActionId.FORWARD_DELETE,
            ToolbarActionId.LAYOUT_SWITCH,
            ToolbarActionId.PRIVATE_MODE
        )
    }
}
