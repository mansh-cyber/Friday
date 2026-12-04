
package com.friday.ai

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import android.content.ComponentName
import android.service.voice.VoiceInteractionService

class WakeWordService : Service() {

    companion object {
        const val ACTION_STOP =
            "com.friday.ai.STOP_WAKE_WORD"

        const val ACTION_WAKE_WORD_DETECTED =
            "com.friday.ai.WAKE_WORD_DETECTED"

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

        if (
            checkSelfPermission(
                android.Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(
                    "Listening for Hey Friday"
                ),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )

            running.set(true)
            startWakeWordEngine()

        } catch (error: Exception) {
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
            var stream: com.k2fsa.sherpa.onnx.OnlineStream? = null
            var recorder: AudioRecord? = null
			var wakeDetected = false

            try {
                // Yahan explicit permission check add karein taaki Lint error khatam ho jaye
                if (
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.RECORD_AUDIO
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    stopSelf()
                    return@thread
                }

                val model = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder =
                            "kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                        decoder =
                            "kws/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                        joiner =
                            "kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                    ),
                    tokens = "kws/tokens.txt",
                    numThreads = 2,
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
                    keywordsScore = 1.0f,
                    keywordsThreshold = 0.25f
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

                val bufferBytes = maxOf(
                    minBuffer * 2,
                    SAMPLE_RATE * 2
                )

                recorder = AudioRecord.Builder()
                    .setAudioSource(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(
                                AudioFormat.CHANNEL_IN_MONO
                            )
                            .setEncoding(
                                AudioFormat.ENCODING_PCM_16BIT
                            )
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()

                check(
                    recorder.state == AudioRecord.STATE_INITIALIZED
                ) {
                    "Microphone initialization failed"
                }

                audioRecord = recorder
                recorder.startRecording()


                val shortBuffer = ShortArray(1600)

                while (running.get()) {

                    val count = recorder.read(
                        shortBuffer,
                        0,
                        shortBuffer.size
                    )

                    if (count <= 0) continue

                    val samples = FloatArray(count) {
                        shortBuffer[it] / 32768.0f
                    }

                    stream.acceptWaveform(
                        samples,
                        SAMPLE_RATE
                    )

                    while (
                        running.get() &&
                        spotter.isReady(stream)
                    ) {

                        spotter.decode(stream)

                        val detected =
                            spotter.getResult(stream).keyword

                       val normalized = detected
                            .uppercase()
                            .replace("_", " ")
                            .trim()
							
							if (
                                normalized.contains("HEY") &&
                                normalized.contains("FRIDAY")
                            ) {
                                wakeDetected = true
                                running.set(false)
                                spotter.reset(stream)
                                break
                            }
                    }
                }

            } catch (error: Exception) {

                android.util.Log.e(
                    "FridayWakeWord",
                    "Wake engine failed",
                    error
                )

            } finally {

                running.set(false)

                try {
                    recorder?.let {
                        if (
                            it.recordingState ==
                            AudioRecord.RECORDSTATE_RECORDING
                        ) {
                            it.stop()
                        }
                        it.release()
                    }
                } catch (_: Exception) {
                }

                audioRecord = null
                stream?.release()
				if (wakeDetected) {
                    mainHandler.post {
                        onWakeWordDetected()
                    }
                }
            }
        }
    }

    private fun onWakeWordDetected() {

        stopForeground(STOP_FOREGROUND_REMOVE)

        val assistantComponent = ComponentName(
            this,
            FridayVoiceInteractionService::class.java
        )

        val isFridayDefaultAssistant =
            VoiceInteractionService.isActiveService(
                this,
                assistantComponent
            )

        if (isFridayDefaultAssistant) {

            val intent = Intent(
                FridayVoiceInteractionService.ACTION_WAKE_WORD
            ).setPackage(packageName)

            sendBroadcast(intent)

        } else {

            val openFriday = Intent(
                this,
                MainActivity::class.java
            ).apply {
                flags =
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

            val pendingIntent = PendingIntent.getActivity(
                this,
                10,
                openFriday,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(
                this,
                CHANNEL_ID
            )
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Friday heard you!")
                .setContentText(
                    "Set Friday as your default assistant to activate hands-free."
                )
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()

            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification)
        }

        stopSelf()
    }

    private fun stopListening() {

        running.set(false)

        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(text: String): Notification {

        val stopIntent = Intent(
            this,
            WakeWordService::class.java
        ).apply {
            action = ACTION_STOP
        }

        val stopPendingIntent = PendingIntent.getService(
            this,
            11,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(
            this,
            CHANNEL_ID
        )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Friday is active")
            .setContentText(text)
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
                description =
                    "Notification for Friday background wake word"
            }

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }
}
