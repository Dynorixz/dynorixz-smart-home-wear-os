package com.dynorixz.smarthome.alice.activation

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class ActivationPreferences(val gestureEnabled: Boolean = false, val wakeWordEnabled: Boolean = false) {
    val enabled: Boolean get() = gestureEnabled || wakeWordEnabled
}

/** One process-wide source of truth, including separate settings/service instances. */
class AliceActivationPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("alice_activation", Context.MODE_PRIVATE)
    init {
        synchronized(lock) {
            if (!initialized) {
                values.value = ActivationPreferences(preferences.getBoolean("gesture", false), preferences.getBoolean("word", false))
                initialized = true
            }
        }
    }
    val state = values.asStateFlow()
    fun update(gestureEnabled: Boolean, wakeWordEnabled: Boolean) {
        synchronized(lock) {
            preferences.edit().putBoolean("gesture", gestureEnabled).putBoolean("word", wakeWordEnabled).apply()
            values.value = ActivationPreferences(gestureEnabled, wakeWordEnabled)
        }
    }
    private companion object {
        val lock = Any()
        var initialized = false
        val values = MutableStateFlow(ActivationPreferences())
    }
}

data class ActivationRuntimeState(
    val running: Boolean = false,
    val error: String? = null,
    val listening: Boolean = false,
    val paused: Boolean = false,
)

object ActivationRuntime {
    private val values = MutableStateFlow(ActivationRuntimeState())
    val state = values.asStateFlow()
    private val owners = mutableSetOf<Any>()
    private var activationPending = false
    private val pauseValues = MutableStateFlow(false)
    internal val pause = pauseValues.asStateFlow()
    /** Shared by wake AudioRecord and conversation MediaRecorders through native stop/release. */
    internal val microphoneMutex = Mutex()

    @Synchronized fun setConversationActive(owner: Any, active: Boolean) {
        if (active) owners.add(owner) else owners.remove(owner)
        updatePause()
    }
    @Synchronized internal fun setActivationPending(pending: Boolean) {
        activationPending = pending
        updatePause()
    }
    private fun updatePause() {
        pauseValues.value = owners.isNotEmpty() || activationPending
        values.value = values.value.copy(paused = pauseValues.value)
    }
    @Synchronized internal fun update(transform: (ActivationRuntimeState) -> ActivationRuntimeState) {
        values.value = transform(values.value).copy(paused = pauseValues.value)
    }
    suspend fun awaitMicrophoneAvailable(): Boolean = withTimeoutOrNull(3_000) {
        microphoneMutex.withLock { true }
    } == true
}
