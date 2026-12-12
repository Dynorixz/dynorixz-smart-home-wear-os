package com.dynorixz.smarthome.ui.apartment

import com.dynorixz.smarthome.domain.Capability
import com.dynorixz.smarthome.domain.Device
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ApartmentModelsTest {
    @Test fun departureNeverAddsUnapprovedOrUnreachableDevices() {
        val demo = DemoApartment.create()
        val lamp = demo.devices.first { it.id == "living-light" }
        val home = demo.copy(devices = demo.devices + listOf(
            lamp.copy(id = "other-home", householdId = "other"),
            lamp.copy(id = "offline", reachable = false),
            lamp.copy(id = "unknown", capabilities = listOf(lamp.departurePower()!!.copy(value = null))),
            lamp.copy(id = "heater", type = "devices.types.thermostat"),
        ))
        val approved = setOf(lamp.id, "bed-light", "other-home", "offline", "unknown", "heater")
        assertEquals(listOf(lamp.id), home.confirmedDepartureTargets(DemoApartment.HOUSE, approved).map(Device::id))
    }

    @Test fun planSeparatesHomesAndKeepsUnassignedDevicesVisible() {
        val demo = DemoApartment.create()
        val lamp = demo.devices.first { it.id == "living-light" }
        val home = demo.copy(devices = demo.devices + listOf(
            lamp.copy(id = "unknown-room", roomId = "missing"),
            lamp.copy(id = "other-home", householdId = "other"),
        ))
        val rooms = home.planRooms(DemoApartment.HOUSE)
        assertEquals(5, rooms.size)
        assertEquals(listOf("unknown-room"), rooms.last().devices.map(Device::id))
        assertFalse(rooms.flatMap { it.devices }.any { it.id == "other-home" })
    }

    @Test fun simulatedSceneChangesPlanAndOpeningIsIndependentOfLight() {
        val home = DemoApartment.scenario(DemoApartment.create(), cinema = true)
        val rooms = home.planRooms(DemoApartment.HOUSE)
        assertEquals(0x9567F0, rooms.first().lightsOn.single().planRgb())
        assertTrue(rooms[2].lightsOn.isEmpty())
        assertEquals(1, rooms[2].openCount)
        val simulatedWindow = DemoApartment.toggle(home.devices.first { it.id == "window" })
        assertEquals(Opening.CLOSED, simulatedWindow.opening())
        val curtain = DemoApartment.toggle(home.devices.first { it.id == "curtain" })
        assertEquals(JsonPrimitive(100), curtain.capabilities.filterIsInstance<Capability.Range>().single().value)
    }
}
