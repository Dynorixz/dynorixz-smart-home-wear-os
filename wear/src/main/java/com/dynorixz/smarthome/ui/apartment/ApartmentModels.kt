package com.dynorixz.smarthome.ui.apartment

import com.dynorixz.smarthome.domain.Capability
import com.dynorixz.smarthome.domain.Device
import com.dynorixz.smarthome.domain.DeviceProperty
import com.dynorixz.smarthome.domain.SmartHome
import com.dynorixz.smarthome.ui.home.galleryPower
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

internal const val DEPARTURE_LIMIT = 8
internal const val UNASSIGNED_ROOM = "__beta_unassigned__"

internal data class PlanRoom(val id: String, val name: String, val devices: List<Device>) {
    val lightsOn: List<Device> get() = devices.filter { it.reachable && it.isLight() && it.galleryPower() == true }
    val openCount: Int get() = devices.count { it.opening() == Opening.OPEN }
    val temperature: String? get() = devices.asSequence().filter { it.reachable }
        .flatMap { it.properties.asSequence().filterIsInstance<DeviceProperty.FloatValue>() }
        .firstOrNull { it.instance == "temperature" && it.unit == "unit.temperature.celsius" && it.value?.isFinite() == true }
        ?.value?.let { String.format("%.1f°", it) }
}

internal fun SmartHome.planRooms(householdId: String): List<PlanRoom> {
    val houseRooms = rooms.filter { it.householdId == householdId }
    val byId = houseRooms.associateBy { it.id }
    val devicesByRoom = devices.filter { it.householdId == householdId }.groupBy { device ->
        byId[device.roomId]?.id ?: houseRooms.firstOrNull { device.id in it.deviceIds }?.id ?: UNASSIGNED_ROOM
    }
    val named = houseRooms.map { PlanRoom(it.id, it.name, devicesByRoom[it.id].orEmpty()) }
    val unassigned = devicesByRoom[UNASSIGNED_ROOM].orEmpty()
    return if (unassigned.isEmpty()) named else named + PlanRoom(UNASSIGNED_ROOM, "Без комнаты", unassigned)
}

internal enum class Opening { OPEN, CLOSED, UNKNOWN }
internal fun Device.opening(): Opening = if (!reachable) Opening.UNKNOWN else when (openingProperty()?.value) {
    "open", "opened" -> Opening.OPEN
    "close", "closed" -> Opening.CLOSED
    else -> Opening.UNKNOWN
}
internal fun Device.openingProperty() = properties.filterIsInstance<DeviceProperty.Event>().firstOrNull { it.instance == "open" }
internal fun Device.isLight() = type == "devices.types.light" || type.startsWith("devices.types.light.")
internal fun Device.departurePower() = capabilities.filterIsInstance<Capability.OnOff>().firstOrNull { it.instance == "on" }
internal fun Device.departurePowerState() = (departurePower()?.value as? JsonPrimitive)?.booleanOrNull
internal fun Device.canSelectForDeparture() =
    (isLight() || type == "devices.types.socket" || type.startsWith("devices.types.socket.")) && departurePower() != null

internal fun Device.planRgb(): Int? {
    fun rgb(value: Int?) = value?.takeIf { it in 0..0xFFFFFF }
    for (setting in capabilities.filterIsInstance<Capability.ColorSetting>()) {
        val direct = rgb((setting.value as? JsonPrimitive)?.intOrNull)
        if (setting.instance == "rgb" && direct != null) return direct
        val objectValue = setting.value as? JsonObject ?: continue
        rgb((objectValue["rgb"] as? JsonPrimitive)?.intOrNull)?.let { return it }
        val hsv = (objectValue["hsv"] as? JsonObject) ?: objectValue.takeIf { setting.instance == "hsv" } ?: continue
        val hue = (hsv["h"] as? JsonPrimitive)?.doubleOrNull ?: continue
        val saturation = (hsv["s"] as? JsonPrimitive)?.doubleOrNull ?: continue
        val brightness = (hsv["v"] as? JsonPrimitive)?.doubleOrNull ?: continue
        if (hue in 0.0..360.0 && saturation in 0.0..100.0 && brightness in 0.0..100.0) {
            return android.graphics.Color.HSVToColor(floatArrayOf(hue.toFloat(), (saturation / 100).toFloat(), (brightness / 100).toFloat())) and 0xFFFFFF
        }
    }
    return null
}

internal fun SmartHome.confirmedDepartureTargets(householdId: String, selectedIds: Set<String>): List<Device> =
    devices.filter { it.householdId == householdId && it.id in selectedIds && it.canSelectForDeparture() && it.reachable && it.departurePowerState() == true }
        .take(DEPARTURE_LIMIT)
