package com.friday.ai

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private const val FRIDAY_API_URL = "http://127.0.0.1:8000/agent"
//private const val FRIDAY_API_URL = "http://192.168.1.37/chat"

class FridayVoiceInteractionSession(
    private val appContext: Context
) : VoiceInteractionSession(appContext) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    @Volatile
    private var requestConnection: HttpURLConnection? = null
    @Volatile
    private var requestThread: Thread? = null

    private var transcript by mutableStateOf("")
    private var answer by mutableStateOf("")
    private var status by mutableStateOf("Ready")
    private var listening by mutableStateOf(false)

    private val owner = SessionOwner()
    private var composeView: ComposeView? = null

    init {
        tts = TextToSpeech(appContext) { result ->
            if (result == TextToSpeech.SUCCESS) {
                tts?.language = Locale("hi", "IN")

                tts?.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            mainHandler.post {
                                status = "Speaking"
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            mainHandler.post {
                                status = "Ready"
                            }
                        }

                        override fun onError(utteranceId: String?) {
                            mainHandler.post {
                                status = "Speech error"
                            }
                        }
                    }
                )
            }
        }
    }

    override fun onCreateContentView(): View {
        val view = ComposeView(appContext).apply {
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnDetachedFromWindow
            )
        }

        view.setViewTreeLifecycleOwner(owner)
        owner.create()
        owner.resume()

        view.setContent {
            AuroraAssistantScreen(
                transcript = transcript,
                answer = answer,
                status = status,
                onStop = { stopEverything() },
                onSpeakAgain = { startListening() },
                onClose = { closeSession() }
            )
        }

        composeView = view
        return view
    }    


    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)

        transcript = ""
        answer = ""
        status = "Listening"

        // Wake-word activation par automatically sunna shuru karega.
        startListening()
    }

    private fun startListening() {
        mainHandler.post {
            try {
                stopRecognitionOnly()

                val hasMicPermission = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                if (!hasMicPermission) {
                    status = "Microphone permission needed"
                    answer = "Please open the Friday app and grant Microphone permission."
                    return@post
                }

                val hasRecognizer = SpeechRecognizer.isRecognitionAvailable(appContext) ||
                    AssistantHelper.findExternalRecognitionService(appContext) != null

                if (!hasRecognizer) {
                    status = "Speech recognition unavailable"
                    return@post
                }

                val speech = AssistantHelper.createSpeechRecognizerAvoidingSelf(appContext)
                recognizer = speech

                speech.setRecognitionListener(
                    object : RecognitionListener {

                        override fun onReadyForSpeech(params: Bundle?) {
                            listening = true
                            status = "Listening"
                        }

                        override fun onBeginningOfSpeech() {
                            status = "Listening"
                        }

                        override fun onRmsChanged(rmsdB: Float) = Unit

                        override fun onBufferReceived(buffer: ByteArray?) = Unit

                        override fun onEndOfSpeech() {
                            listening = false
                            status = "Processing speech"
                        }

                        override fun onError(error: Int) {
                            listening = false
                            status = "Recognition error: $error"
                        }

                        override fun onResults(results: Bundle?) {
                            listening = false

                            val text = results
                                ?.getStringArrayList(
                                    SpeechRecognizer.RESULTS_RECOGNITION
                                )
                                ?.firstOrNull()
                                .orEmpty()

                            transcript = text

                            if (text.isNotBlank()) {
                                sendToFriday(text)
                            } else {
                                status = "Didn't catch that"
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults
                                ?.getStringArrayList(
                                    SpeechRecognizer.RESULTS_RECOGNITION
                                )
                                ?.firstOrNull()

                            if (!partial.isNullOrBlank()) {
                                transcript = partial
                            }
                        }

                        override fun onEvent(
                            eventType: Int,
                            params: Bundle?
                        ) = Unit
                    }
                )

                val intent = Intent(
                    RecognizerIntent.ACTION_RECOGNIZE_SPEECH
                ).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }

                speech.startListening(intent)

            } catch (error: Exception) {
                listening = false
                status = "Could not start microphone"
                Log.e("FridaySession", "Speech start failed", error)
            }
        }
    }

    private fun sendToFriday(question: String) {
        status = "Thinking..."
        answer = ""

        requestThread = Thread {
            var connection: HttpURLConnection? = null

            try {
                connection = (URL(FRIDAY_API_URL).openConnection()
                    as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10000
                    readTimeout = 120000
                    doOutput = true
                    setRequestProperty(
                        "Content-Type",
                        "application/json; charset=utf-8"
                    )
                }

                requestConnection = connection

                val body = JSONObject()
                    .put("message", question)
                    .toString()

                connection.outputStream.use {
                    it.write(body.toByteArray(Charsets.UTF_8))
                }

                val responseCode = connection.responseCode
                val stream = if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

                val responseText = stream.bufferedReader().use {
                    it.readText()
                }

                if (responseCode !in 200..299) {
                    throw Exception("Backend HTTP $responseCode: $responseText")
                }

                val reply = JSONObject(responseText)
                    .optString("reply", "I couldn't understand the response.")

                mainHandler.post {
                    answer = reply
                    speakReply(reply)
                }

            } catch (error: Exception) {
                Log.e("FridaySession", "Backend request failed", error)

                mainHandler.post {
                    status = "Backend connection failed"
                    answer = "I couldn't connect to Friday's laptop server."
                }

            } finally {
                connection?.disconnect()
                requestConnection = null
            }
        }.also {
            it.start()
        }
    }

    private fun speakReply(text: String) {
        status = "Speaking"

        val result = tts?.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "friday_reply"
        )

        if (result == TextToSpeech.ERROR) {
            status = "Speech error"
        }
    }

    private fun stopRecognitionOnly() {
        listening = false

        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }

        recognizer = null
    }

    private fun stopEverything() {
        stopRecognitionOnly()

        try {
            tts?.stop()
        } catch (_: Exception) {
        }

        requestConnection?.disconnect()
        requestThread?.interrupt()

        requestConnection = null
        requestThread = null

        status = "Stopped"
    }

    private fun closeSession() {
        stopEverything()
        hide()
    }

    override fun onHide() {
        owner.pause()
        stopEverything()
        super.onHide()
    }

    override fun onDestroy() {
        stopEverything()

        tts?.shutdown()
        tts = null

        owner.destroy()
        composeView = null

        super.onDestroy()
    }
}

private class SessionOwner : LifecycleOwner {

    private val registry = LifecycleRegistry(this)

    override val lifecycle: Lifecycle
        get() = registry

    fun create() {
        registry.handleLifecycleEvent(
            Lifecycle.Event.ON_CREATE
        )
    }

    fun resume() {
        registry.handleLifecycleEvent(
            Lifecycle.Event.ON_START
        )

        registry.handleLifecycleEvent(
            Lifecycle.Event.ON_RESUME
        )
    }

    fun pause() {
        if (registry.currentState.isAtLeast(
                Lifecycle.State.RESUMED
            )
        ) {
            registry.handleLifecycleEvent(
                Lifecycle.Event.ON_PAUSE
            )
        }

        if (registry.currentState.isAtLeast(
                Lifecycle.State.STARTED
            )
        ) {
            registry.handleLifecycleEvent(
                Lifecycle.Event.ON_STOP
            )
        }
    }

    fun destroy() {
        registry.handleLifecycleEvent(
            Lifecycle.Event.ON_DESTROY
        )
    }
}

@Composable
private fun AuroraAssistantScreen(
    transcript: String,
    answer: String,
    status: String,
    onStop: () -> Unit,
    onSpeakAgain: () -> Unit,
    onClose: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "aurora")

    val pulse by infinite.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbPulse"
    )

    val glow by infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbGlow"
    )

    val background = Brush.verticalGradient(
        colors = listOf(
            Color(0xFF090D25),
            Color(0xFF17143C),
            Color(0xFF090D25)
        )
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color.Transparent
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(background)
                .padding(horizontal = 22.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "FRIDAY",
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 4.sp
                )

                Text(
                    "AI ASSISTANT",
                    color = Color(0xFFB9B5FF),
                    fontSize = 11.sp,
                    letterSpacing = 2.sp
                )
            }

            Spacer(Modifier.height(28.dp))

            Box(
                modifier = Modifier
                    .size(190.dp)
                    .scale(pulse)
                    .alpha(glow),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(180.dp)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    Color(0xFF9D7BFF),
                                    Color(0xFF4D68FF),
                                    Color.Transparent
                                )
                            ),
                            CircleShape
                        )
                )

                Box(
                    modifier = Modifier
                        .size(112.dp)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    Color(0xFFB9A4FF),
                                    Color(0xFF4A8DFF),
                                    Color(0xFF1CDAE8)
                                )
                            ),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "F",
                        color = Color.White,
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Light
                    )
                }
            }

            Text(
                status.uppercase(),
                color = Color(0xFFB9C8FF),
                fontSize = 13.sp,
                letterSpacing = 3.sp
            )

            Spacer(Modifier.height(24.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = Color(0x332D3A70)
            ) {
                Column(Modifier.padding(17.dp)) {
                    Text(
                        "YOU SAID",
                        color = Color(0xFF9EAFFF),
                        fontSize = 11.sp,
                        letterSpacing = 2.sp
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        transcript.ifBlank { "I'm listening..." },
                        color = Color.White,
                        fontSize = 17.sp
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                shape = RoundedCornerShape(22.dp),
                color = Color(0x332D3A70)
            ) {
                Column(Modifier.padding(17.dp)) {
                    Text(
                        "FRIDAY",
                        color = Color(0xFF9EAFFF),
                        fontSize = 11.sp,
                        letterSpacing = 2.sp
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        answer.ifBlank { "Your response will appear here..." },
                        color = Color.White,
                        fontSize = 16.sp
                    )
                }
            }

            Spacer(Modifier.height(22.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Button(
                    onClick = onStop,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF713A70)
                    )
                ) {
                    Text("STOP")
                }

                Button(
                    onClick = onSpeakAgain,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF394A9C)
                    )
                ) {
                    Text("SPEAK")
                }

                Button(
                    onClick = onClose,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF303348)
                    )
                ) {
                    Text("CLOSE")
                }
            }
        }
    }
}