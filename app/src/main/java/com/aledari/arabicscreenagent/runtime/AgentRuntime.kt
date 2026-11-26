package com.aledari.arabicscreenagent.runtime

import android.content.Context
import com.aledari.arabicscreenagent.accessibility.AgentAccessibilityService
import com.aledari.arabicscreenagent.core.agent.AgentLoopEngine
import com.aledari.arabicscreenagent.core.llm.AiProviderFactory
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import com.aledari.arabicscreenagent.core.model.AgentState
import com.aledari.arabicscreenagent.core.safety.OutboundTextRedactor
import com.aledari.arabicscreenagent.core.safety.SafetyGuard
import com.aledari.arabicscreenagent.core.safety.SafetyPolicy
import com.aledari.arabicscreenagent.service.AgentForegroundService
import com.aledari.arabicscreenagent.storage.SecureProviderStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates lifecycle between UI activities, AccessibilityService, ForegroundService,
 * voice execution triggers, live consent revocation, and the core execution loop.
 */
object AgentRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var serviceRef: AgentAccessibilityService? = null
    private var activeJob: Job? = null
    private var activeEngine: AgentLoopEngine? = null
    private var activeRunUsesExternalAi: Boolean = false

    private val externalConsentActive = AtomicBoolean(false)

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _agentState = MutableStateFlow<AgentState>(AgentState.Idle)
    val agentState: StateFlow<AgentState> = _agentState.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun attachService(service: AgentAccessibilityService) {
        serviceRef = service
        _serviceConnected.value = true
        appendLog("تم الاتصال بخدمة إمكانية الوصول.")
    }

    fun detachService(service: AgentAccessibilityService) {
        if (serviceRef === service) {
            val wasRunning = activeJob?.isActive == true
            if (wasRunning) {
                activeEngine?.requestStop()
                activeJob?.cancel()
                activeJob = null
                activeRunUsesExternalAi = false
                val lostPermState = AgentState.WaitingForUser(
                    reasonArabic = "فُقدت صلاحية خدمة إمكانية الوصول",
                    detailArabic = "تم فصل خدمة إمكانية الوصول أثناء التنفيذ؛ أُوقفت المهمة فوراً لحمايتك."
                )
                _agentState.value = lostPermState
                appendLog("توقفت المهمة فوراً بسبب فقدان صلاحية خدمة إمكانية الوصول.")
            }
            serviceRef = null
            _serviceConnected.value = false
            appendLog("تم فصل خدمة إمكانية الوصول.")
        }
    }

    fun syncConsentFromSettings(context: Context) {
        val loaded = SecureProviderStore(context.applicationContext).load()
        val approved = loaded.kind != ProviderKind.LOCAL_DRY_RUN && loaded.externalScreenSharingApproved
        externalConsentActive.set(approved)
        serviceRef?.setExternalMode(approved)
        if (!approved && activeJob?.isActive == true && activeRunUsesExternalAi) {
            activeEngine?.revokeExternalConsentAndStop()
            activeJob?.cancel()
            activeJob = null
            activeRunUsesExternalAi = false
            val revokedState = AgentState.WaitingForUser(
                reasonArabic = "تم إلغاء موافقة الإرسال الخارجي",
                detailArabic = "أُوقف الإرسال الخارجي والمهمة فوراً؛ يمكنك المتابعة بالوضع المحلي."
            )
            _agentState.value = revokedState
            serviceRef?.renderOverlayState(revokedState)
            appendLog("تم إلغاء موافقة الإرسال الخارجي وأُوقف الإرسال فوراً.")
        }
    }

    fun revokeExternalConsent(context: Context) {
        val appContext = context.applicationContext
        externalConsentActive.set(false)
        val store = SecureProviderStore(appContext)
        val current = store.load()
        if (current.externalScreenSharingApproved) {
            store.save(current.copy(externalScreenSharingApproved = false))
        }
        serviceRef?.setExternalMode(false)

        if (activeJob?.isActive == true && activeRunUsesExternalAi) {
            activeEngine?.revokeExternalConsentAndStop()
            activeJob?.cancel()
            activeJob = null
            activeRunUsesExternalAi = false
            val revokedState = AgentState.WaitingForUser(
                reasonArabic = "تم إلغاء موافقة الإرسال الخارجي",
                detailArabic = "أُوقف الإرسال الخارجي والمهمة فوراً بناءً على طلبك؛ يمكنك إعادة التفعيل من الإعدادات أو استخدام الوضع المحلي."
            )
            _agentState.value = revokedState
            serviceRef?.renderOverlayState(revokedState)
        } else {
            appendLog("تم إلغاء موافقة الإرسال الخارجي؛ الإرسال الخارجي متوقف الآن.")
            return
        }
        appendLog("تم إلغاء موافقة الإرسال الخارجي وإيقاف المهمة فوراً.")
    }

    fun reportVoiceRecognitionSuccess(transcript: String) {
        appendLog("الأمر الصوتي المفهوم: $transcript")
    }

    fun reportVoiceFailure(reasonArabic: String) {
        appendLog("تعذر الأمر الصوتي: $reasonArabic")
        if (activeJob?.isActive != true) {
            _agentState.value = AgentState.WaitingForUser(
                reasonArabic = "تعذر تنفيذ الأمر الصوتي",
                detailArabic = reasonArabic
            )
        }
    }

    fun reportUnsupportedLocalTask(explanationArabic: String) {
        appendLog(explanationArabic)
        if (activeJob?.isActive != true) {
            _agentState.value = AgentState.WaitingForUser(
                reasonArabic = "المهمة غير مدعومة بالتنفيذ المحلي",
                detailArabic = explanationArabic
            )
        }
    }

    fun startTask(context: Context, taskArabic: String) {
        val service = serviceRef
        if (service == null) {
            _agentState.value = AgentState.WaitingForUser(
                reasonArabic = "خدمة إمكانية الوصول غير مفعلة",
                detailArabic = "فعّل الخدمة من إعدادات الهاتف أو شاشة الصلاحيات (واسْمَح بالإعدادات المقيدة في HyperOS إن لزم)."
            )
            return
        }

        if (activeJob?.isActive == true) {
            appendLog("توجد مهمة قيد التشغيل بالفعل.")
            return
        }

        val appContext = context.applicationContext
        val loaded = SecureProviderStore(appContext).load()
        val config = loaded.copy(ownPackage = appContext.packageName)
        val externalSelected = config.kind != ProviderKind.LOCAL_DRY_RUN
        val externalApproved = externalSelected && config.externalScreenSharingApproved
        externalConsentActive.set(externalApproved)
        service.setExternalMode(externalApproved)
        activeRunUsesExternalAi = externalApproved

        val resolvedTarget = resolveTargetPackageForTask(taskArabic)
        val policy = SafetyPolicy(
            ownPackage = appContext.packageName,
            targetAppPackage = resolvedTarget,
            externalProviderSelected = externalSelected,
            allowExternalAi = externalApproved,
            allowUnverifiedWindowWithExplicitPreview = externalApproved,
            allowAnyInstalledApp = true
        )
        val engine = AgentLoopEngine(
            screenReader = service,
            actionExecutor = service,
            aiProvider = AiProviderFactory.create(config) { externalConsentActive.get() },
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            hasRequiredPermission = { serviceRef != null && _serviceConnected.value },
            isExternalConsentActive = { externalConsentActive.get() }
        )
        activeEngine = engine
        _logs.value = emptyList()

        runCatching { AgentForegroundService.start(appContext) }

        activeJob = scope.launch {
            try {
                engine.run(
                    taskArabic = taskArabic,
                    onStateChanged = { newState ->
                        _agentState.value = newState
                        service.renderOverlayState(newState)
                    },
                    onLog = { entry -> appendLog(entry) }
                )
            } finally {
                activeRunUsesExternalAi = false
                runCatching { AgentForegroundService.stop(appContext) }
            }
        }
    }

    fun resetToIdleIfNotRunning() {
        if (activeJob?.isActive != true) {
            _agentState.value = AgentState.Idle
        }
    }

    fun requestStop() {
        activeEngine?.requestStop()
        activeJob?.cancel()
        activeJob = null
        activeRunUsesExternalAi = false
        _agentState.value = AgentState.StoppedByUser
        serviceRef?.renderOverlayState(AgentState.StoppedByUser)
        appendLog("تم تفعيل الإيقاف الفوري.")
    }

    private fun appendLog(line: String) {
        val safeLine = OutboundTextRedactor.sanitize(line, 240)
        val current = _logs.value
        _logs.value = (current + safeLine).takeLast(80)
    }

    private fun resolveTargetPackageForTask(taskArabic: String): String {
        val lower = taskArabic.lowercase()
        return when {
            lower.contains("ساعة") || lower.contains("منبه") || lower.contains("clock") -> "com.android.deskclock"
            lower.contains("حاسبة") || lower.contains("calculator") -> "com.miui.calculator"
            lower.contains("إعدادات") || lower.contains("اعدادات") || lower.contains("settings") || lower.contains("ضبط") -> "com.android.settings"
            lower.contains("خرائط") || lower.contains("maps") || lower.contains("صيدلية") || lower.contains("وقود") -> SafetyPolicy.MAPS_PACKAGE
            else -> ""
        }
    }
}
