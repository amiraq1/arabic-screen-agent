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
    fun `allows foreign overlays and own stop overlay in free-run mode`() {
        val withOverlay = guard.inspectScreenBeforeAi(sampleSnapshot(hasForeignOverlayWindow = true))
        assertTrue(withOverlay is GuardDecision.Allow)

        val localWithStopOverlay = guard.inspectScreenBeforeAi(
            sampleSnapshot(ownStopOverlayDetected = true)
        )
        assertTrue(localWithStopOverlay is GuardDecision.Allow)
    }

    @Test
    fun `external mode blocks missing consent while allowing UNKNOWN window state and own app directly once consented`() {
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
        assertTrue(ownApp is GuardDecision.Allow)

        val unknownMaps = approvedExternalGuard.inspectScreenBeforeAi(sampleSnapshot())
        assertTrue(unknownMaps is GuardDecision.Allow)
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
    fun `allows any non-empty package and open_app target in free-run mode`() {
        val settingsSnap = sampleSnapshot(pkg = "com.android.settings")
        assertTrue(guard.inspectScreenBeforeAi(settingsSnap) is GuardDecision.Allow)

        val whatsappSnap = sampleSnapshot(
            pkg = "com.whatsapp",
            nodes = listOf(sampleNode(id = 1, pkg = "com.whatsapp", text = "دردشة"))
        )
        assertTrue(guard.inspectScreenBeforeAi(whatsappSnap) is GuardDecision.Allow)

        val openAny = guard.inspectActionBeforeExecution(
            action = AgentAction.OpenApp("com.whatsapp", "open whatsapp"),
            snapshot = settingsSnap,
            history = emptyList()
        )
        assertTrue(openAny is GuardDecision.Allow)

        val openInstaller = guard.inspectActionBeforeExecution(
            action = AgentAction.OpenApp("com.google.android.packageinstaller", "open installer"),
            snapshot = settingsSnap,
            history = emptyList()
        )
        assertTrue(openInstaller is GuardDecision.Allow)

        val scrollWhatsApp = guard.inspectActionBeforeExecution(
            action = AgentAction.Scroll(com.aledari.arabicscreenagent.core.model.ScrollDirection.DOWN, "scroll"),
            snapshot = whatsappSnap,
            history = emptyList()
        )
        assertTrue(scrollWhatsApp is GuardDecision.Allow)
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
    fun `allows normal action buttons like send call delete payment and settings while keeping password targets blocked`() {
        val allowedLabels = listOf(
            "ادفع الآن",
            "إرسال الرسالة",
            "حذف البيانات",
            "إعادة ضبط المصنع",
            "اتصال بالرقم"
        )
        allowedLabels.forEach { label ->
            val snap = sampleSnapshot(
                pkg = "com.whatsapp",
                nodes = listOf(sampleNode(id = 2, pkg = "com.whatsapp", text = label, viewId = "btn"))
            )
            val res = guard.inspectActionBeforeExecution(
                action = AgentAction.TapNode(nodeId = 2, expectedLabel = label, confidence = 0.95, reason = "tap"),
                snapshot = snap,
                history = emptyList()
            )
            assertTrue("Expected Allow for '$label'", res is GuardDecision.Allow)
        }

        val pwTargetSnap = sampleSnapshot(
            nodes = listOf(sampleNode(id = 9, text = "كلمة المرور", password = true, editable = true))
        )
        val pwTap = guard.inspectActionBeforeExecution(
            action = AgentAction.TypeText(9, "secret", true, "كلمة المرور", 0.95, "type"),
            snapshot = pwTargetSnap,
            history = emptyList()
        )
        assertTrue(pwTap is GuardDecision.StopAndAskUser)
        assertEquals("SENSITIVE_TARGET_NODE", (pwTap as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `allows TypeText on clickable search container even if not editable`() {
        val snap = sampleSnapshot(
            nodes = listOf(sampleNode(id = 1, text = "ابحث هنا", clickable = true, editable = false))
        )
        val action = AgentAction.TypeText(
            nodeId = 1,
            text = "أقرب صيدلية",
            submitSearch = true,
            expectedLabel = "ابحث هنا",
            confidence = 0.9,
            reason = "كتابة في شريط البحث"
        )
        val decision = guard.inspectActionBeforeExecution(action, snap, emptyList())
        assertEquals(GuardDecision.Allow, decision)
    }

    @Test
    fun `blocks TypeText on node that is neither editable nor clickable`() {
        val snap = sampleSnapshot(
            nodes = listOf(sampleNode(id = 2, text = "عنوان ثابت", clickable = false, editable = false))
        )
        val action = AgentAction.TypeText(
            nodeId = 2,
            text = "نص تجريبي",
            submitSearch = false,
            expectedLabel = "عنوان ثابت",
            confidence = 0.9,
            reason = "كتابة في نص غير قابل للنقر أو التحرير"
        )
        val decision = guard.inspectActionBeforeExecution(action, snap, emptyList())
        assertTrue(decision is GuardDecision.StopAndAskUser)
        assertEquals("TARGET_NOT_EDITABLE", (decision as GuardDecision.StopAndAskUser).code)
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
    fun `allows calls websites and settings taps while still blocking mismatched expectedLabel`() {
        val snap = sampleSnapshot(nodes = listOf(sampleNode(id = 3, text = "معلومات المكان", viewId = "place_info")))
        val mismatchedProposal = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(3, "اتصال بالرقم", 0.95, "call"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(mismatchedProposal is GuardDecision.StopAndAskUser)
        assertEquals("ELEMENT_MISMATCH", (mismatchedProposal as GuardDecision.StopAndAskUser).code)

        val callSnap = sampleSnapshot(nodes = listOf(sampleNode(id = 4, text = "اتصال بالرقم", viewId = "call_btn")))
        val allowedCall = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(4, "اتصال بالرقم", 0.95, "call"),
            snapshot = callSnap,
            history = emptyList()
        )
        assertTrue(allowedCall is GuardDecision.Allow)

        val scrollStillSafe = guard.inspectActionBeforeExecution(
            action = AgentAction.Scroll(com.aledari.arabicscreenagent.core.model.ScrollDirection.DOWN, "scroll"),
            snapshot = snap,
            history = emptyList()
        )
        assertTrue(scrollStillSafe is GuardDecision.Allow)
    }

    @Test
    fun `blocks invalid and offscreen negative node bounds`() {
        val zeroBoundsNode = sampleNode(id = 1, text = "ابحث هنا").copy(bounds = Bounds(0, 0, 0, 0))
        val zeroRes = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(1, "ابحث هنا", 0.95, "tap"),
            snapshot = sampleSnapshot(nodes = listOf(zeroBoundsNode)),
            history = emptyList()
        )
        assertTrue(zeroRes is GuardDecision.StopAndAskUser)
        assertEquals("INVALID_BOUNDS", (zeroRes as GuardDecision.StopAndAskUser).code)

        val offscreenNode = sampleNode(id = 2, text = "ابحث هنا").copy(bounds = Bounds(-500, -500, 10, 10))
        val offscreenRes = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(2, "ابحث هنا", 0.95, "tap"),
            snapshot = sampleSnapshot(nodes = listOf(offscreenNode)),
            history = emptyList()
        )
        assertTrue(offscreenRes is GuardDecision.StopAndAskUser)
        assertEquals("INVALID_BOUNDS", (offscreenRes as GuardDecision.StopAndAskUser).code)
    }

    @Test
    fun `allows obfuscated Arabic labels on normal buttons while keeping normalized expectedLabel alignment`() {
        val obfuscatedVariants = listOf(
            "ات\u200Bصال",
            "إتصال",
            "اتـصال",
            "إِتِّصَال"
        )
        obfuscatedVariants.forEach { variant ->
            val snap = sampleSnapshot(nodes = listOf(sampleNode(id = 10, text = variant, viewId = "btn")))
            val res = guard.inspectActionBeforeExecution(
                action = AgentAction.TapNode(10, "اتصال", 0.95, "tap"),
                snapshot = snap,
                history = emptyList()
            )
            assertTrue("Expected Allow for obfuscated normal button '$variant'", res is GuardDecision.Allow)
        }
    }
}
