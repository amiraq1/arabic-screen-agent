package com.aledari.arabicscreenagent.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Push-to-talk Android SpeechRecognizer client.
 * - Starts listening strictly when triggered by button tap (no background/continuous listening).
 * - Creates a fresh recognizer per session and destroys it immediately on finish/cancel/error.
 * - Does not save any audio files or buffers.
 */
class AndroidSpeechCommandClient(
    private val context: Context
) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var listening: Boolean = false

    fun isListening(): Boolean = listening

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening(
        onStatusArabic: (String) -> Unit,
        onResult: (VoiceProcessResult) -> Unit,
        onPartialTranscript: (String) -> Unit = {}
    ) {
        if (!isAvailable()) {
            onResult(
                VoiceProcessResult.Failure(
                    "خدمة التعرف على الكلام غير متوفرة أو غير مفعّلة في هذا الهاتف؛ لم يُنفّذ أي إجراء."
                )
            )
            return
        }

        destroyInternal()
        listening = true
        onStatusArabic("جاري تجهيز الميكروفون... (لا تُحفظ التسجيلات الصوتية)")

        val instance = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }
            .getOrElse {
                listening = false
                onResult(
                    VoiceProcessResult.Failure(
                        "تعذر تجهيز خدمة التعرف على الكلام في هذا الهاتف؛ لم يُنفّذ أي إجراء."
                    )
                )
                return
            }
        recognizer = instance
        instance.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!isCurrentSession(instance)) return
                onStatusArabic("تحدث الآن بأمرك العربي... (اضغط مجدداً لإلغاء الاستماع)")
            }

            override fun onBeginningOfSpeech() {
                if (!isCurrentSession(instance)) return
                onStatusArabic("جاري الاستماع لأمرك الصوتي...")
            }

            override fun onRmsChanged(rmsdB: Float) = Unit

            // Audio buffers are intentionally never stored or written to disk.
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (!isCurrentSession(instance)) return
                onStatusArabic("انتهى الكلام؛ جاري تحويل الصوت إلى نص...")
            }

            override fun onError(error: Int) {
                if (!isCurrentSession(instance)) return
                destroyInternal()
                onResult(VoiceCommandProcessor.mapRecognizerError(error))
            }

            override fun onResults(results: Bundle?) {
                if (!isCurrentSession(instance)) return
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                destroyInternal()
                onResult(VoiceCommandProcessor.processRecognitionMatches(matches))
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (!isCurrentSession(instance)) return
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val transcript = VoiceCommandProcessor.firstUsableTranscript(matches).take(MAX_PREVIEW_LENGTH)
                if (transcript.isNotBlank()) onPartialTranscript(transcript)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }

        runCatching {
            instance.startListening(intent)
        }.onFailure {
            destroyInternal()
            onResult(
                VoiceProcessResult.Failure(
                    "تعذر بدء خدمة التعرف على الكلام؛ لم يُنفّذ أي إجراء."
                )
            )
        }
    }

    fun cancelListening() {
        destroyInternal()
    }

    private fun isCurrentSession(instance: SpeechRecognizer): Boolean =
        listening && recognizer === instance

    private fun destroyInternal() {
        listening = false
        val current = recognizer ?: return
        recognizer = null
        runCatching { current.cancel() }
        runCatching { current.destroy() }
    }

    companion object {
        private const val MAX_PREVIEW_LENGTH = 300
    }
}
