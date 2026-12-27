package io.github.miniime.keyboard.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class KeyTouchCalibration(
    val offsetXdp: Float = 0f,
    val offsetYdp: Float = 0f,
    val tapSamples: Int = 0,
    val flickAngleDeg: Float = 0f,
    val flickSamples: Int = 0
)

@Serializable
data class TouchCalibrationProfile(
    val twelveKey: Map<Int, KeyTouchCalibration> = emptyMap()
) {
    val totalTapSamples: Int get() = twelveKey.values.sumOf { it.tapSamples }
    val totalFlickSamples: Int get() = twelveKey.values.sumOf { it.flickSamples }
    val averageFlickAngleDeg: Float
        get() {
            val weighted = twelveKey.values.filter { it.flickSamples > 0 }
            if (weighted.isEmpty()) return 0f
            val totalW = weighted.sumOf { it.flickSamples }.coerceAtLeast(1)
            return weighted.sumOf { (it.flickAngleDeg * it.flickSamples).toDouble() }.toFloat() / totalW
        }
}

/**
 * 100% offline personal 12-key touch hitbox & flick-angle calibration store.
 *
 * Uses bounded exponential moving averages (EMA) per 12-key group so the keyboard adapts smoothly
 * to right-hand, left-hand, or two-thumb posture while never drifting beyond safe physical clamps
 * (±4.5dp hitbox offset, ±15° flick axis rotation).
 */
class TouchCalibrationStore(
    private val storageFile: File? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    constructor(context: Context) : this(File(context.filesDir, FILE_NAME))

    companion object {
        private const val FILE_NAME = "touch_calibration_v1.json"
        const val MAX_HITBOX_OFFSET_DP = 4.5f
        const val MAX_OUTLIER_TOUCH_OFFSET_DP = 18f
        const val MAX_FLICK_ANGLE_DEG = 15f
        const val MAX_OUTLIER_FLICK_ERR_DEG = 30f
        const val HITBOX_WARMUP_SAMPLES = 5
        const val FLICK_ANGLE_WARMUP_SAMPLES = 4
        private const val SAVE_DEBOUNCE_MS = 1200L

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun normalizeAngleDeltaDeg(rawDeg: Float): Float {
            var a = rawDeg % 360f
            if (a > 180f) a -= 360f
            if (a < -180f) a += 360f
            return a
        }

        fun updateTapOffset(
            current: KeyTouchCalibration,
            rawDxDp: Float,
            rawDyDp: Float
        ): KeyTouchCalibration {
            if (!rawDxDp.isFinite() || !rawDyDp.isFinite()) return current
            if (kotlin.math.abs(rawDxDp) > MAX_OUTLIER_TOUCH_OFFSET_DP ||
                kotlin.math.abs(rawDyDp) > MAX_OUTLIER_TOUCH_OFFSET_DP
            ) {
                return current
            }
            val clampedDx = rawDxDp.coerceIn(-MAX_HITBOX_OFFSET_DP * 2f, MAX_HITBOX_OFFSET_DP * 2f)
            val clampedDy = rawDyDp.coerceIn(-MAX_HITBOX_OFFSET_DP * 2f, MAX_HITBOX_OFFSET_DP * 2f)
            val alpha = if (current.tapSamples < HITBOX_WARMUP_SAMPLES) 0.16f else 0.07f
            val nextX = if (current.tapSamples == 0) {
                (clampedDx * 0.35f).coerceIn(-MAX_HITBOX_OFFSET_DP, MAX_HITBOX_OFFSET_DP)
            } else {
                (current.offsetXdp * (1f - alpha) + clampedDx * alpha)
                    .coerceIn(-MAX_HITBOX_OFFSET_DP, MAX_HITBOX_OFFSET_DP)
            }
            val nextY = if (current.tapSamples == 0) {
                (clampedDy * 0.35f).coerceIn(-MAX_HITBOX_OFFSET_DP, MAX_HITBOX_OFFSET_DP)
            } else {
                (current.offsetYdp * (1f - alpha) + clampedDy * alpha)
                    .coerceIn(-MAX_HITBOX_OFFSET_DP, MAX_HITBOX_OFFSET_DP)
            }
            return current.copy(
                offsetXdp = nextX,
                offsetYdp = nextY,
                tapSamples = (current.tapSamples + 1).coerceAtMost(100_000)
            )
        }

        fun updateFlickAngle(
            current: KeyTouchCalibration,
            signedAngleErrorDeg: Float
        ): KeyTouchCalibration {
            if (!signedAngleErrorDeg.isFinite()) return current
            val err = normalizeAngleDeltaDeg(signedAngleErrorDeg)
            if (kotlin.math.abs(err) > MAX_OUTLIER_FLICK_ERR_DEG) return current
            val alpha = if (current.flickSamples < FLICK_ANGLE_WARMUP_SAMPLES) 0.18f else 0.09f
            val nextDeg = if (current.flickSamples == 0) {
                (err * 0.35f).coerceIn(-MAX_FLICK_ANGLE_DEG, MAX_FLICK_ANGLE_DEG)
            } else {
                (current.flickAngleDeg * (1f - alpha) + err * alpha)
                    .coerceIn(-MAX_FLICK_ANGLE_DEG, MAX_FLICK_ANGLE_DEG)
            }
            return current.copy(
                flickAngleDeg = nextDeg,
                flickSamples = (current.flickSamples + 1).coerceAtMost(100_000)
            )
        }

        /**
         * Clamps imported or loaded calibration entries to safe physical bounds and drops invalid keys.
         */
        fun sanitizeProfile(raw: TouchCalibrationProfile): TouchCalibrationProfile {
            if (raw.twelveKey.isEmpty()) return TouchCalibrationProfile()
            val cleaned = LinkedHashMap<Int, KeyTouchCalibration>()
            for ((groupIndex, entry) in raw.twelveKey) {
                if (groupIndex !in 0..10) continue
                val safeX = if (entry.offsetXdp.isFinite()) {
                    entry.offsetXdp.coerceIn(-MAX_HITBOX_OFFSET_DP, MAX_HITBOX_OFFSET_DP)
                } else 0f
                val safeY = if (entry.offsetYdp.isFinite()) {
                    entry.offsetYdp.coerceIn(-MAX_HITBOX_OFFSET_DP, MAX_HITBOX_OFFSET_DP)
                } else 0f
                val safeAngle = if (entry.flickAngleDeg.isFinite()) {
                    entry.flickAngleDeg.coerceIn(-MAX_FLICK_ANGLE_DEG, MAX_FLICK_ANGLE_DEG)
                } else 0f
                val safeTap = entry.tapSamples.coerceIn(0, 100_000)
                val safeFlick = entry.flickSamples.coerceIn(0, 100_000)
                if (safeTap > 0 || safeFlick > 0) {
                    cleaned[groupIndex] = KeyTouchCalibration(
                        offsetXdp = safeX,
                        offsetYdp = safeY,
                        tapSamples = safeTap,
                        flickAngleDeg = safeAngle,
                        flickSamples = safeFlick
                    )
                }
            }
            return TouchCalibrationProfile(twelveKey = cleaned)
        }
    }

    private val lock = Any()
    private val _profileFlow = MutableStateFlow(TouchCalibrationProfile())
    val profileFlow: StateFlow<TouchCalibrationProfile> = _profileFlow.asStateFlow()
    private var saveJob: Job? = null

    fun current(): TouchCalibrationProfile = _profileFlow.value

    fun loadFromDisk() {
        val file = storageFile ?: return
        if (!file.exists()) return
        val loaded = runCatching {
            val text = file.readText()
            sanitizeProfile(json.decodeFromString<TouchCalibrationProfile>(text))
        }.getOrNull() ?: return
        synchronized(lock) {
            _profileFlow.value = loaded
        }
    }

    /**
     * Replaces all calibration entries (e.g. from JSON backup restore) and persists immediately.
     */
    fun replaceAll(profile: TouchCalibrationProfile) {
        val sanitized = sanitizeProfile(profile)
        synchronized(lock) {
            _profileFlow.value = sanitized
            saveJob?.cancel()
            saveJob = null
        }
        val file = storageFile ?: return
        if (sanitized.twelveKey.isEmpty()) {
            runCatching { if (file.exists()) file.delete() }
        } else {
            persistAtomically(file, sanitized)
        }
    }

    fun recordConfirmed12KeySample(
        groupIndex: Int,
        rawDxDp: Float?,
        rawDyDp: Float?,
        flickAngleErrorDeg: Float?,
        learnHitbox: Boolean,
        learnFlickAngle: Boolean
    ) {
        if (groupIndex !in 0..10) return
        if (!learnHitbox && !learnFlickAngle) return
        val updatedProfile: TouchCalibrationProfile
        synchronized(lock) {
            val prevProfile = _profileFlow.value
            val prevKey = prevProfile.twelveKey[groupIndex] ?: KeyTouchCalibration()
            var nextKey = prevKey
            if (learnHitbox && rawDxDp != null && rawDyDp != null) {
                nextKey = updateTapOffset(nextKey, rawDxDp, rawDyDp)
            }
            if (learnFlickAngle && flickAngleErrorDeg != null) {
                nextKey = updateFlickAngle(nextKey, flickAngleErrorDeg)
            }
            if (nextKey == prevKey) return
            val nextMap = LinkedHashMap(prevProfile.twelveKey)
            nextMap[groupIndex] = nextKey
            updatedProfile = TouchCalibrationProfile(twelveKey = nextMap)
            _profileFlow.value = updatedProfile
        }
        scheduleSave(updatedProfile)
    }

    fun resetAll() {
        synchronized(lock) {
            _profileFlow.value = TouchCalibrationProfile()
            saveJob?.cancel()
            saveJob = null
        }
        val file = storageFile ?: return
        scope.launch {
            runCatching {
                if (file.exists()) file.delete()
            }
        }
    }

    private fun scheduleSave(profile: TouchCalibrationProfile) {
        val file = storageFile ?: return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DEBOUNCE_MS)
            persistAtomically(file, profile)
        }
    }

    private fun persistAtomically(file: File, profile: TouchCalibrationProfile) {
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(profile))
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }
}
