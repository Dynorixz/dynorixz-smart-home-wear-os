package com.dynorixz.smarthome.alice.activation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

/** No network, transcripts on disk, or reuse of the user's Home OAuth token. */
internal class LocalWakeWord(private val context: Context) {
    private var model: Model? = null
    private val gate = WakeWordGate()

    suspend fun listen(): Boolean = withContext(Dispatchers.IO) {
        val loaded = model ?: Model(prepareModel().absolutePath).also { model = it }
        ActivationRuntime.microphoneMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (ActivationRuntime.pause.value) return@withLock false
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Микрофон не разрешён")
            }
            val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0) { "Микрофон не поддерживает запись 16 кГц" }
            val audio = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minimum * 2, 8_000)).build()
            try {
                check(audio.state == AudioRecord.STATE_INITIALIZED) { "Микрофон недоступен" }
                Recognizer(loaded, 16_000f, GRAMMAR).use { recognizer ->
                    recognizer.setWords(true)
                    recognizer.setEndpointerMode(Recognizer.EndpointerMode.SHORT)
                    audio.startRecording()
                    check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Микрофон занят другим приложением" }
                    ActivationRuntime.update { it.copy(listening = true, error = null) }
                    val buffer = ShortArray(1_600)
                    while (currentCoroutineContext().isActive && !ActivationRuntime.pause.value) {
                        val count = audio.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                        check(count >= 0) { "Запись микрофона прервана" }
                        if (count > 0 && recognizer.acceptWaveForm(buffer, count)) {
                            val result = JSONObject(recognizer.result)
                            val array = result.optJSONArray("result")
                            val confidences = if (array == null) emptyList() else List(array.length()) {
                                array.getJSONObject(it).optDouble("conf", Double.NaN)
                            }
                            if (gate.accept(result.optString("text"), confidences, SystemClock.elapsedRealtime())) return@withLock true
                        }
                        delay(20)
                    }
                }
                false
            } finally {
                runCatching { audio.stop() }
                audio.release()
                ActivationRuntime.update { it.copy(listening = false) }
            }
        }
    }

    fun close() { model?.close(); model = null }

    private suspend fun prepareModel(): File {
        val root = File(context.noBackupFilesDir, "alice-hotword")
        val target = File(root, "vosk-model-small-ru-0.22")
        val marker = File(root, "model-ready.sha256")
        if (marker.exists() && marker.readText() == MODEL_SHA256 && File(target, "am/final.mdl").isFile) return target
        root.mkdirs()
        // A signed asset is extracted only into this app's private, excluded-from-backup directory.
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open(ASSET).use { input ->
            val chunk = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(chunk)
                if (count < 0) break
                digest.update(chunk, 0, count)
            }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == MODEL_SHA256) { "Повреждена голосовая модель" }
        var bytes = 0L
        ZipInputStream(context.assets.open(ASSET)).use { zip ->
            val chunk = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                val file = File(root, entry.name)
                check(file.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "Некорректный путь модели" }
                if (entry.isDirectory) file.mkdirs() else {
                    file.parentFile?.mkdirs()
                    file.outputStream().use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = zip.read(chunk)
                            if (count < 0) break
                            bytes += count
                            check(bytes <= 180_000_000) { "Некорректный размер модели" }
                            output.write(chunk, 0, count)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        check(File(target, "am/final.mdl").isFile && File(target, "graph/Gr.fst").isFile) { "Модель не распакована" }
        marker.writeText(MODEL_SHA256)
        return target
    }
    companion object {
        // Acoustic neighbour is deliberately a non-wake competitor, preventing forced "лиса" → "алиса".
        internal const val GRAMMAR = "[\"алиса\",\"эй алиса\",\"слушай алиса\",\"лиса\",\"лариса\",\"василиса\",\"олеся\",\"[unk]\"]"
        private const val ASSET = "hotword/vosk-model-small-ru-0.22.zip"
        // Filled from the publisher's exact downloaded ZIP before a release is built.
        private const val MODEL_SHA256 = "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4"
    }
}
