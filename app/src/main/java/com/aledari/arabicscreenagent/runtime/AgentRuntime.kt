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
import com.aledari.arabicscreenagent.storage.SessionConsentStore
import com.aledari.arabicscreenagent.voice.VoiceCommandProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
    private data class RunSession(
        val job: Job,
        val engine: AgentLoopEngine,
        val usesExternalAi: Boolean
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val stopLatch = RuntimeStopLatch()

    @Volatile
    private var serviceRef: AgentAccessibilityService? = null

    @Volatile
    private var activeSession: RunSession? = null

    private val externalConsentActive = AtomicBoolean(false)

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _agentState = MutableStateFlow<AgentState>(AgentState.Idle)
    val agentState: StateFlow<AgentState> = _agentState.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun isStopRequested(): Boolean =
        stopLatch.isRequested() || activeSession?.engine?.isStopRequested() == true

    fun attachService(service: AgentAccessibilityService) {
        serviceRef = service
        _serviceConnected.value = true
        appendLog("تم الاتصال بخدمة إمكانية الوصول.")
    }

    fun detachService(service: AgentAccessibilityService) {
        val sessionToStop: RunSession?
        synchronized(stateLock) {
            if (serviceRef !== service) return
            val active = activeSession
            if (active != null && active.job.isActive) {
                sessionToStop = active
                stopSessionLocked(active)
            } else {
                sessionToStop = null
            }
            serviceRef = null
            _serviceConnected.value = false
        }

        if (sessionToStop != null) {
            val lostPermState = AgentState.WaitingForUser(
                reasonArabic = "فُقدت صلاحية خدمة إمكانية الوصول",
                detailArabic = "تم فصل خدمة إمكانية الوصول أثناء التنفيذ؛ أُوقفت المهمة فوراً لحمايتك."
            )
            _agentState.value = lostPermState
            appendLog("توقفت المهمة فوراً بسبب فقدان صلاحية خدمة إمكانية الوصول.")
        }
        appendLog("تم فصل خدمة إمكانية الوصول.")
    }

    fun syncConsentFromSettings(context: Context) {
        val loaded = SecureProviderStore(context.applicationContext).load()
        val approved = loaded.kind != ProviderKind.LOCAL_DRY_RUN && loaded.externalScreenSharingApproved
        SessionConsentStore.setApproved(approved)
        externalConsentActive.set(approved)
        serviceRef?.setExternalMode(approved)

        if (!approved) {
            val sessionToStop = synchronized(stateLock) {
                val active = activeSession
                if (active != null && active.job.isActive && active.usesExternalAi) {
                    stopSessionLocked(active, revokeExternalConsent = true)
                    active
                } else {
                    null
                }
            }
            if (sessionToStop != null) {
                val revokedState = AgentState.WaitingForUser(
                    reasonArabic = "تم إلغاء موافقة الإرسال الخارجي",
                    detailArabic = "أُوقف الإرسال الخارجي والمهمة فوراً؛ يمكنك المتابعة بالوضع المحلي."
                )
                _agentState.value = revokedState
                serviceRef?.renderOverlayState(revokedState)
                appendLog("تم إلغاء موافقة الإرسال الخارجي وأُوقف الإرسال فوراً.")
            }
        }
    }

    fun revokeExternalConsent(context: Context) {
        val appContext = context.applicationContext
        SessionConsentStore.revoke()
        externalConsentActive.set(false)
        val store = SecureProviderStore(appContext)
        val current = store.load()
        store.save(current.copy(externalScreenSharingApproved = false))
        serviceRef?.setExternalMode(false)

        val sessionToStop = synchronized(stateLock) {
            val active = activeSession
            if (active != null && active.job.isActive && active.usesExternalAi) {
                stopSessionLocked(active, revokeExternalConsent = true)
                active
            } else {
                null
            }
        }
        if (sessionToStop != null) {
            val revokedState = AgentState.WaitingForUser(
                reasonArabic = "تم إلغاء موافقة الإرسال الخارجي",
                detailArabic = "أُوقف الإرسال الخارجي والمهمة فوراً بناءً على طلبك؛ يمكنك إعادة التفعيل من الإعدادات أو استخدام الوضع المحلي."
            )
            _agentState.value = revokedState
            serviceRef?.renderOverlayState(revokedState)
            appendLog("تم إلغاء موافقة الإرسال الخارجي وإيقاف المهمة فوراً.")
        } else {
            appendLog("تم إلغاء موافقة الإرسال الخارجي؛ الإرسال الخارجي متوقف الآن.")
        }
    }

    fun reportVoiceRecognitionSuccess() {
        appendLog(VoiceCommandProcessor.safeRecognitionLogEntry())
    }

    fun reportVoiceFailure() {
        val safeReason = VoiceCommandProcessor.GENERIC_FAILURE_MESSAGE
        appendLog(safeReason)
        if (!isTaskRunning()) {
            _agentState.value = AgentState.WaitingForUser(
                reasonArabic = "تعذر تنفيذ الأمر الصوتي",
                detailArabic = safeReason
            )
        }
    }

    fun reportUnsupportedLocalTask(@Suppress("UNUSED_PARAMETER") explanationArabic: String) {
        val safeExplanation = "تعذر تنفيذ المهمة في الوضع المحلي؛ يرجى مراجعة التطبيق الظاهر والمحاولة يدوياً."
        appendLog(safeExplanation)
        if (!isTaskRunning()) {
            _agentState.value = AgentState.WaitingForUser(
                reasonArabic = "المهمة غير مدعومة بالتنفيذ المحلي",
                detailArabic = safeExplanation
            )
        }
    }

    private fun isTaskRunning(): Boolean =
        synchronized(stateLock) { activeSession?.job?.isActive == true }

    fun startTask(context: Context, taskArabic: String) {
        val service = serviceRef
        if (service == null) {
            _agentState.value = AgentState.WaitingForUser(
                reasonArabic = "خدمة إمكانية الوصول غير مفعلة",
                detailArabic = "فعّل الخدمة من إعدادات الهاتف أو شاشة الصلاحيات (واسْمَح بالإعدادات المقيدة في HyperOS إن لزم)."
            )
            return
        }

        val appContext = context.applicationContext
        val loaded = SecureProviderStore(appContext).load()
        val config = loaded.copy(ownPackage = appContext.packageName)
        val externalSelected = config.kind != ProviderKind.LOCAL_DRY_RUN
        val externalApproved = externalSelected && config.externalScreenSharingApproved
        SessionConsentStore.setApproved(externalApproved)
        externalConsentActive.set(externalApproved)
        service.setExternalMode(externalApproved)

        val policy = SafetyPolicy(
            ownPackage = appContext.packageName,
            targetAppPackage = "",
            externalProviderSelected = externalSelected,
            allowExternalAi = externalApproved,
            allowUnverifiedWindowWithExplicitPreview = true,
            blockedPackages = emptySet()
        )
        val engine = AgentLoopEngine(
            screenReader = service,
            actionExecutor = service,
            aiProvider = AiProviderFactory.create(
                config = config,
                isConsentActive = { externalConsentActive.get() },
                readCurrentScreen = {
                    if (serviceRef === service && _serviceConnected.value) {
                        service.readCurrentScreen()
                    } else {
                        null
                    }
                }
            ),
            safetyGuard = SafetyGuard(policy),
            policy = policy,
            hasRequiredPermission = { serviceRef != null && _serviceConnected.value },
            isExternalConsentActive = { externalConsentActive.get() }
        )

        lateinit var session: RunSession
        val started = synchronized(stateLock) {
            if (activeSession?.job?.isActive == true) {
                false
            } else {
                _logs.value = emptyList()
                val job = scope.launch(start = CoroutineStart.LAZY) {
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
                        val shouldStopFgs = synchronized(stateLock) {
                            if (activeSession === session) {
                                activeSession = null
                                true
                            } else {
                                false
                            }
                        }
                        if (shouldStopFgs) {
                            runCatching { AgentForegroundService.stop(appContext) }
                        }
                    }
                }
                session = RunSession(job = job, engine = engine, usesExternalAi = externalApproved)
                stopLatch.resetForNewRun()
                activeSession = session
                true
            }
        }

        if (!started) {
            appendLog("توجد مهمة قيد التشغيل بالفعل.")
            return
        }

        runCatching { AgentForegroundService.start(appContext) }
        session.job.start()
    }

    fun resetToIdleIfNotRunning() {
        val isRunning = synchronized(stateLock) { activeSession?.job?.isActive == true }
        if (!isRunning) {
            _agentState.value = AgentState.Idle
        }
    }

    fun requestStop() {
        synchronized(stateLock) {
            val active = activeSession
            if (active != null) {
                stopSessionLocked(active)
            } else {
                stopLatch.requestStop()
            }
        }
        _agentState.value = AgentState.StoppedByUser
        serviceRef?.renderOverlayState(AgentState.StoppedByUser)
        appendLog("تم تفعيل الإيقاف الفوري.")
    }

    /** Must be called while holding [stateLock] to serialize stop against a new run. */
    private fun stopSessionLocked(
        session: RunSession,
        revokeExternalConsent: Boolean = false
    ) {
        stopLatch.requestStop()
        if (revokeExternalConsent) {
            session.engine.revokeExternalConsentAndStop()
        } else {
            session.engine.requestStop()
        }
        session.job.cancel()
        if (activeSession === session) activeSession = null
    }

    private fun appendLog(line: String) {
        val safeLine = OutboundTextRedactor.sanitize(line, 240)
        val current = _logs.value
        _logs.value = (current + safeLine).takeLast(80)
    }
}
