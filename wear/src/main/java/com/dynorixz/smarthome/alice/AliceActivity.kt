package com.dynorixz.smarthome.alice

import android.Manifest
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.net.wifi.WifiManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.remote.interactions.RemoteActivityHelper
import kotlinx.coroutines.launch
import com.dynorixz.smarthome.data.local.ThemePreference
import com.dynorixz.smarthome.ui.DynorixzTheme
import dagger.hilt.android.AndroidEntryPoint
import com.dynorixz.smarthome.alice.activation.ActivationRuntime

@AndroidEntryPoint
class AliceActivity : ComponentActivity() {
    private var wifiLock: WifiManager.WifiLock? = null
    private var permissionTicket: Long? = null
    private val model: AliceViewModel by viewModels()
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) microphone() else model.permissionDenied()
    }
    private val contactsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val ticket = permissionTicket
        permissionTicket = null
        if (ticket != null) window.decorView.post { model.contactsPermissionResult(ticket, granted) }
    }
    private val textInput = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.let(RemoteInput::getResultsFromIntent)?.getCharSequence(INPUT_KEY)?.toString()
                ?.takeIf { it.isNotBlank() }?.let { text -> window.decorView.post { model.submitText(text) } }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Assistant-session launch alone does not wake a sleeping display. Secure keyguard stays intact.
        setTurnScreenOn(shouldListen(intent))
        permissionTicket = savedInstanceState?.getLong(CONTACTS_TICKET, -1L)?.takeIf { it >= 0L }
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.active) {
                if (state.active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                holdWifi(state.active)
            }
            DynorixzTheme(false, ThemePreference.DARK) {
                AliceScreen(state, onMic = ::microphone, onCancel = model::cancel,
                    onChoice = model::choose, onWatchChoice = model::chooseWatch,
                    onInput = ::requestText, onOpenResult = model::openResult,
                    onHomeLogin = { startActivity(Intent(this, com.dynorixz.smarthome.MainActivity::class.java)) })
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                model.effects.collect { effect ->
                    if (!model.acceptsEffect(effect.ticket) || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@collect
                    when (effect) {
                        is AliceEffect.Permission -> {
                            if (effect.permission == Manifest.permission.READ_CONTACTS) {
                                permissionTicket = effect.ticket
                                contactsPermission.launch(effect.permission)
                            } else model.contactsPermissionResult(effect.ticket, false)
                        }
                        is AliceEffect.Launch -> {
                            val launched = runCatching { startActivity(effect.intent) }.isSuccess
                            model.launchFinished(effect.ticket, launched, effect.confirmation)
                        }
                        is AliceEffect.WebLink -> openWebLink(effect)
                    }
                }
            }
        }
        if (savedInstanceState == null && shouldListen(intent)) {
            window.decorView.post { microphone() }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        setTurnScreenOn(shouldListen(intent))
        if (shouldListen(intent)) microphone()
    }
    override fun onStop() {
        if (!isChangingConfigurations) model.onBackground(keepPermission = permissionTicket != null)
        if (!isChangingConfigurations) ActivationRuntime.setConversationActive(model, false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        holdWifi(false)
        super.onStop()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        permissionTicket?.let { outState.putLong(CONTACTS_TICKET, it) }
        super.onSaveInstanceState(outState)
    }
    override fun onStart() {
        super.onStart()
        ActivationRuntime.setConversationActive(model, true)
        model.onForeground()
    }
    @Suppress("DEPRECATION")
    private fun holdWifi(active: Boolean) {
        runCatching {
            if (!active) {
                wifiLock?.takeIf { it.isHeld }?.release(); wifiLock = null
            } else if (wifiLock == null) {
                val manager = applicationContext.getSystemService(WifiManager::class.java)
                if (manager.isWifiEnabled) wifiLock = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Home:Alice")
                    .apply { setReferenceCounted(false); acquire() }
            }
        }
    }
    private fun microphone() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            if (model.state.value.phase == AlicePhase.LISTENING) { model.microphone(); return }
            lifecycleScope.launch {
                if (ActivationRuntime.awaitMicrophoneAvailable() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) model.microphone()
                else android.widget.Toast.makeText(this@AliceActivity, "Микрофон занят. Повторите ещё раз.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    private fun requestText() {
        if (model.state.value.phase == AlicePhase.EXECUTING) return
        model.cancel()
        val input = RemoteInput.Builder(INPUT_KEY).setLabel("Поиск или команда").setAllowFreeFormInput(true).build()
        val request = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(request, listOf(input))
        RemoteInputIntentHelper.putTitleExtra(request, "Спросите Алису")
        runCatching { textInput.launch(request) }.onFailure {
            android.widget.Toast.makeText(this, "Клавиатура недоступна. Нажмите микрофон.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    private fun openWebLink(effect: AliceEffect.WebLink) {
        val uri = android.net.Uri.parse(effect.url)
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
            model.linkFinished(effect.ticket, false, effect.onPhone); return
        }
        val request = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        if (!effect.onPhone) {
            model.linkFinished(effect.ticket, runCatching { startActivity(request) }.isSuccess, false)
            return
        }
        try {
            val executor = ContextCompat.getMainExecutor(this)
            val future = RemoteActivityHelper(this, executor).startRemoteActivity(request)
            future.addListener({ model.linkFinished(effect.ticket, runCatching { future.get() }.isSuccess, true) }, executor)
        } catch (error: Exception) { model.linkFinished(effect.ticket, false, true) }
    }
    companion object {
        private fun shouldListen(intent: Intent) = intent.getBooleanExtra(AUTO_LISTEN, false) ||
            intent.action == Intent.ACTION_ASSIST || intent.action == Intent.ACTION_VOICE_COMMAND
        private const val AUTO_LISTEN = "alice_auto_listen"
        private const val INPUT_KEY = "alice_query"
        private const val CONTACTS_TICKET = "alice_contacts_ticket"
        fun open(context: Context, listen: Boolean = false) {
            context.startActivity(Intent(context, AliceActivity::class.java)
                .putExtra(AUTO_LISTEN, listen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        fun voiceIntent(context: Context) = Intent(context, AliceActivity::class.java)
            .putExtra(AUTO_LISTEN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
