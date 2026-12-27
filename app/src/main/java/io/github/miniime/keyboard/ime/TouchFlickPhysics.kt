package io.github.miniime.keyboard.ime

import io.github.miniime.keyboard.data.KeyTouchCalibration
import io.github.miniime.keyboard.data.TouchCalibrationStore
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.ProbableKey
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Lightweight recorded pointer coordinate for lift-off drift suppression.
 */
data class TouchSample(
    val x: Float,
    val y: Float,
    val timeMs: Long
)

/**
 * Neighboring key rect used for spatial probability computation (Mozc ProbableKeyEvent).
 */
data class SpatialKeyCandidate(
    val keyCode: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/**
 * Gboard-grade touch & flick physics for 12-key Japanese flick and QWERTY typing.
 * Pure Kotlin (no Android View dependency) so all thresholds, drift filters, angle rotations,
 * hitbox offsets, and Mozc spatial probabilities are fully unit-tested.
 */
object TouchFlickPhysics {

    /**
     * Vertical thumb-aim compensation in dp (human thumbs land ~2.5dp below visual target center).
     */
    const val THUMB_Y_BIAS_DP = 2.5f

    /**
     * Extra horizontal hit-box forgiveness (dp) expanding 12-key kana keys toward the outer side columns
     * (prevents accidentally hitting Undo/◀/▶/Backspace when aiming at あ・た・ま / さ・は・ら).
     */
    const val KANA_SIDE_MARGIN_DP = 2.5f

    /**
     * Minimum hold duration (ms) before QWERTY slide-to-neighbor key correction activates,
     * preventing fast lift-off thumb drift from hijacking adjacent keys.
     */
    const val QWERTY_SLIDE_MIN_HOLD_MS = 140L

    /**
     * Lift-off drift filter timing window: ignore sudden capacitive centroid jumps occurring
     * in the final <= 22ms before ACTION_UP when the finger was already settled or flicking cleanly.
     */
    const val LIFTOFF_WINDOW_MS = 22L
    const val LIFTOFF_MAX_LOOKBACK_MS = 70L
    const val LIFTOFF_MIN_TAP_ELAPSED_MS = 45L
    const val LIFTOFF_JUMP_MIN_DP = 3.5f

    /**
     * Computes effective (biasXdp, biasYdp) for a 12-key group, smoothly blending from the
     * ergonomic baseline (0dp, +2.5dp) into the user's learned per-key offset as samples accumulate.
     */
    fun effective12KeyBiasDp(
        calibration: KeyTouchCalibration?,
        autoHitboxEnabled: Boolean
    ): Pair<Float, Float> {
        if (!autoHitboxEnabled || calibration == null || calibration.tapSamples <= 0) {
            return 0f to THUMB_Y_BIAS_DP
        }
        val weight = (calibration.tapSamples.toFloat() / TouchCalibrationStore.HITBOX_WARMUP_SAMPLES.toFloat())
            .coerceIn(0f, 1f)
        val effX = (calibration.offsetXdp * weight)
            .coerceIn(-TouchCalibrationStore.MAX_HITBOX_OFFSET_DP, TouchCalibrationStore.MAX_HITBOX_OFFSET_DP)
        val effY = (THUMB_Y_BIAS_DP * (1f - weight) + calibration.offsetYdp * weight)
            .coerceIn(-TouchCalibrationStore.MAX_HITBOX_OFFSET_DP, TouchCalibrationStore.MAX_HITBOX_OFFSET_DP)
        return effX to effY
    }

    /**
     * Computes effective flick-axis rotation compensation in degrees for a 12-key group.
     */
    fun effectiveFlickAngleDeg(
        calibration: KeyTouchCalibration?,
        autoAngleEnabled: Boolean
    ): Float {
        if (!autoAngleEnabled || calibration == null || calibration.flickSamples <= 0) return 0f
        val weight = (calibration.flickSamples.toFloat() / TouchCalibrationStore.FLICK_ANGLE_WARMUP_SAMPLES.toFloat())
            .coerceIn(0f, 1f)
        return (calibration.flickAngleDeg * weight)
            .coerceIn(-TouchCalibrationStore.MAX_FLICK_ANGLE_DEG, TouchCalibrationStore.MAX_FLICK_ANGLE_DEG)
    }

    /**
     * Rotates a flick vector (dx, dy) by `-angleDeg` so the user's tilted thumb arc maps onto
     * canonical cardinal axes (RIGHT=0°, DOWN=+90°, LEFT=±180°, UP=-90°).
     */
    fun unrotateFlickVector(dx: Float, dy: Float, angleDeg: Float): Pair<Float, Float> {
        if (abs(angleDeg) < 0.25f) return dx to dy
        val rad = Math.toRadians((-angleDeg).toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return (dx * c - dy * s) to (dx * s + dy * c)
    }

    /**
     * Computes the signed angular error (in degrees, [-180, +180]) of a confirmed non-center flick
     * vector relative to the canonical axis of [direction], or null if the vector is too short.
     */
    fun computeFlickAngleErrorDeg(
        dxPx: Float,
        dyPx: Float,
        direction: FlickDirection,
        density: Float
    ): Float? {
        if (direction == FlickDirection.CENTER) return null
        val safeDensity = density.coerceAtLeast(1f)
        val dxDp = dxPx / safeDensity
        val dyDp = dyPx / safeDensity
        val distDp = hypot(dxDp.toDouble(), dyDp.toDouble()).toFloat()
        if (distDp < 14f) return null
        val actualDeg = Math.toDegrees(atan2(dyDp.toDouble(), dxDp.toDouble())).toFloat()
        val canonicalDeg = when (direction) {
            FlickDirection.RIGHT -> 0f
            FlickDirection.DOWN -> 90f
            FlickDirection.LEFT -> 180f
            FlickDirection.UP -> -90f
            FlickDirection.CENTER -> return null
        }
        return TouchCalibrationStore.normalizeAngleDeltaDeg(actualDeg - canonicalDeg)
    }

    /**
     * Suppresses capacitive lift-off drift occurring in the final <= 22ms before ACTION_UP:
     * - If the finger sat cleanly inside the center tap zone before jumping out on lift-off,
     *   returns the pre-liftoff stable point so taps never turn into unintended flicks.
     * - If the finger had already completed a clean flick and hooked sideways or collapsed back
     *   during lift-off, returns the pre-liftoff stable point so the flick direction stays locked.
     * - Ultra-fast genuine flicks (< 45ms total) are passed through untouched.
     */
    fun filterLiftoffPoint(
        downX: Float,
        downY: Float,
        downTimeMs: Long,
        upX: Float,
        upY: Float,
        upTimeMs: Long,
        recentSamples: List<TouchSample>,
        baseThresholdDp: Float,
        density: Float
    ): Pair<Float, Float> {
        val totalElapsed = (upTimeMs - downTimeMs).coerceAtLeast(0L)
        if (totalElapsed < LIFTOFF_MIN_TAP_ELAPSED_MS || recentSamples.isEmpty()) {
            return upX to upY
        }
        val safeDensity = density.coerceAtLeast(1f)
        // Find the newest recorded sample at least 14ms (and at most 70ms) before lift-off
        var stable: TouchSample? = null
        for (i in recentSamples.lastIndex downTo 0) {
            val s = recentSamples[i]
            val ageMs = upTimeMs - s.timeMs
            if (ageMs in 14L..LIFTOFF_MAX_LOOKBACK_MS) {
                stable = s
                break
            }
        }
        val ref = stable ?: return upX to upY
        val refAgeMs = upTimeMs - ref.timeMs
        if (refAgeMs > LIFTOFF_WINDOW_MS + 18L) {
            // Only apply jump suppression when the final move happened right before lift-off
            val newest = recentSamples.last()
            if (upTimeMs - newest.timeMs > LIFTOFF_WINDOW_MS) {
                return upX to upY
            }
        }

        val refDistDp = hypot(((ref.x - downX) / safeDensity).toDouble(), ((ref.y - downY) / safeDensity).toDouble()).toFloat()
        val upDistDp = hypot(((upX - downX) / safeDensity).toDouble(), ((upY - downY) / safeDensity).toDouble()).toFloat()
        val jumpDp = hypot(((upX - ref.x) / safeDensity).toDouble(), ((upY - ref.y) / safeDensity).toDouble()).toFloat()

        // Case 1: Finger rested in tap zone, then rolled sideways right on lift-off
        if (refDistDp < baseThresholdDp * 0.62f &&
            upDistDp >= baseThresholdDp * 0.68f &&
            jumpDp >= LIFTOFF_JUMP_MIN_DP &&
            (upTimeMs - ref.timeMs) <= 40L
        ) {
            return ref.x to ref.y
        }

        // Case 2: Finger had already reached a clear flick, then hooked sideways or recoiled on lift-off
        if (refDistDp >= baseThresholdDp * 0.92f && (upTimeMs - ref.timeMs) <= 40L) {
            val refAngle = Math.toDegrees(atan2((ref.y - downY).toDouble(), (ref.x - downX).toDouble())).toFloat()
            val upAngle = Math.toDegrees(atan2((upY - downY).toDouble(), (upX - downX).toDouble())).toFloat()
            val angleSwing = abs(TouchCalibrationStore.normalizeAngleDeltaDeg(upAngle - refAngle))
            val recoiledToCenter = upDistDp < refDistDp * 0.65f
            if (angleSwing >= 26f || recoiledToCenter) {
                return ref.x to ref.y
            }
        }

        return upX to upY
    }

    /**
     * Evaluates the 12-key flick direction with:
     * 1. Optional per-key learned thumb-angle compensation (`angleCompensationDeg`).
     * 2. Velocity-adaptive distance threshold (crisp fast flicks of 13-16dp register reliably instead
     *    of collapsing to CENTER, while slow tap drift stays safely CENTER).
     * 3. Diagonal axis hysteresis (18% margin) to prevent jittery direction flips near 45 degrees.
     * 4. Empty-direction snapping (e.g., わ has no DOWN character; snaps to nearest valid direction
     *    instead of silently dropping the keystroke).
     */
    fun evaluateFlickDirection(
        dxPx: Float,
        dyPx: Float,
        elapsedMs: Long,
        currentDirection: FlickDirection,
        baseThresholdDp: Float,
        density: Float,
        groupIndex: Int = -1,
        angleCompensationDeg: Float = 0f
    ): FlickDirection {
        val safeDensity = density.coerceAtLeast(1f)
        val (rotDxPx, rotDyPx) = unrotateFlickVector(dxPx, dyPx, angleCompensationDeg)
        val dxDp = rotDxPx / safeDensity
        val dyDp = rotDyPx / safeDensity
        val distDp = hypot(dxDp.toDouble(), dyDp.toDouble()).toFloat()

        // Compute velocity-adaptive enter threshold:
        // Fast crisp flick (>= 220 dp/s within 160ms) lowers enter threshold to 68% (min 11dp).
        // Slow tap drift (<= 140 dp/s) keeps full baseThresholdDp.
        val dt = elapsedMs.coerceAtLeast(1L)
        val speedDpPerSec = (distDp / dt) * 1000f
        val fastFactor = if (dt <= 160L) {
            ((speedDpPerSec - 140f) / (220f - 140f)).coerceIn(0f, 1f)
        } else {
            0f
        }
        val minFastThreshold = (baseThresholdDp * 0.68f).coerceAtLeast(11f)
        val enterThresholdDp = baseThresholdDp - (baseThresholdDp - minFastThreshold) * fastFactor
        val exitThresholdDp = (baseThresholdDp * 0.58f).coerceAtLeast(8f)

        val rawDir = if (currentDirection == FlickDirection.CENTER) {
            if (distDp < enterThresholdDp) {
                FlickDirection.CENTER
            } else {
                dominantAxisDirection(dxDp, dyDp, currentDirection)
            }
        } else {
            if (distDp < exitThresholdDp) {
                FlickDirection.CENTER
            } else {
                dominantAxisDirection(dxDp, dyDp, currentDirection)
            }
        }

        return resolveValidDirectionForGroup(rawDir, dxDp, dyDp, enterThresholdDp, groupIndex)
    }

    /**
     * Computes Mozc `ProbableKeyEvent` probabilities for a 12-key press/flick by combining:
     * 1. Borderline flick distance (near tap/flick boundary) or diagonal slant (~45° ambiguity).
     * 2. Borderline tap coordinates near an adjacent 12-key kana column/row.
     *
     * Returns an empty list for crisp, unambiguous keystrokes (zero overhead), or a normalized
     * list (primary first, sum <= 0.99) when genuine spatial/angular ambiguity is detected.
     */
    fun compute12KeyProbableKeys(
        groupIndex: Int,
        primaryDirection: FlickDirection,
        dxPx: Float,
        dyPx: Float,
        baseThresholdDp: Float,
        density: Float,
        angleCompensationDeg: Float,
        touchAdjX: Float,
        touchAdjY: Float,
        keyWidthPx: Float,
        keyHeightPx: Float,
        neighborGroups: List<Pair<Int, SpatialKeyCandidate>>
    ): List<ProbableKey> {
        val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(groupIndex) ?: return emptyList()
        val primaryCode = group.mozcKeyCodeFor(primaryDirection)?.code ?: return emptyList()
        val safeDensity = density.coerceAtLeast(1f)
        val (rotDxPx, rotDyPx) = unrotateFlickVector(dxPx, dyPx, angleCompensationDeg)
        val dxDp = rotDxPx / safeDensity
        val dyDp = rotDyPx / safeDensity
        val distDp = hypot(dxDp.toDouble(), dyDp.toDouble()).toFloat()

        val alts = LinkedHashMap<Int, Double>(4)

        fun addAlt(code: Int?, weight: Double) {
            if (code == null || code == primaryCode || weight <= 0.04) return
            val prev = alts[code] ?: 0.0
            if (weight > prev) alts[code] = weight
        }

        // 1A. Borderline tap/flick threshold ambiguity
        if (primaryDirection == FlickDirection.CENTER && distDp >= baseThresholdDp * 0.58f) {
            val domDir = dominantAxisDirection(dxDp, dyDp, FlickDirection.CENTER)
            val altCode = group.mozcKeyCodeFor(domDir)?.code
            val ratio = ((distDp / baseThresholdDp.coerceAtLeast(1f)) - 0.58f) / 0.42f
            addAlt(altCode, (0.14 + ratio.coerceIn(0f, 1f) * 0.22))
        } else if (primaryDirection != FlickDirection.CENTER && distDp <= baseThresholdDp * 1.32f) {
            val centerCode = group.mozcKeyCodeFor(FlickDirection.CENTER)?.code
            val closeness = (1.32f - (distDp / baseThresholdDp.coerceAtLeast(1f))).coerceIn(0f, 1f)
            addAlt(centerCode, 0.12 + closeness * 0.18)
        }

        // 1B. Diagonal flick ambiguity (within ~23° of the 45° diagonal)
        if (primaryDirection != FlickDirection.CENTER && distDp >= baseThresholdDp * 0.7f) {
            val ax = abs(dxDp)
            val ay = abs(dyDp)
            val major = maxOf(ax, ay).coerceAtLeast(0.01f)
            val minor = minOf(ax, ay)
            val diagRatio = minor / major // 1.0 at exact 45°
            if (diagRatio >= 0.42f) {
                val perpDir = when (primaryDirection) {
                    FlickDirection.LEFT, FlickDirection.RIGHT -> if (dyDp < 0f) FlickDirection.UP else FlickDirection.DOWN
                    FlickDirection.UP, FlickDirection.DOWN -> if (dxDp < 0f) FlickDirection.LEFT else FlickDirection.RIGHT
                    FlickDirection.CENTER -> FlickDirection.CENTER
                }
                val perpCode = group.mozcKeyCodeFor(perpDir)?.code
                val strength = ((diagRatio - 0.42f) / 0.58f).coerceIn(0f, 1f)
                addAlt(perpCode, 0.14 + strength * 0.24)
            }
        }

        // 2. Borderline edge tap near adjacent 12-key kana keys
        val edgeMarginPx = minOf(keyWidthPx, keyHeightPx).coerceAtLeast(24f) * 0.26f
        for ((otherGroupIdx, rect) in neighborGroups) {
            if (otherGroupIdx == groupIndex) continue
            val d = distanceToRect(touchAdjX, touchAdjY, rect.left, rect.top, rect.right, rect.bottom)
            if (d <= edgeMarginPx) {
                val otherGroup = FlickAndRomajiTables.twelveKeyGroups.getOrNull(otherGroupIdx) ?: continue
                val otherCode = otherGroup.mozcKeyCodeFor(primaryDirection)?.code
                val closeness = (1f - (d / edgeMarginPx)).coerceIn(0f, 1f)
                addAlt(otherCode, 0.12 + closeness * 0.22)
            }
        }

        if (alts.isEmpty()) return emptyList()
        return normalizeProbableKeys(primaryCode, alts)
    }

    /**
     * Computes Mozc `ProbableKeyEvent` probabilities for a JA_QWERTY keystroke from touch-to-rect
     * spatial distances across neighboring lowercase ASCII letter keys.
     */
    fun computeQwertyProbableKeys(
        primaryKeyCode: Int,
        touchAdjX: Float,
        touchAdjY: Float,
        keyWidthPx: Float,
        neighborKeys: List<SpatialKeyCandidate>
    ): List<ProbableKey> {
        if (primaryKeyCode !in 'a'.code..'z'.code) return emptyList()
        val sigma = (keyWidthPx * 0.36f).coerceAtLeast(10f)
        val maxDist = (keyWidthPx * 0.48f).coerceAtLeast(14f)
        val alts = LinkedHashMap<Int, Double>(4)
        for (cand in neighborKeys) {
            if (cand.keyCode == primaryKeyCode || cand.keyCode !in 'a'.code..'z'.code) continue
            val d = distanceToRect(touchAdjX, touchAdjY, cand.left, cand.top, cand.right, cand.bottom)
            if (d <= maxDist) {
                val w = 0.34 * exp(-((d * d) / (2.0 * sigma * sigma)))
                if (w >= 0.06) {
                    val prev = alts[cand.keyCode] ?: 0.0
                    if (w > prev) alts[cand.keyCode] = w
                }
            }
        }
        if (alts.isEmpty()) return emptyList()
        return normalizeProbableKeys(primaryKeyCode, alts)
    }

    private fun normalizeProbableKeys(
        primaryCode: Int,
        alts: Map<Int, Double>
    ): List<ProbableKey> {
        val topAlts = alts.entries
            .sortedByDescending { it.value }
            .take(3)
        if (topAlts.isEmpty()) return emptyList()
        val altSum = topAlts.sumOf { it.value }
        val maxAltTotal = 0.42
        val scale = if (altSum > maxAltTotal) maxAltTotal / altSum else 1.0
        val out = ArrayList<ProbableKey>(topAlts.size + 1)
        var usedAlt = 0.0
        val scaledAlts = topAlts.map { (code, w) ->
            val p = (w * scale).coerceIn(0.02, 0.38)
            usedAlt += p
            ProbableKey(code, p)
        }
        val primaryProb = (0.99 - usedAlt).coerceIn(0.55, 0.96)
        out += ProbableKey(primaryCode, primaryProb)
        out += scaledAlts
        return out
    }

    private fun dominantAxisDirection(
        dxDp: Float,
        dyDp: Float,
        currentDirection: FlickDirection
    ): FlickDirection {
        val ax = abs(dxDp)
        val ay = abs(dyDp)
        // 18% hysteresis margin when already in a non-center direction to suppress 45-degree wobble
        val bias = 1.18f
        val preferHorizontal = when (currentDirection) {
            FlickDirection.LEFT, FlickDirection.RIGHT -> ax * bias >= ay
            FlickDirection.UP, FlickDirection.DOWN -> ax > ay * bias
            FlickDirection.CENTER -> ax >= ay
        }
        return if (preferHorizontal) {
            if (dxDp < 0f) FlickDirection.LEFT else FlickDirection.RIGHT
        } else {
            if (dyDp < 0f) FlickDirection.UP else FlickDirection.DOWN
        }
    }

    private fun resolveValidDirectionForGroup(
        candidateDir: FlickDirection,
        dxDp: Float,
        dyDp: Float,
        thresholdDp: Float,
        groupIndex: Int
    ): FlickDirection {
        if (candidateDir == FlickDirection.CENTER) return FlickDirection.CENTER
        val group = FlickAndRomajiTables.twelveKeyGroups.getOrNull(groupIndex) ?: return candidateDir
        if (group.charFor(candidateDir).isNotEmpty()) return candidateDir

        // Direction has no assigned character (e.g. わ key has no DOWN char):
        // snap to the strongest perpendicular valid direction if clearly slanted, otherwise CENTER.
        val perpDir = when (candidateDir) {
            FlickDirection.UP, FlickDirection.DOWN -> {
                if (abs(dxDp) >= thresholdDp * 0.45f) {
                    if (dxDp < 0f) FlickDirection.LEFT else FlickDirection.RIGHT
                } else {
                    FlickDirection.CENTER
                }
            }
            FlickDirection.LEFT, FlickDirection.RIGHT -> {
                if (abs(dyDp) >= thresholdDp * 0.45f) {
                    if (dyDp < 0f) FlickDirection.UP else FlickDirection.DOWN
                } else {
                    FlickDirection.CENTER
                }
            }
            FlickDirection.CENTER -> FlickDirection.CENTER
        }
        return if (group.charFor(perpDir).isNotEmpty()) perpDir else FlickDirection.CENTER
    }

    /**
     * Exact Euclidean distance from point (x, y) to the nearest point inside or on rectangle [left..right, top..bottom].
     * Eliminates center-distance bias against wide keys (Spacebar, Shift, Backspace, Enter).
     */
    fun distanceToRect(x: Float, y: Float, left: Float, top: Float, right: Float, bottom: Float): Float {
        val dx = when {
            x < left -> left - x
            x > right -> x - right
            else -> 0f
        }
        val dy = when {
            y < top -> top - y
            y > bottom -> y - bottom
            else -> 0f
        }
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }
}
