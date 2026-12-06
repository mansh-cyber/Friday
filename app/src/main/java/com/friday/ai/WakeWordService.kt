package com.friday.ai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class WakeWordService : Service() {

    companion object {
        private const val TAG = "FridayWakeWord"
        const val ACTION_STOP = "com.friday.ai.STOP_WAKE_WORD"

        private const val CHANNEL_ID = "friday_wake_channel"
        private const val NOTIFICATION_ID = 7001
        private const val SAMPLE_RATE = 16000
    }

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var audioRecord: AudioRecord? = null

    private var worker: Thread? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        if (intent?.action == ACTION_STOP) {
            stopListening()
            stopSelf()
            return START_NOT_STICKY
        }

        if (running.get()) {
            return START_NOT_STICKY
        }

        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO permission missing; stopping service")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification("Listening for Hey Friday"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )

            running.set(true)
            startWakeWordEngine()
        } catch (error: Exception) {
            Log.e(TAG, "Failed to start foreground wake service", error)
            running.set(false)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun startWakeWordEngine() {
        worker = thread(
            name = "FridayWakeWord",
            isDaemon = false
        ) {
            var spotter: KeywordSpotter? = null
            var stream: OnlineStream? = null
            var recorder: AudioRecord? = null
            var wakeDetected = false

            try {
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    return@thread
                }

                val model = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = "kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                        decoder = "kws/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                        joiner = "kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                    ),
                    tokens = "kws/tokens.txt",
                    numThreads = 4,
                    provider = "cpu",
                    modelType = "zipformer2"
                )

                val config = KeywordSpotterConfig(
                    featConfig = FeatureConfig(
                        sampleRate = SAMPLE_RATE,
                        featureDim = 80
                    ),
                    modelConfig = model,
                    keywordsFile = "kws/keywords.txt",
                    keywordsScore = 1.5f,
                    keywordsThreshold = 0.15f
                )

                spotter = KeywordSpotter(
                    assetManager = assets,
                    config = config
                )

                stream = spotter.createStream()

                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )

                check(minBuffer > 0) {
                    "Invalid AudioRecord buffer size: $minBuffer"
                }

                val bufferBytes = maxOf(minBuffer * 2, SAMPLE_RATE * 2)

                recorder = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()

                check(recorder.state == AudioRecord.STATE_INITIALIZED) {
                    "Microphone initialization failed"
                }

                audioRecord = recorder
                recorder.startRecording()

                val shortBuffer = ShortArray(1600)

                while (running.get()) {
                    val count = recorder.read(shortBuffer, 0, shortBuffer.size)
                    if (count <= 0) continue

                    val samples = FloatArray(count) {
                        ((shortBuffer[it] / 32768.0f) * 1.5f).coerceIn(-1.0f, 1.0f)
                    }

                    stream.acceptWaveform(samples, SAMPLE_RATE)

                    while (running.get() && spotter.isReady(stream)) {
                        spotter.decode(stream)

                        val detected = spotter.getResult(stream).keyword
                        if (detected.isNotBlank()) {
                            Log.d(TAG, "KWS detected keyword: $detected")
                        }

                        val normalized = detected
                            .uppercase(Locale.ROOT)
                            .replace("_", " ")
                            .trim()

                        if (normalized.contains("HEY") && normalized.contains("FRIDAY")) {
                            wakeDetected = true
                            running.set(false)
                            spotter.reset(stream)
                            break
                        }
                    }
                }
            } catch (error: Exception) {
                Log.e(TAG, "Wake engine failed", error)
            } finally {
                running.set(false)

                // Mic ko sabse pehle release karein taaki SpeechRecognizer ko mic free mile
                try {
                    recorder?.let {
                        if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            it.stop()
                        }
                        it.release()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "AudioRecord release warning", e)
                }
                audioRecord = null

                try {
                    stream?.release()
                } catch (error: Exception) {
                    Log.e(TAG, "Stream release failed", error)
                }

                try {
                    spotter?.release()
                } catch (error: Exception) {
                    Log.e(TAG, "KeywordSpotter release failed", error)
                }

                // Mic aur model release hone ke baad hi assistant session trigger karein
                if (wakeDetected) {
                    mainHandler.post {
                        onWakeWordDetected()
                    }
                } else {
                    mainHandler.post {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun onWakeWordDetected() {
        Log.d(TAG, "HEY FRIDAY DETECTED - Triggering VoiceInteractionService")

        val wakeIntent = Intent(FridayVoiceInteractionService.ACTION_WAKE_WORD)
            .setPackage(packageName)

        sendBroadcast(wakeIntent)

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopListening() {
        running.set(false)
        try {
            audioRecord?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    it.stop()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, WakeWordService::class.java).apply {
            action = ACTION_STOP
        }

        val stopPendingIntent = PendingIntent.getService(
            this,
            11,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            12,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Friday is active")
            .setContentText(text)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop listening",
                stopPendingIntent
            )
            .build()
    }
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Friday Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notification for Friday background wake word"
            }
            getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(channel)
        }
    }
    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }
}