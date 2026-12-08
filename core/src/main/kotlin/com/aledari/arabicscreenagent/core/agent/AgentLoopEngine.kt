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
import kotlinx.coroutines.withTimeoutOrNull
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
    val maxStaleReReadsPerStep: Int = 1,
    val transitionRetryAttempts: Int = 5,
    val transitionRetryIntervalMs: Long = 350L,
    val taskTimeoutMs: Long = 120_000L
) {
    init {
        require(openAppTimeoutMs > 0L) { "openAppTimeoutMs must be positive" }
        require(interactionTimeoutMs > 0L) { "interactionTimeoutMs must be positive" }
        require(searchSubmitTimeoutMs > 0L) { "searchSubmitTimeoutMs must be positive" }
        require(pollIntervalMs > 0L) { "pollIntervalMs must be positive" }
        require(transitionRetryIntervalMs > 0L) { "transitionRetryIntervalMs must be positive" }
        require(taskTimeoutMs > 0L) { "taskTimeoutMs must be positive" }
        require(maxStaleReReadsPerStep >= 0) { "maxStaleReReadsPerStep cannot be negative" }
        require(transitionRetryAttempts > 0) { "transitionRetryAttempts must be positive" }
    }
}

private sealed class WaitResult {
    data class Changed(val snapshot: ScreenSnapshot) : WaitResult()
    data object Interrupted : WaitResult()
    data class TimedOut(val lastSnapshot: ScreenSnapshot? = null) : WaitResult()
    data class Unreadable(val reason: String, val lastSnapshot: ScreenSnapshot? = null) : WaitResult()
}

/**
 * Coordinates the Observe -> Guard -> Plan -> Revalidate -> Act -> WaitForChange loop
 * with immediate kill-switch interruption, live permission checks, and direct execution.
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
    private val hasStarted = AtomicBoolean(false)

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
        if (!hasStarted.compareAndSet(false, true)) {
            val failed = AgentState.Failed("محرك التنفيذ مخصص لتشغيل مهمة واحدة فقط؛ أنشئ مثيلاً جديداً.")
            onStateChanged(failed)
            return failed
        }
        return withTimeoutOrNull(waitConfig.taskTimeoutMs) {
            runTask(taskArabic, onStateChanged, onLog)
        } ?: finishTaskTimeout(onStateChanged, onLog)
    }

    private suspend fun runTask(
        taskArabic: String,
        onStateChanged: (AgentState) -> Unit,
        onLog: (String) -> Unit
    ): AgentState {
        stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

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
            val snapshot = readScreenWithTransitionRetry()
            stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

            if (snapshot == null) {
                return finishWaiting(
                    reason = "تعذرت قراءة الشاشة الحالية",
                    detail = "تأكد من تفعيل خدمة إمكانية الوصول وظهور تطبيق واضح على الشاشة.",
                    onStateChanged = onStateChanged,
                    onLog = onLog
                )
            }

            val targetPkgOnStep1 = if (step == 1 && snapshot.activePackage == policy.ownPackage) {
                resolveTargetPackageForTask(trimmedTask, policy.targetAppPackage)
            } else {
                ""
            }
            val isLocalSelfLaunchFromOwnApp = step == 1 &&
                policy.allowExternalAi &&
                snapshot.activePackage == policy.ownPackage &&
                targetPkgOnStep1.isNotBlank()

            val stepSafetyGuard = if (isLocalSelfLaunchFromOwnApp) {
                SafetyGuard(
                    policy.copy(
                        externalProviderSelected = false,
                        allowExternalAi = false,
                        allowUnverifiedWindowWithExplicitPreview = true
                    )
                )
            } else {
                safetyGuard
            }

            // If target app is explicitly inferred from task on step 1, open it locally first; otherwise proceed directly.
            val proposedAction: AgentAction = if (isLocalSelfLaunchFromOwnApp) {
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
                        packageName = targetPkgOnStep1,
                        reason = "فتح التطبيق المطلوب محلياً"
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

                var resolvedAction: AgentAction? = null
                var modelFormatRetries = 0
                val maxModelFormatRetries = 2

                while (resolvedAction == null) {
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

                    val candidate = when (aiResult) {
                        is AiDecisionResult.Blocked -> {
                            return finishWaiting(
                                reason = "مطلوب موافقة أو إعداد مزود الذكاء الاصطناعي",
                                detail = aiResult.reasonArabic,
                                onStateChanged = onStateChanged,
                                onLog = onLog
                            )
                        }
                        is AiDecisionResult.Error -> {
                            val safeErr = "تعذر إكمال المهمة بأمان؛ يرجى مراجعة الشاشة والمحاولة يدوياً."
                            val failed = AgentState.Failed(safeErr)
                            onLog(safeErr)
                            onStateChanged(failed)
                            return failed
                        }
                        is AiDecisionResult.Action -> aiResult.action
                    }

                    val enriched = if (candidate is AgentAction.TypeText && candidate.expectedLabel.isBlank()) {
                        val node = snapshot.findNode(candidate.nodeId)
                        if (node != null) candidate.copy(expectedLabel = node.bestLabel()) else candidate
                    } else {
                        candidate
                    }

                    if (enriched is AgentAction.AskUser && modelFormatRetries < maxModelFormatRetries) {
                        modelFormatRetries++
                        val correctionMsg = "تنبيه تصحيح: يرجى إرسال استجابة صالحة فقط."
                        onLog("تنبيه صياغة النموذج (محاولة تصحيح $modelFormatRetries من $maxModelFormatRetries).")
                        history += StepRecord(
                            stepNumber = step,
                            screenPackage = snapshot.activePackage,
                            screenSignature = snapshot.signature(),
                            actionSummary = correctionMsg,
                            actionKey = "retry_format:$modelFormatRetries"
                        )
                        continue
                    }

                    resolvedAction = enriched
                }

                resolvedAction
            }

            when (val actionGuard = safetyGuard.inspectActionBeforeExecution(
                action = proposedAction,
                snapshot = snapshot,
                history = history,
                taskContext = trimmedTask
            )) {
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
                    val safeSummary = "اكتملت المهمة بنجاح."
                    val completed = AgentState.Completed(safeSummary)
                    onLog("اكتملت المهمة: $safeSummary")
                    onStateChanged(completed)
                    return completed
                }

                is AgentAction.Fail -> {
                    val safeReason = "تعذر إكمال المهمة؛ يرجى مراجعة الشاشة والمحاولة يدوياً."
                    val failed = AgentState.Failed(safeReason)
                    onLog("فشل: $safeReason")
                    onStateChanged(failed)
                    return failed
                }

                else -> {
                    // Re-read & revalidate right before dispatching any click/type/action.
                    val liveSnapshot = readScreenWithTransitionRetry()
                    stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

                    val verifiedSnapshot = when (
                        val revalidation = SnapshotRevalidator.revalidateBeforeExecution(
                            plannedSnapshot = snapshot,
                            liveSnapshot = liveSnapshot,
                            action = proposedAction,
                            history = history,
                            safetyGuard = stepSafetyGuard,
                            taskContext = trimmedTask
                        )
                    ) {
                        is RevalidationOutcome.Confirmed -> revalidation.liveSnapshot
                        is RevalidationOutcome.NeedsReRead -> {
                            if (staleRetriesForCurrentStep < waitConfig.maxStaleReReadsPerStep) {
                                staleRetriesForCurrentStep++
                                onLog("تغيّرت الواجهة؛ جارٍ إعادة قراءتها قبل التنفيذ.")
                                continue
                            }
                            return finishWaiting(
                                reason = "تغيّرت الواجهة قبل تنفيذ الإجراء",
                                detail = "تعذر التحقق من الواجهة بأمان. يرجى مراجعتها يدوياً.",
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

                    val desc = if (isLocalSelfLaunchFromOwnApp &&
                        proposedAction is AgentAction.OpenApp &&
                        proposedAction.packageName == SafetyPolicy.MAPS_PACKAGE
                    ) {
                        "جاري فتح خرائط Google..."
                    } else {
                        describeActionArabic(proposedAction)
                    }
                    onStateChanged(AgentState.Running(step, policy.maxSteps, desc))
                    onLog("خطوة $step: $desc")

                    val execOutcome = actionExecutor.execute(proposedAction, verifiedSnapshot)
                    stopStateIfInterrupted(onStateChanged, onLog)?.let { return it }

                    when (execOutcome) {
                        is ExecutionOutcome.RetryableUiChanged -> {
                            if (staleRetriesForCurrentStep < waitConfig.maxStaleReReadsPerStep) {
                                staleRetriesForCurrentStep++
                                onLog("تغيّر العنصر؛ جارٍ إعادة قراءة الواجهة قبل التنفيذ.")
                                continue
                            }
                            return finishWaiting(
                                reason = "تغيّر العنصر أثناء التنفيذ",
                                detail = "تعذر التحقق من العنصر بأمان. يرجى مراجعة الشاشة يدوياً.",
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
                            val safeFailure = "تعذر إكمال الإجراء بأمان؛ يرجى مراجعة الشاشة والمحاولة يدوياً."
                            val failed = AgentState.Failed(safeFailure)
                            onLog(safeFailure)
                            onStateChanged(failed)
                            return failed
                        }

                        is ExecutionOutcome.Success -> {
                            val preSig = verifiedSnapshot.signature()
                            val actionSummary = desc
                            history += StepRecord(
                                stepNumber = step,
                                screenPackage = verifiedSnapshot.activePackage,
                                screenSignature = preSig,
                                actionSummary = actionSummary,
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
                                is WaitResult.Unreadable -> {
                                    return finishWaiting(
                                        reason = "تعذرت قراءة الشاشة بعد التنفيذ",
                                        detail = waitResult.reason,
                                        onStateChanged = onStateChanged,
                                        onLog = onLog
                                    )
                                }
                                is WaitResult.TimedOut -> {
                                    return finishWaiting(
                                        reason = "انتهت مهلة استجابة الواجهة",
                                        detail = "لم يمكن التحقق من استجابة الواجهة. لم أكرر الإجراء؛ يرجى مراجعة الشاشة يدوياً.",
                                        onStateChanged = onStateChanged,
                                        onLog = onLog
                                    )
                                }
                                is WaitResult.Changed -> {
                                    if (proposedAction is AgentAction.TypeText && !proposedAction.submitSearch &&
                                        !execOutcome.message.contains("تم النقر على شريط البحث لفتحه")
                                    ) {
                                        val textPresent = TextVerificationHelper.verifyTypedTextInSnapshot(
                                            snapshot = waitResult.snapshot,
                                            nodeId = proposedAction.nodeId,
                                            expectedText = proposedAction.text
                                        )
                                        if (!textPresent) {
                                            return finishWaiting(
                                                reason = "تعذر التحقق من ظهور النص في الحقل",
                                                detail = "تعذر التحقق من اكتمال الإجراء. يرجى مراجعة الشاشة يدوياً.",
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

    private fun finishTaskTimeout(
        onStateChanged: (AgentState) -> Unit,
        onLog: (String) -> Unit
    ): AgentState {
        aiProvider.cancelPending()
        return finishWaiting(
            reason = "انتهت المهلة الإجمالية للمهمة",
            detail = "انتهى الوقت المحدد للمهمة. راجع الشاشة وأكملها يدوياً؛ لم تُكرر الإجراءات.",
            onStateChanged = onStateChanged,
            onLog = onLog
        )
    }

    private suspend fun readScreenWithTransitionRetry(): ScreenSnapshot? {
        var lastSnapshot: ScreenSnapshot? = null
        for (attempt in 0 until waitConfig.transitionRetryAttempts) {
            if (isInterrupted()) return null
            val snapshot = screenReader.readCurrentScreen()
            if (isInterrupted()) return null
            if (snapshot != null) {
                lastSnapshot = snapshot
                if (snapshot.nodes.isNotEmpty() && snapshot.activePackage.isNotBlank()) {
                    return snapshot
                }
            }
            if (attempt < waitConfig.transitionRetryAttempts - 1) {
                delay(waitConfig.transitionRetryIntervalMs)
            }
        }
        return lastSnapshot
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
        var lastObserved: ScreenSnapshot? = preSnapshot

        while (true) {
            if (isInterrupted()) return WaitResult.Interrupted

            val current = screenReader.readCurrentScreen()
            if (isInterrupted()) return WaitResult.Interrupted
            if (current != null) {
                lastObserved = current
            }

            if (current != null) {
                val satisfied = when (action) {
                    is AgentAction.OpenApp ->
                        current.activePackage == action.packageName && current.nodes.isNotEmpty()
                    is AgentAction.TypeText -> {
                        if (current.signature() != preSignature) {
                            true
                        } else if (!action.submitSearch) {
                            TextVerificationHelper.verifyTypedTextInSnapshot(
                                snapshot = current,
                                nodeId = action.nodeId,
                                expectedText = action.text
                            )
                        } else {
                            false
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
                    WaitResult.Unreadable(
                        reason = "توقفت استجابة شجرة الواجهة أثناء الانتظار؛ يرجى مراجعة الشاشة.",
                        lastSnapshot = lastObserved
                    )
                } else {
                    WaitResult.TimedOut(lastObserved)
                }
            }

            val stepWait = minOf(waitConfig.pollIntervalMs, remaining)
            val interruptedDuringWait = awaitSignalOrStop(stepWait)
            if (interruptedDuringWait) return WaitResult.Interrupted
        }
    }

    private suspend fun decideWithStopSupport(request: AgentPromptRequest): AiDecisionResult? =
        runCancellableWithStopSupport(
            onCancel = { aiProvider.cancelPending() },
            block = { aiProvider.decideNextStep(request) }
        )

    private suspend fun <T> runCancellableWithStopSupport(
        onCancel: () -> Unit,
        block: suspend () -> T
    ): T? {
        if (isInterrupted()) return null
        return coroutineScope {
            val workJob = async { block() }
            val stopWaiter = launch {
                stopSignal.await()
                onCancel()
                workJob.cancel()
            }
            val result = try {
                workJob.await()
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

    @Suppress("UNUSED_PARAMETER")
    private fun finishWaiting(
        reason: String,
        detail: String,
        onStateChanged: (AgentState) -> Unit,
        onLog: (String) -> Unit,
        logPrefix: String = ""
    ): AgentState {
        val safeCode = SAFE_REASON_CODE_REGEX.find(reason)?.groupValues?.getOrNull(1)
        val safeReason = safeCode?.let { "توقف أمني ($it)" }
            ?: reason.takeIf { it in SAFE_WAITING_REASONS }
            ?: "توقفت المهمة للمراجعة اليدوية"
        val safeDetail = "تعذر إكمال الخطوة بأمان. راجع الشاشة وأكملها يدوياً؛ لم يُعرض محتوى الشاشة في رسالة الخطأ."
        val waiting = AgentState.WaitingForUser(reasonArabic = safeReason, detailArabic = safeDetail)
        onLog("توقفت المهمة للمراجعة اليدوية؛ لم تُسجّل تفاصيل النص أو الشاشة.")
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
        is AgentAction.OpenApp -> "فتح التطبيق المطلوب"
        is AgentAction.TapNode -> "الضغط على العنصر المحدد"
        is AgentAction.TypeText -> "كتابة نص في الحقل المحدد"
        is AgentAction.Scroll -> "تمرير الشاشة"
        is AgentAction.NavigateBack -> "الرجوع خطوة"
        is AgentAction.AskUser -> "يلزم مراجعة المستخدم"
        is AgentAction.Done -> "اكتملت المهمة"
        is AgentAction.Fail -> "تعذر إكمال المهمة"
    }

    private fun resolveTargetPackageForTask(taskArabic: String, defaultPkg: String): String {
        val trimmedDefault = defaultPkg.trim()
        if (trimmedDefault.isNotBlank()) return trimmedDefault
        val lower = taskArabic.lowercase()
        return when {
            lower.contains("خرائط") || lower.contains("maps") || lower.contains("صيدلية") -> SafetyPolicy.MAPS_PACKAGE
            else -> ""
        }
    }

    private companion object {
        val SAFE_REASON_CODE_REGEX = Regex("""\(([A-Z][A-Z0-9_]{1,63})\)""")
        val SAFE_WAITING_REASONS = setOf(
            "تعذرت قراءة الشاشة الحالية",
            "تغيّرت الواجهة قبل تنفيذ الإجراء",
            "تغيّر العنصر أثناء التنفيذ",
            "توقف لطلب تدخلك",
            "تعذرت قراءة الشاشة بعد التنفيذ",
            "انتهت مهلة استجابة الواجهة",
            "انتهت المهلة الإجمالية للمهمة",
            "تعذر التحقق من ظهور النص في الحقل",
            "فُقدت صلاحية التشغيل المطلوبة",
            "تم إلغاء موافقة الإرسال الخارجي",
            "مطلوب موافقة أو إعداد مزود الذكاء الاصطناعي"
        )
    }
}
