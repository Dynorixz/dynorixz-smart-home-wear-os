package com.dynorixz.smarthome.alice

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.dynorixz.smarthome.data.local.ThemePreference
import com.dynorixz.smarthome.data.local.SecureTokenStore
import com.dynorixz.smarthome.data.local.TokenState
import com.dynorixz.smarthome.ui.DynorixzTheme
import com.dynorixz.smarthome.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Assistant configuration lives in Home; the separate Alice launcher opens only the conversation. */
@AndroidEntryPoint
class AliceSettingsActivity : ComponentActivity() {
    @Inject lateinit var tokenStore: SecureTokenStore
    private val visibility by lazy { LauncherVisibility(this) }
    private val speaker by lazy { AliceSpeaker(this) }
    private var icons by mutableStateOf(LauncherIcons(home = true, alice = true))
    private var assistant by mutableStateOf(false)
    private var microphone by mutableStateOf(false)
    private var contacts by mutableStateOf(false)
    private var voiceBusy by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var voiceWork: Job? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refresh()
        setContent {
            val tokenState by tokenStore.tokenState.collectAsStateWithLifecycle()
            val connection = when (tokenState) {
                TokenState.Loading -> HomeConnectionStatus.LOADING
                TokenState.SignedOut -> HomeConnectionStatus.SIGNED_OUT
                is TokenState.Authenticated -> HomeConnectionStatus.CONNECTED
            }
            DynorixzTheme(false, ThemePreference.DARK) {
                AliceSettingsScreen(icons, assistant, microphone, contacts, voiceBusy, message,
                    onIcon = ::setIcon, onRole = ::chooseAssistant, onVoice = ::checkVoice,
                    onPermissions = ::openPermissions, onRestore = ::restoreIcons,
                    onOpen = { AliceActivity.open(this) }, homeConnection = connection,
                    onHome = ::openHome)
            }
        }
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        runCatching { icons = visibility.current() }.onFailure { message = "Не удалось прочитать состояние значков." }
        assistant = getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        microphone = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        contacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }

    private fun setIcon(icon: LauncherIcon, visible: Boolean) {
        runCatching { icons = visibility.setVisible(icon, visible) }
            .onSuccess { message = if (visible) "Значок появится в списке приложений." else "Значок скрыт. Само приложение продолжает работать." }
            .onFailure { message = "Не удалось изменить значок. Попробуйте ещё раз."; refresh() }
    }

    private fun restoreIcons() {
        runCatching { icons = visibility.restore() }
            .onSuccess { message = "Оба значка включены." }
            .onFailure { message = "Не удалось вернуть значки. Попробуйте ещё раз."; refresh() }
    }

    private fun chooseAssistant() {
        val roles = getSystemService(RoleManager::class.java)
        val request = if (roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true)
            roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) else Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
        runCatching { startActivity(request) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                .onFailure { message = "Откройте системные настройки и выберите Home помощником." }
        }
    }

    private fun openPermissions() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            .onFailure { message = "Откройте разрешения Home в настройках часов." }
    }

    private fun openHome() {
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun checkVoice() {
        if (voiceBusy) { voiceWork?.cancel(); speaker.stop(); updateVoiceBusy(false); return }
        updateVoiceBusy(true)
        message = "Загружаю голос Алисы…"
        voiceWork = lifecycleScope.launch {
            try {
                val preferences = getSharedPreferences("alice_voice", Context.MODE_PRIVATE)
                val id = preferences.getString("anonymous_id", null) ?: UUID.randomUUID().toString().replace("-", "").also {
                    preferences.edit().putString("anonymous_id", it).apply()
                }
                val reply = AliceVoiceClient(id).speak("Привет! Я Алиса. Теперь я могу помочь с домом, поиском и приложениями на часах.")
                require(reply.audio.isNotEmpty()) { "No speech audio" }
                message = "Алиса отвечает вслух."
                speaker.play(reply.audio,
                    done = { updateVoiceBusy(false); message = "Проверка голоса завершена." },
                    failed = { updateVoiceBusy(false); message = "Не удалось воспроизвести голос. Проверьте громкость часов." })
            } catch (timeout: TimeoutCancellationException) {
                updateVoiceBusy(false); message = "Алиса не успела ответить. Попробуйте ещё раз."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { updateVoiceBusy(false); message = "Голос недоступен. Проверьте подключение к интернету." }
        }
    }

    private fun updateVoiceBusy(value: Boolean) {
        voiceBusy = value
        if (value) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        holdWifi(value)
    }

    @Suppress("DEPRECATION")
    private fun holdWifi(active: Boolean) {
        runCatching {
            if (!active) {
                wifiLock?.takeIf { it.isHeld }?.release(); wifiLock = null
            } else if (wifiLock == null) {
                val manager = applicationContext.getSystemService(WifiManager::class.java)
                if (manager.isWifiEnabled) wifiLock = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Home:AliceSettings")
                    .apply { setReferenceCounted(false); acquire() }
            }
        }
    }

    override fun onStop() {
        voiceWork?.cancel(); speaker.stop(); updateVoiceBusy(false)
        super.onStop()
    }

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, AliceSettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }
}

internal enum class HomeConnectionStatus { LOADING, CONNECTED, SIGNED_OUT }

@Composable
internal fun AliceSettingsScreen(
    icons: LauncherIcons,
    assistant: Boolean,
    microphone: Boolean,
    contacts: Boolean,
    voiceBusy: Boolean,
    message: String,
    onIcon: (LauncherIcon, Boolean) -> Unit,
    onRole: () -> Unit,
    onVoice: () -> Unit,
    onPermissions: () -> Unit,
    onRestore: () -> Unit,
    onOpen: () -> Unit,
    homeConnection: HomeConnectionStatus = HomeConnectionStatus.LOADING,
    onHome: () -> Unit = {},
) {
    val violet = Color(0xFF9B72FF)
    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF25133B), Color(0xFF09070E))))) {
        ScalingLazyColumn(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 36.dp, bottom = 36.dp)) {
            item {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Rounded.Settings, null, tint = violet, modifier = Modifier.size(25.dp))
                    Text("Алиса и значки", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center)
                    Text("Настройки Home", color = Color(0xFFADA0C1), fontSize = 12.sp)
                }
            }
            item { SettingsCaption("ПОДКЛЮЧЕНИЕ HOME") }
            item { HomeAccountCard(homeConnection, onHome) }
            item {
                Text("Управление домом использует вход Home. Отдельный вход в личный профиль Алисы пока недоступен.",
                    color = Color(0xFFAA9EBB), fontSize = 11.sp, lineHeight = 15.sp, textAlign = TextAlign.Center)
            }
            item { SettingsCaption("ЗНАЧКИ ПРИЛОЖЕНИЙ") }
            item { LauncherToggle("Умный дом", "Главный экран Home", icons.home) { onIcon(LauncherIcon.HOME, it) } }
            item { LauncherToggle("Алиса", "Голос и поиск", icons.alice) { onIcon(LauncherIcon.ALICE, it) } }
            item {
                Text(if (!icons.home && !icons.alice)
                    "Оба значка скрыты. Открывайте Home с плитки, циферблата или командой Алисе «Открой Home». Вернуть значки можно здесь."
                    else "Скрытие убирает только значок из списка приложений. Помощник, плитки и действия циферблата продолжают работать.",
                    color = Color(0xFFAA9EBB), fontSize = 11.sp, lineHeight = 15.sp, textAlign = TextAlign.Center)
            }
            if (!icons.home || !icons.alice) item { SettingsChip("Вернуть оба значка", "Показать Home и Алису", onClick = onRestore) }
            item { SettingsCaption("ГОЛОСОВОЙ ПОМОЩНИК") }
            item { SettingsChip("Кнопка часов", if (assistant) "Home выбран помощником" else "Выбрать Home вместо Gemini", onClick = onRole) }
            item { SettingsChip(if (voiceBusy) "Остановить проверку" else "Проверить голос", if (voiceBusy) "Алиса отвечает" else "Послушать Алису на часах", onClick = onVoice) }
            item { SettingsChip("Разрешения", "Микрофон: ${if (microphone) "есть" else "нет"} · контакты: ${if (contacts) "есть" else "нет"}", onClick = onPermissions) }
            item { SettingsCaption("КАК ПОПРОСИТЬ") }
            item { Text("«Найди в интернете…»\n«Открой калькулятор»\n«Позвони маме»\n«Таймер на 5 минут»\n«Включи люстру»", color = Color(0xFFD8CAE9),
                fontSize = 12.sp, lineHeight = 18.sp, textAlign = TextAlign.Center) }
            if (message.isNotBlank()) item { Text(message, color = violet, fontSize = 12.sp, textAlign = TextAlign.Center) }
            item { SettingsChip("Открыть Алису", "Голосовой поиск", onClick = onOpen) }
        }
        TimeText()
    }
}

@Composable
internal fun HomeAccountCard(connection: HomeConnectionStatus, onHome: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFF271B39))
        .padding(13.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(when (connection) {
            HomeConnectionStatus.LOADING -> "Проверка входа Home…"
            HomeConnectionStatus.CONNECTED -> "Home подключён"
            HomeConnectionStatus.SIGNED_OUT -> "Вход в Home не выполнен"
        }, color = Color.White, fontSize = 14.sp, lineHeight = 17.sp,
            fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Text("Для приборов и сценариев", color = Color(0xFFBEAFD3), fontSize = 11.sp, textAlign = TextAlign.Center)
        if (connection != HomeConnectionStatus.LOADING) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF513373))
                .clickable(role = Role.Button, onClick = onHome).padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center) {
                Text(if (connection == HomeConnectionStatus.CONNECTED) "Открыть Home" else "Войти в Home",
                    color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun SettingsCaption(text: String) {
    Text(text, color = Color(0xFF9D8DB1), fontSize = 10.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 9.dp), textAlign = TextAlign.Center)
}

@Composable
private fun SettingsChip(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFF271B39))
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 15.dp, vertical = 13.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Text(subtitle, color = Color(0xFFBEAFD3), fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun LauncherToggle(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
        .background(if (checked) Color(0xFF382250) else Color(0xFF20192A))
        .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
        .padding(horizontal = 15.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(if (checked) subtitle else "Значок скрыт", color = Color(0xFFBDADCF), fontSize = 11.sp)
        }
        Box(Modifier.size(28.dp).clip(CircleShape).background(if (checked) Color(0xFFAC88FF) else Color(0xFF41324F)),
            contentAlignment = Alignment.Center) {
            if (checked) Icon(Icons.Rounded.Check, null, tint = Color(0xFF211037), modifier = Modifier.size(18.dp))
        }
    }
}
