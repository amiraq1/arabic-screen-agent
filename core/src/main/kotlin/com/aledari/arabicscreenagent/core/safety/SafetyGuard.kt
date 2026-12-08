package com.aledari.arabicscreenagent.core.safety

import com.aledari.arabicscreenagent.core.llm.AgentPromptRequest
import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.StepRecord
import com.aledari.arabicscreenagent.core.model.WindowSecurityState

data class SafetyPolicy(
    val ownPackage: String = "com.aledari.arabicscreenagent",
    val targetAppPackage: String = "",
    val maxSteps: Int = 10,
    val minConfidence: Double = 0.70,
    /** Whether user configured a remote provider instead of LOCAL_DRY_RUN. */
    val externalProviderSelected: Boolean = false,
    /** Requires user consent in Settings before remote providers send requests. */
    val allowExternalAi: Boolean = false,
    /** Kept for compatibility; direct remote operation is allowed once user approves external AI. */
    val allowUnverifiedWindowWithExplicitPreview: Boolean = true,
    /** Optional package blocklist (empty by default in free-run mode). */
    val blockedPackages: Set<String> = emptySet()
) {
    /** Fixed v1 boundary: this app and Google Maps, independent of task target inference. */
    val allowedPackages: Set<String> = setOf(ownPackage, MAPS_PACKAGE)

    fun isPackageAllowed(packageName: String): Boolean =
        packageName.isNotBlank() && packageName in allowedPackages

    companion object {
        const val MAPS_PACKAGE = "com.google.android.apps.maps"
        const val SETTINGS_PACKAGE = "com.android.settings"

        val DEFAULT_BLOCKED_PACKAGES = setOf(
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.miui.packageinstaller",
            "com.android.vending"
        )
    }
}

enum class SensitiveActionCategory {
    SEND_MESSAGE,
    PURCHASE_OR_PAYMENT,
    DELETE_OR_UNINSTALL,
    SENSITIVE_SETTING,
    OTP_OR_VERIFICATION
}

sealed class GuardDecision {
    data object Allow : GuardDecision()
    data class StopAndAskUser(val reasonArabic: String, val code: String) : GuardDecision()
}

/**
 * Shared text redaction helper for prompt inputs, screen nodes, and runtime logs.
 * Defense-in-depth ONLY: never treated as guaranteed protection on unknown screens.
 */
object OutboundTextRedactor {
    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val SECRET_TOKEN_REGEX = Regex("""(?:sk-[A-Za-z0-9_-]{10,}|AIza[0-9A-Za-z_-]{16,}|ghp_[A-Za-z0-9]{16,}|Bearer\s+[A-Za-z0-9._-]{8,})""")
    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val GPS_COORDS_REGEX = Regex("""-?\d{1,2}\.\d{4,}\s*,\s*-?\d{1,3}\.\d{4,}""")
    private val CARD_PHONE_OR_OTP_REGEX = Regex("""(?:\+?\d(?:[\s\-()]{0,2}\d){5,})""")
    private val INVISIBLE_AND_BIDI_REGEX = Regex("""[\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF\u0640]""")
    private val ARABIC_DIACRITICS_REGEX = Regex("""[\u064B-\u065F\u0670]""")

    fun stripInvisibleAndBidi(raw: String): String =
        if (raw.isEmpty()) raw else INVISIBLE_AND_BIDI_REGEX.replace(raw, "")

    fun normalizeForSecurityMatch(raw: String): String {
        if (raw.isEmpty()) return ""
        val withoutInvisible = INVISIBLE_AND_BIDI_REGEX.replace(raw, "")
        val withoutDiacritics = ARABIC_DIACRITICS_REGEX.replace(withoutInvisible, "")
        return buildString(withoutDiacritics.length) {
            for (ch in withoutDiacritics) {
                when (ch) {
                    'أ', 'إ', 'آ' -> append('ا')
                    'ى' -> append('ي')
                    'ة' -> append('ه')
                    else -> append(ch.lowercaseChar())
                }
            }
        }
    }

    fun sanitize(raw: String, maxLength: Int = 200): String {
        if (raw.isBlank()) return raw
        var cleaned = stripInvisibleAndBidi(raw)
        cleaned = SECRET_TOKEN_REGEX.replace(cleaned) { "[SECRET_REDACTED]" }
        cleaned = EMAIL_REGEX.replace(cleaned) { "[EMAIL_REDACTED]" }
        cleaned = URL_REGEX.replace(cleaned) { "[URL_REDACTED]" }
        cleaned = GPS_COORDS_REGEX.replace(cleaned) { "[COORDS_REDACTED]" }
        cleaned = CARD_PHONE_OR_OTP_REGEX.replace(cleaned) { "[NUMBER_REDACTED]" }
        return cleaned.take(maxLength)
    }
}

/**
 * Multi-layered deterministic safety guard.
 *
 * Security does NOT rely on text sanitization or keywords alone:
 * 1. Package allowlist isolates v1 strictly to our app (local mode only) and Google Maps.
 * 2. Window/node structural checks block verified secure/unreadable windows, foreign overlays,
 *    accessibilityDataSensitive, password fields, and sensitive InputType flags.
 * 3. For external AI providers, our own app's screen is NEVER shared and any window with
 *    [WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS] fails closed instead of assuming safety.
 * 4. Action policy verifies node existence, valid screen bounds, label consistency,
 *    confidence threshold, loop/stagnation detection, and restricted action semantics.
 */
class SafetyGuard(
    private val policy: SafetyPolicy = SafetyPolicy()
) {
    fun inspectScreenBeforeAi(
        snapshot: ScreenSnapshot,
        hasExplicitPreviewApprover: Boolean = false
    ): GuardDecision {
        if (!snapshot.securityScanComplete) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "لم يكتمل فحص عناصر الشاشة ضمن الحد الآمن؛ أُوقفت المهمة لأن الفحص الجزئي لا يثبت خلو الشاشة من عناصر حساسة.",
                code = "SCREEN_SCAN_INCOMPLETE"
            )
        }

        if (snapshot.activePackage.isBlank() ||
            snapshot.hasUnreadableWindow ||
            snapshot.nodes.isEmpty()
        ) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تعذرت قراءة عناصر الشاشة بوضوح من النافذة النشطة.",
                code = "SCREEN_UNREADABLE"
            )
        }

        if (!policy.isPackageAllowed(snapshot.activePackage)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "التطبيق الظاهر غير مسموح للوكيل؛ المسموح هو التطبيق نفسه وخرائط Google فقط.",
                code = "PACKAGE_NOT_ALLOWED"
            )
        }

        if (policy.externalProviderSelected && snapshot.activePackage == policy.ownPackage) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم حظر إرسال شاشة التطبيق نفسه إلى مزوّد خارجي.",
                code = "OWN_APP_SCREEN_NOT_SHARED"
            )
        }

        if (snapshot.windowSecurityState == WindowSecurityState.UNREADABLE_OR_RESTRICTED) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تعذّرت قراءة جذر النافذة أو قيّد النظام الوصول إليها؛ تم الإيقاف لحين توفر الشاشة.",
                code = "WINDOW_UNREADABLE_OR_RESTRICTED"
            )
        }

        if (snapshot.containsSensitiveDataFlag || snapshot.nodes.any { it.isSensitive }) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم رصد عناصر مصنفة كبيانات حساسة من النظام. أرجو إكمال هذه الخطوة يدوياً.",
                code = "SENSITIVE_DATA_FLAG"
            )
        }

        if (snapshot.containsPasswordNode || snapshot.nodes.any { it.isPassword || it.isSensitiveInputType }) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم رصد حقل كلمة مرور أو رمز سري على الشاشة. يمنع النظام التعامل معها؛ يرجى التدخل يدوياً.",
                code = "PASSWORD_OR_CREDENTIAL_FIELD"
            )
        }

        if (hasOtpOrVerificationSignal(snapshot.nodes)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم رصد شاشة لرمز تحقق أو بيانات اعتماد حساسة. لن أتعامل معها؛ يرجى إكمال هذه الخطوة يدوياً.",
                code = "OTP_OR_VERIFICATION_SCREEN"
            )
        }

        if (hasSensitiveContextSignal(snapshot.nodes)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تحتوي الشاشة على سياق حساس مثل تسجيل الدخول أو الدفع أو حذف البيانات. أرجو مراجعتها وإكمالها يدوياً.",
                code = "SENSITIVE_SCREEN_CONTEXT"
            )
        }

        if (policy.externalProviderSelected && !policy.allowExternalAi) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "إرسال البيانات إلى مزوّد خارجي معطل افتراضياً ولم تتم الموافقة عليه من الإعدادات.",
                code = "EXTERNAL_CONSENT_REQUIRED"
            )
        }

        if (policy.externalProviderSelected && snapshot.hasForeignOverlayWindow) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم رصد نافذة أخرى متداخلة؛ أُوقف إرسال محتوى الشاشة إلى المزوّد الخارجي.",
                code = "FOREIGN_OVERLAY_WINDOW"
            )
        }

        if (policy.externalProviderSelected &&
            snapshot.windowSecurityState == WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS
        ) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "لا يستطيع Android التحقق من حالة أمان نافذة التطبيق؛ أُوقف الإرسال الخارجي احتياطياً.",
                code = "WINDOW_SECURITY_UNVERIFIABLE"
            )
        }

        return GuardDecision.Allow
    }

    fun sanitizeForExternalAi(snapshot: ScreenSnapshot): ScreenSnapshot {
        val safeNodes = snapshot.nodes
            .filterNot { it.isPassword || it.isSensitive || it.isSensitiveInputType }
            .map { node ->
                node.copy(
                    viewId = OutboundTextRedactor.sanitize(node.viewId, MAX_TEXT_LENGTH),
                    text = OutboundTextRedactor.sanitize(node.text, MAX_TEXT_LENGTH),
                    contentDescription = OutboundTextRedactor.sanitize(node.contentDescription, MAX_TEXT_LENGTH),
                    hintText = OutboundTextRedactor.sanitize(node.hintText, MAX_TEXT_LENGTH)
                )
            }
        return snapshot.copy(nodes = safeNodes)
    }

    fun sanitizePromptRequest(request: AgentPromptRequest): AgentPromptRequest = request.copy(
        taskArabic = OutboundTextRedactor.sanitize(request.taskArabic, MAX_TASK_LENGTH),
        sanitizedScreenText = OutboundTextRedactor.sanitize(request.sanitizedScreenText, MAX_PROMPT_SCREEN_LENGTH),
        previousStepsSummary = request.previousStepsSummary.map {
            OutboundTextRedactor.sanitize(it, MAX_TEXT_LENGTH)
        }
    )

    fun sanitizeLogText(raw: String): String = OutboundTextRedactor.sanitize(raw, MAX_LOG_LENGTH)

    fun inspectActionBeforeExecution(
        action: AgentAction,
        snapshot: ScreenSnapshot,
        history: List<StepRecord>,
        taskContext: String = ""
    ): GuardDecision {
        if (!snapshot.securityScanComplete) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "لم يكتمل فحص عناصر الشاشة ضمن الحد الآمن؛ أُوقفت المهمة لأن الفحص الجزئي لا يثبت خلو الشاشة من عناصر حساسة.",
                code = "SCREEN_SCAN_INCOMPLETE"
            )
        }

        if (!policy.isPackageAllowed(snapshot.activePackage)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "التطبيق الظاهر غير مسموح للوكيل؛ المسموح هو التطبيق نفسه وخرائط Google فقط.",
                code = "PACKAGE_NOT_ALLOWED"
            )
        }

        if (history.size >= policy.maxSteps && action !is AgentAction.Done) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "وصل الوكيل للحد الأقصى من الخطوات (${policy.maxSteps}) دون إتمام المهمة. يرجى المراجعة.",
                code = "MAX_STEPS_REACHED"
            )
        }

        val currentSig = snapshot.signature()
        val actionKey = action.dedupKey()
        if (history.any { it.screenSignature == currentSig && it.actionKey == actionKey }) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم منع تكرار نفس الإجراء على شاشة مطابقة لنتيجة غير واضحة أو سابقة. يرجى التدخل يدوياً.",
                code = "NO_PROGRESS_DETECTED"
            )
        }

        val actionValidation = when (action) {
            is AgentAction.AskUser -> GuardDecision.StopAndAskUser(
                reasonArabic = "يلزم مراجعة الخطوة يدوياً؛ لم يُنفّذ أي إجراء.",
                code = "AGENT_UNCERTAIN"
            )

            is AgentAction.Done, is AgentAction.Fail -> GuardDecision.Allow

            is AgentAction.OpenApp -> {
                if (action.packageName.isBlank()) {
                    GuardDecision.StopAndAskUser(
                        reasonArabic = "لم يحدد اسم حزمة التطبيق المطلوب فتحه.",
                        code = "INVALID_TARGET_APP"
                    )
                } else if (!policy.isPackageAllowed(action.packageName)) {
                    GuardDecision.StopAndAskUser(
                        reasonArabic = "حزمة التطبيق المطلوب فتحه غير مسموح بها؛ المسموح هو التطبيق نفسه وخرائط Google فقط.",
                        code = "PACKAGE_NOT_ALLOWED"
                    )
                } else {
                    GuardDecision.Allow
                }
            }

            is AgentAction.Scroll, is AgentAction.NavigateBack -> GuardDecision.Allow

            is AgentAction.TapNode -> validateTargetNode(
                nodeId = action.nodeId,
                expectedLabel = action.expectedLabel,
                confidence = action.confidence,
                requireEditable = false,
                snapshot = snapshot
            )

            is AgentAction.TypeText -> validateTargetNode(
                nodeId = action.nodeId,
                expectedLabel = action.expectedLabel,
                confidence = action.confidence,
                requireEditable = true,
                snapshot = snapshot
            )
        }

        if (actionValidation is GuardDecision.StopAndAskUser) return actionValidation
        sensitiveActionDecision(action, snapshot, taskContext)?.let { return it }
        return actionValidation
    }

    private fun validateTargetNode(
        nodeId: Int,
        expectedLabel: String,
        confidence: Double,
        requireEditable: Boolean,
        snapshot: ScreenSnapshot
    ): GuardDecision {
        if (confidence < policy.minConfidence) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "نسبة التأكد من العنصر المطلوب منخفضة (${(confidence * 100).toInt()}%). أرجو تأكيد الخطوة يدوياً.",
                code = "LOW_CONFIDENCE"
            )
        }

        val target = snapshot.nodes.firstOrNull { it.nodeId == nodeId }
            ?: return GuardDecision.StopAndAskUser(
                reasonArabic = "العنصر رقم $nodeId غير موجود في الشاشة الحالية.",
                code = "NODE_NOT_FOUND"
            )

        if (!target.bounds.isValid()) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "العنصر المختار ($nodeId) ليست له أبعاد صالحة على الشاشة.",
                code = "INVALID_BOUNDS"
            )
        }

        if (target.isPassword || target.isSensitive || target.isSensitiveInputType) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "العنصر المختار حساس أو مخصص لكلمة مرور؛ يرجى إدخاله بنفسك.",
                code = "SENSITIVE_TARGET_NODE"
            )
        }

        if (requireEditable && !target.isEditable && !target.isClickable) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "العنصر المحدد غير قابل للتحرير أو النقر؛ يرجى مراجعته يدوياً.",
                code = "TARGET_NOT_EDITABLE"
            )
        }

        if (expectedLabel.isNotBlank() && !labelsAlign(target, expectedLabel)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تغير العنصر المستهدف؛ يرجى مراجعة الشاشة يدوياً.",
                code = "ELEMENT_MISMATCH"
            )
        }

        return GuardDecision.Allow
    }

    private fun classifySensitiveAction(
        node: ScreenNode?,
        expectedLabel: String = "",
        typedText: String = "",
        actionContext: String = ""
    ): SensitiveActionCategory? {
        val combined = OutboundTextRedactor.normalizeForSecurityMatch(
            "${node?.viewId.orEmpty()} ${node?.text.orEmpty()} ${node?.contentDescription.orEmpty()} " +
                "${node?.hintText.orEmpty()} $expectedLabel $typedText $actionContext"
        )
        return classifyNormalizedText(combined)
    }

    private fun sensitiveActionDecision(
        action: AgentAction,
        snapshot: ScreenSnapshot,
        taskContext: String
    ): GuardDecision? {
        if (action is AgentAction.AskUser || action is AgentAction.Done || action is AgentAction.Fail) return null

        val targetNode = when (action) {
            is AgentAction.TapNode -> snapshot.findNode(action.nodeId)
            is AgentAction.TypeText -> snapshot.findNode(action.nodeId)
            else -> null
        }
        val expectedLabel = when (action) {
            is AgentAction.TapNode -> action.expectedLabel
            is AgentAction.TypeText -> action.expectedLabel
            else -> ""
        }
        val typedText = (action as? AgentAction.TypeText)?.text.orEmpty()
        val actionContext = buildString {
            append(taskContext).append(' ').append(action.reason)
            if (action is AgentAction.OpenApp) append(' ').append(action.packageName)
        }

        val category = classifySensitiveAction(
            node = targetNode,
            expectedLabel = expectedLabel,
            typedText = typedText,
            actionContext = actionContext
        )
        if (category != null) {
            val description = when (category) {
                SensitiveActionCategory.SEND_MESSAGE -> "إرسال الرسائل أو المحتوى"
                SensitiveActionCategory.PURCHASE_OR_PAYMENT -> "الدفع أو الشراء أو التحويل المالي"
                SensitiveActionCategory.DELETE_OR_UNINSTALL -> "الحذف أو إزالة التطبيق أو البيانات"
                SensitiveActionCategory.SENSITIVE_SETTING -> "تغيير الإعدادات الحساسة"
                SensitiveActionCategory.OTP_OR_VERIFICATION -> "رموز التحقق أو بيانات الاعتماد"
            }
            return GuardDecision.StopAndAskUser(
                reasonArabic = "رصدتُ إجراءً حساساً يتعلق بـ$description. لن أنفذه آلياً؛ يرجى إكماله أو تأكيده بنفسك.",
                code = "SENSITIVE_ACTION_${category.name}"
            )
        }

        val prohibitedTarget = targetNode != null && isProhibitedNodeAction(
            node = targetNode,
            expectedLabel = expectedLabel,
            typedText = typedText
        )
        if (prohibitedTarget || containsProhibitedActionText(actionContext)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "رصدتُ إجراء اتصال أو حجز أو اشتراك أو انتقالاً إلى موقع. لن أنفذه آلياً؛ يرجى تدخلك.",
                code = "RESTRICTED_ACTION_TARGET"
            )
        }

        return null
    }

    private fun containsProhibitedActionText(rawText: String): Boolean {
        val normalized = OutboundTextRedactor.normalizeForSecurityMatch(rawText)
        return NORMALIZED_PROHIBITED_TERMS.any { term -> normalized.contains(term) } ||
            PROHIBITED_WORD_REGEX.containsMatchIn(normalized)
    }

    private fun labelsAlign(node: ScreenNode, expectedLabel: String): Boolean {
        val expected = OutboundTextRedactor.normalizeForSecurityMatch(expectedLabel).trim()
        if (expected.isEmpty()) return false
        val candidates = listOf(node.text, node.contentDescription, node.hintText, node.viewId)
            .map { OutboundTextRedactor.normalizeForSecurityMatch(it).trim() }
            .filter { it.isNotEmpty() }
        return candidates.any { candidate ->
            if (expected.length < 2 || candidate.length < 2) {
                candidate == expected
            } else {
                candidate.contains(expected) || expected.contains(candidate)
            }
        }
    }

    private fun hasOtpOrVerificationSignal(nodes: List<ScreenNode>): Boolean {
        return nodes.any { node ->
            val normViewId = OutboundTextRedactor.normalizeForSecurityMatch(node.viewId)
            val normLabel = OutboundTextRedactor.normalizeForSecurityMatch(
                "${node.text} ${node.contentDescription} ${node.hintText}"
            )
            val hasResourceHint = SENSITIVE_RESOURCE_HINTS.any { hint -> normViewId.contains(hint) }
            val hasExplicitOtpTerm = NORMALIZED_SENSITIVE_SCREEN_TERMS.any { term -> normLabel.contains(term) }
            if (node.isEditable) {
                hasResourceHint || hasExplicitOtpTerm
            } else {
                hasResourceHint || NORMALIZED_OTP_EXPLICIT_TERMS.any { term -> normLabel.contains(term) }
            }
        }
    }

    private fun hasSensitiveContextSignal(nodes: List<ScreenNode>): Boolean {
        val matches = nodes.count { node ->
            val combined = OutboundTextRedactor.normalizeForSecurityMatch(
                "${node.viewId} ${node.text} ${node.contentDescription} ${node.hintText}"
            )
            NORMALIZED_STRICT_BLOCK_TERMS.any { term -> combined.contains(term) }
        }
        return matches >= 2
    }

    private fun isProhibitedNodeAction(
        node: ScreenNode,
        expectedLabel: String = "",
        typedText: String = ""
    ): Boolean {
        val combined = OutboundTextRedactor.normalizeForSecurityMatch(
            "${node.viewId} ${node.text} ${node.contentDescription} ${node.hintText} $expectedLabel $typedText"
        )
        return NORMALIZED_PROHIBITED_TERMS.any { term -> combined.contains(term) } ||
            PROHIBITED_WORD_REGEX.containsMatchIn(combined)
    }

    companion object {
        private const val MAX_TEXT_LENGTH = 160
        private const val MAX_TASK_LENGTH = 300
        private const val MAX_PROMPT_SCREEN_LENGTH = 6_000
        private const val MAX_LOG_LENGTH = 240
        private val PROHIBITED_WORD_REGEX = Regex("""\b(?:call|book)\b""")

        private val SENSITIVE_RESOURCE_HINTS = listOf(
            "password", "passcode", "pin", "otp", "verification", "cvv", "card_number", "credit_card"
        )

        private val SENSITIVE_SCREEN_TERMS = listOf(
            "كلمة المرور", "كلمة السر", "رمز التحقق", "كود التحقق", "رقم البطاقة",
            "password", "passcode", "otp", "verification code", "cvv", "two-factor"
        )

        private val OTP_EXPLICIT_TERMS = listOf(
            "رمز التحقق", "كود التحقق", "otp", "verification code", "cvv", "two-factor", "passcode"
        )

        private val STRICT_BLOCK_TERMS = listOf(
            "تسجيل الدخول", "كلمة المرور", "رمز التحقق", "الدفع", "بطاقة ائتمان", "حذف الحساب",
            "sign in", "log in", "password", "otp", "verification code", "checkout", "credit card", "pay now"
        )

        private val SEND_MESSAGE_TERMS = listOf(
            "إرسال", "ارسل", "ارسال", "مشاركة الرسالة", "إرسال رسالة",
            "send", "send_message", "send_sms", "compose_send"
        )
        private val SEND_MESSAGE_REGEX = Regex("""\b(?:send|send_message)\b""")

        private val PAYMENT_TERMS = listOf(
            "ادفع", "دفع", "شراء", "تأكيد الطلب", "تحويل مالي", "محفظة", "بطاقة ائتمان",
            "pay", "checkout", "purchase", "buy", "order_now", "transfer_money", "place_order"
        )

        private val DELETE_TERMS = listOf(
            "حذف", "مسح", "إزالة", "إلغاء التثبيت", "مسح البيانات", "حذف الحساب",
            "delete", "remove", "uninstall", "clear_data", "wipe", "delete_account"
        )

        private val SENSITIVE_SETTING_TERMS = listOf(
            "إعادة ضبط المصنع", "ضبط المصنع", "قفل الشاشة", "بصمة الإصبع", "تغيير كلمة المرور",
            "مسح جميع البيانات", "تثبيت تطبيقات غير معروفة", "خيارات المطور", "مشرف الجهاز",
            "factory reset", "erase all data", "screen lock", "fingerprint", "change password",
            "developer options", "device admin", "install unknown apps"
        )

        private val PROHIBITED_TARGET_TERMS = listOf(
            "اتصال", "اتصل", "مكالمة", "الموقع الإلكتروني", "اشتراك", "حجز",
            "dial", "website", "browser", "reserve", "subscribe", "call_button"
        )

        private val NORMALIZED_SENSITIVE_SCREEN_TERMS =
            SENSITIVE_SCREEN_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }
        private val NORMALIZED_OTP_EXPLICIT_TERMS =
            OTP_EXPLICIT_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }
        private val NORMALIZED_STRICT_BLOCK_TERMS =
            STRICT_BLOCK_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }
        private val NORMALIZED_SEND_MESSAGE_TERMS =
            SEND_MESSAGE_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }.distinct()
        private val NORMALIZED_PAYMENT_TERMS =
            PAYMENT_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }.distinct()
        private val NORMALIZED_DELETE_TERMS =
            DELETE_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }.distinct()
        private val NORMALIZED_SENSITIVE_SETTING_TERMS =
            SENSITIVE_SETTING_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }.distinct()
        private val NORMALIZED_PROHIBITED_TERMS =
            PROHIBITED_TARGET_TERMS.map { OutboundTextRedactor.normalizeForSecurityMatch(it) }.distinct()

        fun classifyNormalizedText(normalized: String): SensitiveActionCategory? = when {
            NORMALIZED_OTP_EXPLICIT_TERMS.any { normalized.contains(it) } ||
                NORMALIZED_SENSITIVE_SCREEN_TERMS.any { normalized.contains(it) } ->
                SensitiveActionCategory.OTP_OR_VERIFICATION
            NORMALIZED_SEND_MESSAGE_TERMS.any { normalized.contains(it) } ||
                SEND_MESSAGE_REGEX.containsMatchIn(normalized) ->
                SensitiveActionCategory.SEND_MESSAGE
            NORMALIZED_PAYMENT_TERMS.any { normalized.contains(it) } ->
                SensitiveActionCategory.PURCHASE_OR_PAYMENT
            NORMALIZED_DELETE_TERMS.any { normalized.contains(it) } ->
                SensitiveActionCategory.DELETE_OR_UNINSTALL
            NORMALIZED_SENSITIVE_SETTING_TERMS.any { normalized.contains(it) } ->
                SensitiveActionCategory.SENSITIVE_SETTING
            else -> null
        }

        fun isProhibitedOrSensitiveText(rawText: String): Boolean {
            if (rawText.isBlank()) return false
            val normalized = OutboundTextRedactor.normalizeForSecurityMatch(rawText)
            if (classifyNormalizedText(normalized) != null) return true
            return NORMALIZED_PROHIBITED_TERMS.any { normalized.contains(it) } ||
                PROHIBITED_WORD_REGEX.containsMatchIn(normalized)
        }
    }
}
