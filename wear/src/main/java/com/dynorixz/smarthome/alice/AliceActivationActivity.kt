package com.dynorixz.smarthome.alice

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.dynorixz.smarthome.alice.activation.ActivationRuntime
import com.dynorixz.smarthome.alice.activation.AliceActivationPreferences
import com.dynorixz.smarthome.alice.activation.AliceActivationService
import com.dynorixz.smarthome.data.local.ThemePreference
import com.dynorixz.smarthome.ui.DynorixzTheme

/** Starts background activation only after an explicit action while this screen is resumed. */
class AliceActivationActivity : ComponentActivity() {
    private val preferences by lazy { AliceActivationPreferences(applicationContext) }
    private var assistantSelected by mutableStateOf(false)
    private var microphoneGranted by mutableStateOf(false)
    private var notificationPermissionMissing by mutableStateOf(false)
    private var permissionsInFlight by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var startPending = false
    private var notificationRequested = false

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionsInFlight = false
        refreshPermissions()
        if (!microphoneGranted) {
            startPending = false
            message = "Для запуска нужен микрофон. Разрешите его в настройках Home."
        } else {
            startIfReady()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissions()
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) startIfReady()
        })
        setContent {
            val configured by preferences.state.collectAsStateWithLifecycle()
            val runtime by ActivationRuntime.state.collectAsStateWithLifecycle()
            val ui = ActivationUiState(
                gestureEnabled = configured.gestureEnabled,
                wakeWordEnabled = configured.wakeWordEnabled,
                running = runtime.running,
                listening = runtime.listening,
                paused = runtime.paused,
                error = runtime.error,
                assistantSelected = assistantSelected,
                microphoneGranted = microphoneGranted,
                notificationPermissionMissing = notificationPermissionMissing,
                permissionsPending = permissionsInFlight,
                message = message,
            )
            DynorixzTheme(false, ThemePreference.DARK) {
                AliceActivationScreen(ui,
                    onGesture = { setModes(it, configured.wakeWordEnabled) },
                    onWakeWord = { setModes(configured.gestureEnabled, it) },
                    onRole = ::chooseAssistant, onSamsungSettings = ::openSamsungSettings,
                    onStart = ::requestStart, onStop = ::stopActivation,
                    onPermissions = ::openPermissions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        startIfReady()
    }

    private fun refreshPermissions() {
        val roles = getSystemService(RoleManager::class.java)
        assistantSelected = roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true &&
            roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        microphoneGranted = granted(Manifest.permission.RECORD_AUDIO)
        notificationPermissionMissing = Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun setModes(gesture: Boolean, wakeWord: Boolean) {
        preferences.update(gesture, wakeWord)
        message = ""
        if (gesture || wakeWord) requestStart() else stopActivation()
    }

    private fun requestStart() {
        val configured = preferences.state.value
        if (!configured.gestureEnabled && !configured.wakeWordEnabled) return
        if (permissionsInFlight) return
        startPending = true
        message = ""
        refreshPermissions()
        val required = mutableListOf<String>()
        if (!microphoneGranted) required += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && notificationPermissionMissing && !notificationRequested) {
            required += Manifest.permission.POST_NOTIFICATIONS
            notificationRequested = true
        }
        if (required.isNotEmpty()) {
            permissionsInFlight = true
            permissionRequest.launch(required.toTypedArray())
        } else {
            startIfReady()
        }
    }

    private fun startIfReady() {
        if (!startPending || permissionsInFlight || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val configured = preferences.state.value
        if (!configured.gestureEnabled && !configured.wakeWordEnabled) { startPending = false; return }
        if (!granted(Manifest.permission.RECORD_AUDIO)) return
        startPending = false
        runCatching { AliceActivationService.start(this) }
            .onFailure { message = "Не удалось включить запуск. Проверьте разрешения и выбранного помощника." }
    }

    private fun stopActivation() {
        startPending = false
        runCatching { AliceActivationService.stop(this) }
            .onFailure { message = "Не удалось остановить запуск. Остановите службу через её системное уведомление." }
    }

    private fun chooseAssistant() {
        val roles = getSystemService(RoleManager::class.java)
        val intent = if (roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true)
            roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) else Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
        runCatching { startActivity(intent) }.onFailure { openSamsungSettings() }
    }

    private fun openSamsungSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            .onFailure { message = "Откройте настройки часов вручную: «Кнопки и жесты»." }
    }

    private fun openPermissions() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            .onFailure { message = "Откройте разрешения Home в системных настройках часов." }
    }

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, AliceActivationActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }
}

internal data class ActivationUiState(
    val gestureEnabled: Boolean = false,
    val wakeWordEnabled: Boolean = false,
    val running: Boolean = false,
    val listening: Boolean = false,
    val paused: Boolean = false,
    val error: String? = null,
    val assistantSelected: Boolean = false,
    val microphoneGranted: Boolean = false,
    val notificationPermissionMissing: Boolean = false,
    val permissionsPending: Boolean = false,
    val message: String = "",
) {
    val anyModeEnabled get() = gestureEnabled || wakeWordEnabled
}

@Composable
internal fun AliceActivationScreen(
    state: ActivationUiState,
    onGesture: (Boolean) -> Unit,
    onWakeWord: (Boolean) -> Unit,
    onRole: () -> Unit,
    onSamsungSettings: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPermissions: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF25133B), Color(0xFF09070E))))) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = 24.dp),
            state = rememberScalingLazyListState(initialCenterItemIndex = 0),
            autoCentering = null,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 36.dp),
        ) {
            item { Text("Запуск Алисы", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center) }
            item { ActivationCaption("СИСТЕМНЫЙ ЗАПУСК") }
            item { ActivationChip("Системный жест", "Samsung · рекомендуется", onClick = onSamsungSettings) }
            item { ActivationText("В настройках Samsung: «Кнопки и жесты» → Raise to talk («Поднести для разговора»). Выберите Home, если он есть в списке. Системный жест экономичнее.") }
            item { ActivationChip("Помощник часов", if (state.assistantSelected) "Home выбран" else "Выбрать Home", onClick = onRole) }
            item { ActivationText("Для надёжного открытия из фона Home должен быть выбран системным помощником. Доступность жеста Samsung зависит от модели и прошивки.") }
            item { ActivationCaption("ДОПОЛНИТЕЛЬНЫЙ ЗАПУСК") }
            item { ActivationToggle("Поднять запястье · Бета", "Собственный жест Home", state.gestureEnabled, onGesture) }
            item { ActivationText("Поднесите часы ко рту и удержите на секунду. Точность беты зависит от положения руки. Режим увеличивает расход батареи.") }
            item { ActivationToggle("По слову «Алиса»", "Локальное распознавание", state.wakeWordEnabled, onWakeWord) }
            item { ActivationText("При включении слова микрофон используется постоянно. Распознавание выполняется на часах; расход батареи выше.") }
            item { ActivationStatus(state) }
            if (state.anyModeEnabled && !state.error.isNullOrBlank()) item { ActivationText(state.error, error = true) }
            if (state.message.isNotBlank()) item { ActivationText(state.message, error = true) }
            if (state.anyModeEnabled && !state.running) {
                item { ActivationChip(if (state.permissionsPending) "Ожидаю разрешение…" else "Включить запуск",
                    "Для выбранных способов", enabled = !state.permissionsPending, onClick = onStart) }
            }
            if (state.running) item { ActivationChip("Остановить запуск", "Служба и микрофон", onClick = onStop) }
            item { ActivationChip("Разрешения Home",
                (if (state.microphoneGranted) "Микрофон: разрешён" else "Микрофон: не разрешён") +
                    if (state.notificationPermissionMissing) " · уведомления: нет" else "", onClick = onPermissions) }
            if (state.notificationPermissionMissing) item { ActivationText("Разрешите уведомления, чтобы видеть состояние службы и кнопку её остановки.") }
            item { ActivationText("После перезагрузки включите дополнительный запуск снова на этом экране. Самостоятельно после перезагрузки служба не запускается.") }
        }
        TimeText()
    }
}

@Composable
private fun ActivationStatus(state: ActivationUiState) {
    val title = when {
        !state.anyModeEnabled && !state.running -> "Запуск выключен"
        !state.running -> "Запуск не активен"
        state.paused -> "Запуск на паузе"
        state.listening && state.wakeWordEnabled -> "Слушаю слово «Алиса»"
        state.wakeWordEnabled -> "Подготовка распознавания…"
        else -> "Жест включён"
    }
    val subtitle = when {
        state.paused && state.running -> "Открыт экран Алисы"
        state.listening && state.wakeWordEnabled -> "Микрофон работает локально"
        state.running -> "Служба работает"
        state.anyModeEnabled -> "Нажмите «Включить запуск»"
        else -> "Системный жест настраивается отдельно"
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFF302042)).padding(13.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Text(subtitle, color = Color(0xFFCDBAE5), fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ActivationCaption(text: String) {
    Text(text, color = Color(0xFFAA96C2), fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp), textAlign = TextAlign.Center)
}

@Composable
private fun ActivationText(text: String, error: Boolean = false) {
    Text(text, color = if (error) Color(0xFFFFCE9C) else Color(0xFFB5A6C6), fontSize = 11.sp,
        lineHeight = 15.sp, textAlign = TextAlign.Center)
}

@Composable
private fun ActivationChip(title: String, subtitle: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFF2C1D3C))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Text(subtitle, color = Color(0xFFC5B1DC), fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ActivationToggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
        .background(if (checked) Color(0xFF3B2552) else Color(0xFF23192F))
        .toggleable(checked, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = 13.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = Color(0xFFBEAACF), fontSize = 11.sp)
        }
        Box(Modifier.size(25.dp).clip(CircleShape).background(if (checked) Color(0xFFAB85FF) else Color(0xFF483354)),
            contentAlignment = Alignment.Center) {
            if (checked) Icon(Icons.Rounded.Check, null, Modifier.size(17.dp), tint = Color(0xFF291238))
        }
    }
}
