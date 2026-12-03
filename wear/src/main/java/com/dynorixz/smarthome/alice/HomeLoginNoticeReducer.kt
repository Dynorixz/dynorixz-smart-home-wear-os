package com.dynorixz.smarthome.alice

import com.dynorixz.smarthome.data.local.TokenState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect

/** Pure reconciliation of an obsolete login notice; there is deliberately no command replay. */
internal object HomeLoginNoticeReducer {
    const val SIGNED_IN = "Вход в Home выполнен. Повторите команду."

    fun reconcile(state: AliceState, tokenState: TokenState, nowMillis: Long = System.currentTimeMillis()): AliceState {
        if (!state.requiresHomeLogin || state.phase !in noticePhases ||
            tokenState !is TokenState.Authenticated || tokenState.token.isExpired(nowMillis)) return state
        return state.copy(
            phase = AlicePhase.ANSWER,
            answer = SIGNED_IN,
            requiresHomeLogin = false,
            speechUnavailable = false,
            choices = emptyList(),
            watchChoices = emptyList(),
            level = 0f,
        )
    }

    private val noticePhases = setOf(AlicePhase.ERROR, AlicePhase.SPEAKING, AlicePhase.ANSWER)
}

/** Shared by the token-flow observer and Activity foreground reconciliation. */
internal class HomeLoginNoticeReconciler(
    private val currentState: () -> AliceState,
    private val onRecovered: (AliceState) -> Unit,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    fun reconcile(tokenState: TokenState): Boolean {
        val before = currentState()
        val recovered = HomeLoginNoticeReducer.reconcile(before, tokenState, nowMillis())
        if (recovered === before) return false
        onRecovered(recovered)
        return true
    }

    suspend fun observe(tokenStates: Flow<TokenState>) {
        tokenStates.collect { reconcile(it) }
    }
}
