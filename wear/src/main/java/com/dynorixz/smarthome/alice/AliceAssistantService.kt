package com.dynorixz.smarthome.alice

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.content.Context
import com.dynorixz.smarthome.alice.activation.AliceActivationService

class AliceAssistantService : VoiceInteractionService() {
    private var retired = false
    override fun onReady() { super.onReady(); if (!retired) current = this }
    override fun onShutdown() {
        retire()
        super.onShutdown()
    }
    override fun onDestroy() {
        retire()
        super.onDestroy()
    }
    private fun retire() {
        retired = true
        if (current === this) {
            current = null
            AliceActivationService.stop(this)
        }
    }
    companion object {
        @Volatile private var current: AliceAssistantService? = null
        /** The bound system assistant launches its session; an ordinary FGS never bypasses BAL. */
        fun activate(): Boolean = current?.let { service ->
            runCatching { service.showSession(Bundle(), VoiceInteractionSession.SHOW_SOURCE_ASSIST_GESTURE) }.isSuccess
        } ?: false
    }
}

class AliceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AliceSession(this)
}

private class AliceSession(context: Context) : VoiceInteractionSession(context) {
    override fun onCreate() { super.onCreate(); setUiEnabled(false) }
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        startAssistantActivity(AliceActivity.voiceIntent(context))
    }
}
