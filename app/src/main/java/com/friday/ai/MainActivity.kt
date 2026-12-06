package com.friday.ai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private const val TAG = "MainActivity"

// Production ke liye HTTPS URL aur API Key use karein (dono files mein same rakhein)
//private const val FRIDAY_API_URL = "https://your-production-domain.com"
//private const val FRIDAY_API_URL = "http://127.0.0.1:8000/agent"
//private const val FRIDAY_API_KEY = ""
private const val TTS_SAFE_CHUNK_SIZE = 3500

data class ChatMessage(
    val id: Long = System.nanoTime(),
    val sender: String,
    val text: String
)

class MainActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var voiceTriggerCount by mutableIntStateOf(0)

    private fun isAssistTrigger(intent: Intent?): Boolean {
        return intent?.action == Intent.ACTION_ASSIST
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                val hindiResult = engine.setLanguage(Locale.forLanguageTag("hi-IN"))
                if (hindiResult == TextToSpeech.LANG_MISSING_DATA ||
                    hindiResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    engine.setLanguage(Locale.forLanguageTag("en-IN"))
                }
                ttsReady = true
            }
        }

        if (isAssistTrigger(intent)) {
            voiceTriggerCount++
        }

        setContent {
            FridayApp(
                activity = this,
                speak = { text -> speakTextSafely(text) },
                stopSpeaking = { tts?.stop() },
                voiceTriggerCount = voiceTriggerCount
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isAssistTrigger(intent)) {
            voiceTriggerCount++
        }
    }

    private fun speakTextSafely(text: String) {
        if (!ttsReady || text.isBlank() || isFinishing || isDestroyed) return
        val engine = tts ?: return

        val maxLen = minOf(TextToSpeech.getMaxSpeechInputLength(), TTS_SAFE_CHUNK_SIZE)
        val chunks = splitTextIntoChunks(text, maxLen)

        for (index in chunks.indices) {
            val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(chunks[index], queueMode, null, "friday_reply_$index")
        }
    }

    private fun splitTextIntoChunks(text: String, maxChunkSize: Int): List<String> {
        if (text.length <= maxChunkSize) return listOf(text)

        val chunks = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = (start + maxChunkSize).coerceAtMost(text.length)
            if (end < text.length) {
                val lastPeriod = text.lastIndexOf('.', end)
                val lastSpace = text.lastIndexOf(' ', end)
                end = when {
                    lastPeriod > start -> lastPeriod + 1
                    lastSpace > start -> lastSpace
                    else -> end
                }
            }
            val piece = text.substring(start, end).trim()
            if (piece.isNotEmpty()) {
                chunks.add(piece)
            }
            start = end
        }
        return chunks
    }

    fun handleLocalCommand(command: String): String? {
        val text = command.trim().lowercase(Locale.ROOT)

        // Example: alarm 07:30 or set alarm 7:30
        val alarmMatch = Regex("""^(?:set\s+)?alarm\s+(\d{1,2}):(\d{2})$""").find(text)
        if (alarmMatch != null) {
            val hour = alarmMatch.groupValues[1].toIntOrNull() ?: -1
            val minute = alarmMatch.groupValues[2].toIntOrNull() ?: -1

            if (hour !in 0..23 || minute !in 0..59) {
                return "Please provide a valid time."
            }

            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Friday Alarm")
            }

            return try {
                if (intent.resolveActivity(packageManager) != null) {
                    startActivity(intent)
                    String.format(Locale.US, "Setting alarm for %02d:%02d", hour, minute)
                } else {
                    "No compatible alarm application found."
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to set alarm", e)
                "Unable to open the alarm app."
            }
        }

        val apps = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "chrome" to "com.android.chrome"
        )

        if (text.startsWith("open ")) {
            val appName = text.removePrefix("open ").trim()
            val packageName = apps[appName]

            if (packageName != null) {
                val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
                return if (launchIntent != null) {
                    try {
                        startActivity(launchIntent)
                        "Opening $appName."
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to launch $appName", e)
                        "Could not open $appName."
                    }
                } else {
                    "$appName is not installed."
                }
            }
        }

        return null
    }

    override fun onPause() {
        tts?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
        super.onDestroy()
    }
}

@Composable
fun FridayApp(
    activity: MainActivity,
    speak: (String) -> Unit,
    stopSpeaking: () -> Unit,
    voiceTriggerCount: Int = 0
) {
    var message by remember { mutableStateOf("") }
    var messages by remember { mutableStateOf(listOf<ChatMessage>()) }
    var loading by remember { mutableStateOf(false) }
    var isDefaultAssistant by remember {
        mutableStateOf(AssistantHelper.isDefaultAssistant(activity))
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    // Naya message aane par list automatically neeche scroll hogi
    LaunchedEffect(messages.size, loading) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isDefaultAssistant = AssistantHelper.isDefaultAssistant(activity)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun startWakeWordServiceSafely() {
        val micGranted = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!micGranted) return

        try {
            ContextCompat.startForegroundService(
                activity,
                Intent(activity, WakeWordService::class.java)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not start WakeWordService", e)
        }
    }
    fun sendMessage(overrideQuestion: String? = null) {
        val question = (overrideQuestion ?: message).trim()
        if (question.isEmpty() || loading) return
        stopSpeaking()
        messages = messages + ChatMessage(sender = "You", text = question)
        if (overrideQuestion == null) {
            message = ""
        }
        loading = true
        scope.launch {
            val localResult = activity.handleLocalCommand(question)
            val answer = localResult ?: try {
                askFriday(question)
            } catch (e: Exception) {
                Log.e(TAG, "Backend request error", e)
                "I couldn't reach Friday right now. Please check your connection and try again."
            }
            messages = messages + ChatMessage(sender = "Friday", text = answer)
            loading = false
            speak(answer)
        }
    }
    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true
        if (micGranted) {
            startWakeWordServiceSafely()
        } else {
            messages = messages + ChatMessage(
                sender = "Friday",
                text = "Microphone permission is required for Hey Friday."
            )
        }
    }
    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
        if (!spoken.isNullOrEmpty()) {
// Voice input milte hi automatically send hoga
            sendMessage(overrideQuestion = spoken)
        }
    }
    LaunchedEffect(Unit) {
        val requiredPermissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requiredPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val allGranted = requiredPermissions.all { perm ->
            ContextCompat.checkSelfPermission(activity, perm) == PackageManager.PERMISSION_GRANTED
        }
        if (allGranted) {
            startWakeWordServiceSafely()
        } else {
            permissionsLauncher.launch(requiredPermissions.toTypedArray())
        }
    }
    fun startVoiceInput() {
        stopSpeaking()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Friday ko command dein")
        }
        try {
            voiceLauncher.launch(intent)
        } catch (e: Exception) {
            messages = messages + ChatMessage(
                sender = "Friday",
                text = "Speech recognition service is unavailable on this device."
            )
        }
    }
    LaunchedEffect(voiceTriggerCount) {
        if (voiceTriggerCount > 0) {
            startVoiceInput()
        }
    }
    MaterialTheme {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp)
            ) {
                Text(
                    text = "FRIDAY",
                    style = MaterialTheme.typography.headlineLarge
                )
                Text(
                    text = "Your Personal AI Agent",
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(12.dp))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Default Digital Assistant",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = if (isDefaultAssistant) {
                                    "Friday is active as your assistant"
                                } else {
                                    "Set Friday in Android Default Apps"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isDefaultAssistant) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                val opened = AssistantHelper.openDefaultAssistantSettings(activity)
                                if (!opened) {
                                    messages = messages + ChatMessage(
                                        sender = "Friday",
                                        text = "Open Settings > Apps > Default apps > Digital assistant app and choose Friday."
                                    )
                                }
                            }
                        ) {
                            Text(if (isDefaultAssistant) "Settings" else "Set Default")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (messages.isEmpty()) {
                        item {
                            Text("Hello! I am Friday. How can I help you?")
                        }
                    }
                    items(messages, key = { it.id }) { msg ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(
                                    text = msg.sender,
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(text = msg.text)
                            }
                        }
                    }
                    if (loading) {
                        item {
                            Row(
                                modifier = Modifier.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator()
                                Spacer(Modifier.width(12.dp))
                                Text("Friday is thinking...")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Ask Friday anything...") },
                    enabled = !loading
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { startVoiceInput() },
                        modifier = Modifier.weight(1f),
                        enabled = !loading
                    ) {
                        Text("Speak")
                    }
                    Button(
                        onClick = { sendMessage() },
                        modifier = Modifier.weight(1f),
                        enabled = !loading && message.isNotBlank()
                    ) {
                        Text("Send")
                    }
                }
            }
        }
    }
}
suspend fun askFriday(question: String): String {
    return withContext(Dispatchers.IO) {
        val connection = (URL(ApiConfig.FRIDAY_API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = ApiConfig.CONNECT_TIMEOUT_MS
            readTimeout = ApiConfig.READ_TIMEOUT_MS
            doOutput = true
            doInput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (ApiConfig.FRIDAY_API_KEY.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${ApiConfig.FRIDAY_API_KEY}")
            }
        }

        try {
            val payload = JSONObject()
                .put("message", question)
                .toString()
                .toByteArray(Charsets.UTF_8)

            connection.outputStream.use { output ->
                output.write(payload)
                output.flush()
            }

            val status = connection.responseCode
            val responseStream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val responseText = responseStream
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()

            if (status !in 200..299) {
                throw IOException("HTTP $status: ${responseText.take(500)}")
            }

            val reply = JSONObject(responseText).optString("reply").trim()
            if (reply.isBlank()) {
                throw IOException("Empty 'reply' field from server.")
            }
            reply
        } finally {
            connection.disconnect()
        }
    }
}
