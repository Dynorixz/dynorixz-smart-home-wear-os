package com.dynorixz.smarthome.ui.apartment

import com.dynorixz.smarthome.domain.*
import kotlinx.serialization.json.JsonPrimitive

internal object DemoApartment {
    const val HOUSE = "demo"
    private const val LIVING = "living"
    private const val BED = "bed"
    private const val KITCHEN = "kitchen"
    private const val HALL = "hall"
    val scenarioIds = listOf("Кино", "Доброе утро")
    val initiallySelected = setOf("living-light", "bed-light", "kitchen-light", "socket")
    private val rooms = listOf(Room(LIVING, "Гостиная", HOUSE, emptyList()), Room(BED, "Спальня", HOUSE, emptyList()),
        Room(KITCHEN, "Кухня", HOUSE, emptyList()), Room(HALL, "Прихожая", HOUSE, emptyList()))
    private fun device(id: String, name: String, room: String, kind: String, capabilities: List<Capability> = emptyList(),
        properties: List<DeviceProperty> = emptyList()) = Device(id, name, "devices.types.$kind", room, HOUSE,
        emptyList(), capabilities, properties, true)
    private fun power(on: Boolean) = Capability.OnOff("on", true, false, JsonPrimitive(on), null)
    private fun lamp(id: String, name: String, room: String, initial: Boolean, rgb: Int) =
        device(id, name, room, "light", listOf(power(initial), Capability.ColorSetting("rgb", "rgb", null,
            emptyList(), true, false, JsonPrimitive(rgb), null)))
    private fun temperature(value: Double) = DeviceProperty.FloatValue("temperature", "unit.temperature.celsius", value, true, false, null)
    private fun opening(open: Boolean) = DeviceProperty.Event("open", if (open) "opened" else "closed", listOf("opened", "closed"), true, false, null)
    private fun curtains(open: Boolean) = Capability.Range("open", "unit.percent", true, ValueRange(0.0, 100.0, 1.0),
        true, false, JsonPrimitive(if (open) 100 else 0), null)
    fun create() = SmartHome(rooms, emptyList(), listOf(
        lamp("living-light", "Торшер", LIVING, true, 0xFFC080),
        lamp("bed-light", "Ночник", BED, false, 0xAF8AFF),
        lamp("kitchen-light", "Лента", KITCHEN, true, 0x67EEC8),
        device("socket", "Розетка", LIVING, "socket", listOf(power(true))),
        device("curtain", "Шторы", BED, "openable.curtain", listOf(curtains(false))),
        device("living-temp", "Климат", LIVING, "sensor", properties = listOf(temperature(22.5))),
        device("bed-temp", "Климат", BED, "sensor", properties = listOf(temperature(20.3))),
        device("window", "Окно", KITCHEN, "sensor.open", properties = listOf(opening(true))),
        device("door", "Входная дверь", HALL, "sensor.open", properties = listOf(opening(false))),
    ), scenarioIds.map { Scenario(it, it) }, listOf(Household(HOUSE, "Демоквартира")), null,
        System.currentTimeMillis(), false)

    fun toggle(device: Device): Device = device.copy(
        capabilities = device.capabilities.map {
            when (it) {
                is Capability.OnOff -> power(it.value != JsonPrimitive(true))
                is Capability.Range -> if (it.instance == "open") curtains(it.value == JsonPrimitive(0)) else it
                else -> it
            }
        },
        properties = device.properties.map { if (it is DeviceProperty.Event && it.instance == "open") opening(device.opening() != Opening.OPEN) else it },
    )

    fun scenario(home: SmartHome, cinema: Boolean): SmartHome = home.copy(devices = home.devices.map { device ->
        if (!device.isLight()) return@map device
        device.copy(capabilities = device.capabilities.map { capability ->
            when (capability) {
                is Capability.OnOff -> power(!cinema || device.id == "living-light")
                is Capability.ColorSetting -> capability.copy(value = JsonPrimitive(if (cinema) 0x9567F0 else 0xFFD59C))
                else -> capability
            }
        })
    })
}
