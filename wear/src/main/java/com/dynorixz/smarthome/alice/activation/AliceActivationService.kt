package com.dynorixz.smarthome.alice.activation

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dynorixz.smarthome.R
import com.dynorixz.smarthome.alice.AliceAssistantService
import com.dynorixz.smarthome.alice.AliceActivationActivity
import com.dynorixz.smarthome.alice.gesture.RaiseToTalkDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Explicitly started optional hands-free mode. No boot receiver or background opt-in. */
class AliceActivationService : Service(), SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var preferences: AliceActivationPreferences
    private lateinit var sensors: SensorManager
    private val gesture = RaiseToTalkDetector()
    private var work: Job? = null
    private var activation: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var registeredGesture = false
    private var lastActivation = -8_000L

    override fun onCreate() {
        super.onCreate()
        preferences = AliceActivationPreferences(this)
        sensors = getSystemService(SensorManager::class.java)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Запуск Алисы", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Включённый вами режим голосовой активации и жестов" })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            preferences.update(false, false)
            stopSelf()
            return START_NOT_STICKY
        }
        val prefs = preferences.state.value
        if (!prefs.enabled || !hasAssistantRole(this) || !hasMicrophone(this)) {
            ActivationRuntime.update { it.copy(error = if (!hasAssistantRole(this)) "Сначала выберите Home системным помощником" else "Разрешите микрофон в настройках Home") }
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            foreground(prefs)
            ActivationRuntime.update { it.copy(running = true, error = null) }
            if (wakeLock == null) {
                // Software detection needs the CPU while the screen sleeps. Both modes are opt-in.
                wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Home:AliceActivation")
                    .apply { setReferenceCounted(false); acquire() }
            }
            if (work == null) work = scope.launch {
                try {
                    combine(preferences.state, ActivationRuntime.pause) { current, paused -> current to paused }
                        .collectLatest { (current, paused) ->
                            if (!current.enabled) { stopSelf(); return@collectLatest }
                            if (!hasAssistantRole(this@AliceActivationService)) {
                                ActivationRuntime.update { it.copy(error = "Home больше не выбран помощником") }
                                stopSelf(); return@collectLatest
                            }
                            foreground(current)
                            updateGesture(current.gestureEnabled && !paused)
                            ActivationRuntime.update { it.copy(listening = false) }
                            if (!current.wakeWordEnabled || paused) return@collectLatest
                            val keyword = LocalWakeWord(this@AliceActivationService)
                            try {
                                while (isActive) {
                                    if (keyword.listen()) activate()
                                    delay(250)
                                }
                            } finally {
                                withContext(NonCancellable + Dispatchers.IO) { keyword.close() }
                            }
                        }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    ActivationRuntime.update { it.copy(error = "Активация остановлена: проверьте микрофон и свободное место, затем включите снова") }
                    stopSelf()
                }
                catch (failure: LinkageError) {
                    ActivationRuntime.update { it.copy(error = "Голосовая модель несовместима с системой этих часов") }
                    stopSelf()
                }
            }
        } catch (failure: Exception) {
            ActivationRuntime.update { it.copy(error = "Система не разрешила запуск. Откройте настройки запуска Алисы и включите режим снова") }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun updateGesture(enabled: Boolean) {
        if (registeredGesture == enabled) return
        sensors.unregisterListener(this)
        registeredGesture = false
        gesture.reset()
        if (!enabled) return
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
        if (sensor == null || !sensors.registerListener(this, sensor, 50_000)) {
            ActivationRuntime.update { it.copy(error = "Датчик жеста недоступен. Используйте системный жест Samsung") }
            return
        }
        registeredGesture = true
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GRAVITY || ActivationRuntime.pause.value) return
        val ageNanos = SystemClock.elapsedRealtimeNanos() - event.timestamp
        if (event.timestamp <= 0 || ageNanos !in 0..300_000_000L) { gesture.reset(); return }
        if (gesture.onSample(event.timestamp / 1_000_000, event.values[0], event.values[1], event.values[2])) activate()
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun activate() {
        val now = SystemClock.elapsedRealtime()
        if (activation?.isActive == true || now - lastActivation < 8_000 || ActivationRuntime.pause.value) return
        // Respect the watch lock. Hands-free mode never dismisses secure keyguard.
        if (getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        lastActivation = now
        activation = scope.launch {
            ActivationRuntime.setActivationPending(true)
            try {
                if (!ActivationRuntime.awaitMicrophoneAvailable()) {
                    ActivationRuntime.update { it.copy(error = "Микрофон занят. Повторите после завершения записи") }
                    return@launch
                }
                if (!AliceAssistantService.activate()) {
                    ActivationRuntime.update { it.copy(error = "Помощник недоступен. Выберите Home системным помощником") }
                }
                // Prevent a second detection while the system brings the conversation to foreground.
                delay(2_500)
            } finally { ActivationRuntime.setActivationPending(false) }
        }
    }

    private fun foreground(prefs: ActivationPreferences) {
        val open = PendingIntent.getActivity(this, 90, Intent(this, AliceActivationActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 91, Intent(this, AliceActivationService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val content = when {
            prefs.wakeWordEnabled && prefs.gestureEnabled -> "Слово «Алиса» и жест включены"
            prefs.wakeWordEnabled -> "Ожидание слова «Алиса» · локально"
            else -> "Жест запуска включён"
        }
        val notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_alice_monochrome)
            .setContentTitle("Запуск Алисы").setContentText(content).setContentIntent(open).setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Выключить", stop).build()
        var types = if (prefs.wakeWordEnabled) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        if (Build.VERSION.SDK_INT >= 34 && prefs.gestureEnabled) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        ServiceCompat.startForeground(this, NOTIFICATION, notification, types)
    }

    override fun onDestroy() {
        scope.cancel()
        sensors.unregisterListener(this)
        registeredGesture = false
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        ActivationRuntime.update { it.copy(running = false, listening = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "alice_activation"
        private const val NOTIFICATION = 110
        private const val STOP = "com.dynorixz.smarthome.alice.STOP_ACTIVATION"
        fun hasAssistantRole(context: Context): Boolean = context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        private fun hasMicrophone(context: Context): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        fun start(context: Context) {
            if (!hasAssistantRole(context)) {
                ActivationRuntime.update { it.copy(error = "Сначала выберите Home системным помощником") }; return
            }
            if (!hasMicrophone(context)) {
                ActivationRuntime.update { it.copy(error = "Разрешите микрофон для запуска Алисы") }; return
            }
            runCatching { ContextCompat.startForegroundService(context, Intent(context, AliceActivationService::class.java)) }
                .onFailure { ActivationRuntime.update { it.copy(error = "Откройте настройки запуска Алисы и включите режим снова") } }
        }
        fun stop(context: Context) { context.stopService(Intent(context, AliceActivationService::class.java)) }
    }
}
