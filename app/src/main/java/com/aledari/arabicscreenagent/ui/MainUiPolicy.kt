package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.llm.ProviderKind

enum class HeaderBadgeTone {
    NEUTRAL_LOCAL,
    AMBER_ATTENTION
}

data class ProviderHeaderState(
    val badgeText: String,
    val tone: HeaderBadgeTone,
    val isExternalConsentActive: Boolean,
    val contentDescriptionArabic: String
)

sealed class LocalTaskSupportState {
    data object Supported : LocalTaskSupportState()
    data class UnsupportedInLocalMode(val explanationArabic: String) : LocalTaskSupportState()
    data class ExternalBlockedByPolicy(val blockersArabic: List<String>) : LocalTaskSupportState()
}

/**
 * Pure presentation logic for [MainActivity]'s conversational screen:
 * - Never labels unverified or external providers as "safe" or confirmed-connected.
 * - Flags shortcuts/tasks unsupported by local dry-run without altering :core behavior.
 */
object MainUiPolicy {

    const val PHARMACY_SHORTCUT_PROMPT = "افتح خرائط Google وابحث عن أقرب صيدلية"
    const val FUEL_SHORTCUT_PROMPT = "افتح خرائط Google وابحث عن أقرب محطة وقود"

    fun resolveProviderHeader(config: ProviderConfig): ProviderHeaderState {
        if (config.kind == ProviderKind.LOCAL_DRY_RUN) {
            return ProviderHeaderState(
                badgeText = "الوضع المحلي (تجريبي)",
                tone = HeaderBadgeTone.NEUTRAL_LOCAL,
                isExternalConsentActive = false,
                contentDescriptionArabic = "المزود الحالي: الوضع المحلي التجريبي بدون إنترنت. اضغط لفتح الإعدادات."
            )
        }

        val shortProvider = when (config.kind) {
            ProviderKind.OPENROUTER -> "OpenRouter"
            ProviderKind.OPENAI_COMPATIBLE -> "OpenAI مخصص"
            ProviderKind.GEMINI_REST -> "Gemini REST"
            ProviderKind.LOCAL_DRY_RUN -> "محلي"
        }

        val readiness = SettingsFormValidator.evaluateExternalReadiness(
            kind = config.kind,
            baseUrl = config.baseUrl,
            modelId = config.modelId,
            effectiveApiKey = config.apiKey,
            consentApproved = config.externalScreenSharingApproved,
            requiresUrlConfirm = config.apiKey.isNotBlank() &&
                config.authorizedBaseUrlForKey.isNotBlank() &&
                !com.aledari.arabicscreenagent.core.llm.ProviderDefaults.urlsMatchNormalized(
                    config.baseUrl,
                    config.authorizedBaseUrlForKey
                )
        )

        val badgeText = when {
            !config.externalScreenSharingApproved -> "$shortProvider • غير مفعّل"
            !readiness.usableByPolicy -> "$shortProvider • إعداد غير مكتمل"
            else -> "$shortProvider • مفعّل بموافقة"
        }

        return ProviderHeaderState(
            badgeText = badgeText,
            tone = HeaderBadgeTone.AMBER_ATTENTION,
            isExternalConsentActive = config.externalScreenSharingApproved,
            contentDescriptionArabic = "المزود الحالي: $badgeText. اختيار المزود لا يعني نجاح الاتصال. اضغط لفتح الإعدادات."
        )
    }

    fun isSupportedInLocalDryRun(taskText: String): Boolean {
        val trimmed = taskText.trim().lowercase()
        if (trimmed.isEmpty()) return true
        return trimmed.contains("صيدلية") ||
            trimmed.contains("ساعة") || trimmed.contains("منبه") || trimmed.contains("clock") ||
            trimmed.contains("حاسبة") || trimmed.contains("calculator") ||
            trimmed.contains("إعدادات") || trimmed.contains("اعدادات") || trimmed.contains("settings") || trimmed.contains("ضبط") ||
            trimmed.contains("خرائط") || trimmed.contains("maps")
    }

    fun evaluateTaskSupport(taskText: String, config: ProviderConfig): LocalTaskSupportState {
        val trimmed = taskText.trim()
        if (config.kind == ProviderKind.LOCAL_DRY_RUN) {
            return if (trimmed.isEmpty() || isSupportedInLocalDryRun(trimmed)) {
                LocalTaskSupportState.Supported
            } else {
                LocalTaskSupportState.UnsupportedInLocalMode(
                    "الوضع المحلي التجريبي يدعم (الساعة، الحاسبة، الإعدادات، وخرائط Google). " +
                        "لتنفيذ «$trimmed» عبر تطبيقات أخرى، فعّل مزود AI خارجي من الإعدادات بموافقتك."
                )
            }
        }

        val readiness = SettingsFormValidator.evaluateExternalReadiness(
            kind = config.kind,
            baseUrl = config.baseUrl,
            modelId = config.modelId,
            effectiveApiKey = config.apiKey,
            consentApproved = config.externalScreenSharingApproved,
            requiresUrlConfirm = config.apiKey.isNotBlank() &&
                config.authorizedBaseUrlForKey.isNotBlank() &&
                !com.aledari.arabicscreenagent.core.llm.ProviderDefaults.urlsMatchNormalized(
                    config.baseUrl,
                    config.authorizedBaseUrlForKey
                )
        )
        return if (readiness.usableByPolicy) {
            LocalTaskSupportState.Supported
        } else {
            LocalTaskSupportState.ExternalBlockedByPolicy(readiness.blockersArabic)
        }
    }
}
