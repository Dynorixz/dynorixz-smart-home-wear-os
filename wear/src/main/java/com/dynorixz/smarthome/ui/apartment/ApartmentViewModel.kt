package com.dynorixz.smarthome.ui.apartment

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dynorixz.smarthome.domain.CapabilityActionFactory
import com.dynorixz.smarthome.domain.SmartHome
import com.dynorixz.smarthome.domain.SmartHomeRepository
import com.dynorixz.smarthome.ui.WearSurfaceUpdater
import com.dynorixz.smarthome.ui.runSuspendCatching
import com.dynorixz.smarthome.ui.userMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class DepartureAction(val deviceId: String, val label: String)
internal data class DepartureResult(val accepted: Int, val skipped: Int, val failures: List<String>)

internal data class ApartmentState(
    val home: SmartHome? = null,
    val selection: Set<String> = emptySet(),
    val busy: Boolean = true,
    val error: String? = null,
    val result: DepartureResult? = null,
)

@HiltViewModel
internal class ApartmentViewModel @Inject constructor(
    @param:ApplicationContext context: Context,
    private val repository: SmartHomeRepository,
    private val surfaceUpdater: WearSurfaceUpdater,
) : ViewModel() {
    private val prefs = context.getSharedPreferences("apartment_departure", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(ApartmentState(selection = prefs.getStringSet("devices", emptySet()).orEmpty().toSet(), busy = false))
    val state = mutableState.asStateFlow()

    fun refresh() {
        if (state.value.busy) return
        mutableState.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            if (state.value.home == null) {
                val cached = repository.observeHome().first()
                if (cached != null) mutableState.update { it.copy(home = cached.copy(isStale = true)) }
            }
            runSuspendCatching { repository.refreshHome() }
                .onSuccess { home -> mutableState.update { it.copy(home = home, busy = false) } }
                .onFailure { failure -> mutableState.update { it.copy(home = it.home?.copy(isStale = true), busy = false, error = failure.userMessage()) } }
        }
    }

    fun toggleSelection(id: String) {
        if (state.value.busy) return
        val next = state.value.selection.toMutableSet()
        if (!next.remove(id)) next.add(id)
        // The confirmation limits a batch per home. Users can keep different selections for different homes.
        prefs.edit().putStringSet("devices", next.toSet()).apply()
        mutableState.update { it.copy(selection = next, result = null) }
    }

    fun turnOff(householdId: String, approved: List<DepartureAction>) {
        if (state.value.busy || approved.isEmpty()) return
        val ids = approved.take(DEPARTURE_LIMIT).map { it.deviceId }.toSet().intersect(state.value.selection)
        if (ids.isEmpty()) return
        mutableState.update { it.copy(busy = true, result = null, error = null) }
        viewModelScope.launch {
            runSuspendCatching { repository.refreshHome() }.onSuccess { fresh ->
                // No device that appeared or turned on after confirmation can be added to this batch.
                val targets = fresh.confirmedDepartureTargets(householdId, ids)
                var accepted = 0
                val failures = mutableListOf<String>()
                for (target in targets) {
                    val power = target.departurePower() ?: continue
                    runSuspendCatching {
                        check(repository.executeDeviceAction(target.id, CapabilityActionFactory.boolean(power, false)).successful)
                    }.onSuccess { accepted++ }.onFailure { failures += "${target.name} — ${it.userMessage()}" }
                }
                val latest = runSuspendCatching { repository.refreshHome() }
                mutableState.update { it.copy(
                    home = latest.getOrNull() ?: fresh.copy(isStale = true),
                    busy = false,
                    result = DepartureResult(accepted, ids.size - targets.size, failures),
                    error = latest.exceptionOrNull()?.userMessage(),
                ) }
                if (accepted > 0) surfaceUpdater.requestAll()
            }.onFailure { failure ->
                mutableState.update { it.copy(busy = false, home = it.home?.copy(isStale = true), error = failure.userMessage()) }
            }
        }
    }
}
