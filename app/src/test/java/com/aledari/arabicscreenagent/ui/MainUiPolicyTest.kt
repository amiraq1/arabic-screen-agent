package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.llm.ProviderDefaults
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainUiPolicyTest {

    @Test
    fun `provider header badge never labels unverified or external mode as safe`() {
        val local = MainUiPolicy.resolveProviderHeader(ProviderConfig(kind = ProviderKind.LOCAL_DRY_RUN))
        assertFalse(local.badgeText.contains("آمن"))
        assertTrue(local.tone == HeaderBadgeTone.NEUTRAL_LOCAL)

        val approvedOpenRouter = MainUiPolicy.resolveProviderHeader(
            ProviderConfig(
                kind = ProviderKind.OPENROUTER,
                baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
                modelId = "vendor/model",
                apiKey = "dummy-key",
                externalScreenSharingApproved = true,
                authorizedBaseUrlForKey = ProviderDefaults.OPENROUTER_BASE_URL
            )
        )
        assertFalse(approvedOpenRouter.badgeText.contains("آمن"))
        assertFalse(approvedOpenRouter.badgeText.contains("متصل"))
        assertTrue(approvedOpenRouter.tone == HeaderBadgeTone.AMBER_ATTENTION)
    }

    @Test
    fun `local dry run supports Maps pharmacy task and warns clearly on out-of-scope tasks`() {
        val localConfig = ProviderConfig(kind = ProviderKind.LOCAL_DRY_RUN)

        val pharmacy = MainUiPolicy.evaluateTaskSupport(MainUiPolicy.PHARMACY_SHORTCUT_PROMPT, localConfig)
        assertTrue(pharmacy is LocalTaskSupportState.Supported)

        val clockTask = MainUiPolicy.evaluateTaskSupport("افتح الساعة", localConfig)
        assertTrue(clockTask is LocalTaskSupportState.UnsupportedInLocalMode)

        val settingsTask = MainUiPolicy.evaluateTaskSupport("افتح الإعدادات", localConfig)
        assertTrue(settingsTask is LocalTaskSupportState.UnsupportedInLocalMode)

        val gmail = MainUiPolicy.evaluateTaskSupport("اقرأ رسائل Gmail", localConfig)
        assertTrue(gmail is LocalTaskSupportState.UnsupportedInLocalMode)
        val explanation = (gmail as LocalTaskSupportState.UnsupportedInLocalMode).explanationArabic
        assertTrue(explanation.contains("خرائط Google"))

        val approvedExternal = ProviderConfig(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/model",
            apiKey = "dummy-key",
            externalScreenSharingApproved = true,
            authorizedBaseUrlForKey = ProviderDefaults.OPENROUTER_BASE_URL
        )
        assertTrue(
            MainUiPolicy.evaluateTaskSupport("افتح خرائط Google", approvedExternal)
                is LocalTaskSupportState.Supported
        )
    }

    @Test
    fun `unapproved external provider reports policy blockers instead of claiming readiness`() {
        val blockedConfig = ProviderConfig(
            kind = ProviderKind.OPENROUTER,
            baseUrl = ProviderDefaults.OPENROUTER_BASE_URL,
            modelId = "vendor/model",
            apiKey = "",
            externalScreenSharingApproved = false
        )
        val support = MainUiPolicy.evaluateTaskSupport(MainUiPolicy.FUEL_SHORTCUT_PROMPT, blockedConfig)
        assertTrue(support is LocalTaskSupportState.ExternalBlockedByPolicy)
        val blockers = (support as LocalTaskSupportState.ExternalBlockedByPolicy).blockersArabic
        assertTrue(blockers.any { it.contains("الموافقة") })
        assertTrue(blockers.any { it.contains("مفتاح") })
    }

    @Test
    fun `incoming extra_task intent only produces bounded prefill text and ignores blank values`() {
        assertTrue(MainUiPolicy.extractPrefillFromIncomingTask(null) == null)
        assertTrue(MainUiPolicy.extractPrefillFromIncomingTask("   \n ") == null)
        val trimmed = MainUiPolicy.extractPrefillFromIncomingTask("  افتح خرائط Google  ")
        assertTrue(trimmed == "افتح خرائط Google")
        val longText = "س".repeat(400)
        assertTrue(MainUiPolicy.extractPrefillFromIncomingTask(longText)?.length == 300)
    }
}
