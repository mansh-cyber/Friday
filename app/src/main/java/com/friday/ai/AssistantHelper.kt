package com.friday.ai

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

object AssistantHelper {

    fun isDefaultAssistant(context: Context): Boolean {
        val serviceComponent = ComponentName(context, FridayVoiceInteractionService::class.java)
        if (VoiceInteractionService.isActiveService(context, serviceComponent)) {
            return true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null &&
                roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
                roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT)
            ) {
                return true
            }
        }

        return try {
            val resolver = context.contentResolver
            val assistant = Settings.Secure.getString(resolver, "assistant")
            val voiceInteraction = Settings.Secure.getString(resolver, "voice_interaction_service")
            val prefix = "${context.packageName}/"
            assistant?.startsWith(prefix) == true || voiceInteraction?.startsWith(prefix) == true
        } catch (_: Exception) {
            false
        }
    }

    fun openDefaultAssistantSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )

        for (intent in candidates) {
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Try next fallback
            } catch (_: Exception) {
                // Try next fallback
            }
        }
        return false
    }

    fun findExternalRecognitionService(context: Context): ComponentName? {
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.queryIntentServices(
                intent,
                PackageManager.ResolveInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentServices(intent, 0)
        }

        val externalServices = services
            .mapNotNull { it.serviceInfo }
            .filter { it.packageName != context.packageName && it.exported }

        val preferredPackages = listOf(
            "com.google.android.tts",
            "com.google.android.as",
            "com.google.android.googlequicksearchbox"
        )

        val preferred = externalServices.firstOrNull { it.packageName in preferredPackages }
            ?: externalServices.firstOrNull()

        return preferred?.let { ComponentName(it.packageName, it.name) }
    }

    fun createSpeechRecognizerAvoidingSelf(context: Context): SpeechRecognizer {
        val currentDefault = try {
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        } catch (_: Exception) {
            null
        }

        if (currentDefault.isNullOrBlank() || currentDefault.startsWith("${context.packageName}/")) {
            val external = findExternalRecognitionService(context)
            if (external != null) {
                return SpeechRecognizer.createSpeechRecognizer(context, external)
            }
        }

        return SpeechRecognizer.createSpeechRecognizer(context)
    }
}
