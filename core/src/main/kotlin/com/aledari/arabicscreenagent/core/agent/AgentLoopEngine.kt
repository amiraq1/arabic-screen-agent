package com.aledari.arabicscreenagent.core.agent

import com.aledari.arabicscreenagent.core.format.ScreenSerializer
import com.aledari.arabicscreenagent.core.llm.AgentPromptRequest
import com.aledari.arabicscreenagent.core.llm.AiDecisionResult
import com.aledari.arabicscreenagent.core.llm.AiProvider
import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.AgentState
import com.aledari.arabicscreenagent.core.model.ExecutionOutcome
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.StepRecord
import com.aledari.arabicscreenagent.core.model.WindowSecurityState
import com.aledari.arabicscreenagent.core.safety.GuardDecision
import com.aledari.arabicscreenagent.core.safety.OutboundTextRedactor
import com.aledari.arabicscreenagent.core.safety.RevalidationOutcome
import com.aledari.arabicscreenagent.core.safety.SafetyGuard
import com.aledari.arabicscreenagent.core.safety.SafetyPolicy
import com.aledari.arabicscreenagent.core.safety.SnapshotRevalidator
import com.aledari.arabicscreenagent.core.safety.TextVerificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

interface ScreenReader {
    suspend fun readCurrentScreen(): ScreenSnapshot?

    /**
     * Suspends until a UI change event may have occurred or [maxWaitMs] elapses.
     * Implementations backed by AccessibilityEvent can wake up immediately.
     */
    suspend fun awaitUiChangeSignal(maxWaitMs: Long) {
        delay(maxWaitMs)
    }
}

interface ActionExecutor {
    suspend fun execute(action: AgentAction, snapshot: ScreenSnapshot): ExecutionOutcome
}

data class WaitConfig(
    val openAppTimeoutMs: Long = 5_000L,
    val interactionTimeoutMs: Long = 3_500L,
    val searchSubmitTimeoutMs: Long = 4_500L,
    val pollIntervalMs: Long = 200L,
    val maxStaleReReadsPerStep: Int = 1
)

private sealed class WaitResult {
    data class Changed(val snapshot: ScreenSnapshot) : WaitResult()
    data object Interrupted : WaitResult()
    data object TimedOut : WaitResult()
    data class Unreadable(val reason: String) : WaitResult()
}

/**
 * Coordinates the Observe -> Guard -> Plan -> Revalidate -> Act -> WaitForChange loop
 * with immediate kill-switch interruption, live permission checks, and instant consent revocation.
 */
class AgentLoopEngine(
    private val screenReader: ScreenReader,
    private val actionExecutor: ActionExecutor,
    private val aiProvider: AiProvider,
    private val safetyGuard: SafetyGuard,
    private val policy: SafetyPolicy = SafetyPolicy(),
    private val waitConfig: WaitConfig = WaitConfig(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val hasRequiredPermission: () -> Boolean = { true },
    private val isExternalConsentActive: () -> Boolean = { policy.allowExternalAi }
) {
    private val stopRequested = AtomicBoolean(false)
    private val consentRevoked = AtomicBoolean(false)

    @Volatile
    private var stopSignal: CompletableDeferred<Unit> = CompletableDeferred()

    fun requestStop() {
        stopRequested.set(true)
        stopSignal.complete(Unit)
        aiProvider.cancelPending()
    }

    fun revokeExternalConsentAndStop() {
        consentRevoked.set(true)
        requestStop()
    }

    fun isStopRequested(): Boolean = stopRequested.get()

    suspend fun run(
        taskArabic: String,
        onStateChanged: (AgentState) -> Unit,
        onLog: (String) -> Unit
    ): AgentState {
        stopRequested.set(false)
        consentRevoked.set(false)
        stopSignal = CompletableDeferred()

        val trimmedTask = taskArabic.trim()
        if (trimmedTask.isBlank()) {
            val failed = AgentState.Failed("يرجى كتابة أو قول المهمة المطلوبة بالعربية أولاً.")
            onStateChanged(failed)
            return failed
        }

        val history = mutableListOf<StepRecord>()
        onLog("بدء المهمة عبر المزود: ${aiProvider.providerName}")

        var step = 1
        var staleRetriesForCurrentStep = 0

        try {
        while (step <= policy.maxSteps) {
            stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

            onStateChanged(AgentState.Running(step, policy.maxSteps, "جاري قراءة الشاشة..."))
            val snapshot = screenReader.readCurrentScreen()
            stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

            if (snapshot == null) {
                return finishWaiting(
                    reason = "تعذرت قراءة الشاشة الحالية",
                    detail = "تأكد من تفعيل خدمة إمكانية الوصول وظهور تطبيق واضح على الشاشة.",
                    onStateChanged = onStateChanged,
                    onLog = onLog
                )
            }

            val isLocalSelfLaunchFromOwnApp = step == 1 &&
                policy.allowExternalAi &&
                policy.allowUnverifiedWindowWithExplicitPreview &&
                snapshot.activePackage == policy.ownPackage

            val stepSafetyGuard = if (isLocalSelfLaunchFromOwnApp) {
                SafetyGuard(
                    policy.copy(
                        externalProviderSelected = false,
                        allowExternalAi = false,
                        allowUnverifiedWindowWithExplicitPreview = false
                    )
                )
            } else {
                safetyGuard
            }

            // Never send our own app screen externally: on step 1 launch requested app locally first.
            val proposedAction: AgentAction = if (isLocalSelfLaunchFromOwnApp) {
                val targetPkg = resolveTargetPackageForTask(trimmedTask, policy.targetAppPackage)
                when (val ownGuard = stepSafetyGuard.inspectScreenBeforeAi(snapshot)) {
                    is GuardDecision.StopAndAskUser -> {
                        return finishWaiting(
                            reason = "توقف أمني (${ownGuard.code})",
                            detail = ownGuard.reasonArabic,
                            onStateChanged = onStateChanged,
                            onLog = onLog,
                            logPrefix = "حماية: "
                        )
                    }
                    GuardDecision.Allow -> AgentAction.OpenApp(
                        packageName = targetPkg,
                        reason = "فتح التطبيق المطلوب محلياً دون مشاركة شاشة المساعد"
                    )
                }
            } else {
                when (val screenGuard = safetyGuard.inspectScreenBeforeAi(snapshot)) {
                    is GuardDecision.StopAndAskUser -> {
                        return finishWaiting(
                            reason = "توقف أمني (${screenGuard.code})",
                            detail = screenGuard.reasonArabic,
                            onStateChanged = onStateChanged,
                            onLog = onLog,
                            logPrefix = "حماية: "
                        )
                    }
                    GuardDecision.Allow -> Unit
                }

                val sanitized = safetyGuard.sanitizeForExternalAi(snapshot)
                val promptText = ScreenSerializer.formatForPrompt(sanitized)
                val request = safetyGuard.sanitizePromptRequest(
                    AgentPromptRequest(
                        taskArabic = trimmedTask,
                        stepNumber = step,
                        maxSteps = policy.maxSteps,
                        sanitizedScreenText = promptText,
                        activePackage = sanitized.activePackage,
                        windowSecurityState = sanitized.windowSecurityState,
                        previousStepsSummary = history.map { "${it.stepNumber}. ${it.actionSummary}" },
                        snapshotSignature = snapshot.signature()
                    )
                )

                stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }
                onStateChanged(AgentState.Running(step, policy.maxSteps, "تحليل الخطوة التالية..."))
                val aiResult = decideWithStopSupport(request)
                stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }
                if (aiResult == null) {
                    return finishStopped(onStateChanged, onLog)
                }

                when (aiResult) {
                    is AiDecisionResult.Blocked -> {
                        return finishWaiting(
                            reason = "مطلوب موافقة أو إعداد مزود الذكاء الاصطناعي",
                            detail = aiResult.reasonArabic,
                            onStateChanged = onStateChanged,
                            onLog = onLog
                        )
                    }
                    is AiDecisionResult.Error -> {
                        val safeErr = safetyGuard.sanitizeLogText(aiResult.reasonArabic)
                        val failed = AgentState.Failed(safeErr)
                        onLog(safeErr)
                        onStateChanged(failed)
                        return failed
                    }
                    is AiDecisionResult.Action -> aiResult.action
                }
            }

            when (val actionGuard = safetyGuard.inspectActionBeforeExecution(proposedAction, snapshot, history)) {
                is GuardDecision.StopAndAskUser -> {
                    return finishWaiting(
                        reason = "مطلوب تدخلك (${actionGuard.code})",
                        detail = actionGuard.reasonArabic,
                        onStateChanged = onStateChanged,
                        onLog = onLog,
                        logPrefix = "حماية الإجراء: "
                    )
                }
                GuardDecision.Allow -> Unit
            }

            when (proposedAction) {
                is AgentAction.Done -> {
                    val safeSummary = safetyGuard.sanitizeLogText(proposedAction.summary)
                    val completed = AgentState.Completed(safeSummary)
                    onLog("اكتملت المهمة: $safeSummary")
                    onStateChanged(completed)
                    return completed
                }

                is AgentAction.Fail -> {
                    val safeReason = safetyGuard.sanitizeLogText(proposedAction.reason)
                    val failed = AgentState.Failed(safeReason)
                    onLog("فشل: $safeReason")
                    onStateChanged(failed)
                    return failed
                }

                else -> {
                    // Re-read & revalidate right before dispatching any click/type/action.
                    val liveSnapshot = screenReader.readCurrentScreen()
                    stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

                    val verifiedSnapshot = when (
                        val revalidation = SnapshotRevalidator.revalidateBeforeExecution(
                            plannedSnapshot = snapshot,
                            liveSnapshot = liveSnapshot,
                            action = proposedAction,
                            history = history,
                            safetyGuard = stepSafetyGuard
                        )
                    ) {
                        is RevalidationOutcome.Confirmed -> revalidation.liveSnapshot
                        is RevalidationOutcome.NeedsReRead -> {
                            val safeReReadReason = safetyGuard.sanitizeLogText(revalidation.reasonArabic)
                            if (staleRetriesForCurrentStep < waitConfig.maxStaleReReadsPerStep) {
                                staleRetriesForCurrentStep++
                                onLog("إعادة قراءة الشاشة: $safeReReadReason")
                                continue
                            }
                            return finishWaiting(
                                reason = "تغيّرت الواجهة قبل تنفيذ الإجراء",
                                detail = "$safeReReadReason توقفتُ لطلب تدخلك بدلاً من التكرار.",
                                onStateChanged = onStateChanged,
                                onLog = onLog
                            )
                        }
                        is RevalidationOutcome.StopUnsafeOrChanged -> {
                            return finishWaiting(
                                reason = "توقف للتحقق (${revalidation.code})",
                                detail = revalidation.reasonArabic,
                                onStateChanged = onStateChanged,
                                onLog = onLog
                            )
                        }
                    }

                    val desc = describeActionArabic(proposedAction)
                    onStateChanged(AgentState.Running(step, policy.maxSteps, desc))
                    onLog("خطوة $step: $desc")

                    val execOutcome = actionExecutor.execute(proposedAction, verifiedSnapshot)
                    stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

                    when (execOutcome) {
                        is ExecutionOutcome.RetryableUiChanged -> {
                            val safeExecReason = safetyGuard.sanitizeLogText(execOutcome.reason)
                            if (staleRetriesForCurrentStep < waitConfig.maxStaleReReadsPerStep) {
                                staleRetriesForCurrentStep++
                                onLog("إعادة قراءة بعد تغيّر العنصر: $safeExecReason")
                                continue
                            }
                            return finishWaiting(
                                reason = "تغيّر العنصر أثناء التنفيذ",
                                detail = safeExecReason,
                                onStateChanged = onStateChanged,
                                onLog = onLog
                            )
                        }

                        is ExecutionOutcome.NeedsUserIntervention -> {
                            return finishWaiting(
                                reason = "توقف لطلب تدخلك",
                                detail = execOutcome.reason,
                                onStateChanged = onStateChanged,
                                onLog = onLog
                            )
                        }

                        is ExecutionOutcome.Failure -> {
                            val safeFailure = safetyGuard.sanitizeLogText(execOutcome.reason)
                            val failed = AgentState.Failed(safeFailure)
                            onLog(safeFailure)
                            onStateChanged(failed)
                            return failed
                        }

                        is ExecutionOutcome.Success -> {
                            val preSig = verifiedSnapshot.signature()
                            history += StepRecord(
                                stepNumber = step,
                                screenPackage = verifiedSnapshot.activePackage,
                                screenSignature = preSig,
                                actionSummary = desc,
                                actionKey = proposedAction.dedupKey()
                            )

                            onStateChanged(
                                AgentState.Running(step, policy.maxSteps, "بانتظار استجابة الواجهة...")
                            )

                            when (val waitResult = awaitExpectedTransition(proposedAction, verifiedSnapshot, preSig)) {
                                WaitResult.Interrupted -> {
                                    stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }
                                    return finishStopped(onStateChanged, onLog)
                                }
                                is WaitResult.Unreadable -> return finishWaiting(
                                    reason = "تعذرت قراءة الشاشة بعد التنفيذ",
                                    detail = waitResult.reason,
                                    onStateChanged = onStateChanged,
                                    onLog = onLog
                                )
                                WaitResult.TimedOut -> return finishWaiting(
                                    reason = "انتهت مهلة استجابة الواجهة",
                                    detail = "لم تتغير الشاشة أو تظهر النتيجة المتوقعة بعد '$desc'. لم أكرر الإجراء لعدم وضوح النتيجة؛ يرجى التحقق يدوياً.",
                                    onStateChanged = onStateChanged,
                                    onLog = onLog
                                )
                                is WaitResult.Changed -> {
                                    if (proposedAction is AgentAction.TypeText && !proposedAction.submitSearch) {
                                        val textPresent = TextVerificationHelper.verifyTypedTextInSnapshot(
                                            snapshot = waitResult.snapshot,
                                            nodeId = proposedAction.nodeId,
                                            expectedText = proposedAction.text
                                        )
                                        if (!textPresent) {
                                            return finishWaiting(
                                                reason = "تعذر التحقق من ظهور النص في الحقل",
                                                detail = "تمت محاولة كتابة '${proposedAction.text}' ولكن النص لم يظهر في الحقل بعد القراءة؛ يرجى التحقق يدوياً.",
                                                onStateChanged = onStateChanged,
                                                onLog = onLog
                                            )
                                        }
                                    }
                                    staleRetriesForCurrentStep = 0
                                    step++
                                }
                            }
                        }
                    }
                }
            }
        }

        val maxReached = AgentState.WaitingForUser(
            reasonArabic = "انتهى الحد الأقصى للخطوات (${policy.maxSteps})",
            detailArabic = "يرجى إكمال المتبقي يدوياً أو إعادة التشغيل."
        )
        onStateChanged(maxReached)
        return maxReached
        } catch (cancel: CancellationException) {
            stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }
            throw cancel
        }
    }

    private fun isInterrupted(): Boolean =
        stopRequested.get() ||
            stopSignal.isCompleted ||
            !hasRequiredPermission() ||
            (policy.allowExternalAi && (consentRevoked.get() || !isExternalConsentActive()))

    private fun stopStateIfInterrupted(
        onStateChanged: (AgentState) -> Unit,
        onLog: (String) -> Unit
    ): AgentState? {
        if (!hasRequiredPermission()) {
            aiProvider.cancelPending()
            return finishWaiting(
                reason = "فُقدت صلاحية التشغيل المطلوبة",
                detail = "توقفت المهمة فوراً لأن صلاحية خدمة إمكانية الوصول لم تعد متاحة.",
                onStateChanged = onStateChanged,
                onLog = onLog,
                logPrefix = "الصلاحية: "
            )
        }
        if (policy.allowExternalAi && (consentRevoked.get() || !isExternalConsentActive())) {
            aiProvider.cancelPending()
            return finishWaiting(
                reason = "تم إلغاء موافقة الإرسال الخارجي",
                detail = "توقف الإرسال إلى المزوّد الخارجي والمهمة فوراً بناءً على طلبك. يمكنك متابعة العمل بالوضع المحلي.",
                onStateChanged = onStateChanged,
                onLog = onLog,
                logPrefix = "الموافقة: "
            )
        }
        if (stopRequested.get() || stopSignal.isCompleted) {
            return finishStopped(onStateChanged, onLog)
        }
        return null
    }

    private suspend fun awaitExpectedTransition(
        action: AgentAction,
        preSnapshot: ScreenSnapshot,
        preSignature: String
    ): WaitResult {
        val timeoutMs = when (action) {
            is AgentAction.OpenApp -> waitConfig.openAppTimeoutMs
            is AgentAction.TypeText -> if (action.submitSearch) waitConfig.searchSubmitTimeoutMs else waitConfig.interactionTimeoutMs
            else -> waitConfig.interactionTimeoutMs
        }
        val deadlineMs = clockMs() + timeoutMs

        while (true) {
            if (isInterrupted()) return WaitResult.Interrupted

            val current = screenReader.readCurrentScreen()
            if (isInterrupted()) return WaitResult.Interrupted

            if (current != null) {
                val satisfied = when (action) {
                    is AgentAction.OpenApp ->
                        current.activePackage == action.packageName && current.nodes.isNotEmpty()
                    is AgentAction.TypeText -> {
                        if (!action.submitSearch) {
                            TextVerificationHelper.verifyTypedTextInSnapshot(
                                snapshot = current,
                                nodeId = action.nodeId,
                                expectedText = action.text
                            )
                        } else {
                            current.signature() != preSignature
                        }
                    }
                    else -> current.signature() != preSignature
                }
                if (satisfied) {
                    return WaitResult.Changed(current)
                }
            }

            val remaining = deadlineMs - clockMs()
            if (remaining <= 0L) {
                return if (current == null && preSnapshot.activePackage.isNotBlank()) {
                    WaitResult.Unreadable("توقفت استجابة شجرة الواجهة أثناء الانتظار؛ يرجى مراجعة الشاشة.")
                } else {
                    WaitResult.TimedOut
                }
            }

            val stepWait = minOf(waitConfig.pollIntervalMs, remaining)
            val interruptedDuringWait = awaitSignalOrStop(stepWait)
            if (interruptedDuringWait) return WaitResult.Interrupted
        }
    }

    private suspend fun decideWithStopSupport(request: AgentPromptRequest): AiDecisionResult? {
        if (isInterrupted()) return null
        return coroutineScope {
            val aiJob = async { aiProvider.decideNextStep(request) }
            val stopWaiter = launch {
                stopSignal.await()
                aiProvider.cancelPending()
                aiJob.cancel()
            }
            val result = try {
                aiJob.await()
            } finally {
                stopWaiter.cancel()
            }
            if (isInterrupted()) null else result
        }
    }

    private suspend fun awaitSignalOrStop(stepWaitMs: Long): Boolean {
        if (isInterrupted()) return true
        return coroutineScope {
            val waitJob = launch { screenReader.awaitUiChangeSignal(stepWaitMs) }
            val stopWaiter = launch {
                stopSignal.await()
                waitJob.cancel()
            }
            waitJob.join()
            stopWaiter.cancel()
            isInterrupted()
        }
    }

    private fun finishWaiting(
        reason: String,
        detail: String,
        onStateChanged: (AgentState) -> Unit,
        onLog: (String) -> Unit,
        logPrefix: String = ""
    ): AgentState {
        val safeReason = safetyGuard.sanitizeLogText(reason)
        val safeDetail = safetyGuard.sanitizeLogText(detail)
        val waiting = AgentState.WaitingForUser(reasonArabic = safeReason, detailArabic = safeDetail)
        onLog("$logPrefix$safeDetail")
        onStateChanged(waiting)
        return waiting
    }

    private fun finishStopped(
        onStateChanged: (AgentState) -> Unit,
        onLog: (String) -> Unit
    ): AgentState {
        onLog("تم إيقاف المهمة فوراً بناءً على طلبك.")
        onStateChanged(AgentState.StoppedByUser)
        return AgentState.StoppedByUser
    }

    private fun describeActionArabic(action: AgentAction): String = when (action) {
        is AgentAction.OpenApp -> "فتح تطبيق (${action.packageName})"
        is AgentAction.TapNode -> {
            val safeLabel = OutboundTextRedactor.sanitize(action.expectedLabel, 120)
            "الضغط على '${safeLabel.ifBlank { "#${action.nodeId}" }}'"
        }
        is AgentAction.TypeText -> "كتابة '${OutboundTextRedactor.sanitize(action.text, 120)}'"
        is AgentAction.Scroll -> "تمرير الشاشة"
        is AgentAction.NavigateBack -> "الرجوع خطوة"
        is AgentAction.AskUser -> OutboundTextRedactor.sanitize(action.reason, 160)
        is AgentAction.Done -> OutboundTextRedactor.sanitize(action.summary, 160)
        is AgentAction.Fail -> OutboundTextRedactor.sanitize(action.reason, 160)
    }

    private fun resolveTargetPackageForTask(taskArabic: String, defaultPkg: String): String {
        val lower = taskArabic.lowercase()
        return when {
            lower.contains("ساعة") || lower.contains("منبه") || lower.contains("clock") -> "com.android.deskclock"
            lower.contains("حاسبة") || lower.contains("calculator") -> "com.miui.calculator"
            lower.contains("إعدادات") || lower.contains("اعدادات") || lower.contains("settings") || lower.contains("ضبط") -> "com.android.settings"
            lower.contains("خرائط") || lower.contains("maps") || lower.contains("صيدلية") || lower.contains("وقود") -> SafetyPolicy.MAPS_PACKAGE
            defaultPkg.isNotBlank() -> defaultPkg
            else -> SafetyPolicy.MAPS_PACKAGE
        }
    }
}
