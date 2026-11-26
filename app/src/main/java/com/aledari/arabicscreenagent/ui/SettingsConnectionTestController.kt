package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.core.llm.ConnectionTestOutcome
import com.aledari.arabicscreenagent.core.llm.ConnectionTestRequest
import com.aledari.arabicscreenagent.core.llm.ProviderConnectionTester
import com.aledari.arabicscreenagent.core.llm.ProviderDefaults
import com.aledari.arabicscreenagent.core.llm.ProviderKind

sealed class ConnectionTestPrecheck {
    data class InvalidInput(
        val baseUrlError: String? = null,
        val modelIdError: String? = null,
        val apiKeyError: String? = null,
        val summaryArabic: String
    ) : ConnectionTestPrecheck()

    data class NeedsUrlConfirmation(
        val previousUrl: String,
        val newUrl: String,
        val pendingRequest: ConnectionTestRequest
    ) : ConnectionTestPrecheck()

    data class Ready(val request: ConnectionTestRequest) : ConnectionTestPrecheck()
}

/**
 * Coordinates explicit user-triggered connection tests from [SettingsActivity].
 * Sends zero requests unless [executeTest] is explicitly called after precheck.
 */
class SettingsConnectionTestController(
    private val tester: ProviderConnectionTester = ProviderConnectionTester()
) {
    fun evaluatePrecheck(
        kind: ProviderKind,
        rawBaseUrl: String,
        rawModelId: String,
        enteredApiKey: String,
        existingSavedKey: String,
        clearSavedRequested: Boolean,
        previouslyAuthorizedBaseUrl: String
    ): ConnectionTestPrecheck {
        val cleanedBase = if (kind == ProviderKind.OPENROUTER) {
            ProviderDefaults.OPENROUTER_BASE_URL
        } else {
            ProviderDefaults.trimEdges(rawBaseUrl)
        }
        val cleanedModel = ProviderDefaults.trimEdges(rawModelId)
        val effectiveKey = SettingsFormValidator.resolveEffectiveApiKey(
            enteredKey = enteredApiKey,
            existingSavedKey = existingSavedKey,
            clearSavedRequested = clearSavedRequested
        )

        when (val validation = SettingsFormValidator.validate(kind, cleanedBase, cleanedModel, effectiveKey)) {
            is SettingsValidationResult.Invalid -> {
                return ConnectionTestPrecheck.InvalidInput(
                    baseUrlError = validation.baseUrlError,
                    modelIdError = validation.modelIdError,
                    apiKeyError = validation.apiKeyError,
                    summaryArabic = validation.summaryArabic
                )
            }
            SettingsValidationResult.Valid -> Unit
        }

        val request = ConnectionTestRequest(
            kind = kind,
            baseUrl = cleanedBase,
            modelId = cleanedModel,
            apiKey = effectiveKey
        )

        val needsConfirm = SettingsFormValidator.requiresUrlChangeConfirmation(
            kind = kind,
            enteredNewKey = enteredApiKey,
            existingSavedKey = existingSavedKey,
            clearSavedRequested = clearSavedRequested,
            previouslyAuthorizedBaseUrl = previouslyAuthorizedBaseUrl,
            newBaseUrl = cleanedBase
        )
        if (needsConfirm) {
            return ConnectionTestPrecheck.NeedsUrlConfirmation(
                previousUrl = previouslyAuthorizedBaseUrl,
                newUrl = cleanedBase,
                pendingRequest = request
            )
        }

        return ConnectionTestPrecheck.Ready(request)
    }

    suspend fun executeTest(request: ConnectionTestRequest): ConnectionTestOutcome =
        tester.testConnection(request)

    fun cancelActive() {
        tester.cancel()
    }
}
