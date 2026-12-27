package io.github.miniime.keyboard.data

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import io.github.miniime.keyboard.engine.ZenzaiPromptFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Watches Android's system ClipboardManager and records non-sensitive text clips
 * into Room DB while enforcing privacy settings (private mode, password fields,
 * EXTRA_IS_SENSITIVE), retention limits, max item count, and max character limit.
 */
class ClipboardMonitor(
    context: Context,
    private val clipboardDao: ClipboardDao,
    private val settingsRepository: SettingsRepository
) {
    private val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()

    @Volatile
    private var started = false

    @Volatile
    var suppressCaptureForPasswordField: Boolean = false

    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        try {
            if (suppressCaptureForPasswordField) return@OnPrimaryClipChangedListener
            val quickSettings = settingsRepository.current()
            if (settingsRepository.isLoaded() && (!quickSettings.clipboardEnabled || quickSettings.privateModeEnabled)) {
                return@OnPrimaryClipChangedListener
            }

            val clip = clipboardManager.primaryClip ?: return@OnPrimaryClipChangedListener
            val desc = clip.description
            if (desc?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true) {
                return@OnPrimaryClipChangedListener
            }
            if (clip.itemCount <= 0) return@OnPrimaryClipChangedListener
            val rawCharSeq = clip.getItemAt(0).text ?: return@OnPrimaryClipChangedListener
            if (rawCharSeq.isEmpty()) return@OnPrimaryClipChangedListener

            // Truncate BEFORE converting to String so multi-MB clips never allocate on the Main thread.
            // Use full upper bound (20000) before DataStore finishes loading so cold-boot clips aren't cut prematurely.
            val maxChars = if (settingsRepository.isLoaded()) {
                quickSettings.clipboardMaxCharsPerItem.coerceIn(50, 20000)
            } else {
                20000
            }
            val rawTruncated = if (rawCharSeq.length > maxChars) {
                var end = maxChars
                if (end > 0 && Character.isHighSurrogate(rawCharSeq[end - 1])) end--
                rawCharSeq.subSequence(0, end).toString()
            } else {
                rawCharSeq.toString()
            }
            if (rawTruncated.isBlank()) return@OnPrimaryClipChangedListener

            scope.launch {
                val persistedSettings = settingsRepository.awaitLoaded()
                if (!persistedSettings.clipboardEnabled || persistedSettings.privateModeEnabled || suppressCaptureForPasswordField) {
                    return@launch
                }
                val finalMaxChars = persistedSettings.clipboardMaxCharsPerItem.coerceIn(50, 20000)
                val finalText = ZenzaiPromptFormatter.takeSurrogateSafe(rawTruncated, finalMaxChars)
                if (finalText.isNotBlank()) {
                    recordClip(finalText, persistedSettings)
                }
            }
        } catch (_: Throwable) {
            // Protect IME process against OEM/IPC SecurityException or binder failures
        }
    }

    fun start() {
        synchronized(this) {
            if (started) return
            try {
                clipboardManager.addPrimaryClipChangedListener(listener)
                started = true
            } catch (_: Throwable) {
            }
        }
    }

    fun stop() {
        synchronized(this) {
            if (!started) return
            try {
                clipboardManager.removePrimaryClipChangedListener(listener)
            } catch (_: Throwable) {
            } finally {
                started = false
            }
        }
    }

    suspend fun recordClip(text: String, settings: ImeSettings = settingsRepository.current()) = writeMutex.withLock {
        val now = System.currentTimeMillis()
        val existing = clipboardDao.findByText(text)
        if (existing != null) {
            clipboardDao.update(existing.copy(timestamp = now))
        } else {
            clipboardDao.insert(ClipboardEntity(text = text, timestamp = now, pinned = false))
        }
        pruneLocked(settings)
    }

    suspend fun prune(settings: ImeSettings = settingsRepository.current()) = writeMutex.withLock {
        pruneLocked(settings)
    }

    private suspend fun pruneLocked(settings: ImeSettings) {
        if (settings.clipboardRetentionHours > 0) {
            val cutoff = System.currentTimeMillis() - settings.clipboardRetentionHours * 3600_000L
            clipboardDao.deleteExpiredUnpinned(cutoff)
        }
        clipboardDao.trimUnpinnedToLimit(settings.clipboardMaxItems.coerceIn(5, 500))
    }
}
