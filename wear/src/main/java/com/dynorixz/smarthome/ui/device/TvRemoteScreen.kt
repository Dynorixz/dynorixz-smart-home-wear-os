package com.dynorixz.smarthome.ui.device

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onPreRotaryScrollEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.dynorixz.smarthome.R
import com.dynorixz.smarthome.domain.Capability
import com.dynorixz.smarthome.domain.CapabilityAction
import com.dynorixz.smarthome.domain.CapabilityActionFactory
import com.dynorixz.smarthome.domain.TelevisionControls
import com.dynorixz.smarthome.domain.tvChannel
import com.dynorixz.smarthome.domain.tvStep
import com.dynorixz.smarthome.domain.tvValue
import kotlin.math.abs

private enum class RemotePage { CONTROLS, INPUTS, CHANNEL, DETAILS }

@Composable
internal fun TvRemoteScreen(
    state: DeviceUiState.Content,
    execute: (CapabilityAction, Long) -> Unit,
    onRefresh: () -> Unit,
) {
    val device = state.device
    val controls = remember(device) { TelevisionControls(device) }
    val accent = Color(0xFFB7A8FF)
    var page by rememberSaveable(device.id) { mutableStateOf(RemotePage.CONTROLS) }
    BackHandler(enabled = page != RemotePage.CONTROLS) { page = RemotePage.CONTROLS }
    when (page) {
        RemotePage.CONTROLS -> TvControlsPage(state, controls, accent, execute, onRefresh) { page = it }
        RemotePage.INPUTS -> DevicePage(showScrollIndicator = true) {
            item { Text("Вход телевизора", fontSize = 17.sp) }
            val input = controls.inputs
            if (input != null) {
                items(input.modes.distinct(), key = { it }) { mode ->
                    val active = mode == controls.selectedInput
                    Button(
                        onClick = {
                            execute(CapabilityActionFactory.mode(input, mode), 0)
                            page = RemotePage.CONTROLS
                        },
                        enabled = device.reachable && !active,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(inputLabel(mode)) },
                        secondaryLabel = if (active) ({ Text("Выбран") }) else null,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    )
                }
            }
            item { RemoteButton("К пульту", onClick = { page = RemotePage.CONTROLS }) }
        }
        RemotePage.CHANNEL -> ChannelKeypad(controls.channel, device.reachable, { page = RemotePage.CONTROLS }) {
            execute(it, 0)
            page = RemotePage.CONTROLS
        }
        RemotePage.DETAILS -> DeviceDetailScreen(
            device, state.pendingInstance, state.error, state.refreshing, execute, onRefresh,
        )
    }
}

@Composable
private fun TvControlsPage(
    state: DeviceUiState.Content,
    controls: TelevisionControls,
    accent: Color,
    execute: (CapabilityAction, Long) -> Unit,
    onRefresh: () -> Unit,
    open: (RemotePage) -> Unit,
) {
    val device = state.device
    val volume = controls.volume
    val reachable = device.reachable
    val rotaryFocus = remember(device.id) { FocusRequester() }
    var rotaryDistance by remember(device.id) { mutableFloatStateOf(0f) }
    val rotaryStep = with(LocalDensity.current) { 12.dp.toPx() }
    val rotary = if (volume != null && reachable) {
        Modifier.onPreRotaryScrollEvent { event ->
            rotaryDistance += event.verticalScrollPixels
            if (abs(rotaryDistance) >= rotaryStep) {
                volume.tvStep(rotaryDistance > 0)?.let { execute(it, if (it.relative) 0 else 180) }
                rotaryDistance = 0f
            }
            true
        }.focusRequester(rotaryFocus).focusable()
    } else Modifier
    LaunchedEffect(device.id, volume != null && reachable) {
        if (volume != null && reachable) rotaryFocus.requestFocus()
    }
    Box(Modifier.fillMaxSize().then(rotary)) {
        DevicePage(showScrollIndicator = true) {
            item(key = "tv-title") {
                Row(
                    Modifier.fillMaxWidth(.77f).padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(painterResource(R.drawable.gallery_tv), null, Modifier.size(37.dp))
                    Column(Modifier.weight(1f)) {
                        Text(device.name, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            when {
                                !reachable -> "Нет связи"
                                controls.poweredOn == true -> "Включён"
                                controls.poweredOn == false -> "Выключен"
                                else -> "Пульт ТВ"
                            },
                            fontSize = 11.sp, color = accent,
                        )
                    }
                }
            }
            state.error?.let { error -> item(key = "tv-error") { DeviceNotice(error, true) } }
            if (volume != null) item(key = "tv-volume") {
                StepPad("Громкость", volume, reachable, accent, execute, if (reachable) "Кнопки или безель" else null)
            }
            val power = controls.power
            if (power != null) item(key = "tv-power") {
                if (controls.poweredOn == null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(true, false).forEach { on ->
                            RemoteButton(if (on) "Включить" else "Выключить", reachable, Modifier.weight(1f)) {
                                execute(CapabilityActionFactory.boolean(power, on), 0)
                            }
                        }
                    }
                } else {
                    RemoteButton(if (controls.poweredOn) "Выключить ТВ" else "Включить ТВ", reachable) {
                        execute(CapabilityActionFactory.boolean(power, !controls.poweredOn), 0)
                    }
                }
            }
            val mute = controls.mute
            if (mute != null) item(key = "tv-mute") {
                if (controls.muted == null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(true, false).forEach { muted ->
                            RemoteButton(if (muted) "Без звука" else "Со звуком", reachable, Modifier.weight(1f)) {
                                execute(CapabilityActionFactory.boolean(mute, muted), 0)
                            }
                        }
                    }
                } else {
                    RemoteButton(if (controls.muted) "Вернуть звук" else "Без звука", reachable) {
                        execute(CapabilityActionFactory.boolean(mute, !controls.muted), 0)
                    }
                }
            }
            val channel = controls.channel
            if (channel != null) {
                item(key = "tv-channel") { StepPad("Канал", channel, reachable, accent, execute) }
                if (channel.randomAccess) item(key = "tv-channel-number") {
                    RemoteButton("Номер канала", reachable) { open(RemotePage.CHANNEL) }
                }
            }
            if (controls.inputs != null) item(key = "tv-inputs") {
                Button(
                    onClick = { open(RemotePage.INPUTS) }, enabled = reachable, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Выбрать вход") },
                    secondaryLabel = controls.selectedInput?.let { current -> { Text(inputLabel(current)) } },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                )
            }
            if (!controls.hasCommands) item(key = "tv-no-commands") {
                DeviceNotice("Телевизор пока не передал команды пульта")
            }
            if (device.properties.isNotEmpty() || device.capabilities.any {
                    it !in listOf(controls.power, controls.mute, controls.volume, controls.channel, controls.inputs)
                }
            ) item(key = "tv-details") { RemoteButton("Все функции ТВ") { open(RemotePage.DETAILS) } }
            item(key = "tv-refresh") {
                RemoteButton(if (state.refreshing) "Обновляем…" else "Обновить состояние", !state.refreshing, onClick = onRefresh)
            }
        }
    }
}

@Composable
private fun StepPad(
    title: String,
    control: Capability.Range,
    reachable: Boolean,
    accent: Color,
    execute: (CapabilityAction, Long) -> Unit,
    hint: String? = null,
) {
    DeviceCard(accent) {
        Text(title, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            listOf(false, true).forEach { increase ->
                if (increase) {
                    val value = control.tvValue()?.let {
                        java.text.NumberFormat.getNumberInstance().format(it)
                    } ?: "—"
                    Text(value, Modifier.weight(1f), color = accent, textAlign = TextAlign.Center, fontSize = 25.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val action = control.tvStep(increase)
                val description = when (control.instance) {
                    "volume" -> if (increase) "Громче" else "Тише"
                    else -> if (increase) "Следующий канал" else "Предыдущий канал"
                }
                IconButton(
                    onClick = { action?.let { execute(it, if (it.relative) 0 else 180) } },
                    enabled = reachable && action != null,
                    modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(),
                ) {
                    Icon(if (increase) Icons.Rounded.Add else Icons.Rounded.Remove, description, Modifier.size(22.dp))
                }
            }
        }
        hint?.let { Text(it, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun ChannelKeypad(
    channel: Capability.Range?,
    reachable: Boolean,
    onBack: () -> Unit,
    send: (CapabilityAction) -> Unit,
) {
    var digits by rememberSaveable { mutableStateOf("") }
    val action = digits.toIntOrNull()?.let { channel?.tvChannel(it) }
    DevicePage(showScrollIndicator = true) {
        item { Text("Номер канала", fontSize = 14.sp) }
        item { Text(digits.ifEmpty { "—" }, fontSize = 24.sp, color = MaterialTheme.colorScheme.primary) }
        items(listOf("123", "456", "789", "↩0⌫")) { row ->
            Row(Modifier.fillMaxWidth(.84f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { key ->
                    RemoteButton(key.toString(), modifier = Modifier.weight(1f)) {
                        when (key) {
                            '↩' -> onBack()
                            '⌫' -> digits = digits.dropLast(1)
                            else -> if (digits.length < 10) digits = (digits + key).trimStart('0').ifEmpty { "0" }
                        }
                    }
                }
            }
        }
        item { RemoteButton("Переключить", reachable && action != null) { action?.let(send) } }
    }
}

@Composable
private fun RemoteButton(
    title: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onClick: () -> Unit,
) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier,
        label = { Text(title, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 12.sp) },
        colors = ButtonDefaults.filledTonalButtonColors())
}

private fun inputLabel(mode: String): String {
    val ordinal = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten").indexOf(mode)
    return when {
        ordinal >= 0 -> "Вход ${ordinal + 1}"
        mode.startsWith("hdmi", ignoreCase = true) -> "HDMI " + mode.drop(4).trim('_', '-', ' ')
        else -> mode.replace('_', ' ')
    }.trimEnd()
}
