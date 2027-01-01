package io.github.miniime.keyboard.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

private val Context.imeDataStore: DataStore<Preferences> by preferencesDataStore(name = "mini_ime_settings")

class SettingsRepository(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val settingsKey = stringPreferencesKey("ime_settings_json")
    private val initialLoaded = CompletableDeferred<ImeSettings>()

    val settingsFlow: StateFlow<ImeSettings> = context.imeDataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val raw = prefs[settingsKey]
            val parsed = if (raw.isNullOrBlank()) {
                ImeSettings()
            } else {
                try {
                    json.decodeFromString<ImeSettings>(raw)
                } catch (_: Throwable) {
                    ImeSettings()
                }
            }
            sanitize(parsed)
        }
        .onEach { loaded ->
            if (!initialLoaded.isCompleted) {
                initialLoaded.complete(loaded)
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = ImeSettings()
        )

    fun current(): ImeSettings = settingsFlow.value

    fun isLoaded(): Boolean = initialLoaded.isCompleted

    /**
     * Suspends until the first real emission from DataStore completes so startup pruning,
     * backup export, and clipboard capture never act on hardcoded defaults.
     */
    suspend fun awaitLoaded(): ImeSettings = initialLoaded.await()

    suspend fun update(transform: (ImeSettings) -> ImeSettings) {
        context.imeDataStore.edit { prefs ->
            val current = prefs[settingsKey]?.let {
                try {
                    sanitize(json.decodeFromString<ImeSettings>(it))
                } catch (_: Throwable) {
                    ImeSettings()
                }
            } ?: ImeSettings()
            val updated = sanitize(transform(current))
            prefs[settingsKey] = json.encodeToString(updated)
        }
    }

    suspend fun replaceAll(settings: ImeSettings) {
        val safe = sanitize(settings)
        context.imeDataStore.edit { prefs ->
            prefs[settingsKey] = json.encodeToString(safe)
        }
    }

    suspend fun resetToDefaults() {
        replaceAll(ImeSettings())
    }

    companion object {
        fun isValidWebSearchUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (trimmed.isEmpty() || trimmed.length > 2048) return false
            if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return false
            return try {
                val parsed = URI(trimmed)
                val scheme = parsed.scheme?.lowercase()
                (scheme == "https" || scheme == "http") && !parsed.host.isNullOrBlank()
            } catch (_: Throwable) {
                false
            }
        }

        fun isValidSearchUrlTemplate(template: String): Boolean {
            val trimmed = template.trim()
            if (trimmed.isEmpty() || trimmed.length > 2048) return false
            if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return false
            val probe = trimmed.replace("%s", "test")
            return isValidWebSearchUrl(probe)
        }

        fun sanitizeSearchUrlTemplate(template: String): String {
            val trimmed = template.trim()
            return if (isValidSearchUrlTemplate(trimmed)) {
                trimmed
            } else {
                SearchEnginePreset.GOOGLE.urlTemplate
            }
        }

        fun sanitizeEnBottomKey(raw: String, fallback: String): String {
            val cleaned = raw.filter { !it.isISOControl() && !it.isWhitespace() }
            if (cleaned.isEmpty()) return fallback
            // Preserve surrogate pairs cleanly while capping to 2 visible code points
            val sb = StringBuilder(2)
            var idx = 0
            var count = 0
            while (idx < cleaned.length && count < 2) {
                val cp = cleaned.codePointAt(idx)
                sb.appendCodePoint(cp)
                idx += Character.charCount(cp)
                count++
            }
            return sb.toString().ifEmpty { fallback }
        }

        fun sanitize(s: ImeSettings): ImeSettings = s.copy(
            flickSensitivityDp = s.flickSensitivityDp.coerceIn(8f, 40f),
            flickIndicatorThicknessDp = s.flickIndicatorThicknessDp.coerceIn(1.5f, 12f),
            flickIndicatorLengthRatio = s.flickIndicatorLengthRatio.coerceIn(0.2f, 0.95f),
            aiDebounceMs = s.aiDebounceMs.coerceIn(0, 1000),
            liveMirrorSettleDelayMs = s.liveMirrorSettleDelayMs.coerceIn(0, 600),
            aiThreads = s.aiThreads.coerceIn(1, 8),
            aiContextMaxChars = s.aiContextMaxChars.coerceIn(0, 120),
            learningMaxReadingChars = s.learningMaxReadingChars.coerceIn(4, 20),
            enBottomCustomKey1 = sanitizeEnBottomKey(s.enBottomCustomKey1, "!"),
            enBottomCustomKey2 = sanitizeEnBottomKey(s.enBottomCustomKey2, "?"),
            oneHandedWidthRatio = s.oneHandedWidthRatio.coerceIn(0.65f, 0.95f),
            hapticStrengthMs = s.hapticStrengthMs.coerceIn(1, 60),
            trackpadSensitivityDp = s.trackpadSensitivityDp.coerceIn(6f, 36f),
            aiRowTrackpadSensitivityDp = s.aiRowTrackpadSensitivityDp.coerceIn(6f, 36f),
            experimentalLongPressDelayMs = s.experimentalLongPressDelayMs.coerceIn(150, 600),
            experimentalHoldSlideDistanceDp = s.experimentalHoldSlideDistanceDp.coerceIn(8f, 36f),
            experimentalCircularTurnAngleDeg = s.experimentalCircularTurnAngleDeg.coerceIn(25f, 90f),
            experimentalSlideRoundTripDistanceDp = s.experimentalSlideRoundTripDistanceDp.coerceIn(8f, 32f),
            experimentalDeepFlickExtraDistanceDp = s.experimentalDeepFlickExtraDistanceDp.coerceIn(12f, 48f),
            experimentalReturnFlickPullbackDp = s.experimentalReturnFlickPullbackDp.coerceIn(6f, 28f),
            clipboardMaxItems = s.clipboardMaxItems.coerceIn(5, 500),
            clipboardRetentionHours = if (s.clipboardRetentionHours <= 0) -1 else s.clipboardRetentionHours.coerceIn(1, 8760),
            clipboardMaxCharsPerItem = s.clipboardMaxCharsPerItem.coerceIn(50, 20000),
            clipboardPreviewLines = s.clipboardPreviewLines.coerceIn(1, 6),
            customSearchUrlTemplate = sanitizeSearchUrlTemplate(s.customSearchUrlTemplate),
            frostedGlassBlurRadius = s.frostedGlassBlurRadius.coerceIn(0, 100),
            backgroundOpacity = s.backgroundOpacity.coerceIn(0.15f, 1.0f),
            keyboardHeightScale = s.keyboardHeightScale.coerceIn(0.75f, 1.35f),
            horizontalMarginDp = s.horizontalMarginDp.coerceIn(0f, 24f),
            bottomMarginDp = s.bottomMarginDp.coerceIn(0f, 32f),
            panelCornerRadiusDp = s.panelCornerRadiusDp.coerceIn(0f, 32f),
            keyCornerRadiusDp = s.keyCornerRadiusDp.coerceIn(0f, 24f),
            keyFontScale = s.keyFontScale.coerceIn(0.75f, 1.45f),
            backgroundImageDimAlpha = s.backgroundImageDimAlpha.coerceIn(0f, 0.9f)
        )
    }
}
