package com.friday.ai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.util.Log

class FridayVoiceInteractionService : VoiceInteractionService() {

    companion object {
        const val ACTION_WAKE_WORD =
            "com.friday.ai.ACTION_WAKE_WORD"
    }

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_WAKE_WORD) {
                Log.d("FridayAssistant", "Wake word received")

                val args = Bundle().apply {
                    putBoolean("wake_word_activation", true)
                }

                showSession(args, 0)
            }
        }
    }

    private var receiverRegistered = false

    override fun onReady() {
        super.onReady()

        if (receiverRegistered) return

        val filter = IntentFilter(ACTION_WAKE_WORD)

        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                wakeReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(wakeReceiver, filter)
        }

        receiverRegistered = true

        Log.d("FridayAssistant", "Voice interaction service ready")
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            unregisterReceiver(wakeReceiver)
            receiverRegistered = false
        }

        super.onDestroy()
    }
}