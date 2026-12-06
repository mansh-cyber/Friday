package com.friday.ai

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.util.Log
import androidx.core.content.ContextCompat

class FridayVoiceInteractionService : VoiceInteractionService() {

    companion object {
        const val ACTION_WAKE_WORD = "com.friday.ai.ACTION_WAKE_WORD"
        const val ACTION_RESTART_WAKE_WORD = "com.friday.ai.ACTION_RESTART_WAKE_WORD"

        private const val TAG = "FridayAssistant"
    }

    private var receiverRegistered = false

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_WAKE_WORD -> {
                    Log.d(TAG, "Wake word broadcast received")
                    val args = Bundle().apply {
                        putBoolean("wake_word_activation", true)
                    }

                    try {
                        showSession(args, VoiceInteractionSession.SHOW_WITH_ASSIST)
                        Log.d(TAG, "showSession() requested")
                    } catch (error: Exception) {
                        Log.e(TAG, "Could not show assistant session", error)
                    }
                }

                ACTION_RESTART_WAKE_WORD -> {
                    Log.d(TAG, "Restart wake word service requested")
                    startWakeWordServiceIfAllowed()
                }
            }
        }
    }

    override fun onReady() {
        super.onReady()
        Log.d(TAG, "VoiceInteractionService onReady")
        registerWakeReceiver()
        startWakeWordServiceIfAllowed()
    }

    private fun startWakeWordServiceIfAllowed() {
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!micGranted) {
            Log.w(TAG, "Microphone permission not granted")
            return
        }

        try {
            val serviceIntent = Intent(this, WakeWordService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
            Log.d(TAG, "Wake word foreground service start requested")
        } catch (error: Exception) {
            // Android 14+ par agar background restriction ho toh crash nahi hoga
            Log.w(TAG, "Wake word service could not start in current state: ${error.message}")
        }
    }

    private fun registerWakeReceiver() {
        if (receiverRegistered) return

        try {
            val filter = IntentFilter().apply {
                addAction(ACTION_WAKE_WORD)
                addAction(ACTION_RESTART_WAKE_WORD)
            }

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
            Log.d(TAG, "Wake receiver registered")
        } catch (error: Exception) {
            Log.e(TAG, "Receiver registration failed", error)
        }
    }

    private fun unregisterWakeReceiver() {
        if (!receiverRegistered) return

        try {
            unregisterReceiver(wakeReceiver)
            Log.d(TAG, "Wake receiver unregistered")
        } catch (error: Exception) {
            Log.e(TAG, "Receiver unregister failed", error)
        } finally {
            receiverRegistered = false
        }
    }

    override fun onShowSessionFailed(args: Bundle) {
        super.onShowSessionFailed(args)
        Log.e(TAG, "Android failed to show Friday session")
        // Session fail hone par wake word engine wapas chalu karein
        startWakeWordServiceIfAllowed()
    }

    override fun onShutdown() {
        Log.w(TAG, "VoiceInteractionService shutting down")
        unregisterWakeReceiver()
        super.onShutdown()
    }

    override fun onDestroy() {
        unregisterWakeReceiver()
        super.onDestroy()
    }
}
