package io.github.miniime.keyboard.data

import androidx.room.withTransaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

@Serializable
data class MiniImeBackupPayload(
    val formatVersion: Int = 4,
    val exportedAtEpochMs: Long = System.currentTimeMillis(),
    val settings: ImeSettings = ImeSettings(),
    val snippets: List<SnippetEntity> = emptyList(),
    val pinnedClipboard: List<ClipboardEntity> = emptyList(),
    val userDictionary: List<UserDictionaryEntity> = emptyList(),
    val learnedConversions: List<LearnedConversionEntity> = emptyList(),
    val suppressedCandidates: List<SuppressedCandidateEntity> = emptyList(),
    val touchCalibration: TouchCalibrationProfile? = null
)

class BackupManager(
    private val settingsRepository: SettingsRepository,
    private val database: MiniImeDatabase,
    private val onUserDictionaryChanged: suspend () -> Unit,
    private val onLearnedConversionsRestored: suspend (List<LearnedConversionEntity>) -> Unit = {},
    private val onSuppressedCandidatesRestored: suspend (List<SuppressedCandidateEntity>) -> Unit = {},
    private val touchCalibrationProvider: () -> TouchCalibrationProfile = { TouchCalibrationProfile() },
    private val onTouchCalibrationRestored: (TouchCalibrationProfile) -> Unit = {},
    private val isSafeModelPath: (String) -> Boolean = { false },
    private val isSafeBackgroundPath: (String) -> Boolean = { false }
) {
    companion object {
        private const val MAX_BACKUP_BYTES = 32 * 1024 * 1024 // 32 MB OOM guard

        /**
         * Merges imported backup settings with device-local state while enforcing H-1:
         * NEVER trusts filesystem paths (`aiModelPath`, `backgroundImagePath`) from imported JSON.
         */
        internal fun resolveRestoredSettings(
            imported: ImeSettings,
            existingLocal: ImeSettings,
            isSafeModelPath: (String) -> Boolean,
            isSafeBackgroundPath: (String) -> Boolean
        ): ImeSettings {
            val effectiveAiPath = existingLocal.aiModelPath?.takeIf { isSafeModelPath(it) }
            val effectiveAiName = if (effectiveAiPath != null) existingLocal.aiModelDisplayName else null
            val effectiveBgPath = existingLocal.backgroundImagePath?.takeIf { isSafeBackgroundPath(it) }
            val effectiveThemeMode = if (imported.themeMode == ThemeMode.CUSTOM && existingLocal.activeCustomThemeId == null) {
                ThemeMode.MATERIAL_YOU
            } else {
                imported.themeMode
            }
            return SettingsRepository.sanitize(
                imported.copy(
                    aiModelPath = effectiveAiPath,
                    aiModelDisplayName = effectiveAiName,
                    aiConversionEnabled = imported.aiConversionEnabled && effectiveAiPath != null,
                    backgroundImagePath = effectiveBgPath,
                    activeCustomThemeId = if (effectiveThemeMode == ThemeMode.CUSTOM) existingLocal.activeCustomThemeId else null,
                    themeMode = effectiveThemeMode
                )
            )
        }
    }

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun exportToStream(outputStream: OutputStream): MiniImeBackupPayload {
        val loadedSettings = settingsRepository.awaitLoaded()
        // Never export device-internal filesystem paths in portable backup JSON
        val portableSettings = loadedSettings.copy(
            aiModelPath = null,
            backgroundImagePath = null
        )
        val payload = MiniImeBackupPayload(
            settings = portableSettings,
            snippets = database.snippetDao().getAll(),
            pinnedClipboard = database.clipboardDao().getPinned(),
            userDictionary = database.userDictionaryDao().getAll(),
            learnedConversions = database.learnedConversionDao().getAll(),
            suppressedCandidates = database.learnedConversionDao().getAllSuppressed(),
            touchCalibration = TouchCalibrationStore.sanitizeProfile(touchCalibrationProvider())
        )
        val encoded = json.encodeToString(payload)
        outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(encoded) }
        return payload
    }

    suspend fun importFromStream(inputStream: InputStream): MiniImeBackupPayload {
        val text = readBoundedUtf8(inputStream, MAX_BACKUP_BYTES)
        val payload = json.decodeFromString<MiniImeBackupPayload>(text)
        val existingLocal = settingsRepository.awaitLoaded()

        val sanitizedSettings = resolveRestoredSettings(
            imported = payload.settings,
            existingLocal = existingLocal,
            isSafeModelPath = isSafeModelPath,
            isSafeBackgroundPath = isSafeBackgroundPath
        )

        // Restore all Room tables atomically inside a single transaction (non-destructive merge)
        database.withTransaction {
            val snippetDao = database.snippetDao()
            if (payload.snippets.isNotEmpty()) {
                val existingKeys = snippetDao.getAll().mapTo(HashSet()) { it.title to it.body }
                payload.snippets.forEach { s ->
                    if (s.title.isNotBlank() && s.body.isNotBlank() && existingKeys.add(s.title to s.body)) {
                        snippetDao.insert(s.copy(id = 0L))
                    }
                }
            }

            val clipDao = database.clipboardDao()
            payload.pinnedClipboard.forEach { item ->
                if (item.text.isNotBlank()) {
                    val existing = clipDao.findByText(item.text)
                    if (existing == null) {
                        clipDao.insert(item.copy(id = 0L, pinned = true))
                    } else if (!existing.pinned) {
                        clipDao.setPinned(existing.id, true)
                    }
                }
            }

            val dictDao = database.userDictionaryDao()
            payload.userDictionary.forEach { entry ->
                val r = TsvDictionaryCodec.normalizeReading(entry.reading)
                val w = entry.word.trim()
                if (r.isNotEmpty() && w.isNotEmpty()) {
                    val existing = dictDao.findExact(r, w)
                    if (existing == null) {
                        dictDao.insert(entry.copy(id = 0L, reading = r, word = w))
                    } else if (!existing.applyToLiveConversion && entry.applyToLiveConversion) {
                        dictDao.setApplyToLiveConversion(existing.id, true)
                    }
                }
            }
        }

        settingsRepository.replaceAll(sanitizedSettings)
        onUserDictionaryChanged()
        if (payload.learnedConversions.isNotEmpty()) {
            onLearnedConversionsRestored(payload.learnedConversions)
        }
        if (payload.suppressedCandidates.isNotEmpty()) {
            onSuppressedCandidatesRestored(payload.suppressedCandidates)
        }
        payload.touchCalibration?.let { restoredCal ->
            onTouchCalibrationRestored(TouchCalibrationStore.sanitizeProfile(restoredCal))
        }
        return payload
    }

    private fun readBoundedUtf8(inputStream: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        inputStream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) {
                    throw IllegalArgumentException("バックアップファイルが大きすぎます（上限 32MB）")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
