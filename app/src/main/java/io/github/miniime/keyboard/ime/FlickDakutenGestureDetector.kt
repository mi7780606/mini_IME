package io.github.miniime.keyboard.ime

import io.github.miniime.keyboard.data.PostFlickDakutenMode
import io.github.miniime.keyboard.data.TouchCalibrationStore
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.KanaModifierFilter
import io.github.miniime.keyboard.engine.KanaVoicingModifier
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * Pure-Kotlin gesture detector for experimental 12-key post-flick dakuten / handakuten input:
 * 1. [PostFlickDakutenMode.CIRCULAR_TURN]:
 *    After flicking to a non-center character, turning the finger clockwise (右回り) applies
 *    DAKUTEN and counter-clockwise (左回り) applies HANDAKUTEN (or DAKUTEN on non-は rows).
 *    Supports both orbiting around the key center AND drawing a compact circular curve at the flick tip.
 * 2. [PostFlickDakutenMode.PERPENDICULAR_SLIDE]:
 *    After flicking UP/DOWN, sliding RIGHT applies DAKUTEN and LEFT applies HANDAKUTEN.
 *    After flicking LEFT/RIGHT, sliding UP applies DAKUTEN and DOWN applies HANDAKUTEN.
 *    Uses dynamic apex tracking along the initial flick ray so naturally angled straight flicks
 *    never false-trigger perpendicular slides.
 */
data class ExperimentalDakutenTuning(
    val longPressDelayMs: Int = 300,
    val holdSlideDistanceDp: Float = 16f,
    val circularTurnAngleDeg: Float = 46f,
    val slideRoundTripDistanceDp: Float = 14f,
    val deepFlickExtraDistanceDp: Float = 24f,
    val returnFlickPullbackDp: Float = 12f
) {
    companion object {
        val DEFAULT = ExperimentalDakutenTuning()
    }
}

object FlickDakutenGesturePhysics {
    const val LONG_PRESS_DAKUTEN_MS = 300L
    const val LONG_PRESS_HANDAKUTEN_STAGE2_MS = 340L
    const val LONG_PRESS_STILL_TOLERANCE_DP = 10f

    // Hold-then-slide directional modifier (Right=濁音, Up=半濁音, Left=小文字)
    const val HOLD_SLIDE_ACTIVATE_MS = 260L
    const val HOLD_SLIDE_ENTER_DP = 16f
    const val HOLD_SLIDE_EXIT_DP = 8f

    /**
     * Evaluates directional modifier choice after hold-to-slide activates on [baseChar]:
     * - RIGHT (+X): 濁音 ([KanaVoicingModifier.DAKUTEN]) if available
     * - UP    (-Y): 半濁音 ([KanaVoicingModifier.HANDAKUTEN]) if available
     * - LEFT  (-X): 小文字 ([KanaVoicingModifier.SMALL_KANA]) if available
     * - DOWN  (+Y) or returning inside exit radius: base char ([KanaVoicingModifier.NONE])
     */
    fun evaluateHoldSlideModifier(
        dxPx: Float,
        dyPx: Float,
        current: KanaVoicingModifier,
        baseChar: String,
        filter: KanaModifierFilter,
        density: Float,
        enterDistanceDp: Float = HOLD_SLIDE_ENTER_DP
    ): KanaVoicingModifier {
        val safeDensity = density.coerceAtLeast(1f)
        val dxDp = dxPx / safeDensity
        val dyDp = dyPx / safeDensity
        val distDp = hypot(dxDp.toDouble(), dyDp.toDouble()).toFloat()
        val enterDp = enterDistanceDp.coerceIn(8f, 36f)
        val exitDp = (enterDp * 0.5f).coerceIn(5f, 14f)
        if (distDp < exitDp) {
            return KanaVoicingModifier.NONE
        }
        if (distDp < enterDp) {
            return current
        }
        return if (abs(dxDp) >= abs(dyDp)) {
            if (dxDp > 0f) {
                if (FlickAndRomajiTables.hasDakuten(baseChar, filter)) KanaVoicingModifier.DAKUTEN else KanaVoicingModifier.NONE
            } else {
                if (FlickAndRomajiTables.hasSmallKana(baseChar, filter)) KanaVoicingModifier.SMALL_KANA else KanaVoicingModifier.NONE
            }
        } else {
            if (dyDp < 0f) {
                if (FlickAndRomajiTables.hasHandakuten(baseChar)) KanaVoicingModifier.HANDAKUTEN else KanaVoicingModifier.NONE
            } else {
                KanaVoicingModifier.NONE
            }
        }
    }

    const val CIRCULAR_MIN_RADIUS_DP = 12f
    const val CIRCULAR_ENTER_ANGLE_DEG = 46f
    const val CIRCULAR_EXIT_ANGLE_DEG = 20f
    const val CIRCULAR_MIN_ARC_DP = 16f

    const val CIRCULAR_TANGENT_STEP_DP = 6f
    const val CIRCULAR_TANGENT_ENTER_DEG = 105f
    const val CIRCULAR_TANGENT_EXIT_DEG = 50f
    const val CIRCULAR_TANGENT_MIN_PATH_DP = 26f
    const val CIRCULAR_TANGENT_MIN_PERP_DP = 11f
    const val CIRCULAR_TANGENT_MAX_SINGLE_TURN_DEG = 135f

    const val SLIDE_FIRST_LEG_DP = 14f
    const val SLIDE_REVERSE_LEG_DP = 13f
    const val SLIDE_APEX_MAX_SLOPE = 0.65f
    const val SLIDE_APEX_MAX_DRIFT_DP = 12f

    // 2-stage deep flick (over-flick along the same direction)
    const val DEEP_FLICK_STAGE1_EXTRA_DP = 24f
    const val DEEP_FLICK_STAGE2_EXTRA_DP = 26f
    const val DEEP_FLICK_HYSTERESIS_DP = 8f

    // Return flick (flick out and snap back to key center; repeat once for Stage 2)
    const val RETURN_FLICK_MIN_PULLBACK_DP = 12f
}

class PostFlickDakutenTracker {

    data class UpdateResult(
        val unlockedToCenter: Boolean = false,
        val voicing: KanaVoicingModifier = KanaVoicingModifier.NONE,
        val voicingChanged: Boolean = false
    )

    var lockedDirection: FlickDirection = FlickDirection.CENTER
        private set
    var voicing: KanaVoicingModifier = KanaVoicingModifier.NONE
        private set

    val isLocked: Boolean
        get() = lockedDirection != FlickDirection.CENTER

    private var lockX: Float = 0f
    private var lockY: Float = 0f
    private var apexX: Float = 0f
    private var apexY: Float = 0f
    private var lastX: Float = 0f
    private var lastY: Float = 0f

    // Circular turn state (origin-orbit + polyline tangent-turn)
    private var prevOriginAngleDeg: Float = 0f
    private var hasOriginAngle: Boolean = false
    private var accumulatedOriginAngleDeg: Float = 0f
    private var tangentialArcDp: Float = 0f

    private var polyAnchorX: Float = 0f
    private var polyAnchorY: Float = 0f
    private var prevSegAngleDeg: Float = 0f
    private var accumulatedTangentTurnDeg: Float = 0f
    private var postLockPathDp: Float = 0f
    private var maxPerpFromRayDp: Float = 0f

    // Perpendicular round-trip slide state (1 round-trip = 2 strokes = DAKUTEN, 2 round-trips = 4 strokes = HANDAKUTEN)
    private var slideStrokeCount: Int = 0
    private var slideLastDir: Int = 0
    private var slideExtremeDp: Float = 0f

    // Return-flick (piston) state (1 return = DAKUTEN, 2 returns = HANDAKUTEN)
    private var returnCount: Int = 0
    private var returnInOutwardLeg: Boolean = true
    private var returnPeakDp: Float = 0f

    fun reset() {
        lockedDirection = FlickDirection.CENTER
        voicing = KanaVoicingModifier.NONE
        lockX = 0f
        lockY = 0f
        apexX = 0f
        apexY = 0f
        lastX = 0f
        lastY = 0f
        prevOriginAngleDeg = 0f
        hasOriginAngle = false
        accumulatedOriginAngleDeg = 0f
        tangentialArcDp = 0f
        polyAnchorX = 0f
        polyAnchorY = 0f
        prevSegAngleDeg = 0f
        accumulatedTangentTurnDeg = 0f
        postLockPathDp = 0f
        maxPerpFromRayDp = 0f
        slideStrokeCount = 0
        slideLastDir = 0
        slideExtremeDp = 0f
        returnCount = 0
        returnInOutwardLeg = true
        returnPeakDp = 0f
    }

    /**
     * Locks the post-flick tracker onto [direction] at the unrotated displacement ([rotDxPx], [rotDyPx])
     * from touch-down.
     */
    fun lock(direction: FlickDirection, rotDxPx: Float, rotDyPx: Float) {
        reset()
        if (direction == FlickDirection.CENTER) return
        lockedDirection = direction
        lockX = rotDxPx
        lockY = rotDyPx
        apexX = rotDxPx
        apexY = rotDyPx
        lastX = rotDxPx
        lastY = rotDyPx
        polyAnchorX = rotDxPx
        polyAnchorY = rotDyPx

        val initAngleDeg = Math.toDegrees(atan2(rotDyPx.toDouble(), rotDxPx.toDouble())).toFloat()
        prevOriginAngleDeg = initAngleDeg
        hasOriginAngle = true
        prevSegAngleDeg = initAngleDeg
    }

    /**
     * Updates the tracker with the current unrotated displacement ([rotDxPx], [rotDyPx]) from touch-down.
     */
    fun update(
        mode: PostFlickDakutenMode,
        rotDxPx: Float,
        rotDyPx: Float,
        density: Float,
        baseThresholdDp: Float,
        tuning: ExperimentalDakutenTuning = ExperimentalDakutenTuning.DEFAULT
    ): UpdateResult {
        if (!isLocked || mode == PostFlickDakutenMode.OFF) {
            return UpdateResult(unlockedToCenter = false, voicing = voicing, voicingChanged = false)
        }
        val safeDensity = density.coerceAtLeast(1f)
        val distDp = hypot((rotDxPx / safeDensity).toDouble(), (rotDyPx / safeDensity).toDouble()).toFloat()

        // Allow cleanly backing out to CENTER for non-return modes; in RETURN_FLICK, returning
        // to the key center IS the voicing trigger itself (not a cancel!).
        if (mode != PostFlickDakutenMode.RETURN_FLICK) {
            val unlockRadiusDp = if (voicing == KanaVoicingModifier.NONE) {
                (baseThresholdDp * 0.45f).coerceIn(7f, 11f)
            } else {
                (baseThresholdDp * 0.30f).coerceIn(5.5f, 8f)
            }
            if (distDp < unlockRadiusDp) {
                val prev = voicing
                reset()
                return UpdateResult(
                    unlockedToCenter = true,
                    voicing = KanaVoicingModifier.NONE,
                    voicingChanged = prev != KanaVoicingModifier.NONE
                )
            }
        }

        val prevVoicing = voicing
        val nextVoicing = when (mode) {
            PostFlickDakutenMode.CIRCULAR_TURN -> evaluateCircularTurn(rotDxPx, rotDyPx, distDp, safeDensity, tuning)
            PostFlickDakutenMode.PERPENDICULAR_SLIDE -> evaluatePerpendicularSlide(rotDxPx, rotDyPx, safeDensity, tuning)
            PostFlickDakutenMode.DEEP_FLICK -> evaluateDeepFlick(rotDxPx, rotDyPx, safeDensity, baseThresholdDp, tuning)
            PostFlickDakutenMode.RETURN_FLICK -> evaluateReturnFlick(rotDxPx, rotDyPx, safeDensity, baseThresholdDp, tuning)
            PostFlickDakutenMode.OFF -> KanaVoicingModifier.NONE
        }
        lastX = rotDxPx
        lastY = rotDyPx
        voicing = nextVoicing
        return UpdateResult(
            unlockedToCenter = false,
            voicing = nextVoicing,
            voicingChanged = nextVoicing != prevVoicing
        )
    }

    private fun evaluateCircularTurn(
        rotDxPx: Float,
        rotDyPx: Float,
        distDp: Float,
        safeDensity: Float,
        tuning: ExperimentalDakutenTuning
    ): KanaVoicingModifier {
        // 1) Orbit angle around touch-down origin (Android screen coords: +X right, +Y down => +angle is clockwise / 右回り)
        if (distDp >= FlickDakutenGesturePhysics.CIRCULAR_MIN_RADIUS_DP) {
            val curAngleDeg = Math.toDegrees(atan2(rotDyPx.toDouble(), rotDxPx.toDouble())).toFloat()
            if (hasOriginAngle) {
                val deltaDeg = TouchCalibrationStore.normalizeAngleDeltaDeg(curAngleDeg - prevOriginAngleDeg)
                accumulatedOriginAngleDeg = (accumulatedOriginAngleDeg + deltaDeg).coerceIn(-180f, 180f)
                tangentialArcDp += distDp * abs(Math.toRadians(deltaDeg.toDouble())).toFloat()
            }
            prevOriginAngleDeg = curAngleDeg
            hasOriginAngle = true
        }

        // 2) Decimated polyline tangent-turn (handles compact clockwise/counter-clockwise loops at flick tip)
        val perpFromLockRayDp = when (lockedDirection) {
            FlickDirection.UP, FlickDirection.DOWN -> abs(rotDxPx - lockX) / safeDensity
            FlickDirection.LEFT, FlickDirection.RIGHT -> abs(rotDyPx - lockY) / safeDensity
            FlickDirection.CENTER -> 0f
        }
        maxPerpFromRayDp = max(maxPerpFromRayDp, perpFromLockRayDp)

        val stepX = rotDxPx - polyAnchorX
        val stepY = rotDyPx - polyAnchorY
        val stepDp = hypot((stepX / safeDensity).toDouble(), (stepY / safeDensity).toDouble()).toFloat()
        if (stepDp >= FlickDakutenGesturePhysics.CIRCULAR_TANGENT_STEP_DP) {
            postLockPathDp += stepDp
            val segAngleDeg = Math.toDegrees(atan2(stepY.toDouble(), stepX.toDouble())).toFloat()
            val turnDeg = TouchCalibrationStore.normalizeAngleDeltaDeg(segAngleDeg - prevSegAngleDeg)
            // Guard against pure ~180° straight-back recoil being misread as a circular turn
            if (abs(turnDeg) <= FlickDakutenGesturePhysics.CIRCULAR_TANGENT_MAX_SINGLE_TURN_DEG) {
                accumulatedTangentTurnDeg = (accumulatedTangentTurnDeg + turnDeg).coerceIn(-270f, 270f)
            }
            prevSegAngleDeg = segAngleDeg
            polyAnchorX = rotDxPx
            polyAnchorY = rotDyPx
        }

        val enterAngleDeg = tuning.circularTurnAngleDeg.coerceIn(25f, 90f)
        val scale = enterAngleDeg / FlickDakutenGesturePhysics.CIRCULAR_ENTER_ANGLE_DEG
        val exitAngleDeg = (enterAngleDeg * 0.44f).coerceIn(10f, 40f)
        val minArcDp = (FlickDakutenGesturePhysics.CIRCULAR_MIN_ARC_DP * scale).coerceIn(10f, 30f)
        val tangentEnterDeg = (FlickDakutenGesturePhysics.CIRCULAR_TANGENT_ENTER_DEG * scale).coerceIn(65f, 175f)
        val tangentExitDeg = (tangentEnterDeg * 0.48f).coerceIn(30f, 85f)
        val tangentMinPathDp = (FlickDakutenGesturePhysics.CIRCULAR_TANGENT_MIN_PATH_DP * scale).coerceIn(16f, 44f)
        val tangentMinPerpDp = (FlickDakutenGesturePhysics.CIRCULAR_TANGENT_MIN_PERP_DP * scale).coerceIn(7f, 20f)

        val orbitCw = accumulatedOriginAngleDeg >= enterAngleDeg && tangentialArcDp >= minArcDp
        val orbitCcw = accumulatedOriginAngleDeg <= -enterAngleDeg && tangentialArcDp >= minArcDp

        val loopCw = accumulatedTangentTurnDeg >= tangentEnterDeg &&
            postLockPathDp >= tangentMinPathDp &&
            maxPerpFromRayDp >= tangentMinPerpDp
        val loopCcw = accumulatedTangentTurnDeg <= -tangentEnterDeg &&
            postLockPathDp >= tangentMinPathDp &&
            maxPerpFromRayDp >= tangentMinPerpDp

        return when {
            orbitCw || loopCw -> KanaVoicingModifier.DAKUTEN
            orbitCcw || loopCcw -> KanaVoicingModifier.HANDAKUTEN
            voicing == KanaVoicingModifier.DAKUTEN &&
                accumulatedOriginAngleDeg < exitAngleDeg &&
                accumulatedTangentTurnDeg < tangentExitDeg -> {
                KanaVoicingModifier.NONE
            }
            voicing == KanaVoicingModifier.HANDAKUTEN &&
                accumulatedOriginAngleDeg > -exitAngleDeg &&
                accumulatedTangentTurnDeg > -tangentExitDeg -> {
                KanaVoicingModifier.NONE
            }
            else -> voicing
        }
    }

    private fun evaluatePerpendicularSlide(
        rotDxPx: Float,
        rotDyPx: Float,
        safeDensity: Float,
        tuning: ExperimentalDakutenTuning
    ): KanaVoicingModifier {
        val dxStep = rotDxPx - lastX
        val dyStep = rotDyPx - lastY

        val perpDp = when (lockedDirection) {
            FlickDirection.UP, FlickDirection.DOWN -> {
                val isOutward = if (lockedDirection == FlickDirection.UP) rotDyPx < apexY else rotDyPx > apexY
                var perp = (rotDxPx - apexX) / safeDensity
                if (slideStrokeCount == 0 &&
                    isOutward &&
                    abs(dxStep) < abs(dyStep) * FlickDakutenGesturePhysics.SLIDE_APEX_MAX_SLOPE &&
                    abs(perp) < FlickDakutenGesturePhysics.SLIDE_APEX_MAX_DRIFT_DP
                ) {
                    apexX = rotDxPx
                    apexY = rotDyPx
                    perp = 0f
                }
                perp
            }

            FlickDirection.LEFT, FlickDirection.RIGHT -> {
                val isOutward = if (lockedDirection == FlickDirection.LEFT) rotDxPx < apexX else rotDxPx > apexX
                var perp = (rotDyPx - apexY) / safeDensity
                if (slideStrokeCount == 0 &&
                    isOutward &&
                    abs(dyStep) < abs(dxStep) * FlickDakutenGesturePhysics.SLIDE_APEX_MAX_SLOPE &&
                    abs(perp) < FlickDakutenGesturePhysics.SLIDE_APEX_MAX_DRIFT_DP
                ) {
                    apexX = rotDxPx
                    apexY = rotDyPx
                    perp = 0f
                }
                perp
            }

            FlickDirection.CENTER -> return KanaVoicingModifier.NONE
        }

        val firstLegDp = tuning.slideRoundTripDistanceDp.coerceIn(8f, 32f)
        val reverseLegDp = (firstLegDp - 1f).coerceAtLeast(7f)

        // Count strictly alternating perpendicular strokes:
        // stroke 1 = outbound leg (not yet triggered)
        // stroke 2 = 1st return leg -> 1 round-trip complete (DAKUTEN)
        // stroke 3 = 2nd outbound leg
        // stroke 4 = 2nd return leg -> 2 round-trips complete (HANDAKUTEN on は row)
        if (slideStrokeCount == 0) {
            if (perpDp >= firstLegDp) {
                slideStrokeCount = 1
                slideLastDir = 1
                slideExtremeDp = perpDp
            } else if (perpDp <= -firstLegDp) {
                slideStrokeCount = 1
                slideLastDir = -1
                slideExtremeDp = perpDp
            }
        } else if (slideLastDir == 1) {
            if (perpDp > slideExtremeDp) {
                slideExtremeDp = perpDp
            } else if (slideExtremeDp - perpDp >= reverseLegDp) {
                slideStrokeCount++
                slideLastDir = -1
                slideExtremeDp = perpDp
            }
        } else if (slideLastDir == -1) {
            if (perpDp < slideExtremeDp) {
                slideExtremeDp = perpDp
            } else if (perpDp - slideExtremeDp >= reverseLegDp) {
                slideStrokeCount++
                slideLastDir = 1
                slideExtremeDp = perpDp
            }
        }

        return when {
            slideStrokeCount >= 4 -> KanaVoicingModifier.HANDAKUTEN
            slideStrokeCount >= 2 -> KanaVoicingModifier.DAKUTEN
            else -> KanaVoicingModifier.NONE
        }
    }

    private fun axisReachDp(rotDxPx: Float, rotDyPx: Float, safeDensity: Float): Float = when (lockedDirection) {
        FlickDirection.UP -> -rotDyPx / safeDensity
        FlickDirection.DOWN -> rotDyPx / safeDensity
        FlickDirection.LEFT -> -rotDxPx / safeDensity
        FlickDirection.RIGHT -> rotDxPx / safeDensity
        FlickDirection.CENTER -> 0f
    }

    private fun evaluateDeepFlick(
        rotDxPx: Float,
        rotDyPx: Float,
        safeDensity: Float,
        baseThresholdDp: Float,
        tuning: ExperimentalDakutenTuning
    ): KanaVoicingModifier {
        val axisDp = axisReachDp(rotDxPx, rotDyPx, safeDensity)
        val extraDp = tuning.deepFlickExtraDistanceDp.coerceIn(12f, 48f)
        val hysteresisDp = (extraDp * 0.33f).coerceIn(5f, 12f)
        val stage1Enter = (baseThresholdDp + extraDp).coerceIn(26f, 84f)
        val stage1Exit = stage1Enter - hysteresisDp
        val stage2Enter = (stage1Enter + extraDp + 2f).coerceIn(42f, 130f)
        val stage2Exit = stage2Enter - hysteresisDp

        return when {
            axisDp >= stage2Enter -> KanaVoicingModifier.HANDAKUTEN
            voicing == KanaVoicingModifier.HANDAKUTEN && axisDp >= stage2Exit -> KanaVoicingModifier.HANDAKUTEN
            axisDp >= stage1Enter -> KanaVoicingModifier.DAKUTEN
            voicing == KanaVoicingModifier.DAKUTEN && axisDp >= stage1Exit -> KanaVoicingModifier.DAKUTEN
            else -> KanaVoicingModifier.NONE
        }
    }

    private fun evaluateReturnFlick(
        rotDxPx: Float,
        rotDyPx: Float,
        safeDensity: Float,
        baseThresholdDp: Float,
        tuning: ExperimentalDakutenTuning
    ): KanaVoicingModifier {
        val axisDp = axisReachDp(rotDxPx, rotDyPx, safeDensity)
        val minPullbackDp = tuning.returnFlickPullbackDp.coerceIn(6f, 28f)
        val returnThresholdDp = (baseThresholdDp * 0.55f - (minPullbackDp - 12f) * 0.25f).coerceIn(6f, 18f)
        val reenterOutwardDp = (baseThresholdDp * 0.82f).coerceIn(15f, 26f)

        if (returnInOutwardLeg) {
            if (returnPeakDp < baseThresholdDp) {
                returnPeakDp = max(axisReachDp(lockX, lockY, safeDensity), baseThresholdDp)
            }
            if (axisDp > returnPeakDp) {
                returnPeakDp = axisDp
            }
            if (axisDp <= returnThresholdDp && (returnPeakDp - axisDp) >= minPullbackDp) {
                returnCount++
                returnInOutwardLeg = false
                returnPeakDp = axisDp
            }
        } else {
            if (axisDp >= reenterOutwardDp) {
                returnInOutwardLeg = true
                returnPeakDp = axisDp
            }
        }

        return when {
            returnCount >= 2 -> KanaVoicingModifier.HANDAKUTEN
            returnCount >= 1 -> KanaVoicingModifier.DAKUTEN
            else -> KanaVoicingModifier.NONE
        }
    }
}
