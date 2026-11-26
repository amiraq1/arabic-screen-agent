package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.core.llm.ConnectionTestOutcome
import com.aledari.arabicscreenagent.core.llm.HttpResponseData
import com.aledari.arabicscreenagent.core.llm.HttpTransport
import com.aledari.arabicscreenagent.core.llm.ProviderConnectionTester
import com.aledari.arabicscreenagent.core.llm.ProviderDefaults
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFormValidatorTest {

    @Test
    fun `maskSavedApiKey never exposes full key`() {
        assertEquals("", SettingsFormValidator.maskSavedApiKey(""))
        assertEquals("••••", SettingsFormValidator.maskSavedApiKey("abc123"))

        val longSecret = "sk-secret-key-9876543210"
        val masked = SettingsFormValidator.maskSavedApiKey(longSecret)
        assertEquals("••••3210", masked)
        assertFalse(masked.contains("secret"))
    }

    @Test
    fun `preserves saved key when input left blank unless cleared`() {
        assertEquals(
            "saved-secret",
            SettingsFormValidator.resolveEffectiveApiKey("", "saved-secret", clearSavedRequested = false)
        )
        assertEquals(
            "",
            SettingsFormValidator.resolveEffectiveApiKey("", "saved-secret", clearSavedRequested = true)
        )
        assertEquals(
            "new-secret",
            SettingsFormValidator.resolveEffectiveApiKey("new-secret", "saved-secret", clearSavedRequested = true)
        )
    }

    @Test
    fun `local dry run validates without url model or key`() {
        val result = SettingsFormValidator.validate(
            kind = ProviderKind.LOCAL_DRY_RUN,
            baseUrl = "",
            modelId = "",
            effectiveApiKey = ""
        )
        assertTrue(result is SettingsValidationResult.Valid)
    }

    @Test
    fun `external provider rejects insecure url empty model or missing key and locks OpenRouter host`() {
        val result = SettingsFormValidator.validate(
            kind = ProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "http://insecure.invalid",
            modelId = "",
            effectiveApiKey = ""
        )
        assertTrue(result is SettingsValidationResult.Invalid)
        val invalid = result as SettingsValidationResult.Invalid
        assertNotNull(invalid.baseUrlError)
        assertNotNull(invalid.modelIdError)
        assertNotNull(invalid.apiKeyError)

        val openRouterWrongHost = SettingsFormValidator.validate(
            kind = ProviderKind.OPENROUTER,
            baseUrl = "https://other.invalid/api/v1",
            modelId = "vendor/model",
            effectiveApiKey = "dummy-key"
        )
        assertTrue(openRouterWrongHost is SettingsValidationResult.Invalid)
        assertNotNull((openRouterWrongHost as SettingsValidationResult.Invalid).baseUrlError)

        val openRouterValid = SettingsFormValidator.validate(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/model",
            effectiveApiKey = "dummy-key"
        )
        assertTrue(openRouterValid is SettingsValidationResult.Valid)
    }

    @Test
    fun `requires explicit confirmation when reusing saved key against a different base URL`() {
        assertFalse(
            SettingsFormValidator.requiresUrlChangeConfirmation(
                kind = ProviderKind.OPENROUTER,
                enteredNewKey = "",
                existingSavedKey = "dummy-saved-key",
                clearSavedRequested = false,
                previouslyAuthorizedBaseUrl = "https://openrouter.ai/api/v1/",
                newBaseUrl = "https://openrouter.ai/api/v1"
            )
        )
        assertTrue(
            SettingsFormValidator.requiresUrlChangeConfirmation(
                kind = ProviderKind.OPENAI_COMPATIBLE,
                enteredNewKey = "",
                existingSavedKey = "dummy-saved-key",
                clearSavedRequested = false,
                previouslyAuthorizedBaseUrl = "https://openrouter.ai/api/v1",
                newBaseUrl = "https://custom.example.invalid/v1"
            )
        )
        assertFalse(
            SettingsFormValidator.requiresUrlChangeConfirmation(
                kind = ProviderKind.OPENAI_COMPATIBLE,
                enteredNewKey = "fresh-dummy-key",
                existingSavedKey = "dummy-saved-key",
                clearSavedRequested = false,
                previouslyAuthorizedBaseUrl = "https://openrouter.ai/api/v1",
                newBaseUrl = "https://custom.example.invalid/v1"
            )
        )
    }

    @Test
    fun `evaluateExternalReadiness flags every security policy blocker honestly`() {
        val blocked = SettingsFormValidator.evaluateExternalReadiness(
            kind = ProviderKind.OPENROUTER,
            baseUrl = "https://wrong.example.invalid/v1",
            modelId = "",
            effectiveApiKey = "",
            consentApproved = false,
            requiresUrlConfirm = true
        )
        assertFalse(blocked.usableByPolicy)
        assertTrue(blocked.blockersArabic.size >= 4)

        val readyLocally = SettingsFormValidator.evaluateExternalReadiness(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/model",
            effectiveApiKey = "dummy-key",
            consentApproved = true,
            requiresUrlConfirm = false
        )
        assertTrue(readyLocally.usableByPolicy)
        assertTrue(readyLocally.statusBadgeArabic.contains("لم يُختبر الاتصال"))
    }

    @Test
    fun `trims edge spaces and newlines cleanly while rejecting internal control characters without leaking key`() {
        val edgeTrimmed = SettingsFormValidator.validate(
            kind = ProviderKind.OPENAI_COMPATIBLE,
            baseUrl = " \n https://custom.example.invalid/proxy/ \r\n",
            modelId = "\t vendor/model-1 \n",
            effectiveApiKey = "\n  sk-edge-clean-12345  \r"
        )
        assertTrue(edgeTrimmed is SettingsValidationResult.Valid)

        val internalNewlineKey = SettingsFormValidator.validate(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/model-1",
            effectiveApiKey = "sk-bad-part1\nsk-bad-part2"
        )
        assertTrue(internalNewlineKey is SettingsValidationResult.Invalid)
        val keyInvalid = internalNewlineKey as SettingsValidationResult.Invalid
        assertNotNull(keyInvalid.apiKeyError)
        assertFalse(keyInvalid.apiKeyError!!.contains("sk-bad"))

        val internalNewlineModel = SettingsFormValidator.validate(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/model\npart2",
            effectiveApiKey = "sk-clean-9999"
        )
        assertTrue(internalNewlineModel is SettingsValidationResult.Invalid)
        assertNotNull((internalNewlineModel as SettingsValidationResult.Invalid).modelIdError)
    }

    @Test
    fun `SettingsConnectionTestController sends zero requests until executeTest is invoked explicitly`() = runBlocking {
        var transportCalls = 0
        var lastUrl = ""
        val fakeTransport = object : HttpTransport {
            override fun postJson(
                url: String,
                headers: Map<String, String>,
                jsonBody: String,
                timeoutMs: Int
            ): HttpResponseData {
                transportCalls++
                lastUrl = url
                return HttpResponseData(200, """{"model":"m1","choices":[{"message":{"content":"ok"}}]}""")
            }
        }
        val controller = SettingsConnectionTestController(ProviderConnectionTester(fakeTransport))

        // Evaluating precheck for URL change or invalid input sends zero requests
        val needsConfirm = controller.evaluatePrecheck(
            kind = ProviderKind.OPENAI_COMPATIBLE,
            rawBaseUrl = "https://other.example.invalid/custom/chat/completions/",
            rawModelId = "m1",
            enteredApiKey = "",
            existingSavedKey = "sk-saved-123456",
            clearSavedRequested = false,
            previouslyAuthorizedBaseUrl = ProviderDefaults.OPENROUTER_BASE_URL
        )
        assertTrue(needsConfirm is ConnectionTestPrecheck.NeedsUrlConfirmation)
        assertEquals(0, transportCalls)

        val ready = controller.evaluatePrecheck(
            kind = ProviderKind.OPENAI_COMPATIBLE,
            rawBaseUrl = "  https://other.example.invalid/custom/chat/completions/ ",
            rawModelId = " m1 ",
            enteredApiKey = " sk-fresh-99999 ",
            existingSavedKey = "",
            clearSavedRequested = false,
            previouslyAuthorizedBaseUrl = ""
        )
        assertTrue(ready is ConnectionTestPrecheck.Ready)
        assertEquals(0, transportCalls)

        val outcome = controller.executeTest((ready as ConnectionTestPrecheck.Ready).request)
        assertEquals(1, transportCalls)
        assertEquals("https://other.example.invalid/custom/chat/completions", lastUrl)
        assertTrue(outcome is ConnectionTestOutcome.Connected)
    }
}
