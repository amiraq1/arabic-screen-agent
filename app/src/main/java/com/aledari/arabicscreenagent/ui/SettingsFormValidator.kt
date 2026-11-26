package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.core.llm.ProviderDefaults
import com.aledari.arabicscreenagent.core.llm.ProviderKind

sealed class SettingsValidationResult {
    data object Valid : SettingsValidationResult()
    data class Invalid(
        val baseUrlError: String? = null,
        val modelIdError: String? = null,
        val apiKeyError: String? = null,
        val summaryArabic: String
    ) : SettingsValidationResult()
}

data class ExternalPolicyReadiness(
    val usableByPolicy: Boolean,
    val blockersArabic: List<String>,
    val statusBadgeArabic: String,
    val statusDetailArabic: String
)

/**
 * Pure presentation & input validation helpers for [SettingsActivity].
 * Does not alter underlying encryption, storage, or core consent checks.
 */
object SettingsFormValidator {

    /**
     * Produces a safe preview mask that never exposes a saved API key in full.
     * Short keys (< 8 chars) show bullets only; longer keys show at most the last 4 characters.
     */
    fun maskSavedApiKey(apiKey: String): String {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.length >= 8) {
            "••••${trimmed.takeLast(4)}"
        } else {
            "••••"
        }
    }

    fun resolveEffectiveApiKey(
        enteredKey: String,
        existingSavedKey: String,
        clearSavedRequested: Boolean
    ): String {
        val typed = ProviderDefaults.trimEdges(enteredKey)
        if (typed.isNotEmpty()) return typed
        if (clearSavedRequested) return ""
        return ProviderDefaults.trimEdges(existingSavedKey)
    }

    fun requiresUrlChangeConfirmation(
        kind: ProviderKind,
        enteredNewKey: String,
        existingSavedKey: String,
        clearSavedRequested: Boolean,
        previouslyAuthorizedBaseUrl: String,
        newBaseUrl: String
    ): Boolean {
        if (kind == ProviderKind.LOCAL_DRY_RUN) return false
        if (ProviderDefaults.trimEdges(enteredNewKey).isNotEmpty()) return false
        if (clearSavedRequested || ProviderDefaults.trimEdges(existingSavedKey).isEmpty()) return false
        if (ProviderDefaults.trimEdges(previouslyAuthorizedBaseUrl).isEmpty()) return true
        return !ProviderDefaults.urlsMatchNormalized(previouslyAuthorizedBaseUrl, newBaseUrl)
    }

    fun validate(
        kind: ProviderKind,
        baseUrl: String,
        modelId: String,
        effectiveApiKey: String
    ): SettingsValidationResult {
        if (kind == ProviderKind.LOCAL_DRY_RUN) {
            return SettingsValidationResult.Valid
        }

        val (cleanedModel, modelErr) = ProviderDefaults.validateModelId(modelId)
        val (_, keyErr) = ProviderDefaults.validateApiKey(effectiveApiKey)
        val endpointRes = ProviderDefaults.resolveEndpoint(
            kind = kind,
            rawBaseUrl = baseUrl,
            rawModelId = cleanedModel
        )
        val urlErr = endpointRes.errorArabic

        if (urlErr != null || modelErr != null || keyErr != null) {
            return SettingsValidationResult.Invalid(
                baseUrlError = urlErr,
                modelIdError = modelErr,
                apiKeyError = keyErr,
                summaryArabic = "يرجى تصحيح الحقول المحددة قبل المتابعة، أو اختيار الوضع المحلي التجريبي."
            )
        }
        return SettingsValidationResult.Valid
    }

    /**
     * Evaluates strictly whether current external provider settings would actually pass the
     * app's security policy ([ConsentGuardedAiProvider]) without implying live network success.
     */
    fun evaluateExternalReadiness(
        kind: ProviderKind,
        baseUrl: String,
        modelId: String,
        effectiveApiKey: String,
        consentApproved: Boolean,
        requiresUrlConfirm: Boolean
    ): ExternalPolicyReadiness {
        if (kind == ProviderKind.LOCAL_DRY_RUN) {
            return ExternalPolicyReadiness(
                usableByPolicy = true,
                blockersArabic = emptyList(),
                statusBadgeArabic = "محلي بدون اتصال",
                statusDetailArabic = "الوضع المحلي التجريبي يعمل على الجهاز بدون إنترنت ويدعم محاكاة البحث عن «أقرب صيدلية» في خرائط Google."
            )
        }

        val (cleanedModel, modelErr) = ProviderDefaults.validateModelId(modelId)
        val (_, keyErr) = ProviderDefaults.validateApiKey(effectiveApiKey)
        val urlErr = ProviderDefaults.resolveEndpoint(kind, baseUrl, cleanedModel).errorArabic

        val blockers = buildList {
            if (!consentApproved) {
                add("الموافقة الصريحة على إرسال البيانات غير مفعّلة.")
            }
            if (urlErr != null) {
                add(urlErr)
            }
            if (modelErr != null) {
                add(modelErr)
            }
            if (keyErr != null) {
                add(keyErr)
            }
            if (requiresUrlConfirm) {
                add("تغيّر العنوان عن العنوان المؤكد للمفتاح المحفوظ؛ يلزم تأكيدك قبل الإرسال.")
            }
        }

        return if (blockers.isEmpty()) {
            ExternalPolicyReadiness(
                usableByPolicy = true,
                blockersArabic = emptyList(),
                statusBadgeArabic = "مفعّل محلياً (لم يُختبر الاتصال)",
                statusDetailArabic = "الشروط المحلية مستوفاة؛ سيُرسل الأمر ونصوص خرائط Google بموافقتك عند تشغيل مهمة، علماً أن اختيار المزود لا يضمن نجاح الاتصال الفعلي بالشبكة."
            )
        } else {
            ExternalPolicyReadiness(
                usableByPolicy = false,
                blockersArabic = blockers,
                statusBadgeArabic = "غير قابل للاستخدام الآن",
                statusDetailArabic = "تمنع سياسة الأمان الحالية الإرسال عبر هذا المزود للأسباب التالية:"
            )
        }
    }
}
