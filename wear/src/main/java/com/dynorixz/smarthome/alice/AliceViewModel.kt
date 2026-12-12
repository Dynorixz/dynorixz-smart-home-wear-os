package com.dynorixz.smarthome.alice

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dynorixz.smarthome.data.local.SecureTokenStore
import com.dynorixz.smarthome.data.local.TokenState
import com.dynorixz.smarthome.domain.*
import com.dynorixz.smarthome.alice.search.*
import com.dynorixz.smarthome.alice.watch.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive

internal enum class AlicePhase { READY, LISTENING, THINKING, SEARCHING, EXECUTING, SPEAKING, ANSWER, CHOOSE, ERROR }
internal data class AliceState(
    val phase: AlicePhase = AlicePhase.READY,
    val heard: String = "",
    val answer: String = "",
    val level: Float = 0f,
    val choices: List<VoiceTarget> = emptyList(),
    val speechUnavailable: Boolean = false,
    val watchChoices: List<WatchChoice> = emptyList(),
    val searchPage: SearchPage? = null,
    val searchQuery: String = "",
    val linkStatus: String = "",
    val activeLinkUrl: String = "",
    val requiresHomeLogin: Boolean = false,
) {
    val active get() = phase in setOf(AlicePhase.LISTENING, AlicePhase.THINKING, AlicePhase.SEARCHING, AlicePhase.EXECUTING, AlicePhase.SPEAKING)
}

@HiltViewModel
internal class AliceViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val repository: SmartHomeRepository,
    private val tokens: SecureTokenStore,
) : ViewModel() {
    private val mutableState = MutableStateFlow(AliceState())
    val state = mutableState.asStateFlow()
    private val recorder = AliceRecorder(context)
    private val speaker = AliceSpeaker(context)
    private val preferences = context.getSharedPreferences("alice_voice", Context.MODE_PRIVATE)
    private val deviceId = preferences.getString("anonymous_id", null) ?: UUID.randomUUID().toString().replace("-", "").also {
        preferences.edit().putString("anonymous_id", it).apply()
    }
    private val voice = AliceVoiceClient(deviceId)
    private val watch = WatchCommandExecutor(context)
    private val search = SearchRepository()
    private val effectChannel = Channel<AliceEffect>(Channel.BUFFERED)
    val effects = effectChannel.receiveAsFlow()
    private var ticketCounter = 0L
    private var expectedTicket: Long? = null
    private var permissionCommand: WatchCommand? = null
    private var work: Job? = null
    private var pending: VoiceOperation? = null
    private var foreground = true
    private val homeLoginNotice = HomeLoginNoticeReconciler(
        currentState = { mutableState.value },
        onRecovered = { recovered ->
            // The reconciler only reaches this callback for the stale login notice.
            // It never repeats the command that originally needed authentication.
            work?.cancel(); work = null
            speaker.stop(); pending = null
            mutableState.value = recovered
        },
    )

    init {
        viewModelScope.launch { homeLoginNotice.observe(tokens.tokenState) }
    }

    fun microphone() {
        when (state.value.phase) {
            AlicePhase.EXECUTING -> return
            AlicePhase.LISTENING -> finishListening()
            AlicePhase.THINKING, AlicePhase.SEARCHING -> cancel()
            else -> startListening()
        }
    }

    private fun startListening() {
        cancel()
        pending = null
        mutableState.value = AliceState(phase = AlicePhase.LISTENING)
        try { recorder.start(notifyReady = true) } catch (error: Exception) {
            mutableState.value = AliceState(phase = AlicePhase.ERROR, answer = "Не удалось включить микрофон. Проверьте разрешение Home.")
            return
        }
        work = viewModelScope.launch {
            val start = SystemClock.elapsedRealtime()
            var lastVoice = start
            var speech = false
            while (isActive) {
                delay(100)
                val amplitude = recorder.amplitude()
                val now = SystemClock.elapsedRealtime()
                // Ignore the brief readiness vibration when detecting the start of speech.
                if (amplitude > 600 && now - start >= 200) { speech = true; lastVoice = now }
                mutableState.update { it.copy(level = kotlin.math.sqrt(amplitude / 32767f).coerceIn(0f, 1f)) }
                if ((speech && now - lastVoice > 1300 && now - start > 1800) || now - start > 20_000) {
                    finishListening(); return@launch
                }
                if (!speech && now - start > 8000) {
                    recorder.cancel()
                    mutableState.value = AliceState(phase = AlicePhase.ERROR, answer = "Не услышала речь. Нажмите и попробуйте ещё раз.")
                    return@launch
                }
            }
        }
    }

    private fun finishListening() {
        work?.cancel()
        mutableState.update { it.copy(phase = AlicePhase.THINKING, level = 0f) }
        work = viewModelScope.launch {
            try {
                val audio = withContext(Dispatchers.IO) { recorder.finish() }
                if (audio.isEmpty()) throw IllegalArgumentException("Не услышала речь. Попробуйте ещё раз.")
                val reply = voice.recognize(audio)
                mutableState.update { it.copy(heard = reply.recognized) }
                if (reply.recognized.isBlank()) throw IllegalArgumentException("Не удалось разобрать слова. Попробуйте ещё раз.")
                dispatch(reply.recognized, reply)
            } catch (timeout: TimeoutCancellationException) { showError(AppException(AppError.Timeout())) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error) }
        }
    }

    fun submitText(text: String) {
        if (state.value.phase == AlicePhase.EXECUTING || text.isBlank()) return
        cancel()
        val input = text.trim().take(1000)
        mutableState.value = AliceState(phase = AlicePhase.THINKING, heard = input)
        work = viewModelScope.launch {
            try { dispatch(input) }
            catch (timeout: TimeoutCancellationException) { showError(AppException(AppError.Timeout())) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error) }
        }
    }

    private suspend fun dispatch(input: String, reply: AliceReply? = null) {
        val text = input.replace(Regex("^алиса[,!]?\\s+", RegexOption.IGNORE_CASE), "").trim()
        SearchQueries.explicit(text)?.let { performSearch(it); return }
        val watchCommand = WatchCommands.parse(text)
        val cachedHome = if ((AliceRouting.hasPropertyWords(text) || watchCommand is WatchCommand.OpenApp) &&
            tokens.tokenState.value is TokenState.Authenticated) {
            withTimeoutOrNull(800) { repository.observeHome().first() }
        } else null
        if (watchCommand != null && (watchCommand !is WatchCommand.OpenApp || !AliceRouting.shouldPreferHomeToApp(text, cachedHome))) {
            prepareWatch(watchCommand); return
        }
        val looksLikeHome = AliceRouting.isHomeRequest(text, cachedHome)
        if (!looksLikeHome) {
            if (reply == null || reply.externalAction || reply.searchQuery != null) performSearch(text)
            else present(reply.text.ifBlank { "Я вас услышала." }, reply.audio)
            return
        }
        val token = tokens.tokenState.first { it !is TokenState.Loading }
        if (token !is TokenState.Authenticated) {
            speak("Для управления домом откройте Home и войдите в Яндекс.", error = true, requiresHomeLogin = true)
            return
        }
        val home = repository.refreshHome()
        val plan = VoiceHomeCommands.resolve(text, home)
        if (plan == null) {
            // Home authorization and the anonymous Alice voice session are independent.
            // Never replace a validated Home session with the anonymous service's login advice.
            speak("Эту команду дома я пока не поддерживаю. Попробуйте: «Включи люстру», «Яркость лампы 30 процентов» или «Запусти сценарий Ухожу».")
            return
        }
        when (plan.targets.size) {
            0 -> speak("Не нашла подходящий прибор. Назовите его так, как он записан в Home.", error = true)
            1 -> execute(plan.targets.single(), plan.operation)
            else -> {
                pending = plan.operation
                mutableState.update { it.copy(phase = AlicePhase.CHOOSE, answer = "Какой именно?", choices = plan.targets) }
            }
        }
    }

    private suspend fun performSearch(query: String) {
        if (query.isBlank()) { speak("Что найти в интернете? Нажмите микрофон или введите запрос."); return }
        mutableState.update { it.copy(phase = AlicePhase.SEARCHING, searchQuery = query,
            searchPage = null, answer = "", choices = emptyList(), watchChoices = emptyList(), linkStatus = "") }
        try {
            val page = search.search(query)
            mutableState.update { it.copy(searchPage = page) }
            val first = page.results.firstOrNull()
            val excerpt = first?.snippet?.ifBlank { first.title }?.take(350)
                ?: "Не нашла результатов. Попробуйте уточнить запрос."
            speak(if (page.provider != "DuckDuckGo") "Веб-поиск недоступен. Источник: ${page.provider}. $excerpt" else excerpt)
        } catch (timeout: TimeoutCancellationException) {
            mutableState.update { it.copy(phase = AlicePhase.ERROR, answer = "Поиск не успел ответить. Попробуйте ещё раз.") }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            mutableState.update { it.copy(phase = AlicePhase.ERROR,
                answer = "Поиск сейчас недоступен. Проверьте интернет или повторите запрос позже.") }
        }
    }

    private suspend fun prepareWatch(command: WatchCommand) {
        val result = watch.prepare(command)
        if (!foreground) return
        when {
            result.permission != null -> {
                permissionCommand = command
                val ticket = newTicket()
                mutableState.update { it.copy(phase = AlicePhase.CHOOSE, answer = result.text) }
                effectChannel.send(AliceEffect.Permission(ticket, result.permission))
            }
            result.choices.isNotEmpty() -> mutableState.update { it.copy(phase = AlicePhase.CHOOSE,
                answer = result.text, watchChoices = result.choices) }
            result.launch != null -> launch(result.launch, result.text)
            else -> speak(result.text)
        }
    }

    fun contactsPermissionResult(ticket: Long, granted: Boolean) {
        if (!acceptsEffect(ticket)) return
        val command = permissionCommand ?: return
        permissionCommand = null; expectedTicket = null
        if (!granted) {
            mutableState.update { it.copy(phase = AlicePhase.ERROR,
                answer = "Для поиска по имени разрешите Home доступ к контактам. Это можно сделать в настройках Home → Алиса и значки.") }
            return
        }
        mutableState.update { it.copy(phase = AlicePhase.THINKING) }
        work = viewModelScope.launch {
            try { prepareWatch(command) }
            catch (timeout: TimeoutCancellationException) { showError(AppException(AppError.Timeout())) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error) }
        }
    }

    fun chooseWatch(choice: WatchChoice) {
        if (!foreground || state.value.phase != AlicePhase.CHOOSE || choice !in state.value.watchChoices) return
        work = viewModelScope.launch { launch(choice.launch, choice.spokenText) }
    }

    private suspend fun launch(intent: android.content.Intent, text: String) {
        mutableState.update { it.copy(phase = AlicePhase.THINKING, watchChoices = emptyList(), answer = text) }
        effectChannel.send(AliceEffect.Launch(newTicket(), intent, text))
    }

    fun openResult(result: SearchResult, onPhone: Boolean) {
        if (!foreground || state.value.phase == AlicePhase.EXECUTING || result !in state.value.searchPage?.results.orEmpty()) return
        val uri = android.net.Uri.parse(result.url)
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) return
        cancel()
        mutableState.update { it.copy(activeLinkUrl = result.url,
            linkStatus = if (onPhone) "Открываю на телефоне…" else "Открываю на часах…") }
        effectChannel.trySend(AliceEffect.WebLink(newTicket(), result.url, onPhone))
    }

    private fun newTicket(): Long = (++ticketCounter).also { expectedTicket = it }
    fun acceptsEffect(ticket: Long) = expectedTicket == ticket
    fun launchFinished(ticket: Long, success: Boolean, confirmation: String) {
        if (!acceptsEffect(ticket)) return
        expectedTicket = null
        mutableState.update { it.copy(phase = if (success) AlicePhase.ANSWER else AlicePhase.ERROR,
            answer = if (success) confirmation else "На часах нет приложения для этого действия.") }
    }
    fun linkFinished(ticket: Long, success: Boolean, onPhone: Boolean) {
        if (!acceptsEffect(ticket)) return
        expectedTicket = null
        mutableState.update { it.copy(linkStatus = when {
            success -> if (onPhone) "Открыто на телефоне" else "Открыто на часах"
            onPhone -> "Не удалось открыть. Проверьте подключение телефона."
            else -> "Браузер на часах недоступен. Можно открыть на телефоне."
        }) }
    }

    fun choose(target: VoiceTarget) {
        if (state.value.phase != AlicePhase.CHOOSE || target !in state.value.choices) return
        val operation = pending ?: return
        pending = null
        mutableState.update { it.copy(phase = AlicePhase.EXECUTING, choices = emptyList()) }
        work = viewModelScope.launch {
            try { execute(target, operation) }
            catch (timeout: TimeoutCancellationException) { showError(AppException(AppError.Timeout())) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error) }
        }
    }

    private suspend fun execute(target: VoiceTarget, operation: VoiceOperation) {
        mutableState.update { it.copy(phase = AlicePhase.EXECUTING, choices = emptyList()) }
        val answer = when (target.kind) {
            VoiceTargetKind.SCENARIO -> {
                check(repository.executeScenario(target.id).successful)
                VoiceHomeCommands.confirmation(target, operation)
            }
            VoiceTargetKind.DEVICE -> {
                val device = repository.refreshDevice(target.id)
                if (!device.reachable) throw AppException(AppError.DeviceOffline())
                if (operation is VoiceOperation.Read) VoiceHomeCommands.reading(device, operation.instance)
                else {
                    val actions = VoiceHomeCommands.actions(operation, device.capabilities)
                    actions.forEach { check(repository.executeDeviceAction(target.id, it).successful) }
                    VoiceHomeCommands.confirmation(target, if (operation is VoiceOperation.Range)
                        operation.copy(value = actions.first().value.jsonPrimitive.double) else operation)
                }
            }
            VoiceTargetKind.GROUP -> {
                val group = repository.refreshGroup(target.id)
                val actions = VoiceHomeCommands.actions(operation, group.capabilities)
                actions.forEach { check(repository.executeGroupAction(target.id, it).successful) }
                VoiceHomeCommands.confirmation(target, if (operation is VoiceOperation.Range)
                    operation.copy(value = actions.first().value.jsonPrimitive.double) else operation)
            }
        }
        // Command success is already established. A later TTS error must not turn it into a command failure.
        speak(answer)
    }

    fun testVoice() {
        if (state.value.active) return
        work?.cancel(); speaker.stop()
        work = viewModelScope.launch { speak("Привет! Я слушаю вас. Назовите прибор или сценарий.") }
    }

    private suspend fun speak(text: String, error: Boolean = false, requiresHomeLogin: Boolean = false) {
        val after = if (error) AlicePhase.ERROR else AlicePhase.ANSWER
        // Keep the foreground connection and screen active while synthesis is still loading.
        mutableState.update { it.copy(phase = if (foreground) AlicePhase.SPEAKING else after,
            answer = text, choices = emptyList(), speechUnavailable = false, requiresHomeLogin = requiresHomeLogin) }
        if (requiresHomeLogin && homeLoginNotice.reconcile(tokens.tokenState.value)) return
        if (!foreground) return
        try {
            val reply = voice.speak(text)
            present(text, reply.audio, error)
        } catch (timeout: TimeoutCancellationException) {
            mutableState.update { it.copy(phase = after, speechUnavailable = true) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (speechError: Exception) { mutableState.update { it.copy(phase = after, speechUnavailable = true) } }
    }

    private fun present(text: String, audio: ByteArray, error: Boolean = false) {
        val after = if (error) AlicePhase.ERROR else AlicePhase.ANSWER
        if (!foreground) { mutableState.update { it.copy(phase = after, answer = text, choices = emptyList()) }; return }
        mutableState.update { it.copy(phase = if (audio.isNotEmpty()) AlicePhase.SPEAKING else after, answer = text, choices = emptyList()) }
        speaker.play(audio,
            done = { mutableState.update { it.copy(phase = after) } },
            failed = { mutableState.update { it.copy(phase = after, speechUnavailable = true) } })
    }

    fun permissionDenied() { mutableState.value = AliceState(phase = AlicePhase.ERROR, answer = "Разрешите Home доступ к микрофону, чтобы говорить с Алисой.") }
    private fun showError(error: Exception) {
        val text = when (error) {
            is IllegalArgumentException -> error.message ?: "Эта команда пока недоступна."
            is AppException -> when (error.error) {
                is AppError.Unauthorized -> "Откройте Home и войдите в Яндекс."
                is AppError.DeviceOffline -> "Прибор сейчас недоступен."
                is AppError.Network, is AppError.Timeout -> "Не удалось получить ответ. Проверьте интернет и попробуйте ещё раз."
                else -> "Не удалось выполнить команду. Проверьте состояние прибора в Home."
            }
            else -> "Не удалось связаться с Алисой. Проверьте интернет и попробуйте ещё раз."
        }
        val requiresHomeLogin = error is AppException && error.error is AppError.Unauthorized
        mutableState.update { it.copy(phase = AlicePhase.ERROR, answer = text, choices = emptyList(), level = 0f,
            requiresHomeLogin = requiresHomeLogin) }
        if (requiresHomeLogin) homeLoginNotice.reconcile(tokens.tokenState.value)
    }

    fun cancel() {
        if (state.value.phase == AlicePhase.EXECUTING) return
        expectedTicket = null; permissionCommand = null
        work?.cancel(); work = null
        recorder.cancel(); speaker.stop(); pending = null
        mutableState.update {
            val answer = if (it.phase == AlicePhase.SEARCHING && it.answer.isBlank()) "Поиск остановлен" else it.answer
            it.copy(phase = if (answer.isBlank()) AlicePhase.READY else AlicePhase.ANSWER,
                answer = answer, choices = emptyList(), watchChoices = emptyList(), level = 0f)
        }
    }
    fun onForeground() { foreground = true; homeLoginNotice.reconcile(tokens.tokenState.value) }
    fun onBackground(keepPermission: Boolean = false) { foreground = false; if (!keepPermission) cancel() }
    override fun onCleared() {
        recorder.cancel(); speaker.stop()
        com.dynorixz.smarthome.alice.activation.ActivationRuntime.setConversationActive(this, false)
    }
}
