package com.dynorixz.smarthome.alice.activation

import org.junit.Assert.*
import org.junit.Test

class WakeWordGateTest {
    @Test fun wakesOnlyForStandaloneAddress() {
        val gate = WakeWordGate()
        assertFalse(gate.accept("как зовут алису", listOf(1.0, 1.0, 1.0), 0))
        assertFalse(gate.accept("алиса [unk]", listOf(1.0, 1.0), 0))
        assertFalse(gate.accept("[unk]", listOf(1.0), 0))
        assertTrue(gate.accept("Алиса", listOf(0.95), 0))
    }
    @Test fun requiresCompleteMatchingConfidenceAndRejectsInvalidData() {
        val gate = WakeWordGate()
        for (confidence in listOf(0.1, 0.84, Double.NaN, Double.POSITIVE_INFINITY, 1.1)) {
            assertFalse(gate.accept("алиса", listOf(confidence), 0))
        }
        assertFalse(gate.accept("эй алиса", listOf(0.99), 0))
        assertFalse(gate.accept("", emptyList(), 0))
        assertTrue(gate.accept("эй алиса", listOf(0.9, 0.9), 0))
    }
    @Test fun cooldownPreventsRepeatedWakeAndBackwardsClock() {
        val gate = WakeWordGate()
        assertTrue(gate.accept("слушай алиса", listOf(0.99, 0.99), 1_000))
        assertFalse(gate.accept("алиса", listOf(0.99), 900))
        assertFalse(gate.accept("алиса", listOf(0.99), 8_999))
        assertTrue(gate.accept("алиса", listOf(0.99), 9_000))
    }
}
