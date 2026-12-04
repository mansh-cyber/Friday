
package com.friday.ai

//import android.app.Activity
import android.provider.AlarmClock
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
private const val API_URL = "http://127.0.0.1:8000"
//private const val API_URL = "http://192.168.1.40:8000"

class MainActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.forLanguageTag("en-IN")
            }
        }

        setContent {
            FridayApp(
                activity = this,
                speak = { text ->
                    tts?.speak(
                        text,
                        TextToSpeech.QUEUE_FLUSH,
                        null,
                        "friday_reply"
                    )
                },
                autoStartVoice =
                    intent?.action == WakeWordService.ACTION_WAKE_WORD_DETECTED
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    fun handleLocalCommand(command: String): String? {

        val text = command.trim().lowercase(Locale.ROOT)

        // Example: alarm 07:30
        val alarmMatch = Regex(
            """^(?:set\s+)?alarm\s+(\d{1,2}):(\d{2})$"""
        ).find(text)

        if (alarmMatch != null) {

            val hour = alarmMatch.groupValues[1].toInt()
            val minute = alarmMatch.groupValues[2].toInt()

            if (hour !in 0..23 || minute !in 0..59) {
                return "Please provide a valid time."
            }

            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Friday Alarm")
            }


            if (intent.resolveActivity(packageManager) != null) {
                startActivity(intent)
                return "Opening alarm setup for %02d:%02d".format(hour, minute)
            }

            return "No compatible alarm application found."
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
                val launchIntent =
                    packageManager.getLaunchIntentForPackage(packageName)

                if (launchIntent != null) {
                    startActivity(launchIntent)
                    return "Opening $appName."
                }

                return "$appName is not installed."
            }
        }

        return null
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}

@Composable
fun FridayApp(
    activity: MainActivity,
    speak: (String) -> Unit,
    autoStartVoice: Boolean = false
) {

    var message by remember { mutableStateOf("") }

    var messages by remember {
        mutableStateOf(listOf<Pair<String, String>>())
    }

    var loading by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    val wakePermissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { permissions ->

            val micGranted =
                permissions[Manifest.permission.RECORD_AUDIO] == true

            val notificationGranted =
                Build.VERSION.SDK_INT < 33 ||
                        permissions[Manifest.permission.POST_NOTIFICATIONS] == true

            if (micGranted && notificationGranted) {
                ContextCompat.startForegroundService(
                    activity,
                    Intent(activity, WakeWordService::class.java)
                )
            }
        }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->

        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()

        if (!spoken.isNullOrBlank()) {
            message = spoken
        }
    }

    fun enableWakeWord() {

        val requiredPermissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)

            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val allGranted = requiredPermissions.all {
            ContextCompat.checkSelfPermission(
                activity,
                it
            ) == PackageManager.PERMISSION_GRANTED
        }

        if (allGranted) {
            ContextCompat.startForegroundService(
                activity,
                Intent(activity, WakeWordService::class.java)
            )
        } else {
            wakePermissionLauncher.launch(
                requiredPermissions.toTypedArray()
            )
        }
    }

    fun startVoiceInput() {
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
            messages = messages + (
                    "Friday" to "Speech recognition is unavailable."
                    )
        }
    }

    LaunchedEffect(autoStartVoice) {
        if (autoStartVoice) {
            startVoiceInput()
        }
    }

    fun sendMessage() {

        val question = message.trim()

        if (question.isEmpty() || loading) return

        messages = messages + ("You" to question)
        message = ""
        loading = true

        scope.launch {

            val localResult = activity.handleLocalCommand(question)
            val answer = localResult ?: try {
                askFriday(question)
            } catch (e: Exception) {
                "Connection error: ${e.message}"
            }

            messages = messages + ("Friday" to answer)
            loading = false
            speak(answer)
        }
    }

    MaterialTheme {

        Scaffold { padding ->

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

                Spacer(Modifier.height(16.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {

                    if (messages.isEmpty()) {
                        Text("Hello! I am Friday. How can I help you?")
                    }

                    messages.forEach { (sender, text) ->

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(
                                    sender,
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(text)
                            }
                        }
                    }

                    if (loading) {
                        CircularProgressIndicator()
                        Text("Friday is thinking...")
                    }
                }

                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text("Ask Friday anything...")
                    },
                    enabled = !loading
                )

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { enableWakeWord() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Enable Hey Friday – Background")
                    }

                    Button(
                        onClick = { startVoiceInput() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Speak")
                    }

                    Button(
                        onClick = { sendMessage() },
                        modifier = Modifier.weight(1f),
                        enabled = !loading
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

        val connection = URL("$API_URL/chat")
            .openConnection() as HttpURLConnection

        try {

            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 180000
            connection.doOutput = true

            connection.setRequestProperty(
                "Content-Type",
                "application/json"
            )

            val payload = JSONObject()
                .put("message", question)
                .toString()

            connection.outputStream.use {
                it.write(payload.toByteArray(Charsets.UTF_8))
            }

            val status = connection.responseCode

            val responseStream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val responseText = responseStream
                ?.bufferedReader()
                ?.use { it.readText() }
                ?: "Empty server response"

            if (status !in 200..299) {
                throw Exception(responseText)
            }

            JSONObject(responseText).getString("reply")

        } finally {
            connection.disconnect()
        }
    }
}
