package com.aledari.arabicscreenagent.core.safety

import com.aledari.arabicscreenagent.core.llm.AgentPromptRequest
import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.StepRecord
import com.aledari.arabicscreenagent.core.model.WindowSecurityState

data class SafetyPolicy(
    val ownPackage: String = "com.aledari.arabicscreenagent",
    val targetAppPackage: String = MAPS_PACKAGE,
    val maxSteps: Int = 10,
    val minConfidence: Double = 0.70,
    /** Whether user configured a remote provider instead of LOCAL_DRY_RUN. */
    val externalProviderSelected: Boolean = false,
    /** Must remain false by default; remote providers still require explicit per-screen preview + approval. */
    val allowExternalAi: Boolean = false,
    /** When true with [allowExternalAi], UNKNOWN window state is handled via mandatory per-send preview + warning. */
    val allowUnverifiedWindowWithExplicitPreview: Boolean = false,
    /** When true, allows user-initiated launch and navigation across installed apps and Android Settings. */
    val allowAnyInstalledApp: Boolean = true,
    /** Sensitive system/installer packages blocked from automated clicks or background launches. */
    val blockedPackages: Set<String> = DEFAULT_BLOCKED_PACKAGES
) {
    val allowedPackages: Set<String> = if (targetAppPackage.isNotBlank()) {
        setOf(ownPackage, targetAppPackage)
    } else {
        setOf(ownPackage)
    }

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
    SENSITIVE_SETTING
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

    fun sanitize(raw: String, maxLength: Int = 200): String {
        if (raw.isBlank()) return raw
        var cleaned = SECRET_TOKEN_REGEX.replace(raw) { "[SECRET_REDACTED]" }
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
    fun inspectScreenBeforeAi(snapshot: ScreenSnapshot): GuardDecision {
        if (snapshot.activePackage.isBlank() ||
            snapshot.windowCount <= 0 ||
            snapshot.hasUnreadableWindow ||
            snapshot.nodes.isEmpty()
        ) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تعذرت قراءة عناصر الشاشة بوضوح أو وُجدت نافذة محجوبة الجذر. أوقفتُ التنفيذ لحمايتك، يرجى التحقق من الشاشة.",
                code = "SCREEN_UNREADABLE"
            )
        }

        if (snapshot.hasForeignOverlayWindow) {
            val detail = snapshot.foreignOverlayReason.ifBlank {
                "تم رصد نافذة متداخلة أو منبثقة فوق التطبيق."
            }
            return GuardDecision.StopAndAskUser(
                reasonArabic = "$detail أوقفتُ التنفيذ لحمايتك؛ أزل النافذة المتداخلة ثم أعد المحاولة.",
                code = "FOREIGN_OVERLAY_DETECTED"
            )
        }

        if (snapshot.windowSecurityState == WindowSecurityState.UNREADABLE_OR_RESTRICTED) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تعذّرت قراءة جذر النافذة أو قيّد النظام الوصول إليها (قد تكون محمية أو في حالة انتقال). تم الإيقاف تلقائياً دون قراءة أو إرسال أي محتوى.",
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

        if (snapshot.activePackage in policy.blockedPackages) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم رصد واجهة تثبيت الحزم أو النظام (${snapshot.activePackage}) لحماية جهازك.",
                code = "PACKAGE_BLOCKED_FOR_SECURITY"
            )
        }

        if (policy.targetAppPackage.isNotBlank() && snapshot.activePackage !in policy.allowedPackages) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "خرجت الواجهة عن النطاق المسموح في النسخة الأولية (${snapshot.activePackage}). تم التوقف لطلب تدخلك.",
                code = "PACKAGE_NOT_ALLOWED"
            )
        }

        if (hasOtpOrVerificationSignal(snapshot.nodes)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تم رصد شاشة لرمز تحقق (OTP/PIN) أو بيانات تسجيل دخول. توقفتُ فوراً لتتعامل معها بنفسك.",
                code = "CREDENTIAL_OR_OTP_PROTECTED"
            )
        }

        if (hasSensitiveContextSignal(snapshot.nodes)) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "ظهرت شاشة تتعلق بتسجيل الدخول أو الدفع أو التحقق أو الأذونات. أرجو مراجعتها وإكمالها يدوياً.",
                code = "SENSITIVE_CONTEXT_DETECTED"
            )
        }

        if (policy.externalProviderSelected && !policy.allowExternalAi) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "إرسال البيانات إلى مزوّد خارجي معطل افتراضياً ولم تتم الموافقة عليه. استخدم الوضع المحلي التجريبي.",
                code = "EXTERNAL_CONSENT_REQUIRED"
            )
        }

        if (policy.allowExternalAi) {
            if (snapshot.activePackage == policy.ownPackage) {
                return GuardDecision.StopAndAskUser(
                    reasonArabic = "ممنوع إرسال شاشة تطبيق «مساعد الشاشة الشخصي» نفسه إلى أي مزود خارجي. أوقفتُ المهمة لحماية مفاتيحك وإعداداتك.",
                    code = "OWN_APP_SCREEN_NOT_SHARED"
                )
            }

            if (snapshot.windowSecurityState == WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS &&
                !policy.allowUnverifiedWindowWithExplicitPreview
            ) {
                return GuardDecision.StopAndAskUser(
                    reasonArabic = "حالة حماية نافذة التطبيق (${snapshot.windowSecurityState}) غير معروفة لأن أندرويد لا يتيح التحقق من FLAG_SECURE دون تصوير الشاشة؛ لذا مُنع الإرسال لمزوّد خارجي حفاظاً على الخصوصية. الوضع المحلي متاح.",
                    code = "WINDOW_SECURITY_UNKNOWN_EXTERNAL_BLOCKED"
                )
            }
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
        history: List<StepRecord>
    ): GuardDecision {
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

        return when (action) {
            is AgentAction.AskUser -> GuardDecision.StopAndAskUser(
                reasonArabic = action.reason.ifBlank { "الوكيل غير متأكد من الخطوة التالية ويطلب تدخلك." },
                code = "AGENT_UNCERTAIN"
            )

            is AgentAction.Done, is AgentAction.Fail -> GuardDecision.Allow

            is AgentAction.OpenApp -> {
                if (action.packageName in policy.blockedPackages) {
                    GuardDecision.StopAndAskUser(
                        reasonArabic = "محاولة فتح تطبيق محظور أمنياً (${action.packageName}).",
                        code = "TARGET_APP_BLOCKED"
                    )
                } else if (policy.targetAppPackage.isNotBlank() && action.packageName != policy.targetAppPackage) {
                    GuardDecision.StopAndAskUser(
                        reasonArabic = "محاولة فتح تطبيق خارج النطاق المسموح (${action.packageName}). مسموح بخرائط Google فقط.",
                        code = "TARGET_APP_FORBIDDEN"
                    )
                } else {
                    GuardDecision.Allow
                }
            }

            is AgentAction.Scroll, is AgentAction.NavigateBack -> {
                if (snapshot.activePackage in policy.blockedPackages) {
                    GuardDecision.StopAndAskUser(
                        reasonArabic = "لا يمكن التفاعل مع شاشة محظورة أمنياً (${snapshot.activePackage}).",
                        code = "ACTION_ON_BLOCKED_PACKAGE"
                    )
                } else if (policy.targetAppPackage.isNotBlank() && snapshot.activePackage != policy.targetAppPackage) {
                    GuardDecision.StopAndAskUser(
                        reasonArabic = "التمرير أو الرجوع مسموح فقط داخل خرائط Google في هذه النسخة.",
                        code = "ACTION_OUTSIDE_MAPS"
                    )
                } else {
                    GuardDecision.Allow
                }
            }

            is AgentAction.TapNode -> validateTargetNode(
                nodeId = action.nodeId,
                expectedLabel = action.expectedLabel,
                confidence = action.confidence,
                requireEditable = false,
                typedText = "",
                snapshot = snapshot
            )

            is AgentAction.TypeText -> validateTargetNode(
                nodeId = action.nodeId,
                expectedLabel = action.expectedLabel,
                confidence = action.confidence,
                requireEditable = true,
                typedText = action.text,
                snapshot = snapshot
            )
        }
    }

    private fun validateTargetNode(
        nodeId: Int,
        expectedLabel: String,
        confidence: Double,
        requireEditable: Boolean,
        typedText: String,
        snapshot: ScreenSnapshot
    ): GuardDecision {
        if (snapshot.activePackage in policy.blockedPackages) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "لا يُسمح بالتفاعل مع عناصر في شاشة محظورة أمنياً (${snapshot.activePackage}).",
                code = "ACTION_ON_BLOCKED_PACKAGE"
            )
        }

        if (policy.targetAppPackage.isNotBlank() && snapshot.activePackage != policy.targetAppPackage) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "لا يُسمح بالتفاعل مع عناصر خارج خرائط Google في النسخة الأولية.",
                code = "ACTION_OUTSIDE_MAPS"
            )
        }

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
                reasonArabic = "العنصر المختار حساس أو مخصص لكلمة مرور أو رمز تحقق؛ توقفتُ لتتعامل معه بنفسك.",
                code = "SENSITIVE_TARGET_NODE"
            )
        }

        if (requireEditable && !target.isEditable) {
            return GuardDecision.StopAndAskUser(
                reasonArabic = "العنصر المختار للكتابة (${target.bestLabel()}) غير قابل لتحرير النص.",
                code = "TARGET_NOT_EDITABLE"
            )
        }

        if (expectedLabel.isNotBlank() && !labelsAlign(target, expectedLabel)) {
            val safeExpected = OutboundTextRedactor.sanitize(expectedLabel, MAX_TEXT_LENGTH)
            val safeLive = OutboundTextRedactor.sanitize(target.bestLabel(), MAX_TEXT_LENGTH)
            return GuardDecision.StopAndAskUser(
                reasonArabic = "تغير محتوى العنصر المستهدف عن المتوقع ('$safeExpected' مقابل '$safeLive'). يرجى التدخل.",
                code = "ELEMENT_MISMATCH"
            )
        }

        val sensitiveCategory = classifySensitiveAction(target, expectedLabel, typedText)
        if (sensitiveCategory != null) {
            val safeLabel = OutboundTextRedactor.sanitize(target.bestLabel(), MAX_TEXT_LENGTH)
            return when (sensitiveCategory) {
                SensitiveActionCategory.SEND_MESSAGE -> GuardDecision.StopAndAskUser(
                    reasonArabic = "العنصر '$safeLabel' يتعلق بإرسال رسالة. أوقفتُ التنفيذ لطلب موافقتك الصريحة أولاً.",
                    code = "CONFIRMATION_REQUIRED_SEND_MESSAGE"
                )
                SensitiveActionCategory.PURCHASE_OR_PAYMENT -> GuardDecision.StopAndAskUser(
                    reasonArabic = "العنصر '$safeLabel' يتعلق بعملية دفع أو شراء أو تحويل مالي. أوقفتُ التنفيذ لطلب موافقتك الصريحة أولاً.",
                    code = "CONFIRMATION_REQUIRED_PAYMENT"
                )
                SensitiveActionCategory.DELETE_OR_UNINSTALL -> GuardDecision.StopAndAskUser(
                    reasonArabic = "العنصر '$safeLabel' يتعلق بحذف بيانات أو إزالة تطبيق. أوقفتُ التنفيذ لطلب موافقتك الصريحة أولاً.",
                    code = "CONFIRMATION_REQUIRED_DELETE"
                )
                SensitiveActionCategory.SENSITIVE_SETTING -> GuardDecision.StopAndAskUser(
                    reasonArabic = "العنصر '$safeLabel' يتعلق بتعديل إعداد نظام حساس (أمان/قفل/حسابات/ضبط المصنع). أوقفتُ التنفيذ لطلب موافقتك ومتابعتك يدوياً.",
                    code = "CONFIRMATION_REQUIRED_SENSITIVE_SETTING"
                )
            }
        }

        if (isProhibitedNodeAction(target, expectedLabel, typedText)) {
            val safeLabel = OutboundTextRedactor.sanitize(target.bestLabel(), MAX_TEXT_LENGTH)
            return GuardDecision.StopAndAskUser(
                reasonArabic = "العنصر '$safeLabel' محظور أمنياً في الوضع الآلي (مثل إجراء مكالمة هاتفية مباشرة أو اشتراك). توقفتُ لطلب تدخلك يدوياً.",
                code = "PROHIBITED_ACTION_TARGET"
            )
        }

        return GuardDecision.Allow
    }

    private fun classifySensitiveAction(
        node: ScreenNode,
        expectedLabel: String = "",
        typedText: String = ""
    ): SensitiveActionCategory? {
        val combined = "${node.viewId} ${node.text} ${node.contentDescription} ${node.hintText} $expectedLabel $typedText".lowercase()
        return when {
            SEND_MESSAGE_TERMS.any { combined.contains(it) } || SEND_MESSAGE_REGEX.containsMatchIn(combined) ->
                SensitiveActionCategory.SEND_MESSAGE
            PAYMENT_TERMS.any { combined.contains(it) } ->
                SensitiveActionCategory.PURCHASE_OR_PAYMENT
            DELETE_TERMS.any { combined.contains(it) } ->
                SensitiveActionCategory.DELETE_OR_UNINSTALL
            SENSITIVE_SETTING_TERMS.any { combined.contains(it) } ->
                SensitiveActionCategory.SENSITIVE_SETTING
            else -> null
        }
    }

    private fun labelsAlign(node: ScreenNode, expectedLabel: String): Boolean {
        val expected = expectedLabel.trim().lowercase()
        val candidates = listOf(node.text, node.contentDescription, node.hintText, node.viewId)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        return candidates.any { candidate ->
            candidate.contains(expected) || expected.contains(candidate)
        }
    }

    private fun hasOtpOrVerificationSignal(nodes: List<ScreenNode>): Boolean {
        return nodes.any { node ->
            node.isEditable && (
                SENSITIVE_RESOURCE_HINTS.any { hint -> node.viewId.lowercase().contains(hint) } ||
                    SENSITIVE_SCREEN_TERMS.any { term -> node.bestLabel().lowercase().contains(term) }
                )
        }
    }

    private fun hasSensitiveContextSignal(nodes: List<ScreenNode>): Boolean {
        val matches = nodes.count { node ->
            val combined = "${node.viewId} ${node.text} ${node.contentDescription}".lowercase()
            STRICT_BLOCK_TERMS.any { term -> combined.contains(term) }
        }
        return matches >= 2
    }

    private fun isProhibitedNodeAction(
        node: ScreenNode,
        expectedLabel: String = "",
        typedText: String = ""
    ): Boolean {
        val combined = "${node.viewId} ${node.text} ${node.contentDescription} ${node.hintText} $expectedLabel $typedText".lowercase()
        return PROHIBITED_TARGET_TERMS.any { term -> combined.contains(term) } ||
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
    }
}
