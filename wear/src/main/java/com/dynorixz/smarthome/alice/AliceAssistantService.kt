package com.dynorixz.smarthome.alice

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.content.Context

class AliceAssistantService : VoiceInteractionService()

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
