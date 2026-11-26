package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.core.llm.ProviderKind

/**
 * Pure permission state tracking and rationale catalog for [PermissionsActivity].
 * Keeps runtime denial/approximate-location detection deterministic and unit-testable.
 */
enum class RuntimePermissionState {
    GRANTED,
    GRANTED_APPROXIMATE_ONLY,
    NOT_REQUESTED,
    DENIED_CAN_RETRY,
    DENIED_PERMANENTLY,
    NOT_REQUIRED_ON_OS
}

data class RuntimePermissionRecord(
    val hasRequestedBefore: Boolean = false,
    val sawRationale: Boolean = false,
    val deniedWithoutRationaleCount: Int = 0
)

data class InternetPolicySummary(
    val badgeText: String,
    val statusText: String,
    val isActiveExternal: Boolean
)

data class PermissionRationaleSpec(
    val id: String,
    val titleArabic: String,
    val androidPermissionLabel: String,
    val explanationArabic: String,
    val riskArabic: String,
    val currentUsageGuaranteeArabic: String
) {
    fun buildPrePromptDialogMessage(): String = buildString {
        appendLine(explanationArabic)
        appendLine()
        appendLine("المخاطر المحتملة: $riskArabic")
        appendLine()
        appendLine("ضمان الخصوصية الحالي: $currentUsageGuaranteeArabic")
        appendLine()
        append("بعد المتابعة ستظهر لك نافذة نظام Android الأصلية لتختار الموافقة أو الرفض بنفسك.")
    }
}

object PermissionStatusResolver {

    fun recordPromptOutcome(
        granted: Boolean,
        shouldShowRationale: Boolean,
        previous: RuntimePermissionRecord
    ): RuntimePermissionRecord {
        if (granted) {
            return RuntimePermissionRecord(
                hasRequestedBefore = true,
                sawRationale = false,
                deniedWithoutRationaleCount = 0
            )
        }
        return if (shouldShowRationale) {
            RuntimePermissionRecord(
                hasRequestedBefore = true,
                sawRationale = true,
                deniedWithoutRationaleCount = previous.deniedWithoutRationaleCount
            )
        } else {
            RuntimePermissionRecord(
                hasRequestedBefore = true,
                sawRationale = previous.sawRationale,
                deniedWithoutRationaleCount = previous.deniedWithoutRationaleCount + 1
            )
        }
    }

    fun resolveRuntimeState(
        sdkInt: Int,
        minRequiredSdk: Int,
        isGranted: Boolean,
        shouldShowRationale: Boolean,
        record: RuntimePermissionRecord
    ): RuntimePermissionState {
        if (sdkInt < minRequiredSdk) return RuntimePermissionState.NOT_REQUIRED_ON_OS
        if (isGranted) return RuntimePermissionState.GRANTED
        if (!record.hasRequestedBefore) return RuntimePermissionState.NOT_REQUESTED
        if (shouldShowRationale) return RuntimePermissionState.DENIED_CAN_RETRY
        return if (record.sawRationale || record.deniedWithoutRationaleCount >= 2) {
            RuntimePermissionState.DENIED_PERMANENTLY
        } else {
            RuntimePermissionState.DENIED_CAN_RETRY
        }
    }

    fun resolveLocationState(
        coarseGranted: Boolean,
        fineGranted: Boolean,
        shouldShowCoarseRationale: Boolean,
        shouldShowFineRationale: Boolean,
        record: RuntimePermissionRecord
    ): RuntimePermissionState {
        if (fineGranted && coarseGranted) return RuntimePermissionState.GRANTED
        if (coarseGranted) return RuntimePermissionState.GRANTED_APPROXIMATE_ONLY
        return resolveRuntimeState(
            sdkInt = 31,
            minRequiredSdk = 1,
            isGranted = false,
            shouldShowRationale = shouldShowCoarseRationale || shouldShowFineRationale,
            record = record
        )
    }

    fun resolveInternetSummary(
        kind: ProviderKind,
        externalScreenSharingApproved: Boolean
    ): InternetPolicySummary = when {
        kind == ProviderKind.LOCAL_DRY_RUN -> InternetPolicySummary(
            badgeText = "معطّل محلياً",
            statusText = "صلاحية INTERNET ممنوحة وقت التثبيت في Android، لكنها مقفولة برمجياً لأن التطبيق يعمل الآن بالوضع المحلي التجريبي ولا يرسل أي بيانات للإنترنت.",
            isActiveExternal = false
        )
        !externalScreenSharingApproved -> InternetPolicySummary(
            badgeText = "مقفل دون موافقة",
            statusText = "تم اختيار مزود خارجي، لكن خيار الإرسال الخارجي غير مفعل في الإعدادات؛ لذا تبقى اتصالات الشبكة ممنوعة.",
            isActiveExternal = false
        )
        else -> InternetPolicySummary(
            badgeText = "مفعّل (يمكن الإلغاء)",
            statusText = "الاتصال الخارجي مفعّل بموافقتك داخل خرائط Google دون مراجعة قبل كل خطوة؛ ويمكنك إلغاء الموافقة في أي وقت لإيقاف الإرسال فوراً.",
            isActiveExternal = true
        )
    }
}

object PermissionCatalog {

    val accessibilitySpec = PermissionRationaleSpec(
        id = "accessibility",
        titleArabic = "خدمة إمكانية الوصول (AccessibilityService)",
        androidPermissionLabel = "BIND_ACCESSIBILITY_SERVICE • إعدادات الوصول الخاصة",
        explanationArabic = "تسمح للمساعد بقراءة عناصر النصوص الظاهرة على الشاشة وتنفيذ النقر والكتابة والتمرير داخل خرائط Google، وإظهار زر الإيقاف الفوري العائم.",
        riskArabic = "تتيح قراءة النصوص وتنفيذ التفاعلات على الشاشة؛ وقد يتطلب Android 16/HyperOS فك «الإعدادات المقيدة» من معلومات التطبيق لأن التثبيت تم بصيغة APK.",
        currentUsageGuaranteeArabic = "تصوير الشاشة معطّل عمداً (canTakeScreenshot=false)، وتحظر القراءة واللمس تلقائياً في شاشات الدفع وكلمات المرور والحقول الحساسة وخارج خرائط Google."
    )

    val notificationsSpec = PermissionRationaleSpec(
        id = "notifications",
        titleArabic = "الإشعارات (POST_NOTIFICATIONS)",
        androidPermissionLabel = "POST_NOTIFICATIONS • وقت التشغيل (Android 13–16)",
        explanationArabic = "تسمح بإظهار إشعار الخدمة الأمامية أثناء تنفيذ المهمة، مما يوفّر لك زر «إيقاف فوري» إضافي من شريط الإشعارات.",
        riskArabic = "إمكانية إظهار إشعارات من التطبيق أثناء عمله فقط.",
        currentUsageGuaranteeArabic = "اختيارية بالكامل؛ إذا رفضتها يحترم التطبيق قرارك ويعمل المساعد محلياً دون إشعارات ودون إعادة طلب مزعجة."
    )

    val microphoneSpec = PermissionRationaleSpec(
        id = "microphone",
        titleArabic = "المايكروفون (RECORD_AUDIO)",
        androidPermissionLabel = "RECORD_AUDIO • وقت التشغيل (Dangerous)",
        explanationArabic = "تتيح بدء الاستماع للأمر الصوتي عند ضغطك على زر الميكروفون فقط (بدون استماع دائم بالخلفية) وتنفيذ المهمة مباشرةً بعد تحويل الصوت إلى نص.",
        riskArabic = "خدمة التعرف على الكلام في الهاتف قد ترسل الصوت خارج الجهاز لتحويله إلى نص، وتُفعّل الصلاحية قراءة المايكروفون لحظة الضغط فقط.",
        currentUsageGuaranteeArabic = "لا يحفظ التطبيق أي تسجيلات صوتية أبداً، ولا يعمل المايكروفون في الخلفية؛ إذا رفضتَ الصلاحية يمكنك الاعتماد على الكتابة اليدوية."
    )

    val locationSpec = PermissionRationaleSpec(
        id = "location",
        titleArabic = "الموقع الجغرافي أثناء الاستخدام",
        androidPermissionLabel = "ACCESS_COARSE_LOCATION و ACCESS_FINE_LOCATION • وقت التشغيل",
        explanationArabic = "تسمح في Android 12–16 باختيار «موقع دقيق» أو «موقع تقريبي» أو «رفض» لتطبيقات الخرائط والتوجيه المخصصة مستقبلًا.",
        riskArabic = "كشف موقعك الجغرافي التقريبي أو الدقيق للتطبيق.",
        currentUsageGuaranteeArabic = "لا يقرأ التطبيق موقعك ولا يشاركه إطلاقاً حاليًا (خرائط Google تعتمد على موقعها الخاص). الإذن هنا لتجربتك والتحكم الشخصي فقط، دون طلب موقع الخلفية."
    )

    val cameraSpec = PermissionRationaleSpec(
        id = "camera",
        titleArabic = "الكاميرا (CAMERA)",
        androidPermissionLabel = "CAMERA • وقت التشغيل (Dangerous)",
        explanationArabic = "تتيح استخدام الكاميرا مستقبلاً فقط إذا طلبتَ إضافة ميزة تعتمد على التصوير.",
        riskArabic = "إمكانية التقاط صور أو فيديو عبر عدسة الكاميرا.",
        currentUsageGuaranteeArabic = "لا يفتح التطبيق الكاميرا ولا يلتقط أي صورة حاليًا حتى بعد الموافقة؛ زر الطلب هنا لتجربتك والتحكم المباشر فقط."
    )

    val batteryOptimizationSpec = PermissionRationaleSpec(
        id = "battery",
        titleArabic = "استثناء تحسين البطارية (HyperOS / Doze)",
        androidPermissionLabel = "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS • إعدادات النظام",
        explanationArabic = "يسمح للتطبيق بالبقاء مستقراً دون أن يوقفه نظام توفير الطاقة في HyperOS أو Android 16 أثناء تنفيذ خطوات مهمة طويلة.",
        riskArabic = "قد يزيد استهلاك البطارية قليلاً إذا نُسيت الخدمة قيد التشغيل، ويبقى التطبيق محكوماً بالخدمة الأمامية فقط أثناء المهام.",
        currentUsageGuaranteeArabic = "لا يُفعّل تلقائياً؛ تفتحه أنت يدوياً ويمكنك إلغاؤه في أي لحظة من إعدادات البطارية للتطبيق."
    )
}
