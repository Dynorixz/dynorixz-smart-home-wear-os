package com.dynorixz.smarthome.ui.apartment

import android.app.Application
import com.dynorixz.smarthome.domain.ActionOutcome
import com.dynorixz.smarthome.domain.CapabilityAction
import com.dynorixz.smarthome.domain.SmartHome
import com.dynorixz.smarthome.domain.SmartHomeRepository
import com.dynorixz.smarthome.ui.WearSurfaceUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ApartmentDepartureTest {
    @Test fun rechecksTheApprovedListAndSendsOnlyExplicitOff() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val home = DemoApartment.create()
            val fresh = home.copy(devices = home.devices.map { if (it.id == "socket") DemoApartment.toggle(it) else it })
            val repository = FakeRepository(fresh)
            val context = RuntimeEnvironment.getApplication()
            val model = ApartmentViewModel(context, repository, WearSurfaceUpdater(context))
            listOf("living-light", "socket", "kitchen-light").forEach(model::toggleSelection)
            val approved = listOf(DepartureAction("living-light", "Торшер"), DepartureAction("socket", "Розетка"))
            model.turnOff(DemoApartment.HOUSE, approved)
            advanceUntilIdle()
            assertEquals(listOf("living-light" to JsonPrimitive(false)), repository.commands.map { it.first to it.second.value })
            assertEquals(2, repository.reads)
            assertEquals(DepartureResult(1, 1, emptyList()), model.state.value.result)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun failedRefreshDoesNotSendCommandsFromCache() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = FakeRepository(DemoApartment.create(), refreshFails = true)
            val context = RuntimeEnvironment.getApplication()
            val model = ApartmentViewModel(context, repository, WearSurfaceUpdater(context))
            model.toggleSelection("living-light")
            model.turnOff(DemoApartment.HOUSE, listOf(DepartureAction("living-light", "Торшер")))
            advanceUntilIdle()
            assertTrue(repository.commands.isEmpty())
            assertEquals(1, repository.reads)
            assertFalse(model.state.value.busy)
            assertNotNull(model.state.value.error)
        } finally { Dispatchers.resetMain() }
    }

    private class FakeRepository(private val snapshot: SmartHome, private val refreshFails: Boolean = false) : SmartHomeRepository {
        val commands = mutableListOf<Pair<String, CapabilityAction>>()
        var reads = 0
        override fun observeHome() = flowOf(snapshot)
        override suspend fun refreshHome(): SmartHome {
            reads++
            check(!refreshFails)
            return snapshot
        }
        override suspend fun executeDeviceAction(deviceId: String, action: CapabilityAction): ActionOutcome {
            commands += deviceId to action
            return ActionOutcome(null, true, emptyList())
        }
        override suspend fun refreshDevice(deviceId: String) = error("Not used")
        override suspend fun refreshGroup(groupId: String) = error("Not used")
        override suspend fun executeGroupAction(groupId: String, action: CapabilityAction) = error("Not used")
        override suspend fun executeScenario(scenarioId: String) = error("Not used")
        override suspend fun clearCache() = Unit
    }
}
