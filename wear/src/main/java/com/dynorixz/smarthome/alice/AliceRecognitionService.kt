package com.dynorixz.smarthome.alice

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.UUID
import kotlinx.coroutines.*

/** Real recognition provider required by Android's assistant role metadata. */
class AliceRecognitionService : RecognitionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder by lazy { AliceRecorder(this) }
    private val voice by lazy { AliceVoiceClient(UUID.randomUUID().toString().replace("-", "")) }
    private var listener: Callback? = null
    private var work: Job? = null

    override fun onStartListening(recognizerIntent: Intent, callback: Callback) {
        if (listener != null) { callback.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY); return }
        // A supplied audio source must not silently turn into a microphone recording.
        if (recognizerIntent.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE)) {
            callback.error(SpeechRecognizer.ERROR_AUDIO); return
        }
        listener = callback
        try {
            recorder.start()
            callback.readyForSpeech(Bundle())
        } catch (error: Exception) {
            listener = null
            callback.error(if (error is SecurityException) SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS else SpeechRecognizer.ERROR_AUDIO)
            return
        }
        work = scope.launch {
            val started = SystemClock.elapsedRealtime()
            var lastSpeech = started
            var speech = false
            while (isActive && listener === callback) {
                delay(100)
                val amplitude = recorder.amplitude()
                val now = SystemClock.elapsedRealtime()
                runCatching { callback.rmsChanged(amplitude / 3276.7f) }
                if (amplitude > 600) {
                    if (!speech) runCatching { callback.beginningOfSpeech() }
                    speech = true; lastSpeech = now
                }
                if ((speech && now - lastSpeech > 1300 && now - started > 1800) || now - started > 20_000) {
                    finish(callback); return@launch
                }
                if (!speech && now - started > 8000) {
                    recorder.cancel(); listener = null
                    runCatching { callback.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }; return@launch
                }
            }
        }
    }

    private fun finish(callback: Callback) {
        work?.cancel()
        work = scope.launch {
            try {
                callback.endOfSpeech()
                val audio = withContext(Dispatchers.IO) { recorder.finish() }
                val recognized = voice.recognize(audio).recognized
                if (listener !== callback) return@launch
                listener = null
                if (recognized.isBlank()) callback.error(SpeechRecognizer.ERROR_NO_MATCH)
                else callback.results(Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(recognized))
                })
            } catch (timeout: TimeoutCancellationException) {
                if (listener === callback) { listener = null; runCatching { callback.error(SpeechRecognizer.ERROR_NETWORK_TIMEOUT) } }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (listener === callback) { listener = null; runCatching { callback.error(SpeechRecognizer.ERROR_NETWORK) } }
            }
        }
    }
    override fun onStopListening(callback: Callback) { if (listener === callback) finish(callback) }
    override fun onCancel(callback: Callback) {
        if (listener === callback) { listener = null; work?.cancel(); recorder.cancel() }
    }
    override fun onDestroy() { listener = null; scope.cancel(); recorder.cancel(); super.onDestroy() }
}
