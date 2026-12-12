package com.dynorixz.smarthome.alice

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.dynorixz.smarthome.alice.activation.ActivationRuntime
import java.util.UUID
import kotlinx.coroutines.*

/** One recorder/session/job until close completes, including stop during startup and cancellation. */
class AliceRecognitionService : RecognitionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val voice by lazy { AliceVoiceClient(UUID.randomUUID().toString().replace("-", "")) }
    private class Session(val callback: Callback, val recorder: AliceRecorder) {
        var job: Job? = null
        var stopRequested = false
        var cancelled = false
    }
    private var session: Session? = null

    override fun onStartListening(recognizerIntent: Intent, callback: Callback) {
        if (session != null) { callback.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY); return }
        if (recognizerIntent.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE)) {
            callback.error(SpeechRecognizer.ERROR_AUDIO); return
        }
        val current = Session(callback, AliceRecorder(this))
        session = current
        ActivationRuntime.setConversationActive(current, true)
        current.job = scope.launch {
            var recognized: String? = null
            var errorCode: Int? = null
            var network = false
            try {
                check(ActivationRuntime.awaitMicrophoneAvailable()) { "Microphone busy" }
                if (current.stopRequested) errorCode = SpeechRecognizer.ERROR_NO_MATCH
                else {
                    current.recorder.start()
                    callback.readyForSpeech(Bundle())
                    val started = SystemClock.elapsedRealtime()
                    var lastSpeech = started
                    var speech = false
                    while (isActive && !current.stopRequested) {
                        delay(100)
                        val amplitude = current.recorder.amplitude()
                        val now = SystemClock.elapsedRealtime()
                        runCatching { callback.rmsChanged(amplitude / 3276.7f) }
                        if (amplitude > 600) {
                            if (!speech) runCatching { callback.beginningOfSpeech() }
                            speech = true; lastSpeech = now
                        }
                        if ((speech && now - lastSpeech > 1300 && now - started > 1800) || now - started > 20_000) break
                        if (!speech && now - started > 8_000) { errorCode = SpeechRecognizer.ERROR_SPEECH_TIMEOUT; break }
                    }
                    currentCoroutineContext().ensureActive()
                    runCatching { callback.endOfSpeech() }
                    val audio = withContext(Dispatchers.IO) { current.recorder.finish() }
                    if (errorCode == null) {
                        if (audio.isEmpty()) errorCode = SpeechRecognizer.ERROR_NO_MATCH
                        else {
                            network = true
                            recognized = voice.recognize(audio).recognized
                            if (recognized.isNullOrBlank()) errorCode = SpeechRecognizer.ERROR_NO_MATCH
                        }
                    }
                }
            } catch (timeout: TimeoutCancellationException) { errorCode = SpeechRecognizer.ERROR_NETWORK_TIMEOUT }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                errorCode = when {
                    failure is SecurityException -> SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    network -> SpeechRecognizer.ERROR_NETWORK
                    else -> SpeechRecognizer.ERROR_AUDIO
                }
            } finally {
                // Do not expose the microphone or accept another session until native stop/release finishes.
                withContext(NonCancellable + Dispatchers.IO) { current.recorder.cancel() }
                ActivationRuntime.setConversationActive(current, false)
                if (session === current) session = null
            }
            if (isActive && !current.cancelled) runCatching {
                val code = errorCode
                if (code != null) callback.error(code)
                else callback.results(Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(recognized.orEmpty()))
                })
            }
        }
    }
    override fun onStopListening(callback: Callback) {
        session?.takeIf { it.callback === callback }?.stopRequested = true
    }
    override fun onCancel(callback: Callback) {
        session?.takeIf { it.callback === callback }?.let { it.cancelled = true; it.job?.cancel() }
    }
    override fun onDestroy() {
        session?.cancelled = true
        scope.cancel()
        super.onDestroy()
    }
}
