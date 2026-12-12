package com.dynorixz.smarthome.tile

import android.content.Context
import com.dynorixz.smarthome.R
import com.dynorixz.smarthome.domain.CapabilityAction
import com.dynorixz.smarthome.domain.CapabilityActionFactory
import com.dynorixz.smarthome.domain.Device
import com.dynorixz.smarthome.domain.TelevisionControls
import com.dynorixz.smarthome.domain.isTelevision
import com.dynorixz.smarthome.domain.tvStep
import java.util.UUID

internal enum class TvTileCommand(val glyph: String, val label: String, val icon: Int? = null) {
    QUIETER("−", "Тише"),
    LOUDER("+", "Громче"),
    MUTE("", "Без звука", R.drawable.ic_tv_mute),
    UNMUTE("", "Вернуть звук", R.drawable.ic_tv_sound),
    TURN_ON("", "Включить ТВ", R.drawable.ic_shortcut_power),
    TURN_OFF("", "Выключить ТВ", R.drawable.ic_shortcut_power);

    fun action(device: Device): CapabilityAction? {
        if (!device.isTelevision() || !device.reachable) return null
        val tv = TelevisionControls(device)
        return when (this) {
            QUIETER, LOUDER -> tv.volume?.tvStep(this == LOUDER)
            MUTE, UNMUTE -> tv.mute?.let { CapabilityActionFactory.boolean(it, this == MUTE) }
            TURN_ON, TURN_OFF -> tv.power?.let { CapabilityActionFactory.boolean(it, this == TURN_ON) }
        }
    }
}

/**
 * Wear OS can pass the previous click ID on a subsequent tile refresh. Persist one
 * ticket for the shown layout and consume it before sending a command.
 */
internal class TvTileTickets(context: Context) {
    private val storage = context.getSharedPreferences("tv_tile_ticket", Context.MODE_PRIVATE)

    fun issue(deviceId: String): String? = synchronized(lock) {
        if (storage.getString("device", null) == deviceId) {
            storage.getString("token", null)?.let { return it }
        }
        val token = UUID.randomUUID().toString()
        token.takeIf { storage.edit().putString("token", token).putString("device", deviceId).commit() }
    }

    fun consume(clickId: String): Pair<String, TvTileCommand>? = synchronized(lock) {
        val parts = clickId.split(':')
        if (parts.size != 3 || parts[0] != "tv") return null
        val command = TvTileCommand.entries.firstOrNull { it.name == parts[2] } ?: return null
        if (storage.getString("token", null) != parts[1]) return null
        val deviceId = storage.getString("device", null) ?: return null
        if (!storage.edit().clear().commit()) return null
        deviceId to command
    }

    private companion object {
        val lock = Any()
    }
}
