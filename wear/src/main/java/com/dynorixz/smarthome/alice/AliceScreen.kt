package com.dynorixz.smarthome.alice

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.*
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.dynorixz.smarthome.alice.search.SearchResult
import com.dynorixz.smarthome.alice.watch.WatchChoice

private val Violet = Color(0xFF8957FF)
private val Lavender = Color(0xFFCEC0FF)
private val Card = Color(0xFF21182F)

@Composable
internal fun AliceScreen(
    state: AliceState,
    onMic: () -> Unit,
    onCancel: () -> Unit,
    onChoice: (VoiceTarget) -> Unit,
    onWatchChoice: (WatchChoice) -> Unit,
    onInput: () -> Unit,
    onOpenResult: (SearchResult, Boolean) -> Unit,
    onHomeLogin: () -> Unit = {}
) {
    val content = state.answer.isNotBlank() || state.searchQuery.isNotBlank() || state.requiresHomeLogin
    val list = rememberScalingLazyListState()
    val enabled = state.phase != AlicePhase.EXECUTING

    LaunchedEffect(state.answer, state.searchPage, state.choices, state.watchChoices, state.activeLinkUrl, state.linkStatus, state.requiresHomeLogin) {
        if (content) {
            val heard = if (state.heard.isBlank()) 0 else 1
            val login = if (state.requiresHomeLogin) 1 else 0
            val hasNotice = !state.searchPage?.notice.isNullOrBlank()
            val results = state.searchPage?.results.orEmpty()
            val firstResult = 3 + heard + login + if (hasNotice) 1 else 0
            val activeResult = results.indexOfFirst { it.url == state.activeLinkUrl }
            val anchor = when {
                state.requiresHomeLogin -> 2 + heard
                state.linkStatus.isNotBlank() && activeResult >= 0 -> firstResult + activeResult * 2 + 1
                hasNotice -> 3 + heard + login
                results.isNotEmpty() -> firstResult
                state.searchQuery.isNotBlank() && state.answer.isNotBlank() -> 3 + heard + login
                else -> 2 + heard + login
            }
            list.animateScrollToItem(anchor)
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Brush.radialGradient(listOf(Color(0xFF251044), Color(0xFF08060F))))
    ) {
        val orbSize = if (maxHeight < 210.dp) 60.dp else 80.dp
        if (!content) {
            Column(
                Modifier.fillMaxSize().padding(start = 26.dp, end = 26.dp, top = 30.dp, bottom = 20.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
            ) {
                Text("Алиса", color = Color.White, fontSize = 18.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                SearchPill(enabled, onInput)
                AliceOrb(
                    state,
                    Modifier.size(orbSize)
                        .clip(CircleShape)
                        .clickable(
                            enabled = enabled, role = Role.Button,
                            onClickLabel = "Говорить с Алисой", onClick = onMic
                        )
                )
                Text(
                    status(state.phase), color = Lavender, fontSize = 11.sp,
                    lineHeight = 13.sp, textAlign = TextAlign.Center
                )
            }
        } else {
            ScalingLazyColumn(
                modifier = Modifier.fillMaxSize().padding(top = 24.dp, bottom = 56.dp),
                state = list,
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item { Text("Алиса", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
                item { SearchPill(enabled, onInput) }
                if (state.heard.isNotBlank()) {
                    item {
                        Text(
                            state.heard, color = Lavender, fontSize = 13.sp,
                            textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (state.requiresHomeLogin) {
                    item(key = "home-login") {
                        AliceChip("Войти в Home", "Для управления домом", onClick = onHomeLogin)
                    }
                }
                if (state.searchQuery.isNotBlank()) {
                    item {
                        Text(
                            if (state.phase == AlicePhase.SEARCHING) "Ищу в интернете…"
                            else "${state.searchPage?.provider ?: "Поиск"} · результаты",
                            color = Lavender, fontSize = 11.sp, textAlign = TextAlign.Center
                        )
                    }
                    state.searchPage?.notice?.takeIf { it.isNotBlank() }?.let { notice ->
                        item { Text(notice, color = Lavender, fontSize = 11.sp, textAlign = TextAlign.Center) }
                    }
                    if (state.searchPage?.results?.isNotEmpty() == true) {
                        state.searchPage.results.forEach { result ->
                            item(key = "result:${result.url}") {
                                SearchCard(result, enabled) { onOpenResult(result, false) }
                            }
                            item(key = "actions:${result.url}") {
                                SearchResultActions(
                                    if (state.activeLinkUrl == result.url) state.linkStatus else "",
                                    enabled
                                ) { onOpenResult(result, true) }
                            }
                        }
                    } else if (state.phase == AlicePhase.SEARCHING) {
                        item { AliceOrb(state, Modifier.size(56.dp)) }
                    } else if (state.answer.isNotBlank()) {
                        item { AnswerCard(state.answer) }
                    }
                } else if (state.answer.isNotBlank()) {
                    item { AnswerCard(state.answer) }
                }
                items(state.choices, key = { "${it.kind}:${it.id}" }) { target ->
                    AliceChip(target.name, target.room.ifBlank { "Выбрать" }) { onChoice(target) }
                }
                items(state.watchChoices, key = { it.id }) { choice ->
                    AliceChip(choice.title, choice.subtitle) { onWatchChoice(choice) }
                }
                if (state.searchPage == null && state.linkStatus.isNotBlank()) {
                    item { Text(state.linkStatus, color = Lavender, fontSize = 11.sp, textAlign = TextAlign.Center) }
                }
                if (state.speechUnavailable) {
                    item {
                        Text(
                            "Ответ без звука: озвучка недоступна",
                            color = Lavender, fontSize = 11.sp, textAlign = TextAlign.Center
                        )
                    }
                }
                if (state.active && enabled) {
                    item { AliceChip("Остановить", "") { onCancel() } }
                }
            }
            Row(
                Modifier.align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF508060F))))
                    .padding(start = 15.dp, end = 15.dp, top = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoundAction(Icons.Rounded.Keyboard, "Написать запрос", 36.dp, Card, enabled, onInput)
                RoundAction(Icons.Rounded.Mic, "Говорить с Алисой", 44.dp, Violet, enabled, onMic)
            }
        }
        TimeText()
    }
}

private fun status(phase: AlicePhase) = when (phase) {
    AlicePhase.READY -> "Нажмите и говорите"
    AlicePhase.LISTENING -> "Слушаю…"
    AlicePhase.THINKING -> "Думаю…"
    AlicePhase.SEARCHING -> "Ищу в интернете…"
    AlicePhase.EXECUTING -> "Выполняю…"
    AlicePhase.SPEAKING -> "Алиса отвечает"
    AlicePhase.CHOOSE -> "Выберите вариант"
    AlicePhase.ERROR -> "Попробуем ещё раз"
    AlicePhase.ANSWER -> "Ответ Алисы"
}

@Composable
private fun SearchPill(enabled: Boolean, onInput: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 34.dp)
            .clip(RoundedCornerShape(24.dp)).background(Color(0xFF302043))
            .border(1.dp, Color(0xFF684499), RoundedCornerShape(24.dp))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Написать запрос", onClick = onInput)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Icon(Icons.Rounded.Search, null, Modifier.size(17.dp), tint = Lavender)
        Text("Спросите Алису", color = Color(0xFFE3D8F7), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SearchCard(result: SearchResult, enabled: Boolean, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(23.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF2B1A42), Card)))
            .border(1.dp, Color(0xFF3E2A56), RoundedCornerShape(23.dp))
            .clickable(enabled = enabled, role = Role.Button,
                onClickLabel = "Открыть на часах: ${result.title}", onClick = onOpen)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                Modifier.size(18.dp).clip(CircleShape).background(Violet.copy(alpha = .3f)),
                contentAlignment = Alignment.Center
            ) {
                Text(result.site.take(1).uppercase(), color = Lavender, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
            Text(result.site, color = Lavender, fontSize = 9.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.OpenInNew, null, Modifier.size(13.dp), tint = Lavender)
        }
        Text(
            result.title, color = Color.White, fontSize = 14.sp, lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        if (result.snippet.isNotBlank()) {
            Text(
                result.snippet, color = Color(0xFFB9ADC8), fontSize = 10.sp,
                lineHeight = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchResultActions(status: String, enabled: Boolean, onPhone: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (status.isNotBlank()) {
            Text(
                status, color = Lavender, fontSize = 11.sp, lineHeight = 14.sp,
                textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 34.dp).clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF382549))
                .clickable(enabled = enabled, role = Role.Button, onClick = onPhone)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Smartphone, null, Modifier.size(14.dp), tint = Lavender)
            Spacer(Modifier.width(6.dp))
            Text("На телефоне", color = Color.White, fontSize = 11.sp)
        }
    }
}

@Composable
private fun AnswerCard(text: String) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(23.dp)).background(Card).padding(14.dp)) {
        Text(text, color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun RoundAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    size: androidx.compose.ui.unit.Dp,
    background: Color,
    enabled: Boolean,
    action: () -> Unit
) {
    Box(
        Modifier.size(size).clip(CircleShape).background(background)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = description, onClick = action),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, description, Modifier.size(21.dp), tint = Color.White)
    }
}

@Composable
private fun AliceChip(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFF2B1C40))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 15.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        if (subtitle.isNotBlank()) {
            Text(subtitle, color = Lavender, fontSize = 11.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AliceOrb(state: AliceState, modifier: Modifier) {
    val motion = rememberInfiniteTransition(label = "alice")
    val pulse by motion.animateFloat(
        .88f, 1f,
        infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    val angle by motion.animateFloat(
        0f, 360f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "rotation"
    )
    val animatedLevel by animateFloatAsState(state.level, tween(100), label = "level")

    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension * .47f
            drawCircle(Brush.radialGradient(listOf(Violet.copy(alpha = .42f), Violet.copy(alpha = 0f))), radius)
            val scale = if (state.phase == AlicePhase.LISTENING) .74f + animatedLevel * .22f else .83f * pulse
            rotate(if (state.phase == AlicePhase.THINKING || state.phase == AlicePhase.EXECUTING) angle else -8f) {
                val cx = center.x
                val cy = center.y
                val r = radius * scale
                val shape = Path().apply {
                    moveTo(cx, cy - r)
                    cubicTo(cx + r * .7f, cy - r, cx + r * 1.12f, cy + r * .38f, cx + r * .58f, cy + r * .82f)
                    cubicTo(cx + r * .25f, cy + r * 1.1f, cx - r * .74f, cy + r * .99f, cx - r * .88f, cy + r * .37f)
                    cubicTo(cx - r * 1.02f, cy - r * .2f, cx - r * .48f, cy - r, cx, cy - r)
                    close()
                }
                drawPath(
                    shape,
                    Brush.linearGradient(
                        listOf(Color(0xFFB978FF), Color(0xFF7851F8), Color(0xFF4F64F8)),
                        Offset(cx - r, cy - r), Offset(cx + r, cy + r)
                    )
                )
                fun x(value: Float) = cx + (value - 10f) * r / 10f
                fun y(value: Float) = cy + (value - 10f) * r / 10f
                // Alice's official mark, rendered as a native vector path (20 × 20 viewport).
                val mark = Path().apply {
                    moveTo(x(10.0312f), y(14.7551f))
                    cubicTo(x(7.79506f), y(14.7462f), x(5.60181f), y(14.2593f), x(4.77786f), y(13.4481f))
                    cubicTo(x(2.73141f), y(11.4336f), x(7.70491f), y(3.71047f), x(10.0334f), y(3.6991f))
                    cubicTo(x(12.3562f), y(3.71047f), x(17.3271f), y(11.4307f), x(15.2832f), y(13.4481f))
                    cubicTo(x(14.4609f), y(14.2599f), x(12.2673f), y(14.7462f), x(10.0312f), y(14.7551f))
                    close()
                }
                drawPath(mark, Color.White)
            }
        }
    }
}
