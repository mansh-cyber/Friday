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

        private const val TAG = "FridayAssistant"
    }

    private var receiverRegistered = false

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {

            if (intent?.action != ACTION_WAKE_WORD) return

            Log.d(TAG, "Wake word broadcast received")

            val args = Bundle().apply {
                putBoolean("wake_word_activation", true)
            }

            try {
                showSession(args, 0)
                Log.d(TAG, "Assistant session requested")
            } catch (error: Exception) {
                Log.e(TAG, "Could not show assistant session", error)
            }
        }
    }

    override fun onReady() {
        super.onReady()

        if (receiverRegistered) return

        val filter = IntentFilter(ACTION_WAKE_WORD)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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

        Log.d(TAG, "Friday VoiceInteractionService ready")
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(wakeReceiver)
            } catch (error: Exception) {
                Log.e(TAG, "Receiver unregister failed", error)
            }

            receiverRegistered = false
        }

        super.onDestroy()
    }
}