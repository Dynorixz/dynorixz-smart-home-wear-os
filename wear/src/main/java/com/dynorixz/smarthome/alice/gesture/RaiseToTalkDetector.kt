package com.dynorixz.smarthome.alice.gesture

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Experimental raise-and-tilt heuristic, not Samsung's proprietary raise-to-speak detector.
 * Gravity samples are in Android's natural watch coordinates, in m/s²: X across the display,
 * Y along its 12–6 o'clock/strap axis, Z out of the display. A hanging arm is approximated by
 * dominant |Y| and near-zero Z; a speaking pose by the display tilted upward (+Z).
 * Absolute Y / unsigned X criteria tolerate left/right wrists and a 180° watch rotation.
 * Gravity alone cannot locate the mouth or distinguish every deliberate raise from exercise.
 * Feed monotonic sensor elapsed timestamps, preferably at 5–50 Hz; do not use wall-clock time.
 * Call from one sensor thread. reset() starts a fresh session that must first observe a lowered arm.
 */
internal class RaiseToTalkDetector {
    private enum class Phase { WAIT_FOR_LOWER, ARMED, RAISING, FIXATING }
    private var phase = Phase.WAIT_FOR_LOWER
    private var previousTime: Long? = null
    private var previousDirection: Direction? = null
    private var lowerAnchor: Direction? = null
    private var lowerSince = 0L
    private var lowerSamples = 0
    private var lowerReference: Direction? = null
    private var movementStartedAt = 0L
    private var raisedAnchor: Direction? = null
    private var raisedSince = 0L
    private var raisedSamples = 0
    private var cooldownUntil = 0L

    fun onSample(nowMs: Long, x: Float, y: Float, z: Float): Boolean {
        if (nowMs < 0) {
            clearPose()
            previousTime = null; previousDirection = null
            return false
        }
        val beforeTime = previousTime
        if (beforeTime != null && nowMs < beforeTime) {
            // Fail closed on a clock discontinuity, including one during cooldown.
            clearPose()
            previousTime = nowMs; previousDirection = null
            cooldownUntil = afterCooldown(nowMs)
            return false
        }
        if (nowMs == beforeTime) return false // Duplicate/batched timestamps cannot advance dwell.
        val deltaMs = beforeTime?.let { nowMs - it }
        previousTime = nowMs
        val direction = direction(x, y, z)
        if (direction == null) {
            clearPose(); previousDirection = null
            return false
        }
        val beforeDirection = previousDirection
        previousDirection = direction
        if (deltaMs != null && deltaMs > MAX_SAMPLE_GAP_MS) {
            // Never stitch a fixation or arming interval across sleep/missing samples.
            clearPose()
            return false
        }
        if (nowMs < cooldownUntil) {
            // An early raise held through the deadline must not fire when cooldown expires.
            clearPose()
            return false
        }
        val speed = if (beforeDirection != null && deltaMs != null)
            beforeDirection.angleTo(direction) * 1000.0 / max(deltaMs, 20L) else 0.0
        if (speed > MAX_ROTATION_DEGREES_PER_SECOND) {
            clearPose()
            return false
        }

        when (phase) {
            Phase.WAIT_FOR_LOWER -> observeLower(nowMs, direction, speed)
            Phase.ARMED -> {
                if (direction.isLower()) lowerReference = direction
                else {
                    movementStartedAt = beforeTime ?: nowMs
                    phase = Phase.RAISING
                    observeRaise(nowMs, direction, speed)
                }
            }
            Phase.RAISING, Phase.FIXATING -> {
                if (direction.isLower()) {
                    phase = Phase.ARMED
                    lowerReference = direction
                    clearFixation()
                } else if (nowMs - movementStartedAt > MAX_RAISE_WINDOW_MS) clearPose()
                else if (phase == Phase.RAISING) observeRaise(nowMs, direction, speed)
                else {
                    val anchor = raisedAnchor
                    if (!direction.isRaised() || anchor == null || anchor.angleTo(direction) > RAISED_TOLERANCE_DEGREES ||
                        speed > MAX_FIXED_SPEED_DEGREES_PER_SECOND) {
                        phase = Phase.RAISING
                        clearFixation()
                    } else {
                        raisedSamples++
                        if (nowMs - raisedSince >= RAISED_HOLD_MS && raisedSamples >= MIN_STABLE_SAMPLES) {
                            clearPose()
                            cooldownUntil = afterCooldown(nowMs)
                            return true
                        }
                    }
                }
            }
        }
        return false
    }

    fun reset() {
        clearPose()
        previousTime = null; previousDirection = null; cooldownUntil = 0L
    }

    private fun observeLower(nowMs: Long, direction: Direction, speed: Double) {
        if (!direction.isLower() || speed > MAX_FIXED_SPEED_DEGREES_PER_SECOND) {
            lowerAnchor = null; lowerSamples = 0
            return
        }
        val anchor = lowerAnchor
        if (anchor == null || anchor.angleTo(direction) > LOWER_TOLERANCE_DEGREES) {
            lowerAnchor = direction; lowerSince = nowMs; lowerSamples = 1
            return
        }
        lowerSamples++
        if (nowMs - lowerSince >= LOWER_HOLD_MS && lowerSamples >= MIN_STABLE_SAMPLES) {
            phase = Phase.ARMED
            lowerReference = direction
            lowerAnchor = null; lowerSamples = 0
        }
    }

    private fun observeRaise(nowMs: Long, direction: Direction, speed: Double) {
        val reference = lowerReference ?: return
        if (direction.isRaised() && reference.angleTo(direction) >= MIN_RAISE_ANGLE_DEGREES &&
            nowMs - movementStartedAt >= MIN_RAISE_TIME_MS && speed <= MAX_FIXED_SPEED_DEGREES_PER_SECOND) {
            phase = Phase.FIXATING
            raisedAnchor = direction; raisedSince = nowMs; raisedSamples = 1
        }
    }

    private fun clearFixation() { raisedAnchor = null; raisedSamples = 0; raisedSince = 0L }
    private fun clearPose() {
        phase = Phase.WAIT_FOR_LOWER
        lowerAnchor = null; lowerSamples = 0; lowerSince = 0L
        lowerReference = null; movementStartedAt = 0L
        clearFixation()
    }

    private data class Direction(val x: Double, val y: Double, val z: Double) {
        fun angleTo(other: Direction): Double = Math.toDegrees(acos((x * other.x + y * other.y + z * other.z).coerceIn(-1.0, 1.0)))
        fun isLower() = abs(y) >= 0.82 && abs(z) <= 0.35
        fun isRaised() = z >= 0.68 && abs(y) <= 0.70
    }

    private fun direction(x: Float, y: Float, z: Float): Direction? {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
        val xd = x.toDouble(); val yd = y.toDouble(); val zd = z.toDouble()
        val length = sqrt(xd * xd + yd * yd + zd * zd)
        // Reject free fall/linear shocks and accidental normalized-vector input.
        if (length !in 7.0..12.5) return null
        return Direction(xd / length, yd / length, zd / length)
    }

    private fun afterCooldown(nowMs: Long) = if (nowMs > Long.MAX_VALUE - COOLDOWN_MS) Long.MAX_VALUE else nowMs + COOLDOWN_MS

    private companion object {
        const val LOWER_HOLD_MS = 450L
        const val RAISED_HOLD_MS = 600L
        const val COOLDOWN_MS = 5_000L
        const val MAX_SAMPLE_GAP_MS = 350L
        const val MIN_RAISE_TIME_MS = 120L
        const val MAX_RAISE_WINDOW_MS = 3_000L
        const val MIN_STABLE_SAMPLES = 4
        const val MIN_RAISE_ANGLE_DEGREES = 35.0
        const val LOWER_TOLERANCE_DEGREES = 10.0
        const val RAISED_TOLERANCE_DEGREES = 8.0
        const val MAX_FIXED_SPEED_DEGREES_PER_SECOND = 80.0
        const val MAX_ROTATION_DEGREES_PER_SECOND = 500.0
    }
}
