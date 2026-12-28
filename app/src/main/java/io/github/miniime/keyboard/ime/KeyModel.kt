package io.github.miniime.keyboard.ime

import androidx.annotation.DrawableRes
import io.github.miniime.keyboard.R
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.KeyboardInputMode

enum class EditShortcut(val label: String, val badge: String) {
    SELECT_ALL("全選択", "全"),
    UNDO("元に戻す", "戻"),
    REDO("やり直し", "進"),
    CUT("切り取り", "切"),
    COPY("コピー", "複"),
    PASTE("貼り付け", "貼")
}

enum class KeyStyle {
    NORMAL,
    SPECIAL,
    PILL_SPECIAL,
    ACCENT,
    SPACEBAR
}

enum class KeySpecialVisual {
    NONE,
    LANG_PILL_JA,
    LANG_PILL_EN,
    KANA_MODIFIER,
    PUNCTUATION_CROSS
}

enum class ShiftState {
    OFF,
    SHIFTED,
    CAPS_LOCK
}

sealed interface KeyAction {
    data class Flick12Key(val groupIndex: Int) : KeyAction
    data class CharKey(
        val primary: String,
        val shifted: String = primary.uppercase(),
        val upFlick: String? = null,
        val longPressEdit: EditShortcut? = null
    ) : KeyAction
    data object ModifierKanaKey : KeyAction
    data object BackspaceKey : KeyAction
    data object EnterKey : KeyAction
    data object SpaceKey : KeyAction
    data object ShiftKey : KeyAction
    data object LanguageSwitchKey : KeyAction
    data class ModeSwitchKey(val targetMode: KeyboardInputMode) : KeyAction
    data object SymbolsPageToggleKey : KeyAction
    data class CursorMoveKey(val dx: Int, val dy: Int) : KeyAction
    data object UndoOrLeftKey : KeyAction
    data object EmojiOpenKey : KeyAction
}

data class KeySpec(
    val label: String,
    val subLabel: String? = null,
    val action: KeyAction,
    val weight: Float = 1f,
    val style: KeyStyle = KeyStyle.NORMAL,
    val row: Int = 0,
    val colStartWeight: Float = 0f,
    val rowSpan: Int = 1,
    val rowStart: Float = row.toFloat(),
    val rowHeight: Float = rowSpan.toFloat(),
    val totalRowWeight: Float = 1f,
    @DrawableRes val iconRes: Int? = null,
    val specialVisual: KeySpecialVisual = KeySpecialVisual.NONE
)

object KeyboardLayouts {

    data class LayoutGrid(
        val rowCount: Int,
        val keys: List<KeySpec>,
        val isTwelveKey: Boolean = false,
        val mode: KeyboardInputMode = KeyboardInputMode.JA_12KEY,
        val isComposing: Boolean = false
    )

    @DrawableRes
    fun resolveEnterIcon(enterLabel: String): Int = when (enterLabel) {
        "検索" -> R.drawable.ic_ime_search
        "移動" -> R.drawable.ic_ime_go
        "送信" -> R.drawable.ic_ime_send
        "次へ" -> R.drawable.ic_ime_tab
        "前へ" -> R.drawable.ic_ime_previous
        "完了" -> R.drawable.ic_ime_done
        else -> R.drawable.ic_ime_enter
    }

    fun build(
        mode: KeyboardInputMode,
        shiftState: ShiftState,
        symbolsPage: Int,
        enterLabel: String,
        spaceLabel: String,
        showLongPressEditBadges: Boolean,
        show12KeyFlickHints: Boolean = false,
        useCustomSpacebarLabel: Boolean = false,
        isComposing: Boolean = false,
        isJapaneseActiveForReturn: Boolean = true,
        enTopRowUpFlickNumber: Boolean = true,
        enBottomCustomKey1: String = "!",
        enBottomCustomKey2: String = "?"
    ): LayoutGrid {
        val enterIcon = resolveEnterIcon(enterLabel)
        val built = when (mode) {
            KeyboardInputMode.JA_12KEY -> buildJa12Key(
                enterLabel = enterLabel,
                enterIcon = enterIcon,
                spaceLabel = spaceLabel,
                showFlickHints = show12KeyFlickHints,
                useCustomSpacebarLabel = useCustomSpacebarLabel,
                isComposing = isComposing
            )
            KeyboardInputMode.JA_QWERTY -> buildQwerty(
                isJapaneseRomaji = true,
                shiftState = shiftState,
                enterLabel = enterLabel,
                enterIcon = enterIcon,
                spaceLabel = if (isComposing) "変換" else spaceLabel,
                showLongPressEditBadges = showLongPressEditBadges,
                topRowUpFlickDigit = enTopRowUpFlickNumber,
                enBottomCustomKey1 = enBottomCustomKey1,
                enBottomCustomKey2 = enBottomCustomKey2
            )
            KeyboardInputMode.EN_QWERTY -> buildQwerty(
                isJapaneseRomaji = false,
                shiftState = shiftState,
                enterLabel = enterLabel,
                enterIcon = enterIcon,
                spaceLabel = spaceLabel,
                showLongPressEditBadges = showLongPressEditBadges,
                topRowUpFlickDigit = enTopRowUpFlickNumber,
                enBottomCustomKey1 = enBottomCustomKey1,
                enBottomCustomKey2 = enBottomCustomKey2
            )
            KeyboardInputMode.NUMPAD -> buildNumpad(enterLabel, enterIcon, isJapaneseActiveForReturn)
            KeyboardInputMode.SYMBOLS -> buildSymbols(symbolsPage, enterLabel, enterIcon, isJapaneseActiveForReturn)
        }
        return built.copy(mode = mode, isComposing = isComposing)
    }

    /**
     * Clean Gboard 12-key layout (5 cols x 4 rows):
     * Row 0: Undo  | あ | か | さ | Backspace
     * Row 1: ◀     | た | な | は | ▶
     * Row 2: 123   | ま | や | ら | 変換 (when composing) / ⎵ (Spacebar when idle)
     * Row 3: あa   | ゛゜大⇔小 | わ | 、。？！… | ↵ (Enter pill)
     */
    private fun buildJa12Key(
        enterLabel: String,
        @DrawableRes enterIcon: Int?,
        spaceLabel: String,
        showFlickHints: Boolean,
        useCustomSpacebarLabel: Boolean,
        isComposing: Boolean
    ): LayoutGrid {
        val keys = mutableListOf<KeySpec>()
        val groups = FlickAndRomajiTables.twelveKeyGroups

        fun addKey(
            row: Int,
            col: Int,
            label: String,
            action: KeyAction,
            style: KeyStyle = KeyStyle.NORMAL,
            subLabel: String? = null,
            @DrawableRes iconRes: Int? = null,
            specialVisual: KeySpecialVisual = KeySpecialVisual.NONE
        ) {
            keys += KeySpec(
                label = label,
                subLabel = subLabel,
                action = action,
                weight = 1f,
                style = style,
                row = row,
                colStartWeight = col.toFloat(),
                rowSpan = 1,
                totalRowWeight = 5f,
                iconRes = iconRes,
                specialVisual = specialVisual
            )
        }

        // Row 0
        addKey(0, 0, "", KeyAction.UndoOrLeftKey, KeyStyle.SPECIAL, iconRes = R.drawable.ic_ime_undo)
        addKey(0, 1, groups[0].center, KeyAction.Flick12Key(0), KeyStyle.NORMAL, if (showFlickHints) "いうえお" else null)
        addKey(0, 2, groups[1].center, KeyAction.Flick12Key(1), KeyStyle.NORMAL, if (showFlickHints) "きくけこ" else null)
        addKey(0, 3, groups[2].center, KeyAction.Flick12Key(2), KeyStyle.NORMAL, if (showFlickHints) "しすせそ" else null)
        addKey(0, 4, "", KeyAction.BackspaceKey, KeyStyle.SPECIAL, iconRes = R.drawable.ic_ime_backspace)

        // Row 1
        addKey(1, 0, "", KeyAction.CursorMoveKey(-1, 0), KeyStyle.SPECIAL, iconRes = R.drawable.ic_ime_triangle_left)
        addKey(1, 1, groups[3].center, KeyAction.Flick12Key(3), KeyStyle.NORMAL, if (showFlickHints) "ちつてと" else null)
        addKey(1, 2, groups[4].center, KeyAction.Flick12Key(4), KeyStyle.NORMAL, if (showFlickHints) "にぬねの" else null)
        addKey(1, 3, groups[5].center, KeyAction.Flick12Key(5), KeyStyle.NORMAL, if (showFlickHints) "ひふへほ" else null)
        addKey(1, 4, "", KeyAction.CursorMoveKey(1, 0), KeyStyle.SPECIAL, iconRes = R.drawable.ic_ime_triangle_right)

        // Row 2: pure "123" key (no emoji icon, opens Numpad by default), space becomes "変換" while composing
        addKey(2, 0, "123", KeyAction.ModeSwitchKey(KeyboardInputMode.NUMPAD), KeyStyle.SPECIAL)
        addKey(2, 1, groups[6].center, KeyAction.Flick12Key(6), KeyStyle.NORMAL, if (showFlickHints) "みむめも" else null)
        addKey(2, 2, groups[7].center, KeyAction.Flick12Key(7), KeyStyle.NORMAL, if (showFlickHints) "「ゆ」よ" else null)
        addKey(2, 3, groups[8].center, KeyAction.Flick12Key(8), KeyStyle.NORMAL, if (showFlickHints) "りるれろ" else null)
        when {
            isComposing -> addKey(2, 4, "変換", KeyAction.SpaceKey, KeyStyle.SPECIAL)
            useCustomSpacebarLabel -> addKey(2, 4, spaceLabel, KeyAction.SpaceKey, KeyStyle.SPACEBAR)
            else -> addKey(2, 4, "", KeyAction.SpaceKey, KeyStyle.SPACEBAR, iconRes = R.drawable.ic_ime_spacebar)
        }

        // Row 3: bottom-left あa is strictly JA/EN switch
        addKey(3, 0, "あa", KeyAction.LanguageSwitchKey, KeyStyle.PILL_SPECIAL, specialVisual = KeySpecialVisual.LANG_PILL_JA)
        addKey(3, 1, "゛゜", KeyAction.ModifierKanaKey, KeyStyle.NORMAL, specialVisual = KeySpecialVisual.KANA_MODIFIER)
        addKey(3, 2, groups[9].center, KeyAction.Flick12Key(9), KeyStyle.NORMAL, if (showFlickHints) "をんー" else null)
        addKey(3, 3, "、。", KeyAction.Flick12Key(10), KeyStyle.NORMAL, specialVisual = KeySpecialVisual.PUNCTUATION_CROSS)
        addKey(3, 4, enterLabel, KeyAction.EnterKey, KeyStyle.ACCENT, iconRes = enterIcon)

        return LayoutGrid(rowCount = 4, keys = keys, isTwelveKey = true)
    }

    private fun buildQwerty(
        isJapaneseRomaji: Boolean,
        shiftState: ShiftState,
        enterLabel: String,
        @DrawableRes enterIcon: Int?,
        spaceLabel: String,
        showLongPressEditBadges: Boolean,
        topRowUpFlickDigit: Boolean,
        enBottomCustomKey1: String = "!",
        enBottomCustomKey2: String = "?"
    ): LayoutGrid {
        val isUpper = shiftState != ShiftState.OFF
        val editShortcuts = mapOf(
            "a" to EditShortcut.SELECT_ALL,
            "z" to EditShortcut.UNDO,
            "y" to EditShortcut.REDO,
            "x" to EditShortcut.CUT,
            "c" to EditShortcut.COPY,
            "v" to EditShortcut.PASTE
        )
        val topRowDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        val row0Chars = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
        val row1Chars = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
        val row2Chars = listOf("z", "x", "c", "v", "b", "n", "m")

        val keys = mutableListOf<KeySpec>()

        row0Chars.forEachIndexed { idx, ch ->
            val shortcut = editShortcuts[ch]
            val upFlick = if (topRowUpFlickDigit) topRowDigits[idx] else null
            val hint = when {
                showLongPressEditBadges && shortcut != null && topRowUpFlickDigit -> "${topRowDigits[idx]}·${shortcut.badge}"
                showLongPressEditBadges && shortcut != null -> shortcut.badge
                topRowUpFlickDigit -> topRowDigits[idx]
                else -> null
            }
            keys += KeySpec(
                label = if (isUpper) ch.uppercase() else ch,
                subLabel = hint,
                action = KeyAction.CharKey(
                    primary = ch,
                    shifted = ch.uppercase(),
                    upFlick = upFlick,
                    longPressEdit = shortcut
                ),
                weight = 1f,
                row = 0,
                colStartWeight = idx.toFloat(),
                totalRowWeight = 10f
            )
        }

        row1Chars.forEachIndexed { idx, ch ->
            val shortcut = editShortcuts[ch]
            val hint = if (showLongPressEditBadges && shortcut != null) shortcut.badge else null
            keys += KeySpec(
                label = if (isUpper) ch.uppercase() else ch,
                subLabel = hint,
                action = KeyAction.CharKey(
                    primary = ch,
                    shifted = ch.uppercase(),
                    upFlick = null,
                    longPressEdit = shortcut
                ),
                weight = 1f,
                row = 1,
                colStartWeight = 0.5f + idx.toFloat(),
                totalRowWeight = 10f
            )
        }

        val shiftIcon = when (shiftState) {
            ShiftState.OFF -> R.drawable.ic_ime_shift
            ShiftState.SHIFTED -> R.drawable.ic_ime_shift_filled
            ShiftState.CAPS_LOCK -> R.drawable.ic_ime_caps_lock
        }
        keys += KeySpec(
            label = "",
            action = KeyAction.ShiftKey,
            weight = 1.5f,
            style = if (shiftState == ShiftState.OFF) KeyStyle.SPECIAL else KeyStyle.ACCENT,
            row = 2,
            colStartWeight = 0f,
            totalRowWeight = 10f,
            iconRes = shiftIcon
        )
        row2Chars.forEachIndexed { idx, ch ->
            val shortcut = editShortcuts[ch]
            val hint = if (showLongPressEditBadges && shortcut != null) shortcut.badge else null
            keys += KeySpec(
                label = if (isUpper) ch.uppercase() else ch,
                subLabel = hint,
                action = KeyAction.CharKey(
                    primary = ch,
                    shifted = ch.uppercase(),
                    upFlick = null,
                    longPressEdit = shortcut
                ),
                weight = 1f,
                row = 2,
                colStartWeight = 1.5f + idx.toFloat(),
                totalRowWeight = 10f
            )
        }
        keys += KeySpec(
            label = "",
            action = KeyAction.BackspaceKey,
            weight = 1.5f,
            style = KeyStyle.SPECIAL,
            row = 2,
            colStartWeight = 8.5f,
            totalRowWeight = 10f,
            iconRes = R.drawable.ic_ime_backspace
        )

        val commaChar = if (isJapaneseRomaji) "、" else ","
        val periodChar = if (isJapaneseRomaji) "。" else "."
        if (isJapaneseRomaji) {
            // Row 3 (JA_QWERTY): あa | 123 | 、 | Space/変換 | 。 | ー | Enter (total weight = 10.0)
            keys += KeySpec(
                label = "あa",
                action = KeyAction.LanguageSwitchKey,
                weight = 1.3f,
                style = KeyStyle.PILL_SPECIAL,
                row = 3,
                colStartWeight = 0f,
                totalRowWeight = 10f,
                specialVisual = KeySpecialVisual.LANG_PILL_JA
            )
            keys += KeySpec(
                label = "123",
                action = KeyAction.ModeSwitchKey(KeyboardInputMode.NUMPAD),
                weight = 1.1f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 1.3f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = commaChar,
                action = KeyAction.CharKey(commaChar, commaChar),
                weight = 0.85f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 2.4f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = spaceLabel,
                action = KeyAction.SpaceKey,
                weight = 3.1f,
                style = KeyStyle.SPACEBAR,
                row = 3,
                colStartWeight = 3.25f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = periodChar,
                action = KeyAction.CharKey(periodChar, periodChar),
                weight = 0.85f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 6.35f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = "ー",
                action = KeyAction.CharKey("-", "-"),
                weight = 0.85f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 7.2f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = enterLabel,
                action = KeyAction.EnterKey,
                weight = 1.95f,
                style = KeyStyle.ACCENT,
                row = 3,
                colStartWeight = 8.05f,
                totalRowWeight = 10f,
                iconRes = enterIcon
            )
        } else {
            // Row 3 (EN_QWERTY): あa | 123 | , | Space | . | [custom1 (!)] | [custom2 (?)] | Enter (total weight = 10.0)
            val customKey1 = enBottomCustomKey1.trim().ifEmpty { "!" }
            val customKey2 = enBottomCustomKey2.trim().ifEmpty { "?" }
            keys += KeySpec(
                label = "あa",
                action = KeyAction.LanguageSwitchKey,
                weight = 1.2f,
                style = KeyStyle.PILL_SPECIAL,
                row = 3,
                colStartWeight = 0f,
                totalRowWeight = 10f,
                specialVisual = KeySpecialVisual.LANG_PILL_EN
            )
            keys += KeySpec(
                label = "123",
                action = KeyAction.ModeSwitchKey(KeyboardInputMode.NUMPAD),
                weight = 1.0f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 1.2f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = commaChar,
                action = KeyAction.CharKey(commaChar, commaChar),
                weight = 0.75f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 2.2f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = spaceLabel,
                action = KeyAction.SpaceKey,
                weight = 2.95f,
                style = KeyStyle.SPACEBAR,
                row = 3,
                colStartWeight = 2.95f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = periodChar,
                action = KeyAction.CharKey(periodChar, periodChar),
                weight = 0.8f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 5.9f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = customKey1,
                action = KeyAction.CharKey(customKey1, customKey1),
                weight = 0.8f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 6.7f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = customKey2,
                action = KeyAction.CharKey(customKey2, customKey2),
                weight = 0.8f,
                style = KeyStyle.SPECIAL,
                row = 3,
                colStartWeight = 7.5f,
                totalRowWeight = 10f
            )
            keys += KeySpec(
                label = enterLabel,
                action = KeyAction.EnterKey,
                weight = 1.7f,
                style = KeyStyle.ACCENT,
                row = 3,
                colStartWeight = 8.3f,
                totalRowWeight = 10f,
                iconRes = enterIcon
            )
        }

        return LayoutGrid(rowCount = 4, keys = keys, isTwelveKey = false)
    }

    /**
     * Numpad layout (default when pressing 123):
     * - Left column (col 0): +, -, *, / evenly stacked over rows 0..2, with あa pill at row 3.
     * - Center 3 columns: 1-9 and bottom row `,`, `0`, `.`.
     * - Right column (col 4): Backspace, 記号, Space, Enter.
     */
    private fun buildNumpad(
        enterLabel: String,
        @DrawableRes enterIcon: Int?,
        isJapaneseReturn: Boolean
    ): LayoutGrid {
        val keys = mutableListOf<KeySpec>()

        // Left operator column: +, -, *, / stacked cleanly across the top 3 rows (0.75 row each)
        val leftOps = listOf("+", "-", "*", "/")
        leftOps.forEachIndexed { idx, op ->
            keys += KeySpec(
                label = op,
                action = KeyAction.CharKey(op, op),
                weight = 1f,
                style = KeyStyle.SPECIAL,
                row = idx.coerceAtMost(2),
                colStartWeight = 0f,
                rowStart = idx * 0.75f,
                rowHeight = 0.75f,
                totalRowWeight = 5f
            )
        }
        // Bottom-left return pill (row 3, col 0)
        keys += KeySpec(
            label = "あa",
            action = KeyAction.LanguageSwitchKey,
            weight = 1f,
            style = KeyStyle.PILL_SPECIAL,
            row = 3,
            colStartWeight = 0f,
            totalRowWeight = 5f,
            specialVisual = if (isJapaneseReturn) KeySpecialVisual.LANG_PILL_JA else KeySpecialVisual.LANG_PILL_EN
        )

        // Columns 1..4 across rows 0..3
        val centerAndRightRows = listOf(
            listOf("1" to KeyStyle.NORMAL, "2" to KeyStyle.NORMAL, "3" to KeyStyle.NORMAL, "BS" to KeyStyle.SPECIAL),
            listOf("4" to KeyStyle.NORMAL, "5" to KeyStyle.NORMAL, "6" to KeyStyle.NORMAL, "SYM" to KeyStyle.SPECIAL),
            listOf("7" to KeyStyle.NORMAL, "8" to KeyStyle.NORMAL, "9" to KeyStyle.NORMAL, "SP" to KeyStyle.SPACEBAR),
            listOf("," to KeyStyle.NORMAL, "0" to KeyStyle.NORMAL, "." to KeyStyle.NORMAL, "ENT" to KeyStyle.ACCENT)
        )
        centerAndRightRows.forEachIndexed { r, row ->
            row.forEachIndexed { idx, (lbl, style) ->
                val c = idx + 1
                val action = when (lbl) {
                    "BS" -> KeyAction.BackspaceKey
                    "SP" -> KeyAction.SpaceKey
                    "SYM" -> KeyAction.ModeSwitchKey(KeyboardInputMode.SYMBOLS)
                    "ENT" -> KeyAction.EnterKey
                    else -> KeyAction.CharKey(lbl, lbl)
                }
                val icon = when (lbl) {
                    "BS" -> R.drawable.ic_ime_backspace
                    "SP" -> R.drawable.ic_ime_spacebar
                    "ENT" -> enterIcon
                    else -> null
                }
                val dispLabel = when (lbl) {
                    "BS", "SP" -> ""
                    "SYM" -> "記号"
                    "ENT" -> enterLabel
                    else -> lbl
                }
                keys += KeySpec(
                    label = dispLabel,
                    action = action,
                    weight = 1f,
                    style = style,
                    row = r,
                    colStartWeight = c.toFloat(),
                    totalRowWeight = 5f,
                    iconRes = icon
                )
            }
        }
        return LayoutGrid(rowCount = 4, keys = keys, isTwelveKey = true)
    }

    private fun buildSymbols(
        page: Int,
        enterLabel: String,
        @DrawableRes enterIcon: Int?,
        isJapaneseReturn: Boolean
    ): LayoutGrid {
        val page0Row0 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        val page0Row1 = listOf("@", "#", "¥", "_", "&", "-", "+", "(", ")", "/")
        val page0Row2 = listOf("*", "\"", "'", ":", ";", "!", "?")

        val page1Row0 = listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ")
        val page1Row1 = listOf("£", "¢", "€", "$", "^", "°", "=", "{", "}", "\\")
        val page1Row2 = listOf("%", "©", "®", "™", "✓", "[", "]")

        val r0 = if (page == 0) page0Row0 else page1Row0
        val r1 = if (page == 0) page0Row1 else page1Row1
        val r2 = if (page == 0) page0Row2 else page1Row2

        val keys = mutableListOf<KeySpec>()
        r0.forEachIndexed { i, ch ->
            keys += KeySpec(ch, action = KeyAction.CharKey(ch, ch), row = 0, colStartWeight = i.toFloat(), totalRowWeight = 10f)
        }
        r1.forEachIndexed { i, ch ->
            keys += KeySpec(ch, action = KeyAction.CharKey(ch, ch), row = 1, colStartWeight = i.toFloat(), totalRowWeight = 10f)
        }
        keys += KeySpec(
            label = if (page == 0) "=\\<" else "1/2",
            action = KeyAction.SymbolsPageToggleKey,
            weight = 1.5f,
            style = KeyStyle.SPECIAL,
            row = 2,
            colStartWeight = 0f,
            totalRowWeight = 10f
        )
        r2.forEachIndexed { i, ch ->
            keys += KeySpec(ch, action = KeyAction.CharKey(ch, ch), row = 2, colStartWeight = 1.5f + i.toFloat(), totalRowWeight = 10f)
        }
        keys += KeySpec(
            label = "",
            action = KeyAction.BackspaceKey,
            weight = 1.5f,
            style = KeyStyle.SPECIAL,
            row = 2,
            colStartWeight = 8.5f,
            totalRowWeight = 10f,
            iconRes = R.drawable.ic_ime_backspace
        )

        // Bottom-left is あa (return to JA/EN), next is 123 (Numpad)
        keys += KeySpec(
            "あa",
            action = KeyAction.LanguageSwitchKey,
            weight = 1.6f,
            style = KeyStyle.PILL_SPECIAL,
            row = 3,
            colStartWeight = 0f,
            totalRowWeight = 10f,
            specialVisual = if (isJapaneseReturn) KeySpecialVisual.LANG_PILL_JA else KeySpecialVisual.LANG_PILL_EN
        )
        keys += KeySpec("123", action = KeyAction.ModeSwitchKey(KeyboardInputMode.NUMPAD), weight = 1.2f, style = KeyStyle.SPECIAL, row = 3, colStartWeight = 1.6f, totalRowWeight = 10f)
        keys += KeySpec("「", action = KeyAction.CharKey("「", "「"), weight = 1.0f, style = KeyStyle.SPECIAL, row = 3, colStartWeight = 2.8f, totalRowWeight = 10f)
        keys += KeySpec("", action = KeyAction.SpaceKey, weight = 3.2f, style = KeyStyle.SPACEBAR, row = 3, colStartWeight = 3.8f, totalRowWeight = 10f, iconRes = R.drawable.ic_ime_spacebar)
        keys += KeySpec("」", action = KeyAction.CharKey("」", "」"), weight = 1.0f, style = KeyStyle.SPECIAL, row = 3, colStartWeight = 7.0f, totalRowWeight = 10f)
        keys += KeySpec(enterLabel, action = KeyAction.EnterKey, weight = 2.0f, style = KeyStyle.ACCENT, row = 3, colStartWeight = 8.0f, totalRowWeight = 10f, iconRes = enterIcon)

        return LayoutGrid(rowCount = 4, keys = keys, isTwelveKey = false)
    }
}
