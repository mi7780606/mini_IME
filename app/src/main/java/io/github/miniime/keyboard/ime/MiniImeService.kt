package io.github.miniime.keyboard.ime

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PorterDuff
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import io.github.miniime.keyboard.MiniImeApplication
import io.github.miniime.keyboard.R
import io.github.miniime.keyboard.data.ClipboardEntity
import io.github.miniime.keyboard.data.ConvertKeyBehavior
import io.github.miniime.keyboard.data.EmojiUsageEntity
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.JapaneseKeyboardLayout
import io.github.miniime.keyboard.data.OneHandedMode
import io.github.miniime.keyboard.data.SearchEnginePreset
import io.github.miniime.keyboard.data.SettingsRepository
import io.github.miniime.keyboard.data.SnippetEntity
import io.github.miniime.keyboard.data.ToolbarActionId
import io.github.miniime.keyboard.data.ZenzaiPromptFormat
import io.github.miniime.keyboard.engine.CandidateItem
import io.github.miniime.keyboard.engine.EngineResult
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.KeyboardInputMode
import io.github.miniime.keyboard.engine.LearningEngine
import io.github.miniime.keyboard.engine.ProbableKey
import io.github.miniime.keyboard.engine.ZenzaiPromptFormatter
import io.github.miniime.keyboard.ime.view.CandidateAndToolbarStripView
import io.github.miniime.keyboard.ime.view.ClipboardPanelView
import io.github.miniime.keyboard.ime.view.DragAwareFrameLayout
import io.github.miniime.keyboard.ime.view.EmojiPanelView
import io.github.miniime.keyboard.ime.view.ExpandedCandidatesPanelView
import io.github.miniime.keyboard.ime.view.FloatingWebSearchBarView
import io.github.miniime.keyboard.ime.view.KaomojiPanelView
import io.github.miniime.keyboard.ime.view.KeyboardCanvasView
import io.github.miniime.keyboard.ime.view.SnippetsPanelView
import io.github.miniime.keyboard.ime.view.TextEditPanelView
import io.github.miniime.keyboard.ime.view.ToolbarDropMode
import io.github.miniime.keyboard.ime.view.ToolbarDropTarget
import io.github.miniime.keyboard.ime.view.ToolbarOrderHelper
import io.github.miniime.keyboard.ime.view.ToolsGridPanelView
import io.github.miniime.keyboard.theme.ResolvedTheme
import io.github.miniime.keyboard.theme.ThemeResolver
import io.github.miniime.keyboard.ui.settings.SettingsActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/**
 * Main Android InputMethodService for Mini IME.
 * Zero-stutter typing path, crisp Android 14+ haptics, Mozc JNI conversion with 変換 cycling,
 * All Tools panel, Expandable Candidates grid, crash-safe FrameLayout panels, and edge-to-edge nav insets.
 */
class MiniImeService : InputMethodService() {

    private enum class ActivePanel {
        KEYBOARD,
        ALL_TOOLS,
        CANDIDATES_EXPANDED,
        TEXT_EDIT,
        CLIPBOARD,
        SNIPPETS,
        EMOJI,
        KAOMOJI
    }

    private val app: MiniImeApplication get() = application as MiniImeApplication
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val icController = InputConnectionController()

    private var settings: ImeSettings = ImeSettings()
    private var resolvedTheme: ResolvedTheme? = null
    private var inputMode: KeyboardInputMode = KeyboardInputMode.JA_12KEY
    private var lastJapaneseMode: KeyboardInputMode = KeyboardInputMode.JA_12KEY
    private var isLandscape: Boolean = false
    private var lastLanguageMode: KeyboardInputMode = KeyboardInputMode.JA_12KEY
    private var shiftState: ShiftState = ShiftState.OFF
    private var symbolsPage: Int = 0
    private var isSensitiveField: Boolean = false
    private var isNoAutocorrectField: Boolean = false
    private var modeBeforeFieldOverride: KeyboardInputMode? = null
    private var lastLangBeforeFieldOverride: KeyboardInputMode? = null
    private var currentCandidates: List<CandidateItem> = emptyList()
    private var currentPreedit: String = ""
    private var lastPreeditCursor: Int = 0
    private var lastSentComposingText: String = ""
    private var lastComposingStart: Int = -1
    private var lastComposingEnd: Int = -1
    private var lastKnownSelStart: Int = -1
    private var lastKnownSelEnd: Int = -1
    private var suppressDeselectUntilUptimeMs: Long = 0L
    private var liveConvertedCandidate: CandidateItem? = null
    private var lastLivePreedit: String = ""
    private var lastLiveValue: String? = null
    private var lastAiDisplayText: String = ""
    private var lastAiDisplayPreedit: String = ""
    private var lastMirroredEditorText: String = ""
    private var lastMirroredEditorPreedit: String = ""
    private val mirrorSnapshots = LinkedHashMap<String, String>()
    private var mirrorSegments: List<MirrorSegment> = emptyList()
    private var lastEditWasBackspace: Boolean = false
    private var lastComposingEditUptimeMs: Long = 0L
    private var lastAiCandidateForPreedit: String? = null
    private var lastAiTypoCorrectedReading: String? = null
    private var lastAiEvaluatedPreedit: String = ""
    private val unifiedAmbiguousSlots = mutableListOf<UnifiedKanaDisambiguator.AmbiguousSlot>()
    private var backspacePreviewTargetKind: Int = 0 // 0=editor, 1=composing, 2=webSearch, 3=emojiSearch
    private var backspacePreviewNonEditorArmed: Boolean = false

    private data class PendingTouchCalSample(
        val groupIndex: Int,
        val rawDxDp: Float?,
        val rawDyDp: Float?,
        val flickAngleErrorDeg: Float?
    )
    private val pendingTouchCalSamples = ArrayDeque<PendingTouchCalSample>()
    private var lastCommittedContext: String = ""
    private var pendingForgetCandidate: CandidateItem? = null
    private var rawRomajiBuffer: String = ""
    private var aiConversionJob: Job? = null
    private var aiJobPreedit: String = ""
    private var aiJobBypassDebounce: CompletableDeferred<Unit>? = null
    private var aiJobResultDeferred: CompletableDeferred<String?>? = null
    private var mirrorFlushJob: Job? = null
    private var pendingEnterCommitJob: Job? = null
    private var pendingPartialCommitSplit: PartialCommitSplit? = null
    private var panelLoadJob: Job? = null

    private data class PreservedTrailingMirror(
        val reading: String,
        val displayText: String,
        val segments: List<MirrorSegment>,
        val needsReconversion: Boolean
    )
    private var focusedCandidateIndex: Int = -1
    private var convertCycleSteps: List<ConvertCycleStep> = emptyList()
    private var convertCyclePos: Int = -1
    private var convertCycleTrailingSeg: String = ""
    private var convertCycleReplacesRow1: Boolean = false
    private var lastRenderedComposing: Boolean = false

    private var activePanel: ActivePanel = ActivePanel.KEYBOARD
    private var webSearchOpen: Boolean = false
    private var webSearchQuery: String = ""
    private var emojiSearchOpen: Boolean = false
    private var emojiSearchQuery: String = ""

    private var cachedClipboardItems: List<ClipboardEntity> = emptyList()
    private var cachedSnippets: List<SnippetEntity> = emptyList()
    private var cachedRecentEmojis: List<String> = emptyList()
    private var cachedRecentKaomojis: List<String> = emptyList()
    private var emojiRecentsLoaded: Boolean = false
    private var kaomojiRecentsLoaded: Boolean = false

    // Cached layout state so we never detach/re-attach views unnecessarily mid-typing
    private var appliedOneHandedMode: OneHandedMode? = null
    private var appliedOneHandedRatio: Float = -1f
    private var navBarBottomInsetPx: Int = 0

    // Root & child views
    private lateinit var outerContainer: DragAwareFrameLayout
    private lateinit var dragGhostView: LinearLayout
    private lateinit var dragGhostIcon: ImageView
    private lateinit var dragGhostLabel: TextView
    private var draggingToolbarAction: ToolbarActionId? = null
    private var dragLastHoverTarget: ToolbarDropTarget? = null
    private var dragLastHoverTopBarEmpty: Boolean = false
    private var dragLastRawX: Float = 0f
    private var dragLastRawY: Float = 0f
    private val dragContainerLoc = IntArray(2)
    private lateinit var oneHandedRow: LinearLayout
    private lateinit var oneHandedSideStrip: LinearLayout
    private lateinit var imeColumn: LinearLayout
    private lateinit var webSearchBarView: FloatingWebSearchBarView
    private lateinit var stripView: CandidateAndToolbarStripView
    private lateinit var keyboardCanvasView: KeyboardCanvasView
    private lateinit var panelHost: FrameLayout
    private lateinit var toolsGridPanelView: ToolsGridPanelView
    private lateinit var expandedCandidatesPanelView: ExpandedCandidatesPanelView
    private lateinit var textEditPanelView: TextEditPanelView
    private lateinit var clipboardPanelView: ClipboardPanelView
    private lateinit var snippetsPanelView: SnippetsPanelView
    private lateinit var emojiPanelView: EmojiPanelView
    private lateinit var kaomojiPanelView: KaomojiPanelView

    private val vibrator: Vibrator? by lazy {
        getSystemService(VibratorManager::class.java)?.defaultVibrator
    }
    private val audioManager: AudioManager? by lazy { getSystemService(AudioManager::class.java) }

    private val toggleStopRunnable = Runnable {
        if (currentPreedit.isNotEmpty() && inputMode == KeyboardInputMode.JA_12KEY && !settings.jaFlickOnly) {
            app.engineManager.japaneseOrNull()?.stopKeyToggling()
        }
    }

    override fun onCreate() {
        super.onCreate()
        settings = app.settingsRepository.current()
        syncOrientationMode(resources.configuration, commitIfSwitching = false)
        app.clipboardMonitor.suppressCaptureForPasswordField = isEffectivelyPrivate()
        app.clipboardMonitor.start()

        // Wait off the Main thread for engine warm-up started in MiniImeApplication, then push config once ready
        serviceScope.launch(Dispatchers.IO) {
            app.engineManager.ensureInitialized()
            withContext(Dispatchers.Main.immediate) {
                configureActiveEngine(allowBlockingInit = false)
                if (currentPreedit.isEmpty() && currentCandidates.isEmpty()) {
                    requestZeroQueryIfIdle()
                }
            }
        }

        serviceScope.launch {
            app.settingsRepository.settingsFlow.collectLatest { updated ->
                if (updated == settings) return@collectLatest
                val liveChanged = settings.liveConversionEnabled != updated.liveConversionEnabled ||
                    settings.liveConversionMirrorToEditor != updated.liveConversionMirrorToEditor ||
                    settings.liveConversionLearningEnabled != updated.liveConversionLearningEnabled ||
                    settings.liveConversionUserDictionaryEnabled != updated.liveConversionUserDictionaryEnabled
                val privacyChanged = settings.privateModeEnabled != updated.privateModeEnabled
                val layoutChanged = settings.jaPortraitLayout != updated.jaPortraitLayout ||
                    settings.jaLandscapeLayout != updated.jaLandscapeLayout
                settings = updated
                app.clipboardMonitor.suppressCaptureForPasswordField = isEffectivelyPrivate()
                if (privacyChanged && isEffectivelyPrivate()) {
                    cancelPendingAiConversion()
                }
                if (layoutChanged) {
                    syncOrientationMode(resources.configuration, commitIfSwitching = true)
                }
                configureActiveEngine(allowBlockingInit = false)
                if (liveChanged && currentPreedit.isNotEmpty() && convertCyclePos < 0) {
                    syncLiveConversionDisplay()
                }
                refreshThemeAndUi()
            }
        }
        serviceScope.launch {
            app.database.clipboardDao().observeAll().collectLatest { items ->
                cachedClipboardItems = items
                if (activePanel == ActivePanel.CLIPBOARD) {
                    renderActivePanel()
                }
            }
        }
        serviceScope.launch {
            app.database.snippetDao().observeAll().collectLatest { items ->
                cachedSnippets = items
                if (activePanel == ActivePanel.SNIPPETS) {
                    renderActivePanel()
                }
            }
        }
    }

    override fun onCreateInputView(): View {
        outerContainer = DragAwareFrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            dragDelegate = toolbarDragDelegate
            setOnApplyWindowInsetsListener { _, insets ->
                val navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                if (navBottom != navBarBottomInsetPx) {
                    navBarBottomInsetPx = navBottom
                    applyOuterPadding()
                }
                insets
            }
        }
        oneHandedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        oneHandedSideStrip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        imeColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        webSearchBarView = FloatingWebSearchBarView(this).apply {
            visibility = View.GONE
            listener = object : FloatingWebSearchBarView.Listener {
                override fun onExecuteSearch(query: String) {
                    launchExternalWebSearch(query)
                }
                override fun onClearQuery() {
                    webSearchQuery = ""
                    resetEngineComposing()
                    renderWebSearchBar()
                }
                override fun onClose() {
                    closeWebSearch()
                }
            }
        }

        stripView = CandidateAndToolbarStripView(this).apply {
            listener = object : CandidateAndToolbarStripView.Listener {
                override fun onCandidateClick(candidate: CandidateItem) {
                    handleCandidateSelected(candidate)
                }
                override fun onCandidateLongClick(candidate: CandidateItem) {
                    handleCandidateLongClick(candidate)
                }
                override fun onRegisterCandidateToDictionary(candidate: CandidateItem) {
                    openQuickDictionaryRegister(candidate)
                }
                override fun onConfirmForgetCandidate(candidate: CandidateItem) {
                    confirmForgetCandidate(candidate)
                }
                override fun onCancelForgetCandidate() {
                    pendingForgetCandidate = null
                    updateStrip()
                }
                override fun onToolbarAction(action: ToolbarActionId) {
                    handleToolbarAction(action)
                }
                override fun onToolbarLongPressDragStart(action: ToolbarActionId) {
                    startToolbarDrag(action)
                }
                override fun onOpenAllTools() {
                    val next = if (activePanel == ActivePanel.ALL_TOOLS) ActivePanel.KEYBOARD else ActivePanel.ALL_TOOLS
                    showPanel(next)
                }
                override fun onToggleExpandCandidates() {
                    if (currentCandidates.isEmpty() && !isConvertCycling()) return
                    val next = if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
                        ActivePanel.KEYBOARD
                    } else {
                        ActivePanel.CANDIDATES_EXPANDED
                    }
                    showPanel(next)
                }
                override fun onDismissZeroQueryCandidates() {
                    if (currentPreedit.isNotEmpty()) return
                    pendingForgetCandidate = null
                    currentCandidates = emptyList()
                    if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
                        showPanel(ActivePanel.KEYBOARD)
                    } else {
                        updateStrip()
                    }
                }
                override fun onConvertCycleClick() {
                    if (currentPreedit.isEmpty()) return
                    if (inputMode == KeyboardInputMode.EN_QWERTY) return
                    triggerHaptic(false)
                    // 2nd-row right-end convert button ALWAYS runs the 5-step script cycle
                    // (Hiragana -> Katakana -> Romaji lower -> Romaji upper -> Half-width Katakana)
                    performConvertCycle(forceScriptCycle = true)
                }
                override fun onAiRowCursorSlide(dxSteps: Int, dySteps: Int, extendSelection: Boolean) {
                    if (currentPreedit.isNotEmpty()) return
                    lastCommittedContext = ""
                    val moved = icController.moveCursor(
                        ic = currentInputConnection,
                        dx = dxSteps,
                        dy = dySteps,
                        extendSelection = extendSelection || icController.selectionModeActive,
                        editorInfo = currentInputEditorInfo
                    )
                    if (moved) {
                        triggerHaptic(false)
                    }
                }
                override fun onAiRowTrackpadStateChanged(active: Boolean, selectionMode: Boolean) {
                    if (active) {
                        icController.beginCursorSession(currentInputConnection)
                        if (selectionMode) {
                            triggerHaptic(false)
                        }
                    } else {
                        icController.endCursorSession()
                    }
                }
                override fun onSwipeDownDismiss() {
                    requestHideSelf(0)
                }
            }
        }

        keyboardCanvasView = KeyboardCanvasView(this).apply {
            listener = keyboardListener
            calibrationProfileProvider = { app.touchCalibrationStore.current() }
        }

        panelHost = FrameLayout(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        toolsGridPanelView = ToolsGridPanelView(this).apply {
            listener = object : ToolsGridPanelView.Listener {
                override fun onToolSelected(action: ToolbarActionId) {
                    handleToolbarAction(action)
                }
                override fun onToolLongPressDragStart(action: ToolbarActionId) {
                    startToolbarDrag(action)
                }
                override fun onOpenToolbarSettings() {
                    openSettingsScreen("toolbar")
                }
                override fun onClose() = showPanel(ActivePanel.KEYBOARD)
            }
        }

        expandedCandidatesPanelView = ExpandedCandidatesPanelView(this).apply {
            listener = object : ExpandedCandidatesPanelView.Listener {
                override fun onCandidateSelected(candidate: CandidateItem) {
                    handleCandidateSelected(candidate)
                    showPanel(ActivePanel.KEYBOARD)
                }
                override fun onCandidateLongClick(candidate: CandidateItem) {
                    handleCandidateLongClick(candidate)
                }
                override fun onClose() = showPanel(ActivePanel.KEYBOARD)
            }
        }

        textEditPanelView = TextEditPanelView(this).apply {
            listener = object : TextEditPanelView.Listener {
                override fun onMoveCursor(dx: Int, dy: Int) {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    lastCommittedContext = ""
                    icController.moveCursor(
                        ic = currentInputConnection,
                        dx = dx,
                        dy = dy,
                        editorInfo = currentInputEditorInfo
                    )
                }
                override fun onLineStart() {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    lastCommittedContext = ""
                    icController.moveLineStart(currentInputConnection)
                }
                override fun onLineEnd() {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    lastCommittedContext = ""
                    icController.moveLineEnd(currentInputConnection)
                }
                override fun onToggleSelectMode(): Boolean {
                    icController.selectionModeActive = !icController.selectionModeActive
                    return icController.selectionModeActive
                }
                override fun onShortcut(shortcut: EditShortcut) {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    lastCommittedContext = ""
                    icController.performEditShortcut(currentInputConnection, shortcut)
                }
                override fun onTab() {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    lastCommittedContext = ""
                    icController.sendTab(currentInputConnection)
                }
                override fun onForwardDelete() {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    lastCommittedContext = ""
                    icController.deleteForwardChar(currentInputConnection, hasSelection = hasKnownEditorSelection())
                }
                override fun onBackspace() {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    lastCommittedContext = ""
                    icController.deleteBackwardChar(currentInputConnection, hasSelection = hasKnownEditorSelection())
                }
                override fun onClose() = showPanel(ActivePanel.KEYBOARD)
            }
        }

        clipboardPanelView = ClipboardPanelView(this).apply {
            listener = object : ClipboardPanelView.Listener {
                override fun onPasteItem(text: String) {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    commitTextOutput(text)
                    showPanel(ActivePanel.KEYBOARD)
                }
                override fun onTogglePin(item: ClipboardEntity) {
                    serviceScope.launch(Dispatchers.IO) {
                        app.database.clipboardDao().setPinned(item.id, !item.pinned)
                    }
                }
                override fun onDeleteItem(item: ClipboardEntity) {
                    serviceScope.launch(Dispatchers.IO) {
                        app.database.clipboardDao().deleteById(item.id)
                    }
                }
                override fun onClearUnpinned() {
                    serviceScope.launch(Dispatchers.IO) {
                        app.database.clipboardDao().clearUnpinned()
                    }
                }
                override fun onClose() = showPanel(ActivePanel.KEYBOARD)
            }
        }

        snippetsPanelView = SnippetsPanelView(this).apply {
            listener = object : SnippetsPanelView.Listener {
                override fun onInsertSnippet(body: String) {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    commitTextOutput(body)
                    showPanel(ActivePanel.KEYBOARD)
                }
                override fun onOpenSnippetSettings() {
                    openSettingsScreen("snippets")
                }
                override fun onClose() = showPanel(ActivePanel.KEYBOARD)
            }
        }

        emojiPanelView = EmojiPanelView(this).apply {
            listener = object : EmojiPanelView.Listener {
                override fun onEmojiSelected(emoji: String) {
                    flushPendingEnterCommitBeforeNextInput()
                    if (isEmojiSearchActive()) {
                        // Clear any uncommitted search reading so subsequent emoji searches start fresh
                        if (currentPreedit.isNotEmpty()) {
                            clearComposingStateWithoutTouchIc()
                            app.engineManager.japaneseOrNull()?.resetContext()
                            app.engineManager.englishEngine.reset()
                            refreshAfterComposingCleared()
                        }
                        if (webSearchOpen) {
                            webSearchQuery += emoji
                            renderWebSearchBar()
                        } else {
                            commitDirectlyToHost(emoji)
                        }
                        renderActivePanel()
                    } else {
                        commitComposingWithMirrorFallback()
                        commitTextOutput(emoji)
                    }
                    recordEmojiUsage(emoji, isKaomoji = false)
                    triggerHaptic(false)
                }
                override fun onBackspace() {
                    triggerHaptic(false)
                    if (isEmojiSearchActive()) {
                        if (currentPreedit.isNotEmpty()) {
                            val res = if (inputMode == KeyboardInputMode.EN_QWERTY) {
                                app.engineManager.englishEngine.backspace()
                            } else {
                                app.engineManager.japanese().backspace()
                            }
                            applyEngineResult(res)
                        } else if (emojiSearchQuery.isNotEmpty()) {
                            emojiSearchQuery = InputConnectionController.dropLastGrapheme(emojiSearchQuery)
                            renderActivePanel()
                        }
                        // Never fall through to delete host app text while emoji search is open
                    } else {
                        flushPendingEnterCommitBeforeNextInput()
                        commitComposingWithMirrorFallback()
                        lastCommittedContext = ""
                        icController.deleteBackwardChar(currentInputConnection, hasSelection = hasKnownEditorSelection())
                    }
                }
                override fun onSwitchToKaomoji() {
                    showPanel(ActivePanel.KAOMOJI)
                }
                override fun onToggleSearchMode() {
                    val entering = !emojiSearchOpen
                    if (entering) {
                        flushPendingEnterCommitBeforeNextInput()
                        commitComposingWithMirrorFallback()
                    }
                    emojiSearchOpen = entering
                    emojiSearchQuery = ""
                    resetEngineComposing()
                    renderActivePanel()
                }
                override fun onClose() {
                    showPanel(ActivePanel.KEYBOARD)
                }
            }
        }

        kaomojiPanelView = KaomojiPanelView(this).apply {
            listener = object : KaomojiPanelView.Listener {
                override fun onKaomojiSelected(text: String) {
                    flushPendingEnterCommitBeforeNextInput()
                    commitComposingWithMirrorFallback()
                    commitTextOutput(text)
                    recordEmojiUsage(text, isKaomoji = true)
                }
                override fun onClose() = showPanel(ActivePanel.KEYBOARD)
            }
        }

        imeColumn.addView(webSearchBarView)
        imeColumn.addView(stripView)
        imeColumn.addView(panelHost)
        imeColumn.addView(keyboardCanvasView)

        val density = resources.displayMetrics.density
        dragGhostIcon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val px = (20f * density).toInt()
            layoutParams = LinearLayout.LayoutParams(px, px)
        }
        dragGhostLabel = TextView(this).apply {
            textSize = 12f
            maxLines = 1
            setPadding((6f * density).toInt(), 0, 0, 0)
        }
        dragGhostView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = (12f * density).toInt()
            val padV = (8f * density).toInt()
            setPadding(padH, padV, padH, padV)
            elevation = 8f * density
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            addView(dragGhostIcon)
            addView(dragGhostLabel)
        }

        oneHandedRow.addView(imeColumn)
        outerContainer.addView(oneHandedRow)
        outerContainer.addView(dragGhostView)

        appliedOneHandedMode = null
        refreshThemeAndUi()
        return outerContainer
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val prevSensitive = isSensitiveField
        isSensitiveField = icController.isSensitiveField(info)
        isNoAutocorrectField = icController.isNoAutocorrectField(info)
        app.clipboardMonitor.suppressCaptureForPasswordField = isEffectivelyPrivate()

        val inputClass = (info?.inputType ?: 0) and android.text.InputType.TYPE_MASK_CLASS
        val variation = (info?.inputType ?: 0) and android.text.InputType.TYPE_MASK_VARIATION
        val wantsEnOverride = isSensitiveField ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_URI
        val wantsNumOverride = inputClass == android.text.InputType.TYPE_CLASS_NUMBER ||
            inputClass == android.text.InputType.TYPE_CLASS_PHONE

        icController.endCursorSession()
        lastKnownSelStart = info?.initialSelStart ?: -1
        lastKnownSelEnd = info?.initialSelEnd ?: -1

        // Preserve the user's open panel / search bar across benign WebView/Compose restartInput events
        // when the field type did not change and nothing was mid-composing.
        val preservePanelOnRestart = restarting &&
            prevSensitive == isSensitiveField &&
            currentPreedit.isEmpty() &&
            !wantsEnOverride &&
            !wantsNumOverride &&
            (activePanel != ActivePanel.KEYBOARD || webSearchOpen || isEmojiSearchActive())

        if (!preservePanelOnRestart) {
            lastCommittedContext = ""
            lastAiCandidateForPreedit = null
            lastAiEvaluatedPreedit = ""
            pendingForgetCandidate = null
            icController.selectionModeActive = false
            icController.resetVerticalColumn()
            icController.clearSwipeDeleteBuffer()
            webSearchOpen = false
            webSearchQuery = ""
            emojiSearchOpen = false
            emojiSearchQuery = ""
            activePanel = ActivePanel.KEYBOARD
            clearConvertCycleState()
        }

        // Sync portrait/landscape orientation BEFORE field overrides using configured per-orientation layouts
        syncOrientationMode(resources.configuration, commitIfSwitching = false)

        if (wantsEnOverride) {
            if (modeBeforeFieldOverride == null) {
                modeBeforeFieldOverride = inputMode
                lastLangBeforeFieldOverride = lastLanguageMode
            }
            inputMode = KeyboardInputMode.EN_QWERTY
        } else if (wantsNumOverride) {
            if (modeBeforeFieldOverride == null) {
                modeBeforeFieldOverride = inputMode
                lastLangBeforeFieldOverride = lastLanguageMode
            }
            inputMode = KeyboardInputMode.NUMPAD
        } else if (modeBeforeFieldOverride != null) {
            // Restore the user's prior Japanese / language mode when returning to a regular text field
            val restored = modeBeforeFieldOverride!!
            val resolvedJa = resolveJapaneseModeForOrientation(
                isLandscape = isLandscape,
                portraitLayout = settings.jaPortraitLayout,
                landscapeLayout = settings.jaLandscapeLayout
            )
            inputMode = if (restored == KeyboardInputMode.JA_12KEY || restored == KeyboardInputMode.JA_QWERTY) {
                shiftState = ShiftState.OFF
                resolvedJa
            } else {
                restored
            }
            lastLangBeforeFieldOverride?.let { savedLang ->
                lastLanguageMode = if (savedLang == KeyboardInputMode.JA_12KEY || savedLang == KeyboardInputMode.JA_QWERTY) {
                    resolvedJa
                } else {
                    savedLang
                }
            }
            modeBeforeFieldOverride = null
            lastLangBeforeFieldOverride = null
        }

        configureActiveEngine(allowBlockingInit = false)
        if (!preservePanelOnRestart) {
            resetEngineComposing()
        }
        updateAutoCapitalize()
        refreshThemeAndUi()
        if (!preservePanelOnRestart) {
            requestZeroQueryIfIdle()
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean {
        // Keep compact inline QWERTY keyboard visible over the host app in landscape (Gboard behavior)
        return false
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val changed = syncOrientationMode(newConfig, commitIfSwitching = true)
        if (changed) {
            configureActiveEngine(allowBlockingInit = false)
            updateAutoCapitalize()
        }
        if (::keyboardCanvasView.isInitialized) {
            keyboardCanvasView.requestLayout()
        }
        refreshThemeAndUi()
    }

    private fun syncOrientationMode(
        config: Configuration = resources.configuration,
        commitIfSwitching: Boolean = true
    ): Boolean {
        val nowLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val wasLandscape = isLandscape
        isLandscape = nowLandscape
        val targetJaMode = resolveJapaneseModeForOrientation(
            isLandscape = nowLandscape,
            portraitLayout = settings.jaPortraitLayout,
            landscapeLayout = settings.jaLandscapeLayout
        )
        var modeChanged = false

        lastJapaneseMode = targetJaMode
        if ((inputMode == KeyboardInputMode.JA_12KEY || inputMode == KeyboardInputMode.JA_QWERTY) &&
            inputMode != targetJaMode
        ) {
            if (commitIfSwitching) commitComposingIfNeeded()
            inputMode = targetJaMode
            shiftState = ShiftState.OFF
            modeChanged = true
        }
        if (lastLanguageMode == KeyboardInputMode.JA_12KEY || lastLanguageMode == KeyboardInputMode.JA_QWERTY) {
            lastLanguageMode = targetJaMode
        }
        if (modeBeforeFieldOverride == KeyboardInputMode.JA_12KEY || modeBeforeFieldOverride == KeyboardInputMode.JA_QWERTY) {
            modeBeforeFieldOverride = targetJaMode
        }
        if (lastLangBeforeFieldOverride == KeyboardInputMode.JA_12KEY || lastLangBeforeFieldOverride == KeyboardInputMode.JA_QWERTY) {
            lastLangBeforeFieldOverride = targetJaMode
        }
        return modeChanged || (wasLandscape != nowLandscape)
    }

    override fun onFinishInput() {
        // Finalize active Live Conversion / 変換 cycle when focus moves directly between fields
        // without dismissing the keyboard (Android calls onFinishInput without onFinishInputView).
        if (currentPreedit.isNotEmpty()) {
            commitOrFinalizeOnDismiss()
        }
        super.onFinishInput()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        lastKnownSelStart = newSelStart
        lastKnownSelEnd = newSelEnd
        if (candidatesStart >= 0 && candidatesEnd > candidatesStart) {
            lastComposingStart = candidatesStart
            lastComposingEnd = candidatesEnd
            suppressDeselectUntilUptimeMs = 0L
            return
        }

        // Ignore transient (-1, -1) callback immediately following an atomic partial commit +
        // re-compose transition (e.g. "くりぼっち" -> commit "クリ" + keep "ぼっち" composing)
        if (SystemClock.uptimeMillis() < suppressDeselectUntilUptimeMs) {
            return
        }

        // Composing span ended / deselected (user tapped elsewhere, unfocused, or field cleared)
        if (!webSearchOpen && !isEmojiSearchActive() && currentPreedit.isNotEmpty() &&
            candidatesStart == -1 && candidatesEnd == -1
        ) {
            val hadRecordedSpan = lastComposingStart >= 0 && lastComposingEnd > lastComposingStart
            val selectionMoved = oldSelStart != newSelStart || oldSelEnd != newSelEnd
            if (!hadRecordedSpan && !selectionMoved) {
                // Ignore stale pre-composing (-1, -1) callback before setComposingText took effect
                return
            }
            val expected = lastSentComposingText.ifEmpty { currentPreedit }
            val preeditForLearn = currentPreedit
            val wasCycling = convertCyclePos in convertCycleSteps.indices
            val cyclingStep = if (wasCycling) convertCycleSteps[convertCyclePos] else null
            val cyclingCand = cyclingStep?.candidateIndex?.let { currentCandidates.getOrNull(it) }
            val replacement = resolveActiveCommitText()
            val knownStart = lastComposingStart
            val knownEnd = lastComposingEnd
            val liveToLearn = if (wasCycling) null else liveConvertedCandidate
            val aiSuggested = lastAiCandidateForPreedit

            // Clear state FIRST so re-entrant onUpdateSelection from replacement is always a no-op
            clearComposingStateWithoutTouchIc()

            if (replacement != null && replacement != expected) {
                val replaced = icController.replaceComposingOrFinalizedText(
                    ic = currentInputConnection,
                    expectedComposing = expected,
                    replacement = replacement,
                    knownStart = knownStart,
                    knownEnd = knownEnd,
                    currentCursorPos = newSelStart,
                    currentSelEnd = newSelEnd
                )
                if (replaced) {
                    if (liveToLearn != null && !liveToLearn.isSynthetic) {
                        app.engineManager.japanese().commitCandidate(liveToLearn.id)
                    }
                    if (liveToLearn?.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE) {
                        recordJapaneseLearning(
                            reading = preeditForLearn,
                            value = replacement,
                            wasSynthetic = liveToLearn?.isSynthetic ?: true,
                            isEmoji = liveToLearn?.annotation == "emoji",
                            aiSuggestedBeforeCommit = aiSuggested,
                            allowCorrection = false
                        )
                    }
                }
            } else if (wasCycling && cyclingStep != null && convertCycleTrailingSeg.isEmpty()) {
                // Normal 変換 cycling already displayed step.value in editor; record learning cleanly
                if (cyclingCand != null && !cyclingCand.isSynthetic) {
                    app.engineManager.japanese().commitCandidate(cyclingCand.id)
                }
                recordJapaneseLearning(
                    reading = preeditForLearn,
                    value = cyclingStep.value,
                    wasSynthetic = cyclingCand?.isSynthetic ?: true,
                    isEmoji = cyclingCand?.annotation == "emoji" || cyclingCand?.annotation?.contains("絵文字") == true,
                    aiSuggestedBeforeCommit = aiSuggested,
                    allowExplicitHiraganaCorrection = true
                )
            } else if (!wasCycling && liveToLearn != null && replacement != null && replacement == expected &&
                liveToLearn.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE
            ) {
                // Live conversion was already reflected into the editor composing span (e.g. user tapped
                // the host app's Send button or tapped outside); record learning without re-inserting text.
                if (!liveToLearn.isSynthetic) {
                    app.engineManager.japanese().commitCandidate(liveToLearn.id)
                }
                recordJapaneseLearning(
                    reading = preeditForLearn,
                    value = replacement,
                    wasSynthetic = liveToLearn.isSynthetic,
                    isEmoji = liveToLearn.annotation == "emoji" || liveToLearn.annotation.contains("絵文字"),
                    aiSuggestedBeforeCommit = aiSuggested,
                    allowCorrection = false
                )
            }
            app.engineManager.japanese().resetContext()
            app.engineManager.englishEngine.reset()
            refreshAfterComposingCleared()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        endToolbarDrag()
        icController.endCursorSession()
        pendingForgetCandidate = null
        mainHandler.removeCallbacks(toggleStopRunnable)
        cancelPendingAiConversion()
        // Must run BEFORE super.onFinishInputView(), which calls ic.finishComposingText() and would
        // otherwise cause a subsequent commitText() to duplicate the composing text!
        commitOrFinalizeOnDismiss()
        super.onFinishInputView(finishingInput)
        app.clipboardMonitor.suppressCaptureForPasswordField = settings.privateModeEnabled
        // Run Mozc disk sync on appScope so onDestroy() never cancels it prematurely
        app.appScope.launch {
            app.engineManager.syncData()
        }
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        commitComposingIfNeeded()
        val locale = newSubtype?.languageTag.orEmpty()
        modeBeforeFieldOverride = null
        lastLangBeforeFieldOverride = null
        inputMode = if (locale.startsWith("en")) {
            lastLanguageMode = KeyboardInputMode.EN_QWERTY
            KeyboardInputMode.EN_QWERTY
        } else {
            lastLanguageMode = lastJapaneseMode
            lastJapaneseMode
        }
        configureActiveEngine()
        refreshKeyboardGrid()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        panelLoadJob?.cancel()
        cancelPendingAiConversion()
        app.clipboardMonitor.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun isEffectivelyPrivate(): Boolean = isSensitiveField || settings.privateModeEnabled

    private fun isEmojiSearchActive(): Boolean = emojiSearchOpen && activePanel == ActivePanel.EMOJI

    private fun hasKnownEditorSelection(): Boolean? {
        return if (lastKnownSelStart >= 0 && lastKnownSelEnd >= 0) {
            lastKnownSelStart != lastKnownSelEnd
        } else {
            null
        }
    }

    private fun canLearn(): Boolean = settings.learningEnabled && !isEffectivelyPrivate() && !webSearchOpen && !isEmojiSearchActive()

    private fun configureActiveEngine(allowBlockingInit: Boolean = true) {
        val engine = if (allowBlockingInit) {
            app.engineManager.japanese()
        } else {
            app.engineManager.japaneseOrNull() ?: return
        }
        engine.configureMode(
            mode = inputMode,
            flickOnly = settings.jaFlickOnly,
            incognito = isEffectivelyPrivate(),
            learningEnabled = settings.learningEnabled,
            spatialTypoCorrectionEnabled = settings.spatialTypoCorrectionEnabled
        )
    }

    private fun applyOuterPadding() {
        if (!::outerContainer.isInitialized) return
        val density = resources.displayMetrics.density
        val padH = (settings.horizontalMarginDp * density).toInt()
        val padBottom = (settings.bottomMarginDp * density).toInt() + navBarBottomInsetPx
        outerContainer.setPadding(padH, 0, padH, padBottom)
    }

    private fun buildCurrentGrid(): KeyboardLayouts.LayoutGrid {
        val spaceLabel = when {
            settings.spacebarCustomEnabled -> settings.spacebarCustomLabel
            inputMode == KeyboardInputMode.JA_12KEY -> "空白"
            inputMode == KeyboardInputMode.JA_QWERTY -> "日本語"
            inputMode == KeyboardInputMode.EN_QWERTY -> "English"
            else -> "空白"
        }
        val isComposing = currentPreedit.isNotEmpty()
        lastRenderedComposing = isComposing
        return KeyboardLayouts.build(
            mode = inputMode,
            shiftState = shiftState,
            symbolsPage = symbolsPage,
            enterLabel = if (webSearchOpen) "検索" else icController.resolveEnterLabel(currentInputEditorInfo),
            spaceLabel = spaceLabel,
            showLongPressEditBadges = settings.longPressEditShortcuts,
            show12KeyFlickHints = settings.show12KeyFlickHints,
            useCustomSpacebarLabel = settings.spacebarCustomEnabled,
            isComposing = isComposing,
            isJapaneseActiveForReturn = (lastLanguageMode != KeyboardInputMode.EN_QWERTY),
            enTopRowUpFlickNumber = settings.enTopRowUpFlickNumber,
            enBottomCustomKey1 = settings.enBottomCustomKey1,
            enBottomCustomKey2 = settings.enBottomCustomKey2
        )
    }

    /**
     * Ultra-fast grid update for mid-typing state transitions (Shift, composing <-> idle, mode switch).
     * Never detaches views or resets window blur.
     */
    private fun refreshKeyboardGrid() {
        if (!::keyboardCanvasView.isInitialized) return
        keyboardCanvasView.updateGridOnly(buildCurrentGrid(), isShiftActive = shiftState != ShiftState.OFF)
    }

    private fun refreshThemeAndUi() {
        if (!::outerContainer.isInitialized) return
        val custom = app.themeRepository.findThemeById(settings.activeCustomThemeId)
        val theme = ThemeResolver.resolve(
            context = this,
            settings = settings,
            customTheme = custom?.spec,
            customThemeImagePath = custom?.imageFile?.absolutePath
        )
        resolvedTheme = theme
        ThemeResolver.applyWindowFrostedGlass(window?.window, theme)
        window?.window?.let { win ->
            @Suppress("DEPRECATION")
            win.navigationBarColor = theme.keyboardBg
            val controller = win.insetsController
            if (controller != null) {
                val lightMask = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                controller.setSystemBarsAppearance(if (!theme.isDark) lightMask else 0, lightMask)
            }
        }

        // Keep outerContainer transparent when panel corner radius or margins or frosted glass are active
        // so rounded panel corners and floating margins are genuinely visible.
        val wantsFloatingPanel = theme.frostedGlassEnabled ||
            settings.panelCornerRadiusDp > 0.5f ||
            settings.horizontalMarginDp > 0.5f ||
            settings.bottomMarginDp > 0.5f
        outerContainer.setBackgroundColor(if (wantsFloatingPanel) Color.TRANSPARENT else theme.keyboardBg)
        val density = resources.displayMetrics.density
        val cornerPx = settings.panelCornerRadiusDp * density
        if (cornerPx > 0.5f) {
            imeColumn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerPx
                setColor(theme.keyboardBg)
            }
            imeColumn.clipToOutline = true
        } else {
            imeColumn.background = null
            imeColumn.clipToOutline = false
        }
        applyOuterPadding()
        applyOneHandedLayoutIfChanged(theme)

        keyboardCanvasView.updateState(
            newGrid = buildCurrentGrid(),
            newSettings = settings,
            newTheme = theme,
            isShiftActive = shiftState != ShiftState.OFF
        )
        updateStrip()
        renderWebSearchBar()
        renderActivePanel()
    }

    private fun shouldShowDedicatedAiRow(): Boolean {
        if (!settings.aiDedicatedTopRowEnabled || !settings.aiConversionEnabled || !settings.liveConversionEnabled) return false
        if (isEffectivelyPrivate() || webSearchOpen || isEmojiSearchActive()) return false
        if (currentPreedit.isEmpty() && (
                activePanel == ActivePanel.ALL_TOOLS ||
                activePanel == ActivePanel.CLIPBOARD ||
                activePanel == ActivePanel.SNIPPETS ||
                activePanel == ActivePanel.TEXT_EDIT ||
                activePanel == ActivePanel.KAOMOJI
            )
        ) {
            return false
        }
        return app.zenzaiAiEngine.isReady() || currentCandidates.any { it.annotation == "AI" }
    }

    private fun isMirrorShowingHiraganaInAiRow(): Boolean {
        return shouldShowDedicatedAiRow() && isLiveMirrorModeActive()
    }

    private fun isConvertCycling(): Boolean = convertCyclePos in convertCycleSteps.indices

    private fun activeConvertCycleSegment(): String {
        return if (lastPreeditCursor in 1 until currentPreedit.length) {
            currentPreedit.substring(0, lastPreeditCursor)
        } else {
            currentPreedit
        }
    }

    private fun resolveRow1CandidatesForDisplay(): Pair<List<CandidateItem>, Int> {
        if (isConvertCycling() && convertCycleReplacesRow1 && currentPreedit.isNotEmpty()) {
            val cycleCandidates = ConversionCycler.buildCycleCandidates(
                activeSegment = activeConvertCycleSegment(),
                steps = convertCycleSteps,
                currentCandidates = currentCandidates
            )
            return cycleCandidates to convertCyclePos
        }
        return currentCandidates to focusedCandidateIndex
    }

    private fun updateStrip() {
        val theme = resolvedTheme ?: return
        val dedicatedAiVisible = shouldShowDedicatedAiRow()
        val composing = currentPreedit.isNotEmpty()
        val isJapaneseComposing = composing &&
            (inputMode == KeyboardInputMode.JA_12KEY || inputMode == KeyboardInputMode.JA_QWERTY)
        val aiPending = dedicatedAiVisible && composing && convertCyclePos < 0 && (aiConversionJob?.isActive == true)
        val mirrorHiraganaInAiRow = isMirrorShowingHiraganaInAiRow()
        val dedicatedAiCand = if (dedicatedAiVisible && composing) {
            currentCandidates.firstOrNull { it.annotation == "AI" }
        } else {
            null
        }
        val liveOverriddenByLearning = isLiveConversionActive() &&
            composing &&
            convertCyclePos < 0 &&
            isLiveOverrideAnnotation(liveConvertedCandidate?.annotation) &&
            (dedicatedAiCand == null || dedicatedAiCand.value != liveConvertedCandidate?.value)
        val (stripCandidates, stripFocusedIndex) = resolveRow1CandidatesForDisplay()
        stripView.update(
            newSettings = settings,
            newTheme = theme,
            newCandidates = stripCandidates,
            focusedIndex = stripFocusedIndex,
            isCandidatesExpanded = activePanel == ActivePanel.CANDIDATES_EXPANDED,
            isAllToolsOpen = activePanel == ActivePanel.ALL_TOOLS,
            showDedicatedAiRow = dedicatedAiVisible,
            isComposing = composing,
            composingPreedit = currentPreedit,
            mirrorHiraganaInAiRow = mirrorHiraganaInAiRow,
            liveOverriddenByLearning = liveOverriddenByLearning,
            showAiConvertButton = isJapaneseComposing,
            isAiPending = aiPending,
            dedicatedLiveCandidate = if (dedicatedAiVisible && composing) liveConvertedCandidate else null,
            dedicatedAiCandidate = dedicatedAiCand,
            staleAiPreview = if (dedicatedAiVisible && composing) lastAiDisplayText else "",
            pendingForget = pendingForgetCandidate
        )
    }

    private fun applyOneHandedLayoutIfChanged(@Suppress("UNUSED_PARAMETER") theme: ResolvedTheme) {
        // One-handed mode has been retired; always render full-width keyboard layout.
        if (appliedOneHandedMode == OneHandedMode.OFF) return
        appliedOneHandedMode = OneHandedMode.OFF
        appliedOneHandedRatio = 1f
        oneHandedRow.removeAllViews()
        oneHandedSideStrip.removeAllViews()
        oneHandedSideStrip.visibility = View.GONE
        imeColumn.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        oneHandedRow.addView(imeColumn)
    }

    private fun showPanel(panel: ActivePanel) {
        if (panel != ActivePanel.ALL_TOOLS) {
            endToolbarDrag()
        }
        val leavingEmojiSearch = activePanel == ActivePanel.EMOJI && panel != ActivePanel.EMOJI && emojiSearchOpen
        activePanel = panel
        if (leavingEmojiSearch) {
            emojiSearchOpen = false
            emojiSearchQuery = ""
            resetEngineComposing()
        }
        updateStrip()
        renderActivePanel()
    }

    private val toolbarDragDelegate = object : DragAwareFrameLayout.DragTouchDelegate {
        override val isToolbarDragActive: Boolean
            get() = draggingToolbarAction != null

        override fun onRecordTouchPosition(rawX: Float, rawY: Float) {
            dragLastRawX = rawX
            dragLastRawY = rawY
        }

        override fun onDragMove(rawX: Float, rawY: Float) {
            dragLastRawX = rawX
            dragLastRawY = rawY
            updateDragGhostPosition(rawX, rawY)
            if (activePanel == ActivePanel.ALL_TOOLS) {
                toolsGridPanelView.autoScrollDuringDrag(rawY)
            }
            updateDragHoverTarget(rawX, rawY)
        }

        override fun onDragDrop(rawX: Float, rawY: Float) {
            val dragged = draggingToolbarAction ?: return
            val (inTopBar, topTarget) = stripView.hitTestTopToolbar(rawX, rawY)
            val gridTarget = if (!inTopBar) toolsGridPanelView.hitTestToolTile(rawX, rawY) else null
            val dropTarget = if (inTopBar) topTarget else gridTarget
            val targetAction = dropTarget?.action
            val dropMode = dropTarget?.mode ?: ToolbarDropMode.SWAP
            val updated = ToolbarOrderHelper.reorderOnDrop(
                settings = settings,
                dragged = dragged,
                target = targetAction,
                targetIsTopBar = inTopBar,
                dropMode = dropMode
            )
            val changed = updated.toolbarItems != settings.toolbarItems ||
                updated.hiddenToolbarItems != settings.hiddenToolbarItems
            endToolbarDrag()
            if (changed) {
                settings = updated
                triggerHaptic(false)
                updateStrip()
                if (activePanel == ActivePanel.ALL_TOOLS) {
                    renderActivePanel()
                }
                serviceScope.launch {
                    app.settingsRepository.update { cur ->
                        ToolbarOrderHelper.reorderOnDrop(
                            settings = cur,
                            dragged = dragged,
                            target = targetAction,
                            targetIsTopBar = inTopBar,
                            dropMode = dropMode
                        )
                    }
                }
            }
        }

        override fun onDragCancel() {
            endToolbarDrag()
        }
    }

    private fun startToolbarDrag(action: ToolbarActionId) {
        // Long-press reordering is strictly limited to when the All Tools panel is open
        if (activePanel != ActivePanel.ALL_TOOLS) return
        val theme = resolvedTheme ?: return
        draggingToolbarAction = action
        dragLastHoverTarget = null
        dragLastHoverTopBarEmpty = false
        triggerHaptic(strong = true)

        val density = resources.displayMetrics.density
        dragGhostIcon.setImageResource(action.iconRes)
        dragGhostIcon.setColorFilter(theme.accentKeyText, PorterDuff.Mode.SRC_IN)
        dragGhostLabel.text = action.label
        dragGhostLabel.setTextColor(theme.accentKeyText)
        dragGhostView.background = GradientDrawable().apply {
            cornerRadius = 14f * density
            setColor(theme.accentKeyBg)
        }
        dragGhostView.visibility = View.VISIBLE
        dragGhostView.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        updateDragGhostPosition(dragLastRawX, dragLastRawY)
        stripView.setDragHighlight(dragged = action, hovered = null, hoverTopBarEmpty = false)
        toolsGridPanelView.setDragHighlight(dragged = action, hovered = null)
    }

    private fun updateDragGhostPosition(rawX: Float, rawY: Float) {
        if (!::dragGhostView.isInitialized || dragGhostView.visibility != View.VISIBLE) return
        outerContainer.getLocationOnScreen(dragContainerLoc)
        val ghostW = if (dragGhostView.width > 0) dragGhostView.width else dragGhostView.measuredWidth
        val ghostH = if (dragGhostView.height > 0) dragGhostView.height else dragGhostView.measuredHeight
        val contentW = (outerContainer.width - outerContainer.paddingLeft - outerContainer.paddingRight).coerceAtLeast(ghostW)
        val contentH = (outerContainer.height - outerContainer.paddingTop - outerContainer.paddingBottom).coerceAtLeast(ghostH)
        val x = (rawX - dragContainerLoc[0] - outerContainer.paddingLeft - ghostW / 2f)
            .coerceIn(0f, (contentW - ghostW).coerceAtLeast(0).toFloat())
        val y = (rawY - dragContainerLoc[1] - outerContainer.paddingTop - ghostH * 0.75f)
            .coerceIn(0f, (contentH - ghostH).coerceAtLeast(0).toFloat())
        dragGhostView.translationX = x
        dragGhostView.translationY = y
    }

    private fun updateDragHoverTarget(rawX: Float, rawY: Float) {
        val dragged = draggingToolbarAction ?: return
        val (inTopBar, topTarget) = stripView.hitTestTopToolbar(rawX, rawY)
        val gridTarget = if (!inTopBar) toolsGridPanelView.hitTestToolTile(rawX, rawY) else null
        val hoveredTop = if (inTopBar && topTarget != null && topTarget.action != dragged) topTarget else null
        val hoveredEmpty = inTopBar && topTarget == null && settings.visibleToolbarItems().size < ToolbarOrderHelper.TOP_ROW_SLOTS
        val hoveredGrid = if (!inTopBar && gridTarget != null && gridTarget.action != dragged) gridTarget else null

        val newHoverTarget = hoveredTop ?: hoveredGrid
        if (newHoverTarget != dragLastHoverTarget || hoveredEmpty != dragLastHoverTopBarEmpty) {
            if (newHoverTarget != null || hoveredEmpty) {
                triggerHaptic(false)
            }
            dragLastHoverTarget = newHoverTarget
            dragLastHoverTopBarEmpty = hoveredEmpty
        }

        stripView.setDragHighlight(
            dragged = dragged,
            hovered = hoveredTop,
            hoverTopBarEmpty = hoveredEmpty
        )
        toolsGridPanelView.setDragHighlight(
            dragged = dragged,
            hovered = hoveredGrid
        )
    }

    private fun endToolbarDrag() {
        if (draggingToolbarAction == null) return
        draggingToolbarAction = null
        dragLastHoverTarget = null
        dragLastHoverTopBarEmpty = false
        if (::dragGhostView.isInitialized) {
            dragGhostView.visibility = View.GONE
        }
        if (::stripView.isInitialized) {
            stripView.setDragHighlight(dragged = null, hovered = null, hoverTopBarEmpty = false)
        }
        if (::toolsGridPanelView.isInitialized) {
            toolsGridPanelView.stopAutoScroll()
            toolsGridPanelView.setDragHighlight(dragged = null, hovered = null)
        }
    }

    private fun attachPanelViewIfNeeded(view: View) {
        if (panelHost.childCount == 1 && panelHost.getChildAt(0) === view) return
        panelHost.removeAllViews()
        panelHost.addView(view)
    }

    private fun renderActivePanel() {
        val theme = resolvedTheme ?: return
        val density = resources.displayMetrics.density
        val rawPanelHeight = if (isLandscape) {
            (168f * density * settings.keyboardHeightScale).toInt()
        } else {
            (240f * density * settings.keyboardHeightScale).toInt()
        }
        val basePanelHeight = if (isLandscape) {
            val maxLandHeight = (resources.displayMetrics.heightPixels * 0.48f).toInt().coerceAtLeast((136f * density).toInt())
            rawPanelHeight.coerceAtMost(maxLandHeight)
        } else {
            rawPanelHeight
        }
        val stripHeight = ((if (isLandscape) 40f else 50f) * density).toInt()
        val emojiSearchHeight = ((if (isLandscape) 92f else 144f) * density).toInt()

        // Expand Emoji Picker across the toolbar strip area for spacious browsing!
        val hideStripForEmoji = activePanel == ActivePanel.EMOJI && !emojiSearchOpen
        stripView.visibility = if (hideStripForEmoji) View.GONE else View.VISIBLE

        when (activePanel) {
            ActivePanel.KEYBOARD -> {
                panelLoadJob?.cancel()
                panelHost.visibility = View.GONE
                if (panelHost.childCount > 0) panelHost.removeAllViews()
                keyboardCanvasView.visibility = View.VISIBLE
            }
            ActivePanel.ALL_TOOLS -> {
                panelLoadJob?.cancel()
                panelHost.visibility = View.VISIBLE
                keyboardCanvasView.visibility = View.GONE
                toolsGridPanelView.render(settings, theme, basePanelHeight)
                attachPanelViewIfNeeded(toolsGridPanelView)
            }
            ActivePanel.CANDIDATES_EXPANDED -> {
                panelLoadJob?.cancel()
                if (currentCandidates.isEmpty() && !isConvertCycling()) {
                    activePanel = ActivePanel.KEYBOARD
                    panelHost.visibility = View.GONE
                    if (panelHost.childCount > 0) panelHost.removeAllViews()
                    keyboardCanvasView.visibility = View.VISIBLE
                    updateStrip()
                    return
                }
                panelHost.visibility = View.VISIBLE
                keyboardCanvasView.visibility = View.GONE
                val (displayCandidates, displayFocusedIdx) = resolveRow1CandidatesForDisplay()
                val panelAiCand = currentCandidates.firstOrNull { it.annotation == "AI" }
                val liveOverriddenByLearning = isLiveConversionActive() &&
                    currentPreedit.isNotEmpty() &&
                    convertCyclePos < 0 &&
                    isLiveOverrideAnnotation(liveConvertedCandidate?.annotation) &&
                    (panelAiCand == null || panelAiCand.value != liveConvertedCandidate?.value)
                val isScriptCycleRow1 = isConvertCycling() && convertCycleReplacesRow1
                val aiColor = if (!isScriptCycleRow1 && !liveOverriddenByLearning && settings.aiHighlightColorEnabled) {
                    if (settings.aiHighlightColorArgb != 0L) settings.aiHighlightColorArgb.toInt() else theme.accentKeyBg
                } else {
                    null
                }
                val (panelCandidates, panelFocusedIdx) = if (!isScriptCycleRow1 &&
                    shouldShowDedicatedAiRow() &&
                    !liveOverriddenByLearning &&
                    displayCandidates.any { it.annotation == "AI" } &&
                    displayCandidates.any { it.annotation != "AI" }
                ) {
                    val indexed = displayCandidates.withIndex().filter { it.value.annotation != "AI" }
                    indexed.map { it.value } to indexed.indexOfFirst { it.index == displayFocusedIdx }
                } else {
                    displayCandidates to displayFocusedIdx
                }
                expandedCandidatesPanelView.render(
                    candidates = panelCandidates,
                    focusedIndex = panelFocusedIdx,
                    theme = theme,
                    heightPx = basePanelHeight,
                    aiTextColor = aiColor
                )
                attachPanelViewIfNeeded(expandedCandidatesPanelView)
            }
            ActivePanel.TEXT_EDIT -> {
                panelLoadJob?.cancel()
                panelHost.visibility = View.VISIBLE
                keyboardCanvasView.visibility = View.GONE
                textEditPanelView.render(theme, icController.selectionModeActive, basePanelHeight)
                attachPanelViewIfNeeded(textEditPanelView)
            }
            ActivePanel.CLIPBOARD -> {
                panelLoadJob?.cancel()
                panelHost.visibility = View.VISIBLE
                keyboardCanvasView.visibility = View.GONE
                clipboardPanelView.render(cachedClipboardItems, settings, theme, basePanelHeight)
                attachPanelViewIfNeeded(clipboardPanelView)
            }
            ActivePanel.SNIPPETS -> {
                panelLoadJob?.cancel()
                panelHost.visibility = View.VISIBLE
                keyboardCanvasView.visibility = View.GONE
                snippetsPanelView.render(cachedSnippets, theme, basePanelHeight)
                attachPanelViewIfNeeded(snippetsPanelView)
            }
            ActivePanel.EMOJI -> {
                panelHost.visibility = View.VISIBLE
                keyboardCanvasView.visibility = if (emojiSearchOpen) View.VISIBLE else View.GONE
                val fullEmojiHeight = if (emojiSearchOpen) emojiSearchHeight else basePanelHeight + stripHeight
                val searchPreview = if (convertCyclePos in convertCycleSteps.indices) {
                    emojiSearchQuery + convertCycleSteps[convertCyclePos].value + convertCycleTrailingSeg
                } else {
                    emojiSearchQuery + currentPreedit
                }
                // Render immediately with live in-memory cached recents (ZERO blank-out flicker during search!)
                emojiPanelView.render(
                    recentEmojis = cachedRecentEmojis,
                    searchQuery = searchPreview,
                    isSearchMode = emojiSearchOpen,
                    kaomojiEnabled = true,
                    theme = theme,
                    heightPx = fullEmojiHeight,
                    recentProvider = { cachedRecentEmojis }
                )
                attachPanelViewIfNeeded(emojiPanelView)
                if (!emojiRecentsLoaded) {
                    panelLoadJob?.cancel()
                    panelLoadJob = serviceScope.launch {
                        val recent = withContext(Dispatchers.IO) {
                            app.database.emojiUsageDao().getRecent(isKaomoji = false)
                        }
                        cachedRecentEmojis = recent
                        emojiRecentsLoaded = true
                        if (activePanel == ActivePanel.EMOJI) {
                            val latestTheme = resolvedTheme ?: return@launch
                            val latestHeight = if (emojiSearchOpen) emojiSearchHeight else basePanelHeight + stripHeight
                            emojiPanelView.render(
                                recentEmojis = cachedRecentEmojis,
                                searchQuery = emojiSearchQuery + currentPreedit,
                                isSearchMode = emojiSearchOpen,
                                kaomojiEnabled = true,
                                theme = latestTheme,
                                heightPx = latestHeight,
                                recentProvider = { cachedRecentEmojis }
                            )
                        }
                    }
                }
            }
            ActivePanel.KAOMOJI -> {
                panelHost.visibility = View.VISIBLE
                keyboardCanvasView.visibility = View.GONE
                kaomojiPanelView.render(
                    recentKaomojis = cachedRecentKaomojis,
                    theme = theme,
                    heightPx = basePanelHeight,
                    recentProvider = { cachedRecentKaomojis }
                )
                attachPanelViewIfNeeded(kaomojiPanelView)
                if (!kaomojiRecentsLoaded) {
                    panelLoadJob?.cancel()
                    panelLoadJob = serviceScope.launch {
                        val recent = withContext(Dispatchers.IO) {
                            app.database.emojiUsageDao().getRecent(isKaomoji = true)
                        }
                        cachedRecentKaomojis = recent
                        kaomojiRecentsLoaded = true
                        if (activePanel == ActivePanel.KAOMOJI) {
                            val latestTheme = resolvedTheme ?: return@launch
                            kaomojiPanelView.render(
                                recentKaomojis = cachedRecentKaomojis,
                                theme = latestTheme,
                                heightPx = basePanelHeight,
                                recentProvider = { cachedRecentKaomojis }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun renderWebSearchBar() {
        val theme = resolvedTheme ?: return
        if (webSearchOpen) {
            webSearchBarView.visibility = View.VISIBLE
            webSearchBarView.render(
                query = webSearchQuery,
                composing = currentPreedit,
                engineLabel = settings.searchEnginePreset.label,
                theme = theme
            )
        } else {
            webSearchBarView.visibility = View.GONE
        }
    }

    private fun closeWebSearch() {
        webSearchOpen = false
        webSearchQuery = ""
        resetEngineComposing()
        renderWebSearchBar()
        refreshKeyboardGrid()
    }

    private fun launchExternalWebSearch(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return
        val encoded = URLEncoder.encode(query, "UTF-8")
        val template = if (settings.searchEnginePreset == SearchEnginePreset.CUSTOM) {
            SettingsRepository.sanitizeSearchUrlTemplate(settings.customSearchUrlTemplate)
        } else {
            settings.searchEnginePreset.urlTemplate
        }
        val url = if (template.contains("%s")) template.replace("%s", encoded) else "$template$encoded"
        if (!SettingsRepository.isValidWebSearchUrl(url)) {
            Toast.makeText(this, "無効な検索URLのため開けませんでした（http/https のみ対応）", Toast.LENGTH_SHORT).show()
            closeWebSearch()
            return
        }
        val uri = Uri.parse(url)
        try {
            val customTabs = CustomTabsIntent.Builder().build()
            customTabs.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            customTabs.launchUrl(this, uri)
        } catch (_: Throwable) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Throwable) {
            }
        }
        closeWebSearch()
    }

    private fun openSettingsScreen(route: String? = null) {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (route != null) putExtra(SettingsActivity.EXTRA_INITIAL_ROUTE, route)
        }
        startActivity(intent)
    }

    private fun handleToolbarAction(action: ToolbarActionId) {
        flushPendingEnterCommitBeforeNextInput()
        // Close All Tools panel automatically when selecting any non-panel action
        if (activePanel == ActivePanel.ALL_TOOLS) {
            activePanel = ActivePanel.KEYBOARD
        }
        when (action) {
            ToolbarActionId.LIVE_CONVERSION -> {
                val next = !settings.liveConversionEnabled
                settings = settings.copy(liveConversionEnabled = next)
                triggerHaptic(false)
                if (currentPreedit.isNotEmpty() && convertCyclePos < 0) {
                    syncLiveConversionDisplay()
                }
                showPanel(ActivePanel.KEYBOARD)
                Toast.makeText(
                    this,
                    if (next) "ライブ変換: ON" else "ライブ変換: OFF",
                    Toast.LENGTH_SHORT
                ).show()
                serviceScope.launch {
                    app.settingsRepository.update { it.copy(liveConversionEnabled = next) }
                }
            }
            ToolbarActionId.LIVE_EDITOR_MIRROR -> {
                val currentlyActive = settings.liveConversionEnabled && settings.liveConversionMirrorToEditor
                val next = !currentlyActive
                val nextLive = if (next) true else settings.liveConversionEnabled
                settings = settings.copy(
                    liveConversionMirrorToEditor = next,
                    liveConversionEnabled = nextLive
                )
                triggerHaptic(false)
                if (currentPreedit.isNotEmpty() && convertCyclePos < 0) {
                    syncLiveConversionDisplay()
                }
                showPanel(ActivePanel.KEYBOARD)
                Toast.makeText(
                    this,
                    if (next) "直接反映（入力欄反映）: ON" else "直接反映（入力欄反映）: OFF（入力欄はひらがな）",
                    Toast.LENGTH_SHORT
                ).show()
                serviceScope.launch {
                    app.settingsRepository.update {
                        it.copy(
                            liveConversionMirrorToEditor = next,
                            liveConversionEnabled = if (next) true else it.liveConversionEnabled
                        )
                    }
                }
            }
            ToolbarActionId.PRIVATE_MODE -> {
                val next = !settings.privateModeEnabled
                settings = settings.copy(privateModeEnabled = next)
                app.clipboardMonitor.suppressCaptureForPasswordField = isEffectivelyPrivate()
                if (next) {
                    cancelPendingAiConversion()
                }
                configureActiveEngine()
                triggerHaptic(false)
                showPanel(ActivePanel.KEYBOARD)
                Toast.makeText(
                    this,
                    if (next) "プライベートモード: ON（学習・履歴を一時停止）" else "プライベートモード: OFF",
                    Toast.LENGTH_SHORT
                ).show()
                serviceScope.launch {
                    app.settingsRepository.update { it.copy(privateModeEnabled = next) }
                }
            }
            ToolbarActionId.CLIPBOARD -> showPanel(if (activePanel == ActivePanel.CLIPBOARD) ActivePanel.KEYBOARD else ActivePanel.CLIPBOARD)
            ToolbarActionId.SNIPPETS -> showPanel(if (activePanel == ActivePanel.SNIPPETS) ActivePanel.KEYBOARD else ActivePanel.SNIPPETS)
            ToolbarActionId.TEXT_EDIT -> showPanel(if (activePanel == ActivePanel.TEXT_EDIT) ActivePanel.KEYBOARD else ActivePanel.TEXT_EDIT)
            ToolbarActionId.EMOJI -> showPanel(if (activePanel == ActivePanel.EMOJI) ActivePanel.KEYBOARD else ActivePanel.EMOJI)
            ToolbarActionId.KAOMOJI -> showPanel(if (activePanel == ActivePanel.KAOMOJI) ActivePanel.KEYBOARD else ActivePanel.KAOMOJI)
            ToolbarActionId.WEB_SEARCH -> {
                if (!webSearchOpen) {
                    // Finalize any active host-editor composing span BEFORE entering Web Search mode
                    commitComposingWithMirrorFallback()
                }
                webSearchOpen = !webSearchOpen
                webSearchQuery = ""
                resetEngineComposing()
                showPanel(ActivePanel.KEYBOARD)
                renderWebSearchBar()
                refreshKeyboardGrid()
            }
            ToolbarActionId.ONE_HANDED -> {
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.LAYOUT_SWITCH -> {
                commitComposingWithMirrorFallback()
                val toggledLayout: JapaneseKeyboardLayout? = when (inputMode) {
                    KeyboardInputMode.JA_12KEY -> JapaneseKeyboardLayout.QWERTY_ROMAJI
                    KeyboardInputMode.JA_QWERTY -> JapaneseKeyboardLayout.TWELVE_KEY
                    else -> null
                }
                if (toggledLayout != null) {
                    val land = isLandscape
                    settings = if (land) {
                        settings.copy(jaLandscapeLayout = toggledLayout)
                    } else {
                        settings.copy(jaPortraitLayout = toggledLayout)
                    }
                    val targetMode = toggledLayout.toInputMode()
                    inputMode = targetMode
                    lastJapaneseMode = targetMode
                    lastLanguageMode = targetMode
                    shiftState = ShiftState.OFF
                    Toast.makeText(
                        this,
                        "${if (land) "横画面" else "縦画面"}の日本語配列: ${toggledLayout.label}",
                        Toast.LENGTH_SHORT
                    ).show()
                    serviceScope.launch {
                        app.settingsRepository.update {
                            if (land) it.copy(jaLandscapeLayout = toggledLayout)
                            else it.copy(jaPortraitLayout = toggledLayout)
                        }
                    }
                } else {
                    val jaTarget = resolveJapaneseModeForOrientation(
                        isLandscape = isLandscape,
                        portraitLayout = settings.jaPortraitLayout,
                        landscapeLayout = settings.jaLandscapeLayout
                    )
                    inputMode = jaTarget
                    lastJapaneseMode = jaTarget
                    lastLanguageMode = jaTarget
                    shiftState = ShiftState.OFF
                }
                configureActiveEngine()
                showPanel(ActivePanel.KEYBOARD)
                refreshKeyboardGrid()
            }
            ToolbarActionId.SELECT_ALL -> {
                commitComposingWithMirrorFallback()
                icController.performEditShortcut(currentInputConnection, EditShortcut.SELECT_ALL)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.CUT -> {
                commitComposingWithMirrorFallback()
                icController.performEditShortcut(currentInputConnection, EditShortcut.CUT)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.COPY -> {
                commitComposingWithMirrorFallback()
                icController.performEditShortcut(currentInputConnection, EditShortcut.COPY)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.PASTE -> {
                commitComposingWithMirrorFallback()
                icController.performEditShortcut(currentInputConnection, EditShortcut.PASTE)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.FORWARD_DELETE -> {
                commitComposingWithMirrorFallback()
                icController.deleteForwardChar(currentInputConnection, hasSelection = hasKnownEditorSelection())
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.LINE_START -> {
                commitComposingWithMirrorFallback()
                icController.moveLineStart(currentInputConnection)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.LINE_END -> {
                commitComposingWithMirrorFallback()
                icController.moveLineEnd(currentInputConnection)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.TAB_KEY -> {
                commitComposingWithMirrorFallback()
                icController.sendTab(currentInputConnection)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.CURSOR_LEFT -> {
                commitComposingWithMirrorFallback()
                icController.moveCursor(currentInputConnection, -1, 0, editorInfo = currentInputEditorInfo)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.CURSOR_RIGHT -> {
                commitComposingWithMirrorFallback()
                icController.moveCursor(currentInputConnection, 1, 0, editorInfo = currentInputEditorInfo)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.UNDO -> {
                commitComposingWithMirrorFallback()
                icController.performEditShortcut(currentInputConnection, EditShortcut.UNDO)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.REDO -> {
                commitComposingWithMirrorFallback()
                icController.performEditShortcut(currentInputConnection, EditShortcut.REDO)
                showPanel(ActivePanel.KEYBOARD)
            }
            ToolbarActionId.SETTINGS -> {
                showPanel(ActivePanel.KEYBOARD)
                openSettingsScreen()
            }
        }
    }

    private fun isLiveConversionActive(): Boolean {
        if (!settings.liveConversionEnabled) return false
        if (isEffectivelyPrivate() || webSearchOpen || isEmojiSearchActive()) return false
        return inputMode == KeyboardInputMode.JA_12KEY || inputMode == KeyboardInputMode.JA_QWERTY
    }

    private fun isLiveMirrorModeActive(): Boolean {
        return settings.liveConversionMirrorToEditor && isLiveConversionActive()
    }

    private fun cancelPendingMirrorFlush() {
        mirrorFlushJob?.cancel()
        mirrorFlushJob = null
    }

    private fun cancelPendingEnterCommitOnly() {
        pendingEnterCommitJob?.cancel()
        pendingEnterCommitJob = null
        pendingPartialCommitSplit = null
    }

    private fun flushPendingEnterCommitBeforeNextInput() {
        if (pendingEnterCommitJob?.isActive == true) {
            val split = pendingPartialCommitSplit
            cancelPendingEnterCommitOnly()
            if (split != null && currentPreedit == split.prefixReading + split.suffixReading) {
                finalizePartialMirrorCommit(split, selectPrefixFallback(split), prefixAiSuggested = null)
            } else if (currentPreedit.isNotEmpty()) {
                commitComposingWithMirrorFallback(requestFollowUpSuggestions = false)
            }
        }
    }

    private fun recordMirrorSnapshot(reading: String, surface: String) {
        if (reading.length < 2 || surface.isEmpty()) return
        mirrorSnapshots.remove(reading)
        mirrorSnapshots[reading] = surface
        while (mirrorSnapshots.size > 32) {
            val oldestKey = mirrorSnapshots.keys.firstOrNull() ?: break
            mirrorSnapshots.remove(oldestKey)
        }
    }

    private fun clearMirrorTracking() {
        mirrorSnapshots.clear()
        mirrorSegments = emptyList()
        lastEditWasBackspace = false
    }

    private fun applyMirroredEditorText(text: String, reading: String) {
        if (currentPreedit != reading || !isLiveMirrorModeActive()) return
        if (convertCyclePos >= 0 || lastPreeditCursor != currentPreedit.length) return
        lastMirroredEditorText = text
        lastMirroredEditorPreedit = reading
        recordMirrorSnapshot(reading, text)
        mirrorSegments = LiveMirrorSegmentHelper.buildRefinedSegments(reading, text, mirrorSnapshots)
        if (text != lastSentComposingText) {
            setEditorComposingText(text)
        }
        updateStrip()
    }

    private fun scheduleOrApplyMirrorToEditor(targetEditorText: String, reading: String) {
        cancelPendingMirrorFlush()
        if (!isLiveMirrorModeActive() || currentPreedit != reading) return
        val settleMs = resolveMirrorEditorSettleMs(
            configuredSettleMs = settings.liveMirrorSettleDelayMs,
            preedit = reading,
            afterBackspace = lastEditWasBackspace
        )
        val elapsedMs = SystemClock.uptimeMillis() - lastComposingEditUptimeMs
        val remainingMs = computeRemainingMirrorDelayMs(settleMs, elapsedMs)
        if (remainingMs <= 0L) {
            applyMirroredEditorText(targetEditorText, reading)
            return
        }
        mirrorFlushJob = serviceScope.launch {
            delay(remainingMs)
            mirrorFlushJob = null
            if (pendingEnterCommitJob?.isActive == true) return@launch
            applyMirroredEditorText(targetEditorText, reading)
        }
    }

    private fun isLiveOverrideAnnotation(annotation: String?): Boolean {
        return annotation == LiveConversionHelper.ANNOTATION_LIVE_LEARNED ||
            annotation == LiveConversionHelper.ANNOTATION_LIVE_USER_DICT
    }

    private fun resolvePreferredLiveUserDict(reading: String): String? {
        if (reading.length < 2) return null
        return UserDictionaryCandidateHelper.findLiveExactMatch(
            preedit = reading,
            userDictEntries = app.engineManager.userDictionarySnapshot(),
            globalEnabled = settings.liveConversionUserDictionaryEnabled
        )
    }

    private fun resolvePreferredLiveLearned(reading: String): String? {
        if (isEffectivelyPrivate() || !settings.learningEnabled || !settings.liveConversionLearningEnabled) return null
        return app.engineManager.learningEngine.getPreferredLiveConversion(
            reading = reading,
            prevContext = lastCommittedContext,
            correctionLearningEnabled = settings.correctionLearningEnabled,
            maxReadingChars = settings.learningMaxReadingChars
        )
    }

    private fun flushPendingTouchCalibrations() {
        if (pendingTouchCalSamples.isEmpty()) return
        val learnHitbox = settings.autoHitboxCalibrationEnabled && !isEffectivelyPrivate()
        val learnAngle = settings.autoFlickAngleCalibrationEnabled && !isEffectivelyPrivate()
        while (pendingTouchCalSamples.isNotEmpty()) {
            val s = pendingTouchCalSamples.removeFirst()
            if (learnHitbox || learnAngle) {
                app.touchCalibrationStore.recordConfirmed12KeySample(
                    groupIndex = s.groupIndex,
                    rawDxDp = s.rawDxDp,
                    rawDyDp = s.rawDyDp,
                    flickAngleErrorDeg = s.flickAngleErrorDeg,
                    learnHitbox = learnHitbox,
                    learnFlickAngle = learnAngle
                )
            }
        }
    }

    private fun recordJapaneseLearning(
        reading: String,
        value: String,
        wasSynthetic: Boolean,
        isEmoji: Boolean,
        aiSuggestedBeforeCommit: String? = lastAiCandidateForPreedit,
        allowCorrection: Boolean = true,
        allowExplicitHiraganaCorrection: Boolean = false,
        isFromUserDictionary: Boolean = false
    ) {
        flushPendingTouchCalibrations()
        val cleanVal = value.trim()
        if (cleanVal.isEmpty()) return
        if (!canLearn()) return
        if (isEmoji) return

        val typoCorrectedReading = lastAiTypoCorrectedReading
        val rawCleanReading = reading.trim()
        // If AI converted using a Mozc spatial typo-corrected reading (e.g. "やんしょん" -> "まんしょん" -> "マンション"),
        // learn under the corrected reading instead of polluting personal learning with the mistyped reading!
        val cleanReading = if (typoCorrectedReading != null &&
            aiSuggestedBeforeCommit == cleanVal &&
            typoCorrectedReading.length == rawCleanReading.length &&
            typoCorrectedReading != rawCleanReading
        ) {
            typoCorrectedReading
        } else {
            rawCleanReading
        }
        if (cleanReading.isNotEmpty() && !isFromUserDictionary) {
            val wasCorrection = allowCorrection &&
                settings.correctionLearningEnabled &&
                LearningEngine.isValidCorrectionTarget(
                    reading = cleanReading,
                    value = cleanVal,
                    aiSuggested = aiSuggestedBeforeCommit,
                    allowExplicitHiragana = allowExplicitHiraganaCorrection
                )
            val recorded = app.engineManager.learningEngine.recordJapaneseConversion(
                reading = cleanReading,
                value = cleanVal,
                prevContext = lastCommittedContext,
                wasCorrection = wasCorrection,
                maxReadingChars = settings.learningMaxReadingChars
            )
            if (recorded && wasSynthetic && cleanVal != cleanReading) {
                // Only feed concise learned words (never long sentences or raw Hiragana) into native Mozc history
                app.engineManager.japanese().addUserHistory(cleanReading, cleanVal)
            }
        }
        val contextChunk = resolveCommitCursorBack(cleanVal).let { back ->
            if (back in 1 until cleanVal.length) cleanVal.dropLast(back) else cleanVal
        }
        lastCommittedContext = LearningEngine.normalizeContextTail(lastCommittedContext + contextChunk)
    }

    private fun recordEnglishLearning(word: String, weight: Int) {
        if (!canLearn()) return
        app.engineManager.learningEngine.recordEnglishWord(word, weight = weight)
    }

    private fun handleCandidateLongClick(candidate: CandidateItem) {
        if (candidate.value.isBlank()) return
        triggerHaptic(strong = true)
        pendingForgetCandidate = candidate
        updateStrip()
    }

    private fun openQuickDictionaryRegister(candidate: CandidateItem) {
        val (prefillReading, prefillWord) = resolveDictionaryPrefill(currentPreedit, candidate)
        pendingForgetCandidate = null
        updateStrip()
        if (prefillWord.isEmpty()) return
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(SettingsActivity.EXTRA_INITIAL_ROUTE, "dictionary")
            putExtra(SettingsActivity.EXTRA_PREFILL_DICT_READING, prefillReading)
            putExtra(SettingsActivity.EXTRA_PREFILL_DICT_WORD, prefillWord)
            putExtra(SettingsActivity.EXTRA_CLOSE_ON_DICT_SAVE, true)
        }
        startActivity(intent)
    }

    private fun confirmForgetCandidate(candidate: CandidateItem) {
        val targetReading = currentPreedit.ifEmpty { candidate.reading }
        val isEnglish = inputMode == KeyboardInputMode.EN_QWERTY
        pendingForgetCandidate = null
        clearConvertCycleState()

        val mozcRefreshed = app.engineManager.forgetCandidate(
            reading = targetReading,
            value = candidate.value,
            isEnglish = isEnglish,
            mozcCandidateId = if (!isEnglish && !candidate.isSynthetic) candidate.id else null,
            suppress = true
        )

        // Rebuild candidate list from Mozc's refreshed result when available so native IDs never desync
        currentCandidates = if (!isEnglish && currentPreedit.isNotEmpty() && mozcRefreshed != null && mozcRefreshed.candidates.isNotEmpty()) {
            buildMergedCandidates(mozcRefreshed.candidates).filterNot { it.value == candidate.value }
        } else {
            currentCandidates.filterNot { it.value == candidate.value }
        }
        if (lastAiDisplayText == candidate.value) {
            lastAiDisplayText = ""
            lastAiDisplayPreedit = ""
        }
        if (lastAiCandidateForPreedit == candidate.value) {
            lastAiCandidateForPreedit = null
        }
        mirrorSnapshots.entries.removeAll { it.value == candidate.value }
        if (lastMirroredEditorText == candidate.value) {
            lastMirroredEditorText = ""
            lastMirroredEditorPreedit = ""
            mirrorSegments = emptyList()
        }
        if (liveConvertedCandidate?.value == candidate.value) {
            syncLiveConversionDisplay()
        } else {
            updateStrip()
        }
        if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
            renderActivePanel()
        }
        Toast.makeText(this, "「${candidate.value}」を学習履歴から削除しました", Toast.LENGTH_SHORT).show()
    }

    private fun setEditorComposingText(text: String) {
        lastSentComposingText = text
        if (!webSearchOpen && !isEmojiSearchActive()) {
            icController.setComposingText(currentInputConnection, text)
        }
    }

    private fun setEditorComposingPreservingCursor(text: String) {
        if (!webSearchOpen && !isEmojiSearchActive() &&
            text.isNotEmpty() &&
            lastPreeditCursor in 0 until text.length &&
            lastComposingStart >= 0
        ) {
            lastSentComposingText = text
            suppressDeselectUntilUptimeMs = SystemClock.uptimeMillis() + 180L
            icController.setComposingTextWithCursor(
                ic = currentInputConnection,
                text = text,
                composingStartInEditor = lastComposingStart,
                cursorInComposing = lastPreeditCursor
            )
        } else {
            setEditorComposingText(text)
        }
    }

    private fun syncLiveConversionDisplay() {
        cancelPendingMirrorFlush()
        cancelPendingEnterCommitOnly()
        val strictTwoTierAi = shouldShowDedicatedAiRow()
        val liveCand = if (isLiveConversionActive() &&
            currentPreedit.isNotEmpty() &&
            (!settings.liveConversionMirrorToEditor || currentPreedit.length >= 2) &&
            lastPreeditCursor == currentPreedit.length
        ) {
            LiveConversionHelper.selectLiveCandidate(
                preedit = currentPreedit,
                candidates = currentCandidates,
                preferAi = settings.aiConversionEnabled,
                previousPreedit = lastLivePreedit,
                previousValue = lastLiveValue,
                preferredCorrectionValue = resolvePreferredLiveLearned(currentPreedit),
                preferredUserDictValue = resolvePreferredLiveUserDict(currentPreedit),
                allowUserDictionaryInNativeFallback = settings.liveConversionUserDictionaryEnabled,
                strictAiOnly = strictTwoTierAi
            )
        } else {
            null
        }
        liveConvertedCandidate = liveCand
        if (liveCand != null && liveCand.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE) {
            lastLivePreedit = currentPreedit
            lastLiveValue = liveCand.value
        } else if (liveCand == null) {
            lastLivePreedit = ""
            lastLiveValue = null
        }
        if (!isLiveMirrorModeActive()) {
            lastMirroredEditorText = ""
            lastMirroredEditorPreedit = ""
            mirrorSegments = emptyList()
        }
        val useMirroredStale = isLiveMirrorModeActive()
        if (useMirroredStale &&
            currentPreedit.length >= 2 &&
            lastPreeditCursor in 0 until currentPreedit.length &&
            lastComposingStart >= 0 &&
            mirrorSegments.isNotEmpty() &&
            mirrorSegments.sumOf { it.reading.length } == currentPreedit.length
        ) {
            val midProjection = LiveMirrorSegmentHelper.projectCursorOnly(mirrorSegments, lastPreeditCursor)
            lastSentComposingText = midProjection.displayText
            suppressDeselectUntilUptimeMs = SystemClock.uptimeMillis() + 180L
            icController.setComposingTextWithCursor(
                ic = currentInputConnection,
                text = midProjection.displayText,
                composingStartInEditor = lastComposingStart,
                cursorInComposing = midProjection.displayCursor
            )
            updateStrip()
            return
        }
        val stalePreview = if (useMirroredStale) {
            lastMirroredEditorText.ifEmpty { lastAiDisplayText }
        } else if (isLiveConversionActive()) {
            lastAiDisplayText
        } else {
            ""
        }
        val stalePreedit = if (useMirroredStale) {
            if (lastMirroredEditorText.isNotEmpty()) lastMirroredEditorPreedit else lastAiDisplayPreedit
        } else if (isLiveConversionActive()) {
            lastAiDisplayPreedit
        } else {
            ""
        }
        val editorDisplay = resolveEditorComposingDisplayText(
            preedit = currentPreedit,
            liveCandidate = liveConvertedCandidate,
            applyLiveToEditor = settings.liveConversionMirrorToEditor,
            aiEnabled = settings.aiConversionEnabled,
            cursorAtEnd = (lastPreeditCursor == currentPreedit.length),
            staleAiPreview = stalePreview,
            staleAiPreedit = stalePreedit
        )
        if (useMirroredStale &&
            liveCand != null &&
            liveCand.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE &&
            (!settings.aiConversionEnabled ||
                liveCand.annotation == "AI" ||
                isLiveOverrideAnnotation(liveCand.annotation)) &&
            editorDisplay != currentPreedit
        ) {
            lastMirroredEditorText = editorDisplay
            lastMirroredEditorPreedit = currentPreedit
            recordMirrorSnapshot(currentPreedit, editorDisplay)
            mirrorSegments = LiveMirrorSegmentHelper.buildRefinedSegments(currentPreedit, editorDisplay, mirrorSnapshots)
        }
        setEditorComposingPreservingCursor(editorDisplay)
        updateStrip()
    }

    private fun performConvertCycle(forceScriptCycle: Boolean = false) {
        if (currentPreedit.isEmpty()) return
        cancelPendingEnterCommitOnly()
        cancelPendingMirrorFlush()
        if (pendingForgetCandidate != null) {
            pendingForgetCandidate = null
        }
        cancelPendingAiConversion()
        liveConvertedCandidate = null
        val useScriptCycle = forceScriptCycle || settings.convertKeyBehavior == ConvertKeyBehavior.SCRIPT_CYCLE
        if (convertCycleSteps.isNotEmpty() && convertCycleReplacesRow1 != useScriptCycle) {
            // Switching between candidate cycling (変換キー) and script cycling (2段目右端ボタン) mid-composing
            convertCycleSteps = emptyList()
            convertCyclePos = -1
            convertCycleTrailingSeg = ""
        }
        val activeSeg = activeConvertCycleSegment()
        val trailingSeg = if (lastPreeditCursor in 1 until currentPreedit.length) {
            currentPreedit.substring(lastPreeditCursor)
        } else {
            ""
        }
        val wasEmpty = convertCycleSteps.isEmpty()
        if (wasEmpty) {
            if (useScriptCycle) {
                convertCycleReplacesRow1 = true
                convertCycleSteps = ConversionCycler.buildCycle(
                    preedit = activeSeg,
                    candidates = currentCandidates,
                    rawRomaji = if (inputMode == KeyboardInputMode.JA_QWERTY && trailingSeg.isEmpty()) rawRomajiBuffer else "",
                    segmentOnly = trailingSeg.isNotEmpty()
                )
            } else {
                val skipAiInRow1 = shouldShowDedicatedAiRow() &&
                    currentCandidates.any { it.annotation == "AI" } &&
                    currentCandidates.any { it.annotation != "AI" }
                val candSteps = ConversionCycler.buildCandidateCycle(
                    candidates = currentCandidates,
                    skipDedicatedAiRow = skipAiInRow1
                )
                if (candSteps.isNotEmpty()) {
                    convertCycleReplacesRow1 = false
                    convertCycleSteps = candSteps
                } else {
                    convertCycleReplacesRow1 = true
                    convertCycleSteps = ConversionCycler.buildCycle(
                        preedit = activeSeg,
                        candidates = currentCandidates,
                        rawRomaji = if (inputMode == KeyboardInputMode.JA_QWERTY && trailingSeg.isEmpty()) rawRomajiBuffer else "",
                        segmentOnly = trailingSeg.isNotEmpty()
                    )
                }
            }
        }
        if (convertCycleSteps.isEmpty()) return

        fun resolveTrailingForStep(step: ConvertCycleStep): String {
            if (trailingSeg.isEmpty()) return ""
            if (convertCycleReplacesRow1) return trailingSeg
            val cand = step.candidateIndex?.let { currentCandidates.getOrNull(it) }
            return if (cand != null && cand.reading == activeSeg && !step.value.endsWith(trailingSeg)) {
                trailingSeg
            } else {
                ""
            }
        }

        if (wasEmpty && convertCyclePos < 0 && convertCycleSteps.size > 1) {
            val firstStep = convertCycleSteps[0]
            val firstStepPreview = firstStep.value + resolveTrailingForStep(firstStep)
            val currentlyDisplayed = when {
                webSearchOpen || isEmojiSearchActive() -> currentPreedit
                else -> lastSentComposingText.ifEmpty { currentPreedit }
            }
            // If editor already shows steps[0] (e.g. Hiragana in script mode, or mirrored top candidate in candidate mode),
            // advance directly to steps[1] on the first tap so the user gets immediate visual progression.
            convertCyclePos = if (currentlyDisplayed == firstStepPreview) 1 else 0
        } else {
            convertCyclePos = (convertCyclePos + 1) % convertCycleSteps.size
        }
        val step = convertCycleSteps[convertCyclePos]
        val stepTrailing = resolveTrailingForStep(step)
        focusedCandidateIndex = if (convertCycleReplacesRow1) convertCyclePos else (step.candidateIndex ?: -1)
        convertCycleTrailingSeg = stepTrailing
        val previewValue = step.value + stepTrailing
        when {
            webSearchOpen -> {
                webSearchBarView.render(webSearchQuery, previewValue, settings.searchEnginePreset.label, resolvedTheme ?: return)
            }
            isEmojiSearchActive() -> {
                renderActivePanel()
            }
            else -> {
                setEditorComposingText(previewValue)
            }
        }
        updateStrip()
        if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
            renderActivePanel()
        }
    }

    private fun clearConvertCycleState() {
        focusedCandidateIndex = -1
        convertCycleSteps = emptyList()
        convertCyclePos = -1
        convertCycleTrailingSeg = ""
        convertCycleReplacesRow1 = false
    }

    private fun cancelPendingAiConversion() {
        cancelPendingMirrorFlush()
        aiConversionJob?.cancel()
        aiConversionJob = null
        aiJobPreedit = ""
        aiJobBypassDebounce = null
        aiJobResultDeferred?.complete(null)
        aiJobResultDeferred = null
        app.zenzaiAiEngine.cancelInFlight()
    }

    private fun scheduleAiConversionIfEligible(
        targetPreedit: String,
        forceImmediate: Boolean = false,
        allowMidCursor: Boolean = false
    ): CompletableDeferred<String?>? {
        if (!settings.aiConversionEnabled) return null
        if (isEffectivelyPrivate() || webSearchOpen || isEmojiSearchActive()) return null
        if (inputMode != KeyboardInputMode.JA_12KEY && inputMode != KeyboardInputMode.JA_QWERTY) return null
        if (targetPreedit.length < 2) return null
        // Skip wasted AI inference while mid-syllable consonant is still pending in JA_QWERTY (e.g. "きょうk")
        if (inputMode == KeyboardInputMode.JA_QWERTY &&
            ZenzaiPromptFormatter.hasPendingNonNRomajiSuffix(targetPreedit)
        ) {
            return null
        }
        // Do not run background AI conversion while the user is actively editing mid-word,
        // unless Enter explicitly requests immediate full-sentence conversion (`allowMidCursor = true`).
        if (!allowMidCursor && lastPreeditCursor != targetPreedit.length) return null
        if (!app.zenzaiAiEngine.isReady()) return null

        val hasLearnedPref = resolvePreferredLiveUserDict(targetPreedit) != null ||
            resolvePreferredLiveLearned(targetPreedit) != null
        val aiInputReading = resolveAiInputReading(
            rawPreedit = targetPreedit,
            candidates = currentCandidates,
            spatialTypoCorrectionEnabled = settings.spatialTypoCorrectionEnabled,
            hasLearnedPreference = hasLearnedPref
        )
        val activeAmbiguousSlots = if (settings.experimentalUnifiedModifierAiJudgeEnabled) {
            UnifiedKanaDisambiguator.pruneInvalidSlots(unifiedAmbiguousSlots, targetPreedit)
            unifiedAmbiguousSlots.toList()
        } else {
            emptyList()
        }
        val aiCandidateReadings = if (activeAmbiguousSlots.isNotEmpty()) {
            UnifiedKanaDisambiguator.generateCandidateReadings(targetPreedit, activeAmbiguousSlots, maxReadings = 4)
        } else {
            listOf(aiInputReading)
        }
        val generation = app.zenzaiAiEngine.cancelInFlight()
        val promptFormat = settings.aiPromptFormat
        val maxCtxChars = settings.aiContextMaxChars
        val mirrorActive = isLiveMirrorModeActive()
        val debounceMs = if (forceImmediate) {
            0L
        } else {
            resolveAiDebounceMs(
                configuredDebounceMs = settings.aiDebounceMs,
                mirrorModeActive = mirrorActive,
                preedit = targetPreedit,
                afterBackspace = lastEditWasBackspace
            )
        }

        val bypassSignal = CompletableDeferred<Unit>()
        val resultDeferred = CompletableDeferred<String?>()
        aiJobPreedit = targetPreedit
        aiJobBypassDebounce = bypassSignal
        aiJobResultDeferred = resultDeferred

        aiConversionJob = serviceScope.launch {
            try {
                if (debounceMs > 0L) {
                    // Wait for debounceMs, or wake up immediately (0ms) when Enter commits in mirror mode
                    withTimeoutOrNull(debounceMs) {
                        bypassSignal.await()
                    }
                }
                if (currentPreedit != targetPreedit || (!allowMidCursor && lastPreeditCursor in 1 until targetPreedit.length)) {
                    resultDeferred.complete(null)
                    return@launch
                }
                // Read leftContext AFTER debounce so fast typing pays ZERO Binder IPC overhead;
                // skip IPC completely when using V1 prompt format or 0 context chars.
                val leftContext = if (promptFormat == ZenzaiPromptFormat.V1 || maxCtxChars <= 0) {
                    ""
                } else {
                    icController.getCommittedTextBeforeComposing(
                        ic = currentInputConnection,
                        composingText = lastSentComposingText.ifEmpty { targetPreedit },
                        maxChars = maxCtxChars,
                        secondaryComposingText = targetPreedit
                    )
                }
                val aiWinningReading: String
                val aiOutput: String?
                val aiRunnerUpOutput: String?
                if (aiCandidateReadings.size > 1) {
                    val userDict = app.engineManager.userDictionarySnapshot()
                    val variants = ArrayList<UnifiedKanaDisambiguator.EvaluatedAiVariant>(aiCandidateReadings.size)
                    for (candReading in aiCandidateReadings) {
                        val out = app.zenzaiAiEngine.convert(
                            preedit = candReading,
                            leftContext = leftContext,
                            format = promptFormat,
                            maxContextChars = maxCtxChars,
                            generation = generation
                        )
                        if (out == null) {
                            if (currentPreedit != targetPreedit) break
                            continue
                        }
                        val knownDict = JapaneseEnglishCandidateHelper.hasExactKnownReading(candReading) ||
                            UserDictionaryCandidateHelper.hasExactReading(candReading, userDict)
                        val learnedPref = !isEffectivelyPrivate() &&
                            resolvePreferredLiveLearned(candReading) != null
                        variants += UnifiedKanaDisambiguator.EvaluatedAiVariant(
                            reading = candReading,
                            output = out,
                            isKnownDictionary = knownDict,
                            hasLearnedPreference = learnedPref
                        )
                    }
                    val picked = UnifiedKanaDisambiguator.selectBestAiConversion(targetPreedit, variants)
                    aiWinningReading = picked?.bestReading ?: aiInputReading
                    aiOutput = picked?.bestOutput
                    aiRunnerUpOutput = picked?.runnerUpOutput
                } else {
                    aiWinningReading = aiInputReading
                    aiOutput = app.zenzaiAiEngine.convert(
                        preedit = aiInputReading,
                        leftContext = leftContext,
                        format = promptFormat,
                        maxContextChars = maxCtxChars,
                        generation = generation
                    )
                    aiRunnerUpOutput = null
                }
                if (isActive && currentPreedit == targetPreedit && aiJobPreedit == targetPreedit) {
                    lastAiEvaluatedPreedit = targetPreedit
                }
                if (aiOutput == null || currentPreedit != targetPreedit || convertCyclePos >= 0 ||
                    (!allowMidCursor && lastPreeditCursor in 1 until targetPreedit.length)
                ) {
                    if (isActive && currentPreedit == targetPreedit) {
                        updateStrip()
                    }
                    resultDeferred.complete(null)
                    return@launch
                }
                lastAiTypoCorrectedReading = if (aiWinningReading != targetPreedit) aiWinningReading else null
                mergeAiCandidate(
                    aiValue = aiOutput,
                    reading = targetPreedit,
                    allowMidCursor = allowMidCursor,
                    runnerUpValue = aiRunnerUpOutput
                )
                resultDeferred.complete(aiOutput)
            } finally {
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(null)
                }
            }
        }
        return resultDeferred
    }

    private fun mergeAiCandidate(
        aiValue: String,
        reading: String,
        allowMidCursor: Boolean = false,
        runnerUpValue: String? = null
    ) {
        if (aiValue.isBlank()) return
        // Respect user suppression: never surface or live-convert a candidate the user explicitly forgot
        if (!isEffectivelyPrivate() && app.engineManager.learningEngine.isSuppressed(reading, aiValue)) {
            return
        }
        // Preserve native Mozc candidate ID when AI matches an existing native candidate so Undo & Mozc history work
        val existingNative = currentCandidates.firstOrNull { !it.isSynthetic && it.value == aiValue }
        val filtered = currentCandidates.filterNot { it.value == aiValue || (!runnerUpValue.isNullOrBlank() && it.value == runnerUpValue) }
        val aiItem = existingNative?.copy(annotation = "AI") ?: CandidateItem(
            id = -30000,
            value = aiValue,
            reading = reading,
            annotation = "AI",
            isSynthetic = true
        )
        val insertIdx = if (settings.aiCandidateInsertTop) 0 else minOf(1, filtered.size)
        val updated = ArrayList<CandidateItem>(filtered.size + 2)
        updated.addAll(filtered.subList(0, insertIdx))
        updated.add(aiItem)
        if (!runnerUpValue.isNullOrBlank() &&
            runnerUpValue != aiValue &&
            (isEffectivelyPrivate() || !app.engineManager.learningEngine.isSuppressed(reading, runnerUpValue))
        ) {
            updated.add(
                CandidateItem(
                    id = -30002,
                    value = runnerUpValue,
                    reading = reading,
                    annotation = "AI候補",
                    isSynthetic = true
                )
            )
        }
        updated.addAll(filtered.subList(insertIdx, filtered.size))
        val reranked = if (!isEffectivelyPrivate()) {
            app.engineManager.learningEngine.rerankJapaneseCandidates(
                preedit = reading,
                prevContext = lastCommittedContext,
                baseCandidates = updated,
                correctionLearningEnabled = settings.correctionLearningEnabled
            )
        } else {
            updated
        }
        currentCandidates = reranked
        val keptAiItem = reranked.firstOrNull { it.value == aiValue }
        if (keptAiItem == null) {
            updateStrip()
            return
        }
        lastAiCandidateForPreedit = aiValue
        val strictTwoTierAi = shouldShowDedicatedAiRow()
        val preferredUserDict = resolvePreferredLiveUserDict(reading)
        val preferredLearned = if (preferredUserDict == null) resolvePreferredLiveLearned(reading) else null
        val hasLearnedOverride = preferredLearned != null &&
            (preferredLearned != reading || reading.length <= LearningEngine.SHORT_STANDALONE_MAX_CHARS) &&
            !LiveConversionHelper.looksLikeForwardPrediction(reading, preferredLearned)
        lastAiDisplayText = when {
            preferredUserDict != null -> preferredUserDict
            hasLearnedOverride -> preferredLearned!!
            else -> keptAiItem.value
        }
        lastAiDisplayPreedit = reading

        if (isLiveConversionActive() &&
            currentPreedit == reading &&
            convertCyclePos < 0 &&
            (allowMidCursor || lastPreeditCursor == currentPreedit.length)
        ) {
            if (preferredUserDict != null) {
                val matched = reranked.firstOrNull {
                    it.value == preferredUserDict && (it.reading.isEmpty() || it.reading == reading)
                }
                val userDictCand = matched?.copy(
                    annotation = LiveConversionHelper.ANNOTATION_LIVE_USER_DICT,
                    isFromUserDictionary = true
                ) ?: CandidateItem(
                    id = -33500,
                    value = preferredUserDict,
                    reading = reading,
                    annotation = LiveConversionHelper.ANNOTATION_LIVE_USER_DICT,
                    isFromUserDictionary = true,
                    isSynthetic = true
                )
                liveConvertedCandidate = userDictCand
                lastLivePreedit = reading
                lastLiveValue = userDictCand.value
            } else if (hasLearnedOverride) {
                val learnedVal = preferredLearned!!
                val matched = reranked.firstOrNull {
                    it.value == learnedVal && (it.reading.isEmpty() || it.reading == reading)
                }
                val learnedCand = matched?.copy(annotation = LiveConversionHelper.ANNOTATION_LIVE_LEARNED)
                    ?: CandidateItem(
                        id = -34000,
                        value = learnedVal,
                        reading = reading,
                        annotation = LiveConversionHelper.ANNOTATION_LIVE_LEARNED,
                        isSynthetic = true
                    )
                liveConvertedCandidate = learnedCand
                lastLivePreedit = reading
                lastLiveValue = learnedCand.value
            } else if (strictTwoTierAi) {
                // Two-tier dedicated AI row mode: Live Conversion commits ONLY the confirmed AI
                // text (never a lower-row Mozc/prediction candidate).
                liveConvertedCandidate = keptAiItem
                lastLivePreedit = reading
                lastLiveValue = keptAiItem.value
            } else {
                val currentLive = liveConvertedCandidate
                if (currentLive != null && !currentLive.isSynthetic && currentLive.value == keptAiItem.value) {
                    lastLivePreedit = reading
                    lastLiveValue = currentLive.value
                } else {
                    liveConvertedCandidate = keptAiItem
                    lastLivePreedit = reading
                    lastLiveValue = keptAiItem.value
                }
            }
            // Reflect finalized live conversion into the host editor composing span:
            // - When Mirror ON: decouple editor update via settle delay (0ms on punctuation or when
            //   inference already elapsed >= settleMs; deferred on blazing-fast models like zenz-v3.5
            //   or learned-word matches to eliminate mid-word flicker!).
            // - When Mirror OFF: behavior stays 100% unchanged (editor remains Hiragana).
            val editorDisplay = resolveEditorComposingDisplayText(
                preedit = currentPreedit,
                liveCandidate = liveConvertedCandidate,
                applyLiveToEditor = settings.liveConversionMirrorToEditor,
                aiEnabled = settings.aiConversionEnabled,
                cursorAtEnd = (lastPreeditCursor == currentPreedit.length),
                staleAiPreview = if (isLiveMirrorModeActive()) lastMirroredEditorText else lastAiDisplayText,
                staleAiPreedit = if (isLiveMirrorModeActive()) lastMirroredEditorPreedit else lastAiDisplayPreedit
            )
            if (isLiveMirrorModeActive()) {
                if (pendingEnterCommitJob?.isActive != true && lastPreeditCursor == currentPreedit.length) {
                    scheduleOrApplyMirrorToEditor(editorDisplay, reading)
                }
            } else if (editorDisplay != lastSentComposingText) {
                setEditorComposingText(editorDisplay)
            }
        }

        updateStrip()
        if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
            renderActivePanel()
        }
    }

    private fun recomposeTrailingRemainder(remainder: String, committedText: String): EngineResult {
        app.engineManager.japanese().resetContext()
        var latest = EngineResult()
        for (ch in remainder) {
            latest = app.engineManager.japanese().inputText(
                text = ch.toString(),
                isToggleTap = false,
                keyCodeHint = null
            )
        }
        val finalPreedit = latest.preedit.ifEmpty { remainder }
        val finalCursor = if (latest.preedit.isNotEmpty()) latest.cursor else finalPreedit.length
        return latest.copy(
            preedit = finalPreedit,
            cursor = finalCursor,
            committedText = committedText
        )
    }

    private fun handleCandidateSelected(candidate: CandidateItem) {
        cancelPendingEnterCommitOnly()
        cancelPendingMirrorFlush()
        val prevPreedit = currentPreedit
        val prevCursor = lastPreeditCursor
        val hasExplicitCursorSplit = prevCursor in 1 until prevPreedit.length
        // If user tapped a full-preedit candidate (e.g. AI or full-reading synthetic) even while
        // cursor was split mid-word, do NOT re-append trailingRemainder and duplicate the ending!
        val isFullPreeditSynthetic = candidate.isSynthetic &&
            candidate.reading == prevPreedit &&
            prevPreedit.isNotEmpty()
        val trailingRemainder = if (isFullPreeditSynthetic) {
            ""
        } else {
            computeTrailingRemainder(prevPreedit, prevCursor, candidate.reading)
        }
        val isPartialSelection = trailingRemainder.isNotEmpty() && !candidate.value.endsWith(trailingRemainder)
        val isForwardPrediction = prevPreedit.isNotEmpty() &&
            candidate.reading.isNotEmpty() &&
            candidate.reading != prevPreedit &&
            !isPartialSelection
        val activeReading = when {
            isPartialSelection && prevCursor in 1 until prevPreedit.length -> prevPreedit.substring(0, prevCursor)
            isPartialSelection && candidate.reading.isNotEmpty() -> candidate.reading
            isForwardPrediction -> candidate.reading
            else -> prevPreedit.ifEmpty { candidate.reading }
        }
        val prevLiveCand = liveConvertedCandidate
        val overriddenLiveLearnedValue = when {
            isPartialSelection || isForwardPrediction ||
                candidate.annotation == "emoji" || candidate.annotation.contains("絵文字") -> null
            prevLiveCand != null &&
                prevLiveCand.annotation == LiveConversionHelper.ANNOTATION_LIVE_LEARNED &&
                candidate.value != prevLiveCand.value -> prevLiveCand.value
            prevLiveCand == null && isConvertCycling() ->
                resolvePreferredLiveLearned(activeReading)?.takeIf { it != candidate.value }
            else -> null
        }
        if (overriddenLiveLearnedValue != null && canLearn()) {
            app.engineManager.learningEngine.recordLiveOverride(
                reading = activeReading,
                overriddenValue = overriddenLiveLearnedValue
            )
        }
        val explicitShortHiraganaInLive = isLiveConversionActive() &&
            !isPartialSelection &&
            !isForwardPrediction &&
            activeReading.length in 2..LearningEngine.SHORT_STANDALONE_MAX_CHARS &&
            candidate.value == activeReading
        val aiSuggested = overriddenLiveLearnedValue
            ?: lastAiCandidateForPreedit
            ?: if (explicitShortHiraganaInLive) EXPLICIT_HIRAGANA_LIVE_SENTINEL else null
        pendingForgetCandidate = null
        clearConvertCycleState()
        cancelPendingAiConversion()
        liveConvertedCandidate = null
        lastLivePreedit = ""
        lastLiveValue = null
        lastAiDisplayText = ""
        lastAiDisplayPreedit = ""
        lastAiCandidateForPreedit = null
        rawRomajiBuffer = ""
        if (candidate.isSynthetic) {
            if (inputMode == KeyboardInputMode.EN_QWERTY) {
                if (candidate.annotation == "emoji") {
                    recordEmojiUsage(candidate.value, isKaomoji = false)
                    commitTextOutput(candidate.value)
                    resetEngineComposing()
                } else {
                    val res = app.engineManager.englishEngine.commitCandidate(
                        candidateValue = candidate.value,
                        appendSpace = settings.englishAutoSpaceAfterWord && !webSearchOpen && !isEmojiSearchActive(),
                        incognito = candidate.isFromUserDictionary || !canLearn()
                    )
                    if (!candidate.isFromUserDictionary) {
                        recordEnglishLearning(candidate.value, weight = 2)
                    }
                    applyEngineResult(res)
                    updateAutoCapitalize()
                }
                if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
                    showPanel(ActivePanel.KEYBOARD)
                }
                return
            }
            // Synthesized candidate (AI, learned, proper noun, or offline emoji candidate)
            if (candidate.annotation == "emoji") {
                recordEmojiUsage(candidate.value, isKaomoji = false)
            } else {
                recordJapaneseLearning(
                    reading = activeReading,
                    value = candidate.value,
                    wasSynthetic = true,
                    isEmoji = false,
                    aiSuggestedBeforeCommit = aiSuggested,
                    allowCorrection = !isForwardPrediction && !isPartialSelection,
                    allowExplicitHiraganaCorrection = !isForwardPrediction && !isPartialSelection,
                    isFromUserDictionary = candidate.isFromUserDictionary ||
                        candidate.annotation == LiveConversionHelper.ANNOTATION_LIVE_USER_DICT
                )
            }
            if (isPartialSelection) {
                val partialRes = recomposeTrailingRemainder(trailingRemainder, candidate.value)
                applyEngineResult(partialRes)
            } else {
                commitTextOutput(candidate.value)
                resetEngineComposing()
                requestZeroQueryIfIdle(justCommitted = candidate.value)
            }
            if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
                showPanel(ActivePanel.KEYBOARD)
            }
            return
        }

        if (inputMode == KeyboardInputMode.EN_QWERTY) {
            val res = app.engineManager.englishEngine.commitCandidate(
                candidateValue = candidate.value,
                appendSpace = settings.englishAutoSpaceAfterWord && !webSearchOpen && !isEmojiSearchActive(),
                incognito = !canLearn()
            )
            recordEnglishLearning(candidate.value, weight = 2)
            applyEngineResult(res)
            updateAutoCapitalize()
        } else {
            val res = app.engineManager.japanese().commitCandidate(candidate.id)
            val committedVal = res.committedText?.ifBlank { candidate.value } ?: candidate.value
            recordJapaneseLearning(
                reading = activeReading,
                value = committedVal,
                wasSynthetic = false,
                isEmoji = candidate.annotation.contains("絵文字"),
                aiSuggestedBeforeCommit = aiSuggested,
                allowCorrection = !isForwardPrediction && !isPartialSelection,
                allowExplicitHiraganaCorrection = !isForwardPrediction && !isPartialSelection,
                isFromUserDictionary = candidate.isFromUserDictionary
            )
            val shouldRecoverRemainder = shouldRecoverTrailingRemainder(
                hasExplicitCursorSplit = hasExplicitCursorSplit,
                isSyntheticCandidate = false,
                isNativeMozcActive = app.engineManager.status().isNativeMozcActive,
                mozcReturnedPreedit = res.preedit,
                committedText = committedVal,
                trailingRemainder = trailingRemainder
            )
            when {
                res.preedit.isNotEmpty() -> {
                    // Mozc natively kept the trailing preedit (e.g. "くりぼっち" -> "クリ" + composing "ぼっち")
                    val normalizedRes = if (res.committedText.isNullOrEmpty()) {
                        res.copy(committedText = candidate.value)
                    } else {
                        res
                    }
                    applyEngineResult(normalizedRes)
                }
                shouldRecoverRemainder -> {
                    // Explicit cursor split ("くり|ぼっち") or fallback engine: preserve trailing chars cleanly!
                    val recovered = recomposeTrailingRemainder(trailingRemainder, committedVal)
                    applyEngineResult(recovered)
                }
                res.committedText.isNullOrEmpty() -> {
                    // Critical safeguard: if Mozc NWP / zero-query SUBMIT_CANDIDATE returned empty Result,
                    // commit the tapped candidate value directly so predictions NEVER silently fail!
                    commitTextOutput(candidate.value)
                    resetEngineComposing()
                    requestZeroQueryIfIdle(justCommitted = candidate.value)
                }
                else -> {
                    applyEngineResult(res)
                    // Only request explicit NWP if Mozc did not already return follow-up predictions
                    if (res.candidates.isEmpty()) {
                        requestZeroQueryIfIdle(justCommitted = res.committedText)
                    }
                }
            }
        }
        if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
            showPanel(ActivePanel.KEYBOARD)
        }
    }

    /**
     * Commits active 変換 selection (Katakana/Hiragana/Romaji or Mozc candidate) before typing next character.
     */
    private fun commitFocusedCandidateIfCycling(requestFollowUpSuggestions: Boolean = false) {
        if (convertCyclePos !in convertCycleSteps.indices) return
        val step = convertCycleSteps[convertCyclePos]
        val prevPreedit = currentPreedit
        val prevCursor = lastPreeditCursor
        val hasExplicitCursorSplit = prevCursor in 1 until prevPreedit.length
        val idx = step.candidateIndex
        val cand = if (idx != null && idx in currentCandidates.indices) currentCandidates[idx] else null
        val isEmojiCand = cand?.annotation == "emoji" || cand?.annotation?.contains("絵文字") == true
        val trailingRemainder = computeTrailingRemainder(prevPreedit, prevCursor, cand?.reading.orEmpty())
        val isPartialSelection = trailingRemainder.isNotEmpty() && !step.value.endsWith(trailingRemainder)
        val activeReading = when {
            hasExplicitCursorSplit -> prevPreedit.substring(0, prevCursor)
            isPartialSelection && !cand?.reading.isNullOrEmpty() -> cand!!.reading
            else -> prevPreedit
        }
        val activeLearnedLive = if (!isPartialSelection && !isEmojiCand) {
            resolvePreferredLiveLearned(activeReading)?.takeIf { it != step.value }
        } else {
            null
        }
        if (activeLearnedLive != null && canLearn()) {
            app.engineManager.learningEngine.recordLiveOverride(
                reading = activeReading,
                overriddenValue = activeLearnedLive
            )
        }
        val explicitShortHiraganaCycle = isLiveConversionActive() &&
            !isPartialSelection &&
            activeReading.length in 2..LearningEngine.SHORT_STANDALONE_MAX_CHARS &&
            step.value == activeReading
        val aiSuggested = activeLearnedLive
            ?: lastAiCandidateForPreedit
            ?: if (explicitShortHiraganaCycle) EXPLICIT_HIRAGANA_LIVE_SENTINEL else null
        pendingForgetCandidate = null
        clearConvertCycleState()
        liveConvertedCandidate = null
        lastLivePreedit = ""
        lastLiveValue = null
        lastAiCandidateForPreedit = null
        if (cand != null && !cand.isSynthetic) {
            val res = app.engineManager.japanese().commitCandidate(cand.id)
            val committedVal = res.committedText?.ifBlank { step.value } ?: step.value
            recordJapaneseLearning(
                reading = activeReading,
                value = committedVal,
                wasSynthetic = false,
                isEmoji = isEmojiCand,
                aiSuggestedBeforeCommit = aiSuggested,
                allowCorrection = !isPartialSelection,
                allowExplicitHiraganaCorrection = !isPartialSelection
            )
            val shouldRecoverRemainder = shouldRecoverTrailingRemainder(
                hasExplicitCursorSplit = hasExplicitCursorSplit,
                isSyntheticCandidate = false,
                isNativeMozcActive = app.engineManager.status().isNativeMozcActive,
                mozcReturnedPreedit = res.preedit,
                committedText = committedVal,
                trailingRemainder = trailingRemainder
            )
            when {
                res.preedit.isNotEmpty() -> {
                    val normalizedRes = if (res.committedText.isNullOrEmpty()) res.copy(committedText = step.value) else res
                    applyEngineResult(normalizedRes)
                }
                shouldRecoverRemainder -> {
                    applyEngineResult(recomposeTrailingRemainder(trailingRemainder, committedVal))
                }
                res.committedText.isNullOrEmpty() -> {
                    commitTextOutput(step.value)
                    resetEngineComposing()
                    if (requestFollowUpSuggestions) {
                        requestZeroQueryIfIdle(justCommitted = step.value)
                    }
                }
                else -> {
                    applyEngineResult(res)
                    if (requestFollowUpSuggestions && res.candidates.isEmpty()) {
                        requestZeroQueryIfIdle(justCommitted = res.committedText)
                    }
                }
            }
        } else {
            if (isEmojiCand) {
                recordEmojiUsage(step.value, isKaomoji = false)
            } else {
                recordJapaneseLearning(
                    reading = activeReading,
                    value = step.value,
                    wasSynthetic = true,
                    isEmoji = false,
                    aiSuggestedBeforeCommit = aiSuggested,
                    allowCorrection = !isPartialSelection,
                    allowExplicitHiraganaCorrection = !isPartialSelection
                )
            }
            if (isPartialSelection) {
                applyEngineResult(recomposeTrailingRemainder(trailingRemainder, step.value))
            } else {
                commitTextOutput(step.value)
                resetEngineComposing()
                if (requestFollowUpSuggestions) {
                    requestZeroQueryIfIdle(justCommitted = step.value)
                }
            }
        }
    }

    private fun buildMergedCandidates(rawCandidates: List<CandidateItem>): List<CandidateItem> {
        var mergedCandidates = rawCandidates
        val isJapaneseMode = inputMode == KeyboardInputMode.JA_12KEY || inputMode == KeyboardInputMode.JA_QWERTY
        val isEnglishMode = inputMode == KeyboardInputMode.EN_QWERTY
        // Run UserDictionaryCandidateHelper in both Japanese & English modes (even in Private Mode)
        // so registered user-dictionary entries work across JA/EN while 1-char hijacks stay filtered out.
        if ((isJapaneseMode || isEnglishMode) && currentPreedit.isNotEmpty()) {
            mergedCandidates = UserDictionaryCandidateHelper.filterAndRank(
                preedit = currentPreedit,
                candidates = mergedCandidates,
                userDictEntries = app.engineManager.userDictionarySnapshot()
            )
        }
        if (isJapaneseMode && currentPreedit.isNotEmpty()) {
            mergedCandidates = JapaneseNumberCandidateHelper.injectNumberCandidates(
                preedit = currentPreedit,
                baseCandidates = mergedCandidates
            )
        }
        if (settings.jaEnglishCandidatesEnabled && isJapaneseMode && (currentPreedit.isNotEmpty() || rawRomajiBuffer.isNotEmpty())) {
            mergedCandidates = JapaneseEnglishCandidateHelper.injectEnglishAndAlphabetCandidates(
                preedit = currentPreedit,
                rawAscii = if (inputMode == KeyboardInputMode.JA_QWERTY) rawRomajiBuffer else "",
                baseCandidates = mergedCandidates,
                englishEngine = app.engineManager.englishEngine
            )
        }
        if (settings.emojiCandidatesEnabled && currentPreedit.isNotEmpty() && !isEffectivelyPrivate()) {
            mergedCandidates = BracketAndEmojiHelper.injectEmojiCandidates(currentPreedit, mergedCandidates)
        }
        if (isJapaneseMode && currentPreedit.isNotEmpty() && !isEffectivelyPrivate()) {
            mergedCandidates = app.engineManager.learningEngine.rerankJapaneseCandidates(
                preedit = currentPreedit,
                prevContext = lastCommittedContext,
                baseCandidates = mergedCandidates,
                correctionLearningEnabled = settings.correctionLearningEnabled
            )
        }
        return mergedCandidates
    }

    private fun applyEngineResult(
        result: EngineResult,
        fromBackspace: Boolean = false,
        preservedTrailingMirror: PreservedTrailingMirror? = null
    ) {
        mainHandler.removeCallbacks(toggleStopRunnable)
        cancelPendingEnterCommitOnly()
        cancelPendingAiConversion()
        pendingForgetCandidate = null
        val prevPreedit = currentPreedit
        val prevSentComposing = lastSentComposingText
        val committedText = result.committedText.orEmpty()
        val hasCommitted = committedText.isNotEmpty()
        if (result.deletionRangeLength > 0) {
            when {
                webSearchOpen -> {
                    val drop = minOf(result.deletionRangeLength, webSearchQuery.length)
                    if (drop > 0) webSearchQuery = webSearchQuery.dropLast(drop)
                }
                isEmojiSearchActive() -> {
                    val drop = minOf(result.deletionRangeLength, emojiSearchQuery.length)
                    if (drop > 0) emojiSearchQuery = emojiSearchQuery.dropLast(drop)
                }
                else -> {
                    icController.applyDeletionRange(currentInputConnection, result.deletionRangeOffset, result.deletionRangeLength)
                }
            }
        }
        currentPreedit = result.preedit
        lastPreeditCursor = result.cursor.coerceIn(0, currentPreedit.length)
        if (currentPreedit.isNotEmpty()) {
            lastComposingEditUptimeMs = SystemClock.uptimeMillis()
        }
        val mirrorActive = isLiveMirrorModeActive()
        lastEditWasBackspace = fromBackspace && currentPreedit.isNotEmpty() && !hasCommitted
        lastAiCandidateForPreedit = null
        lastAiTypoCorrectedReading = null
        var partialMirrorProjection: PartialMirrorProjection? = null
        if (currentPreedit.isEmpty() || hasCommitted) {
            rawRomajiBuffer = ""
            lastComposingStart = -1
            lastComposingEnd = -1
            liveConvertedCandidate = null
            lastLivePreedit = ""
            lastLiveValue = null
            lastAiDisplayText = ""
            lastAiDisplayPreedit = ""
            lastMirroredEditorText = ""
            lastMirroredEditorPreedit = ""
            lastAiEvaluatedPreedit = ""
            clearMirrorTracking()
            if (preservedTrailingMirror != null &&
                mirrorActive &&
                currentPreedit.isNotEmpty() &&
                preservedTrailingMirror.reading == currentPreedit
            ) {
                mirrorSegments = preservedTrailingMirror.segments
                lastMirroredEditorText = preservedTrailingMirror.displayText
                lastMirroredEditorPreedit = currentPreedit
                if (!preservedTrailingMirror.needsReconversion && currentPreedit.length >= 2) {
                    recordMirrorSnapshot(currentPreedit, preservedTrailingMirror.displayText)
                }
            }
            if (currentPreedit.isEmpty()) {
                lastSentComposingText = ""
            }
        } else if (currentPreedit.length < 2) {
            lastAiDisplayText = ""
            lastAiDisplayPreedit = ""
            lastMirroredEditorText = ""
            lastMirroredEditorPreedit = ""
            mirrorSegments = emptyList()
        } else if (mirrorActive) {
            val activeSegments = when {
                mirrorSegments.isNotEmpty() && mirrorSegments.sumOf { it.reading.length } == prevPreedit.length ->
                    mirrorSegments
                lastMirroredEditorPreedit == prevPreedit && lastMirroredEditorText.isNotEmpty() ->
                    LiveMirrorSegmentHelper.buildRefinedSegments(prevPreedit, lastMirroredEditorText, mirrorSnapshots)
                else -> emptyList()
            }
            if (activeSegments.isNotEmpty() && prevPreedit.isNotEmpty()) {
                val projected = LiveMirrorSegmentHelper.projectEdit(
                    oldPreedit = prevPreedit,
                    oldSegments = activeSegments,
                    newPreedit = currentPreedit,
                    newCursor = lastPreeditCursor,
                    snapshots = mirrorSnapshots
                )
                if (projected.updatedSegments.isNotEmpty()) {
                    partialMirrorProjection = projected
                    mirrorSegments = projected.updatedSegments
                    lastMirroredEditorText = projected.displayText
                    lastMirroredEditorPreedit = currentPreedit
                } else {
                    mirrorSegments = emptyList()
                    lastMirroredEditorText = ""
                    lastMirroredEditorPreedit = ""
                }
            } else if (lastMirroredEditorPreedit.isNotEmpty() && !currentPreedit.startsWith(lastMirroredEditorPreedit)) {
                lastMirroredEditorText = ""
                lastMirroredEditorPreedit = ""
                mirrorSegments = emptyList()
            }
        } else {
            mirrorSegments = emptyList()
            if (lastMirroredEditorPreedit.isNotEmpty() && !currentPreedit.startsWith(lastMirroredEditorPreedit)) {
                lastMirroredEditorText = ""
                lastMirroredEditorPreedit = ""
            }
        }

        currentCandidates = buildMergedCandidates(result.candidates)
        clearConvertCycleState()

        val strictTwoTierAi = shouldShowDedicatedAiRow()
        var liveCand = if (isLiveConversionActive() &&
            currentPreedit.isNotEmpty() &&
            (!settings.liveConversionMirrorToEditor || currentPreedit.length >= 2) &&
            lastPreeditCursor == currentPreedit.length
        ) {
            LiveConversionHelper.selectLiveCandidate(
                preedit = currentPreedit,
                candidates = currentCandidates,
                preferAi = settings.aiConversionEnabled,
                previousPreedit = lastLivePreedit,
                previousValue = lastLiveValue,
                preferredCorrectionValue = resolvePreferredLiveLearned(currentPreedit),
                preferredUserDictValue = resolvePreferredLiveUserDict(currentPreedit),
                allowUserDictionaryInNativeFallback = settings.liveConversionUserDictionaryEnabled,
                strictAiOnly = strictTwoTierAi
            )
        } else {
            null
        }
        var restoredExactSnapshot = false
        if (mirrorActive &&
            liveCand == null &&
            currentPreedit.length >= 2 &&
            lastPreeditCursor == currentPreedit.length
        ) {
            val exactMirrorSurface = when {
                preservedTrailingMirror != null &&
                    preservedTrailingMirror.reading == currentPreedit &&
                    !preservedTrailingMirror.needsReconversion -> preservedTrailingMirror.displayText
                partialMirrorProjection != null && partialMirrorProjection.isFullyConverted ->
                    mirrorSnapshots[currentPreedit]?.takeIf { it == partialMirrorProjection.displayText }
                else -> null
            }
            if (!exactMirrorSurface.isNullOrEmpty() &&
                (isEffectivelyPrivate() || !app.engineManager.learningEngine.isSuppressed(currentPreedit, exactMirrorSurface))
            ) {
                val existingNative = currentCandidates.firstOrNull { !it.isSynthetic && it.value == exactMirrorSurface }
                liveCand = existingNative?.copy(annotation = "AI") ?: CandidateItem(
                    id = -30000,
                    value = exactMirrorSurface,
                    reading = currentPreedit,
                    annotation = "AI",
                    isSynthetic = true
                )
                lastAiCandidateForPreedit = exactMirrorSurface
                lastAiDisplayText = exactMirrorSurface
                lastAiDisplayPreedit = currentPreedit
                lastAiEvaluatedPreedit = currentPreedit
                restoredExactSnapshot = true
            }
        }
        liveConvertedCandidate = liveCand
        val deferredLearnedMirrorValue = if (isLiveMirrorModeActive() &&
            liveCand != null &&
            isLiveOverrideAnnotation(liveCand.annotation) &&
            liveCand.value != currentPreedit
        ) {
            liveCand.value
        } else {
            null
        }
        val isDeferredLearnedMirror = deferredLearnedMirrorValue != null
        if (liveCand != null && liveCand.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE) {
            lastLivePreedit = currentPreedit
            lastLiveValue = liveCand.value
        } else if (currentPreedit.isEmpty()) {
            lastLivePreedit = ""
            lastLiveValue = null
        }

        if (webSearchOpen) {
            if (hasCommitted) {
                webSearchQuery += committedText
            }
            renderWebSearchBar()
        } else if (isEmojiSearchActive()) {
            if (hasCommitted) {
                emojiSearchQuery += committedText
            }
            renderActivePanel()
        } else if (hasCommitted && currentPreedit.isNotEmpty()) {
            // Partial conversion (e.g. "くりぼっち" -> commit "クリ" + keep "ぼっち" composing,
            // or Mirror ON mid-cursor Enter "今日はいい|天気" -> commit "今日はいい" + keep "天気|" composing):
            // Commit + setComposingText MUST happen atomically in one batch edit so the host
            // editor does not emit an intermediate (-1, -1) onUpdateSelection that cancels the tail!
            suppressDeselectUntilUptimeMs = SystemClock.uptimeMillis() + 260L
            val partialComposingDisplay = if (preservedTrailingMirror != null &&
                mirrorActive &&
                preservedTrailingMirror.reading == currentPreedit
            ) {
                if (!isDeferredLearnedMirror && isLiveOverrideAnnotation(liveConvertedCandidate?.annotation)) {
                    liveConvertedCandidate!!.value
                } else {
                    preservedTrailingMirror.displayText
                }
            } else {
                resolveEditorComposingDisplayText(
                    preedit = currentPreedit,
                    liveCandidate = if (isDeferredLearnedMirror) null else liveConvertedCandidate,
                    applyLiveToEditor = settings.liveConversionMirrorToEditor,
                    aiEnabled = settings.aiConversionEnabled,
                    cursorAtEnd = (lastPreeditCursor == currentPreedit.length)
                )
            }
            lastSentComposingText = partialComposingDisplay
            if (isLiveMirrorModeActive() && !settings.aiConversionEnabled && !isDeferredLearnedMirror && partialComposingDisplay != currentPreedit) {
                lastMirroredEditorText = partialComposingDisplay
                lastMirroredEditorPreedit = currentPreedit
            }
            icController.commitAndSetComposing(
                ic = currentInputConnection,
                committedText = committedText,
                composingText = partialComposingDisplay,
                moveCursorBackChars = resolveCommitCursorBack(committedText, result.committedCursorOffset)
            )
            if (deferredLearnedMirrorValue != null) {
                scheduleOrApplyMirrorToEditor(deferredLearnedMirrorValue, currentPreedit)
            }
        } else if (hasCommitted) {
            commitTextOutput(committedText, explicitCursorOffset = result.committedCursorOffset)
            lastSentComposingText = ""
        } else if (currentPreedit.isNotEmpty() && lastPreeditCursor in 0 until currentPreedit.length && lastComposingStart >= 0) {
            val midDisplayText = if (mirrorActive && partialMirrorProjection != null) {
                partialMirrorProjection.displayText
            } else {
                currentPreedit
            }
            val midDisplayCursor = if (mirrorActive && partialMirrorProjection != null) {
                partialMirrorProjection.displayCursor
            } else {
                lastPreeditCursor
            }
            lastSentComposingText = midDisplayText
            suppressDeselectUntilUptimeMs = SystemClock.uptimeMillis() + 180L
            icController.setComposingTextWithCursor(
                ic = currentInputConnection,
                text = midDisplayText,
                composingStartInEditor = lastComposingStart,
                cursorInComposing = midDisplayCursor
            )
        } else {
            val editorDisplay = resolveEditorComposingDisplayText(
                preedit = currentPreedit,
                // In Mirror ON mode, defer learned-word editor updates through settle delay to prevent
                // mid-word flicker (e.g. typing "はしる" passing through learned "はし" -> "橋")!
                liveCandidate = if (isDeferredLearnedMirror) null else liveConvertedCandidate,
                applyLiveToEditor = settings.liveConversionMirrorToEditor,
                aiEnabled = settings.aiConversionEnabled,
                cursorAtEnd = (lastPreeditCursor == currentPreedit.length),
                staleAiPreview = if (isLiveMirrorModeActive()) {
                    lastMirroredEditorText
                } else if (isLiveConversionActive()) {
                    lastAiDisplayText
                } else {
                    ""
                },
                staleAiPreedit = if (isLiveMirrorModeActive()) {
                    lastMirroredEditorPreedit
                } else if (isLiveConversionActive()) {
                    lastAiDisplayPreedit
                } else {
                    ""
                }
            )
            if (isLiveMirrorModeActive() && !settings.aiConversionEnabled && !isDeferredLearnedMirror && editorDisplay != currentPreedit) {
                lastMirroredEditorText = editorDisplay
                lastMirroredEditorPreedit = currentPreedit
                recordMirrorSnapshot(currentPreedit, editorDisplay)
                mirrorSegments = LiveMirrorSegmentHelper.buildRefinedSegments(currentPreedit, editorDisplay, mirrorSnapshots)
            }
            // Avoid redundant setComposingText IPC when already empty or unchanged
            if (currentPreedit.isEmpty()) {
                if (prevSentComposing.isNotEmpty()) {
                    setEditorComposingText("")
                }
            } else if (editorDisplay != lastSentComposingText) {
                setEditorComposingText(editorDisplay)
            }
            if (deferredLearnedMirrorValue != null) {
                scheduleOrApplyMirrorToEditor(deferredLearnedMirrorValue, currentPreedit)
            }
        }

        // Toggle Spacebar <-> 変換 key smoothly without full UI rebuild
        if ((currentPreedit.isNotEmpty()) != lastRenderedComposing) {
            refreshKeyboardGrid()
        }

        if (result.isToggleable && !settings.jaFlickOnly) {
            mainHandler.postDelayed(toggleStopRunnable, 750L)
        }

        // Fire debounced, cancellable on-device Zenzai AI inference in background before updating the strip
        // so the strip accurately knows whether AI inference is actively pending.
        // Skip redundant inference when Backspace/cursor-return already hit an exact previous AI snapshot.
        if (!restoredExactSnapshot) {
            scheduleAiConversionIfEligible(currentPreedit)
        }

        if (currentCandidates.isEmpty() && activePanel == ActivePanel.CANDIDATES_EXPANDED) {
            showPanel(ActivePanel.KEYBOARD)
        } else {
            updateStrip()
            if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
                renderActivePanel()
            }
        }
    }

    private fun resolveCommitCursorBack(text: String, explicitCursorOffset: Int = 0): Int {
        if (!settings.autoCursorInsideBrackets) return 0
        return when {
            explicitCursorOffset < 0 -> -explicitCursorOffset
            else -> BracketAndEmojiHelper.cursorBackOffsetForBrackets(text)
        }
    }

    private fun commitDirectlyToHost(text: String, explicitCursorOffset: Int = 0) {
        val moveBack = resolveCommitCursorBack(text, explicitCursorOffset)
        icController.commitText(currentInputConnection, text, moveCursorBackChars = moveBack)
    }

    private fun commitTextOutput(text: String, explicitCursorOffset: Int = 0) {
        when {
            webSearchOpen -> {
                webSearchQuery += text
                renderWebSearchBar()
            }
            isEmojiSearchActive() -> {
                emojiSearchQuery += text
                renderActivePanel()
            }
            else -> {
                commitDirectlyToHost(text, explicitCursorOffset)
            }
        }
    }

    private fun selectPrefixFallback(split: PartialCommitSplit): String {
        if (!split.prefixNeedsConversion || split.prefixReading.length < 2) {
            return split.prefixDisplayText
        }
        val userDict = resolvePreferredLiveUserDict(split.prefixReading)
        if (!userDict.isNullOrBlank()) return userDict
        val learned = resolvePreferredLiveLearned(split.prefixReading)
        if (!learned.isNullOrBlank()) return learned
        val mozcExact = currentCandidates.firstOrNull { cand ->
            !cand.isSynthetic &&
                cand.value.isNotBlank() &&
                cand.reading == split.prefixReading &&
                !cand.annotation.contains("絵文字") &&
                !cand.annotation.equals("emoji", ignoreCase = true)
        }
        return mozcExact?.value ?: split.prefixDisplayText
    }

    private fun finalizePartialMirrorCommit(
        split: PartialCommitSplit,
        committedPrefix: String,
        prefixAiSuggested: String?
    ) {
        cancelPendingEnterCommitOnly()
        cancelPendingAiConversion()
        pendingForgetCandidate = null
        clearConvertCycleState()
        val finalPrefix = committedPrefix.ifEmpty { split.prefixDisplayText }
        recordJapaneseLearning(
            reading = split.prefixReading,
            value = finalPrefix,
            wasSynthetic = true,
            isEmoji = false,
            aiSuggestedBeforeCommit = prefixAiSuggested,
            allowCorrection = false
        )
        val partialRes = recomposeTrailingRemainder(split.suffixReading, finalPrefix)
        val preserved = PreservedTrailingMirror(
            reading = split.suffixReading,
            displayText = split.suffixDisplayText,
            segments = split.suffixSegments,
            needsReconversion = split.suffixNeedsConversion
        )
        applyEngineResult(partialRes, preservedTrailingMirror = preserved)
    }

    /**
     * In Mirror ON mode, when the user moved the cursor inside the composing span
     * (`1 <= cursor < preedit.length`) and pressed Enter, commits ONLY up to the cursor
     * (converting an edited/unconverted prefix via AI/learning when needed) and leaves the
     * trailing portion composing with its converted display preserved and cursor at its end.
     */
    private fun performMidCursorPartialMirrorEnterCommit(): Boolean {
        if (!isLiveMirrorModeActive()) return false
        if (currentPreedit.isEmpty() || convertCyclePos >= 0) return false
        if (lastPreeditCursor !in 1 until currentPreedit.length) return false

        val activeSegments = when {
            mirrorSegments.isNotEmpty() && mirrorSegments.sumOf { it.reading.length } == currentPreedit.length ->
                mirrorSegments
            lastMirroredEditorPreedit == currentPreedit && lastMirroredEditorText.isNotEmpty() ->
                LiveMirrorSegmentHelper.buildRefinedSegments(currentPreedit, lastMirroredEditorText, mirrorSnapshots)
            else -> emptyList()
        }
        val split = LiveMirrorSegmentHelper.splitAtCursor(currentPreedit, activeSegments, lastPreeditCursor)
            ?: return false

        // 0ms fast path: prefix already converted, 1-char, or matches personal live learning
        if (!split.prefixNeedsConversion) {
            finalizePartialMirrorCommit(split, split.prefixDisplayText, prefixAiSuggested = null)
            return true
        }
        val userDictPrefix = resolvePreferredLiveUserDict(split.prefixReading)
        if (!userDictPrefix.isNullOrBlank()) {
            finalizePartialMirrorCommit(split, userDictPrefix, prefixAiSuggested = null)
            return true
        }
        val learnedPrefix = resolvePreferredLiveLearned(split.prefixReading)
        if (!learnedPrefix.isNullOrBlank()) {
            finalizePartialMirrorCommit(split, learnedPrefix, prefixAiSuggested = null)
            return true
        }
        val canRunPrefixAi = settings.aiConversionEnabled &&
            app.zenzaiAiEngine.isReady() &&
            !(inputMode == KeyboardInputMode.JA_QWERTY && ZenzaiPromptFormatter.hasPendingNonNRomajiSuffix(split.prefixReading))
        if (!canRunPrefixAi) {
            finalizePartialMirrorCommit(split, selectPrefixFallback(split), prefixAiSuggested = null)
            return true
        }

        // Prefix contains edited/split Hiragana >= 2 chars: convert ONLY the prefix via on-device AI, then partial-commit
        cancelPendingMirrorFlush()
        cancelPendingAiConversion()
        val expectedPreedit = currentPreedit
        val expectedCursor = lastPreeditCursor
        val promptFormat = settings.aiPromptFormat
        val maxCtxChars = settings.aiContextMaxChars
        val generation = app.zenzaiAiEngine.cancelInFlight()
        pendingPartialCommitSplit = split
        pendingEnterCommitJob = serviceScope.launch {
            val leftContext = if (promptFormat == ZenzaiPromptFormat.V1 || maxCtxChars <= 0) {
                ""
            } else {
                icController.getCommittedTextBeforeComposing(
                    ic = currentInputConnection,
                    composingText = lastSentComposingText.ifEmpty { expectedPreedit },
                    maxChars = maxCtxChars,
                    secondaryComposingText = expectedPreedit
                )
            }
            val aiPrefix = withTimeoutOrNull(MIRROR_ENTER_AI_WAIT_TIMEOUT_MS) {
                app.zenzaiAiEngine.convert(
                    preedit = split.prefixReading,
                    leftContext = leftContext,
                    format = promptFormat,
                    maxContextChars = maxCtxChars,
                    generation = generation
                )
            }?.takeIf { out ->
                out.isNotBlank() &&
                    (isEffectivelyPrivate() || !app.engineManager.learningEngine.isSuppressed(split.prefixReading, out))
            }
            pendingEnterCommitJob = null
            pendingPartialCommitSplit = null
            if (currentPreedit != expectedPreedit || lastPreeditCursor != expectedCursor) return@launch
            val resolvedPrefix = aiPrefix ?: selectPrefixFallback(split)
            finalizePartialMirrorCommit(split, resolvedPrefix, prefixAiSuggested = aiPrefix)
        }
        return true
    }

    private fun shouldAwaitAiOnEnter(): Boolean {
        if (!isLiveMirrorModeActive()) return false
        if (!settings.aiConversionEnabled || !app.zenzaiAiEngine.isReady()) return false
        if (currentPreedit.length < 2) return false
        if (convertCyclePos >= 0) return false
        if (inputMode == KeyboardInputMode.JA_QWERTY &&
            ZenzaiPromptFormatter.hasPendingNonNRomajiSuffix(currentPreedit)
        ) {
            return false
        }
        // If AI, user dictionary, or personal live-learning already produced the active live candidate, commit immediately (0ms)
        val liveAnn = liveConvertedCandidate?.annotation
        if (liveAnn == "AI" || isLiveOverrideAnnotation(liveAnn)) return false
        // If AI already evaluated this exact preedit (empty/suppressed), skip redundant 600ms re-inference
        if (lastAiEvaluatedPreedit == currentPreedit) return false
        return true
    }

    private fun commitComposingWithMirrorFallback(requestFollowUpSuggestions: Boolean = false) {
        if (currentPreedit.isEmpty()) return
        if (isLiveMirrorModeActive() &&
            currentPreedit.length >= 2 &&
            convertCyclePos < 0
        ) {
            val live = liveConvertedCandidate
            if (live == null || live.annotation == LiveConversionHelper.ANNOTATION_LIVE_BRIDGE) {
                val fallback = selectMirrorEnterFallbackCandidate(
                    preedit = currentPreedit,
                    candidates = currentCandidates,
                    allowUserDictionary = settings.liveConversionUserDictionaryEnabled,
                    preferredUserDictValue = resolvePreferredLiveUserDict(currentPreedit)
                )
                if (fallback != null) {
                    liveConvertedCandidate = fallback
                }
            }
        }
        commitComposingIfNeeded(requestFollowUpSuggestions = requestFollowUpSuggestions)
    }

    private fun awaitAiAndCommitOnEnter(requestFollowUpSuggestions: Boolean) {
        val targetPreedit = currentPreedit
        cancelPendingMirrorFlush()
        val deferred = if (aiConversionJob?.isActive == true && aiJobPreedit == targetPreedit) {
            // Wake up any remaining debounce immediately without restarting in-flight llama_decode
            aiJobBypassDebounce?.complete(Unit)
            aiJobResultDeferred
        } else {
            cancelPendingAiConversion()
            scheduleAiConversionIfEligible(targetPreedit, forceImmediate = true, allowMidCursor = true)
        }
        if (deferred == null) {
            commitComposingWithMirrorFallback(requestFollowUpSuggestions = requestFollowUpSuggestions)
            return
        }
        pendingEnterCommitJob = serviceScope.launch {
            withTimeoutOrNull(MIRROR_ENTER_AI_WAIT_TIMEOUT_MS) {
                deferred.await()
            }
            pendingEnterCommitJob = null
            if (currentPreedit != targetPreedit) return@launch
            commitComposingWithMirrorFallback(requestFollowUpSuggestions = requestFollowUpSuggestions)
        }
    }

    private fun commitComposingIfNeeded(requestFollowUpSuggestions: Boolean = false) {
        if (currentPreedit.isEmpty()) return
        cancelPendingEnterCommitOnly()
        cancelPendingAiConversion()
        if (convertCyclePos in convertCycleSteps.indices) {
            commitFocusedCandidateIfCycling(requestFollowUpSuggestions = requestFollowUpSuggestions)
            return
        }
        val live = liveConvertedCandidate
        if (live != null &&
            live.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE &&
            inputMode != KeyboardInputMode.EN_QWERTY
        ) {
            val activeReading = currentPreedit
            val aiSuggested = lastAiCandidateForPreedit
            liveConvertedCandidate = null
            lastLivePreedit = ""
            lastLiveValue = null
            lastAiCandidateForPreedit = null
            if (!live.isSynthetic) {
                val res = app.engineManager.japanese().commitCandidate(live.id)
                val finalCommitted = res.committedText?.ifBlank { live.value } ?: live.value
                recordJapaneseLearning(
                    reading = activeReading,
                    value = finalCommitted,
                    wasSynthetic = false,
                    isEmoji = live.annotation.contains("絵文字"),
                    aiSuggestedBeforeCommit = aiSuggested,
                    allowCorrection = false,
                    isFromUserDictionary = live.isFromUserDictionary ||
                        live.annotation == LiveConversionHelper.ANNOTATION_LIVE_USER_DICT
                )
                if (res.committedText.isNullOrEmpty()) {
                    commitTextOutput(live.value)
                    resetEngineComposing()
                    if (requestFollowUpSuggestions) {
                        requestZeroQueryIfIdle(justCommitted = live.value)
                    }
                } else {
                    applyEngineResult(res)
                    if (requestFollowUpSuggestions && res.candidates.isEmpty()) {
                        requestZeroQueryIfIdle(justCommitted = res.committedText)
                    }
                }
            } else {
                recordJapaneseLearning(
                    reading = activeReading,
                    value = live.value,
                    wasSynthetic = true,
                    isEmoji = live.annotation == "emoji",
                    aiSuggestedBeforeCommit = aiSuggested,
                    allowCorrection = false,
                    isFromUserDictionary = live.isFromUserDictionary ||
                        live.annotation == LiveConversionHelper.ANNOTATION_LIVE_USER_DICT
                )
                commitTextOutput(live.value)
                resetEngineComposing()
                if (requestFollowUpSuggestions) {
                    requestZeroQueryIfIdle(justCommitted = live.value)
                }
            }
            return
        }
        if (inputMode == KeyboardInputMode.EN_QWERTY) {
            val rawWord = app.engineManager.englishEngine.composingWord()
            val res = app.engineManager.englishEngine.commitOnSeparator("", autoCorrect = false, incognito = !canLearn())
            recordEnglishLearning(res.committedText?.trim().orEmpty().ifEmpty { rawWord }, weight = 1)
            applyEngineResult(res)
        } else {
            val fallbackText = currentPreedit
            val aiSuggested = lastAiCandidateForPreedit
            val res = app.engineManager.japanese().commitRaw()
            val committed = res.committedText?.ifBlank { fallbackText } ?: fallbackText
            // Never record raw Hiragana Enter commits as a Meltype correction over AI!
            recordJapaneseLearning(
                reading = fallbackText,
                value = committed,
                wasSynthetic = false,
                isEmoji = false,
                aiSuggestedBeforeCommit = aiSuggested,
                allowCorrection = false
            )
            if (res.committedText.isNullOrEmpty() && fallbackText.isNotEmpty()) {
                commitTextOutput(fallbackText)
                resetEngineComposing()
            } else {
                applyEngineResult(res)
            }
        }
    }

    private fun resolveActiveCommitText(): String? {
        if (convertCyclePos in convertCycleSteps.indices) {
            return convertCycleSteps[convertCyclePos].value + convertCycleTrailingSeg
        }
        val live = liveConvertedCandidate
        if (live != null && live.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE) {
            return live.value
        }
        // When editor was holding a stale AI preview while waiting for the next AI conversion,
        // preserve any newly typed suffix (or fall back to currentPreedit) so nothing is ever lost.
        if (settings.liveConversionMirrorToEditor &&
            lastSentComposingText.isNotEmpty() &&
            lastSentComposingText != currentPreedit
        ) {
            val heldText = lastMirroredEditorText.ifEmpty { lastAiDisplayText }
            val heldPreedit = lastMirroredEditorPreedit.ifEmpty { lastAiDisplayPreedit }
            if (heldText.isNotEmpty() &&
                heldPreedit.isNotEmpty() &&
                lastSentComposingText == heldText &&
                currentPreedit.startsWith(heldPreedit)
            ) {
                return if (currentPreedit.length > heldPreedit.length) {
                    heldText + currentPreedit.substring(heldPreedit.length)
                } else {
                    heldText
                }
            }
            return currentPreedit
        }
        return null
    }

    private fun clearComposingStateWithoutTouchIc() {
        mainHandler.removeCallbacks(toggleStopRunnable)
        cancelPendingEnterCommitOnly()
        cancelPendingAiConversion()
        suppressDeselectUntilUptimeMs = 0L
        currentPreedit = ""
        lastPreeditCursor = 0
        lastSentComposingText = ""
        lastComposingStart = -1
        lastComposingEnd = -1
        liveConvertedCandidate = null
        lastLivePreedit = ""
        lastLiveValue = null
        lastAiDisplayText = ""
        lastAiDisplayPreedit = ""
        lastMirroredEditorText = ""
        lastMirroredEditorPreedit = ""
        clearMirrorTracking()
        lastAiCandidateForPreedit = null
        lastAiTypoCorrectedReading = null
        lastAiEvaluatedPreedit = ""
        unifiedAmbiguousSlots.clear()
        pendingForgetCandidate = null
        rawRomajiBuffer = ""
        currentCandidates = emptyList()
        clearConvertCycleState()
    }

    private fun refreshAfterComposingCleared() {
        if (lastRenderedComposing) {
            refreshKeyboardGrid()
        }
        if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
            showPanel(ActivePanel.KEYBOARD)
        } else {
            updateStrip()
        }
    }

    private fun commitOrFinalizeOnDismiss() {
        if (currentPreedit.isEmpty()) return
        val expected = lastSentComposingText.ifEmpty { currentPreedit }
        val preeditForLearn = currentPreedit
        val wasCycling = convertCyclePos in convertCycleSteps.indices
        val cyclingStep = if (wasCycling) convertCycleSteps[convertCyclePos] else null
        val cyclingCand = cyclingStep?.candidateIndex?.let { currentCandidates.getOrNull(it) }
        val hadTrailingCycleSeg = convertCycleTrailingSeg.isNotEmpty()
        val replacement = resolveActiveCommitText()
        val knownStart = lastComposingStart
        val knownEnd = lastComposingEnd
        val liveToLearn = if (wasCycling) null else liveConvertedCandidate
        val aiSuggested = lastAiCandidateForPreedit

        clearComposingStateWithoutTouchIc()

        if (!webSearchOpen && !isEmojiSearchActive()) {
            if (replacement != null && replacement != expected) {
                val replaced = icController.replaceComposingOrFinalizedText(
                    ic = currentInputConnection,
                    expectedComposing = expected,
                    replacement = replacement,
                    knownStart = knownStart,
                    knownEnd = knownEnd
                )
                if (replaced) {
                    if (liveToLearn != null && !liveToLearn.isSynthetic) {
                        app.engineManager.japanese().commitCandidate(liveToLearn.id)
                    }
                    recordJapaneseLearning(
                        reading = preeditForLearn,
                        value = replacement,
                        wasSynthetic = liveToLearn?.isSynthetic ?: true,
                        isEmoji = liveToLearn?.annotation == "emoji",
                        aiSuggestedBeforeCommit = aiSuggested,
                        allowCorrection = false
                    )
                }
            } else {
                icController.finishComposing(currentInputConnection)
                if (wasCycling && cyclingStep != null && !hadTrailingCycleSeg) {
                    if (cyclingCand != null && !cyclingCand.isSynthetic) {
                        app.engineManager.japanese().commitCandidate(cyclingCand.id)
                    }
                    recordJapaneseLearning(
                        reading = preeditForLearn,
                        value = cyclingStep.value,
                        wasSynthetic = cyclingCand?.isSynthetic ?: true,
                        isEmoji = cyclingCand?.annotation == "emoji" || cyclingCand?.annotation?.contains("絵文字") == true,
                        aiSuggestedBeforeCommit = aiSuggested,
                        allowExplicitHiraganaCorrection = true
                    )
                } else if (!wasCycling && liveToLearn != null && replacement != null && replacement == expected &&
                    liveToLearn.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE
                ) {
                    if (!liveToLearn.isSynthetic) {
                        app.engineManager.japanese().commitCandidate(liveToLearn.id)
                    }
                    recordJapaneseLearning(
                        reading = preeditForLearn,
                        value = replacement,
                        wasSynthetic = liveToLearn.isSynthetic,
                        isEmoji = liveToLearn.annotation == "emoji" || liveToLearn.annotation.contains("絵文字"),
                        aiSuggestedBeforeCommit = aiSuggested,
                        allowCorrection = false
                    )
                }
            }
        }
        app.engineManager.japanese().resetContext()
        app.engineManager.englishEngine.reset()
        refreshAfterComposingCleared()
    }

    private fun resetEngineComposing() {
        pendingTouchCalSamples.clear()
        clearComposingStateWithoutTouchIc()
        app.engineManager.japaneseOrNull()?.resetContext()
        app.engineManager.englishEngine.reset()
        if (!webSearchOpen && !isEmojiSearchActive()) {
            icController.finishComposing(currentInputConnection)
        }
        refreshAfterComposingCleared()
    }

    private fun requestZeroQueryIfIdle(justCommitted: String? = null) {
        if (webSearchOpen || isEmojiSearchActive() || isEffectivelyPrivate()) return
        if (currentPreedit.isNotEmpty()) return
        if (inputMode != KeyboardInputMode.JA_12KEY && inputMode != KeyboardInputMode.JA_QWERTY) return
        val engine = app.engineManager.japaneseOrNull() ?: return
        val rawPreceding = icController.getPrecedingText(currentInputConnection, 32)
        val committedLeft = if (!justCommitted.isNullOrEmpty()) {
            val back = resolveCommitCursorBack(justCommitted)
            if (back in 1 until justCommitted.length) justCommitted.dropLast(back) else justCommitted
        } else {
            null
        }
        val preceding = when {
            committedLeft.isNullOrEmpty() -> rawPreceding
            rawPreceding.endsWith(committedLeft) -> rawPreceding
            else -> ZenzaiPromptFormatter.takeLastSurrogateSafe(rawPreceding + committedLeft, 32)
        }
        if (preceding.isEmpty()) return
        val learnedNext = app.engineManager.learningEngine.getZeroQueryNextWords(preceding, limit = 4)
        val res = engine.requestZeroQuerySuggestions(preceding)
        val merged = ArrayList<CandidateItem>(learnedNext.size + res.candidates.size)
        val seen = HashSet<String>()
        for (item in learnedNext) {
            if (seen.add(item.value)) merged += item
        }
        for (item in res.candidates) {
            if (seen.add(item.value)) merged += item
        }
        if (merged.isNotEmpty()) {
            currentCandidates = merged
            updateStrip()
        }
    }

    private fun updateAutoCapitalize() {
        if (inputMode != KeyboardInputMode.EN_QWERTY || !settings.englishAutoCapitalize) return
        if (shiftState == ShiftState.CAPS_LOCK) return
        val caps = currentInputConnection?.getCursorCapsMode(
            currentInputEditorInfo?.inputType ?: 0
        ) ?: 0
        val desired = if (caps != 0) ShiftState.SHIFTED else ShiftState.OFF
        if (desired != shiftState) {
            shiftState = desired
            refreshKeyboardGrid()
        }
    }

    private fun recordEmojiUsage(symbol: String, isKaomoji: Boolean) {
        if (isEffectivelyPrivate() || !settings.learningEnabled) return
        // Update in-memory recents immediately so switching to the "履歴" tab reflects new picks right away
        if (isKaomoji) {
            cachedRecentKaomojis = (listOf(symbol) + cachedRecentKaomojis.filterNot { it == symbol }).take(36)
        } else {
            cachedRecentEmojis = (listOf(symbol) + cachedRecentEmojis.filterNot { it == symbol }).take(36)
        }
        app.appScope.launch {
            val dao = app.database.emojiUsageDao()
            val prev = dao.get(symbol)
            dao.upsert(
                EmojiUsageEntity(
                    symbol = symbol,
                    isKaomoji = isKaomoji,
                    useCount = (prev?.useCount ?: 0) + 1,
                    lastUsedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /**
     * Crisp tactile feedback using Android 14+ predefined EFFECT_TICK / EFFECT_CLICK primitives
     * (much sharper and cleaner than raw DEFAULT_AMPLITUDE buzz).
     */
    private fun triggerHaptic(strong: Boolean) {
        if (settings.hapticFeedbackEnabled) {
            val v = vibrator
            if (v != null) {
                val effect = when {
                    strong -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                    settings.hapticStrengthMs <= 18 -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                    else -> VibrationEffect.createOneShot(
                        settings.hapticStrengthMs.coerceIn(8, 45).toLong(),
                        (settings.hapticStrengthMs * 5).coerceIn(60, 220)
                    )
                }
                v.vibrate(effect)
            }
        }
        if (settings.soundFeedbackEnabled) {
            audioManager?.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.45f)
        }
    }

    private val keyboardListener = object : KeyboardCanvasView.Listener {

        override fun onFlick12Key(
            groupIndex: Int,
            direction: FlickDirection,
            isTap: Boolean,
            meta: KeyboardCanvasView.Flick12TouchMeta
        ) {
            if (inputMode != KeyboardInputMode.JA_12KEY) return
            flushPendingEnterCommitBeforeNextInput()
            commitFocusedCandidateIfCycling()
            val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(groupIndex) ?: return
            val rawChar = group.charFor(direction)
            if (rawChar.isEmpty()) return
            val filter = settings.experimentalKanaModifierFilter()
            val ambiguousPair = if (meta.unifiedAmbiguous) {
                FlickAndRomajiTables.unifiedAmbiguousPair(rawChar, filter)
            } else {
                null
            }
            val ch = when {
                ambiguousPair != null -> ambiguousPair.first.toString()
                meta.voicingModifier != io.github.miniime.keyboard.engine.KanaVoicingModifier.NONE ->
                    FlickAndRomajiTables.applyVoicing(rawChar, meta.voicingModifier, filter)
                else -> rawChar
            }
            val appliedVoicing = ch != rawChar
            val insertPos = lastPreeditCursor.coerceIn(0, currentPreedit.length)
            if (settings.experimentalUnifiedModifierAiJudgeEnabled) {
                UnifiedKanaDisambiguator.onCharInserted(unifiedAmbiguousSlots, insertPos, ambiguousPair)
            } else if (unifiedAmbiguousSlots.isNotEmpty()) {
                unifiedAmbiguousSlots.clear()
            }
            if (!isEffectivelyPrivate() && (settings.autoHitboxCalibrationEnabled || settings.autoFlickAngleCalibrationEnabled)) {
                pendingTouchCalSamples.addLast(
                    PendingTouchCalSample(
                        groupIndex = groupIndex,
                        rawDxDp = meta.rawDxDp,
                        rawDyDp = meta.rawDyDp,
                        flickAngleErrorDeg = meta.flickAngleErrorDeg
                    )
                )
                // Only commit touch calibration samples once user advances >= 2 keystrokes without Backspacing
                while (pendingTouchCalSamples.size > 2) {
                    val confirmed = pendingTouchCalSamples.removeFirst()
                    app.touchCalibrationStore.recordConfirmed12KeySample(
                        groupIndex = confirmed.groupIndex,
                        rawDxDp = confirmed.rawDxDp,
                        rawDyDp = confirmed.rawDyDp,
                        flickAngleErrorDeg = confirmed.flickAngleErrorDeg,
                        learnHitbox = settings.autoHitboxCalibrationEnabled,
                        learnFlickAngle = settings.autoFlickAngleCalibrationEnabled
                    )
                }
            }
            val result = app.engineManager.japanese().inputText(
                text = ch,
                isToggleTap = !appliedVoicing && isTap && !settings.jaFlickOnly,
                keyCodeHint = if (appliedVoicing) null else group.mozcKeyCodeFor(direction)?.code,
                precedingText = lastCommittedContext,
                probableKeys = if (!appliedVoicing && settings.spatialTypoCorrectionEnabled) meta.probableKeys else emptyList()
            )
            applyEngineResult(result)
        }

        override fun onCharKey(text: String, wasUpFlick: Boolean, probableKeys: List<ProbableKey>) {
            flushPendingEnterCommitBeforeNextInput()
            when (inputMode) {
                KeyboardInputMode.JA_QWERTY -> {
                    commitFocusedCandidateIfCycling()
                    val isMidPreedit = lastPreeditCursor in 0 until currentPreedit.length
                    if (!isMidPreedit && text.length == 1 && text[0].code in 0x21..0x7E && text[0].isLetterOrDigit()) {
                        rawRomajiBuffer += text
                    } else {
                        rawRomajiBuffer = ""
                    }
                    val res = app.engineManager.japanese().inputText(
                        text = text,
                        precedingText = lastCommittedContext,
                        probableKeys = if (settings.spatialTypoCorrectionEnabled) probableKeys else emptyList()
                    )
                    applyEngineResult(res)
                    if (!wasUpFlick && shiftState == ShiftState.SHIFTED) {
                        shiftState = ShiftState.OFF
                        refreshKeyboardGrid()
                    }
                }
                KeyboardInputMode.EN_QWERTY -> {
                    if (isSensitiveField) {
                        // Password / sensitive field: NEVER compose or display plaintext in candidate bar,
                        // NEVER autocorrect, and let Enter/Done submit immediately!
                        commitTextOutput(text)
                    } else {
                        val isNormalEnChar = text.length == 1 && (text[0].isLetter() || text[0] == '\'')
                        val userDict = app.engineManager.userDictionarySnapshot()
                        val rawWord = app.engineManager.englishEngine.composingWord()
                        val matchesUserDictSymbolOrDigit = !isNormalEnChar &&
                            text.length == 1 &&
                            !text[0].isWhitespace() &&
                            UserDictionaryCandidateHelper.hasMatchingReading(rawWord + text, userDict)
                        if (isNormalEnChar || matchesUserDictSymbolOrDigit) {
                            val res = app.engineManager.englishEngine.appendChar(text)
                            applyEngineResult(res)
                        } else {
                            val isDigit = text.length == 1 && text[0].isDigit()
                            val isRegisteredReading = UserDictionaryCandidateHelper.hasExactReading(rawWord, userDict)
                            val res = app.engineManager.englishEngine.commitOnSeparator(
                                separator = text,
                                autoCorrect = settings.englishAutoCorrect && !isDigit && !isNoAutocorrectField && !isRegisteredReading,
                                incognito = !canLearn()
                            )
                            val committedWord = res.committedText?.removeSuffix(text)?.trim().orEmpty().ifEmpty { rawWord }
                            recordEnglishLearning(committedWord, weight = 1)
                            applyEngineResult(res)
                        }
                    }
                    if (!wasUpFlick && shiftState == ShiftState.SHIFTED) {
                        shiftState = ShiftState.OFF
                        refreshKeyboardGrid()
                    }
                }
                else -> {
                    commitComposingIfNeeded()
                    commitTextOutput(text)
                }
            }
        }

        override fun onModifierKanaKey() {
            cancelPendingEnterCommitOnly()
            if (currentPreedit.isEmpty()) return
            if (convertCyclePos >= 0) {
                clearConvertCycleState()
            }
            val modifiedIdx = (lastPreeditCursor - 1).coerceAtLeast(0)
            unifiedAmbiguousSlots.removeAll { it.index == modifiedIdx }
            val res = app.engineManager.japanese().toggleKanaModifier()
            applyEngineResult(res)
        }

        override fun onBackspaceTap(shiftHeld: Boolean) {
            cancelPendingEnterCommitOnly()
            if (pendingForgetCandidate != null) {
                pendingForgetCandidate = null
                updateStrip()
            }
            if (convertCyclePos >= 0) {
                // Step back from 変換 cycling preview to original preedit/live state, preserving cursor and panels
                clearConvertCycleState()
                when {
                    webSearchOpen -> {
                        liveConvertedCandidate = null
                        renderWebSearchBar()
                        updateStrip()
                    }
                    isEmojiSearchActive() -> {
                        liveConvertedCandidate = null
                        renderActivePanel()
                        updateStrip()
                    }
                    isLiveConversionActive() -> {
                        syncLiveConversionDisplay()
                    }
                    else -> {
                        liveConvertedCandidate = null
                        setEditorComposingPreservingCursor(currentPreedit)
                        updateStrip()
                    }
                }
                if (activePanel == ActivePanel.CANDIDATES_EXPANDED) {
                    renderActivePanel()
                }
                return
            }

            // Never delete from host app while Web Search or Emoji Search is active
            val inInternalSearch = webSearchOpen || isEmojiSearchActive()

            if (!inInternalSearch && settings.shiftBackspaceForwardDelete && shiftHeld && currentPreedit.isEmpty()) {
                lastCommittedContext = ""
                icController.deleteForwardChar(currentInputConnection, hasSelection = hasKnownEditorSelection())
                if (shiftState == ShiftState.SHIFTED) {
                    shiftState = ShiftState.OFF
                    refreshKeyboardGrid()
                }
                return
            }

            if (currentPreedit.isNotEmpty()) {
                // Discard the most recent pending touch calibration sample so mistyped keys NEVER train hitbox/angle!
                if (pendingTouchCalSamples.isNotEmpty()) {
                    pendingTouchCalSamples.removeLast()
                }
                val prevPreedit = currentPreedit
                val deletedIndex = (lastPreeditCursor - 1).coerceAtLeast(0)
                val res = if (inputMode == KeyboardInputMode.EN_QWERTY) {
                    app.engineManager.englishEngine.backspace()
                } else {
                    app.engineManager.japanese().backspace()
                }
                if (unifiedAmbiguousSlots.isNotEmpty()) {
                    if (res.preedit.isEmpty()) {
                        unifiedAmbiguousSlots.clear()
                    } else if (res.preedit.length < prevPreedit.length) {
                        UnifiedKanaDisambiguator.onCharDeleted(unifiedAmbiguousSlots, deletedIndex)
                        UnifiedKanaDisambiguator.pruneInvalidSlots(unifiedAmbiguousSlots, res.preedit)
                    }
                }
                if (inputMode == KeyboardInputMode.JA_QWERTY) {
                    rawRomajiBuffer = when {
                        res.preedit.isEmpty() -> ""
                        prevPreedit.isNotEmpty() &&
                            prevPreedit.last().code < 128 &&
                            res.preedit == prevPreedit.dropLast(1) &&
                            rawRomajiBuffer.isNotEmpty() -> rawRomajiBuffer.dropLast(1)
                        res.preedit.length < prevPreedit.length -> {
                            val leadingNonAscii = res.preedit.takeWhile { it.code >= 128 }
                            val trailingAscii = res.preedit.substring(leadingNonAscii.length)
                            val hiraRomaji = if (leadingNonAscii.isNotEmpty()) {
                                JapaneseEnglishCandidateHelper.hiraganaToRomaji(leadingNonAscii).orEmpty()
                            } else {
                                ""
                            }
                            hiraRomaji + trailingAscii
                        }
                        rawRomajiBuffer.isNotEmpty() -> rawRomajiBuffer.dropLast(1)
                        else -> ""
                    }
                }
                applyEngineResult(res, fromBackspace = true)
                return
            }

            when {
                webSearchOpen -> {
                    if (webSearchQuery.isNotEmpty()) {
                        webSearchQuery = InputConnectionController.dropLastGrapheme(webSearchQuery)
                        renderWebSearchBar()
                    }
                }
                isEmojiSearchActive() -> {
                    if (emojiSearchQuery.isNotEmpty()) {
                        emojiSearchQuery = InputConnectionController.dropLastGrapheme(emojiSearchQuery)
                        renderActivePanel()
                    }
                }
                else -> {
                    lastCommittedContext = ""
                    icController.deleteBackwardChar(currentInputConnection, hasSelection = hasKnownEditorSelection())
                }
            }
        }

        override fun onBackspaceSwipePreviewStart(): String? {
            backspacePreviewNonEditorArmed = false
            return when {
                currentPreedit.isNotEmpty() -> {
                    backspacePreviewTargetKind = 1
                    "未確定「${InputConnectionController.formatSwipeDeleteSnippet(currentPreedit)}」を消去"
                }
                webSearchOpen -> {
                    backspacePreviewTargetKind = 2
                    if (webSearchQuery.isNotEmpty()) "検索語を消去" else null
                }
                isEmojiSearchActive() -> {
                    backspacePreviewTargetKind = 3
                    if (emojiSearchQuery.isNotEmpty()) "検索語を消去" else null
                }
                else -> {
                    backspacePreviewTargetKind = 0
                    icController.beginBackspaceSwipePreview(currentInputConnection)
                    null
                }
            }
        }

        override fun onBackspaceSwipePreviewStep(deltaSteps: Int): Pair<Boolean, String?> {
            if (backspacePreviewTargetKind != 0) {
                val hasContent = when (backspacePreviewTargetKind) {
                    1 -> currentPreedit.isNotEmpty()
                    2 -> webSearchQuery.isNotEmpty()
                    3 -> emojiSearchQuery.isNotEmpty()
                    else -> false
                }
                if (!hasContent) return false to null
                val nextArmed = if (deltaSteps > 0) true else false
                val changed = nextArmed != backspacePreviewNonEditorArmed
                backspacePreviewNonEditorArmed = nextArmed
                val banner = if (nextArmed) {
                    val text = when (backspacePreviewTargetKind) {
                        1 -> currentPreedit
                        2 -> webSearchQuery
                        else -> emojiSearchQuery
                    }
                    "「${InputConnectionController.formatSwipeDeleteSnippet(text)}」を消去（右でキャンセル）"
                } else {
                    "削除キャンセル"
                }
                return changed to banner
            }
            val res = icController.stepBackspaceSwipePreview(currentInputConnection, deltaSteps)
            val banner = if (res.selectedChars > 0) {
                "「${res.previewSnippet}」(${res.selectedChars}文字) 削除・右で戻す"
            } else {
                "削除キャンセル"
            }
            return res.changed to banner
        }

        override fun onBackspaceSwipePreviewClear(): Pair<Boolean, String?> {
            if (backspacePreviewTargetKind != 0) {
                val changed = backspacePreviewNonEditorArmed
                backspacePreviewNonEditorArmed = false
                return changed to "削除キャンセル"
            }
            val res = icController.clearBackspaceSwipePreviewSelection(currentInputConnection)
            return res.changed to "削除キャンセル"
        }

        override fun onBackspaceSwipePreviewCommit(): Boolean {
            val kind = backspacePreviewTargetKind
            val armed = backspacePreviewNonEditorArmed
            backspacePreviewTargetKind = 0
            backspacePreviewNonEditorArmed = false
            return when (kind) {
                1 -> {
                    if (armed && currentPreedit.isNotEmpty()) {
                        resetEngineComposing()
                        true
                    } else {
                        false
                    }
                }
                2 -> {
                    if (armed && webSearchQuery.isNotEmpty()) {
                        webSearchQuery = ""
                        renderWebSearchBar()
                        true
                    } else {
                        false
                    }
                }
                3 -> {
                    if (armed && emojiSearchQuery.isNotEmpty()) {
                        emojiSearchQuery = ""
                        renderActivePanel()
                        true
                    } else {
                        false
                    }
                }
                else -> {
                    val deleted = icController.commitBackspaceSwipePreview(currentInputConnection)
                    if (deleted) {
                        lastCommittedContext = ""
                    }
                    deleted
                }
            }
        }

        override fun onBackspaceSwipePreviewCancel() {
            val kind = backspacePreviewTargetKind
            backspacePreviewTargetKind = 0
            backspacePreviewNonEditorArmed = false
            if (kind == 0) {
                icController.cancelBackspaceSwipePreview(currentInputConnection)
            }
        }

        override fun onBackspaceSwipeRestore() {
            if (webSearchOpen || isEmojiSearchActive()) return
            icController.restoreSwipeDeletedText(currentInputConnection)
        }

        override fun onEnterKey() {
            if (pendingForgetCandidate != null) {
                pendingForgetCandidate = null
                updateStrip()
            }
            if (pendingEnterCommitJob?.isActive == true) {
                val pendingSplit = pendingPartialCommitSplit
                cancelPendingEnterCommitOnly()
                if (pendingSplit != null && currentPreedit == pendingSplit.prefixReading + pendingSplit.suffixReading) {
                    // Second Enter tap during mid-cursor prefix AI wait: commit prefix immediately without sending
                    finalizePartialMirrorCommit(pendingSplit, selectPrefixFallback(pendingSplit), prefixAiSuggested = null)
                    return
                }
                // Second Enter tap while waiting for full-sentence AI: force immediate commit with fallback AND execute Enter/Send
                if (currentPreedit.isNotEmpty()) {
                    commitComposingWithMirrorFallback(requestFollowUpSuggestions = false)
                }
                if (webSearchOpen) {
                    launchExternalWebSearch(webSearchQuery)
                } else if (isEmojiSearchActive()) {
                    renderActivePanel()
                } else {
                    icController.performEnter(currentInputConnection, currentInputEditorInfo)
                    updateAutoCapitalize()
                }
                return
            }
            if (currentPreedit.isNotEmpty()) {
                if (inputMode == KeyboardInputMode.EN_QWERTY) {
                    // In English mode, commit current word AND immediately execute Enter/Search/Send/Done
                    commitComposingIfNeeded(requestFollowUpSuggestions = false)
                    if (webSearchOpen) {
                        launchExternalWebSearch(webSearchQuery)
                        return
                    }
                    if (isEmojiSearchActive()) {
                        renderActivePanel()
                        return
                    }
                    icController.performEnter(currentInputConnection, currentInputEditorInfo)
                    updateAutoCapitalize()
                    return
                }
                if (performMidCursorPartialMirrorEnterCommit()) {
                    return
                }
                if (shouldAwaitAiOnEnter()) {
                    awaitAiAndCommitOnEnter(requestFollowUpSuggestions = true)
                    return
                }
                commitComposingWithMirrorFallback(requestFollowUpSuggestions = true)
                return
            }
            if (webSearchOpen) {
                launchExternalWebSearch(webSearchQuery)
                return
            }
            if (isEmojiSearchActive()) {
                renderActivePanel()
                return
            }
            icController.performEnter(currentInputConnection, currentInputEditorInfo)
            updateAutoCapitalize()
        }

        override fun onSpaceKey(wasUpFlick: Boolean) {
            flushPendingEnterCommitBeforeNextInput()
            if (pendingForgetCandidate != null) {
                pendingForgetCandidate = null
                updateStrip()
            }
            when {
                inputMode == KeyboardInputMode.EN_QWERTY -> {
                    val separator = if (wasUpFlick) "　" else " "
                    if (isSensitiveField) {
                        commitTextOutput(separator)
                        return
                    }
                    val rawWord = app.engineManager.englishEngine.composingWord()
                    val isRegisteredReading = UserDictionaryCandidateHelper.hasExactReading(
                        rawWord,
                        app.engineManager.userDictionarySnapshot()
                    )
                    val res = app.engineManager.englishEngine.commitOnSeparator(
                        separator = separator,
                        autoCorrect = settings.englishAutoCorrect && !isNoAutocorrectField && !isRegisteredReading,
                        incognito = !canLearn()
                    )
                    val committedWord = res.committedText?.removeSuffix(separator)?.trim().orEmpty().ifEmpty { rawWord }
                    recordEnglishLearning(committedWord, weight = 1)
                    applyEngineResult(res)
                    updateAutoCapitalize()
                }
                currentPreedit.isNotEmpty() -> {
                    performConvertCycle(forceScriptCycle = false)
                }
                wasUpFlick -> {
                    // Up-flick on Spacebar always inserts a full-width space "　"
                    commitTextOutput("　")
                }
                else -> {
                    val isJapaneseMode = inputMode == KeyboardInputMode.JA_12KEY || inputMode == KeyboardInputMode.JA_QWERTY
                    val spaceText = if (isJapaneseMode && !settings.jaHalfWidthSpace) {
                        "　"
                    } else {
                        " "
                    }
                    commitTextOutput(spaceText)
                }
            }
        }

        override fun onShiftKey() {
            shiftState = when (shiftState) {
                ShiftState.OFF -> ShiftState.SHIFTED
                ShiftState.SHIFTED -> ShiftState.CAPS_LOCK
                ShiftState.CAPS_LOCK -> ShiftState.OFF
            }
            refreshKeyboardGrid()
        }

        override fun onLanguageSwitchKey() {
            flushPendingEnterCommitBeforeNextInput()
            commitComposingWithMirrorFallback()
            // Explicit user mode switch clears any automatic field-override restore marker
            modeBeforeFieldOverride = null
            lastLangBeforeFieldOverride = null
            inputMode = when (inputMode) {
                KeyboardInputMode.JA_12KEY, KeyboardInputMode.JA_QWERTY -> {
                    lastLanguageMode = KeyboardInputMode.EN_QWERTY
                    KeyboardInputMode.EN_QWERTY
                }
                KeyboardInputMode.EN_QWERTY -> {
                    val jaMode = resolveJapaneseModeForOrientation(
                        isLandscape = isLandscape,
                        portraitLayout = settings.jaPortraitLayout,
                        landscapeLayout = settings.jaLandscapeLayout
                    )
                    lastJapaneseMode = jaMode
                    lastLanguageMode = jaMode
                    shiftState = ShiftState.OFF
                    jaMode
                }
                // From Numpad / Symbols, return to the previous JA/EN keyboard cleanly
                KeyboardInputMode.NUMPAD, KeyboardInputMode.SYMBOLS -> {
                    if (lastLanguageMode == KeyboardInputMode.JA_12KEY || lastLanguageMode == KeyboardInputMode.JA_QWERTY) {
                        val jaMode = resolveJapaneseModeForOrientation(
                            isLandscape = isLandscape,
                            portraitLayout = settings.jaPortraitLayout,
                            landscapeLayout = settings.jaLandscapeLayout
                        )
                        lastJapaneseMode = jaMode
                        lastLanguageMode = jaMode
                        shiftState = ShiftState.OFF
                        jaMode
                    } else {
                        lastLanguageMode
                    }
                }
            }
            configureActiveEngine()
            updateAutoCapitalize()
            refreshKeyboardGrid()
        }

        override fun onModeSwitchKey(targetMode: KeyboardInputMode) {
            flushPendingEnterCommitBeforeNextInput()
            commitComposingWithMirrorFallback()
            if (targetMode == KeyboardInputMode.JA_12KEY ||
                targetMode == KeyboardInputMode.JA_QWERTY ||
                targetMode == KeyboardInputMode.EN_QWERTY
            ) {
                modeBeforeFieldOverride = null
                lastLangBeforeFieldOverride = null
            }
            inputMode = targetMode
            if (targetMode == KeyboardInputMode.JA_12KEY || targetMode == KeyboardInputMode.JA_QWERTY) {
                lastJapaneseMode = targetMode
                lastLanguageMode = targetMode
                shiftState = ShiftState.OFF
            } else if (targetMode == KeyboardInputMode.EN_QWERTY) {
                lastLanguageMode = targetMode
            }
            configureActiveEngine()
            refreshKeyboardGrid()
        }

        override fun onSymbolsPageToggleKey() {
            symbolsPage = if (symbolsPage == 0) 1 else 0
            refreshKeyboardGrid()
        }

        override fun onCursorMoveKey(dx: Int, dy: Int) {
            flushPendingEnterCommitBeforeNextInput()
            if (currentPreedit.isNotEmpty() && dy == 0) {
                if (dx > 0 && !settings.jaFlickOnly && inputMode == KeyboardInputMode.JA_12KEY) {
                    // Right arrow commits toggle cycle cleanly just like Gboard
                    app.engineManager.japanese().stopKeyToggling()
                }
                val res = app.engineManager.japanese().movePreeditCursor(dx)
                if (res.consumed) {
                    applyEngineResult(res)
                    return
                }
            }
            commitComposingWithMirrorFallback()
            lastCommittedContext = ""
            icController.moveCursor(currentInputConnection, dx, dy, editorInfo = currentInputEditorInfo)
        }

        override fun onUndoOrLeftKey() {
            flushPendingEnterCommitBeforeNextInput()
            if (currentPreedit.isNotEmpty()) {
                val res = app.engineManager.japanese().movePreeditCursor(-1)
                if (res.consumed) {
                    applyEngineResult(res)
                }
            } else {
                val res = app.engineManager.japanese().undo()
                if (res.consumed) {
                    lastCommittedContext = ""
                    applyEngineResult(res)
                } else {
                    lastCommittedContext = ""
                    icController.moveCursor(currentInputConnection, -1, 0, editorInfo = currentInputEditorInfo)
                }
            }
        }

        override fun onEmojiOpenKey() {
            showPanel(ActivePanel.EMOJI)
        }

        override fun onTrackpadSessionStateChanged(active: Boolean) {
            if (active) {
                icController.beginCursorSession(currentInputConnection)
            } else {
                icController.endCursorSession()
            }
        }

        override fun onTrackpadMove(dxSteps: Int, dySteps: Int) {
            flushPendingEnterCommitBeforeNextInput()
            if (currentPreedit.isNotEmpty()) {
                if (dxSteps != 0 && inputMode != KeyboardInputMode.EN_QWERTY) {
                    val res = app.engineManager.japanese().movePreeditCursor(dxSteps)
                    if (res.consumed) {
                        applyEngineResult(res)
                    }
                }
                return
            }
            lastCommittedContext = ""
            icController.moveCursor(currentInputConnection, dxSteps, dySteps, editorInfo = currentInputEditorInfo)
        }

        override fun onLongPressEditShortcut(shortcut: EditShortcut) {
            flushPendingEnterCommitBeforeNextInput()
            commitComposingWithMirrorFallback()
            lastCommittedContext = ""
            icController.performEditShortcut(currentInputConnection, shortcut)
        }

        override fun onHapticFeedback(strong: Boolean) {
            triggerHaptic(strong)
        }
    }

    companion object {
        /**
         * Resolves the reading passed to on-device Zenzai AI Live Conversion:
         * When [spatialTypoCorrectionEnabled] is ON and no personal learned override applies,
         * if Mozc's #1 native candidate is flagged `TYPING_CORRECTION` with a same-length kana
         * corrected reading (e.g. "やんしょん" -> "まんしょん", >= 3 chars, never forward completion),
         * feeds the corrected reading to AI so live conversion also rescues spatial flick/tap typos.
         */
        fun resolveAiInputReading(
            rawPreedit: String,
            candidates: List<CandidateItem>,
            spatialTypoCorrectionEnabled: Boolean,
            hasLearnedPreference: Boolean
        ): String {
            if (!spatialTypoCorrectionEnabled || hasLearnedPreference || rawPreedit.length < 3) {
                return rawPreedit
            }
            val topNative = candidates.firstOrNull { !it.isSynthetic && !it.isFromUserDictionary } ?: return rawPreedit
            if (!topNative.isTypingCorrection) return rawPreedit
            val corrected = topNative.reading.trim()
            if (corrected.isEmpty() || corrected == rawPreedit) return rawPreedit
            if (corrected.length != rawPreedit.length) return rawPreedit
            if (corrected.any { it.code < 0x3000 }) return rawPreedit
            return corrected
        }

        /**
         * Resolves initial `(reading, word)` values for the User Dictionary quick-register dialog
         * triggered by long-pressing a candidate in the conversion strip.
         */
        fun resolveDictionaryPrefill(
            currentPreedit: String,
            candidate: CandidateItem
        ): Pair<String, String> {
            val word = candidate.value.trim()
            val rawReading = currentPreedit.trim().ifEmpty { candidate.reading.trim() }
            val reading = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(rawReading)
            return reading to word
        }

        /**
         * Resolves the effective Japanese input mode for the device's current orientation
         * according to the user's configured portrait & landscape Japanese keyboard layouts.
         */
        fun resolveJapaneseModeForOrientation(
            isLandscape: Boolean,
            portraitLayout: JapaneseKeyboardLayout = JapaneseKeyboardLayout.TWELVE_KEY,
            landscapeLayout: JapaneseKeyboardLayout = JapaneseKeyboardLayout.QWERTY_ROMAJI
        ): KeyboardInputMode = if (isLandscape) {
            landscapeLayout.toInputMode()
        } else {
            portraitLayout.toInputMode()
        }

        const val MIRROR_BACKGROUND_DEBOUNCE_CAP_MS = 70L
        const val MIRROR_BACKSPACE_DEBOUNCE_MS = 180L
        const val MIRROR_BACKSPACE_SETTLE_DELAY_MS = 550L
        const val MIRROR_ENTER_AI_WAIT_TIMEOUT_MS = 600L
        private const val EXPLICIT_HIRAGANA_LIVE_SENTINEL = "\u0000LIVE_HIRA"

        /**
         * Returns true when [preedit] ends with sentence/clause-boundary punctuation where
         * mirror-mode AI inference and editor reflection should fire immediately (0ms delay).
         */
        fun isSentenceBoundaryTail(preedit: String): Boolean {
            if (preedit.isEmpty()) return false
            return when (preedit.last()) {
                '。', '、', '！', '？', '!', '?', '．', '，' -> true
                else -> false
            }
        }

        /**
         * Resolves background AI inference debounce:
         * - When [mirrorModeActive] is false (事前反映 OFF): preserves [configuredDebounceMs] unchanged.
         * - When [mirrorModeActive] is true (事前反映 ON): fires immediately (0ms) on sentence punctuation,
         *   uses [MIRROR_BACKSPACE_DEBOUNCE_MS] right after Backspace to avoid wasted decode churn during
         *   continuous deletion, and caps normal typing debounce to [MIRROR_BACKGROUND_DEBOUNCE_CAP_MS].
         */
        fun resolveAiDebounceMs(
            configuredDebounceMs: Int,
            mirrorModeActive: Boolean,
            preedit: String,
            afterBackspace: Boolean = false
        ): Long {
            val base = configuredDebounceMs.coerceIn(40, 500).toLong()
            if (!mirrorModeActive) return base
            if (isSentenceBoundaryTail(preedit)) return 0L
            if (afterBackspace) return MIRROR_BACKSPACE_DEBOUNCE_MS
            return minOf(base, MIRROR_BACKGROUND_DEBOUNCE_CAP_MS)
        }

        /**
         * Resolves how long after the latest keystroke mirror mode waits before rewriting the host editor.
         * Sentence punctuation flushes immediately (0ms). After Backspace, extends settle wait to at least
         * [MIRROR_BACKSPACE_SETTLE_DELAY_MS] (~550ms) so intermediate Kanji do not flicker while deleting.
         */
        fun resolveMirrorEditorSettleMs(
            configuredSettleMs: Int,
            preedit: String,
            afterBackspace: Boolean = false
        ): Long {
            if (isSentenceBoundaryTail(preedit)) return 0L
            val base = configuredSettleMs.coerceIn(0, 600).toLong()
            return if (afterBackspace) maxOf(base, MIRROR_BACKSPACE_SETTLE_DELAY_MS) else base
        }

        fun computeRemainingMirrorDelayMs(settleMs: Long, elapsedSinceEditMs: Long): Long {
            return (settleMs - elapsedSinceEditMs.coerceAtLeast(0L)).coerceAtLeast(0L)
        }

        /**
         * Fallback conversion candidate used ONLY in Mirror ON mode when Enter commit's AI wait
         * times out or yields empty, preventing accidental raw-Hiragana commits.
         */
        fun selectMirrorEnterFallbackCandidate(
            preedit: String,
            candidates: List<CandidateItem>,
            allowUserDictionary: Boolean = false,
            preferredUserDictValue: String? = null
        ): CandidateItem? {
            if (preedit.length < 2 || candidates.isEmpty()) return null
            val liveFallback = LiveConversionHelper.selectLiveCandidate(
                preedit = preedit,
                candidates = candidates,
                preferAi = true,
                preferredUserDictValue = preferredUserDictValue,
                allowUserDictionaryInNativeFallback = allowUserDictionary,
                strictAiOnly = false
            )
            if (liveFallback != null &&
                liveFallback.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE &&
                liveFallback.value != preedit
            ) {
                return liveFallback
            }
            return candidates.firstOrNull { cand ->
                !cand.isSynthetic &&
                    (allowUserDictionary || !cand.isFromUserDictionary) &&
                    cand.value.isNotBlank() &&
                    cand.value != preedit &&
                    (cand.reading.isEmpty() || cand.reading == preedit) &&
                    !cand.annotation.contains("絵文字") &&
                    !cand.annotation.equals("emoji", ignoreCase = true)
            }
        }

        /**
         * Determines what composing text to display inside the host editor during Live Conversion.
         * - When AI is enabled and [applyLiveToEditor] is true, reflects ONLY finalized AI candidates
         *   into the input box and holds [staleAiPreview] while typing subsequent characters until the
         *   next AI conversion finishes (zero Hiragana/Katakana flicker, matching the 2nd-row wait behavior!).
         */
        fun resolveEditorComposingDisplayText(
            preedit: String,
            liveCandidate: CandidateItem?,
            applyLiveToEditor: Boolean,
            aiEnabled: Boolean,
            cursorAtEnd: Boolean,
            staleAiPreview: String = "",
            staleAiPreedit: String = ""
        ): String {
            if (preedit.length < 2 || !applyLiveToEditor || !cursorAtEnd) return preedit
            if (liveCandidate != null && liveCandidate.value.isNotEmpty() &&
                liveCandidate.annotation != LiveConversionHelper.ANNOTATION_LIVE_BRIDGE
            ) {
                if (!aiEnabled ||
                    liveCandidate.annotation == "AI" ||
                    liveCandidate.annotation == LiveConversionHelper.ANNOTATION_LIVE_LEARNED ||
                    liveCandidate.annotation == LiveConversionHelper.ANNOTATION_LIVE_USER_DICT
                ) {
                    return liveCandidate.value
                }
            }
            if (aiEnabled && preedit.length >= 2 && staleAiPreview.isNotEmpty()) {
                // Keep confirmed AI prefix intact (zero Kanji->Hiragana flicker) while immediately
                // appending newly typed unmirrored suffix so the editor never freezes or drops text on Send!
                if (staleAiPreedit.isNotEmpty() &&
                    preedit.length > staleAiPreedit.length &&
                    preedit.startsWith(staleAiPreedit)
                ) {
                    return staleAiPreview + preedit.substring(staleAiPreedit.length)
                }
                return staleAiPreview
            }
            return preedit
        }

        /**
         * Computes any trailing composing characters that must remain in composing state after
         * partially committing a prefix candidate (e.g. preedit "くりぼっち" -> commit "クリ"
         * with reading "くり" OR cursor at index 2 -> trailing remainder "ぼっち").
         */
        fun computeTrailingRemainder(
            preedit: String,
            cursor: Int,
            candidateReading: String
        ): String {
            if (preedit.isEmpty()) return ""
            if (cursor in 1 until preedit.length) {
                return preedit.substring(cursor)
            }
            val r = candidateReading.trim()
            if (r.isNotEmpty() && r.length < preedit.length && preedit.startsWith(r)) {
                return preedit.substring(r.length)
            }
            return ""
        }

        /**
         * Decides whether to re-compose [trailingRemainder] after a commit that returned an empty preedit.
         *
         * Critically, when native Mozc commits a non-synthetic candidate with the cursor at the end
         * (`!hasExplicitCursorSplit`), Mozc C++ natively returns `res.preedit` for every genuine partial
         * suggestion; an empty `res.preedit` means Mozc already consumed the entire input (for example,
         * typing/spelling correction where `word.key` was 1 char shorter than preedit). Re-inserting
         * [trailingRemainder] in that case would duplicate the ending (e.g. "ありがとうう").
         */
        fun shouldRecoverTrailingRemainder(
            hasExplicitCursorSplit: Boolean,
            isSyntheticCandidate: Boolean,
            isNativeMozcActive: Boolean,
            mozcReturnedPreedit: String,
            committedText: String,
            trailingRemainder: String
        ): Boolean {
            if (mozcReturnedPreedit.isNotEmpty() || trailingRemainder.isEmpty()) return false
            // Never duplicate trailing characters when the committed text already ends with them
            // (e.g. user tapped a full-preedit candidate "クリぼっち" while cursor was at "くり|ぼっち").
            if (committedText.endsWith(trailingRemainder)) return false
            if (hasExplicitCursorSplit) return true
            if (isSyntheticCandidate || !isNativeMozcActive) return true
            return false
        }
    }
}
