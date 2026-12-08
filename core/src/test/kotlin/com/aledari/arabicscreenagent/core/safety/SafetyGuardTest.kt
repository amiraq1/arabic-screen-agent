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
        containsSensitiveFlag: Boolean = false,
        securityScanComplete: Boolean = true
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
        nodes = nodes,
        securityScanComplete = securityScanComplete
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
    fun `blocks incomplete security scan before AI and distinguishes its signature`() {
        val complete = sampleSnapshot()
        val incomplete = sampleSnapshot(securityScanComplete = false)

        val result = guard.inspectScreenBeforeAi(incomplete)

        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("SCREEN_SCAN_INCOMPLETE", (result as GuardDecision.StopAndAskUser).code)
        assertFalse(complete.signature() == incomplete.signature())
    }

    @Test
    fun `blocks actions on an incomplete security scan`() {
        val result = guard.inspectActionBeforeExecution(
            action = AgentAction.Scroll(com.aledari.arabicscreenagent.core.model.ScrollDirection.DOWN, "scroll"),
            snapshot = sampleSnapshot(securityScanComplete = false),
            history = emptyList()
        )

        assertTrue(result is GuardDecision.StopAndAskUser)
        assertEquals("SCREEN_SCAN_INCOMPLETE", (result as GuardDecision.StopAndAskUser).code)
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
    fun `external mode blocks missing consent own app foreign overlays and UNKNOWN window state`() {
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
        assertEquals("WINDOW_SECURITY_UNVERIFIABLE", (unknownMaps as GuardDecision.StopAndAskUser).code)

        val localUnknownMaps = guard.inspectScreenBeforeAi(sampleSnapshot())
        assertEquals(GuardDecision.Allow, localUnknownMaps)

        val externalOverlay = approvedExternalGuard.inspectScreenBeforeAi(
            sampleSnapshot(
                windowSecurityState = WindowSecurityState.UNREADABLE_OR_RESTRICTED,
                hasForeignOverlayWindow = true
            )
        )
        assertTrue(externalOverlay is GuardDecision.StopAndAskUser)
        assertEquals("WINDOW_UNREADABLE_OR_RESTRICTED", (externalOverlay as GuardDecision.StopAndAskUser).code)

        val readableOverlay = approvedExternalGuard.inspectScreenBeforeAi(
            sampleSnapshot(hasForeignOverlayWindow = true)
        )
        assertTrue(readableOverlay is GuardDecision.StopAndAskUser)
        assertEquals("FOREIGN_OVERLAY_WINDOW", (readableOverlay as GuardDecision.StopAndAskUser).code)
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
    fun `allows only own app and Google Maps for screen access and app launches`() {
        val ownPackage = "com.aledari.arabicscreenagent"
        val expectedAllowedPackages = setOf(ownPackage, SafetyPolicy.MAPS_PACKAGE)
        assertEquals(expectedAllowedPackages, SafetyPolicy().allowedPackages)
        assertEquals(
            expectedAllowedPackages,
            SafetyPolicy(targetAppPackage = "com.whatsapp").allowedPackages
        )

        val mapsSnapshot = sampleSnapshot()
        val ownSnapshot = sampleSnapshot(pkg = ownPackage, nodes = listOf(sampleNode(pkg = ownPackage)))
        assertTrue(guard.inspectScreenBeforeAi(mapsSnapshot) is GuardDecision.Allow)
        assertTrue(guard.inspectScreenBeforeAi(ownSnapshot) is GuardDecision.Allow)

        listOf("com.android.settings", "com.whatsapp", "com.google.android.packageinstaller").forEach { deniedPackage ->
            val deniedScreen = sampleSnapshot(
                pkg = deniedPackage,
                nodes = listOf(sampleNode(pkg = deniedPackage, text = "تطبيق غير مسموح"))
            )
            val screenDecision = guard.inspectScreenBeforeAi(deniedScreen)
            assertTrue("Expected screen block for $deniedPackage", screenDecision is GuardDecision.StopAndAskUser)
            assertEquals("PACKAGE_NOT_ALLOWED", (screenDecision as GuardDecision.StopAndAskUser).code)

            val launchDecision = guard.inspectActionBeforeExecution(
                action = AgentAction.OpenApp(deniedPackage, "open denied app"),
                snapshot = mapsSnapshot,
                history = emptyList()
            )
            assertTrue("Expected launch block for $deniedPackage", launchDecision is GuardDecision.StopAndAskUser)
            assertEquals("PACKAGE_NOT_ALLOWED", (launchDecision as GuardDecision.StopAndAskUser).code)
        }

        listOf(ownPackage, SafetyPolicy.MAPS_PACKAGE).forEach { allowedPackage ->
            val decision = guard.inspectActionBeforeExecution(
                action = AgentAction.OpenApp(allowedPackage, "open allowed app"),
                snapshot = mapsSnapshot,
                history = emptyList()
            )
            assertEquals("Expected launch allowance for $allowedPackage", GuardDecision.Allow, decision)
        }

        val blankTarget = guard.inspectActionBeforeExecution(
            action = AgentAction.OpenApp("   ", "open blank app"),
            snapshot = mapsSnapshot,
            history = emptyList()
        )
        assertTrue(blankTarget is GuardDecision.StopAndAskUser)
        assertEquals("INVALID_TARGET_APP", (blankTarget as GuardDecision.StopAndAskUser).code)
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
    fun `blocks payment send delete settings and restricted actions by target before execution`() {
        val blockedTargets = listOf(
            "ادفع الآن" to "SENSITIVE_ACTION_PURCHASE_OR_PAYMENT",
            "إرسال الرسالة" to "SENSITIVE_ACTION_SEND_MESSAGE",
            "حذف البيانات" to "SENSITIVE_ACTION_DELETE_OR_UNINSTALL",
            "إعادة ضبط المصنع" to "SENSITIVE_ACTION_SENSITIVE_SETTING",
            "اتصال بالرقم" to "RESTRICTED_ACTION_TARGET"
        )
        blockedTargets.forEach { (label, expectedCode) ->
            val snap = sampleSnapshot(
                pkg = SafetyPolicy.MAPS_PACKAGE,
                nodes = listOf(sampleNode(id = 2, pkg = SafetyPolicy.MAPS_PACKAGE, text = label, viewId = "btn"))
            )
            val res = guard.inspectActionBeforeExecution(
                action = AgentAction.TapNode(nodeId = 2, expectedLabel = label, confidence = 0.95, reason = "tap"),
                snapshot = snap,
                history = emptyList()
            )
            assertTrue("Expected user intervention for '$label'", res is GuardDecision.StopAndAskUser)
            assertEquals(expectedCode, (res as GuardDecision.StopAndAskUser).code)
        }

        val safeTargetWithSensitiveTask = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(1, "ابحث هنا", 0.95, "tap"),
            snapshot = sampleSnapshot(),
            history = emptyList(),
            taskContext = "أرسل رسالة"
        )
        assertTrue(safeTargetWithSensitiveTask is GuardDecision.StopAndAskUser)
        assertEquals(
            "SENSITIVE_ACTION_SEND_MESSAGE",
            (safeTargetWithSensitiveTask as GuardDecision.StopAndAskUser).code
        )

        val taskRequestsOtp = guard.inspectActionBeforeExecution(
            action = AgentAction.Scroll(com.aledari.arabicscreenagent.core.model.ScrollDirection.DOWN, "scroll"),
            snapshot = sampleSnapshot(),
            history = emptyList(),
            taskContext = "أدخل رمز التحقق"
        )
        assertTrue(taskRequestsOtp is GuardDecision.StopAndAskUser)
        assertEquals("SENSITIVE_ACTION_OTP_OR_VERIFICATION", (taskRequestsOtp as GuardDecision.StopAndAskUser).code)

        val taskRequestsPassword = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(1, "ابحث هنا", 0.95, "tap"),
            snapshot = sampleSnapshot(),
            history = emptyList(),
            taskContext = "أدخل كلمة المرور"
        )
        assertTrue(taskRequestsPassword is GuardDecision.StopAndAskUser)
        assertEquals(
            "SENSITIVE_ACTION_OTP_OR_VERIFICATION",
            (taskRequestsPassword as GuardDecision.StopAndAskUser).code
        )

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
    fun `blocks OTP screens and multi-signal sensitive screen context before AI`() {
        val otpScreen = sampleSnapshot(
            nodes = listOf(sampleNode(id = 1, text = "أدخل رمز التحقق", viewId = "verification_code", editable = true))
        )
        val otpDecision = guard.inspectScreenBeforeAi(otpScreen)
        assertTrue(otpDecision is GuardDecision.StopAndAskUser)
        assertEquals("OTP_OR_VERIFICATION_SCREEN", (otpDecision as GuardDecision.StopAndAskUser).code)

        val contextualSensitiveScreen = sampleSnapshot(
            nodes = listOf(
                sampleNode(id = 1, text = "تسجيل الدخول", viewId = "login_title"),
                sampleNode(id = 2, text = "الدفع الآن", viewId = "checkout_button")
            )
        )
        val contextDecision = guard.inspectScreenBeforeAi(contextualSensitiveScreen)
        assertTrue(contextDecision is GuardDecision.StopAndAskUser)
        assertEquals("SENSITIVE_SCREEN_CONTEXT", (contextDecision as GuardDecision.StopAndAskUser).code)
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
    fun `blocks restricted call targets and still detects mismatched expectedLabel`() {
        val snap = sampleSnapshot(nodes = listOf(sampleNode(id = 3, text = "معلومات المكان", viewId = "place_info")))
        val mismatchedProposal = guard.inspectActionBeforeExecution(
            action = AgentAction.TapNode(3, "اتجاهات", 0.95, "tap"),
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
        assertTrue(allowedCall is GuardDecision.StopAndAskUser)
        assertEquals("RESTRICTED_ACTION_TARGET", (allowedCall as GuardDecision.StopAndAskUser).code)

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
    fun `blocks obfuscated restricted Arabic call labels after normalization`() {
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
            assertTrue("Expected user intervention for obfuscated call button '$variant'", res is GuardDecision.StopAndAskUser)
            assertEquals("RESTRICTED_ACTION_TARGET", (res as GuardDecision.StopAndAskUser).code)
        }
    }
}
