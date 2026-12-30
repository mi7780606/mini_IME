package io.github.miniime.keyboard

import android.app.Application
import io.github.miniime.keyboard.data.BackupManager
import io.github.miniime.keyboard.data.ClipboardMonitor
import io.github.miniime.keyboard.data.MiniImeDatabase
import io.github.miniime.keyboard.data.SettingsRepository
import io.github.miniime.keyboard.data.TouchCalibrationStore
import io.github.miniime.keyboard.engine.InputEngineManager
import io.github.miniime.keyboard.engine.UserDictWord
import io.github.miniime.keyboard.engine.ZenzaiAiEngine
import io.github.miniime.keyboard.ime.JapaneseEnglishCandidateHelper
import io.github.miniime.keyboard.theme.ThemeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MiniImeApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dictSyncMutex = Mutex()
    private val aiModelReloadNonce = MutableStateFlow(0)

    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var database: MiniImeDatabase
        private set
    lateinit var engineManager: InputEngineManager
        private set
    lateinit var zenzaiAiEngine: ZenzaiAiEngine
        private set
    lateinit var clipboardMonitor: ClipboardMonitor
        private set
    lateinit var themeRepository: ThemeRepository
        private set
    lateinit var backupManager: BackupManager
        private set
    lateinit var touchCalibrationStore: TouchCalibrationStore
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        database = MiniImeDatabase.getInstance(this)
        engineManager = InputEngineManager(this, database.learnedConversionDao())
        zenzaiAiEngine = ZenzaiAiEngine(this)
        themeRepository = ThemeRepository(this)
        touchCalibrationStore = TouchCalibrationStore(this)
        clipboardMonitor = ClipboardMonitor(
            context = this,
            clipboardDao = database.clipboardDao(),
            settingsRepository = settingsRepository
        )
        backupManager = BackupManager(
            settingsRepository = settingsRepository,
            database = database,
            onUserDictionaryChanged = { syncUserDictionaryToEngine() },
            onLearnedConversionsRestored = { restored ->
                val enFreq = engineManager.learningEngine.mergeImported(restored)
                engineManager.englishEngine.restoreLearnedFrequencies(enFreq)
            },
            onSuppressedCandidatesRestored = { suppressed ->
                engineManager.learningEngine.mergeImportedSuppressed(suppressed)
            },
            touchCalibrationProvider = { touchCalibrationStore.current() },
            onTouchCalibrationRestored = { restored ->
                touchCalibrationStore.replaceAll(restored)
            },
            isSafeModelPath = { zenzaiAiEngine.isSafeModelPath(it) },
            isSafeBackgroundPath = { themeRepository.isSafeBackgroundPath(it) }
        )

        // Pre-warm conversion engine, JA->EN/proper noun dictionary, persistent learning & user dictionary off the UI thread.
        // Wait for persisted settings BEFORE pruning clipboard so unlimited / custom limits are never clobbered by defaults.
        appScope.launch {
            touchCalibrationStore.loadFromDisk()
            JapaneseEnglishCandidateHelper.ensureLoaded(this@MiniImeApplication)
            engineManager.ensureInitialized()
            engineManager.loadPersistentLearning()
            syncUserDictionaryToEngine()
            val loadedSettings = settingsRepository.awaitLoaded()
            clipboardMonitor.prune(loadedSettings)
        }

        // Probe native llama.cpp backend and keep imported Zenzai GGUF model synced with persisted settings.
        appScope.launch {
            zenzaiAiEngine.probeNativeLibrary()
            settingsRepository.awaitLoaded()
            var lastPath: String? = null
            var lastNonce = 0
            combine(
                settingsRepository.settingsFlow
                    .map { Triple(it.aiConversionEnabled, it.aiModelPath, it.aiThreads) }
                    .distinctUntilChanged(),
                aiModelReloadNonce
            ) { triple, nonce -> triple to nonce }
                .collectLatest { (triple, nonce) ->
                    val (enabled, modelPath, threads) = triple
                    val forceReload = nonce != lastNonce
                    // Debounce rapid slider changes when only thread count changed
                    if (!forceReload && enabled && modelPath == lastPath && zenzaiAiEngine.isReady()) {
                        delay(200L)
                    }
                    lastPath = modelPath
                    lastNonce = nonce
                    val current = settingsRepository.current()
                    zenzaiAiEngine.syncModelState(
                        enabled = enabled,
                        modelPath = modelPath,
                        displayName = current.aiModelDisplayName,
                        threads = threads,
                        forceReload = forceReload
                    )
                }
        }
    }

    /**
     * Forces ZenzaiAiEngine to reload the current model path (e.g. after re-importing a GGUF
     * file with the exact same sanitized filename).
     */
    fun notifyAiModelFileReplaced() {
        aiModelReloadNonce.value = aiModelReloadNonce.value + 1
    }

    suspend fun syncUserDictionaryToEngine() = dictSyncMutex.withLock {
        val entries = database.userDictionaryDao().getAll().map {
            UserDictWord(
                reading = it.reading,
                word = it.word,
                pos = it.pos,
                comment = it.comment,
                applyToLiveConversion = it.applyToLiveConversion
            )
        }
        engineManager.syncUserDictionary(entries)
    }
}
