package io.github.miniime.keyboard.engine

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.miniime.keyboard.data.RecommendedAiModelCatalog
import io.github.miniime.keyboard.data.ZenzaiPromptFormat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class ZenzaiStatus(
    val libraryLoaded: Boolean = false,
    val modelLoaded: Boolean = false,
    val isLoadingModel: Boolean = false,
    val loadedModelPath: String? = null,
    val modelDisplayName: String? = null,
    val modelSizeBytes: Long = 0L,
    val backendInfo: String = "",
    val lastError: String? = null
)

data class GgufImportResult(
    val filePath: String,
    val displayName: String,
    val sizeBytes: Long,
    val detectedFormat: ZenzaiPromptFormat
)

/**
 * 100% offline on-device neural Japanese conversion engine powered by Zenzai GGUF + llama.cpp.
 *
 * - Runs all model loading and token generation on a single dedicated background worker thread
 * - Supports instant mid-decode lock-free cancellation whenever the user types another key
 * - Stores user-imported `.gguf` model files locally under `filesDir/zenzai_models/`
 * - Zero network usage (strictly compatible with ZERO INTERNET permission)
 */
class ZenzaiAiEngine(context: Context) {

    companion object {
        private const val TAG = "MiniIme.ZenzaiAi"
        private const val MODELS_DIR = "zenzai_models"
        private const val DEFAULT_CONTEXT_SIZE = 512
        private const val MIN_FREE_RAM_MB = 180L
        private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())
    }

    private val appContext = context.applicationContext
    private val workerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "miniime-zenzai-worker").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }
    private val workerDispatcher = workerExecutor.asCoroutineDispatcher()
    private val generationCounter = AtomicLong(0L)

    private var loadedThreads: Int = -1
    private var loadedPath: String? = null

    private val _status = MutableStateFlow(ZenzaiStatus())
    val status: StateFlow<ZenzaiStatus> = _status.asStateFlow()

    fun isReady(): Boolean {
        val s = _status.value
        return s.libraryLoaded && s.modelLoaded && !s.isLoadingModel
    }

    /**
     * Checks native library availability without loading any GGUF model yet.
     */
    fun probeNativeLibrary(): Boolean {
        val loaded = ZenzaiJni.ensureLoaded()
        val info = if (loaded) {
            try {
                ZenzaiJni.nativeGetBackendInfo()
            } catch (_: Throwable) {
                "llama.cpp"
            }
        } else {
            ""
        }
        _status.value = _status.value.copy(
            libraryLoaded = loaded,
            backendInfo = info,
            lastError = if (loaded) _status.value.lastError else ZenzaiJni.getLastError()
        )
        return loaded
    }

    /**
     * Immediately interrupts any in-flight llama.cpp token generation.
     * Safe to call from the Main thread with zero blocking!
     */
    fun cancelInFlight(): Long {
        val nextGen = generationCounter.incrementAndGet()
        if (ZenzaiJni.isLibraryLoaded()) {
            ZenzaiJni.nativeSetLatestGeneration(nextGen)
        }
        return nextGen
    }

    /**
     * Force-aborts ALL running/waiting native inferences (including manual diagnostic tests with gen < 0)
     * before dispatching model unload/reload/delete onto the single-threaded worker.
     */
    fun forceAbortInFlight(): Long {
        if (ZenzaiJni.isLibraryLoaded()) {
            ZenzaiJni.tryForceAbort()
        }
        return cancelInFlight()
    }

    /**
     * Imports a user-selected `.gguf` file via Android Storage Access Framework (SAF) into app storage.
     * Verifies the 4-byte `GGUF` magic header so non-GGUF files fail cleanly with a clear Japanese message.
     */
    suspend fun importModelFromUri(uri: Uri, rawDisplayName: String): Result<GgufImportResult> {
        forceAbortInFlight()
        return withContext(workerDispatcher) {
            val safeName = rawDisplayName
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "zenzai_model.gguf" }
            val modelsDir = File(appContext.filesDir, MODELS_DIR).apply { mkdirs() }
            val tempFile = File(modelsDir, "importing_${System.currentTimeMillis()}.tmp")
            var movedToFinal = false
            try {
                var totalBytes = 0L
                val inputStream = appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("選択されたファイルを開けませんでした")

                inputStream.use { input ->
                    val header = ByteArray(4)
                    var headerRead = 0
                    while (headerRead < 4) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(header, headerRead, 4 - headerRead)
                        if (n <= 0) break
                        headerRead += n
                    }
                    if (headerRead < 4 || !header.contentEquals(GGUF_MAGIC)) {
                        throw IllegalArgumentException("有効な GGUF モデルファイルではありません（先頭ヘッダが GGUF と一致しません）")
                    }
                    FileOutputStream(tempFile).use { out ->
                        out.write(header, 0, 4)
                        totalBytes = 4L
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            totalBytes += read
                        }
                    }
                }

                currentCoroutineContext().ensureActive()

                // Unload existing model only after the new file has been fully copied
                cancelInFlight()
                unloadInternal()
                modelsDir.listFiles()?.forEach { existing ->
                    if (existing != tempFile) existing.delete()
                }

                val finalFile = File(modelsDir, safeName)
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }
                movedToFinal = true

                val (resolvedDisplayName, resolvedFormat) =
                    RecommendedAiModelCatalog.resolveDisplayNameAndFormat(
                        rawDisplayName = rawDisplayName.ifBlank { safeName },
                        sizeBytes = totalBytes
                    )

                Result.success(
                    GgufImportResult(
                        filePath = finalFile.absolutePath,
                        displayName = resolvedDisplayName,
                        sizeBytes = totalBytes,
                        detectedFormat = resolvedFormat
                    )
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                if (!movedToFinal && tempFile.exists()) {
                    runCatching { tempFile.delete() }
                }
            }
        }
    }

    /**
     * Ensures the configured GGUF model is loaded in RAM (or unloads if disabled / missing).
     * When only [threads] changed on an already-loaded model, updates threads dynamically without a full GGUF reload.
     */
    suspend fun syncModelState(
        enabled: Boolean,
        modelPath: String?,
        displayName: String?,
        threads: Int,
        forceReload: Boolean = false
    ): Boolean {
        val clampedThreads = threads.coerceIn(1, 8)
        // Interrupt any running inference (including diagnostics) BEFORE queueing on the single worker
        if (forceReload || !enabled || modelPath.isNullOrBlank() || loadedPath != modelPath) {
            forceAbortInFlight()
        }
        return withContext(workerDispatcher) {
            val libOk = probeNativeLibrary()
            if (!enabled || modelPath.isNullOrBlank()) {
                unloadInternal()
                _status.value = _status.value.copy(
                    modelLoaded = false,
                    isLoadingModel = false,
                    loadedModelPath = null,
                    modelDisplayName = displayName,
                    modelSizeBytes = modelPath?.let { File(it).takeIf(File::exists)?.length() } ?: 0L,
                    lastError = if (!libOk) ZenzaiJni.getLastError() else null
                )
                return@withContext false
            }

            val file = File(modelPath)
            if (!file.exists() || !file.isFile) {
                unloadInternal()
                _status.value = _status.value.copy(
                    modelLoaded = false,
                    isLoadingModel = false,
                    loadedModelPath = null,
                    modelDisplayName = displayName,
                    modelSizeBytes = 0L,
                    lastError = "モデルファイルが見つかりません。再度インポートしてください。"
                )
                return@withContext false
            }

            if (!libOk) {
                _status.value = _status.value.copy(
                    modelLoaded = false,
                    isLoadingModel = false,
                    loadedModelPath = null,
                    modelDisplayName = displayName ?: file.name,
                    modelSizeBytes = file.length(),
                    lastError = ZenzaiJni.getLastError()
                )
                return@withContext false
            }

            if (!forceReload && _status.value.modelLoaded && loadedPath == modelPath) {
                if (loadedThreads == clampedThreads) {
                    return@withContext true
                }
                if (ZenzaiJni.trySetThreads(clampedThreads)) {
                    loadedThreads = clampedThreads
                    return@withContext true
                }
            }

            // Free any previously loaded model BEFORE measuring available RAM for the new model
            if (loadedPath != null) {
                unloadInternal()
            }

            // Guard against extreme low-RAM conditions
            val am = appContext.getSystemService(ActivityManager::class.java)
            if (am != null) {
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                val availMb = memInfo.availMem / (1024L * 1024L)
                val modelMb = file.length() / (1024L * 1024L)
                if (memInfo.lowMemory || availMb < MIN_FREE_RAM_MB || availMb < modelMb + 96L) {
                    _status.value = _status.value.copy(
                        modelLoaded = false,
                        isLoadingModel = false,
                        loadedModelPath = null,
                        modelDisplayName = displayName ?: file.name,
                        modelSizeBytes = file.length(),
                        lastError = "空きメモリ不足のためモデル読込を見送りました（空き ${availMb}MB / モデル ${modelMb}MB）"
                    )
                    return@withContext false
                }
            }

            _status.value = _status.value.copy(
                isLoadingModel = true,
                modelDisplayName = displayName ?: file.name,
                modelSizeBytes = file.length(),
                lastError = null
            )

            val ok = try {
                ZenzaiJni.nativeLoadModel(file.absolutePath, clampedThreads, DEFAULT_CONTEXT_SIZE)
            } catch (t: Throwable) {
                Log.e(TAG, "Exception loading Zenzai GGUF model", t)
                false
            }

            if (ok) {
                loadedPath = modelPath
                loadedThreads = clampedThreads
                _status.value = _status.value.copy(
                    modelLoaded = true,
                    isLoadingModel = false,
                    loadedModelPath = modelPath,
                    modelDisplayName = displayName ?: file.name,
                    modelSizeBytes = file.length(),
                    lastError = null
                )
            } else {
                loadedPath = null
                loadedThreads = -1
                _status.value = _status.value.copy(
                    modelLoaded = false,
                    isLoadingModel = false,
                    loadedModelPath = null,
                    modelDisplayName = displayName ?: file.name,
                    modelSizeBytes = file.length(),
                    lastError = "GGUF モデルの読み込みに失敗しました（対応形式か確認してください）"
                )
            }
            ok
        }
    }

    /**
     * Runs on-device Zenzai Kana-Kanji inference for [preedit] with optional [leftContext].
     * Pass [generation] < 0 for an explicit manual test conversion that will not be cancelled by IME events.
     */
    suspend fun convert(
        preedit: String,
        leftContext: String,
        format: ZenzaiPromptFormat,
        maxContextChars: Int,
        generation: Long
    ): String? {
        if (preedit.length < 2 || !isReady()) return null
        if (generation >= 0L && generationCounter.get() != generation) return null

        val prompt = ZenzaiPromptFormatter.buildPrompt(
            preedit = preedit,
            leftContext = leftContext,
            format = format,
            maxContextChars = maxContextChars
        )
        val promptBytes = prompt.toByteArray(Charsets.UTF_8)
        val maxTokens = (preedit.length * 2 + 16).coerceIn(24, 140)

        return withContext(workerDispatcher) {
            if ((generation >= 0L && generationCounter.get() != generation) || !isReady()) {
                return@withContext null
            }
            val rawBytes = try {
                ZenzaiJni.nativeConvert(promptBytes, maxTokens, generation)
            } catch (t: Throwable) {
                Log.e(TAG, "Zenzai nativeConvert failed", t)
                null
            } ?: return@withContext null

            if (generation >= 0L && generationCounter.get() != generation) {
                return@withContext null
            }
            val decoded = String(rawBytes, Charsets.UTF_8)
            ZenzaiPromptFormatter.cleanOutput(decoded, preedit)
        }
    }

    /**
     * Explicit test conversion invoked from Settings UI: never cancelled by background IME focus events,
     * and returns both the converted text and native diagnostic trace for transparent troubleshooting.
     */
    suspend fun runDiagnosticTest(
        preedit: String,
        leftContext: String,
        format: ZenzaiPromptFormat,
        maxContextChars: Int
    ): Pair<String?, String> = withContext(workerDispatcher) {
        if (preedit.length < 2 || !isReady()) {
            val diag = if (ZenzaiJni.isLibraryLoaded()) {
                runCatching { ZenzaiJni.nativeGetLastDiag().orEmpty() }.getOrDefault("")
            } else {
                "lib_not_loaded"
            }
            return@withContext null to diag
        }
        val prompt = ZenzaiPromptFormatter.buildPrompt(
            preedit = preedit,
            leftContext = leftContext,
            format = format,
            maxContextChars = maxContextChars
        )
        val promptBytes = prompt.toByteArray(Charsets.UTF_8)
        val maxTokens = (preedit.length * 2 + 16).coerceIn(24, 140)
        val rawBytes = try {
            ZenzaiJni.nativeConvert(promptBytes, maxTokens, -1L)
        } catch (t: Throwable) {
            Log.e(TAG, "Zenzai diagnostic nativeConvert failed", t)
            null
        }
        val result = rawBytes?.let { ZenzaiPromptFormatter.cleanOutput(String(it, Charsets.UTF_8), preedit) }
        val diag = if (ZenzaiJni.isLibraryLoaded()) {
            runCatching { ZenzaiJni.nativeGetLastDiag().orEmpty() }.getOrDefault("")
        } else {
            "lib_not_loaded"
        }
        result to diag
    }

    suspend fun deleteImportedModel(modelPath: String?) {
        forceAbortInFlight()
        withContext(workerDispatcher) {
            unloadInternal()
            if (!modelPath.isNullOrBlank()) {
                runCatching { File(modelPath).delete() }
            }
            File(appContext.filesDir, MODELS_DIR).listFiles()?.forEach { it.delete() }
            _status.value = _status.value.copy(
                modelLoaded = false,
                isLoadingModel = false,
                loadedModelPath = null,
                modelDisplayName = null,
                modelSizeBytes = 0L,
                lastError = null
            )
        }
    }

    fun shutdown() {
        forceAbortInFlight()
        workerExecutor.execute { unloadInternal() }
        workerExecutor.shutdown()
    }

    private fun unloadInternal() {
        if (ZenzaiJni.isLibraryLoaded() && loadedPath != null) {
            try {
                ZenzaiJni.nativeUnloadModel()
            } catch (_: Throwable) {
            }
        }
        loadedPath = null
        loadedThreads = -1
        _status.value = _status.value.copy(
            modelLoaded = false,
            loadedModelPath = null
        )
    }
}
