package com.aledari.arabicscreenagent.voice

import android.speech.SpeechRecognizer

sealed class VoiceProcessResult {
    data class LaunchTask(val transcript: String) : VoiceProcessResult()
    data class Failure(val reasonArabic: String, val errorCode: Int? = null) : VoiceProcessResult()
}

/**
 * Pure JVM-testable voice command processor and speech error mapper.
 * Ensures empty or failed transcripts never trigger automation and returns clear Arabic reasons.
 */
object VoiceCommandProcessor {

    const val GENERIC_FAILURE_MESSAGE =
        "تعذر تنفيذ الأمر الصوتي؛ لم يُنفّذ أي إجراء. تحقق من الميكروفون أو خدمة التعرف ثم أعد المحاولة."

    private val whitespaceRegex = Regex("""\s+""")

    fun safeRecognitionLogEntry(): String = "تم التعرف على أمر صوتي؛ لم يُحفظ محتواه في السجل."

    fun normalizeTranscript(raw: String?): String =
        raw?.trim()?.replace(whitespaceRegex, " ").orEmpty()

    fun firstUsableTranscript(matches: List<String>?): String =
        matches?.firstOrNull { it.isNotBlank() }?.let(::normalizeTranscript).orEmpty()

    fun processRecognitionMatches(matches: List<String>?): VoiceProcessResult {
        val candidate = firstUsableTranscript(matches)

        if (candidate.isBlank()) {
            return VoiceProcessResult.Failure(
                reasonArabic = "لم يُلتقط كلام واضح أو كان النص فارغاً؛ لم يُنفّذ أي إجراء."
            )
        }
        return VoiceProcessResult.LaunchTask(candidate)
    }

    fun mapRecognizerError(errorCode: Int): VoiceProcessResult.Failure {
        val message = when (errorCode) {
            SpeechRecognizer.ERROR_NO_MATCH ->
                "لم يتم التعرف على كلام واضح. تحدث بوضوح ثم أعد الضغط على زر الميكروفون؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                "انتهت مهلة انتظار الصوت دون سماع أمر؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_AUDIO ->
                "تعذر التقاط الصوت من الميكروفون؛ تأكد من عدم استخدامه في تطبيق آخر؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                "صلاحية الميكروفون (RECORD_AUDIO) مطلوبة للاستماع؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "تعذر الاتصال بخدمة التعرف على الكلام بالهاتف (قد تتطلب خدمة التعرف اتصالاً بالإنترنت)؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_SERVER ->
                "حدث خطأ مؤقت لدى خدمة التعرف على الكلام؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                "لغة التعرف العربية غير مدعومة أو غير متوفرة حالياً في خدمة الصوت بالهاتف؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                "خدمة التعرف على الكلام مشغولة حالياً؛ حاول بعد لحظة؛ لم يُنفّذ أي إجراء."
            SpeechRecognizer.ERROR_CLIENT ->
                "تعذر تشغيل خدمة التعرف على الكلام (ERROR_CLIENT)؛ حاول مرة أخرى؛ لم يُنفّذ أي إجراء."
            else ->
                "فشل التعرف على الكلام (رمز $errorCode)؛ لم يُنفّذ أي إجراء."
        }
        return VoiceProcessResult.Failure(reasonArabic = message, errorCode = errorCode)
    }
}

/**
 * Coordinates direct push-to-talk speech recognition output:
 * immediately displays the recognized text and executes the task on valid speech,
 * or reports a clear reason without executing anything on empty/failed results.
 */
class VoiceCommandCoordinator(
    private val displayRecognizedText: (String) -> Unit,
    private val startTaskDirect: (String) -> Unit,
    private val reportFailure: (String) -> Unit,
    private val displayPartialTranscript: (String) -> Unit = {}
) {
    /** Partial recognition is a preview only; it must never dispatch a task. */
    fun handlePartialTranscript(rawTranscript: String): String {
        val transcript = VoiceCommandProcessor.normalizeTranscript(rawTranscript)
        if (transcript.isNotBlank()) displayPartialTranscript(transcript)
        return transcript
    }

    fun handleMatches(matches: List<String>?): VoiceProcessResult =
        dispatch(VoiceCommandProcessor.processRecognitionMatches(matches))

    fun handleRecognizerError(errorCode: Int): VoiceProcessResult =
        dispatch(VoiceCommandProcessor.mapRecognizerError(errorCode))

    fun dispatch(result: VoiceProcessResult): VoiceProcessResult {
        when (result) {
            is VoiceProcessResult.LaunchTask -> {
                displayRecognizedText(result.transcript)
                startTaskDirect(result.transcript)
            }
            is VoiceProcessResult.Failure -> {
                reportFailure(VoiceCommandProcessor.GENERIC_FAILURE_MESSAGE)
            }
        }
        return result
    }
}
