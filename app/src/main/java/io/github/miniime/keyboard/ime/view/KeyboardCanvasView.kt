package io.github.miniime.keyboard.ime.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import io.github.miniime.keyboard.data.FlickIndicatorStyle
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.LongPressDakutenMode
import io.github.miniime.keyboard.data.PostFlickDakutenMode
import io.github.miniime.keyboard.data.TouchCalibrationProfile
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.KanaVoicingModifier
import io.github.miniime.keyboard.engine.KeyboardInputMode
import io.github.miniime.keyboard.engine.ProbableKey
import io.github.miniime.keyboard.ime.EditShortcut
import io.github.miniime.keyboard.ime.FlickDakutenGesturePhysics
import io.github.miniime.keyboard.ime.KeyAction
import io.github.miniime.keyboard.ime.KeySpecialVisual
import io.github.miniime.keyboard.ime.KeySpec
import io.github.miniime.keyboard.ime.KeyStyle
import io.github.miniime.keyboard.ime.KeyboardLayouts
import io.github.miniime.keyboard.ime.PostFlickDakutenTracker
import io.github.miniime.keyboard.ime.SpatialKeyCandidate
import io.github.miniime.keyboard.ime.TouchFlickPhysics
import io.github.miniime.keyboard.ime.TouchSample
import io.github.miniime.keyboard.theme.BitmapDecodeHelper
import io.github.miniime.keyboard.theme.ResolvedTheme
import io.github.miniime.keyboard.theme.ThemeResolver
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Ultra-responsive custom Canvas View for the Mini IME keyboard surface.
 * Pure GPU hardware-accelerated drawing (no setShadowLayer software fallbacks),
 * snappy 12-key flick with hysteresis & tactile petal ticks, continuous repeat on Backspace
 * and Left/Right cursor keys, smooth QWERTY slide-to-key correction, and all GboardWu gestures.
 */
class KeyboardCanvasView(context: Context) : View(context) {

    data class Flick12TouchMeta(
        val probableKeys: List<ProbableKey> = emptyList(),
        val rawDxDp: Float? = null,
        val rawDyDp: Float? = null,
        val flickAngleErrorDeg: Float? = null,
        val voicingModifier: KanaVoicingModifier = KanaVoicingModifier.NONE,
        val unifiedAmbiguous: Boolean = false
    )

    interface Listener {
        fun onFlick12Key(
            groupIndex: Int,
            direction: FlickDirection,
            isTap: Boolean,
            meta: Flick12TouchMeta = Flick12TouchMeta()
        )
        fun onCharKey(
            text: String,
            wasUpFlick: Boolean,
            probableKeys: List<ProbableKey> = emptyList()
        )
        fun onModifierKanaKey()
        fun onBackspaceTap(shiftHeld: Boolean)
        fun onBackspaceSwipePreviewStart(): String? = null
        fun onBackspaceSwipePreviewStep(deltaSteps: Int): Pair<Boolean, String?> = false to null
        fun onBackspaceSwipePreviewClear(): Pair<Boolean, String?> = false to null
        fun onBackspaceSwipePreviewCommit(): Boolean = false
        fun onBackspaceSwipePreviewCancel() {}
        fun onBackspaceSwipeRestore()
        fun onEnterKey()
        fun onSpaceKey(wasUpFlick: Boolean = false)
        fun onShiftKey()
        fun onLanguageSwitchKey()
        fun onModeSwitchKey(targetMode: io.github.miniime.keyboard.engine.KeyboardInputMode)
        fun onSymbolsPageToggleKey()
        fun onCursorMoveKey(dx: Int, dy: Int)
        fun onUndoOrLeftKey()
        fun onEmojiOpenKey()
        fun onTrackpadSessionStateChanged(active: Boolean) {}
        fun onTrackpadMove(dxSteps: Int, dySteps: Int)
        fun onLongPressEditShortcut(shortcut: EditShortcut)
        fun onHapticFeedback(strong: Boolean = false)
    }

    var listener: Listener? = null
    var calibrationProfileProvider: (() -> TouchCalibrationProfile)? = null

    private var grid: KeyboardLayouts.LayoutGrid = KeyboardLayouts.LayoutGrid(4, emptyList())
    private var settings: ImeSettings = ImeSettings()
    private var theme: ResolvedTheme? = null
    private var shiftActive: Boolean = false

    private val keyRects = mutableListOf<Pair<KeySpec, RectF>>()
    private val iconCache = SparseArray<Drawable>()
    private var cachedBgImagePath: String? = null
    private var cachedBgBitmap: Bitmap? = null
    private var cachedBgReqWidth: Int = 0
    private val bgDecodeGeneration = AtomicLong(0L)
    private val activePointerByKey = HashMap<KeySpec, ActivePointer>(4)

    companion object {
        const val MIN_HEIGHT_SCALE_UI = 0.80f
        const val MAX_HEIGHT_SCALE_UI = 1.30f

        fun computeKeyboardHeightPx(
            rowCount: Int,
            heightScale: Float,
            isLandscape: Boolean,
            density: Float,
            screenHeightPx: Int
        ): Int {
            val safeDensity = density.coerceAtLeast(1f)
            val baseRowHeightDp = if (isLandscape) 42f else 58f
            val rawHeight = (baseRowHeightDp * safeDensity * rowCount.coerceAtLeast(4) * heightScale + 8f * safeDensity).roundToInt()
            return if (isLandscape) {
                val maxLandHeight = (screenHeightPx * 0.48f).roundToInt().coerceAtLeast((140f * safeDensity).roundToInt())
                rawHeight.coerceAtMost(maxLandHeight)
            } else {
                rawHeight
            }
        }

        fun computeHeightScaleFromDragDelta(
            currentScale: Float,
            dragDyPx: Float,
            rowCount: Int,
            isLandscape: Boolean,
            density: Float
        ): Float {
            val safeDensity = density.coerceAtLeast(1f)
            val baseRowHeightDp = if (isLandscape) 42f else 58f
            val pxPerUnitScale = baseRowHeightDp * safeDensity * rowCount.coerceAtLeast(4)
            if (pxPerUnitScale <= 1f) return currentScale.coerceIn(MIN_HEIGHT_SCALE_UI, MAX_HEIGHT_SCALE_UI)
            // Dragging UP (negative dy) increases keyboard height; dragging DOWN (positive dy) decreases it
            return (currentScale - dragDyPx / pxPerUnitScale).coerceIn(MIN_HEIGHT_SCALE_UI, MAX_HEIGHT_SCALE_UI)
        }

        private val bgDecodeExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "miniime-bg-decode").apply {
                priority = Thread.NORM_PRIORITY - 1
                isDaemon = true
            }
        }
    }

    private data class ActivePointer(
        val pointerId: Int,
        var key: KeySpec,
        var keyRect: RectF,
        var downX: Float,
        var downY: Float,
        val downTimeMs: Long,
        var lastX: Float,
        var lastY: Float,
        var effectiveEndX: Float = downX,
        var effectiveEndY: Float = downY,
        val recentSamples: ArrayList<TouchSample> = ArrayList(8),
        var flickDirection: FlickDirection = FlickDirection.CENTER,
        var isTrackpadActive: Boolean = false,
        var trackpadAccumX: Float = 0f,
        var trackpadAccumY: Float = 0f,
        var isBackspaceSwipeActive: Boolean = false,
        var isBackspacePreviewDelete: Boolean = false,
        var backspaceSwipeAccumX: Float = 0f,
        var backspaceSwipeMinDx: Float = 0f,
        var backspaceSwipeRestoredInGesture: Boolean = false,
        var backspaceSwipeBanner: String? = null,
        var longPressTriggered: Boolean = false,
        var repeatFired: Boolean = false,
        var voicingModifier: KanaVoicingModifier = KanaVoicingModifier.NONE,
        var longPressSettleX: Float = downX,
        var longPressSettleY: Float = downY,
        var holdSlideActive: Boolean = false,
        var holdSlideAnchorX: Float = downX,
        var holdSlideAnchorY: Float = downY,
        val postFlickTracker: PostFlickDakutenTracker = PostFlickDakutenTracker()
    )

    // Independent multi-pointer touch & gesture state (preserves strict touch-down order)
    private val activePointers = LinkedHashMap<Int, ActivePointer>()
    private var longPressPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var dakutenLongPressPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var dakutenLongPressTargetStage: Int = 0

    private val handler = Handler(Looper.getMainLooper())
    private val dakutenLongPressRunnable: Runnable = object : Runnable {
        override fun run() {
            val ptr = activePointers[dakutenLongPressPointerId] ?: return
            val action = ptr.key.action as? KeyAction.Flick12Key ?: return
            val lpMode = settings.effectiveLongPressDakutenMode()
            if (!settings.isLongPressModifierAllowedForDirection(ptr.flickDirection)) return
            val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(action.groupIndex) ?: return
            val baseChar = group.charFor(ptr.flickDirection)
            val filter = settings.experimentalKanaModifierFilter()
            if (lpMode == LongPressDakutenMode.HOLD_SLIDE) {
                if (!ptr.holdSlideActive && FlickAndRomajiTables.hasPrimaryKanaModifier(baseChar, filter)) {
                    ptr.holdSlideActive = true
                    ptr.holdSlideAnchorX = ptr.lastX
                    ptr.holdSlideAnchorY = ptr.lastY
                    ptr.voicingModifier = KanaVoicingModifier.NONE
                    ptr.postFlickTracker.reset()
                    listener?.onHapticFeedback(false)
                    invalidate()
                }
                return
            }
            when (dakutenLongPressTargetStage) {
                1 -> {
                    if (ptr.voicingModifier == KanaVoicingModifier.NONE && FlickAndRomajiTables.hasPrimaryKanaModifier(baseChar, filter)) {
                        ptr.voicingModifier = KanaVoicingModifier.DAKUTEN
                        listener?.onHapticFeedback(false)
                        invalidate()
                        if (!settings.experimentalUnifiedModifierAiJudgeEnabled &&
                            FlickAndRomajiTables.hasSecondaryKanaModifier(baseChar, filter)
                        ) {
                            dakutenLongPressTargetStage = 2
                            val stage2Ms = (settings.experimentalLongPressDelayMs + 40).coerceIn(180, 640).toLong()
                            handler.postDelayed(this, stage2Ms)
                        }
                    }
                }
                2 -> {
                    if (!settings.experimentalUnifiedModifierAiJudgeEnabled &&
                        ptr.voicingModifier == KanaVoicingModifier.DAKUTEN &&
                        FlickAndRomajiTables.hasSecondaryKanaModifier(baseChar, filter)
                    ) {
                        ptr.voicingModifier = KanaVoicingModifier.HANDAKUTEN
                        listener?.onHapticFeedback(true)
                        invalidate()
                    }
                }
            }
        }
    }
    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            val ptr = activePointers[longPressPointerId] ?: return
            if (ptr.key.action is KeyAction.BackspaceKey && !ptr.isBackspaceSwipeActive) {
                ptr.repeatFired = true
                listener?.onBackspaceTap(isEffectiveShiftActive())
                listener?.onHapticFeedback(false)
                handler.postDelayed(this, 55L)
            }
        }
    }
    private val cursorRepeatRunnable = object : Runnable {
        override fun run() {
            val ptr = activePointers[longPressPointerId] ?: return
            val act = ptr.key.action
            if (act is KeyAction.CursorMoveKey) {
                ptr.repeatFired = true
                listener?.onCursorMoveKey(act.dx, act.dy)
                listener?.onHapticFeedback(false)
                handler.postDelayed(this, 55L)
            }
        }
    }
    private val longPressRunnable = Runnable {
        val ptr = activePointers[longPressPointerId] ?: return@Runnable
        val action = ptr.key.action
        when {
            action is KeyAction.BackspaceKey && !ptr.isBackspaceSwipeActive -> {
                ptr.repeatFired = true
                listener?.onBackspaceTap(isEffectiveShiftActive())
                listener?.onHapticFeedback(false)
                handler.postDelayed(backspaceRepeatRunnable, 60L)
            }
            action is KeyAction.CursorMoveKey -> {
                // Rapid continuous cursor movement when holding ◀ or ▶
                ptr.repeatFired = true
                listener?.onCursorMoveKey(action.dx, action.dy)
                listener?.onHapticFeedback(false)
                handler.postDelayed(cursorRepeatRunnable, 55L)
            }
            action is KeyAction.CharKey && settings.longPressEditShortcuts && action.longPressEdit != null -> {
                ptr.longPressTriggered = true
                listener?.onHapticFeedback(true)
                listener?.onLongPressEditShortcut(action.longPressEdit)
                invalidate()
            }
        }
    }

    // Reusable paints (zero-GC draw path)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val popupShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x3D000000
    }
    private val flickBarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flickBarRectF = RectF()
    private val popupFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val clipPath = Path()
    private val tempRectF = RectF()
    private val pillRectF = RectF()
    private val popupRectF = RectF()
    private val popupShadowRectF = RectF()
    private val srcRect = Rect()
    private val dstRect = Rect()

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    fun updateState(
        newGrid: KeyboardLayouts.LayoutGrid,
        newSettings: ImeSettings,
        newTheme: ResolvedTheme,
        isShiftActive: Boolean
    ) {
        val modeChanged = grid.mode != newGrid.mode
        val heightChanged = abs(settings.keyboardHeightScale - newSettings.keyboardHeightScale) > 0.001f ||
            grid.rowCount != newGrid.rowCount
        grid = newGrid
        settings = newSettings
        theme = newTheme
        shiftActive = isShiftActive

        loadBackgroundImageIfNeeded(newTheme.backgroundImagePath)

        if (heightChanged) {
            requestLayout()
        }
        recomputeKeyRects(width, height)
        reconcileActivePointersAfterGridSwap(modeChanged)
        invalidate()
    }

    /**
     * Lightweight grid-only swap during active typing (e.g., Space <-> 変換 or Shift toggle).
     * Never calls requestLayout() or touches background bitmaps.
     */
    fun updateGridOnly(newGrid: KeyboardLayouts.LayoutGrid, isShiftActive: Boolean) {
        val modeChanged = grid.mode != newGrid.mode
        grid = newGrid
        shiftActive = isShiftActive
        recomputeKeyRects(width, height)
        reconcileActivePointersAfterGridSwap(modeChanged)
        invalidate()
    }

    private fun reconcileActivePointersAfterGridSwap(modeChanged: Boolean) {
        if (activePointers.isEmpty()) return
        if (modeChanged) {
            val hadTrackpad = activePointers.values.any { it.isTrackpadActive }
            val hadBsPreview = activePointers.values.any { it.isBackspacePreviewDelete }
            cancelTimers()
            activePointers.clear()
            activePointerByKey.clear()
            if (hadTrackpad) {
                listener?.onTrackpadSessionStateChanged(false)
            }
            if (hadBsPreview) {
                listener?.onBackspaceSwipePreviewCancel()
            }
            return
        }
        // Same keyboard mode (e.g. Shift toggled off mid-roll or Space <-> 変換 swap):
        // re-bind held pointers to the new KeySpec instance at the same slot so highlights stay intact.
        for (ptr in activePointers.values) {
            val matched = keyRects.firstOrNull { (k, _) ->
                abs(k.rowStart - ptr.key.rowStart) < 0.01f &&
                    abs(k.colStartWeight - ptr.key.colStartWeight) < 0.01f
            }
            if (matched != null) {
                ptr.key = matched.first
                ptr.keyRect = matched.second
            }
        }
    }

    private fun loadBackgroundImageIfNeeded(path: String?, forceReload: Boolean = false) {
        if (!forceReload &&
            path == cachedBgImagePath &&
            (path.isNullOrBlank() || (cachedBgBitmap != null && !cachedBgBitmap!!.isRecycled))
        ) {
            return
        }
        val gen = bgDecodeGeneration.incrementAndGet()
        cachedBgImagePath = path
        cachedBgBitmap?.recycle()
        cachedBgBitmap = null
        cachedBgReqWidth = 0
        if (path.isNullOrBlank()) return

        val reqW = if (width > 0) width else resources.displayMetrics.widthPixels
        val reqH = if (height > 0) height else (dp(250f) * settings.keyboardHeightScale).roundToInt()
        cachedBgReqWidth = reqW
        bgDecodeExecutor.execute {
            if (bgDecodeGeneration.get() != gen) return@execute
            val decoded = BitmapDecodeHelper.decodeSampledRotated(path, reqW, reqH)
            handler.post {
                if (bgDecodeGeneration.get() != gen || !isAttachedToWindow) {
                    decoded?.recycle()
                    return@post
                }
                cachedBgBitmap?.recycle()
                cachedBgBitmap = decoded
                invalidate()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val desiredHeight = computeKeyboardHeightPx(
            rowCount = grid.rowCount,
            heightScale = settings.keyboardHeightScale,
            isLandscape = isLandscape,
            density = resources.displayMetrics.density,
            screenHeightPx = resources.displayMetrics.heightPixels
        )
        setMeasuredDimension(width, desiredHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeKeyRects(w, h)
        val bgPath = cachedBgImagePath
        if (!bgPath.isNullOrBlank() && w > 0 && cachedBgReqWidth > 0 && abs(w - cachedBgReqWidth) > cachedBgReqWidth / 4) {
            loadBackgroundImageIfNeeded(bgPath, forceReload = true)
        }
        // Exclude the Spacebar/bottom row from Android 14+ edge Back gestures (well under 200dp limit)
        // so sliding the Spacebar trackpad to the left/right screen edges never closes the keyboard.
        if (w > 0 && h > 0) {
            val rowH = (h / grid.rowCount.coerceAtLeast(4)).coerceAtLeast(1)
            val excludeTop = (h - rowH * 2).coerceAtLeast(0)
            systemGestureExclusionRects = listOf(Rect(0, excludeTop, w, h))
        }
    }

    private fun recomputeKeyRects(w: Int, h: Int) {
        keyRects.clear()
        if (w <= 0 || h <= 0 || grid.keys.isEmpty()) return

        val padH = dp(4f)
        val padV = dp(4f)
        val gapX = dp(4.5f)
        val gapY = dp(5.5f)
        val availW = (w - padH * 2).coerceAtLeast(1f)
        val availH = (h - padV * 2).coerceAtLeast(1f)
        val rowH = availH / grid.rowCount.coerceAtLeast(1)

        for (key in grid.keys) {
            val unitW = availW / key.totalRowWeight.coerceAtLeast(1f)
            val effectiveGapY = gapY * key.rowHeight.coerceAtMost(1f)
            val left = padH + key.colStartWeight * unitW + gapX / 2f
            val right = padH + (key.colStartWeight + key.weight) * unitW - gapX / 2f
            val top = padV + key.rowStart * rowH + effectiveGapY / 2f
            val bottom = padV + (key.rowStart + key.rowHeight) * rowH - effectiveGapY / 2f
            keyRects += key to RectF(left, top, right, bottom)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = theme ?: return

        val panelRadius = dp(settings.panelCornerRadiusDp)
        if (panelRadius > 0f) {
            clipPath.reset()
            tempRectF.set(0f, 0f, width.toFloat(), height.toFloat())
            clipPath.addRoundRect(tempRectF, panelRadius, panelRadius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)
        }

        // Background color or center-cropped, bilinear-filtered image (matching Settings ContentScale.Crop)
        val bmp = cachedBgBitmap
        if (bmp != null && !bmp.isRecycled && width > 0 && height > 0) {
            val viewAspect = width.toFloat() / height.toFloat()
            val bmpAspect = bmp.width.toFloat() / bmp.height.toFloat()
            if (bmpAspect > viewAspect) {
                val cropW = (bmp.height * viewAspect).roundToInt().coerceIn(1, bmp.width)
                val cropX = (bmp.width - cropW) / 2
                srcRect.set(cropX, 0, cropX + cropW, bmp.height)
            } else {
                val cropH = (bmp.width / viewAspect).roundToInt().coerceIn(1, bmp.height)
                val cropY = (bmp.height - cropH) / 2
                srcRect.set(0, cropY, bmp.width, cropY + cropH)
            }
            dstRect.set(0, 0, width, height)
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
            dimPaint.color = Color.argb((t.backgroundImageDimAlpha * 255).toInt(), 0, 0, 0)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        } else {
            bgPaint.color = t.keyboardBg
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        }

        val borderless = !settings.keyBorderEnabled

        if (borderless && grid.isTwelveKey && settings.show12KeySideDividers) {
            val padH = dp(4f)
            val availW = (width - padH * 2).coerceAtLeast(1f)
            val unitW = availW / 5f
            val xLeft = padH + unitW
            val xRight = padH + unitW * 4f
            dividerPaint.color = ThemeResolver.applyAlpha(t.keyText, 0.12f)
            dividerPaint.strokeWidth = dp(0.8f)
            val topY = dp(12f)
            val bottomY = height - dp(12f)
            canvas.drawLine(xLeft, topY, xLeft, bottomY, dividerPaint)
            canvas.drawLine(xRight, topY, xRight, bottomY, dividerPaint)
        }

        val keyRadius = dp(settings.keyCornerRadiusDp)
        keyBorderPaint.color = t.keyBorder
        keyBorderPaint.strokeWidth = dp(1f)

        val isLandscapeView = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val orientationTextScale = if (isLandscapeView && grid.isTwelveKey) 0.86f else 1.0f
        val baseLabelSp = dp(if (grid.isTwelveKey) 22.5f else 19.5f) * settings.keyFontScale * orientationTextScale
        val specialLabelSp = dp(15f) * settings.keyFontScale * orientationTextScale
        val subLabelSp = dp(9.5f) * settings.keyFontScale * orientationTextScale

        // Index active pointers once per frame (zero per-key iterator allocations!)
        activePointerByKey.clear()
        var anyTrackpadActive = false
        var activeBackspaceBanner: String? = null
        var latestPtr: ActivePointer? = null
        if (activePointers.isNotEmpty()) {
            for (ptr in activePointers.values) {
                activePointerByKey[ptr.key] = ptr
                if (ptr.isTrackpadActive) anyTrackpadActive = true
                if (ptr.isBackspacePreviewDelete && !ptr.backspaceSwipeBanner.isNullOrEmpty()) {
                    activeBackspaceBanner = ptr.backspaceSwipeBanner
                }
                latestPtr = ptr
            }
        }
        for ((key, rect) in keyRects) {
            val pressingPtr = if (activePointerByKey.isNotEmpty()) activePointerByKey[key] else null
            val isPressed = pressingPtr != null
            val showPressedHighlight = isPressed && settings.showKeyPressHighlight
            val isPillKey = key.style == KeyStyle.ACCENT || key.style == KeyStyle.PILL_SPECIAL

            if (borderless) {
                if (isPillKey) {
                    val vInset = rect.height() * 0.12f
                    val hInset = dp(2.5f)
                    pillRectF.set(rect.left + hInset, rect.top + vInset, rect.right - hInset, rect.bottom - vInset)
                    val pillRadius = pillRectF.height() / 2f
                    keyFillPaint.color = when {
                        key.style == KeyStyle.ACCENT -> t.accentKeyBg
                        showPressedHighlight -> t.keyPressedBg
                        else -> t.pillSpecialKeyBg
                    }
                    canvas.drawRoundRect(pillRectF, pillRadius, pillRadius, keyFillPaint)
                } else if (key.style == KeyStyle.SPACEBAR && settings.spacebarCustomEnabled && settings.spacebarCustomBgArgb != 0L) {
                    val vInset = rect.height() * 0.14f
                    pillRectF.set(rect.left + dp(2f), rect.top + vInset, rect.right - dp(2f), rect.bottom - vInset)
                    keyFillPaint.color = t.spacebarBg
                    canvas.drawRoundRect(pillRectF, pillRectF.height() / 2f, pillRectF.height() / 2f, keyFillPaint)
                } else if (showPressedHighlight) {
                    keyFillPaint.color = t.keyPressedBg
                    canvas.drawRoundRect(rect, keyRadius, keyRadius, keyFillPaint)
                }
            } else {
                keyFillPaint.color = when {
                    showPressedHighlight && key.style != KeyStyle.ACCENT -> t.keyPressedBg
                    key.style == KeyStyle.ACCENT -> t.accentKeyBg
                    key.style == KeyStyle.PILL_SPECIAL -> t.pillSpecialKeyBg
                    key.style == KeyStyle.SPECIAL -> t.specialKeyBg
                    key.style == KeyStyle.SPACEBAR -> t.spacebarBg
                    else -> t.keyBg
                }
                canvas.drawRoundRect(rect, keyRadius, keyRadius, keyFillPaint)
                canvas.drawRoundRect(rect, keyRadius, keyRadius, keyBorderPaint)
            }

            val textColor = when (key.style) {
                KeyStyle.ACCENT -> t.accentKeyText
                KeyStyle.SPACEBAR -> t.spacebarText
                else -> t.keyText
            }

            when (key.specialVisual) {
                KeySpecialVisual.LANG_PILL_JA -> drawLanguagePill(canvas, rect, isJaActive = true, textColor)
                KeySpecialVisual.LANG_PILL_EN -> drawLanguagePill(canvas, rect, isJaActive = false, textColor)
                KeySpecialVisual.KANA_MODIFIER -> drawKanaModifierKey(canvas, rect, textColor, t.keyHintText)
                KeySpecialVisual.PUNCTUATION_CROSS -> drawPunctuationCross(canvas, rect, textColor, t.keyHintText)
                KeySpecialVisual.NONE -> {
                    val iconRes = key.iconRes
                    if (iconRes != null) {
                        val iconTint = if (key.style == KeyStyle.SPECIAL && borderless) t.keyHintText else textColor
                        drawCenteredIcon(canvas, iconRes, rect, iconTint, dp(21f) * settings.keyFontScale)
                    } else {
                        val isCenterVoicedPreview = pressingPtr != null &&
                            key.action is KeyAction.Flick12Key &&
                            pressingPtr.flickDirection == FlickDirection.CENTER &&
                            pressingPtr.voicingModifier != KanaVoicingModifier.NONE
                        val displayLabel = if (isCenterVoicedPreview) {
                            val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull((key.action as KeyAction.Flick12Key).groupIndex)
                            val base = group?.charFor(FlickDirection.CENTER) ?: key.label
                            val filter = settings.experimentalKanaModifierFilter()
                            if (settings.experimentalUnifiedModifierAiJudgeEnabled && !pressingPtr!!.holdSlideActive) {
                                FlickAndRomajiTables.unifiedPreviewLabel(base, filter)
                            } else {
                                FlickAndRomajiTables.applyVoicing(base, pressingPtr!!.voicingModifier, filter)
                            }
                        } else {
                            key.label
                        }
                        val isSingleCharSpecial = key.style == KeyStyle.SPECIAL &&
                            key.action is KeyAction.CharKey &&
                            displayLabel.length == 1
                        labelPaint.color = when {
                            isCenterVoicedPreview -> t.accentKeyBg
                            key.style == KeyStyle.SPECIAL && borderless && displayLabel != "変換" && !isSingleCharSpecial -> t.keyHintText
                            else -> textColor
                        }
                        val showCrossFlickHints = key.action is KeyAction.Flick12Key && settings.show12KeyFlickHints
                        labelPaint.textSize = when {
                            displayLabel.length >= 3 -> specialLabelSp * 0.92f
                            isSingleCharSpecial && key.rowHeight < 0.95f -> dp(18.5f) * settings.keyFontScale
                            key.style == KeyStyle.SPECIAL || key.style == KeyStyle.SPACEBAR -> specialLabelSp
                            showCrossFlickHints -> {
                                val fitScale = (rect.height() / dp(52f)).coerceIn(0.68f, 1.0f)
                                (baseLabelSp * 0.84f * fitScale).coerceAtMost(rect.height() * 0.36f)
                            }
                            else -> baseLabelSp
                        }
                        val maxLabelW = (rect.width() - dp(8f)).coerceAtLeast(dp(12f))
                        val drawText = if (displayLabel.length > 1 && labelPaint.measureText(displayLabel) > maxLabelW) {
                            TextUtils.ellipsize(displayLabel, labelPaint, maxLabelW, TextUtils.TruncateAt.END).toString()
                        } else {
                            displayLabel
                        }
                        val cx = rect.centerX()
                        val cy = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f
                        canvas.drawText(drawText, cx, cy, labelPaint)
                    }
                }
            }

            if (key.specialVisual == KeySpecialVisual.NONE && key.action is KeyAction.Flick12Key && settings.show12KeyFlickHints) {
                drawFlick12CrossHints(canvas, rect, key.action.groupIndex, t.keyHintText)
            } else {
                val sub = key.subLabel
                if (!sub.isNullOrEmpty() && key.action !is KeyAction.Flick12Key) {
                    subLabelPaint.color = t.keyHintText
                    subLabelPaint.textSize = subLabelSp
                    canvas.drawText(sub, rect.right - dp(7f), rect.top + dp(11f), subLabelPaint)
                }
            }

            // Sleek rounded edge bar inside the active flicked key edge (customizable color, thickness, length)
            if (pressingPtr != null &&
                pressingPtr.flickDirection != FlickDirection.CENTER &&
                !pressingPtr.isTrackpadActive &&
                !pressingPtr.isBackspaceSwipeActive &&
                (settings.flickIndicatorStyle == FlickIndicatorStyle.EDGE_BAR ||
                    settings.flickIndicatorStyle == FlickIndicatorStyle.EDGE_BAR_AND_POPUP)
            ) {
                val isFlickable = key.action is KeyAction.Flick12Key ||
                    (key.action is KeyAction.CharKey && key.action.upFlick != null && pressingPtr.flickDirection == FlickDirection.UP) ||
                    (key.action is KeyAction.SpaceKey && !grid.isComposing && pressingPtr.flickDirection == FlickDirection.UP)
                if (isFlickable) {
                    drawFlickEdgeBar(canvas, rect, pressingPtr.flickDirection, t)
                }
            }
        }

        if (anyTrackpadActive) {
            popupTextPaint.color = Color.WHITE
            popupTextPaint.textSize = dp(12.5f)
            val trackLabel = if (settings.spacebarTrackpadVertical) "トラックパッド移動 (上下左右)" else "カーソル移動 (左右)"
            val measuredW = popupTextPaint.measureText(trackLabel)
            val pillW = (measuredW + dp(32f)).coerceIn(dp(150f), (width - dp(16f)).coerceAtLeast(dp(150f)))
            val pillH = dp(32f)
            val left = (width - pillW) / 2f
            val top = dp(10f)
            popupFillPaint.color = Color.argb(195, 0, 0, 0)
            canvas.drawRoundRect(left, top, left + pillW, top + pillH, dp(16f), dp(16f), popupFillPaint)
            canvas.drawText(trackLabel, width / 2f, top + pillH / 2f + dp(4.5f), popupTextPaint)
        } else if (activeBackspaceBanner != null) {
            popupTextPaint.color = Color.WHITE
            popupTextPaint.textSize = dp(12.5f)
            val maxW = (width - dp(24f)).coerceAtLeast(dp(140f))
            val labelText = TextUtils.ellipsize(activeBackspaceBanner, popupTextPaint, maxW - dp(28f), TextUtils.TruncateAt.MIDDLE).toString()
            val measuredW = popupTextPaint.measureText(labelText)
            val pillW = (measuredW + dp(28f)).coerceIn(dp(136f), maxW)
            val pillH = dp(32f)
            val left = (width - pillW) / 2f
            val top = dp(10f)
            val isCancelled = activeBackspaceBanner.contains("キャンセル")
            popupFillPaint.color = if (isCancelled) Color.argb(195, 70, 74, 82) else Color.argb(215, 28, 32, 40)
            canvas.drawRoundRect(left, top, left + pillW, top + pillH, dp(16f), dp(16f), popupFillPaint)
            canvas.drawText(labelText, width / 2f, top + pillH / 2f + dp(4.5f), popupTextPaint)
        }

        // Restore panel rounded clip BEFORE drawing popups so top-row key popups project cleanly
        // above the finger into the candidate strip area instead of being crushed under the thumb.
        if (panelRadius > 0f) {
            canvas.restore()
        }

        // Pure GPU flick popup / char popup / hold-slide cross overlay (for the latest active pointer)
        if (latestPtr != null && !latestPtr.isTrackpadActive && !latestPtr.isBackspaceSwipeActive) {
            val showFlowerPopup = settings.flickIndicatorStyle == FlickIndicatorStyle.FLOWER_POPUP ||
                settings.flickIndicatorStyle == FlickIndicatorStyle.EDGE_BAR_AND_POPUP
            val pressedAction = latestPtr.key.action
            if (pressedAction is KeyAction.Flick12Key && latestPtr.holdSlideActive) {
                val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(pressedAction.groupIndex)
                val baseChar = group?.charFor(latestPtr.flickDirection).orEmpty()
                if (baseChar.isNotEmpty()) {
                    drawHoldSlideOverlay(
                        canvas = canvas,
                        baseChar = baseChar,
                        anchor = latestPtr.keyRect,
                        activeModifier = latestPtr.voicingModifier,
                        t = t
                    )
                }
            } else if (pressedAction is KeyAction.Flick12Key && showFlowerPopup) {
                drawFlickPopup(
                    canvas = canvas,
                    groupIndex = pressedAction.groupIndex,
                    anchor = latestPtr.keyRect,
                    activeFlickDir = latestPtr.flickDirection,
                    voicingModifier = latestPtr.voicingModifier,
                    unifiedAiPreview = settings.experimentalUnifiedModifierAiJudgeEnabled && !latestPtr.holdSlideActive,
                    t = t
                )
            } else if (pressedAction is KeyAction.Flick12Key && latestPtr.voicingModifier != KanaVoicingModifier.NONE) {
                val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(pressedAction.groupIndex)
                val baseChar = group?.charFor(latestPtr.flickDirection).orEmpty()
                val filter = settings.experimentalKanaModifierFilter()
                val voicedChar = if (settings.experimentalUnifiedModifierAiJudgeEnabled && !latestPtr.holdSlideActive) {
                    FlickAndRomajiTables.unifiedPreviewLabel(baseChar, filter)
                } else {
                    FlickAndRomajiTables.applyVoicing(baseChar, latestPtr.voicingModifier, filter)
                }
                if (voicedChar.isNotEmpty()) {
                    drawVoicingPreviewPill(canvas, voicedChar, latestPtr.keyRect, t)
                }
            } else if (pressedAction is KeyAction.CharKey && settings.showCharKeyPopup) {
                drawCharPopup(canvas, pressedAction, latestPtr.keyRect, latestPtr.flickDirection, t)
            }
        }
    }

    private fun drawFlickEdgeBar(canvas: Canvas, rect: RectF, dir: FlickDirection, t: ResolvedTheme) {
        val barColor = if (settings.flickIndicatorColorArgb != 0L) {
            settings.flickIndicatorColorArgb.toInt()
        } else {
            t.accentKeyBg
        }
        flickBarPaint.color = barColor
        val thickness = dp(settings.flickIndicatorThicknessDp.coerceIn(2f, 10f))
        val ratio = settings.flickIndicatorLengthRatio.coerceIn(0.25f, 0.88f)
        val edgeInset = dp(5f)
        val radius = thickness / 2f

        when (dir) {
            FlickDirection.RIGHT -> {
                val len = rect.height() * ratio
                val right = rect.right - edgeInset
                val left = right - thickness
                val top = rect.centerY() - len / 2f
                flickBarRectF.set(left, top, right, top + len)
            }
            FlickDirection.LEFT -> {
                val len = rect.height() * ratio
                val left = rect.left + edgeInset
                val right = left + thickness
                val top = rect.centerY() - len / 2f
                flickBarRectF.set(left, top, right, top + len)
            }
            FlickDirection.UP -> {
                val len = rect.width() * ratio
                val top = rect.top + edgeInset
                val bottom = top + thickness
                val left = rect.centerX() - len / 2f
                flickBarRectF.set(left, top, left + len, bottom)
            }
            FlickDirection.DOWN -> {
                val len = rect.width() * ratio
                val bottom = rect.bottom - edgeInset
                val top = bottom - thickness
                val left = rect.centerX() - len / 2f
                flickBarRectF.set(left, top, left + len, bottom)
            }
            FlickDirection.CENTER -> return
        }
        canvas.drawRoundRect(flickBarRectF, radius, radius, flickBarPaint)
    }

    private fun drawCenteredIcon(canvas: Canvas, resId: Int, rect: RectF, tintColor: Int, desiredSizePx: Float) {
        val drawable = getCachedIcon(resId) ?: return
        val iconSize = desiredSizePx
            .coerceAtMost(minOf(rect.width(), rect.height()) * 0.56f)
            .roundToInt()
        val cx = rect.centerX().roundToInt()
        val cy = rect.centerY().roundToInt()
        val half = iconSize / 2
        drawable.setTint(tintColor)
        drawable.setBounds(cx - half, cy - half, cx + half, cy + half)
        drawable.draw(canvas)
    }

    private fun drawLanguagePill(canvas: Canvas, rect: RectF, isJaActive: Boolean, baseColor: Int) {
        val activeColor = baseColor
        val mutedColor = ThemeResolver.applyAlpha(baseColor, 0.52f)
        val size = dp(16f) * settings.keyFontScale
        labelPaint.textSize = size
        val baseline = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f
        val offset = dp(8.5f) * settings.keyFontScale

        labelPaint.color = if (isJaActive) activeColor else mutedColor
        canvas.drawText("あ", rect.centerX() - offset, baseline, labelPaint)

        labelPaint.color = if (isJaActive) mutedColor else activeColor
        canvas.drawText("a", rect.centerX() + offset, baseline, labelPaint)
    }

    private fun drawKanaModifierKey(canvas: Canvas, rect: RectF, primaryColor: Int, hintColor: Int) {
        val fitScale = (rect.height() / dp(46f)).coerceIn(0.74f, 1.0f)
        labelPaint.color = primaryColor
        labelPaint.textSize = dp(18.5f) * settings.keyFontScale * fitScale
        val topY = rect.centerY() - dp(1f) * fitScale
        canvas.drawText("゛゜", rect.centerX(), topY, labelPaint)

        subLabelPaint.color = hintColor
        subLabelPaint.textSize = dp(9.5f) * settings.keyFontScale * fitScale
        val botY = (rect.centerY() + dp(13.5f) * fitScale).coerceAtMost(rect.bottom - dp(3f))
        canvas.drawText("大⇔小", rect.centerX(), botY, subLabelPaint)
    }

    /**
     * Draws 12-key directional flick hints around the center character in their actual flick
     * directions (left = い, up = う, right = え, down = お), skipping empty directions (e.g. わ down).
     */
    private fun drawFlick12CrossHints(canvas: Canvas, rect: RectF, groupIndex: Int, hintColor: Int) {
        val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(groupIndex) ?: return
        val cx = rect.centerX()
        val cy = rect.centerY()
        val fitScale = (rect.height() / dp(52f)).coerceIn(0.68f, 1.0f)
        val hintSize = (dp(9.5f) * settings.keyFontScale * fitScale).coerceAtMost(rect.height() * 0.21f)
        subLabelPaint.color = ThemeResolver.applyAlpha(hintColor, 0.82f)
        subLabelPaint.textSize = hintSize
        val subShift = -(subLabelPaint.descent() + subLabelPaint.ascent()) / 2f
        val spreadX = (rect.width() * 0.34f).coerceIn(dp(14f) * fitScale, dp(26f) * settings.keyFontScale)
        val spreadY = (rect.height() * 0.33f).coerceAtMost((rect.height() / 2f - hintSize * 0.58f).coerceAtLeast(dp(8f)))

        if (group.up.isNotEmpty()) {
            canvas.drawText(group.up, cx, cy - spreadY + subShift, subLabelPaint)
        }
        if (group.down.isNotEmpty()) {
            canvas.drawText(group.down, cx, cy + spreadY + subShift, subLabelPaint)
        }
        if (group.left.isNotEmpty()) {
            canvas.drawText(group.left, cx - spreadX, cy + subShift, subLabelPaint)
        }
        if (group.right.isNotEmpty()) {
            canvas.drawText(group.right, cx + spreadX, cy + subShift, subLabelPaint)
        }
    }

    private fun drawPunctuationCross(canvas: Canvas, rect: RectF, primaryColor: Int, hintColor: Int) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val fitScale = (rect.height() / dp(46f)).coerceIn(0.76f, 1.0f)
        val spreadX = (dp(15.5f) * settings.keyFontScale * fitScale).coerceAtMost(rect.width() * 0.32f)
        val spreadY = (dp(12f) * settings.keyFontScale * fitScale).coerceAtMost(rect.height() * 0.30f)

        labelPaint.color = primaryColor
        labelPaint.textSize = dp(16.5f) * settings.keyFontScale * fitScale
        val centerBase = cy - (labelPaint.descent() + labelPaint.ascent()) / 2f
        canvas.drawText("、", cx, centerBase, labelPaint)

        subLabelPaint.color = hintColor
        subLabelPaint.textSize = dp(11.5f) * settings.keyFontScale * fitScale
        val subShift = -(subLabelPaint.descent() + subLabelPaint.ascent()) / 2f
        canvas.drawText("?", cx, cy - spreadY + subShift, subLabelPaint)
        canvas.drawText("。", cx - spreadX, cy + subShift, subLabelPaint)
        canvas.drawText("!", cx + spreadX, cy + subShift, subLabelPaint)
        canvas.drawText("…", cx, cy + spreadY + subShift, subLabelPaint)
    }

    /**
     * Pure GPU-accelerated 5-way flick guide popup (zero setShadowLayer software stalls).
     */
    private fun drawFlickPopup(
        canvas: Canvas,
        groupIndex: Int,
        anchor: RectF,
        activeFlickDir: FlickDirection,
        voicingModifier: KanaVoicingModifier,
        unifiedAiPreview: Boolean = false,
        t: ResolvedTheme
    ) {
        val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(groupIndex) ?: return
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cell = dp(if (isLandscape) 34f else 40f)
        val minCx = cell * 1.6f
        val maxCx = width - cell * 1.6f
        val cx = if (maxCx >= minCx) anchor.centerX().coerceIn(minCx, maxCx) else width / 2f
        val minCy = (-this.top.toFloat() + dp(4f) + cell * 1.5f).coerceAtMost(cell * 1.6f)
        val maxCy = height - cell * 1.6f
        val cy = if (maxCy >= minCy) (anchor.centerY() - dp(10f)).coerceIn(minCy, maxCy) else height / 2f
        val radius = dp(10f)
        val shadowOffset = dp(2f)

        popupFillPaint.color = t.popupBg
        popupAccentPaint.color = t.accentKeyBg

        fun drawPetal(dir: FlickDirection, px: Float, py: Float) {
            val rawCh = group.charFor(dir)
            if (rawCh.isEmpty()) return
            val isSelected = dir == activeFlickDir
            val filter = settings.experimentalKanaModifierFilter()
            val ch = if (isSelected && voicingModifier != KanaVoicingModifier.NONE) {
                if (unifiedAiPreview) {
                    FlickAndRomajiTables.unifiedPreviewLabel(rawCh, filter)
                } else {
                    FlickAndRomajiTables.applyVoicing(rawCh, voicingModifier, filter)
                }
            } else {
                rawCh
            }
            val pad = dp(1.5f)
            popupRectF.set(px - cell / 2f + pad, py - cell / 2f + pad, px + cell / 2f - pad, py + cell / 2f - pad)
            popupShadowRectF.set(popupRectF.left, popupRectF.top + shadowOffset, popupRectF.right, popupRectF.bottom + shadowOffset)
            canvas.drawRoundRect(popupShadowRectF, radius, radius, popupShadowPaint)
            canvas.drawRoundRect(popupRectF, radius, radius, if (isSelected) popupAccentPaint else popupFillPaint)
            popupTextPaint.textSize = if (ch.length > 1) dp(13.5f) else dp(19f)
            popupTextPaint.color = if (isSelected) t.accentKeyText else t.popupText
            val textY = popupRectF.centerY() - (popupTextPaint.descent() + popupTextPaint.ascent()) / 2f
            canvas.drawText(ch, popupRectF.centerX(), textY, popupTextPaint)
        }

        drawPetal(FlickDirection.CENTER, cx, cy)
        drawPetal(FlickDirection.LEFT, cx - cell, cy)
        drawPetal(FlickDirection.UP, cx, cy - cell)
        drawPetal(FlickDirection.RIGHT, cx + cell, cy)
        drawPetal(FlickDirection.DOWN, cx, cy + cell)
    }

    private fun drawHoldSlideOverlay(
        canvas: Canvas,
        baseChar: String,
        anchor: RectF,
        activeModifier: KanaVoicingModifier,
        t: ResolvedTheme
    ) {
        val filter = settings.experimentalKanaModifierFilter()
        val dakutenChar = FlickAndRomajiTables.toDakuten(baseChar, filter)
        val handakutenChar = FlickAndRomajiTables.toHandakuten(baseChar)
        val smallChar = FlickAndRomajiTables.toSmallKana(baseChar, filter)

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cell = dp(if (isLandscape) 34f else 42f)
        val minCx = cell * 1.6f
        val maxCx = width - cell * 1.6f
        val cx = if (maxCx >= minCx) anchor.centerX().coerceIn(minCx, maxCx) else width / 2f
        val minCy = (-this.top.toFloat() + dp(4f) + cell * 1.5f).coerceAtMost(cell * 1.6f)
        val maxCy = height - cell * 1.1f
        val cy = if (maxCy >= minCy) (anchor.top - cell * 0.45f).coerceIn(minCy, maxCy) else height / 2f
        val radius = dp(10f)
        val shadowOffset = dp(2f)

        popupFillPaint.color = t.popupBg
        popupAccentPaint.color = t.accentKeyBg

        fun drawCell(mod: KanaVoicingModifier, ch: String, hint: String?, px: Float, py: Float) {
            val isSelected = activeModifier == mod
            val pad = dp(1.5f)
            popupRectF.set(px - cell / 2f + pad, py - cell / 2f + pad, px + cell / 2f - pad, py + cell / 2f - pad)
            popupShadowRectF.set(popupRectF.left, popupRectF.top + shadowOffset, popupRectF.right, popupRectF.bottom + shadowOffset)
            canvas.drawRoundRect(popupShadowRectF, radius, radius, popupShadowPaint)
            canvas.drawRoundRect(popupRectF, radius, radius, if (isSelected) popupAccentPaint else popupFillPaint)
            popupTextPaint.textSize = dp(19f)
            popupTextPaint.color = if (isSelected) t.accentKeyText else t.popupText
            val textY = popupRectF.centerY() - (popupTextPaint.descent() + popupTextPaint.ascent()) / 2f -
                if (hint != null) dp(2.5f) else 0f
            canvas.drawText(ch, popupRectF.centerX(), textY, popupTextPaint)
            if (hint != null) {
                subLabelPaint.textSize = dp(8.5f)
                subLabelPaint.color = if (isSelected) ThemeResolver.applyAlpha(t.accentKeyText, 0.85f) else t.keyHintText
                canvas.drawText(hint, popupRectF.centerX(), popupRectF.bottom - dp(3.5f), subLabelPaint)
            }
        }

        drawCell(KanaVoicingModifier.NONE, baseChar, null, cx, cy)
        if (dakutenChar != null) {
            drawCell(KanaVoicingModifier.DAKUTEN, dakutenChar, "→濁", cx + cell, cy)
        }
        if (handakutenChar != null) {
            drawCell(KanaVoicingModifier.HANDAKUTEN, handakutenChar, "↑半", cx, cy - cell)
        }
        if (smallChar != null) {
            drawCell(KanaVoicingModifier.SMALL_KANA, smallChar, "←小", cx - cell, cy)
        }
    }

    private fun drawVoicingPreviewPill(
        canvas: Canvas,
        voicedChar: String,
        anchor: RectF,
        t: ResolvedTheme
    ) {
        val isWide = voicedChar.length > 1
        val boxW = dp(if (isWide) 68f else 46f)
        val boxH = dp(46f)
        val minCx = boxW / 2f + dp(4f)
        val maxCx = width - boxW / 2f - dp(4f)
        val cx = if (maxCx >= minCx) anchor.centerX().coerceIn(minCx, maxCx) else width / 2f
        val minTop = (-this.top.toFloat() + dp(4f)).coerceAtMost(dp(4f))
        val top = (anchor.top - boxH - dp(8f)).coerceAtLeast(minTop)
        popupRectF.set(cx - boxW / 2f, top, cx + boxW / 2f, top + boxH)
        popupShadowRectF.set(popupRectF.left, popupRectF.top + dp(2f), popupRectF.right, popupRectF.bottom + dp(2f))
        val radius = dp(12f)
        canvas.drawRoundRect(popupShadowRectF, radius, radius, popupShadowPaint)
        popupAccentPaint.color = t.accentKeyBg
        canvas.drawRoundRect(popupRectF, radius, radius, popupAccentPaint)
        popupTextPaint.color = t.accentKeyText
        popupTextPaint.textSize = dp(if (isWide) 17.5f else 23f)
        val textY = popupRectF.centerY() - (popupTextPaint.descent() + popupTextPaint.ascent()) / 2f
        canvas.drawText(voicedChar, popupRectF.centerX(), textY, popupTextPaint)
    }

    private fun drawCharPopup(
        canvas: Canvas,
        action: KeyAction.CharKey,
        anchor: RectF,
        activeFlickDir: FlickDirection,
        t: ResolvedTheme
    ) {
        val isUpFlickActive = activeFlickDir == FlickDirection.UP && action.upFlick != null
        val preview = when {
            isUpFlickActive -> action.upFlick!!
            isEffectiveShiftActive() -> action.shifted
            else -> action.primary
        }
        val boxW = (anchor.width() * 1.35f).coerceAtLeast(dp(42f))
        val boxH = dp(48f)
        val minCx = boxW / 2f + dp(4f)
        val maxCx = width - boxW / 2f - dp(4f)
        val cx = if (maxCx >= minCx) anchor.centerX().coerceIn(minCx, maxCx) else width / 2f
        val minTop = (-this.top.toFloat() + dp(4f)).coerceAtMost(dp(4f))
        val top = (anchor.top - boxH - dp(6f)).coerceAtLeast(minTop)
        popupRectF.set(cx - boxW / 2f, top, cx + boxW / 2f, top + boxH)
        popupShadowRectF.set(popupRectF.left, popupRectF.top + dp(2f), popupRectF.right, popupRectF.bottom + dp(2f))
        canvas.drawRoundRect(popupShadowRectF, dp(10f), dp(10f), popupShadowPaint)

        popupFillPaint.color = if (isUpFlickActive) t.accentKeyBg else t.popupBg
        canvas.drawRoundRect(popupRectF, dp(10f), dp(10f), popupFillPaint)
        popupTextPaint.color = if (isUpFlickActive) t.accentKeyText else t.popupText
        popupTextPaint.textSize = dp(22f)
        val textY = popupRectF.centerY() - (popupTextPaint.descent() + popupTextPaint.ascent()) / 2f
        canvas.drawText(preview, popupRectF.centerX(), textY, popupTextPaint)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionMasked = event.actionMasked
        val pointerIndex = event.actionIndex
        val pointerId = event.getPointerId(pointerIndex)

        when (actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Ignore stray secondary touches while a continuous trackpad or BS swipe-delete is active
                if (activePointers.values.any { it.isTrackpadActive || it.isBackspaceSwipeActive }) {
                    return true
                }
                // Update any already-down pointers first so their flick vectors stay fresh
                if (actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                    updateAllTrackedPointers(event, excludePointerId = pointerId)
                }

                val x = event.getX(pointerIndex)
                val y = event.getY(pointerIndex)
                val hit = findKeyAt(x, y) ?: return true

                val ptr = ActivePointer(
                    pointerId = pointerId,
                    key = hit.first,
                    keyRect = hit.second,
                    downX = x,
                    downY = y,
                    downTimeMs = event.eventTime,
                    lastX = x,
                    lastY = y
                )
                ptr.recentSamples.add(TouchSample(x, y, event.eventTime))
                activePointers[pointerId] = ptr

                listener?.onHapticFeedback(false)
                scheduleLongPressIfApplicable(ptr)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                updateAllTrackedPointers(event, excludePointerId = MotionEvent.INVALID_POINTER_ID, isLiftUp = false)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                // CRITICAL: Evaluate final ACTION_UP coordinates for ALL active pointers before committing!
                // Fast flicks often deliver their decisive displacement in the ACTION_UP event itself,
                // while lift-off drift filtering protects against final-20ms capacitive thumb roll-off.
                updateAllTrackedPointers(event, excludePointerId = MotionEvent.INVALID_POINTER_ID, isLiftUp = true, liftingPointerId = pointerId)

                if (pointerId in activePointers) {
                    finishPointerInDownOrder(pointerId)
                }
                if (actionMasked == MotionEvent.ACTION_UP) {
                    performClick()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                val hadTrackpad = activePointers.values.any { it.isTrackpadActive }
                val hadBsPreview = activePointers.values.any { it.isBackspacePreviewDelete }
                cancelTimers()
                activePointers.clear()
                if (hadTrackpad) {
                    listener?.onTrackpadSessionStateChanged(false)
                }
                if (hadBsPreview) {
                    listener?.onBackspaceSwipePreviewCancel()
                }
                invalidate()
                return true
            }
        }
        return true
    }

    private fun updateAllTrackedPointers(
        event: MotionEvent,
        excludePointerId: Int,
        isLiftUp: Boolean = false,
        liftingPointerId: Int = MotionEvent.INVALID_POINTER_ID
    ) {
        val count = event.pointerCount
        for (i in 0 until count) {
            val pid = event.getPointerId(i)
            if (pid == excludePointerId) continue
            val ptr = activePointers[pid] ?: continue
            val rawX = event.getX(i)
            val rawY = event.getY(i)
            val skipLiftoffFilter = ptr.holdSlideActive || ptr.postFlickTracker.isLocked || ptr.voicingModifier != KanaVoicingModifier.NONE
            val (evalX, evalY) = if (isLiftUp &&
                pid == liftingPointerId &&
                settings.liftoffDriftFilterEnabled &&
                ptr.key.action is KeyAction.Flick12Key &&
                !skipLiftoffFilter
            ) {
                TouchFlickPhysics.filterLiftoffPoint(
                    downX = ptr.downX,
                    downY = ptr.downY,
                    downTimeMs = ptr.downTimeMs,
                    upX = rawX,
                    upY = rawY,
                    upTimeMs = event.eventTime,
                    recentSamples = ptr.recentSamples,
                    baseThresholdDp = settings.flickSensitivityDp,
                    density = density
                )
            } else {
                rawX to rawY
            }
            if (!isLiftUp) {
                if (ptr.recentSamples.size >= 8) {
                    ptr.recentSamples.removeAt(0)
                }
                ptr.recentSamples.add(TouchSample(rawX, rawY, event.eventTime))
            }
            ptr.effectiveEndX = evalX
            ptr.effectiveEndY = evalY
            handlePointerMove(ptr, evalX, evalY, event.eventTime)
            ptr.lastX = evalX
            ptr.lastY = evalY
        }
    }

    private fun handlePointerMove(ptr: ActivePointer, x: Float, y: Float, eventTimeMs: Long) {
        val action = ptr.key.action
        val totalDx = x - ptr.downX
        val totalDy = y - ptr.downY
        val deltaX = x - ptr.lastX
        val deltaY = y - ptr.lastY
        val elapsedMs = (eventTimeMs - ptr.downTimeMs).coerceAtLeast(1L)

        when (action) {
            is KeyAction.Flick12Key -> {
                val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(action.groupIndex)
                val keyCal = calibrationProfileProvider?.invoke()?.twelveKey?.get(action.groupIndex)
                val angleComp = TouchFlickPhysics.effectiveFlickAngleDeg(
                    calibration = keyCal,
                    autoAngleEnabled = settings.autoFlickAngleCalibrationEnabled
                )
                val filter = settings.experimentalKanaModifierFilter()
                val lpMode = settings.effectiveLongPressDakutenMode()
                if (ptr.holdSlideActive) {
                    val baseChar = group?.charFor(ptr.flickDirection).orEmpty()
                    val nextMod = FlickDakutenGesturePhysics.evaluateHoldSlideModifier(
                        dxPx = x - ptr.holdSlideAnchorX,
                        dyPx = y - ptr.holdSlideAnchorY,
                        current = ptr.voicingModifier,
                        baseChar = baseChar,
                        filter = filter,
                        density = density,
                        enterDistanceDp = settings.experimentalHoldSlideDistanceDp
                    )
                    if (nextMod != ptr.voicingModifier) {
                        ptr.voicingModifier = nextMod
                        listener?.onHapticFeedback(nextMod == KanaVoicingModifier.HANDAKUTEN)
                        invalidate()
                    }
                    return
                }
                val postFlickMode = settings.experimentalPostFlickDakutenMode
                if (postFlickMode != PostFlickDakutenMode.OFF && ptr.postFlickTracker.isLocked) {
                    val (rotDx, rotDy) = TouchFlickPhysics.unrotateFlickVector(totalDx, totalDy, angleComp)
                    val res = ptr.postFlickTracker.update(
                        mode = postFlickMode,
                        rotDxPx = rotDx,
                        rotDyPx = rotDy,
                        density = density,
                        baseThresholdDp = settings.flickSensitivityDp,
                        tuning = settings.experimentalDakutenTuning()
                    )
                    if (res.unlockedToCenter) {
                        ptr.flickDirection = FlickDirection.CENTER
                        ptr.voicingModifier = KanaVoicingModifier.NONE
                        ptr.longPressSettleX = x
                        ptr.longPressSettleY = y
                        scheduleDakutenLongPressIfApplicable(ptr)
                        listener?.onHapticFeedback(false)
                        invalidate()
                    } else if (res.voicingChanged) {
                        val effectiveVoicing = if (settings.experimentalUnifiedModifierAiJudgeEnabled &&
                            res.voicing != KanaVoicingModifier.NONE
                        ) {
                            KanaVoicingModifier.DAKUTEN
                        } else {
                            res.voicing
                        }
                        val baseChar = group?.charFor(ptr.flickDirection).orEmpty()
                        val prevDisplayed = if (settings.experimentalUnifiedModifierAiJudgeEnabled) {
                            if (ptr.voicingModifier == KanaVoicingModifier.NONE) baseChar else FlickAndRomajiTables.unifiedPreviewLabel(baseChar, filter)
                        } else {
                            FlickAndRomajiTables.applyVoicing(baseChar, ptr.voicingModifier, filter)
                        }
                        val nextDisplayed = if (settings.experimentalUnifiedModifierAiJudgeEnabled) {
                            if (effectiveVoicing == KanaVoicingModifier.NONE) baseChar else FlickAndRomajiTables.unifiedPreviewLabel(baseChar, filter)
                        } else {
                            FlickAndRomajiTables.applyVoicing(baseChar, effectiveVoicing, filter)
                        }
                        ptr.voicingModifier = effectiveVoicing
                        if (effectiveVoicing != KanaVoicingModifier.NONE) {
                            if (dakutenLongPressPointerId == ptr.pointerId) {
                                cancelDakutenLongPressTimer()
                            }
                        } else {
                            ptr.longPressSettleX = x
                            ptr.longPressSettleY = y
                            scheduleDakutenLongPressIfApplicable(ptr)
                        }
                        if (nextDisplayed != prevDisplayed) {
                            val isActualStage2 = !settings.experimentalUnifiedModifierAiJudgeEnabled &&
                                effectiveVoicing == KanaVoicingModifier.HANDAKUTEN &&
                                FlickAndRomajiTables.hasSecondaryKanaModifier(baseChar, filter)
                            listener?.onHapticFeedback(isActualStage2)
                            invalidate()
                        }
                    } else if (settings.isLongPressModifierAllowedForDirection(ptr.flickDirection) && ptr.voicingModifier == KanaVoicingModifier.NONE) {
                        val driftPx = hypot((x - ptr.longPressSettleX).toDouble(), (y - ptr.longPressSettleY).toDouble()).toFloat()
                        if (driftPx > dp(FlickDakutenGesturePhysics.LONG_PRESS_STILL_TOLERANCE_DP)) {
                            ptr.longPressSettleX = x
                            ptr.longPressSettleY = y
                            scheduleDakutenLongPressIfApplicable(ptr)
                        }
                    }
                } else {
                    val newDir = TouchFlickPhysics.evaluateFlickDirection(
                        dxPx = totalDx,
                        dyPx = totalDy,
                        elapsedMs = elapsedMs,
                        currentDirection = ptr.flickDirection,
                        baseThresholdDp = settings.flickSensitivityDp,
                        density = density,
                        groupIndex = action.groupIndex,
                        angleCompensationDeg = angleComp
                    )
                    if (newDir != ptr.flickDirection) {
                        ptr.flickDirection = newDir
                        ptr.voicingModifier = KanaVoicingModifier.NONE
                        ptr.longPressSettleX = x
                        ptr.longPressSettleY = y
                        val targetChar = group?.charFor(newDir).orEmpty()
                        if (newDir != FlickDirection.CENTER &&
                            postFlickMode != PostFlickDakutenMode.OFF &&
                            FlickAndRomajiTables.hasPrimaryKanaModifier(targetChar, filter)
                        ) {
                            val (rotDx, rotDy) = TouchFlickPhysics.unrotateFlickVector(totalDx, totalDy, angleComp)
                            ptr.postFlickTracker.lock(newDir, rotDx, rotDy)
                        } else {
                            ptr.postFlickTracker.reset()
                        }
                        scheduleDakutenLongPressIfApplicable(ptr)
                        listener?.onHapticFeedback(false)
                        invalidate()
                    } else if (settings.isLongPressModifierAllowedForDirection(ptr.flickDirection) && ptr.voicingModifier == KanaVoicingModifier.NONE) {
                        val driftPx = hypot((x - ptr.longPressSettleX).toDouble(), (y - ptr.longPressSettleY).toDouble()).toFloat()
                        if (driftPx > dp(FlickDakutenGesturePhysics.LONG_PRESS_STILL_TOLERANCE_DP)) {
                            ptr.longPressSettleX = x
                            ptr.longPressSettleY = y
                            scheduleDakutenLongPressIfApplicable(ptr)
                        }
                    }
                }
            }

            is KeyAction.CharKey -> {
                if (abs(totalDx) > dp(12f) || abs(totalDy) > dp(12f)) {
                    if (longPressPointerId == ptr.pointerId) cancelTimers()
                }
                // Velocity-adaptive up-flick for top-row digits (1..0)
                val upFlickDir = if (action.upFlick != null) {
                    TouchFlickPhysics.evaluateFlickDirection(
                        dxPx = totalDx,
                        dyPx = totalDy,
                        elapsedMs = elapsedMs,
                        currentDirection = ptr.flickDirection,
                        baseThresholdDp = settings.flickSensitivityDp,
                        density = density
                    )
                } else {
                    FlickDirection.CENTER
                }

                if (action.upFlick != null && upFlickDir == FlickDirection.UP) {
                    if (ptr.flickDirection != FlickDirection.UP) {
                        ptr.flickDirection = FlickDirection.UP
                        listener?.onHapticFeedback(false)
                        invalidate()
                    }
                } else {
                    if (ptr.flickDirection != FlickDirection.CENTER) {
                        ptr.flickDirection = FlickDirection.CENTER
                        invalidate()
                    }
                    // Lock the touched key during fast typing (< 140ms) so tiny lift-off thumb drift
                    // NEVER hijacks a neighboring key; only allow deliberate hold-and-slide correction.
                    val isAttemptingUpFlick = action.upFlick != null && totalDy < -dp(10f) && abs(totalDy) > abs(totalDx)
                    if (!isAttemptingUpFlick && elapsedMs >= TouchFlickPhysics.QWERTY_SLIDE_MIN_HOLD_MS) {
                        val currentRect = ptr.keyRect
                        if (!currentRect.contains(x, y)) {
                            val hovered = findExactKeyAt(x, y)
                            if (hovered != null && hovered.first.action is KeyAction.CharKey && hovered.first != ptr.key) {
                                // Require landing inside the inner horizontal/vertical core of the neighbor key
                                val hr = hovered.second
                                val coreInsetX = hr.width() * 0.16f
                                val coreInsetY = hr.height() * 0.14f
                                if (x in (hr.left + coreInsetX)..(hr.right - coreInsetX) &&
                                    y in (hr.top + coreInsetY)..(hr.bottom - coreInsetY)
                                ) {
                                    ptr.key = hovered.first
                                    ptr.keyRect = hr
                                    ptr.downX = x
                                    ptr.downY = y
                                    invalidate()
                                }
                            }
                        }
                    }
                }
            }

            is KeyAction.SpaceKey -> {
                val upFlickDir = TouchFlickPhysics.evaluateFlickDirection(
                    dxPx = totalDx,
                    dyPx = totalDy,
                    elapsedMs = elapsedMs,
                    currentDirection = ptr.flickDirection,
                    baseThresholdDp = settings.flickSensitivityDp,
                    density = density
                )
                val activateDist = dp(18f)
                // Quick upward flick (< 180ms) inserts full-width space "　" when idle (suppressed while
                // composing on the "変換" key); holding/dragging transitions into 2D cursor trackpad.
                val canUpFlickFullWidthSpace = !grid.isComposing &&
                    !ptr.isTrackpadActive &&
                    (!settings.spacebarTrackpadVertical || elapsedMs < 180L)
                if (canUpFlickFullWidthSpace && upFlickDir == FlickDirection.UP) {
                    if (ptr.flickDirection != FlickDirection.UP) {
                        ptr.flickDirection = FlickDirection.UP
                        if (longPressPointerId == ptr.pointerId) cancelTimers()
                        listener?.onHapticFeedback(false)
                        invalidate()
                    }
                    return
                } else if (ptr.flickDirection == FlickDirection.UP && (!canUpFlickFullWidthSpace || upFlickDir != FlickDirection.UP)) {
                    ptr.flickDirection = FlickDirection.CENTER
                    invalidate()
                }

                if (!settings.spacebarTrackpadHorizontal && !settings.spacebarTrackpadVertical) return
                val shouldActivateTrackpad = if (!ptr.isTrackpadActive) {
                    if (settings.spacebarTrackpadHorizontal && !settings.spacebarTrackpadVertical) {
                        ptr.flickDirection != FlickDirection.UP && abs(totalDx) >= activateDist && abs(totalDx) >= abs(totalDy) * 1.15f
                    } else if (!settings.spacebarTrackpadHorizontal && settings.spacebarTrackpadVertical) {
                        totalDy >= activateDist || (totalDy <= -activateDist && elapsedMs >= 180L)
                    } else {
                        abs(totalDx) >= activateDist ||
                            totalDy >= activateDist ||
                            (totalDy <= -activateDist && elapsedMs >= 180L)
                    }
                } else {
                    false
                }
                if (shouldActivateTrackpad) {
                    ptr.isTrackpadActive = true
                    ptr.flickDirection = FlickDirection.CENTER
                    if (longPressPointerId == ptr.pointerId) cancelTimers()
                    listener?.onTrackpadSessionStateChanged(true)
                    invalidate()
                }
                if (ptr.isTrackpadActive) {
                    val stepPx = dp(settings.trackpadSensitivityDp.coerceAtLeast(8f))
                    var moveX = 0
                    var moveY = 0
                    if (settings.spacebarTrackpadHorizontal) {
                        ptr.trackpadAccumX += deltaX
                        while (ptr.trackpadAccumX >= stepPx) {
                            moveX++
                            ptr.trackpadAccumX -= stepPx
                        }
                        while (ptr.trackpadAccumX <= -stepPx) {
                            moveX--
                            ptr.trackpadAccumX += stepPx
                        }
                    }
                    if (settings.spacebarTrackpadVertical) {
                        ptr.trackpadAccumY += deltaY
                        val stepY = stepPx * 1.45f
                        while (ptr.trackpadAccumY >= stepY) {
                            moveY++
                            ptr.trackpadAccumY -= stepY
                        }
                        while (ptr.trackpadAccumY <= -stepY) {
                            moveY--
                            ptr.trackpadAccumY += stepY
                        }
                    }
                    if (moveX != 0 || moveY != 0) {
                        listener?.onTrackpadMove(moveX, moveY)
                        listener?.onHapticFeedback(false)
                    }
                }
            }

            is KeyAction.BackspaceKey -> {
                val trigger = dp(20f)
                val cancelReturnZone = -dp(12f)
                if (totalDx < ptr.backspaceSwipeMinDx) {
                    ptr.backspaceSwipeMinDx = totalDx
                }
                if (settings.backspaceSwipeDeleteWord && !ptr.backspaceSwipeRestoredInGesture) {
                    if (!ptr.isBackspaceSwipeActive && totalDx < -trigger) {
                        ptr.isBackspaceSwipeActive = true
                        ptr.isBackspacePreviewDelete = true
                        if (longPressPointerId == ptr.pointerId) cancelTimers()
                        ptr.backspaceSwipeAccumX = 0f
                        ptr.backspaceSwipeBanner = listener?.onBackspaceSwipePreviewStart()
                        val (changed, banner) = listener?.onBackspaceSwipePreviewStep(1) ?: (false to null)
                        ptr.backspaceSwipeBanner = banner ?: ptr.backspaceSwipeBanner
                        if (changed) {
                            listener?.onHapticFeedback(true)
                        }
                        invalidate()
                    } else if (ptr.isBackspacePreviewDelete) {
                        if (totalDx >= cancelReturnZone) {
                            // Returning finger onto Backspace key immediately snaps selection back to 0 (cancel)
                            ptr.backspaceSwipeAccumX = 0f
                            val (changed, banner) = listener?.onBackspaceSwipePreviewClear() ?: (false to null)
                            ptr.backspaceSwipeBanner = banner
                            if (changed) {
                                listener?.onHapticFeedback(false)
                            }
                            invalidate()
                        } else {
                            ptr.backspaceSwipeAccumX += deltaX
                            val stepPx = dp(24f)
                            var stepDelta = 0
                            while (ptr.backspaceSwipeAccumX <= -stepPx) {
                                stepDelta++
                                ptr.backspaceSwipeAccumX += stepPx
                            }
                            while (ptr.backspaceSwipeAccumX >= stepPx) {
                                stepDelta--
                                ptr.backspaceSwipeAccumX -= stepPx
                            }
                            if (stepDelta != 0) {
                                val (changed, banner) = listener?.onBackspaceSwipePreviewStep(stepDelta) ?: (false to null)
                                ptr.backspaceSwipeBanner = banner
                                if (changed) {
                                    listener?.onHapticFeedback(false)
                                }
                                invalidate()
                            }
                        }
                    }
                }
                // Direct right swipe on Backspace restores the previously committed swipe-deleted text
                val directRight = !ptr.isBackspaceSwipeActive && totalDx >= dp(16f)
                if (settings.backspaceRightSwipeRestore && directRight && !ptr.backspaceSwipeRestoredInGesture) {
                    ptr.isBackspaceSwipeActive = true
                    ptr.backspaceSwipeRestoredInGesture = true
                    if (longPressPointerId == ptr.pointerId) cancelTimers()
                    listener?.onBackspaceSwipeRestore()
                    listener?.onHapticFeedback(true)
                }
            }

            is KeyAction.CursorMoveKey -> {
                if (hypot(totalDx.toDouble(), totalDy.toDouble()) > dp(32f)) {
                    if (longPressPointerId == ptr.pointerId) cancelTimers()
                }
            }

            else -> {
                if (hypot(totalDx.toDouble(), totalDy.toDouble()) > dp(24f)) {
                    if (longPressPointerId == ptr.pointerId) cancelTimers()
                }
            }
        }
    }

    /**
     * Commits [liftingPointerId], first flushing any earlier character/flick pointers in strict
     * touch-down order so two-thumb roll typing NEVER reverses character order (e.g. き+や -> きや),
     * while keeping held Shift chords intact.
     */
    private fun finishPointerInDownOrder(liftingPointerId: Int) {
        val toFlushEarlier = mutableListOf<Int>()
        for ((pid, ptr) in activePointers) {
            if (pid == liftingPointerId) break
            if (ptr.key.action is KeyAction.Flick12Key || ptr.key.action is KeyAction.CharKey) {
                toFlushEarlier += pid
            }
        }
        for (pid in toFlushEarlier) {
            finishSinglePointer(pid, canceled = false)
        }
        finishSinglePointer(liftingPointerId, canceled = false)
        invalidate()
    }

    private fun finishSinglePointer(pointerId: Int, canceled: Boolean) {
        val ptr = activePointers.remove(pointerId) ?: return
        if (longPressPointerId == pointerId) {
            cancelTimers()
        }
        if (dakutenLongPressPointerId == pointerId) {
            cancelDakutenLongPressTimer()
        }
        if (ptr.isTrackpadActive) {
            listener?.onTrackpadSessionStateChanged(false)
        }
        if (ptr.isBackspacePreviewDelete) {
            if (canceled) {
                listener?.onBackspaceSwipePreviewCancel()
            } else {
                val deleted = listener?.onBackspaceSwipePreviewCommit() ?: false
                if (deleted) {
                    listener?.onHapticFeedback(false)
                }
            }
        }
        if (!canceled && !ptr.isTrackpadActive && !ptr.isBackspaceSwipeActive && !ptr.longPressTriggered && !ptr.repeatFired) {
            dispatchKeyAction(ptr, ptr.key.action, ptr.flickDirection)
        }
    }

    private fun isEffectiveShiftActive(): Boolean {
        return shiftActive || activePointers.values.any { it.key.action is KeyAction.ShiftKey }
    }

    private fun consumeHeldShiftChords() {
        for (ptr in activePointers.values) {
            if (ptr.key.action is KeyAction.ShiftKey) {
                ptr.repeatFired = true
            }
        }
    }

    private fun build12KeyTouchMeta(ptr: ActivePointer, groupIndex: Int, dir: FlickDirection): Flick12TouchMeta {
        val profile = calibrationProfileProvider?.invoke()
        val keyCal = profile?.twelveKey?.get(groupIndex)
        val angleComp = TouchFlickPhysics.effectiveFlickAngleDeg(keyCal, settings.autoFlickAngleCalibrationEnabled)
        val (biasXdp, biasYdp) = TouchFlickPhysics.effective12KeyBiasDp(keyCal, settings.autoHitboxCalibrationEnabled)
        val dxPx = ptr.effectiveEndX - ptr.downX
        val dyPx = ptr.effectiveEndY - ptr.downY
        val usedVoicingGesture = ptr.holdSlideActive || ptr.postFlickTracker.isLocked || ptr.voicingModifier != KanaVoicingModifier.NONE
        val probableKeys = if (!usedVoicingGesture && settings.spatialTypoCorrectionEnabled && grid.mode == KeyboardInputMode.JA_12KEY) {
            val neighbors = ArrayList<Pair<Int, SpatialKeyCandidate>>(11)
            for ((k, r) in keyRects) {
                val act = k.action as? KeyAction.Flick12Key ?: continue
                if (act.groupIndex == groupIndex) continue
                neighbors += (act.groupIndex to SpatialKeyCandidate(act.groupIndex, r.left, r.top, r.right, r.bottom))
            }
            TouchFlickPhysics.compute12KeyProbableKeys(
                groupIndex = groupIndex,
                primaryDirection = dir,
                dxPx = dxPx,
                dyPx = dyPx,
                baseThresholdDp = settings.flickSensitivityDp,
                density = density,
                angleCompensationDeg = angleComp,
                touchAdjX = ptr.downX - dp(biasXdp),
                touchAdjY = ptr.downY - dp(biasYdp),
                keyWidthPx = ptr.keyRect.width(),
                keyHeightPx = ptr.keyRect.height(),
                neighborGroups = neighbors
            )
        } else {
            emptyList()
        }
        val safeDensity = density.coerceAtLeast(1f)
        val rawDxDp = (ptr.downX - ptr.keyRect.centerX()) / safeDensity
        val rawDyDp = (ptr.downY - ptr.keyRect.centerY()) / safeDensity
        val flickErr = if (usedVoicingGesture) {
            null
        } else {
            TouchFlickPhysics.computeFlickAngleErrorDeg(dxPx, dyPx, dir, safeDensity)
        }
        val baseChar = FlickAndRomajiTables.twelveKeyGroups.getOrNull(groupIndex)?.charFor(dir).orEmpty()
        val isUnifiedAmbiguous = settings.experimentalUnifiedModifierAiJudgeEnabled &&
            !ptr.holdSlideActive &&
            ptr.voicingModifier != KanaVoicingModifier.NONE &&
            FlickAndRomajiTables.unifiedAmbiguousPair(baseChar, settings.experimentalKanaModifierFilter()) != null
        return Flick12TouchMeta(
            probableKeys = probableKeys,
            rawDxDp = rawDxDp,
            rawDyDp = rawDyDp,
            flickAngleErrorDeg = flickErr,
            voicingModifier = ptr.voicingModifier,
            unifiedAmbiguous = isUnifiedAmbiguous
        )
    }

    private fun buildQwertyProbableKeys(ptr: ActivePointer, text: String, upFlick: Boolean): List<ProbableKey> {
        if (!settings.spatialTypoCorrectionEnabled || upFlick || grid.mode != KeyboardInputMode.JA_QWERTY) {
            return emptyList()
        }
        if (text.length != 1) return emptyList()
        val ch = text[0].lowercaseChar()
        if (ch !in 'a'..'z') return emptyList()
        val neighbors = ArrayList<SpatialKeyCandidate>(26)
        for ((k, r) in keyRects) {
            val act = k.action as? KeyAction.CharKey ?: continue
            if (act.primary.length == 1 && act.primary[0] in 'a'..'z') {
                neighbors += SpatialKeyCandidate(act.primary[0].code, r.left, r.top, r.right, r.bottom)
            }
        }
        return TouchFlickPhysics.computeQwertyProbableKeys(
            primaryKeyCode = ch.code,
            touchAdjX = ptr.downX,
            touchAdjY = ptr.downY - dp(TouchFlickPhysics.THUMB_Y_BIAS_DP),
            keyWidthPx = ptr.keyRect.width(),
            neighborKeys = neighbors
        )
    }

    private fun dispatchKeyAction(ptr: ActivePointer, action: KeyAction, dir: FlickDirection) {
        val effectiveShift = isEffectiveShiftActive()
        when (action) {
            is KeyAction.Flick12Key -> {
                val meta = build12KeyTouchMeta(ptr, action.groupIndex, dir)
                listener?.onFlick12Key(action.groupIndex, dir, isTap = (dir == FlickDirection.CENTER), meta = meta)
            }
            is KeyAction.CharKey -> {
                val upFlick = dir == FlickDirection.UP && action.upFlick != null
                val text = when {
                    upFlick -> action.upFlick!!
                    effectiveShift -> action.shifted
                    else -> action.primary
                }
                val probableKeys = buildQwertyProbableKeys(ptr, text, upFlick)
                consumeHeldShiftChords()
                listener?.onCharKey(text, wasUpFlick = upFlick, probableKeys = probableKeys)
            }
            KeyAction.ModifierKanaKey -> listener?.onModifierKanaKey()
            KeyAction.BackspaceKey -> {
                consumeHeldShiftChords()
                listener?.onBackspaceTap(shiftHeld = effectiveShift)
            }
            KeyAction.EnterKey -> listener?.onEnterKey()
            KeyAction.SpaceKey -> listener?.onSpaceKey(wasUpFlick = (dir == FlickDirection.UP))
            KeyAction.ShiftKey -> listener?.onShiftKey()
            KeyAction.LanguageSwitchKey -> listener?.onLanguageSwitchKey()
            is KeyAction.ModeSwitchKey -> listener?.onModeSwitchKey(action.targetMode)
            KeyAction.SymbolsPageToggleKey -> listener?.onSymbolsPageToggleKey()
            is KeyAction.CursorMoveKey -> listener?.onCursorMoveKey(action.dx, action.dy)
            KeyAction.UndoOrLeftKey -> listener?.onUndoOrLeftKey()
            KeyAction.EmojiOpenKey -> listener?.onEmojiOpenKey()
        }
    }

    private fun scheduleLongPressIfApplicable(ptr: ActivePointer) {
        val key = ptr.key
        when (key.action) {
            is KeyAction.BackspaceKey -> {
                cancelTimers()
                longPressPointerId = ptr.pointerId
                handler.postDelayed(longPressRunnable, 340L)
            }
            is KeyAction.CursorMoveKey -> {
                cancelTimers()
                longPressPointerId = ptr.pointerId
                handler.postDelayed(longPressRunnable, 280L)
            }
            is KeyAction.CharKey -> {
                if (settings.longPressEditShortcuts && key.action.longPressEdit != null) {
                    cancelTimers()
                    longPressPointerId = ptr.pointerId
                    handler.postDelayed(longPressRunnable, 420L)
                }
            }
            is KeyAction.Flick12Key -> {
                scheduleDakutenLongPressIfApplicable(ptr)
            }
            else -> {
                // Do NOT cancel an existing Backspace/Cursor repeat timer when a secondary finger
                // touches a non-long-press key such as Shift (enables smooth Shift+Backspace chords).
            }
        }
    }

    private fun scheduleDakutenLongPressIfApplicable(ptr: ActivePointer) {
        val lpMode = settings.effectiveLongPressDakutenMode()
        if (!settings.isLongPressModifierAllowedForDirection(ptr.flickDirection) || ptr.holdSlideActive) {
            if (dakutenLongPressPointerId == ptr.pointerId) {
                cancelDakutenLongPressTimer()
            }
            return
        }
        val action = ptr.key.action as? KeyAction.Flick12Key ?: return
        val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(action.groupIndex) ?: return
        val baseChar = group.charFor(ptr.flickDirection)
        cancelDakutenLongPressTimer()
        if (FlickAndRomajiTables.hasPrimaryKanaModifier(baseChar, settings.experimentalKanaModifierFilter())) {
            dakutenLongPressPointerId = ptr.pointerId
            dakutenLongPressTargetStage = 1
            val delayMs = settings.experimentalLongPressDelayMs.coerceIn(150, 600).toLong()
            handler.postDelayed(dakutenLongPressRunnable, delayMs)
        }
    }

    private fun cancelDakutenLongPressTimer() {
        dakutenLongPressPointerId = MotionEvent.INVALID_POINTER_ID
        dakutenLongPressTargetStage = 0
        handler.removeCallbacks(dakutenLongPressRunnable)
    }

    private fun cancelTimers() {
        longPressPointerId = MotionEvent.INVALID_POINTER_ID
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(backspaceRepeatRunnable)
        handler.removeCallbacks(cursorRepeatRunnable)
        cancelDakutenLongPressTimer()
    }

    private fun findExactKeyAt(x: Float, y: Float): Pair<KeySpec, RectF>? {
        for (pair in keyRects) {
            if (pair.second.contains(x, y)) return pair
        }
        return null
    }

    /**
     * Ergonomic Gboard-style key hit-test:
     * 1. Vertical thumb-pad bias (-2.5dp upward compensation for natural thumb-from-below aim).
     * 2. On 12-key mode, slight kana-column priority (+2.5dp horizontal forgiveness into the outer
     *    side columns so aiming at あ・た・ま or さ・は・ら doesn't misfire Undo/◀/▶/Backspace).
     * 3. Exact distance-to-rect (Voronoi) fallback across key gaps — zero bias against wide keys.
     */
    private fun findKeyAt(x: Float, y: Float): Pair<KeySpec, RectF>? {
        val profile = if (grid.isTwelveKey && settings.autoHitboxCalibrationEnabled) {
            calibrationProfileProvider?.invoke()
        } else {
            null
        }
        if (grid.isTwelveKey && profile != null && profile.totalTapSamples > 0) {
            val kanaMargin = dp(TouchFlickPhysics.KANA_SIDE_MARGIN_DP)
            var best: Pair<KeySpec, RectF>? = null
            var bestRectDist = Float.MAX_VALUE
            var bestCenterDistSq = Float.MAX_VALUE
            for (pair in keyRects) {
                val k = pair.first
                val r = pair.second
                val (biasXdp, biasYdp) = if (k.action is KeyAction.Flick12Key) {
                    TouchFlickPhysics.effective12KeyBiasDp(profile.twelveKey[k.action.groupIndex], true)
                } else {
                    0f to TouchFlickPhysics.THUMB_Y_BIAS_DP
                }
                val biasXpx = dp(biasXdp)
                val biasYpx = dp(biasYdp)
                val isCentralKana = k.action is KeyAction.Flick12Key || k.action is KeyAction.ModifierKanaKey
                val expandLeft = if (isCentralKana && k.colStartWeight == 1f) kanaMargin else 0f
                val expandRight = if (isCentralKana && k.colStartWeight + k.weight == 4f) kanaMargin else 0f
                val adjX = x - biasXpx
                val adjY = (y - biasYpx).coerceIn(0f, height.toFloat().coerceAtLeast(1f))
                val d = TouchFlickPhysics.distanceToRect(
                    adjX,
                    adjY,
                    r.left - expandLeft,
                    r.top,
                    r.right + expandRight,
                    r.bottom
                )
                val cdx = x - (r.centerX() + biasXpx)
                val cdy = y - (r.centerY() + biasYpx)
                val centerDistSq = cdx * cdx + cdy * cdy
                if (d < bestRectDist - 0.01f || (abs(d - bestRectDist) <= 0.01f && centerDistSq < bestCenterDistSq)) {
                    bestRectDist = d
                    bestCenterDistSq = centerDistSq
                    best = pair
                }
            }
            if (best != null) return best
        }

        val adjY = (y - dp(TouchFlickPhysics.THUMB_Y_BIAS_DP)).coerceIn(0f, height.toFloat().coerceAtLeast(1f))

        if (grid.isTwelveKey) {
            val kanaMargin = dp(TouchFlickPhysics.KANA_SIDE_MARGIN_DP)
            for (pair in keyRects) {
                val k = pair.first
                val r = pair.second
                val isCentralKana = k.action is KeyAction.Flick12Key || k.action is KeyAction.ModifierKanaKey
                if (isCentralKana) {
                    val expandLeft = if (k.colStartWeight == 1f) kanaMargin else 0f
                    val expandRight = if (k.colStartWeight + k.weight == 4f) kanaMargin else 0f
                    if (x in (r.left - expandLeft)..(r.right + expandRight) && adjY in r.top..r.bottom) {
                        return pair
                    }
                }
            }
        }

        findExactKeyAt(x, adjY)?.let { return it }

        var best: Pair<KeySpec, RectF>? = null
        var bestDist = Float.MAX_VALUE
        for (pair in keyRects) {
            val r = pair.second
            val d = TouchFlickPhysics.distanceToRect(x, adjY, r.left, r.top, r.right, r.bottom)
            if (d < bestDist) {
                bestDist = d
                best = pair
            }
        }
        return best
    }

    private fun getCachedIcon(resId: Int): Drawable? {
        iconCache.get(resId)?.let { return it }
        val loaded = ContextCompat.getDrawable(context, resId)?.mutate() ?: return null
        iconCache.put(resId, loaded)
        return loaded
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        val hadTrackpad = activePointers.values.any { it.isTrackpadActive }
        val hadBsPreview = activePointers.values.any { it.isBackspacePreviewDelete }
        cancelTimers()
        activePointers.clear()
        activePointerByKey.clear()
        if (hadTrackpad) {
            listener?.onTrackpadSessionStateChanged(false)
        }
        if (hadBsPreview) {
            listener?.onBackspaceSwipePreviewCancel()
        }
        bgDecodeGeneration.incrementAndGet()
        cachedBgImagePath = null
        cachedBgReqWidth = 0
        cachedBgBitmap?.recycle()
        cachedBgBitmap = null
    }
}
