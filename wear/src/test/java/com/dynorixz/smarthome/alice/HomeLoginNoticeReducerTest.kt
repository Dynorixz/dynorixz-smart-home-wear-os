package com.dynorixz.smarthome.alice

import com.dynorixz.smarthome.data.local.AuthToken
import com.dynorixz.smarthome.data.local.TokenState
import kotlin.test.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeLoginNoticeReducerTest {
    private val now = 100_000L
    private val authenticated = TokenState.Authenticated(AuthToken("test-token", expiresAtMillis = now + 60_000))
    private fun notice(phase: AlicePhase = AlicePhase.ERROR) = AliceState(
        phase = phase, heard = "Включи люстру", answer = "Откройте Home и войдите в Яндекс.", requiresHomeLogin = true,
    )

    @Test fun actualHomeLoginClearsOnlyTheObsoleteLoginNotice() {
        val before = notice()
        val after = HomeLoginNoticeReducer.reconcile(before, authenticated, now)
        assertFalse(after.requiresHomeLogin)
        assertEquals(AlicePhase.ANSWER, after.phase)
        assertEquals(HomeLoginNoticeReducer.SIGNED_IN, after.answer)
        assertEquals(before.heard, after.heard)
    }

    @Test fun unauthenticatedAndLoadingStatesDoNotPretendLoginSucceeded() {
        val before = notice()
        assertSame(before, HomeLoginNoticeReducer.reconcile(before, TokenState.Loading, now))
        assertSame(before, HomeLoginNoticeReducer.reconcile(before, TokenState.SignedOut, now))
    }

    @Test fun anExpiredOrNearlyExpiredTokenDoesNotClearTheLoginNotice() {
        val before = notice()
        for (expires in listOf(now - 1, now, now + 29_999)) {
            val expired = TokenState.Authenticated(AuthToken("expired-test-token", expiresAtMillis = expires))
            assertSame(before, HomeLoginNoticeReducer.reconcile(before, expired, now))
        }
        assertFalse(HomeLoginNoticeReducer.reconcile(before,
            TokenState.Authenticated(AuthToken("test-token", expiresAtMillis = now + 30_001)), now).requiresHomeLogin)
    }

    @Test fun normalAnswersAndSpeechErrorsAreUnaffected() {
        for (before in listOf(
            AliceState(phase = AlicePhase.ANSWER, answer = "Заряд часов: 70 процентов."),
            AliceState(phase = AlicePhase.ERROR, answer = "Не удалось связаться с Алисой."),
            AliceState(phase = AlicePhase.SPEAKING, answer = "Люстра включена."),
        )) assertSame(before, HomeLoginNoticeReducer.reconcile(before, authenticated, now))
    }

    @Test fun unrelatedActiveWorkIsNeverInterruptedByAStaleFlag() {
        for (phase in listOf(AlicePhase.LISTENING, AlicePhase.THINKING, AlicePhase.SEARCHING, AlicePhase.EXECUTING, AlicePhase.CHOOSE)) {
            val before = notice(phase)
            assertSame(before, HomeLoginNoticeReducer.reconcile(before, authenticated, now))
        }
    }

    @Test fun pendingHomeChoiceIsRemovedAndNeverTurnedIntoExecution() {
        val before = notice().copy(choices = listOf(VoiceTarget("scenario", "Ухожу", VoiceTargetKind.SCENARIO)))
        val after = HomeLoginNoticeReducer.reconcile(before, authenticated, now)
        assertTrue(after.choices.isEmpty())
        assertTrue(after.watchChoices.isEmpty())
        assertEquals(AlicePhase.ANSWER, after.phase)
        assertTrue(after.answer.contains("Повторите команду"))
    }

    @Test fun existingAuthenticatedStateAlsoReconcilesOnForegroundWithoutAnotherEmission() {
        var current = notice(AlicePhase.ANSWER)
        var completed = 0
        val reconciler = HomeLoginNoticeReconciler({ current }, { current = it; completed++ }, { now })
        assertTrue(reconciler.reconcile(authenticated))
        assertFalse(reconciler.reconcile(authenticated))
        assertEquals(1, completed)
    }

    @Test fun tokenFlowCancelsOnlyStaleNoticeWorkOnceAndNeverReplaysTheOriginalCommand() = runTest {
        var current = notice(AlicePhase.SPEAKING)
        val tokenStates = MutableStateFlow<TokenState>(TokenState.SignedOut)
        val noticeWork = backgroundScope.launch { awaitCancellation() }
        var noticeStops = 0
        val reconciler = HomeLoginNoticeReconciler({ current }, {
            noticeWork.cancel()
            noticeStops++
            current = it
        }, { now })
        backgroundScope.launch { reconciler.observe(tokenStates) }
        runCurrent()
        assertTrue(noticeWork.isActive)
        tokenStates.value = authenticated
        runCurrent()
        assertTrue(noticeWork.isCancelled)
        assertEquals(1, noticeStops)
        assertEquals(AlicePhase.ANSWER, current.phase)
        tokenStates.value = TokenState.SignedOut
        tokenStates.value = authenticated.copy(token = AuthToken("another-test-token"))
        runCurrent()
        assertEquals(1, noticeStops)
        assertFalse(current.requiresHomeLogin)
    }

    @Test fun tokenFlowLeavesNewUserWorkRunningAfterTheNoticeWasReplaced() = runTest {
        var current = notice()
        val tokenStates = MutableStateFlow<TokenState>(TokenState.SignedOut)
        val userWork = backgroundScope.launch { awaitCancellation() }
        var stopped = false
        val reconciler = HomeLoginNoticeReconciler({ current }, { stopped = true; userWork.cancel(); current = it }, { now })
        backgroundScope.launch { reconciler.observe(tokenStates) }
        runCurrent()
        current = AliceState(phase = AlicePhase.SEARCHING, heard = "Найди погоду")
        tokenStates.value = authenticated
        runCurrent()
        assertTrue(userWork.isActive)
        assertFalse(stopped)
    }
}
