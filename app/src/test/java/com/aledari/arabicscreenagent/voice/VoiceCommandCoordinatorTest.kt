package com.aledari.arabicscreenagent.voice

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandCoordinatorTest {

    @Test
    fun `recognized speech displays transcript and executes task immediately without confirmation`() {
        val events = mutableListOf<String>()
        var startedTask = ""

        val coordinator = VoiceCommandCoordinator(
            displayRecognizedText = { text -> events += "display:$text" },
            startTaskDirect = { text ->
                events += "start:$text"
                startedTask = text
            },
            reportFailure = { events += "fail:$it" }
        )

        val result = coordinator.handleMatches(listOf("   افتح   خرائط Google وابحث عن أقرب صيدلية  "))
        assertTrue(result is VoiceProcessResult.LaunchTask)
        assertEquals("افتح خرائط Google وابحث عن أقرب صيدلية", startedTask)
        assertEquals(
            listOf(
                "display:افتح خرائط Google وابحث عن أقرب صيدلية",
                "start:افتح خرائط Google وابحث عن أقرب صيدلية"
            ),
            events
        )
    }

    @Test
    fun `empty or whitespace speech executes nothing and reports clear Arabic reason`() {
        var started = false
        var reportedReason = ""

        val coordinator = VoiceCommandCoordinator(
            displayRecognizedText = {},
            startTaskDirect = { started = true },
            reportFailure = { reportedReason = it }
        )

        val emptyRes = coordinator.handleMatches(listOf("", "   "))
        assertTrue(emptyRes is VoiceProcessResult.Failure)
        assertFalse(started)
        assertTrue(reportedReason.contains("فارغ") || reportedReason.contains("لم يُلتقط"))

        val nullRes = coordinator.handleMatches(null)
        assertTrue(nullRes is VoiceProcessResult.Failure)
        assertFalse(started)
    }

    @Test
    fun `speech recognition errors never trigger execution and explain cause clearly`() {
        var startCount = 0
        val messages = mutableListOf<String>()

        val coordinator = VoiceCommandCoordinator(
            displayRecognizedText = {},
            startTaskDirect = { startCount++ },
            reportFailure = { messages += it }
        )

        val codes = listOf(
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
        )
        codes.forEach { code ->
            val res = coordinator.handleRecognizerError(code)
            assertTrue("Expected failure for error $code", res is VoiceProcessResult.Failure)
        }

        assertEquals(0, startCount)
        assertEquals(codes.size, messages.size)
        assertTrue(messages.all { it.contains("لم يُنفّذ") || it.contains("صلاحية") || it.contains("لغة") })
    }
}
