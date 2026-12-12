package com.dynorixz.smarthome.alice.activation

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ActivationRuntimeTest {
    @Test fun oneScreenStoppingCannotUnpauseAnotherConversationOrPendingLaunch() {
        val first = Any(); val second = Any()
        try {
            ActivationRuntime.setConversationActive(first, true)
            ActivationRuntime.setConversationActive(second, true)
            ActivationRuntime.setConversationActive(first, false)
            assertTrue(ActivationRuntime.pause.value)
            ActivationRuntime.setActivationPending(true)
            ActivationRuntime.setConversationActive(second, false)
            assertTrue(ActivationRuntime.pause.value)
            ActivationRuntime.setActivationPending(false)
            assertFalse(ActivationRuntime.pause.value)
        } finally {
            ActivationRuntime.setConversationActive(first, false)
            ActivationRuntime.setConversationActive(second, false)
            ActivationRuntime.setActivationPending(false)
        }
    }
    @Test fun conversationWaitsForKeywordMicrophoneToBeReleased() = runTest {
        ActivationRuntime.microphoneMutex.lock()
        try {
            val waiting = async { ActivationRuntime.awaitMicrophoneAvailable() }
            runCurrent()
            assertFalse(waiting.isCompleted)
            ActivationRuntime.microphoneMutex.unlock()
            assertTrue(waiting.await())
        } finally {
            if (ActivationRuntime.microphoneMutex.isLocked) ActivationRuntime.microphoneMutex.unlock()
        }
    }
    @Test fun stuckMicrophoneNeverStartsASecondRecorderAfterTimeout() = runTest {
        ActivationRuntime.microphoneMutex.lock()
        try { assertFalse(ActivationRuntime.awaitMicrophoneAvailable()) }
        finally { ActivationRuntime.microphoneMutex.unlock() }
    }
}
