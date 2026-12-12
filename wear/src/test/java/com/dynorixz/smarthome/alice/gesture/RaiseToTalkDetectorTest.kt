package com.dynorixz.smarthome.alice.gesture

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.*
import org.junit.Test

class RaiseToTalkDetectorTest {
    private class Stream(
        val detector: RaiseToTalkDetector = RaiseToTalkDetector(),
        val xSign: Float = 1f,
        val ySign: Float = 1f,
    ) {
        var now = 0L
        val events = mutableListOf<Long>()
        fun sample(angle: Double, step: Long = 100L): Boolean {
            now += step
            val radians = Math.toRadians(angle)
            val side = 0.4f * xSign
            val yz = sqrt(9.81 * 9.81 - side * side)
            val fired = detector.onSample(now, side, (yz * cos(radians)).toFloat() * ySign, (yz * sin(radians)).toFloat())
            if (fired) events += now
            return fired
        }
        fun hold(angle: Double, duration: Long, step: Long = 100L) { repeat((duration / step).toInt()) { sample(angle, step) } }
        fun lower() = hold(0.0, 800)
        fun raise() { listOf(10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0).forEach { sample(it, 50) } }
        fun gesture() { lower(); raise(); hold(70.0, 900) }
    }

    @Test fun startingAlreadyRaisedNeverTriggersEvenAfterLongHold() {
        val s = Stream()
        s.hold(70.0, 10_000)
        assertTrue(s.events.isEmpty())
    }

    @Test fun aStableLowerRaiseAndFixationTriggersOnce() {
        val s = Stream()
        s.gesture()
        assertEquals(1, s.events.size)
        s.hold(70.0, 12_000)
        assertEquals(1, s.events.size)
    }

    @Test fun leftRightAndRotatedWatchAxesHaveTheSameBehavior() {
        for (xSign in listOf(-1f, 1f)) for (ySign in listOf(-1f, 1f)) {
            val s = Stream(xSign = xSign, ySign = ySign)
            s.gesture()
            assertEquals(1, s.events.size, "X=$xSign Y=$ySign")
        }
    }

    @Test fun brieflyPassingThroughLowerIsNotEnoughToArm() {
        val s = Stream()
        s.hold(0.0, 300)
        s.raise(); s.hold(70.0, 2_000)
        assertTrue(s.events.isEmpty())
    }

    @Test fun raisedPositionMustBeFixedForAtLeast600Millis() {
        val s = Stream()
        s.lower(); s.raise()
        s.hold(70.0, 600)
        assertTrue(s.events.isEmpty())
        s.sample(70.0)
        assertEquals(1, s.events.size)
    }

    @Test fun aBriefRaisedPoseDoesNotTrigger() {
        val s = Stream()
        s.lower(); s.raise(); s.hold(70.0, 400)
        s.sample(50.0); s.sample(30.0); s.sample(0.0)
        assertTrue(s.events.isEmpty())
    }

    @Test fun faceDownRotationIsNotASpeakingPose() {
        val s = Stream()
        s.lower()
        listOf(-10.0, -20.0, -30.0, -40.0, -50.0, -60.0, -70.0).forEach { s.sample(it, 50) }
        s.hold(-70.0, 2_000)
        assertTrue(s.events.isEmpty())
    }

    @Test fun aSmallTiltDoesNotCountAsRaisingTheWatch() {
        val s = Stream()
        s.lower(); s.sample(10.0); s.sample(20.0); s.sample(30.0)
        s.hold(30.0, 2_000)
        assertTrue(s.events.isEmpty())
    }

    @Test fun suddenOrientationJumpCannotBecomeAFixation() {
        val s = Stream()
        s.lower(); s.sample(70.0, 50)
        s.hold(70.0, 2_000)
        assertTrue(s.events.isEmpty())
    }

    @Test fun repeatedShakesCannotArmOrAccumulateFixationTime() {
        val s = Stream()
        s.lower()
        repeat(25) { s.sample(70.0, 50); s.sample(0.0, 50) }
        s.sample(70.0, 50); s.hold(70.0, 2_000)
        assertTrue(s.events.isEmpty())
    }

    @Test fun largeJitterDuringFixationNeverTriggers() {
        val s = Stream()
        s.lower(); s.raise()
        repeat(20) { s.sample(58.0); s.sample(82.0) }
        s.hold(70.0, 2_000)
        assertTrue(s.events.isEmpty())
    }

    @Test fun smallSensorJitterIsTolerated() {
        val s = Stream()
        s.lower(); s.raise()
        repeat(8) { s.sample(if (it % 2 == 0) 69.0 else 71.0) }
        assertEquals(1, s.events.size)
    }

    @Test fun verySlowTiltOrAnInterruptedRaiseMustRearm() {
        val s = Stream()
        s.lower(); s.sample(20.0); s.sample(40.0)
        s.hold(40.0, 3_500); s.sample(60.0); s.sample(70.0); s.hold(70.0, 1_000)
        assertTrue(s.events.isEmpty())
        s.gesture()
        assertEquals(1, s.events.size)
    }

    @Test fun cooldownDoesNotFireAnEarlyRaiseWhenItsDeadlinePasses() {
        val s = Stream()
        s.gesture()
        assertEquals(1, s.events.size)
        s.lower(); s.raise(); s.hold(70.0, 6_000)
        assertEquals(1, s.events.size)
        s.gesture()
        assertEquals(2, s.events.size)
        assertTrue(s.events[1] - s.events[0] >= 5_000)
    }

    @Test fun malformedVectorsDisarmWithoutTriggering() {
        val invalid = listOf(
            Triple(Float.NaN, 9.81f, 0f), Triple(0f, Float.POSITIVE_INFINITY, 0f),
            Triple(0f, 0f, 0f), Triple(0f, 50f, 0f), Triple(0f, 1f, 0f),
        )
        for ((x, y, z) in invalid) {
            val s = Stream()
            s.lower()
            assertFalse(s.detector.onSample(s.now + 100, x, y, z))
            s.now += 100
            s.raise(); s.hold(70.0, 2_000)
            assertTrue(s.events.isEmpty(), "$x/$y/$z")
        }
    }

    @Test fun aForwardTimeGapCannotFinishAnOldFixation() {
        val s = Stream()
        s.lower(); s.raise(); s.hold(70.0, 300)
        s.sample(70.0, 20_000); s.hold(70.0, 2_000)
        assertTrue(s.events.isEmpty())
        s.gesture()
        assertEquals(1, s.events.size)
    }

    @Test fun backwardsAndNegativeTimeCannotTriggerOrPreserveArming() {
        val s = Stream()
        s.lower()
        assertFalse(s.detector.onSample(100, 0f, 0f, 9.81f))
        assertFalse(s.detector.onSample(-1, 0f, 0f, 9.81f))
        s.raise(); s.hold(70.0, 6_000)
        assertTrue(s.events.isEmpty())
        s.gesture()
        assertEquals(1, s.events.size)
    }

    @Test fun duplicateTimestampsCannotAdvanceTheDwellTimer() {
        val s = Stream()
        s.lower(); s.raise(); s.sample(70.0)
        repeat(50) { assertFalse(s.detector.onSample(s.now, 0f, 3.35f, 9.22f)) }
        assertTrue(s.events.isEmpty())
        s.hold(70.0, 600)
        assertEquals(1, s.events.size)
    }

    @Test fun resetRequiresAWholeNewLowerAndRaiseSequence() {
        val s = Stream()
        s.lower(); s.raise(); s.hold(70.0, 300)
        s.detector.reset()
        s.hold(70.0, 2_000)
        assertTrue(s.events.isEmpty())
        s.gesture()
        assertEquals(1, s.events.size)
    }

    @Test fun timestampsNearLongMaximumDoNotOverflowTheCooldown() {
        val s = Stream()
        s.now = Long.MAX_VALUE - 2_100
        s.gesture()
        assertEquals(1, s.events.size)
        assertFalse(s.detector.onSample(Long.MAX_VALUE, 0f, 0f, 9.81f))
    }
}
