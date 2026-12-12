package com.dynorixz.smarthome.ui.apartment

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bed
import androidx.compose.material.icons.rounded.DoorFront
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Kitchen
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Weekend
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.dynorixz.smarthome.domain.Capability
import com.dynorixz.smarthome.domain.Device
import com.dynorixz.smarthome.domain.Household
import com.dynorixz.smarthome.domain.SmartHome
import com.dynorixz.smarthome.ui.home.galleryStatus
import java.util.Date
import kotlinx.coroutines.delay

private val Mint = Color(0xFFA0F4D6)
private val Cream = Color(0xFFFFCB8E)
private val Muted = Color(0xFFB7CCC8)
private val Paper = Color(0xFFF3FBF8)
private val Panel = Color(0xFF18312F)
private val Background = Color(0xFF091513)
private enum class Page { PLAN, ROOM, DEPARTURE, CONFIRM }

internal class DemoApartmentViewModel : ViewModel() {
    var home by mutableStateOf(DemoApartment.create())
    var selected by mutableStateOf(DemoApartment.initiallySelected)
    var result by mutableStateOf<DepartureResult?>(null)
}

@Composable
internal fun DemoApartmentScreen(model: DemoApartmentViewModel = viewModel(), onExit: () -> Unit) = with(model) {
    ApartmentScreen(
        state = ApartmentState(home, selected, busy = false, result = result),
        demo = true,
        onExit = onExit,
        onRefresh = { home = home.copy(updatedAtMillis = System.currentTimeMillis()) },
        onOpenDevice = { id -> home = home.copy(devices = home.devices.map { if (it.id == id) DemoApartment.toggle(it) else it }) },
        onScenario = { home = DemoApartment.scenario(home, cinema = it == DemoApartment.scenarioIds.first()) },
        onToggleSelection = { id -> selected = if (id in selected) selected - id else selected + id; result = null },
        onTurnOff = { house, approved ->
            val ids = home.confirmedDepartureTargets(house, approved.map { it.deviceId }.toSet().intersect(selected)).map { it.id }.toSet()
            home = home.copy(devices = home.devices.map { if (it.id in ids) DemoApartment.toggle(it) else it })
            result = DepartureResult(ids.size, approved.size - ids.size, emptyList())
        },
    )
}

@Composable
internal fun ApartmentScreen(
    state: ApartmentState,
    demo: Boolean = false,
    onExit: (() -> Unit)? = null,
    onRefresh: () -> Unit,
    onOpenDevice: (String) -> Unit,
    onScenario: (String) -> Unit = {},
    onToggleSelection: (String) -> Unit,
    onTurnOff: (String, List<DepartureAction>) -> Unit,
    onSettings: (() -> Unit)? = null,
    homeActions: ScalingLazyListScope.() -> Unit = {},
) {
    val home = state.home
    val homes = remember(home) { home?.availableHouseholds().orEmpty() }
    var houseId by rememberSaveable { mutableStateOf<String?>(null) }
    val house = homes.firstOrNull { it.id == houseId } ?: homes.firstOrNull()
    val rooms = remember(home, house) { house?.let { home?.planRooms(it.id) }.orEmpty() }
    var floorPage by rememberSaveable { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf(Page.PLAN) }
    var roomId by rememberSaveable { mutableStateOf<String?>(null) }
    var approved by remember { mutableStateOf<List<DepartureAction>>(emptyList()) }
    var demoMessage by remember { mutableStateOf<String?>(null) }
    val timestamp = home?.updatedAtMillis
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timestamp) {
        if (!demo) while (true) { now = System.currentTimeMillis(); delay(10_000) }
    }
    val fresh = demo || home?.let { !it.isStale && now - it.updatedAtMillis in -1_000..120_000L } == true
    val devices = rooms.flatMap { it.devices }
    val selectable = devices.filter(Device::canSelectForDeparture)
    val roomNames = remember(rooms) { rooms.flatMap { room -> room.devices.map { it.id to room.name } }.toMap() }
    val targetIds = if (fresh && house != null) home?.confirmedDepartureTargets(house.id, state.selection).orEmpty().map { it.id }.toSet() else emptySet()
    val currentRoom = rooms.firstOrNull { it.id == roomId }
    val back: () -> Unit = {
        when (page) {
            Page.CONFIRM -> { page = Page.DEPARTURE; approved = emptyList() }
            Page.DEPARTURE -> { page = Page.PLAN }
            Page.ROOM -> { page = Page.PLAN }
            Page.PLAN -> { onExit?.invoke() }
        }
    }
    BackHandler(enabled = page != Page.PLAN || onExit != null) { back() }
    val context = LocalContext.current
    val checkedAt = timestamp?.let { DateFormat.getTimeFormat(context).format(Date(it)) }
    key(page) {
        ApartmentList {
            item {
                ApartmentHeader(
                    title = when (page) {
                        Page.PLAN -> "Живая квартира"
                        Page.ROOM -> currentRoom?.name ?: "Комната"
                        Page.DEPARTURE -> "Я ухожу"
                        Page.CONFIRM -> "Выключить?"
                    },
                    onSettings = onSettings.takeIf { page == Page.PLAN },
                    subtitle = when {
                        demo -> "Демоквартира"
                        home == null -> house?.name
                        !fresh -> "Снимок в $checkedAt"
                        else -> "Проверено в $checkedAt"
                    },
                )
            }
            if (homes.size > 1 && (page == Page.PLAN || page == Page.DEPARTURE)) item {
                ApartmentButton(house?.name.orEmpty(), "Другой дом", enabled = !state.busy) {
                    val next = (homes.indexOf(house) + 1) % homes.size
                    houseId = homes[next].id
                    floorPage = 0
                }
            }
            when (page) {
                Page.PLAN -> {
                    val pages = rooms.chunked(4)
                    val index = floorPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                    if (pages.isNotEmpty()) item {
                        FloorPlan(pages[index], fresh) { id -> roomId = id; page = Page.ROOM }
                    } else if (!state.busy) item { SmallText("Комнат пока нет") }
                    if (pages.size > 1) item {
                        ApartmentButton("Комнаты ${index + 1} из ${pages.size}", "Следующий план") { floorPage = (index + 1) % pages.size }
                    }
                    if (house != null) item {
                        val open = devices.count { it.opening() == Opening.OPEN }
                        ApartmentButton("Я ухожу", when {
                            open > 0 -> "Открыто: $open"
                            else -> "Свет, розетки и окна"
                        }, emphasized = true, onClick = {
                            page = Page.DEPARTURE
                            if (!demo) onRefresh()
                        })
                    }
                    homeActions()
                    if (demo) items(DemoApartment.scenarioIds) { scenario ->
                        ApartmentButton(scenario, if (demoMessage == scenario) "Сценарий запущен" else "Сценарий демо") {
                            onScenario(scenario)
                            demoMessage = scenario
                        }
                    }
                }
                Page.ROOM -> {
                    if (currentRoom == null || currentRoom.devices.isEmpty()) item { SmallText("В комнате нет устройств") }
                    items(currentRoom?.devices.orEmpty(), key = { it.id }) { device ->
                        val canChange = device.departurePower() != null || device.openingProperty() != null ||
                            device.capabilities.any { it is Capability.Range && it.instance == "open" }
                        val reading = device.galleryStatus()
                        ApartmentButton(device.name, reading, enabled = !demo || canChange) { demoMessage = null; onOpenDevice(device.id) }
                    }
                }
                Page.DEPARTURE -> {
                    val openings = devices.filter { it.openingProperty() != null }
                    val open = openings.count { it.opening() == Opening.OPEN }
                    val unknown = openings.count { it.opening() == Opening.UNKNOWN }
                    item {
                        SummaryStrip(
                            if (open > 0) "Открыто: $open" else if (openings.isEmpty()) "Нет датчиков открытия" else "Открытых не видно",
                            if (unknown > 0) "Без показаний: $unknown" else "Двери и окна",
                            if (open > 0) Cream else Mint,
                        )
                    }
                    val selectedCount = selectable.count { it.id in state.selection }
                    val selectedUnknown = selectable.count { it.id in state.selection && (!it.reachable || it.departurePowerState() == null) }
                    if (selectedUnknown > 0) item { SmallText("Нет состояния у выбранных: $selectedUnknown", Cream) }
                    state.result?.let { result ->
                        item { SummaryStrip("Команд принято: ${result.accepted}", "Пропущено: ${result.skipped} · ошибок: ${result.failures.size}", Mint) }
                        items(result.failures) { SmallText(it, Cream) }
                    }
                    if (targetIds.isNotEmpty()) item {
                        ApartmentButton("Выключить ${targetIds.size}", "Только выбранные включённые", emphasized = true, enabled = !state.busy) {
                            approved = selectable.filter { it.id in targetIds }.map { DepartureAction(it.id, listOfNotNull(it.name, roomNames[it.id]).joinToString(" · ")) }
                            page = Page.CONFIRM
                        }
                    }
                    if (selectedCount > DEPARTURE_LIMIT) item { SmallText("До $DEPARTURE_LIMIT устройств за раз") }
                    if (!fresh && home != null) item { SmallText("Обновите данные перед выключением", Cream) }
                    if (open > 0 || unknown > 0) items(openings.filter { it.opening() != Opening.CLOSED }, key = { "opening:${it.id}" }) { sensor ->
                        SummaryStrip(sensor.name, if (sensor.opening() == Opening.OPEN) "Открыто" else "Нет показаний", Cream)
                    }
                    if (selectable.isNotEmpty()) item { SmallText("Выберите свет и розетки для выключения") }
                    else if (!state.busy) item { SmallText("Нет светильников и розеток с управлением питанием") }
                    items(selectable, key = { "power:${it.id}" }) { device ->
                        val checked = device.id in state.selection
                        val status = when {
                            !device.reachable -> "Недоступно"
                            device.departurePowerState() == true -> "Включено"
                            device.departurePowerState() == false -> "Выключено"
                            else -> "Состояние неизвестно"
                        }
                        val place = roomNames[device.id]?.let { "$it · " }.orEmpty()
                        ApartmentButton(device.name, "$place$status · ${if (checked) "выбрано" else "выбрать"}", emphasized = checked, enabled = !state.busy) {
                            onToggleSelection(device.id)
                        }
                    }
                }
                Page.CONFIRM -> {
                    if (approved.isEmpty()) item { SmallText("Список изменился. Вернитесь к проверке.") }
                    items(approved) { item -> SummaryStrip(item.label, "Выключить питание", Cream) }
                    if (approved.isNotEmpty()) item {
                        ApartmentButton("Подтвердить", "Выключить ${approved.size}", emphasized = true, enabled = !state.busy && house != null) {
                            house?.let { onTurnOff(it.id, approved) }
                            approved = emptyList()
                            page = Page.DEPARTURE
                        }
                    }
                }
            }
            if (state.busy) item { CircularProgressIndicator(modifier = Modifier.size(24.dp)) }
            state.error?.let { item { SmallText(it, Cream) } }
            if (!demo && page != Page.CONFIRM) item { ApartmentButton("Обновить", enabled = !state.busy, onClick = onRefresh) }
            if (page != Page.PLAN || onExit != null) item {
                ApartmentButton(when {
                    page == Page.CONFIRM -> "Отмена"
                    demo && page == Page.PLAN -> "Выйти из демо"
                    else -> "Назад"
                }, onClick = back)
            }
        }
    }
}

private fun SmartHome.availableHouseholds(): List<Household> {
    val extra = (rooms.map { it.householdId } + devices.map { it.householdId }).distinct()
        .filter { id -> households.none { it.id == id } }
    return households + extra.map { Household(it, "Мой дом") }
}

@Composable
private fun ApartmentList(content: ScalingLazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF172E2A), Background)))) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = rememberScalingLazyListState(initialCenterItemIndex = 0),
            autoCentering = null,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 29.dp, bottom = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp),
            content = content,
        )
        TimeText()
    }
}

@Composable
private fun ApartmentHeader(title: String, subtitle: String?, onSettings: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
            Text(title, color = Paper, fontSize = if (onSettings == null) 17.sp else 15.sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            subtitle?.let { Text(it, color = Mint, fontSize = 10.sp, textAlign = TextAlign.Center) }
        }
        if (onSettings != null) {
            IconButton(onClick = onSettings, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Rounded.Settings, "Настройки", modifier = Modifier.size(19.dp), tint = Mint)
            }
        }
    }
}

@Composable
private fun FloorPlan(rooms: List<PlanRoom>, fresh: Boolean, onRoom: (String) -> Unit) {
    val rows = if (rooms.size == 3) listOf(rooms.take(1), rooms.drop(1)) else rooms.chunked(2)
    val outline = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(outline).background(Color(0xFF0E211E)).border(1.dp, Color(0xFF52756D), outline).padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (row in rows) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            for (room in row) RoomCell(room, fresh, Modifier.weight(1f), onRoom)
        }
    }
}

@Composable
private fun RoomCell(room: PlanRoom, fresh: Boolean, modifier: Modifier, onRoom: (String) -> Unit) {
    val lights = room.lightsOn
    val color = lights.firstNotNullOfOrNull(Device::planRgb)?.let { Color(0xFF000000L or it.toLong()) } ?: Cream
    val accent by animateColorAsState(if (lights.isNotEmpty() && fresh) color else Color(0xFF86B5A9), label = "room light")
    val shape = RoundedCornerShape(11.dp)
    val icon = when {
        room.name.contains("спаль", true) -> Icons.Rounded.Bed
        room.name.contains("кух", true) -> Icons.Rounded.Kitchen
        room.name.contains("гост", true) -> Icons.Rounded.Weekend
        room.name.contains("прих", true) -> Icons.Rounded.DoorFront
        else -> Icons.Rounded.Home
    }
    Box(modifier.heightIn(min = 60.dp).clip(shape).background(Brush.radialGradient(listOf(accent.copy(alpha = 0.30f), Panel)))
        .border(1.dp, accent.copy(alpha = 0.50f), shape).clickable { onRoom(room.id) }) {
        Canvas(Modifier.matchParentSize()) {
            val line = accent.copy(alpha = 0.15f)
            for (i in 1..3) drawLine(line, Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height))
            for (i in 1..2) drawLine(line, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp), tint = accent)
                if (room.openCount > 0) Box(Modifier.size(5.dp).background(Cream, CircleShape))
            }
            Text(room.name, color = Paper, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(room.temperature ?: if (room.openCount > 0) "Открыто: ${room.openCount}" else if (lights.isNotEmpty()) "Свет: ${lights.size}" else "${room.devices.size} устр.",
                color = Muted, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ApartmentButton(title: String, detail: String? = null, emphasized: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape)
        .background(if (emphasized && enabled) Mint else Panel).clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = 13.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(title, color = if (emphasized && enabled) Background else Paper, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        detail?.let { Text(it, color = if (emphasized && enabled) Color(0xFF214641) else Muted, fontSize = 10.sp, textAlign = TextAlign.Center) }
    }
}

@Composable
private fun SummaryStrip(title: String, description: String, color: Color) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(Panel).padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(description, color = Muted, fontSize = 10.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SmallText(text: String, color: Color = Muted) {
    Text(text, color = color, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 6.dp))
}
