package com.dynorixz.smarthome.domain

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

internal fun String.isTelevisionType() =
    this == "devices.types.media_device.tv" || this == "devices.types.tv"

internal fun Device.isTelevision() = type.isTelevisionType()

internal class TelevisionControls(device: Device) {
    val power = device.capabilities.filterIsInstance<Capability.OnOff>().firstOrNull { it.instance == "on" }
    val mute = device.capabilities.filterIsInstance<Capability.Toggle>().firstOrNull { it.instance == "mute" }
    val volume = device.capabilities.filterIsInstance<Capability.Range>().firstOrNull { it.instance == "volume" }
    val channel = device.capabilities.filterIsInstance<Capability.Range>().firstOrNull { it.instance == "channel" }
    val inputs = device.capabilities.filterIsInstance<Capability.Mode>()
        .firstOrNull { it.instance == "input_source" && it.modes.isNotEmpty() }
    val poweredOn = (power?.value as? JsonPrimitive)?.booleanOrNull
    val muted = (mute?.value as? JsonPrimitive)?.booleanOrNull
    val selectedInput = (inputs?.value as? JsonPrimitive)?.contentOrNull
    val hasCommands = power != null || mute != null || volume != null || channel != null || inputs != null
}

internal fun Capability.Range.tvValue(): Double? = (value as? JsonPrimitive)?.doubleOrNull
    ?.takeIf { it.isFinite() && it in range.min..range.max }

internal fun Capability.Range.tvStep(increase: Boolean): CapabilityAction? {
    val delta = (if (increase) 1 else -1) * range.precision
    val current = tvValue()
    if (!randomAccess || current == null) {
        return CapabilityAction(type, instance, JsonPrimitive(delta), relative = true)
    }
    return CapabilityActionFactory.range(this, current + delta)
        .takeUnless { (it.value as? JsonPrimitive)?.doubleOrNull == current }
}

internal fun Capability.Range.tvChannel(number: Int): CapabilityAction? {
    if (!randomAccess || number.toDouble() !in range.min..range.max) return null
    return CapabilityActionFactory.range(this, number.toDouble())
        .takeIf { (it.value as? JsonPrimitive)?.doubleOrNull == number.toDouble() }
}
