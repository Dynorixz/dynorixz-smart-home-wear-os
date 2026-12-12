package com.dynorixz.smarthome.alice

import android.content.Context
import android.media.*
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.io.File
import com.dynorixz.smarthome.alice.activation.ActivationRuntime

internal class AliceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var ownsMicrophone = false

    @Synchronized
    @Suppress("DEPRECATION")
    fun start(notifyReady: Boolean = false) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Microphone permission is required")
        }
        cancel()
        check(ActivationRuntime.microphoneMutex.tryLock(this)) { "Microphone is busy" }
        ownsMicrophone = true
        try {
            val target = File.createTempFile("alice-mic-", ".ogg", context.cacheDir)
            file = target
            val next = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            recorder = next
            next.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            next.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            next.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            next.setAudioChannels(1)
            next.setAudioSamplingRate(48000)
            next.setAudioEncodingBitRate(24000)
            next.setMaxDuration(25_000)
            next.setOutputFile(target.absolutePath)
            next.prepare()
            next.start()
            if (notifyReady) runCatching {
                context.getSystemService(android.os.Vibrator::class.java)?.vibrate(
                    android.os.VibrationEffect.createOneShot(50, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (error: Exception) { cancel(); throw error }
    }

    @Synchronized
    fun amplitude(): Int = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)

    @Synchronized
    fun finish(): ByteArray {
        val current = recorder ?: return byteArrayOf()
        val target = file
        recorder = null; file = null
        return try {
            current.stop()
            target?.takeIf { it.length() in 1..512_000 }?.readBytes() ?: byteArrayOf()
        } finally {
            try { current.release() } finally { target?.delete(); releaseMicrophone() }
        }
    }

    @Synchronized
    fun cancel() {
        val current = recorder; recorder = null
        runCatching { current?.stop() }; runCatching { current?.release() }
        file?.delete(); file = null
        releaseMicrophone()
    }
    private fun releaseMicrophone() {
        if (ownsMicrophone) {
            ownsMicrophone = false
            ActivationRuntime.microphoneMutex.unlock(this)
        }
    }
}

internal class AliceSpeaker(private val context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var player: MediaPlayer? = null
    private var file: File? = null
    private var focus: AudioFocusRequest? = null

    fun play(audio: ByteArray, done: () -> Unit, failed: () -> Unit) {
        stop()
        if (audio.isEmpty()) { done(); return }
        val target = File.createTempFile("alice-reply-", ".ogg", context.cacheDir)
        target.writeBytes(audio)
        file = target
        val next = MediaPlayer()
        player = next
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS && player === next) { stop(); done() }
            }.build().also { manager.requestAudioFocus(it) }
        try {
            next.setAudioAttributes(attributes)
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }?.let { next.setPreferredDevice(it) }
            next.setDataSource(target.absolutePath)
            next.setOnPreparedListener { if (player === next) it.start() }
            next.setOnCompletionListener { if (player === next) { stop(); done() } }
            next.setOnErrorListener { _, _, _ -> if (player === next) { stop(); failed() }; true }
            next.prepareAsync()
        } catch (error: Exception) { stop(); failed() }
    }

    fun stop() {
        val current = player; player = null
        runCatching { current?.release() }
        file?.delete(); file = null
        focus?.let { manager.abandonAudioFocusRequest(it) }; focus = null
    }
}
