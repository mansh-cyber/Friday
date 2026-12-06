package com.friday.ai

import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log

class FridayVoiceInteractionSessionService :
    VoiceInteractionSessionService() {

    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        Log.d("FridaySession", "NEW SESSION REQUESTED")
        return FridayVoiceInteractionSession(this)
    }
}