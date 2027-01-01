package io.github.miniime.keyboard.ime.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import io.github.miniime.keyboard.R
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.OneHandedMode
import io.github.miniime.keyboard.data.ToolbarActionId
import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.theme.ResolvedTheme
import io.github.miniime.keyboard.theme.ThemeResolver
import kotlin.math.abs

/**
 * Top strip hosting either:
 * 1) High-contrast, spacious Candidate Bar with pooled TextView/divider recycling (zero per-keystroke
 *    View inflation storm), optional dedicated Live Conversion AI row, right-side expand chevron,
 *    focused candidate highlight during 変換 cycling, and GboardWu swipe-down-to-dismiss.
 * 2) Monochrome-icon Gboard toolbar with in-place drag highlight updates (zero layout race during D&D),
 *    top-left 4-square "All Tools" grid button, and optional GboardWu expandable 2-row toolbar.
 */
class CandidateAndToolbarStripView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onCandidateClick(candidate: CandidateItem)
        fun onCandidateLongClick(candidate: CandidateItem)
        fun onRegisterCandidateToDictionary(candidate: CandidateItem)
        fun onConfirmForgetCandidate(candidate: CandidateItem)
        fun onCancelForgetCandidate()
        fun onToolbarAction(action: ToolbarActionId)
        fun onToolbarLongPressDragStart(action: ToolbarActionId)
        fun onOpenAllTools()
        fun onToggleExpandCandidates()
        fun onDismissZeroQueryCandidates()
        fun onConvertCycleClick()
        fun onAiRowCursorSlide(dxSteps: Int, dySteps: Int, extendSelection: Boolean = false)
        fun onAiRowTrackpadStateChanged(active: Boolean, selectionMode: Boolean = false) {}
        fun onSwipeDownDismiss()
    }

    var listener: Listener? = null

    private var settings: ImeSettings = ImeSettings()
    private var theme: ResolvedTheme? = null
    private var candidates: List<CandidateItem> = emptyList()
    private var focusedCandidateIndex: Int = -1
    private var candidatesExpanded: Boolean = false
    private var allToolsOpen: Boolean = false
    private var showDedicatedAiRowFlag: Boolean = false
    private var mirrorHiraganaInAiRowFlag: Boolean = false
    private var liveOverriddenByLearningFlag: Boolean = false
    private var isComposingFlag: Boolean = false
    private var dedicatedLiveCandidateItem: CandidateItem? = null
    private var dedicatedAiCandidateItem: CandidateItem? = null
    private var staleAiPreviewText: String = ""
    private var lastPendingPreedit: String = ""
    private var currentPendingPreedit: String = ""
    private var isAiPendingFlag: Boolean = false
    private var showAiConvertBtnFlag: Boolean = false
    private var aiPendingDimmed: Boolean = false
    private var aiPendingDimScheduled: Boolean = false
    private var pendingForgetCandidate: CandidateItem? = null
    private var draggingToolbarAction: ToolbarActionId? = null
    private var dragHoverTarget: ToolbarDropTarget? = null
    private var dragHoverTopBarEmpty: Boolean = false
    private val row1SlotViews = LinkedHashMap<ToolbarActionId, ImageView>()
    private var renderedRow1Tools: List<ToolbarActionId> = emptyList()
    private var renderedRow1DragMode: Boolean = false
    private val hitLoc = IntArray(2)

    // Reusable pools for candidate strip (zero per-keystroke View / listener allocation)
    private val candidateViewPool = ArrayList<TextView>(32)
    private val dividerViewPool = ArrayList<View>(32)
    private val aiPrimaryView: TextView
    private var lastRenderedAiText: String? = null
    private var lastRenderedAiColor: Int = 0
    private var lastRenderedAiFocused: Boolean = false
    private var lastRenderedAiCandidate: CandidateItem? = null
    private val aiFocusedDrawable = GradientDrawable()
    private val candidateFocusedDrawable = GradientDrawable()
    private val aiTrackpadActiveDrawable = GradientDrawable()
    private val row1DropHighlightDrawable = GradientDrawable()

    private val sharedCandidateClickListener = OnClickListener { v ->
        val item = v.tag as? CandidateItem ?: return@OnClickListener
        listener?.onCandidateClick(item)
    }
    private val sharedCandidateLongClickListener = OnLongClickListener { v ->
        val item = v.tag as? CandidateItem ?: return@OnLongClickListener false
        listener?.onCandidateLongClick(item)
        true
    }

    private val aiRowContainer: LinearLayout
    private val aiCandidateScroll: HorizontalScrollView
    private val aiCandidateRow: LinearLayout
    private val aiIdleTrackpadView: TextView
    private val aiConvertBtn: ImageView
    private val aiRowDivider: View
    private val row1Container: LinearLayout
    private val candidateScroll: HorizontalScrollView
    private val candidateRow: LinearLayout
    private val toolbarRow1: LinearLayout
    private val forgetConfirmBar: LinearLayout
    private val allToolsBtn: ImageView
    private val expandCandidatesBtn: ImageView
    private val dismissZeroQueryBtn: ImageView

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchStartedInAiTrackpad = false

    private var aiTrackpadDownX = 0f
    private var aiTrackpadDownY = 0f
    private var aiTrackpadDownTimeMs = 0L
    private var aiTrackpadLastX = 0f
    private var aiTrackpadLastY = 0f
    private var aiTrackpadAccumX = 0f
    private var aiTrackpadAccumY = 0f
    private var aiTrackpadActive = false
    private var aiTrackpadSelectionMode = false
    private var aiTrackpadSessionStarted = false
    private var aiTrackpadLastTapUpTimeMs = 0L
    private var aiTrackpadLastTapUpX = 0f
    private var aiTrackpadLastTapUpY = 0f
    private var lastLandscapeHeights: Boolean? = null

    private val aiPendingDimRunnable = Runnable {
        aiPendingDimScheduled = false
        if (isComposingFlag && isAiPendingFlag && dedicatedLiveCandidateItem == null && staleAiPreviewText.isNotEmpty()) {
            aiPendingDimmed = true
            theme?.let { renderDedicatedAiRow(it, null) }
        }
    }

    companion object {
        // Only dim stale AI text when inference genuinely takes a noticeable wait (>= 600ms),
        // eliminating per-keystroke 100% -> 42% -> 100% flicker during normal typing.
        private const val AI_PENDING_DIM_DELAY_MS = 600L

        const val AI_TRACKPAD_DOUBLE_TAP_TIMEOUT_MS = 340L
        const val AI_TRACKPAD_SINGLE_TAP_MAX_DURATION_MS = 280L
        const val AI_TRACKPAD_DOUBLE_TAP_SLOP_DP = 40f

        fun isAiTrackpadDoubleTap(
            prevTapUpTimeMs: Long,
            prevTapUpX: Float,
            prevTapUpY: Float,
            downTimeMs: Long,
            downX: Float,
            downY: Float,
            density: Float
        ): Boolean {
            if (prevTapUpTimeMs <= 0L) return false
            val dt = downTimeMs - prevTapUpTimeMs
            if (dt !in 0L..AI_TRACKPAD_DOUBLE_TAP_TIMEOUT_MS) return false
            val safeDensity = density.coerceAtLeast(1f)
            val distDp = kotlin.math.hypot(
                ((downX - prevTapUpX) / safeDensity).toDouble(),
                ((downY - prevTapUpY) / safeDensity).toDouble()
            ).toFloat()
            return distDp <= AI_TRACKPAD_DOUBLE_TAP_SLOP_DP
        }

        fun computeAiTrackpadStepPx(sensitivityDp: Float, density: Float): Pair<Float, Float> {
            val safeDensity = density.coerceAtLeast(1f)
            val baseDp = sensitivityDp.coerceIn(6f, 36f)
            val stepX = baseDp * safeDensity
            val stepY = (baseDp * 1.45f).coerceIn(10f, 48f) * safeDensity
            return stepX to stepY
        }

        /**
         * Determines whether the dedicated upper (2nd) AI/reading bar should draw a focus highlight.
         * Never highlights the inverted Hiragana reading bar, and never double-highlights when Row 1
         * already owns the focused item (such as during 変換 cycling through ひらがな/カタカナ/ローマ字).
         */
        fun shouldFocusDedicatedAiRow(
            mirrorHiragana: Boolean,
            lowerRowHandlesFocus: Boolean,
            entryIndex: Int,
            focusedIndex: Int
        ): Boolean {
            if (focusedIndex < 0 || mirrorHiragana || lowerRowHandlesFocus) return false
            return entryIndex >= 0 && entryIndex == focusedIndex
        }
    }

    private val density get() = resources.displayMetrics.density
    private val isLandscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val fontHeightScale get() = resources.configuration.fontScale.coerceIn(1.0f, 1.5f)
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun scaledRowDp(v: Float): Int = (v * density * fontHeightScale).toInt()

    private fun applyOrientationRowHeights() {
        val land = isLandscape
        if (lastLandscapeHeights == land) return
        lastLandscapeHeights = land
        (aiRowContainer.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = scaledRowDp(if (land) 34f else 42f)
            aiRowContainer.layoutParams = lp
        }
        (row1Container.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = scaledRowDp(if (land) 40f else 50f)
            row1Container.layoutParams = lp
        }
    }

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        aiFocusedDrawable.cornerRadius = dp(10f).toFloat()
        candidateFocusedDrawable.cornerRadius = dp(10f).toFloat()
        aiTrackpadActiveDrawable.cornerRadius = dp(10f).toFloat()
        row1DropHighlightDrawable.cornerRadius = dp(10f).toFloat()

        aiRowContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, scaledRowDp(if (isLandscape) 34f else 42f))
            setPadding(dp(4f), dp(2f), dp(4f), dp(2f))
            visibility = GONE
            // Exclude this ~34-42dp trackpad strip from Android 14+ system edge Back gestures
            // so sliding the cursor near the left/right screen edges never closes the keyboard.
            addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val w = right - left
                val h = bottom - top
                if (w > 0 && h > 0 && (w != (oldRight - oldLeft) || h != (oldBottom - oldTop))) {
                    v.systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
                }
            }
        }
        aiCandidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }
        aiCandidateRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        }
        aiPrimaryView = TextView(context).apply {
            textSize = 17.5f
            maxLines = 1
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(16f), dp(4f), dp(16f), dp(4f))
            typeface = Typeface.DEFAULT
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
            setOnClickListener { v ->
                val item = v.tag as? CandidateItem ?: return@setOnClickListener
                listener?.onCandidateClick(item)
            }
            isLongClickable = true
            setOnLongClickListener { v ->
                val item = v.tag as? CandidateItem ?: return@setOnLongClickListener false
                listener?.onCandidateLongClick(item)
                true
            }
        }
        aiCandidateRow.addView(aiPrimaryView)
        aiCandidateScroll.addView(aiCandidateRow)
        aiCandidateRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scrollAiRowToEnd()
        }
        aiIdleTrackpadView = object : TextView(context) {
            override fun performClick(): Boolean = super.performClick()
            override fun onTouchEvent(event: MotionEvent): Boolean = handleAiRowTrackpadTouch(this, event)
        }.apply {
            text = ""
            textSize = 12.5f
            gravity = Gravity.CENTER
            maxLines = 1
            typeface = Typeface.DEFAULT
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            visibility = GONE
        }
        aiConvertBtn = makeStripIconButton(R.drawable.ic_ime_convert, "変換") {
            listener?.onConvertCycleClick()
        }.apply {
            visibility = GONE
        }
        aiRowContainer.addView(aiCandidateScroll)
        aiRowContainer.addView(aiIdleTrackpadView)
        aiRowContainer.addView(aiConvertBtn)

        aiRowDivider = View(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1))
            visibility = GONE
        }

        row1Container = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, scaledRowDp(50f))
            setPadding(dp(4f), dp(2f), dp(4f), dp(2f))
        }

        allToolsBtn = makeStripIconButton(R.drawable.ic_ime_menu_grid, "すべてのツール") {
            listener?.onOpenAllTools()
        }

        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }
        candidateRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        }
        candidateScroll.addView(candidateRow)

        toolbarRow1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }

        forgetConfirmBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            setPadding(dp(8f), dp(2f), dp(4f), dp(2f))
            visibility = GONE
        }

        expandCandidatesBtn = makeStripIconButton(R.drawable.ic_ime_expand_more, "候補一覧を開く") {
            listener?.onToggleExpandCandidates()
        }

        dismissZeroQueryBtn = makeStripIconButton(R.drawable.ic_ime_close, "予測候補を閉じてツールバーを表示") {
            listener?.onDismissZeroQueryCandidates()
        }

        row1Container.addView(allToolsBtn)
        row1Container.addView(candidateScroll)
        row1Container.addView(toolbarRow1)
        row1Container.addView(forgetConfirmBar)
        row1Container.addView(expandCandidatesBtn)
        row1Container.addView(dismissZeroQueryBtn)

        addView(aiRowContainer)
        addView(aiRowDivider)
        addView(row1Container)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (aiTrackpadActive || aiTrackpadSelectionMode) return false
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            touchDownX = ev.x
            touchDownY = ev.y
            touchStartedInAiTrackpad = !isComposingFlag &&
                aiRowContainer.visibility == VISIBLE &&
                aiIdleTrackpadView.visibility == VISIBLE &&
                ev.y >= aiRowContainer.top &&
                ev.y <= aiRowContainer.bottom
        } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            touchStartedInAiTrackpad = false
        }
        // Never intercept or swipe-dismiss gestures started on the 2nd-tier cursor slide trackpad
        if (touchStartedInAiTrackpad) {
            return false
        }
        if (!settings.candidateBarSwipeDownDismiss) return super.onInterceptTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = ev.x - touchDownX
            val dy = ev.y - touchDownY
            if (dy > dp(24f) && abs(dy) > abs(dx) * 1.4f) {
                listener?.onSwipeDownDismiss()
                return true
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAiPendingDimTimer()
        aiTrackpadLastTapUpTimeMs = 0L
        aiTrackpadSelectionMode = false
        aiTrackpadActive = false
        if (aiTrackpadSessionStarted) {
            aiTrackpadSessionStarted = false
            listener?.onAiRowTrackpadStateChanged(false, false)
        }
    }

    private fun cancelAiPendingDimTimer() {
        if (aiPendingDimScheduled) {
            removeCallbacks(aiPendingDimRunnable)
            aiPendingDimScheduled = false
        }
        aiPendingDimmed = false
    }

    fun update(
        newSettings: ImeSettings,
        newTheme: ResolvedTheme,
        newCandidates: List<CandidateItem>,
        focusedIndex: Int = -1,
        isCandidatesExpanded: Boolean = false,
        isAllToolsOpen: Boolean = false,
        showDedicatedAiRow: Boolean = false,
        isComposing: Boolean = false,
        composingPreedit: String = "",
        mirrorHiraganaInAiRow: Boolean = false,
        liveOverriddenByLearning: Boolean = false,
        showAiConvertButton: Boolean = false,
        isAiPending: Boolean = false,
        dedicatedLiveCandidate: CandidateItem? = null,
        dedicatedAiCandidate: CandidateItem? = null,
        staleAiPreview: String = "",
        pendingForget: CandidateItem? = null
    ) {
        val listChanged = candidates != newCandidates
        settings = newSettings
        theme = newTheme
        candidates = newCandidates
        focusedCandidateIndex = focusedIndex
        candidatesExpanded = isCandidatesExpanded
        allToolsOpen = isAllToolsOpen
        showDedicatedAiRowFlag = showDedicatedAiRow
        isComposingFlag = isComposing
        currentPendingPreedit = composingPreedit
        mirrorHiraganaInAiRowFlag = mirrorHiraganaInAiRow
        liveOverriddenByLearningFlag = liveOverriddenByLearning
        showAiConvertBtnFlag = showAiConvertButton
        isAiPendingFlag = isAiPending
        dedicatedLiveCandidateItem = dedicatedLiveCandidate
        dedicatedAiCandidateItem = dedicatedAiCandidate
        staleAiPreviewText = staleAiPreview
        pendingForgetCandidate = pendingForget

        applyOrientationRowHeights()
        render(resetCandidateScroll = listChanged && focusedIndex <= 0)
    }

    private fun render(resetCandidateScroll: Boolean = false) {
        val t = theme ?: return
        setBackgroundColor(t.candidateBarBg)

        val displayDedicatedAiRow = settings.aiDedicatedTopRowEnabled &&
            settings.liveConversionEnabled &&
            showDedicatedAiRowFlag
        val upperCandidate = dedicatedLiveCandidateItem ?: dedicatedAiCandidateItem
        val aiEntry: IndexedValue<CandidateItem>? = if (isComposingFlag && upperCandidate != null) {
            val idx = candidates.indexOfFirst { it.value == upperCandidate.value && it.annotation == upperCandidate.annotation }
                .takeIf { it >= 0 }
                ?: candidates.indexOfFirst { it.value == upperCandidate.value }
            IndexedValue(idx, upperCandidate)
        } else {
            null
        }

        // Keep original AI candidate visible in the lower strip (in normal text color) ONLY when
        // personal learning overrode Live Conversion so the user can always tap back to AI in 1 tap.
        val lowerCandidates = if (displayDedicatedAiRow && !liveOverriddenByLearningFlag) {
            candidates.withIndex().filter { it.value.annotation != "AI" }
        } else {
            candidates.withIndex().toList()
        }
        val lowerRowHandlesFocus = focusedCandidateIndex >= 0 &&
            lowerCandidates.any { it.index == focusedCandidateIndex }

        aiRowContainer.visibility = if (displayDedicatedAiRow) VISIBLE else GONE
        aiRowDivider.visibility = if (displayDedicatedAiRow) VISIBLE else GONE
        if (displayDedicatedAiRow) {
            aiRowDivider.setBackgroundColor(ThemeResolver.applyAlpha(t.candidateText, 0.14f))
            renderDedicatedAiRow(t, aiEntry, lowerRowHandlesFocus)
        }

        val forgetTarget = pendingForgetCandidate
        if (forgetTarget != null) {
            candidateScroll.visibility = GONE
            toolbarRow1.visibility = GONE
            allToolsBtn.visibility = GONE
            expandCandidatesBtn.visibility = GONE
            dismissZeroQueryBtn.visibility = GONE
            forgetConfirmBar.visibility = VISIBLE
            renderForgetConfirmBar(t, forgetTarget)
            return
        }
        forgetConfirmBar.visibility = GONE

        // Never show an empty 50dp candidate strip if the only candidate was hoisted into the AI row
        val showingCandidates = lowerCandidates.isNotEmpty() && !allToolsOpen

        candidateScroll.visibility = if (showingCandidates) VISIBLE else GONE
        expandCandidatesBtn.visibility = if (showingCandidates) VISIBLE else GONE
        dismissZeroQueryBtn.visibility = if (showingCandidates && !isComposingFlag) VISIBLE else GONE
        dismissZeroQueryBtn.setColorFilter(t.keyHintText, PorterDuff.Mode.SRC_IN)
        toolbarRow1.visibility = if (showingCandidates) GONE else VISIBLE

        allToolsBtn.visibility = if (showingCandidates) GONE else VISIBLE
        allToolsBtn.setImageResource(if (allToolsOpen) R.drawable.ic_ime_arrow_back else R.drawable.ic_ime_menu_grid)
        allToolsBtn.setColorFilter(
            if (allToolsOpen) t.candidateText else t.keyHintText,
            PorterDuff.Mode.SRC_IN
        )

        expandCandidatesBtn.setImageResource(
            if (candidatesExpanded) R.drawable.ic_ime_expand_less else R.drawable.ic_ime_expand_more
        )
        expandCandidatesBtn.setColorFilter(t.candidateText, PorterDuff.Mode.SRC_IN)

        if (showingCandidates) {
            renderCandidates(t, lowerCandidates, resetCandidateScroll)
        } else {
            renderToolbar(t)
        }
    }

    private fun resolveAiTextColor(t: ResolvedTheme): Int {
        return if (settings.aiHighlightColorEnabled) {
            if (settings.aiHighlightColorArgb != 0L) settings.aiHighlightColorArgb.toInt() else t.accentKeyBg
        } else {
            t.candidateText
        }
    }

    private fun renderDedicatedAiRow(
        t: ResolvedTheme,
        aiEntry: IndexedValue<CandidateItem>?,
        lowerRowHandlesFocus: Boolean = false
    ) {
        val aiTextColor = resolveAiTextColor(t)
        val showConvertBtn = isComposingFlag && showAiConvertBtnFlag
        val fullBarMinWidth = (width - dp(if (showConvertBtn) 50f else 8f)).coerceAtLeast(dp(160f))

        if (!isComposingFlag) {
            cancelAiPendingDimTimer()
            aiCandidateScroll.visibility = GONE
            aiConvertBtn.visibility = GONE
            aiIdleTrackpadView.visibility = VISIBLE
            updateAiIdleTrackpadVisual(t)
            return
        }
        if (aiTrackpadActive || aiTrackpadSelectionMode || aiTrackpadSessionStarted) {
            aiTrackpadActive = false
            aiTrackpadSelectionMode = false
            aiTrackpadLastTapUpTimeMs = 0L
            if (aiTrackpadSessionStarted) {
                aiTrackpadSessionStarted = false
                listener?.onAiRowTrackpadStateChanged(false, false)
            }
        }
        aiIdleTrackpadView.visibility = GONE
        aiCandidateScroll.visibility = VISIBLE
        aiConvertBtn.visibility = if (showConvertBtn) VISIBLE else GONE
        if (showConvertBtn) {
            aiConvertBtn.setColorFilter(t.candidateText, PorterDuff.Mode.SRC_IN)
        }

        val desiredText: String
        val desiredColor: Int
        val desiredFocused: Boolean
        val desiredTag: CandidateItem?
        if (mirrorHiraganaInAiRowFlag && currentPendingPreedit.isNotEmpty()) {
            // Inverted mode: 2nd row strictly shows raw Hiragana reading at steady full opacity (never converts or blinks)
            lastPendingPreedit = ""
            cancelAiPendingDimTimer()
            val hiraIdx = candidates.indexOfFirst { it.value == currentPendingPreedit }
            val hiraCand = if (hiraIdx >= 0) {
                candidates[hiraIdx]
            } else {
                CandidateItem(
                    id = -30001,
                    value = currentPendingPreedit,
                    reading = currentPendingPreedit,
                    annotation = "HIRA",
                    isSynthetic = true
                )
            }
            desiredText = currentPendingPreedit
            desiredColor = aiTextColor
            desiredFocused = shouldFocusDedicatedAiRow(
                mirrorHiragana = true,
                lowerRowHandlesFocus = lowerRowHandlesFocus,
                entryIndex = hiraIdx,
                focusedIndex = focusedCandidateIndex
            )
            desiredTag = hiraCand
        } else if (aiEntry != null) {
            cancelAiPendingDimTimer()
            desiredText = aiEntry.value.value
            desiredColor = aiTextColor
            desiredFocused = shouldFocusDedicatedAiRow(
                mirrorHiragana = false,
                lowerRowHandlesFocus = lowerRowHandlesFocus,
                entryIndex = aiEntry.index,
                focusedIndex = focusedCandidateIndex
            )
            desiredTag = aiEntry.value
        } else if (staleAiPreviewText.isNotEmpty()) {
            // Keep stale text at full opacity while typing; only dim if waiting >= 600ms after the latest keystroke
            if (isAiPendingFlag) {
                if (currentPendingPreedit != lastPendingPreedit) {
                    lastPendingPreedit = currentPendingPreedit
                    cancelAiPendingDimTimer()
                    aiPendingDimScheduled = true
                    postDelayed(aiPendingDimRunnable, AI_PENDING_DIM_DELAY_MS)
                } else if (!aiPendingDimmed && !aiPendingDimScheduled) {
                    aiPendingDimScheduled = true
                    postDelayed(aiPendingDimRunnable, AI_PENDING_DIM_DELAY_MS)
                }
            } else {
                lastPendingPreedit = ""
                cancelAiPendingDimTimer()
            }
            desiredText = staleAiPreviewText
            desiredColor = if (aiPendingDimmed) {
                ThemeResolver.applyAlpha(aiTextColor, 0.55f)
            } else {
                aiTextColor
            }
            desiredFocused = false
            desiredTag = null
        } else {
            cancelAiPendingDimTimer()
            desiredText = "…"
            desiredColor = ThemeResolver.applyAlpha(t.keyHintText, 0.42f)
            desiredFocused = false
            desiredTag = null
        }

        // Skip layout/scroll churn when AI display content did not change
        val textChanged = desiredText != lastRenderedAiText
        if (!textChanged &&
            desiredColor == lastRenderedAiColor &&
            desiredFocused == lastRenderedAiFocused &&
            desiredTag == lastRenderedAiCandidate &&
            aiPrimaryView.minimumWidth == fullBarMinWidth
        ) {
            return
        }

        lastRenderedAiText = desiredText
        lastRenderedAiColor = desiredColor
        lastRenderedAiFocused = desiredFocused
        lastRenderedAiCandidate = desiredTag

        aiPrimaryView.text = desiredText
        aiPrimaryView.setTextColor(desiredColor)
        aiPrimaryView.tag = desiredTag
        aiPrimaryView.isClickable = desiredTag != null
        aiPrimaryView.isLongClickable = desiredTag != null
        aiPrimaryView.minimumWidth = fullBarMinWidth
        if (desiredFocused) {
            aiFocusedDrawable.setColor(t.keyPressedBg)
            aiPrimaryView.background = aiFocusedDrawable
            (aiPrimaryView.layoutParams as? LayoutParams)?.setMargins(dp(3f), dp(3f), dp(3f), dp(3f))
        } else {
            aiPrimaryView.background = null
            (aiPrimaryView.layoutParams as? LayoutParams)?.setMargins(0, 0, 0, 0)
        }

        if (textChanged) {
            aiCandidateScroll.post { scrollAiRowToEnd() }
        }
    }

    private fun updateAiIdleTrackpadVisual(t: ResolvedTheme) {
        when {
            aiTrackpadSelectionMode -> {
                aiIdleTrackpadView.text = "◀  範囲選択  ▶"
                aiIdleTrackpadView.setTextColor(t.accentKeyBg)
                aiTrackpadActiveDrawable.setColor(ThemeResolver.applyAlpha(t.accentKeyBg, 0.28f))
                aiIdleTrackpadView.background = aiTrackpadActiveDrawable
            }
            aiTrackpadActive -> {
                aiIdleTrackpadView.text = "◀  カーソル移動  ▶"
                aiIdleTrackpadView.setTextColor(t.keyHintText)
                aiTrackpadActiveDrawable.setColor(ThemeResolver.applyAlpha(t.accentKeyBg, 0.16f))
                aiIdleTrackpadView.background = aiTrackpadActiveDrawable
            }
            else -> {
                aiIdleTrackpadView.text = ""
                aiIdleTrackpadView.background = null
            }
        }
    }

    private fun handleAiRowTrackpadTouch(v: View, ev: MotionEvent): Boolean {
        if (isComposingFlag) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                aiTrackpadDownX = ev.x
                aiTrackpadDownY = ev.y
                aiTrackpadDownTimeMs = ev.eventTime
                aiTrackpadLastX = ev.x
                aiTrackpadLastY = ev.y
                aiTrackpadAccumX = 0f
                aiTrackpadAccumY = 0f
                aiTrackpadActive = false
                aiTrackpadSessionStarted = false
                val isDoubleTap = isAiTrackpadDoubleTap(
                    prevTapUpTimeMs = aiTrackpadLastTapUpTimeMs,
                    prevTapUpX = aiTrackpadLastTapUpX,
                    prevTapUpY = aiTrackpadLastTapUpY,
                    downTimeMs = ev.eventTime,
                    downX = ev.x,
                    downY = ev.y,
                    density = resources.displayMetrics.density
                )
                if (isDoubleTap) {
                    aiTrackpadSelectionMode = true
                    aiTrackpadLastTapUpTimeMs = 0L
                    aiTrackpadSessionStarted = true
                    listener?.onAiRowTrackpadStateChanged(active = true, selectionMode = true)
                    theme?.let { updateAiIdleTrackpadVisual(it) }
                } else {
                    aiTrackpadSelectionMode = false
                }
                // Immediately prevent ancestors from intercepting downward/edge cursor slides
                v.parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val totalDx = ev.x - aiTrackpadDownX
                val totalDy = ev.y - aiTrackpadDownY
                val deltaX = ev.x - aiTrackpadLastX
                val deltaY = ev.y - aiTrackpadLastY
                aiTrackpadLastX = ev.x
                aiTrackpadLastY = ev.y

                if (!aiTrackpadActive) {
                    val activateX = dp(if (aiTrackpadSelectionMode) 6f else 9f)
                    val activateY = dp(if (aiTrackpadSelectionMode) 7f else 10f)
                    if (abs(totalDx) >= activateX || abs(totalDy) >= activateY) {
                        aiTrackpadActive = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        if (!aiTrackpadSessionStarted) {
                            aiTrackpadSessionStarted = true
                            listener?.onAiRowTrackpadStateChanged(active = true, selectionMode = aiTrackpadSelectionMode)
                        }
                        theme?.let { updateAiIdleTrackpadVisual(it) }
                    }
                }
                if (aiTrackpadActive) {
                    val (stepX, stepY) = computeAiTrackpadStepPx(
                        sensitivityDp = settings.aiRowTrackpadSensitivityDp,
                        density = resources.displayMetrics.density
                    )
                    var moveX = 0
                    var moveY = 0

                    aiTrackpadAccumX += deltaX
                    while (aiTrackpadAccumX >= stepX) {
                        moveX++
                        aiTrackpadAccumX -= stepX
                    }
                    while (aiTrackpadAccumX <= -stepX) {
                        moveX--
                        aiTrackpadAccumX += stepX
                    }

                    aiTrackpadAccumY += deltaY
                    while (aiTrackpadAccumY >= stepY) {
                        moveY++
                        aiTrackpadAccumY -= stepY
                    }
                    while (aiTrackpadAccumY <= -stepY) {
                        moveY--
                        aiTrackpadAccumY += stepY
                    }

                    // Cross-axis jitter damping: fast horizontal slides don't accidentally hop lines,
                    // while deliberate vertical pulls smoothly move cursor up/down line by line.
                    if (moveX != 0 && moveY == 0) {
                        aiTrackpadAccumY *= 0.35f
                    } else if (moveY != 0 && moveX == 0) {
                        aiTrackpadAccumX *= 0.35f
                    }

                    if (moveX != 0 || moveY != 0) {
                        listener?.onAiRowCursorSlide(moveX, moveY, extendSelection = aiTrackpadSelectionMode)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasActive = aiTrackpadActive
                val wasSelection = aiTrackpadSelectionMode
                v.parent?.requestDisallowInterceptTouchEvent(false)
                if (ev.actionMasked == MotionEvent.ACTION_UP && !wasActive && !wasSelection) {
                    val tapDuration = ev.eventTime - aiTrackpadDownTimeMs
                    val moveDist = kotlin.math.hypot(
                        (ev.x - aiTrackpadDownX).toDouble(),
                        (ev.y - aiTrackpadDownY).toDouble()
                    ).toFloat()
                    if (tapDuration in 0L..AI_TRACKPAD_SINGLE_TAP_MAX_DURATION_MS && moveDist <= dp(12f)) {
                        aiTrackpadLastTapUpTimeMs = ev.eventTime
                        aiTrackpadLastTapUpX = ev.x
                        aiTrackpadLastTapUpY = ev.y
                    } else {
                        aiTrackpadLastTapUpTimeMs = 0L
                    }
                } else {
                    aiTrackpadLastTapUpTimeMs = 0L
                }
                aiTrackpadActive = false
                aiTrackpadSelectionMode = false
                if (aiTrackpadSessionStarted) {
                    aiTrackpadSessionStarted = false
                    listener?.onAiRowTrackpadStateChanged(active = false, selectionMode = false)
                }
                theme?.let { updateAiIdleTrackpadVisual(it) }
                if (ev.actionMasked == MotionEvent.ACTION_UP && !wasActive) {
                    v.performClick()
                }
                return true
            }
        }
        return false
    }

    private fun scrollAiRowToEnd() {
        val child = aiCandidateScroll.getChildAt(0) ?: return
        val viewportW = aiCandidateScroll.width - aiCandidateScroll.paddingLeft - aiCandidateScroll.paddingRight
        if (viewportW <= 0) return
        val maxScroll = (child.width - viewportW).coerceAtLeast(0)
        aiCandidateScroll.scrollTo(maxScroll, 0)
    }

    private fun obtainCandidateView(index: Int): TextView {
        if (index < candidateViewPool.size) {
            return candidateViewPool[index]
        }
        val tv = TextView(context).apply {
            textSize = 17.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(6f), dp(16f), dp(6f))
            typeface = Typeface.DEFAULT
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
            setOnClickListener(sharedCandidateClickListener)
            isLongClickable = true
            setOnLongClickListener(sharedCandidateLongClickListener)
        }
        candidateViewPool.add(tv)
        return tv
    }

    private fun obtainDividerView(index: Int): View {
        if (index < dividerViewPool.size) {
            return dividerViewPool[index]
        }
        val div = View(context).apply {
            layoutParams = LayoutParams(dp(1f).coerceAtLeast(1), dp(22f)).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
        }
        dividerViewPool.add(div)
        return div
    }

    private fun renderCandidates(
        t: ResolvedTheme,
        indexedCandidates: List<IndexedValue<CandidateItem>>,
        resetScroll: Boolean
    ) {
        val dividerColor = ThemeResolver.applyAlpha(t.candidateText, 0.20f)
        val aiTextColor = resolveAiTextColor(t)
        candidateFocusedDrawable.setColor(t.keyPressedBg)
        var focusedView: View? = null

        val count = indexedCandidates.size
        // Ensure candidateRow holds interleaved [tv0, div0, tv1, div1, ...] reusing existing pooled views
        for (i in 0 until count) {
            val indexed = indexedCandidates[i]
            val item = indexed.value
            val isFocused = indexed.index == focusedCandidateIndex
            val isAiHighlight = item.annotation == "AI" && !liveOverriddenByLearningFlag

            val tv = obtainCandidateView(i)
            if (tv.parent == null) {
                candidateRow.addView(tv)
            }
            tv.visibility = VISIBLE
            tv.tag = item
            if (tv.text != item.value) {
                tv.text = item.value
            }
            tv.setTextColor(if (isAiHighlight) aiTextColor else t.candidateText)
            val lp = tv.layoutParams as LayoutParams
            if (isFocused) {
                tv.background = candidateFocusedDrawable
                lp.setMargins(dp(3f), dp(5f), dp(3f), dp(5f))
                focusedView = tv
            } else {
                if (tv.background != null) tv.background = null
                if (lp.leftMargin != 0 || lp.topMargin != 0) lp.setMargins(0, 0, 0, 0)
            }

            if (i < count - 1) {
                val div = obtainDividerView(i)
                if (div.parent == null) {
                    candidateRow.addView(div)
                }
                div.visibility = VISIBLE
                div.setBackgroundColor(dividerColor)
            }
        }

        // Hide any surplus pooled views without detaching/re-allocating
        for (i in count until candidateViewPool.size) {
            candidateViewPool[i].visibility = GONE
        }
        val neededDividers = (count - 1).coerceAtLeast(0)
        for (i in neededDividers until dividerViewPool.size) {
            dividerViewPool[i].visibility = GONE
        }

        if (resetScroll) {
            candidateScroll.scrollTo(0, 0)
        } else if (focusedView != null) {
            val target = focusedView!!
            candidateScroll.post {
                val targetX = (target.left - dp(24f)).coerceAtLeast(0)
                candidateScroll.smoothScrollTo(targetX, 0)
            }
        }
    }

    fun setDragHighlight(
        dragged: ToolbarActionId?,
        hovered: ToolbarDropTarget?,
        hoverTopBarEmpty: Boolean = false
    ) {
        if (draggingToolbarAction == dragged &&
            dragHoverTarget == hovered &&
            dragHoverTopBarEmpty == hoverTopBarEmpty
        ) {
            return
        }
        draggingToolbarAction = dragged
        dragHoverTarget = hovered
        dragHoverTopBarEmpty = hoverTopBarEmpty
        val t = theme ?: return
        if (toolbarRow1.visibility == VISIBLE) {
            // Update highlight visuals IN-PLACE without removeAllViews() so slot rects stay measured during 90/120Hz drops!
            applyToolbarStylesInPlace(t)
        }
    }

    /**
     * Hit-tests raw screen coordinates against Row 1 toolbar slots while All Tools is open.
     * Returns (isInsideTopBar, matchedDropTargetOrNull) including SWAP vs INSERT_BEFORE/AFTER edge zones.
     */
    fun hitTestTopToolbar(rawX: Float, rawY: Float): Pair<Boolean, ToolbarDropTarget?> {
        if (!allToolsOpen || toolbarRow1.visibility != VISIBLE) return false to null
        val verticalSlop = dp(10f)
        for ((action, view) in row1SlotViews) {
            if (view.width <= 0 || view.height <= 0) continue
            view.getLocationOnScreen(hitLoc)
            val left = hitLoc[0].toFloat()
            val top = (hitLoc[1] - verticalSlop).toFloat()
            val right = (hitLoc[0] + view.width).toFloat()
            val bottom = (hitLoc[1] + view.height + verticalSlop).toFloat()
            if (rawX in left..right && rawY in top..bottom) {
                val relX = ((rawX - left) / view.width.toFloat()).coerceIn(0f, 1f)
                val mode = ToolbarOrderHelper.classifySlotDropMode(relX)
                return true to ToolbarDropTarget(action, mode)
            }
        }
        toolbarRow1.getLocationOnScreen(hitLoc)
        val barLeft = hitLoc[0].toFloat()
        val barTop = (hitLoc[1] - verticalSlop).toFloat()
        val barRight = (hitLoc[0] + toolbarRow1.width).toFloat()
        val barBottom = (hitLoc[1] + toolbarRow1.height + verticalSlop).toFloat()
        if (rawX in barLeft..barRight && rawY in barTop..barBottom) {
            return true to null
        }
        return false to null
    }

    private fun renderToolbar(t: ResolvedTheme) {
        val row1Items = settings.visibleToolbarItems().take(6)

        if (row1Items != renderedRow1Tools || allToolsOpen != renderedRow1DragMode) {
            toolbarRow1.removeAllViews()
            row1SlotViews.clear()
            for (tool in row1Items) {
                val btn = createToolbarIconButton(tool, fixedWidth = false, allowLongPressDrag = allToolsOpen)
                row1SlotViews[tool] = btn
                toolbarRow1.addView(btn)
            }
            renderedRow1Tools = row1Items
            renderedRow1DragMode = allToolsOpen
        }

        applyToolbarStylesInPlace(t)
    }

    private fun applyToolbarStylesInPlace(t: ResolvedTheme) {
        if (allToolsOpen && dragHoverTopBarEmpty) {
            row1DropHighlightDrawable.setColor(ThemeResolver.applyAlpha(t.accentKeyBg, 0.14f))
            row1DropHighlightDrawable.setStroke(dp(1.5f).coerceAtLeast(1), t.accentKeyBg)
            toolbarRow1.background = row1DropHighlightDrawable
        } else {
            toolbarRow1.background = null
        }

        for ((tool, btn) in row1SlotViews) {
            styleToolbarIconButton(btn, tool, t, allowLongPressDrag = allToolsOpen)
        }
    }

    private fun renderForgetConfirmBar(t: ResolvedTheme, candidate: CandidateItem) {
        forgetConfirmBar.removeAllViews()
        val label = TextView(context).apply {
            text = "「${candidate.value}」"
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(t.candidateText)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(6f)
            }
        }
        val registerDictBtn = TextView(context).apply {
            text = "辞書登録"
            textSize = 13f
            setTextColor(t.accentKeyText)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(8f).toFloat()
                setColor(t.accentKeyBg)
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f)
            }
            setOnClickListener { listener?.onRegisterCandidateToDictionary(candidate) }
        }
        val forgetBtn = TextView(context).apply {
            text = "学習削除"
            textSize = 12.5f
            setTextColor(t.candidateText)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(8f).toFloat()
                setColor(ThemeResolver.applyAlpha(t.keyHintText, 0.16f))
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4f)
            }
            setOnClickListener { listener?.onConfirmForgetCandidate(candidate) }
        }
        val cancelBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_ime_close)
            setColorFilter(t.keyHintText, PorterDuff.Mode.SRC_IN)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "キャンセル"
            val pad = dp(8f)
            setPadding(pad, pad, pad, pad)
            layoutParams = LayoutParams(dp(36f), LayoutParams.MATCH_PARENT)
            setOnClickListener { listener?.onCancelForgetCandidate() }
        }
        forgetConfirmBar.addView(label)
        forgetConfirmBar.addView(registerDictBtn)
        forgetConfirmBar.addView(forgetBtn)
        forgetConfirmBar.addView(cancelBtn)
    }

    private fun isToolbarActionActive(action: ToolbarActionId): Boolean {
        return when (action) {
            ToolbarActionId.LIVE_CONVERSION -> settings.liveConversionEnabled
            ToolbarActionId.LIVE_EDITOR_MIRROR -> settings.liveConversionEnabled && settings.liveConversionMirrorToEditor
            ToolbarActionId.PRIVATE_MODE -> settings.privateModeEnabled
            else -> false
        }
    }

    private fun createToolbarIconButton(
        action: ToolbarActionId,
        fixedWidth: Boolean,
        allowLongPressDrag: Boolean
    ): ImageView {
        return ImageView(context).apply {
            setImageResource(action.iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(9f)
            setPadding(pad, pad, pad, pad)
            layoutParams = if (fixedWidth) {
                LayoutParams(dp(48f), LayoutParams.MATCH_PARENT).apply {
                    setMargins(dp(2f), dp(4f), dp(2f), dp(4f))
                }
            } else {
                LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(2f), dp(4f), dp(2f), dp(4f))
                }
            }
            setOnClickListener {
                listener?.onToolbarAction(action)
            }
            if (allowLongPressDrag) {
                isLongClickable = true
                setOnLongClickListener {
                    listener?.onToolbarLongPressDragStart(action)
                    true
                }
            } else {
                isLongClickable = false
                setOnLongClickListener(null)
            }
        }
    }

    private fun styleToolbarIconButton(
        btn: ImageView,
        action: ToolbarActionId,
        t: ResolvedTheme,
        allowLongPressDrag: Boolean
    ) {
        val isActive = isToolbarActionActive(action)
        val isDragged = allowLongPressDrag && action == draggingToolbarAction
        val hoverTarget = if (allowLongPressDrag && dragHoverTarget?.action == action) dragHoverTarget else null
        val isHoveredSwap = hoverTarget?.mode == ToolbarDropMode.SWAP
        val isHoveredInsert = hoverTarget != null && hoverTarget.mode != ToolbarDropMode.SWAP
        btn.setColorFilter(
            when {
                isHoveredSwap -> t.accentKeyBg
                isActive -> t.accentKeyBg
                else -> t.keyHintText
            },
            PorterDuff.Mode.SRC_IN
        )
        btn.contentDescription = if (isActive) "${action.label} (ON)" else action.label
        btn.alpha = if (isDragged) 0.35f else 1.0f
        btn.background = when {
            isHoveredInsert && hoverTarget != null -> {
                val baseBg = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(ThemeResolver.applyAlpha(t.accentKeyBg, 0.12f))
                    setStroke(dp(1f).coerceAtLeast(1), ThemeResolver.applyAlpha(t.accentKeyBg, 0.45f))
                }
                val bar = GradientDrawable().apply {
                    cornerRadius = dp(2f).toFloat()
                    setColor(t.accentKeyBg)
                }
                LayerDrawable(arrayOf(baseBg, bar)).apply {
                    setLayerWidth(1, dp(3.5f).coerceAtLeast(3))
                    setLayerInsetTop(1, dp(3f))
                    setLayerInsetBottom(1, dp(3f))
                    setLayerGravity(
                        1,
                        if (hoverTarget.mode == ToolbarDropMode.INSERT_BEFORE) Gravity.LEFT else Gravity.RIGHT
                    )
                }
            }
            isHoveredSwap -> GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(ThemeResolver.applyAlpha(t.accentKeyBg, 0.26f))
                setStroke(dp(2f).coerceAtLeast(2), t.accentKeyBg)
            }
            isActive -> GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(ThemeResolver.applyAlpha(t.accentKeyBg, 0.22f))
                if (allowLongPressDrag) {
                    setStroke(dp(1f).coerceAtLeast(1), ThemeResolver.applyAlpha(t.accentKeyBg, 0.55f))
                }
            }
            allowLongPressDrag -> GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(ThemeResolver.applyAlpha(t.keyHintText, 0.08f))
                setStroke(dp(1f).coerceAtLeast(1), ThemeResolver.applyAlpha(t.keyHintText, 0.24f))
            }
            else -> null
        }
    }

    private fun makeStripIconButton(
        @DrawableRes iconRes: Int,
        desc: String,
        onClick: () -> Unit
    ): ImageView {
        return ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = desc
            val pad = dp(9f)
            setPadding(pad, pad, pad, pad)
            layoutParams = LayoutParams(dp(42f), LayoutParams.MATCH_PARENT)
            setOnClickListener { onClick() }
        }
    }
}
