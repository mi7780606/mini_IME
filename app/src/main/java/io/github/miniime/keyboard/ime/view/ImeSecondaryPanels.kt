package io.github.miniime.keyboard.ime.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import io.github.miniime.keyboard.R
import io.github.miniime.keyboard.data.ClipboardEntity
import io.github.miniime.keyboard.data.EmojiAndKaomojiCatalog
import io.github.miniime.keyboard.data.EmojiCategory
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.KaomojiCategory
import io.github.miniime.keyboard.data.OneHandedMode
import io.github.miniime.keyboard.data.SnippetEntity
import io.github.miniime.keyboard.data.ToolbarActionId
import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.ime.EditShortcut
import io.github.miniime.keyboard.theme.ResolvedTheme
import io.github.miniime.keyboard.theme.ThemeResolver

private fun View.dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
private fun View.isLandscapeOrientation(): Boolean =
    resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

/**
 * Safely updates panel height without replacing FrameLayout.LayoutParams with LinearLayout.LayoutParams
 * (prevents ClassCastException when panels hosted inside FrameLayout re-render dynamically).
 */
private fun View.applyHostPanelHeight(heightPx: Int) {
    val existing = layoutParams
    if (existing is FrameLayout.LayoutParams) {
        if (existing.width != ViewGroup.LayoutParams.MATCH_PARENT || existing.height != heightPx) {
            existing.width = ViewGroup.LayoutParams.MATCH_PARENT
            existing.height = heightPx
            layoutParams = existing
        }
    } else {
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx)
    }
}

private fun makeRoundedBg(color: Int, radiusPx: Float, strokeColor: Int = 0): GradientDrawable {
    return GradientDrawable().apply {
        cornerRadius = radiusPx
        setColor(color)
        if (strokeColor != 0) {
            setStroke(1, strokeColor)
        }
    }
}

private fun makeMonochromeIconView(
    context: Context,
    @DrawableRes iconRes: Int,
    tintColor: Int,
    sizeDp: Float = 20f,
    desc: String = ""
): ImageView {
    return ImageView(context).apply {
        setImageResource(iconRes)
        setColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = desc
        val px = (sizeDp * resources.displayMetrics.density).toInt()
        layoutParams = LinearLayout.LayoutParams(px, px)
    }
}

/**
 * All Tools Grid Panel opened from the top-left 4-square toolbar button.
 * Lets the user launch EVERY available tool, including items not pinned to the top toolbar.
 */
class ToolsGridPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onToolSelected(action: ToolbarActionId)
        fun onToolLongPressDragStart(action: ToolbarActionId)
        fun onOpenToolbarSettings()
        fun onClose()
    }

    var listener: Listener? = null

    private var lastSettings: ImeSettings = ImeSettings()
    private var lastTheme: ResolvedTheme? = null
    private var gridScrollView: ScrollView? = null
    private val tileViews = LinkedHashMap<ToolbarActionId, LinearLayout>()
    private var draggingAction: ToolbarActionId? = null
    private var dragHoverTarget: ToolbarDropTarget? = null
    private val hitLoc = IntArray(2)
    private val autoScrollHandler = Handler(Looper.getMainLooper())
    private var autoScrollDeltaPx: Int = 0
    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            val scroller = gridScrollView
            if (scroller == null || autoScrollDeltaPx == 0) return
            scroller.scrollBy(0, autoScrollDeltaPx)
            autoScrollHandler.postDelayed(this, 16L)
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(8f), dp(6f), dp(8f), dp(8f))
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopAutoScroll()
    }

    fun autoScrollDuringDrag(rawY: Float) {
        val scroller = gridScrollView ?: run {
            stopAutoScroll()
            return
        }
        scroller.getLocationOnScreen(hitLoc)
        val top = hitLoc[1].toFloat()
        val bottom = (hitLoc[1] + scroller.height).toFloat()
        val edgeZone = dp(28f).toFloat()
        val step = dp(6f).coerceAtLeast(4)
        val desiredDelta = when {
            rawY in top..(top + edgeZone) -> -step
            rawY in (bottom - edgeZone)..bottom -> step
            else -> 0
        }
        if (desiredDelta == 0) {
            stopAutoScroll()
        } else if (autoScrollDeltaPx != desiredDelta) {
            autoScrollDeltaPx = desiredDelta
            autoScrollHandler.removeCallbacks(autoScrollRunnable)
            autoScrollHandler.post(autoScrollRunnable)
        }
    }

    fun stopAutoScroll() {
        autoScrollDeltaPx = 0
        autoScrollHandler.removeCallbacks(autoScrollRunnable)
    }

    fun setDragHighlight(dragged: ToolbarActionId?, hovered: ToolbarDropTarget?) {
        if (draggingAction == dragged && dragHoverTarget == hovered) return
        draggingAction = dragged
        dragHoverTarget = hovered
        val t = lastTheme ?: return
        for ((tool, cell) in tileViews) {
            applyTileStyle(cell, tool, lastSettings, t)
        }
    }

    fun hitTestToolTile(rawX: Float, rawY: Float): ToolbarDropTarget? {
        val scroller = gridScrollView ?: return null
        scroller.getLocationOnScreen(hitLoc)
        val sLeft = hitLoc[0].toFloat()
        val sTop = hitLoc[1].toFloat()
        val sRight = (hitLoc[0] + scroller.width).toFloat()
        val sBottom = (hitLoc[1] + scroller.height).toFloat()
        if (rawX !in sLeft..sRight || rawY !in sTop..sBottom) return null

        for ((tool, cell) in tileViews) {
            if (cell.width <= 0 || cell.height <= 0) continue
            cell.getLocationOnScreen(hitLoc)
            val left = hitLoc[0].toFloat()
            val top = hitLoc[1].toFloat()
            val right = (hitLoc[0] + cell.width).toFloat()
            val bottom = (hitLoc[1] + cell.height).toFloat()
            if (rawX in left..right && rawY in top..bottom) {
                val relX = ((rawX - left) / cell.width.toFloat()).coerceIn(0f, 1f)
                val mode = ToolbarOrderHelper.classifySlotDropMode(relX)
                return ToolbarDropTarget(tool, mode)
            }
        }
        return null
    }

    private fun applyTileStyle(
        cell: LinearLayout,
        tool: ToolbarActionId,
        settings: ImeSettings,
        theme: ResolvedTheme
    ) {
        val isActive = (tool == ToolbarActionId.LIVE_CONVERSION && settings.liveConversionEnabled) ||
            (tool == ToolbarActionId.LIVE_EDITOR_MIRROR && settings.liveConversionEnabled && settings.liveConversionMirrorToEditor) ||
            (tool == ToolbarActionId.PRIVATE_MODE && settings.privateModeEnabled)
        val isDragged = tool == draggingAction
        val hoverTarget = if (dragHoverTarget?.action == tool) dragHoverTarget else null
        val isHoveredSwap = hoverTarget?.mode == ToolbarDropMode.SWAP
        val isHoveredInsert = hoverTarget != null && hoverTarget.mode != ToolbarDropMode.SWAP

        cell.alpha = if (isDragged) 0.35f else 1.0f
        cell.background = when {
            isHoveredInsert && hoverTarget != null -> {
                val baseBg = makeRoundedBg(
                    ThemeResolver.applyAlpha(theme.accentKeyBg, 0.12f),
                    dp(10f).toFloat(),
                    ThemeResolver.applyAlpha(theme.accentKeyBg, 0.50f)
                )
                val bar = GradientDrawable().apply {
                    cornerRadius = dp(2f).toFloat()
                    setColor(theme.accentKeyBg)
                }
                LayerDrawable(arrayOf(baseBg, bar)).apply {
                    setLayerWidth(1, dp(3.5f).coerceAtLeast(3))
                    setLayerInsetTop(1, dp(5f))
                    setLayerInsetBottom(1, dp(5f))
                    setLayerGravity(
                        1,
                        if (hoverTarget.mode == ToolbarDropMode.INSERT_BEFORE) Gravity.LEFT else Gravity.RIGHT
                    )
                }
            }
            isHoveredSwap -> GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(ThemeResolver.applyAlpha(theme.accentKeyBg, 0.26f))
                setStroke(dp(2f).coerceAtLeast(2), theme.accentKeyBg)
            }
            isActive -> makeRoundedBg(ThemeResolver.applyAlpha(theme.accentKeyBg, 0.20f), dp(10f).toFloat(), theme.accentKeyBg)
            else -> makeRoundedBg(theme.keyBg, dp(10f).toFloat(), theme.keyBorder)
        }
    }

    fun render(settings: ImeSettings, theme: ResolvedTheme, heightPx: Int) {
        val prevScrollY = gridScrollView?.scrollY ?: 0
        lastSettings = settings
        lastTheme = theme
        tileViews.clear()
        removeAllViews()
        setBackgroundColor(theme.keyboardBg)
        applyHostPanelHeight(heightPx)

        addView(
            makePanelHeader(
                context = context,
                title = "すべてのツール",
                theme = theme,
                extraActionLabel = "配置設定",
                onExtraAction = { listener?.onOpenToolbarSettings() },
                onClose = { listener?.onClose() }
            )
        )

        addView(TextView(context).apply {
            text = "長押しドラッグで入れ替え・間に挿入（左右端で挿入）"
            textSize = 11f
            setTextColor(theme.keyHintText)
            setPadding(dp(4f), 0, dp(4f), dp(4f))
        })

        val allTools = settings.normalizedToolbarItems().filter { action ->
            when (action) {
                ToolbarActionId.CLIPBOARD -> settings.clipboardEnabled
                ToolbarActionId.WEB_SEARCH -> settings.floatingWebSearchEnabled
                ToolbarActionId.ONE_HANDED -> false
                else -> true
            }
        }

        val scroll = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        gridScrollView = scroll
        val grid = GridLayout(context).apply {
            columnCount = if (isLandscapeOrientation()) 6 else 4
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        for (tool in allTools) {
            val isActive = (tool == ToolbarActionId.LIVE_CONVERSION && settings.liveConversionEnabled) ||
                (tool == ToolbarActionId.LIVE_EDITOR_MIRROR && settings.liveConversionEnabled && settings.liveConversionMirrorToEditor) ||
                (tool == ToolbarActionId.PRIVATE_MODE && settings.privateModeEnabled)
            val iconTint = if (isActive) theme.accentKeyBg else theme.keyText
            val labelText = when {
                tool == ToolbarActionId.LIVE_CONVERSION && isActive -> "ライブ変換 ON"
                tool == ToolbarActionId.LIVE_EDITOR_MIRROR && isActive -> "直接反映 ON"
                tool == ToolbarActionId.PRIVATE_MODE && isActive -> "プライベート ON"
                else -> tool.label
            }

            val cell = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4f), dp(10f), dp(4f), dp(10f))
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp(4f), dp(4f), dp(4f), dp(4f))
                }
                setOnClickListener { listener?.onToolSelected(tool) }
                isLongClickable = true
                setOnLongClickListener {
                    scroll.requestDisallowInterceptTouchEvent(true)
                    listener?.onToolLongPressDragStart(tool)
                    true
                }
            }
            applyTileStyle(cell, tool, settings, theme)
            cell.addView(makeMonochromeIconView(context, tool.iconRes, iconTint, sizeDp = 22f, desc = labelText))
            cell.addView(TextView(context).apply {
                text = labelText
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setTextColor(if (isActive) theme.accentKeyBg else theme.keyHintText)
                typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(0, dp(5f), 0, 0)
            })
            tileViews[tool] = cell
            grid.addView(cell)
        }

        scroll.addView(grid)
        addView(scroll)
        if (prevScrollY > 0) {
            scroll.post { scroll.scrollTo(0, prevScrollY) }
        }
    }
}

/**
 * Expandable full candidate list panel opened from the chevron on the right of the candidate bar.
 * Packs candidates tightly in variable-width rows matching the toolbar/candidate strip density,
 * separated by subtle hairline dividers (Gboard style).
 */
class ExpandedCandidatesPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onCandidateSelected(candidate: CandidateItem)
        fun onCandidateLongClick(candidate: CandidateItem)
        fun onClose()
    }

    var listener: Listener? = null

    private var lastCandidates: List<CandidateItem> = emptyList()
    private var lastFocusedIndex: Int = -1
    private var lastTheme: ResolvedTheme? = null
    private var lastHeightPx: Int = 0
    private var lastAiTextColor: Int? = null
    private var lastLayoutWidthPx: Int = 0

    private val scrollView: ScrollView
    private val listContainer: LinearLayout
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cellByIndex = ArrayList<TextView>()
    private val rowByIndex = ArrayList<View>()
    private val focusedBgDrawable = GradientDrawable()

    private val sharedClickListener = OnClickListener { v ->
        val item = v.tag as? CandidateItem ?: return@OnClickListener
        listener?.onCandidateSelected(item)
    }
    private val sharedLongClickListener = OnLongClickListener { v ->
        val item = v.tag as? CandidateItem ?: return@OnLongClickListener false
        listener?.onCandidateLongClick(item)
        true
    }

    init {
        orientation = VERTICAL
        setPadding(0, 0, 0, 0)
        focusedBgDrawable.cornerRadius = dp(8f).toFloat()
        scrollView = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        scrollView.addView(listContainer)
        addView(scrollView)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val t = lastTheme
        if (w > 0 && w != oldw && t != null && lastCandidates.isNotEmpty()) {
            post { render(lastCandidates, lastFocusedIndex, t, lastHeightPx, lastAiTextColor) }
        }
    }

    fun render(
        candidates: List<CandidateItem>,
        focusedIndex: Int,
        theme: ResolvedTheme,
        heightPx: Int,
        aiTextColor: Int? = null
    ) {
        val availWidthPx = if (width > 0) width else resources.displayMetrics.widthPixels
        setBackgroundColor(theme.keyboardBg)
        applyHostPanelHeight(heightPx)

        // Fast path: when only focusedIndex changed for the exact same candidate list,
        // update focus styling in-place and preserve scroll position!
        if (candidates == lastCandidates &&
            availWidthPx == lastLayoutWidthPx &&
            theme == lastTheme &&
            aiTextColor == lastAiTextColor &&
            cellByIndex.size == candidates.size
        ) {
            if (lastFocusedIndex != focusedIndex) {
                updateFocusInPlace(lastFocusedIndex, focusedIndex, theme)
                lastFocusedIndex = focusedIndex
            }
            lastHeightPx = heightPx
            return
        }

        val listChanged = candidates != lastCandidates
        val prevScrollY = if (listChanged) 0 else scrollView.scrollY

        lastCandidates = candidates
        lastFocusedIndex = focusedIndex
        lastTheme = theme
        lastHeightPx = heightPx
        lastAiTextColor = aiTextColor
        lastLayoutWidthPx = availWidthPx

        listContainer.removeAllViews()
        cellByIndex.clear()
        rowByIndex.clear()

        val fontScale = resources.configuration.fontScale.coerceIn(1.0f, 1.5f)
        val rowHeightPx = (dp(44f) * fontScale).toInt()
        val textSizeSp = 16.5f
        val horizPadPx = dp(12f)
        val minItemWidthPx = dp(48f)
        val dividerW = dp(1f).coerceAtLeast(1)
        val dividerColor = ThemeResolver.applyAlpha(theme.candidateText, 0.16f)
        val rowDividerColor = ThemeResolver.applyAlpha(theme.candidateText, 0.10f)
        focusedBgDrawable.setColor(theme.keyPressedBg)

        measurePaint.textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            textSizeSp,
            resources.displayMetrics
        )
        measurePaint.typeface = Typeface.DEFAULT

        // Pack candidates greedily into compact rows matching toolbar/candidate strip density
        data class IndexedCandidate(val index: Int, val item: CandidateItem, val measuredW: Int)
        val rows = ArrayList<List<IndexedCandidate>>()
        var currentRow = ArrayList<IndexedCandidate>()
        var currentRowWidth = 0

        candidates.forEachIndexed { idx, candidate ->
            val rawW = (measurePaint.measureText(candidate.value) + horizPadPx * 2).toInt()
            val itemW = rawW.coerceIn(minItemWidthPx, availWidthPx)
            val needed = if (currentRow.isEmpty()) itemW else itemW + dividerW
            if (currentRow.isNotEmpty() && currentRowWidth + needed > availWidthPx) {
                rows += currentRow
                currentRow = ArrayList()
                currentRowWidth = 0
            }
            currentRow += IndexedCandidate(idx, candidate, itemW)
            currentRowWidth += if (currentRow.size == 1) itemW else itemW + dividerW
        }
        if (currentRow.isNotEmpty()) {
            rows += currentRow
        }

        rows.forEachIndexed { rowIdx, rowItems ->
            val rowLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, rowHeightPx)
            }
            val rowTotalW = rowItems.sumOf { it.measuredW } + (rowItems.size - 1).coerceAtLeast(0) * dividerW
            val fillRow = rowTotalW >= (availWidthPx * 0.70f).toInt()

            rowItems.forEachIndexed { colIdx, entry ->
                val isFocused = entry.index == focusedIndex
                val isAi = entry.item.annotation == "AI"
                val textColor = if (isAi && aiTextColor != null) aiTextColor else theme.candidateText
                val cellParams = if (fillRow) {
                    LayoutParams(0, LayoutParams.MATCH_PARENT, entry.measuredW.toFloat()).apply {
                        if (isFocused) setMargins(dp(2f), dp(4f), dp(2f), dp(4f))
                    }
                } else {
                    LayoutParams(entry.measuredW, LayoutParams.MATCH_PARENT).apply {
                        if (isFocused) setMargins(dp(2f), dp(4f), dp(2f), dp(4f))
                    }
                }

                val tv = TextView(context).apply {
                    text = entry.item.value
                    textSize = textSizeSp
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                    setTextColor(textColor)
                    typeface = Typeface.DEFAULT
                    if (isFocused) {
                        background = focusedBgDrawable
                    }
                    tag = entry.item
                    layoutParams = cellParams
                    setOnClickListener(sharedClickListener)
                    isLongClickable = true
                    setOnLongClickListener(sharedLongClickListener)
                }
                cellByIndex.add(tv)
                rowByIndex.add(rowLayout)
                rowLayout.addView(tv)

                if (colIdx < rowItems.lastIndex) {
                    rowLayout.addView(View(context).apply {
                        setBackgroundColor(dividerColor)
                        layoutParams = LayoutParams(dividerW, dp(20f)).apply {
                            gravity = Gravity.CENTER_VERTICAL
                        }
                    })
                }
            }

            listContainer.addView(rowLayout)

            if (rowIdx < rows.lastIndex) {
                listContainer.addView(View(context).apply {
                    setBackgroundColor(rowDividerColor)
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1))
                })
            }
        }

        scrollView.scrollTo(0, prevScrollY)
    }

    private fun updateFocusInPlace(oldIdx: Int, newIdx: Int, theme: ResolvedTheme) {
        if (oldIdx in cellByIndex.indices) {
            val prev = cellByIndex[oldIdx]
            prev.background = null
            (prev.layoutParams as? LayoutParams)?.setMargins(0, 0, 0, 0)
            prev.requestLayout()
        }
        if (newIdx in cellByIndex.indices) {
            focusedBgDrawable.setColor(theme.keyPressedBg)
            val next = cellByIndex[newIdx]
            next.background = focusedBgDrawable
            (next.layoutParams as? LayoutParams)?.setMargins(dp(2f), dp(4f), dp(2f), dp(4f))
            next.requestLayout()
            val row = rowByIndex.getOrNull(newIdx)
            if (row != null) {
                scrollView.post {
                    val top = row.top
                    val bottom = row.bottom
                    if (top < scrollView.scrollY) {
                        scrollView.smoothScrollTo(0, top)
                    } else if (bottom > scrollView.scrollY + scrollView.height) {
                        scrollView.smoothScrollTo(0, (bottom - scrollView.height).coerceAtLeast(0))
                    }
                }
            }
        }
    }
}

/**
 * Dedicated Text Editing Panel (cursor D-pad, Select toggle, Home/End, Tab, Forward Delete,
 * Select All, Copy, Cut, Paste, Undo, Redo) rendered with crisp monochrome vector icons.
 */
class TextEditPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onMoveCursor(dx: Int, dy: Int)
        fun onLineStart()
        fun onLineEnd()
        fun onToggleSelectMode(): Boolean
        fun onShortcut(shortcut: EditShortcut)
        fun onTab()
        fun onForwardDelete()
        fun onBackspace()
        fun onClose()
    }

    var listener: Listener? = null
    private var selectContainer: LinearLayout? = null
    private var selectLabelView: TextView? = null
    private var selectionActive = false

    init {
        orientation = VERTICAL
        setPadding(dp(8f), dp(6f), dp(8f), dp(8f))
    }

    fun render(theme: ResolvedTheme, isSelectActive: Boolean, heightPx: Int) {
        selectionActive = isSelectActive
        removeAllViews()
        setBackgroundColor(theme.keyboardBg)
        applyHostPanelHeight(heightPx)

        addView(makePanelHeader(context, "テキスト編集", theme) { listener?.onClose() })

        val grid = GridLayout(context).apply {
            columnCount = 4
            rowCount = 4
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }

        fun addBtn(
            label: String,
            @DrawableRes iconRes: Int? = null,
            accent: Boolean = false,
            onClick: () -> Unit
        ): Pair<LinearLayout, TextView> {
            val fgColor = if (accent) theme.accentKeyText else theme.keyText
            val container = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                background = makeRoundedBg(
                    if (accent) theme.accentKeyBg else theme.keyBg,
                    dp(8f).toFloat(),
                    theme.keyBorder
                )
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    rowSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp(3f), dp(3f), dp(3f), dp(3f))
                }
                setOnClickListener { onClick() }
            }
            if (iconRes != null) {
                container.addView(makeMonochromeIconView(context, iconRes, fgColor, sizeDp = 17f, desc = label))
            }
            val tv = TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(fgColor)
                if (iconRes != null && label.isNotEmpty()) {
                    setPadding(dp(4f), 0, 0, 0)
                }
            }
            if (label.isNotEmpty()) {
                container.addView(tv)
            }
            grid.addView(container)
            return container to tv
        }

        addBtn("全選択", R.drawable.ic_ime_select_all) { listener?.onShortcut(EditShortcut.SELECT_ALL) }
        addBtn("", R.drawable.ic_ime_arrow_up) { listener?.onMoveCursor(0, -1) }
        addBtn("戻す", R.drawable.ic_ime_undo) { listener?.onShortcut(EditShortcut.UNDO) }
        addBtn("進む", R.drawable.ic_ime_redo) { listener?.onShortcut(EditShortcut.REDO) }

        addBtn("", R.drawable.ic_ime_arrow_left) { listener?.onMoveCursor(-1, 0) }
        val (selBox, selTv) = addBtn(if (selectionActive) "選択中" else "選択", accent = selectionActive) {
            selectionActive = listener?.onToggleSelectMode() ?: !selectionActive
            selectLabelView?.text = if (selectionActive) "選択中" else "選択"
            selectLabelView?.setTextColor(if (selectionActive) theme.accentKeyText else theme.keyText)
            selectContainer?.background = makeRoundedBg(
                if (selectionActive) theme.accentKeyBg else theme.keyBg,
                dp(8f).toFloat(),
                theme.keyBorder
            )
        }
        selectContainer = selBox
        selectLabelView = selTv
        addBtn("", R.drawable.ic_ime_arrow_right) { listener?.onMoveCursor(1, 0) }
        addBtn("", R.drawable.ic_ime_backspace) { listener?.onBackspace() }

        addBtn("行頭", R.drawable.ic_ime_line_start) { listener?.onLineStart() }
        addBtn("", R.drawable.ic_ime_arrow_down) { listener?.onMoveCursor(0, 1) }
        addBtn("行末", R.drawable.ic_ime_line_end) { listener?.onLineEnd() }
        addBtn("Del", R.drawable.ic_ime_forward_delete) { listener?.onForwardDelete() }

        addBtn("切取", R.drawable.ic_ime_cut) { listener?.onShortcut(EditShortcut.CUT) }
        addBtn("コピー", R.drawable.ic_ime_copy) { listener?.onShortcut(EditShortcut.COPY) }
        addBtn("貼付", R.drawable.ic_ime_paste) { listener?.onShortcut(EditShortcut.PASTE) }
        addBtn("Tab", R.drawable.ic_ime_tab) { listener?.onTab() }

        addView(grid)
    }
}

/**
 * Extended Clipboard Panel (monochrome pin/delete icons, configurable preview lines).
 */
class ClipboardPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onPasteItem(text: String)
        fun onTogglePin(item: ClipboardEntity)
        fun onDeleteItem(item: ClipboardEntity)
        fun onClearUnpinned()
        fun onClose()
    }

    var listener: Listener? = null

    private var headerTitleView: TextView? = null
    private var headerBar: LinearLayout? = null
    private var lastHeaderTheme: ResolvedTheme? = null
    private val emptyView: TextView
    private val listView: ListView
    private var adapterItems: List<ClipboardEntity> = emptyList()
    private var adapterPreviewLines: Int = 2
    private var adapterTheme: ResolvedTheme? = null

    private class RowHolder(
        val card: LinearLayout,
        val textView: TextView,
        val pinBtn: ImageView,
        val delBtn: ImageView,
        val cardBg: GradientDrawable
    )

    private val listAdapter = object : BaseAdapter() {
        override fun getCount(): Int = adapterItems.size
        override fun getItem(position: Int): ClipboardEntity = adapterItems[position]
        override fun getItemId(position: Int): Long = adapterItems[position].id
        override fun hasStableIds(): Boolean = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val rowContainer: FrameLayout
            val holder: RowHolder
            if (convertView == null) {
                val bg = GradientDrawable().apply { cornerRadius = dp(10f).toFloat() }
                val card = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(8f), dp(6f), dp(8f))
                    background = bg
                    layoutParams = FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT
                    ).apply {
                        setMargins(0, dp(3f), 0, dp(3f))
                    }
                }
                val textView = TextView(context).apply {
                    ellipsize = TextUtils.TruncateAt.END
                    textSize = 13.5f
                    layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                }
                val pinBtn = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                    layoutParams = LayoutParams(dp(36f), dp(36f))
                }
                val delBtn = ImageView(context).apply {
                    setImageResource(R.drawable.ic_ime_delete)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    contentDescription = "削除"
                    setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                    layoutParams = LayoutParams(dp(36f), dp(36f))
                }
                card.addView(textView)
                card.addView(pinBtn)
                card.addView(delBtn)
                rowContainer = FrameLayout(context).apply { addView(card) }
                holder = RowHolder(card, textView, pinBtn, delBtn, bg)
                rowContainer.tag = holder
            } else {
                rowContainer = convertView as FrameLayout
                holder = rowContainer.tag as RowHolder
            }

            val item = adapterItems[position]
            val t = adapterTheme
            if (t != null) {
                holder.cardBg.setColor(t.keyBg)
                holder.cardBg.setStroke(if (t.keyBorder != 0) 1 else 0, t.keyBorder)
                holder.textView.setTextColor(t.keyText)
                holder.pinBtn.setColorFilter(
                    if (item.pinned) t.candidateText else t.keyHintText,
                    PorterDuff.Mode.SRC_IN
                )
                holder.delBtn.setColorFilter(t.keyHintText, PorterDuff.Mode.SRC_IN)
            }
            holder.textView.text = item.text
            holder.textView.maxLines = adapterPreviewLines
            holder.textView.setOnClickListener { listener?.onPasteItem(item.text) }
            holder.pinBtn.setImageResource(if (item.pinned) R.drawable.ic_ime_pin else R.drawable.ic_ime_pin_outline)
            holder.pinBtn.contentDescription = if (item.pinned) "ピン解除" else "ピン留め"
            holder.pinBtn.setOnClickListener { listener?.onTogglePin(item) }
            holder.delBtn.setOnClickListener { listener?.onDeleteItem(item) }
            return rowContainer
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(8f), dp(6f), dp(8f), dp(8f))
        emptyView = TextView(context).apply {
            text = "コピー履歴はまだありません"
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            visibility = GONE
        }
        listView = ListView(context).apply {
            divider = null
            dividerHeight = 0
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            adapter = listAdapter
        }
    }

    fun render(
        items: List<ClipboardEntity>,
        settings: ImeSettings,
        theme: ResolvedTheme,
        heightPx: Int
    ) {
        setBackgroundColor(theme.keyboardBg)
        applyHostPanelHeight(heightPx)

        val titleText = "クリップボード (${items.size}/${settings.clipboardMaxItems})"
        if (headerBar == null || lastHeaderTheme != theme) {
            removeAllViews()
            lastHeaderTheme = theme
            val hdr = makePanelHeader(
                context,
                titleText,
                theme,
                extraActionLabel = "未ピン削除",
                onExtraAction = { listener?.onClearUnpinned() },
                onClose = { listener?.onClose() }
            )
            headerBar = hdr
            headerTitleView = hdr.getChildAt(0) as? TextView
            addView(hdr)
            addView(emptyView)
            addView(listView)
        } else {
            headerTitleView?.text = titleText
        }

        emptyView.setTextColor(theme.keyHintText)
        val hasItems = items.isNotEmpty()
        emptyView.visibility = if (hasItems) GONE else VISIBLE
        listView.visibility = if (hasItems) VISIBLE else GONE

        adapterItems = items
        adapterPreviewLines = settings.clipboardPreviewLines.coerceIn(1, 5)
        adapterTheme = theme
        listAdapter.notifyDataSetChanged()
    }
}

/**
 * Snippets / Boilerplate Phrases Panel.
 */
class SnippetsPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onInsertSnippet(body: String)
        fun onOpenSnippetSettings()
        fun onClose()
    }

    var listener: Listener? = null

    private var headerBar: LinearLayout? = null
    private var headerTitleView: TextView? = null
    private var lastHeaderTheme: ResolvedTheme? = null
    private val emptyView: TextView
    private val listView: ListView
    private var adapterItems: List<SnippetEntity> = emptyList()
    private var adapterTheme: ResolvedTheme? = null

    private class SnippetRowHolder(
        val card: LinearLayout,
        val titleView: TextView,
        val bodyView: TextView,
        val cardBg: GradientDrawable
    )

    private val listAdapter = object : BaseAdapter() {
        override fun getCount(): Int = adapterItems.size
        override fun getItem(position: Int): SnippetEntity = adapterItems[position]
        override fun getItemId(position: Int): Long = adapterItems[position].id
        override fun hasStableIds(): Boolean = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val rowContainer: FrameLayout
            val holder: SnippetRowHolder
            if (convertView == null) {
                val bg = GradientDrawable().apply { cornerRadius = dp(10f).toFloat() }
                val card = LinearLayout(context).apply {
                    orientation = VERTICAL
                    setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                    background = bg
                    layoutParams = FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT
                    ).apply {
                        setMargins(0, dp(3f), 0, dp(3f))
                    }
                }
                val titleView = TextView(context).apply {
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val bodyView = TextView(context).apply {
                    textSize = 13.5f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                card.addView(titleView)
                card.addView(bodyView)
                rowContainer = FrameLayout(context).apply { addView(card) }
                holder = SnippetRowHolder(card, titleView, bodyView, bg)
                rowContainer.tag = holder
            } else {
                rowContainer = convertView as FrameLayout
                holder = rowContainer.tag as SnippetRowHolder
            }

            val snippet = adapterItems[position]
            val t = adapterTheme
            if (t != null) {
                holder.cardBg.setColor(t.keyBg)
                holder.cardBg.setStroke(if (t.keyBorder != 0) 1 else 0, t.keyBorder)
                holder.titleView.setTextColor(t.candidateText)
                holder.bodyView.setTextColor(t.keyHintText)
            }
            val headerLine = "${snippet.title}  [${snippet.category}]"
            holder.titleView.text = headerLine
            holder.bodyView.text = snippet.body
            holder.card.setOnClickListener { listener?.onInsertSnippet(snippet.body) }
            return rowContainer
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(8f), dp(6f), dp(8f), dp(8f))
        emptyView = TextView(context).apply {
            text = "定型文がまだ登録されていません。\n右上の「管理」から登録できます。"
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            visibility = GONE
        }
        listView = ListView(context).apply {
            divider = null
            dividerHeight = 0
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            adapter = listAdapter
        }
    }

    fun render(snippets: List<SnippetEntity>, theme: ResolvedTheme, heightPx: Int) {
        setBackgroundColor(theme.keyboardBg)
        applyHostPanelHeight(heightPx)

        val titleText = "定型文 (${snippets.size})"
        if (headerBar == null || lastHeaderTheme != theme) {
            removeAllViews()
            lastHeaderTheme = theme
            val hdr = makePanelHeader(
                context,
                titleText,
                theme,
                extraActionLabel = "管理",
                onExtraAction = { listener?.onOpenSnippetSettings() },
                onClose = { listener?.onClose() }
            )
            headerBar = hdr
            headerTitleView = hdr.getChildAt(0) as? TextView
            addView(hdr)
            addView(emptyView)
            addView(listView)
        } else {
            headerTitleView?.text = titleText
        }

        emptyView.setTextColor(theme.keyHintText)
        val hasItems = snippets.isNotEmpty()
        emptyView.visibility = if (hasItems) GONE else VISIBLE
        listView.visibility = if (hasItems) VISIBLE else GONE

        adapterItems = snippets
        adapterTheme = theme
        listAdapter.notifyDataSetChanged()
    }
}

/**
 * Zero-INTERNET Floating Web Search Bar with monochrome close/clear icons.
 */
class FloatingWebSearchBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onExecuteSearch(query: String)
        fun onClearQuery()
        fun onClose()
    }

    var listener: Listener? = null

    private val queryDisplay: TextView
    private val clearBtn: ImageView
    private val goBtn: TextView
    private val closeBtn: ImageView

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48f))

        closeBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_ime_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "検索を閉じる"
            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
            layoutParams = LayoutParams(dp(34f), dp(34f))
            setOnClickListener { listener?.onClose() }
        }

        queryDisplay = TextView(context).apply {
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }

        clearBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_ime_backspace)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "クリア"
            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
            layoutParams = LayoutParams(dp(34f), dp(34f))
            setOnClickListener { listener?.onClearQuery() }
        }

        goBtn = TextView(context).apply {
            text = "検索"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { listener?.onExecuteSearch(currentQuery) }
        }

        addView(closeBtn)
        addView(queryDisplay)
        addView(clearBtn)
        addView(goBtn)
    }

    private var currentQuery: String = ""
    private var lastAppliedTheme: ResolvedTheme? = null
    private val queryBgDrawable = GradientDrawable().apply { cornerRadius = dp(16f).toFloat() }
    private val goBgDrawable = GradientDrawable().apply { cornerRadius = dp(14f).toFloat() }

    fun render(query: String, composing: String, engineLabel: String, theme: ResolvedTheme) {
        currentQuery = query + composing
        if (lastAppliedTheme != theme) {
            lastAppliedTheme = theme
            setBackgroundColor(theme.candidateBarBg)
            closeBtn.setColorFilter(theme.keyHintText, PorterDuff.Mode.SRC_IN)
            clearBtn.setColorFilter(theme.keyHintText, PorterDuff.Mode.SRC_IN)
            queryBgDrawable.setColor(theme.keyBg)
            queryBgDrawable.setStroke(if (theme.keyBorder != 0) 1 else 0, theme.keyBorder)
            queryDisplay.background = queryBgDrawable
            goBgDrawable.setColor(theme.accentKeyBg)
            goBtn.background = goBgDrawable
            goBtn.setTextColor(theme.accentKeyText)
        }
        clearBtn.visibility = if (currentQuery.isNotEmpty()) VISIBLE else GONE

        if (currentQuery.isEmpty()) {
            val placeholder = "$engineLabel で検索 (下にキーボード入力)"
            queryDisplay.text = placeholder
            queryDisplay.setTextColor(theme.keyHintText)
        } else {
            queryDisplay.text = currentQuery
            queryDisplay.setTextColor(theme.keyText)
        }
    }
}

/**
 * Full-height Offline Emoji Picker (uses toolbar area too!) with monochrome category tabs,
 * live JP/EN keyword search, bottom keyboard/kaomoji return bar, and hold-to-repeat Backspace button.
 */
class EmojiPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onEmojiSelected(emoji: String)
        fun onBackspace()
        fun onSwitchToKaomoji()
        fun onToggleSearchMode()
        fun onClose()
    }

    var listener: Listener? = null
    private var selectedCategory: EmojiCategory = EmojiCategory.SMILEYS
    private var liveRecentProvider: () -> List<String> = { emptyList() }
    private var structureBuilt: Boolean = false
    private var lastSearchMode: Boolean = false
    private var lastKaomojiEnabled: Boolean = true
    private var lastTheme: ResolvedTheme? = null
    private var lastColumnCount: Int = 8
    private var lastDisplayedList: List<String> = emptyList()

    private var headerTitleView: TextView? = null
    private var tabViews = LinkedHashMap<EmojiCategory, ImageView>()
    private val emptyView: TextView
    private val emojiScroll: ScrollView
    private val emojiGrid: GridLayout
    private val cellPool = ArrayList<TextView>(64)

    private val sharedEmojiClickListener = OnClickListener { v ->
        val emoji = v.tag as? String ?: return@OnClickListener
        listener?.onEmojiSelected(emoji)
    }

    private val repeatHandler = Handler(Looper.getMainLooper())
    private val backspaceRepeat = object : Runnable {
        override fun run() {
            listener?.onBackspace()
            repeatHandler.postDelayed(this, 60L)
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
        emptyView = TextView(context).apply {
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            visibility = GONE
        }
        emojiScroll = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        emojiGrid = GridLayout(context).apply {
            columnCount = 8
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        emojiScroll.addView(emojiGrid)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        repeatHandler.removeCallbacks(backspaceRepeat)
    }

    fun render(
        recentEmojis: List<String>,
        searchQuery: String,
        isSearchMode: Boolean,
        kaomojiEnabled: Boolean,
        theme: ResolvedTheme,
        heightPx: Int,
        recentProvider: () -> List<String> = { recentEmojis }
    ) {
        repeatHandler.removeCallbacks(backspaceRepeat)
        liveRecentProvider = recentProvider
        setBackgroundColor(theme.keyboardBg)
        applyHostPanelHeight(heightPx)

        val searchHint = if (isSearchMode) {
            if (searchQuery.isEmpty()) "検索中: 日本語/英語で入力..." else "検索: $searchQuery"
        } else {
            "絵文字"
        }

        val needsChromeRebuild = !structureBuilt ||
            lastSearchMode != isSearchMode ||
            lastKaomojiEnabled != kaomojiEnabled ||
            lastTheme != theme

        if (needsChromeRebuild) {
            structureBuilt = true
            lastSearchMode = isSearchMode
            lastKaomojiEnabled = kaomojiEnabled
            lastTheme = theme
            tabViews.clear()
            removeAllViews()

            val header = makePanelHeader(
                context,
                searchHint,
                theme,
                extraActionLabel = if (isSearchMode) "一覧" else "検索",
                extraActionIconRes = if (isSearchMode) null else R.drawable.ic_ime_search,
                onExtraAction = { listener?.onToggleSearchMode() },
                onClose = { listener?.onClose() }
            )
            headerTitleView = header.getChildAt(0) as? TextView
            addView(header)

            if (!isSearchMode) {
                val tabRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36f))
                }
                for (cat in EmojiCategory.entries) {
                    val tab = ImageView(context).apply {
                        setImageResource(cat.iconRes)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        contentDescription = cat.label
                        setPadding(dp(6f), dp(7f), dp(6f), dp(7f))
                        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                        setOnClickListener {
                            selectedCategory = cat
                            val freshRecents = liveRecentProvider()
                            render(freshRecents, searchQuery, false, kaomojiEnabled, theme, heightPx, liveRecentProvider)
                        }
                    }
                    tabViews[cat] = tab
                    tabRow.addView(tab)
                }
                addView(tabRow)
            }

            addView(emptyView)
            addView(emojiScroll)

            if (!isSearchMode) {
                val bottomBar = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4f), dp(4f), dp(4f), dp(2f))
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44f))
                }

                bottomBar.addView(TextView(context).apply {
                    text = "あA"
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(theme.keyText)
                    background = makeRoundedBg(theme.pillSpecialKeyBg, dp(18f).toFloat())
                    layoutParams = LayoutParams(dp(58f), dp(34f))
                    setOnClickListener { listener?.onClose() }
                })

                bottomBar.addView(View(context).apply {
                    layoutParams = LayoutParams(0, 1, 1f)
                })

                if (kaomojiEnabled) {
                    bottomBar.addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_ime_kaomoji)
                        setColorFilter(theme.keyHintText, PorterDuff.Mode.SRC_IN)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        contentDescription = "顔文字へ切替"
                        setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                        layoutParams = LayoutParams(dp(48f), dp(36f))
                        setOnClickListener { listener?.onSwitchToKaomoji() }
                    })
                }

                bottomBar.addView(View(context).apply {
                    layoutParams = LayoutParams(0, 1, 1f)
                })

                bottomBar.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_ime_backspace)
                    setColorFilter(theme.keyText, PorterDuff.Mode.SRC_IN)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    contentDescription = "一文字削除"
                    setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
                    background = makeRoundedBg(theme.specialKeyBg, dp(18f).toFloat())
                    layoutParams = LayoutParams(dp(58f), dp(36f))
                    setOnTouchListener { v, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                v.isPressed = true
                                listener?.onBackspace()
                                repeatHandler.removeCallbacks(backspaceRepeat)
                                repeatHandler.postDelayed(backspaceRepeat, 340L)
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                v.isPressed = false
                                repeatHandler.removeCallbacks(backspaceRepeat)
                                v.performClick()
                                true
                            }
                            else -> false
                        }
                    }
                })

                addView(bottomBar)
            }
        } else {
            headerTitleView?.text = searchHint
        }

        // Update category tab active styling in-place
        for ((cat, tab) in tabViews) {
            val active = cat == selectedCategory
            tab.setColorFilter(
                if (active) theme.candidateText else theme.keyHintText,
                PorterDuff.Mode.SRC_IN
            )
            tab.background = if (active) makeRoundedBg(theme.keyPressedBg, dp(8f).toFloat()) else null
        }

        val effectiveRecent = liveRecentProvider()
        val displayList: List<String> = when {
            isSearchMode && searchQuery.isNotBlank() ->
                EmojiAndKaomojiCatalog.searchEmojis(searchQuery).map { it.emoji }
            isSearchMode ->
                effectiveRecent.ifEmpty {
                    EmojiAndKaomojiCatalog.emojis.filter { it.category == EmojiCategory.SMILEYS }.map { it.emoji }
                }
            selectedCategory == EmojiCategory.RECENT ->
                effectiveRecent
            else ->
                EmojiAndKaomojiCatalog.emojis.filter { it.category == selectedCategory }.map { it.emoji }
        }

        val desiredCols = if (isLandscapeOrientation()) 12 else 8
        val colsChanged = desiredCols != lastColumnCount
        if (colsChanged) {
            lastColumnCount = desiredCols
            emojiGrid.removeAllViews()
            cellPool.clear()
            emojiGrid.columnCount = desiredCols
        }

        if (displayList.isEmpty()) {
            emptyView.text = if (selectedCategory == EmojiCategory.RECENT && !isSearchMode) {
                "最近使った絵文字はまだありません"
            } else {
                "該当する絵文字が見つかりません"
            }
            emptyView.setTextColor(theme.keyHintText)
            emptyView.visibility = VISIBLE
            emojiScroll.visibility = GONE
            lastDisplayedList = emptyList()
            return
        }

        emptyView.visibility = GONE
        emojiScroll.visibility = VISIBLE

        if (displayList == lastDisplayedList && !needsChromeRebuild && !colsChanged) {
            return
        }
        lastDisplayedList = displayList

        // Reuse pooled emoji TextViews in-place (ZERO per-keystroke 145-View allocation during search!)
        for (i in displayList.indices) {
            val emoji = displayList[i]
            val cell = if (i < cellPool.size) {
                cellPool[i]
            } else {
                TextView(context).apply {
                    textSize = 25f
                    gravity = Gravity.CENTER
                    setPadding(dp(2f), dp(6f), dp(2f), dp(6f))
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = 0
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    }
                    setOnClickListener(sharedEmojiClickListener)
                }.also {
                    cellPool.add(it)
                    emojiGrid.addView(it)
                }
            }
            cell.visibility = VISIBLE
            if (cell.text != emoji) cell.text = emoji
            cell.tag = emoji
        }
        for (i in displayList.size until cellPool.size) {
            cellPool[i].visibility = GONE
        }
        emojiScroll.scrollTo(0, 0)
    }
}

/**
 * Offline Categorized Japanese Kaomoji & Special Symbols Palette (live recent provider + crash-safe tab switch).
 */
class KaomojiPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onKaomojiSelected(text: String)
        fun onClose()
    }

    var listener: Listener? = null
    private var selectedCategory: KaomojiCategory = KaomojiCategory.HAPPY
    private var liveRecentProvider: () -> List<String> = { emptyList() }
    private var structureBuilt: Boolean = false
    private var lastTheme: ResolvedTheme? = null
    private var lastCols: Int = 3
    private var lastHeightPx: Int = 0
    private var lastDisplayedItems: List<String> = emptyList()

    private val tabViews = LinkedHashMap<KaomojiCategory, TextView>()
    private val emptyView: TextView
    private val scrollView: ScrollView
    private val gridLayout: GridLayout
    private val cellPool = ArrayList<TextView>(36)

    private val sharedItemClickListener = OnClickListener { v ->
        val text = v.tag as? String ?: return@OnClickListener
        listener?.onKaomojiSelected(text)
    }

    init {
        orientation = VERTICAL
        setPadding(dp(6f), dp(4f), dp(6f), dp(6f))
        emptyView = TextView(context).apply {
            text = "最近使った顔文字・記号はまだありません"
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            visibility = GONE
        }
        scrollView = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        gridLayout = GridLayout(context).apply {
            columnCount = 3
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        scrollView.addView(gridLayout)
    }

    fun render(
        recentKaomojis: List<String>,
        theme: ResolvedTheme,
        heightPx: Int,
        recentProvider: () -> List<String> = { recentKaomojis }
    ) {
        liveRecentProvider = recentProvider
        lastHeightPx = heightPx
        setBackgroundColor(theme.keyboardBg)
        applyHostPanelHeight(heightPx)

        val needsChromeRebuild = !structureBuilt || lastTheme != theme
        if (needsChromeRebuild) {
            structureBuilt = true
            lastTheme = theme
            tabViews.clear()
            removeAllViews()

            addView(makePanelHeader(context, "顔文字・特殊記号", theme) { listener?.onClose() })

            val tabScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(34f))
            }
            val tabRow = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (cat in KaomojiCategory.entries) {
                val tv = TextView(context).apply {
                    text = cat.label
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
                        setMargins(dp(3f), dp(2f), dp(3f), dp(2f))
                    }
                    setOnClickListener {
                        selectedCategory = cat
                        val fresh = liveRecentProvider()
                        render(fresh, theme, lastHeightPx, liveRecentProvider)
                    }
                }
                tabViews[cat] = tv
                tabRow.addView(tv)
            }
            tabScroll.addView(tabRow)
            addView(tabScroll)
            addView(emptyView)
            addView(scrollView)
        }

        // Style tabs in-place without rebuilding HorizontalScrollView (preserves tab scroll position!)
        for ((cat, tv) in tabViews) {
            val active = cat == selectedCategory
            tv.setTextColor(if (active) theme.accentKeyText else theme.keyText)
            tv.background = makeRoundedBg(
                if (active) theme.accentKeyBg else theme.specialKeyBg,
                dp(12f).toFloat()
            )
        }

        val items = if (selectedCategory == KaomojiCategory.RECENT) {
            liveRecentProvider()
        } else {
            EmojiAndKaomojiCatalog.kaomojiByCategory[selectedCategory].orEmpty()
        }

        if (items.isEmpty()) {
            emptyView.setTextColor(theme.keyHintText)
            emptyView.visibility = VISIBLE
            scrollView.visibility = GONE
            lastDisplayedItems = emptyList()
            return
        }

        emptyView.visibility = GONE
        scrollView.visibility = VISIBLE

        val isLand = isLandscapeOrientation()
        val isSymbols = selectedCategory == KaomojiCategory.SYMBOLS
        val cols = if (isSymbols) (if (isLand) 10 else 6) else (if (isLand) 5 else 3)
        val colsChanged = cols != lastCols
        if (colsChanged) {
            lastCols = cols
            gridLayout.removeAllViews()
            cellPool.clear()
            gridLayout.columnCount = cols
        }

        if (items == lastDisplayedItems && !needsChromeRebuild && !colsChanged) {
            return
        }
        lastDisplayedItems = items

        val fontSizeSp = if (isSymbols) 17f else 13.5f
        for (i in items.indices) {
            val item = items[i]
            val cell = if (i < cellPool.size) {
                cellPool[i]
            } else {
                TextView(context).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(4f), dp(10f), dp(4f), dp(10f))
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = 0
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                        setMargins(dp(3f), dp(3f), dp(3f), dp(3f))
                    }
                    setOnClickListener(sharedItemClickListener)
                }.also {
                    cellPool.add(it)
                    gridLayout.addView(it)
                }
            }
            cell.visibility = VISIBLE
            if (cell.text != item) cell.text = item
            cell.textSize = fontSizeSp
            cell.setTextColor(theme.keyText)
            cell.background = makeRoundedBg(theme.keyBg, dp(8f).toFloat(), theme.keyBorder)
            cell.tag = item
        }
        for (i in items.size until cellPool.size) {
            cellPool[i].visibility = GONE
        }
        scrollView.scrollTo(0, 0)
    }
}

private fun makePanelHeader(
    context: Context,
    title: String,
    theme: ResolvedTheme,
    extraActionLabel: String? = null,
    @DrawableRes extraActionIconRes: Int? = null,
    onExtraAction: (() -> Unit)? = null,
    onClose: () -> Unit
): LinearLayout {
    return LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(38f)
        )
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_ime_arrow_back)
            setColorFilter(theme.keyText, PorterDuff.Mode.SRC_IN)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "戻る"
            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
            layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f))
            setOnClickListener { onClose() }
        })
        addView(TextView(context).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.candidateText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (extraActionLabel != null && onExtraAction != null) {
            val actionBox = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                setOnClickListener { onExtraAction() }
            }
            if (extraActionIconRes != null) {
                actionBox.addView(makeMonochromeIconView(context, extraActionIconRes, theme.candidateText, sizeDp = 16f))
            }
            actionBox.addView(TextView(context).apply {
                text = extraActionLabel
                textSize = 13f
                setTextColor(theme.candidateText)
                if (extraActionIconRes != null) setPadding(dp(4f), 0, 0, 0)
            })
            addView(actionBox)
        }
    }
}
