package com.friday.ai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat

class FridayRecognitionService : RecognitionService() {

    companion object {
        private const val TAG = "FridayRecognition"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var delegateRecognizer: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        mainHandler.post {
            cleanupDelegate()

            val micGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (!micGranted) {
                try {
                    listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                } catch (_: RemoteException) {
                }
                return@post
            }

            val externalComponent = AssistantHelper.findExternalRecognitionService(this)
            if (externalComponent == null) {
                try {
                    listener.error(SpeechRecognizer.ERROR_CLIENT)
                } catch (_: RemoteException) {
                }
                return@post
            }

            try {
                val recognizer = SpeechRecognizer.createSpeechRecognizer(this, externalComponent)
                delegateRecognizer = recognizer
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        try {
                            listener.readyForSpeech(params ?: Bundle())
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onBeginningOfSpeech() {
                        try {
                            listener.beginningOfSpeech()
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        try {
                            listener.rmsChanged(rmsdB)
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {
                        if (buffer == null) return
                        try {
                            listener.bufferReceived(buffer)
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onEndOfSpeech() {
                        try {
                            listener.endOfSpeech()
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onError(error: Int) {
                        try {
                            listener.error(error)
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        try {
                            listener.results(results ?: Bundle())
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        try {
                            listener.partialResults(partialResults ?: Bundle())
                        } catch (_: RemoteException) {
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                recognizer.startListening(recognizerIntent)
            } catch (error: Exception) {
                Log.e(TAG, "Failed to delegate recognition", error)
                try {
                    listener.error(SpeechRecognizer.ERROR_CLIENT)
                } catch (_: RemoteException) {
                }
            }
        }
    }

    override fun onCancel(listener: Callback) {
        mainHandler.post {
            try {
                delegateRecognizer?.cancel()
            } catch (_: Exception) {
            }
            cleanupDelegate()
        }
    }

    override fun onStopListening(listener: Callback) {
        mainHandler.post {
            try {
                delegateRecognizer?.stopListening()
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        mainHandler.post {
            cleanupDelegate()
        }
        super.onDestroy()
    }

    private fun cleanupDelegate() {
        try {
            delegateRecognizer?.destroy()
        } catch (_: Exception) {
        }
        delegateRecognizer = null
    }
}
