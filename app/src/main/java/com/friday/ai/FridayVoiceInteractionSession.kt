package com.friday.ai

import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.WindowManager

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.draw.clip
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.View
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "FridaySession"

// Production ke liye BuildConfig.FRIDAY_API_URL aur BuildConfig.FRIDAY_API_KEY use karein
//private const val FRIDAY_API_URL = "https://your-production-domain.com"
//private const val FRIDAY_API_KEY = "YOUR_SECURE_API_KEY"
//private const val FRIDAY_API_URL = "http://127.0.0.1:8000/agent"
//private const val FRIDAY_API_KEY = ""
//private const val CONNECT_TIMEOUT_MS = 10_000
//private const val READ_TIMEOUT_MS = 120_000
private const val TTS_UTTERANCE_PREFIX = "friday_reply_"
private const val TTS_SAFE_CHUNK_SIZE = 3500

class FridayVoiceInteractionSession(
    private val appContext: Context
) : VoiceInteractionSession(appContext) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val requestGeneration = AtomicLong(0L)

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private var lastUtteranceId: String? = null

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    private var requestFuture: Future<*>? = null

    @Volatile
    private var sessionVisible = false

    @Volatile
    private var destroyed = false

    private var transcript by mutableStateOf("")
    private var answer by mutableStateOf("")
    private var status by mutableStateOf("Ready")
    private var listening by mutableStateOf(false)
    private var speaking by mutableStateOf(false)

    private val sessionOwner = SessionOwner { closeSession() }
    private var composeView: ComposeView? = null

    init {
        initializeTextToSpeech()
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Voice interaction session created")
        setUiEnabled(true)
    }


    private fun configureAssistantWindow() {
        val dialog = getWindow() ?: return
        val window = dialog.window ?: return

        val heightPx = (
                430 * appContext.resources.displayMetrics.density
                ).toInt()

        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnCancelListener {
            if (sessionVisible && !destroyed) {
                closeSession()
            }
        }

        window.setBackgroundDrawable(
            ColorDrawable(android.graphics.Color.TRANSPARENT)
        )

        // Panel ke bahar ke touches underlying system/apps tak jaane do.
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        )

        window.clearFlags(
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
        )

        val params = window.attributes.apply {
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = heightPx
            gravity = Gravity.BOTTOM
        }

        window.attributes = params
        window.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            heightPx
        )
    }


    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)

        // Sirf assistant window ka area touchable rahe.
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME
    }


    override fun onCreateContentView(): View {
        Log.d(TAG, "Creating Compose content view")

        val view = ComposeView(appContext).apply {
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnDetachedFromWindow
            )
        }

        // Compose crash se bachne ke liye teeno owners zaroori hain
        view.setViewTreeLifecycleOwner(sessionOwner)
        view.setViewTreeSavedStateRegistryOwner(sessionOwner)
        view.setViewTreeOnBackPressedDispatcherOwner(sessionOwner)
        sessionOwner.moveToResumed()

        view.setContent {
            AuroraAssistantScreen(
                transcript = transcript,
                answer = answer,
                status = status,
                isActive = listening || speaking,
                onStop = { stopEverything() },
                onSpeakAgain = { startListening() },
                onClose = { closeSession() }
            )
        }

        composeView = view
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        Log.w(TAG, "CALLBACK: onShow")
        super.onShow(args, showFlags)
        if (destroyed) return

        sessionVisible = true
        configureAssistantWindow()
        sessionOwner.moveToResumed()

        transcript = ""
        answer = ""
        status = "Listening"

        Log.d(TAG, "Session shown; flags=$showFlags")
        startListening()
    }

    override fun onCloseSystemDialogs() {
        Log.w(TAG, "CALLBACK: onCloseSystemDialogs")
    }

    override fun onHide() {
        Log.w(TAG, "CALLBACK: onHide")
        sessionVisible = false
        stopEverything()
        sessionOwner.moveToCreated()
        super.onHide()
    }


    override fun onDestroy() {
        Log.d(TAG, "Session destroyed")
        destroyed = true
        sessionVisible = false
        stopEverything()

        try {
            tts?.stop()
            tts?.shutdown()
        } catch (error: Exception) {
            Log.w(TAG, "TTS shutdown failed", error)
        }
        tts = null
        ttsReady = false

        networkExecutor.shutdownNow()
        sessionOwner.destroy()
        composeView = null
        super.onDestroy()
    }

    private fun initializeTextToSpeech() {
        try {
            tts = TextToSpeech(appContext) { result ->
                mainHandler.post {
                    if (destroyed) return@post

                    if (result != TextToSpeech.SUCCESS) {
                        ttsReady = false
                        Log.e(TAG, "TextToSpeech initialization failed: $result")
                        if (sessionVisible) status = "Speech unavailable"
                        return@post
                    }

                    val engine = tts ?: return@post
                    val hindiResult = engine.setLanguage(Locale("hi", "IN"))
                    if (hindiResult == TextToSpeech.LANG_MISSING_DATA ||
                        hindiResult == TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        engine.setLanguage(Locale.US)
                    }

                    engine.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                mainHandler.post {
                                    if (!destroyed && sessionVisible) {
                                        speaking = true
                                        status = "Speaking"
                                    }
                                }
                            }

                            override fun onDone(utteranceId: String?) {
                                mainHandler.post {
                                    if (!destroyed && sessionVisible && utteranceId == lastUtteranceId) {
                                        speaking = false
                                        status = "Ready"
                                    }
                                }
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                mainHandler.post {
                                    if (!destroyed && sessionVisible) {
                                        speaking = false
                                        status = "Speech error"
                                    }
                                }
                            }

                            override fun onError(utteranceId: String?, errorCode: Int) {
                                mainHandler.post {
                                    if (!destroyed && sessionVisible) {
                                        speaking = false
                                        status = "Speech error ($errorCode)"
                                    }
                                }
                            }
                        }
                    )
                    ttsReady = true
                    val queued = pendingSpeech
                    pendingSpeech = null
                    if (!queued.isNullOrBlank() && sessionVisible) {
                        speakReply(queued)
                    }
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "Unable to create TextToSpeech", error)
            ttsReady = false
        }
    }
    private fun startListening() {
        mainHandler.post {
            if (destroyed || !sessionVisible) return@post
            stopEverything()
            val permissionGranted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!permissionGranted) {
                listening = false
                status = "Microphone permission needed"
                answer = "Open the Friday app and allow microphone permission, then try again."
                return@post
            }
            val externalRecognizer =
                AssistantHelper.findExternalRecognitionService(appContext)
            if (!SpeechRecognizer.isRecognitionAvailable(appContext) &&
                externalRecognizer == null
            ) {
                listening = false
                status = "Speech recognition unavailable"
                answer = "No speech recognition service is available on this device."
                return@post
            }
            try {
                val speech =
                    AssistantHelper.createSpeechRecognizerAvoidingSelf(appContext)
                recognizer = speech
                speech.setRecognitionListener(
                    object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            if (!isCurrentSession()) return
                            listening = true
                            status = "Listening"
                        }
                        override fun onBeginningOfSpeech() {
                            if (!isCurrentSession()) return
                            listening = true
                            status = "Listening"
                        }
                        override fun onRmsChanged(rmsdB: Float) = Unit
                        override fun onBufferReceived(buffer: ByteArray?) = Unit
                        override fun onEndOfSpeech() {
                            if (!isCurrentSession()) return
                            listening = false
                            status = "Processing speech"
                        }
                        override fun onError(error: Int) {
                            if (!isCurrentSession()) return
                            listening = false
                            status = mapSpeechError(error)
                            Log.w(TAG, "Speech recognition error: $error")
                        }
                        override fun onResults(results: Bundle?) {
                            if (!isCurrentSession()) return
                            listening = false
                            val spokenText = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                .orEmpty()
                                .trim()
                            transcript = spokenText
                            if (spokenText.isNotEmpty()) {
                                sendToFriday(spokenText)
                            } else {
                                status = "Didn't catch that"
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            if (!isCurrentSession()) return
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                            if (!partial.isNullOrBlank()) {
                                transcript = partial
                            }
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    }
                )
                val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
// Hindi + English mixed support ke liye hi-IN best kaam karta hai
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                speech.startListening(speechIntent)
                listening = true
                status = "Listening"
            } catch (error: Exception) {
                listening = false
                status = "Could not start microphone"
                Log.e(TAG, "Speech recognition start failed", error)
                stopRecognitionOnly()
            }
        }
    }
    private fun mapSpeechError(error: Int): String {
        return when (error) {
            SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard"
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error"
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            else -> "Recognition error ($error)"
        }
    }
    private fun sendToFriday(question: String) {
        if (destroyed || !sessionVisible || question.isBlank()) return
        cancelNetworkRequest()
        val generation = requestGeneration.incrementAndGet()
        status = "Thinking..."
        answer = ""
        requestFuture = try {
            networkExecutor.submit {
                var connection: HttpURLConnection? = null
                try {
                    connection = (URL(ApiConfig.FRIDAY_API_URL).openConnection()
                            as HttpURLConnection).apply {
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

                    activeConnection = connection
                    val requestBody = JSONObject()
                        .put("message", question)
                        .toString()
                        .toByteArray(Charsets.UTF_8)
                    connection.outputStream.use { output ->
                        output.write(requestBody)
                        output.flush()
                    }
                    val responseCode = connection.responseCode
                    val responseStream = if (responseCode in 200..299) {
                        connection.inputStream
                    } else {
                        connection.errorStream
                    }
                    val responseBody = responseStream?.bufferedReader(
                        Charsets.UTF_8
                    )?.use { it.readText() }.orEmpty()
                    if (responseCode !in 200..299) {
                        throw IOException(
                            "Backend returned HTTP $responseCode: ${responseBody.take(500)}"
                        )
                    }
                    val json = JSONObject(responseBody)
                    val reply = json.optString("reply").trim()
                    if (reply.isBlank()) {
                        throw IOException("Backend response did not contain a valid 'reply' field.")
                    }
                    mainHandler.post {
                        if (isCurrentRequest(generation)) {
                            answer = reply
                            speakReply(reply)
                        }
                    }
                } catch (error: Exception) {
                    if (generation == requestGeneration.get() && !destroyed) {
                        Log.e(TAG, "Agent request failed", error)
                        mainHandler.post {
                            if (isCurrentRequest(generation)) {
                                status = "Connection failed"
                                answer = "I couldn't reach Friday right now. Please check your internet and try again."
                            }
                        }
                    }
                } finally {
                    try {
                        connection?.disconnect()
                    } catch (_: Exception) {
                    }
                    if (activeConnection === connection) {
                        activeConnection = null
                    }
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "Could not schedule backend request", error)
            status = "Backend unavailable"
            answer = "Friday's request could not be started."
            null
        }
    }
    private fun speakReply(text: String) {
        if (destroyed || !sessionVisible || text.isBlank()) return

        if (!ttsReady || tts == null) {
            pendingSpeech = text
            status = "Preparing voice..."
            return
        }

        val engine = tts ?: return
        val maxLen = minOf(TextToSpeech.getMaxSpeechInputLength(), TTS_SAFE_CHUNK_SIZE)
        val chunks: List<String> = splitTextIntoChunks(text, maxLen)

        if (chunks.isEmpty()) return

        speaking = true
        status = "Speaking"

        try {
            for (index in chunks.indices) {
                val chunk = chunks[index]
                val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val utteranceId = "$TTS_UTTERANCE_PREFIX$index"
                if (index == chunks.lastIndex) {
                    lastUtteranceId = utteranceId
                }

                val result = engine.speak(chunk, queueMode, null, utteranceId)
                if (result == TextToSpeech.ERROR) {
                    speaking = false
                    status = "Speech error"
                    Log.e(TAG, "TextToSpeech speak() returned ERROR at chunk $index")
                    return
                }
            }
        } catch (error: Exception) {
            speaking = false
            status = "Speech error"
            Log.e(TAG, "TextToSpeech speak failed", error)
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

    private fun stopRecognitionOnly() {
        listening = false
        val current = recognizer
        recognizer = null
        if (current != null) {
            try {
                current.cancel()
            } catch (error: Exception) {
                Log.w(TAG, "Speech recognizer cancel failed", error)
            }
            try {
                current.destroy()
            } catch (error: Exception) {
                Log.w(TAG, "Speech recognizer destroy failed", error)
            }
        }
    }
    private fun cancelNetworkRequest() {
        requestGeneration.incrementAndGet()
        try {
            activeConnection?.disconnect()
        } catch (error: Exception) {
            Log.w(TAG, "Connection disconnect failed", error)
        }
        activeConnection = null
        requestFuture?.cancel(true)
        requestFuture = null
    }
    private fun stopEverything() {
        stopRecognitionOnly()
        cancelNetworkRequest()
        pendingSpeech = null
        speaking = false
        lastUtteranceId = null
        try {
            tts?.stop()
        } catch (error: Exception) {
            Log.w(TAG, "TTS stop failed", error)
        }
        if (!destroyed && sessionVisible) {
            status = "Stopped"
        }
    }
    private fun closeSession() {
        stopEverything()
        hide()
    }
    private fun isCurrentSession(): Boolean {
        return !destroyed && sessionVisible
    }
    private fun isCurrentRequest(generation: Long): Boolean {
        return !destroyed &&
                sessionVisible &&
                generation == requestGeneration.get()
    }
}
private class SessionOwner(
    private val onBackPress: () -> Unit
) : SavedStateRegistryOwner, OnBackPressedDispatcherOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val onBackPressedDispatcher = OnBackPressedDispatcher { onBackPress() }
    override val lifecycle: Lifecycle
        get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry
    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }
    fun moveToResumed() {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
    }
    fun moveToCreated() {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }
    }
    fun destroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
    }
}

@Composable
private fun AuroraAssistantScreen(
    transcript: String,
    answer: String,
    status: String,
    isActive: Boolean,
    onStop: () -> Unit,
    onSpeakAgain: () -> Unit,
    onClose: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "aurora")

    val animatedPulse by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.10f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbPulse"
    )

    val animatedGlow by infinite.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbGlow"
    )

    val pulse = if (isActive) animatedPulse else 1f
    val glow = if (isActive) animatedGlow else 0.7f

    val panelColor = Color(0xFF10132D)
    val accentColor = Color(0xFF9EAFFF)

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 430.dp),
            shape = RoundedCornerShape(
                topStart = 30.dp,
                topEnd = 30.dp,
                bottomStart = 0.dp,
                bottomEnd = 0.dp
            ),
            color = panelColor
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Drag handle
                Box(
                    modifier = Modifier
                        .size(width = 38.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF777A98))
                )

                Spacer(Modifier.height(14.dp))

                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "FRIDAY",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 3.sp
                    )

                    Text(
                        text = "AI ASSISTANT",
                        color = accentColor,
                        fontSize = 10.sp,
                        letterSpacing = 2.sp
                    )
                }

                Spacer(Modifier.height(12.dp))

                // Aurora orb
                Box(
                    modifier = Modifier
                        .size(112.dp)
                        .scale(pulse)
                        .alpha(glow),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(108.dp)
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
                            .size(68.dp)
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
                            text = "F",
                            color = Color.White,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Light
                        )
                    }
                }

                Text(
                    text = status.uppercase(Locale.getDefault()),
                    color = accentColor,
                    fontSize = 12.sp,
                    letterSpacing = 2.sp
                )

                Spacer(Modifier.height(14.dp))

                // User transcript
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(17.dp),
                    color = Color(0xFF1C2044)
                ) {
                    Column(Modifier.padding(13.dp)) {
                        Text(
                            text = "YOU SAID",
                            color = accentColor,
                            fontSize = 10.sp,
                            letterSpacing = 2.sp
                        )

                        Spacer(Modifier.height(5.dp))

                        Text(
                            text = transcript.ifBlank {
                                "I'm listening..."
                            },
                            color = Color.White,
                            fontSize = 15.sp,
                            maxLines = 2
                        )
                    }
                }

                Spacer(Modifier.height(9.dp))

                // Friday response
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(17.dp),
                    color = Color(0xFF1C2044)
                ) {
                    Column(Modifier.padding(13.dp)) {
                        Text(
                            text = "FRIDAY",
                            color = accentColor,
                            fontSize = 10.sp,
                            letterSpacing = 2.sp
                        )

                        Spacer(Modifier.height(5.dp))

                        Text(
                            text = answer.ifBlank {
                                "Your response will appear here..."
                            },
                            color = Color.White,
                            fontSize = 15.sp,
                            maxLines = 4
                        )
                    }
                }

                Spacer(Modifier.height(13.dp))

                // Controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onStop,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF713A70)
                        )
                    ) {
                        Text("STOP", fontSize = 12.sp)
                    }

                    Button(
                        onClick = onSpeakAgain,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF394A9C)
                        )
                    ) {
                        Text("SPEAK", fontSize = 12.sp)
                    }
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
