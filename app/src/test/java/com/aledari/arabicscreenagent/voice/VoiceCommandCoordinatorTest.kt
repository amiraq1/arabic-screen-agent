package com.aledari.arabicscreenagent.voice

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandCoordinatorTest {

    @Test
    fun `partial transcript uses first usable match and normalizes whitespace`() {
        val transcript = VoiceCommandProcessor.firstUsableTranscript(
            listOf("", "   افتح\n   خرائط Google وابحث  ")
        )

        assertEquals("افتح خرائط Google وابحث", transcript)
    }

    @Test
    fun `recognition log entry contains no transcript content`() {
        val privateTranscript = "VOICE_SECRET_4921"

        val logEntry = VoiceCommandProcessor.safeRecognitionLogEntry()

        assertFalse(logEntry.contains(privateTranscript))
        assertTrue(logEntry.contains("لم يُحفظ محتواه"))
    }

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
    fun `partial transcript never starts a task and final result alone executes directly`() {
        val events = mutableListOf<String>()
        val startedTasks = mutableListOf<String>()
        val coordinator = VoiceCommandCoordinator(
            displayRecognizedText = { events += "final:$it" },
            startTaskDirect = {
                events += "start:$it"
                startedTasks += it
            },
            reportFailure = { events += "fail:$it" },
            displayPartialTranscript = { events += "partial:$it" }
        )

        val partial = coordinator.handlePartialTranscript("  افتح خرائط Google  ")
        assertEquals("افتح خرائط Google", partial)
        assertTrue(startedTasks.isEmpty())
        assertEquals(listOf("partial:افتح خرائط Google"), events)

        val final = coordinator.handleMatches(listOf("افتح خرائط Google وابحث عن صيدلية"))
        assertTrue(final is VoiceProcessResult.LaunchTask)
        assertEquals(listOf("افتح خرائط Google وابحث عن صيدلية"), startedTasks)
        assertEquals(
            listOf(
                "partial:افتح خرائط Google",
                "final:افتح خرائط Google وابحث عن صيدلية",
                "start:افتح خرائط Google وابحث عن صيدلية"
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
        assertEquals(VoiceCommandProcessor.GENERIC_FAILURE_MESSAGE, reportedReason)

        val nullRes = coordinator.handleMatches(null)
        assertTrue(nullRes is VoiceProcessResult.Failure)
        assertFalse(started)
    }

    @Test
    fun `speech recognition errors never trigger execution and report generic wording`() {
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
        assertTrue(messages.all { it == VoiceCommandProcessor.GENERIC_FAILURE_MESSAGE })
        assertTrue(messages.none { it.contains("PRIVATE_TRANSCRIPT") })
    }

    @Test
    fun `arbitrary failure details are replaced with generic text`() {
        val sensitiveFailure = "SCREEN_SECRET_8721 VOICE_SECRET_4921 TYPED_SECRET_3946"
        var displayedFailure = ""
        val coordinator = VoiceCommandCoordinator(
            displayRecognizedText = {},
            startTaskDirect = {},
            reportFailure = { displayedFailure = it }
        )

        coordinator.dispatch(VoiceProcessResult.Failure(sensitiveFailure))

        assertEquals(VoiceCommandProcessor.GENERIC_FAILURE_MESSAGE, displayedFailure)
        assertFalse(displayedFailure.contains("SCREEN_SECRET"))
        assertFalse(displayedFailure.contains("VOICE_SECRET"))
        assertFalse(displayedFailure.contains("TYPED_SECRET"))
    }
}
