package com.aledari.arabicscreenagent.core.safety

import com.aledari.arabicscreenagent.core.llm.AgentPromptRequest
import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.StepRecord
import com.aledari.arabicscreenagent.core.model.WindowSecurityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGuardTest {

    private val guard = SafetyGuard()

    private fun sampleNode(
        id: Int = 1,
        pkg: String = SafetyPolicy.MAPS_PACKAGE,
        text: String = "ابحث هنا",
        viewId: String = "search_omnibox",
        clickable: Boolean = true,
        editable: Boolean = false,
        password: Boolean = false,
        sensitive: Boolean = false,
        sensitiveInput: Boolean = false
    ) = ScreenNode(
        nodeId = id,
        packageName = pkg,
        className = if (editable) "android.widget.EditText" else "android.widget.TextView",
        viewId = viewId,
        text = text,
        isClickable = clickable,
        isEditable = editable,
        isPassword = password,
        isSensitive = sensitive,
        isSensitiveInputType = sensitiveInput,
        bounds = Bounds(10, 20, 500, 120)
    )

    private fun sampleSnapshot(
        pkg: String = SafetyPolicy.MAPS_PACKAGE,
        nodes: List<ScreenNode> = listOf(sampleNode()),
        windowSecurityState: WindowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
        hasForeignOverlayWindow: Boolean = false,
        hasUnreadableWindow: Boolean = false,
        ownStopOverlayDetected: Boolean = false,
        containsPassword: Boolean = false,
        containsSensitiveFlag: Boolean = false
    ) = ScreenSnapshot(
        timestampMs = 1000L,
        activePackage = pkg,
        windowCount = if (nodes.isEmpty()) 0 else 1,
        windowSecurityState = windowSecurityState,
        hasForeignOverlayWindow = hasForeignOverlayWindow,
        hasUnreadableWindow = hasUnreadableWindow,
        ownStopOverlayDetected = ownStopOverlayDetected,
        containsPasswordNode = containsPassword,
        containsSensitiveDataFlag = containsSensitiveFlag,
        nodes = nodes
    )

    @Test
    fun `default snapshot represents unknown window security explicitly`() {
        val snap = sampleSnapshot()
        assertEquals(WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS, snap.windowSecurityState)
    }

    @Test
    fun `blocks unreadable or empty screen before AI`() {
        val result = guard.inspectScreenBeforeAi(sampleSnapshot(nodes = emptyList()))
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("SCREEN_UNREADABLE", (result as GuardDecision.StopAndAskUser).code)

        val unreadableWin = guard.inspectScreenBeforeAi(sampleSnapshot(hasUnreadableWindow = true))
        assertTrue(unreadableWin is GuardDecision.StopAndAskUser)
        assertEquals("SCREEN_UNREADABLE", (unreadableWin as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks UNREADABLE_OR_RESTRICTED screen before AI`() {
        val result = guard.inspectScreenBeforeAi(
            sampleSnapshot(windowSecurityState = WindowSecurityState.UNREADABLE_OR_RESTRICTED)
        )
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("WINDOW_UNREADABLE_OR_RESTRICTED", (result as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks foreign overlay window while allowing own stop overlay in local Maps mode`() {
        val foreign = guard.inspectScreenBeforeAi(sampleSnapshot(hasForeignOverlayWindow = true))
        assertTrue(foreign is GuardDecision.StopAndAskUser)
        assertEquals("FOREIGN_OVERLAY_DETECTED", (foreign as GuardDecision.StopAndAskUser).code)

        val localWithStopOverlay = guard.inspectScreenBeforeAi(
            sampleSnapshot(ownStopOverlayDetected = true)
        )
        assertTrue(localWithStopOverlay is GuardDecision.Allow)
    }

    @Test
    fun `external mode blocks UNKNOWN window state own app screen and missing consent`() {
        val unapprovedGuard = SafetyGuard(
            SafetyPolicy(externalProviderSelected = true, allowExternalAi = false)
        )
        val unapproved = unapprovedGuard.inspectScreenBeforeAi(sampleSnapshot())
        assertTrue(unapproved is GuardDecision.StopAndAskUser)
        assertEquals("EXTERNAL_CONSENT_REQUIRED", (unapproved as GuardDecision.StopAndAskUser).code)

        val approvedExternalGuard = SafetyGuard(
            SafetyPolicy(externalProviderSelected = true, allowExternalAi = true)
        )
        val ownApp = approvedExternalGuard.inspectScreenBeforeAi(
            sampleSnapshot(pkg = "com.aledari.arabicscreenagent")
        )
        assertTrue(ownApp is GuardDecision.StopAndAskUser)
        assertEquals("OWN_APP_SCREEN_NOT_SHARED", (ownApp as GuardDecision.StopAndAskUser).code)

        val unknownMaps = approvedExternalGuard.inspectScreenBeforeAi(sampleSnapshot())
        assertTrue(unknownMaps is GuardDecision.StopAndAskUser)
        assertEquals(
            "WINDOW_SECURITY_UNKNOWN_EXTERNAL_BLOCKED",
            (unknownMaps as GuardDecision.StopAndAskUser).code
        )
    }

    @Test
    fun `blocks accessibilityDataSensitive screen before AI`() {
        val result = guard.inspectScreenBeforeAi(sampleSnapshot(containsSensitiveFlag = true))
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("SENSITIVE_DATA_FLAG", (result as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks password or sensitive input type fields before AI`() {
        val pwNode = sampleNode(password = true, text = "")
        val result = guard.inspectScreenBeforeAi(sampleSnapshot(nodes = listOf(pwNode), containsPassword = true))
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("PASSWORD_OR_CREDENTIAL_FIELD", (result as GuardDecision.StopAndAskUser).code)

        val pinNode = sampleNode(sensitiveInput = true, editable = true, text = "")
        val pinResult = guard.inspectScreenBeforeAi(sampleSnapshot(nodes = listOf(pinNode)))
        assertTrue(pinResult is GuardDecision.StopAndAskUser)
        assertEquals("PASSWORD_OR_CREDENTIAL_FIELD", (pinResult as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks any package outside targetAppPackage allowlist`() {
        val settingsSnap = sampleSnapshot(pkg = "com.android.settings")
        val result = guard.inspectScreenBeforeAi(settingsSnap)
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("PACKAGE_NOT_ALLOWED", (result as GuardDecision.StopAndAskUser).code)

        val settingsGuard = SafetyGuard(SafetyPolicy(targetAppPackage = SafetyPolicy.SETTINGS_PACKAGE))
        val allowedResult = settingsGuard.inspectScreenBeforeAi(settingsSnap)
        assertTrue(allowedResult is GuardDecision.Allow)
    }

    @Test
    fun `allows installed apps in open mode while blocking package installers`() {
        val multiAppGuard = SafetyGuard(SafetyPolicy(targetAppPackage = ""))
        val settingsSnap = sampleSnapshot(pkg = "com.android.settings")
        assertTrue(multiAppGuard.inspectScreenBeforeAi(settingsSnap) is GuardDecision.Allow)

        val clockSnap = sampleSnapshot(pkg = "com.android.deskclock")
        assertTrue(multiAppGuard.inspectScreenBeforeAi(clockSnap) is GuardDecision.Allow)

        val installerSnap = sampleSnapshot(pkg = "com.google.android.packageinstaller")
        val blockedResult = multiAppGuard.inspectScreenBeforeAi(installerSnap)
        assertTrue(blockedResult is GuardDecision.StopAndAskUser)
        assertEquals("PACKAGE_BLOCKED_FOR_SECURITY", (blockedResult as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks opening package outside targetAppPackage`() {
        val snap = sampleSnapshot(pkg = "com.aledari.arabicscreenagent")
        val result = guard.inspectActionBeforeExecution(
            action = AgentAction.OpenApp("com.whatsapp", "open chat"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("TARGET_APP_FORBIDDEN", (result as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `allows opening regular installed apps in open mode and blocks package installer`() {
        val multiAppGuard = SafetyGuard(SafetyPolicy(targetAppPackage = ""))
        val snap = sampleSnapshot(pkg = "com.aledari.arabicscreenagent")
        val clockRes = multiAppGuard.inspectActionBeforeExecution(
            action = AgentAction.OpenApp("com.android.deskclock", "open clock"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(clockRes is GuardDecision.Allow)

        val installerRes = multiAppGuard.inspectActionBeforeExecution(
            action = AgentAction.OpenApp("com.google.android.packageinstaller", "open installer"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(installerRes is GuardDecision.StopAndAskUser)
        assertEquals("TARGET_APP_BLOCKED", (installerRes as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks low confidence tap`() {
        val snap = sampleSnapshot()
        val result = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(nodeId = 1, expectedLabel = "ابحث هنا", confidence = 0.55, reason = "guess"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("LOW_CONFIDENCE", (result as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks mismatched target label`() {
        val snap = sampleSnapshot(nodes = listOf(sampleNode(id = 1, text = "ابدأ الملاحة")))
        val result = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(nodeId = 1, expectedLabel = "ابحث هنا", confidence = 0.95, reason = "tap"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("ELEMENT_MISMATCH", (result as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `requires explicit user confirmation before payment messaging deletion and sensitive settings`() {
        // Payment
        val paySnap = sampleSnapshot(nodes = listOf(sampleNode(id = 2, text = "ادفع الآن", viewId = "checkout_btn")))
        val payRes = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(nodeId = 2, expectedLabel = "ادفع الآن", confidence = 0.95, reason = "tap"),
            snapshot = paySnap,
            history = emptyList()
        )
        assertTrue(payRes is GuardDecision.StopAndAskUser)
        assertEquals("CONFIRMATION_REQUIRED_PAYMENT", (payRes as GuardDecision.StopAndAskUser).code)

        // Messaging
        val sendSnap = sampleSnapshot(nodes = listOf(sampleNode(id = 3, text = "إرسال الرسالة", viewId = "btn_send")))
        val sendRes = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(nodeId = 3, expectedLabel = "إرسال الرسالة", confidence = 0.95, reason = "tap"),
            snapshot = sendSnap,
            history = emptyList()
        )
        assertTrue(sendRes is GuardDecision.StopAndAskUser)
        assertEquals("CONFIRMATION_REQUIRED_SEND_MESSAGE", (sendRes as GuardDecision.StopAndAskUser).code)

        // Deletion
        val deleteSnap = sampleSnapshot(nodes = listOf(sampleNode(id = 4, text = "حذف البيانات", viewId = "btn_delete")))
        val deleteRes = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(nodeId = 4, expectedLabel = "حذف البيانات", confidence = 0.95, reason = "tap"),
            snapshot = deleteSnap,
            history = emptyList()
        )
        assertTrue(deleteRes is GuardDecision.StopAndAskUser)
        assertEquals("CONFIRMATION_REQUIRED_DELETE", (deleteRes as GuardDecision.StopAndAskUser).code)

        // Sensitive setting
        val settingSnap = sampleSnapshot(nodes = listOf(sampleNode(id = 5, text = "إعادة ضبط المصنع", viewId = "factory_reset")))
        val settingRes = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(nodeId = 5, expectedLabel = "إعادة ضبط المصنع", confidence = 0.95, reason = "tap"),
            snapshot = settingSnap,
            history = emptyList()
        )
        assertTrue(settingRes is GuardDecision.StopAndAskUser)
        assertEquals("CONFIRMATION_REQUIRED_SENSITIVE_SETTING", (settingRes as GuardDecision.StopAndAskUser).code)

        // Safe normal settings navigation is allowed when targetAppPackage is Settings
        val settingsGuard = SafetyGuard(SafetyPolicy(targetAppPackage = SafetyPolicy.SETTINGS_PACKAGE))
        val safeSettingSnap = sampleSnapshot(
            pkg = "com.android.settings",
            nodes = listOf(sampleNode(id = 6, pkg = "com.android.settings", text = "حول الهاتف", viewId = "about_phone"))
        )
        val safeSettingRes = settingsGuard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(nodeId = 6, expectedLabel = "حول الهاتف", confidence = 0.95, reason = "tap"),
            snapshot = safeSettingSnap,
            history = emptyList()
        )
        assertTrue(safeSettingRes is GuardDecision.Allow)
    }

    @Test
    fun `blocks repeated identical action on unchanged screen`() {
        val snap = sampleSnapshot()
        val action = AgentAction.TapNode(nodeId = 1, expectedLabel = "ابحث هنا", confidence = 0.9, reason = "tap")
        val history = listOf(
            StepRecord(
                stepNumber = 1,
                screenPackage = snap.activePackage,
                screenSignature = snap.signature(),
                actionSummary = "tap",
                actionKey = action.dedupKey()
            )
        )
        val result = guard.inspectActionBeforeExecution(action, snap, history)
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("NO_PROGRESS_DETECTED", (result as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `blocks non-consecutive repeated action on identical screen signature`() {
        val snap1 = sampleSnapshot()
        val snap2 = sampleSnapshot(nodes = listOf(sampleNode(id = 2, text = "تبديل مؤقت")))
        val action1 = AgentAction.TapNode(nodeId = 1, expectedLabel = "ابحث هنا", confidence = 0.9, reason = "tap")
        val action2 = AgentAction.TapNode(nodeId = 2, expectedLabel = "تبديل مؤقت", confidence = 0.9, reason = "tap")
        val history = listOf(
            StepRecord(1, snap1.activePackage, snap1.signature(), "tap1", action1.dedupKey()),
            StepRecord(2, snap2.activePackage, snap2.signature(), "tap2", action2.dedupKey())
        )
        val result = guard.inspectActionBeforeExecution(action1, snap1, history)
        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("NO_PROGRESS_DETECTED", (result as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `sanitizes sensitive nodes emails phones secrets urls and prompt summaries while keeping Maps phrases`() {
        val safeNode = sampleNode(
            id = 1,
            text = "بطاقة 4000 0000 0000 0000 هاتف +964 770 000 0000 بريد tester@example.invalid مسافة 400 م"
        )
        val secretNode = sampleNode(id = 2, text = "dummy-password", password = true)
        val sanitized = guard.sanitizeForExternalAi(sampleSnapshot(nodes = listOf(safeNode, secretNode)))

        assertEquals(1, sanitized.nodes.size)
        val sanitizedText = sanitized.nodes.first().text
        assertFalse(sanitizedText.contains("4000"))
        assertFalse(sanitizedText.contains("770"))
        assertFalse(sanitizedText.contains("tester@example.invalid"))
        assertTrue(sanitizedText.contains("[NUMBER_REDACTED]"))
        assertTrue(sanitizedText.contains("[EMAIL_REDACTED]"))
        assertTrue(sanitizedText.contains("400 م"))

        val sanitizedReq = guard.sanitizePromptRequest(
            AgentPromptRequest(
                taskArabic = "ابحث عن أقرب صيدلية وتواصل مع tester@example.invalid أو 07700000000",
                stepNumber = 2,
                maxSteps = 10,
                sanitizedScreenText = "رمز 123456 رابط https://example.invalid/auth?code=1 مفتاح sk-dummy-token-000000000 إحداثي 33.3152, 44.3661",
                activePackage = SafetyPolicy.MAPS_PACKAGE,
                windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
                previousStepsSummary = listOf("1. كتابة '07700000000' و 'أقرب صيدلية'")
            )
        )
        assertTrue(sanitizedReq.taskArabic.contains("أقرب صيدلية"))
        assertFalse(sanitizedReq.taskArabic.contains("07700000000"))
        assertFalse(sanitizedReq.taskArabic.contains("tester@example.invalid"))
        assertFalse(sanitizedReq.sanitizedScreenText.contains("123456"))
        assertFalse(sanitizedReq.sanitizedScreenText.contains("sk-dummy-token"))
        assertFalse(sanitizedReq.sanitizedScreenText.contains("example.invalid"))
        assertFalse(sanitizedReq.sanitizedScreenText.contains("33.3152"))
        assertFalse(sanitizedReq.previousStepsSummary.first().contains("07700000000"))
        assertTrue(sanitizedReq.previousStepsSummary.first().contains("أقرب صيدلية"))
    }

    @Test
    fun `blocks untrusted prohibited proposals including calls websites and hallucinated expectedLabel`() {
        val snap = sampleSnapshot(nodes = listOf(sampleNode(id = 3, text = "معلومات المكان", viewId = "place_info")))
        val callProposal = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(3, "اتصال بالرقم", 0.95, "call"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(callProposal is GuardDecision.StopAndAskUser)

        val settingsSnap = sampleSnapshot(
            nodes = listOf(sampleNode(id = 4, text = "تغيير كلمة المرور", viewId = "change_password_settings"))
        )
        val sensitiveSettingProposal = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(4, "تغيير كلمة المرور", 0.95, "settings"),
            snapshot = settingsSnap,
            history = emptyList()
        )
        assertTrue(sensitiveSettingProposal is GuardDecision.StopAndAskUser)
        assertEquals("CONFIRMATION_REQUIRED_SENSITIVE_SETTING", (sensitiveSettingProposal as GuardDecision.StopAndAskUser).code)

        val scrollStillSafe = guard.inspectActionBeforeExecution(
            action = AgentAction.Scroll(com.aledari.arabicscreenagent.core.model.ScrollDirection.DOWN, "scroll"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(scrollStillSafe is GuardDecision.Allow)
    }
}
