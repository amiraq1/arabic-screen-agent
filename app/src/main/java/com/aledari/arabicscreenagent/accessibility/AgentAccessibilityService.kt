package com.aledari.arabicscreenagent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.aledari.arabicscreenagent.core.agent.ActionExecutor
import com.aledari.arabicscreenagent.core.agent.ScreenReader
import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.AgentState
import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.ExecutionOutcome
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.ScrollDirection
import com.aledari.arabicscreenagent.core.safety.SafetyPolicy
import com.aledari.arabicscreenagent.core.safety.TextVerificationHelper
import com.aledari.arabicscreenagent.overlay.AgentOverlayController
import com.aledari.arabicscreenagent.runtime.AgentRuntime
import com.aledari.arabicscreenagent.storage.AuditActionType
import com.aledari.arabicscreenagent.storage.AuditOutcome
import com.aledari.arabicscreenagent.storage.EncryptedActionAuditLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * AccessibilityService responsible for reading visible UI text nodes and executing
 * snapshot-verified non-destructive interactions (open Google Maps, tap, type Arabic text, scroll, back).
 */
class AgentAccessibilityService : AccessibilityService(), ScreenReader, ActionExecutor {

    private var overlayController: AgentOverlayController? = null
    private val actionAuditLog by lazy(LazyThreadSafetyMode.NONE) {
        EncryptedActionAuditLog(applicationContext)
    }

    @Volatile
    private var latestExtracted: ExtractedScreen? = null
    private val uiEvents = Channel<Unit>(Channel.CONFLATED)

    override fun onServiceConnected() {
        super.onServiceConnected()
        overlayController = AgentOverlayController(
            context = this,
            onStopClicked = { AgentRuntime.requestStop() },
            onRevokeConsentClicked = { AgentRuntime.revokeExternalConsent(applicationContext) }
        )
        AgentRuntime.attachService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            uiEvents.trySend(Unit)
        }
    }

    override fun onInterrupt() {
        AgentRuntime.requestStop()
    }

    override fun onDestroy() {
        overlayController?.hide()
        overlayController = null
        latestExtracted = null
        uiEvents.close()
        AgentRuntime.detachService(this)
        super.onDestroy()
    }

    fun setExternalMode(enabled: Boolean) {
        overlayController?.setExternalMode(enabled)
    }

    fun renderOverlayState(state: AgentState) {
        overlayController?.render(state)
    }

    override suspend fun readCurrentScreen(): ScreenSnapshot? = withContext(Dispatchers.Main) {
        var lastExtracted: ExtractedScreen? = null
        for (attempt in 0 until TRANSITION_RETRY_ATTEMPTS) {
            if (AgentRuntime.isStopRequested()) return@withContext null
            val extracted = NodeTreeExtractor.extract(
                service = this@AgentAccessibilityService,
                overlayController = overlayController
            )
            if (extracted != null) {
                lastExtracted = extracted
                if (extracted.snapshot.nodes.isNotEmpty()) {
                    latestExtracted = extracted
                    return@withContext extracted.snapshot
                }
            }
            if (attempt < TRANSITION_RETRY_ATTEMPTS - 1) {
                delay(TRANSITION_RETRY_INTERVAL_MS)
            }
        }
        latestExtracted = lastExtracted
        lastExtracted?.snapshot
    }

    override suspend fun awaitUiChangeSignal(maxWaitMs: Long) {
        withTimeoutOrNull(maxWaitMs) {
            uiEvents.receive()
        }
    }

    override suspend fun execute(
        action: AgentAction,
        snapshot: ScreenSnapshot
    ): ExecutionOutcome {
        // Clear stale event signals right before dispatching an action so post-wait tracks fresh changes.
        while (uiEvents.tryReceive().isSuccess) {
            // drain old queued signal
        }

        val outcome = if (AgentRuntime.isStopRequested()) {
            ExecutionOutcome.NeedsUserIntervention("تم إيقاف المهمة قبل بدء التنفيذ.")
        } else {
            when (action) {
                is AgentAction.OpenApp -> launchAllowedApp(action.packageName)
                is AgentAction.TapNode -> tapTargetNode(action, snapshot)
                is AgentAction.TypeText -> typeIntoTargetNode(action, snapshot)
                is AgentAction.Scroll -> scrollScreen(action.direction, snapshot)
                is AgentAction.NavigateBack -> {
                    val ok = withContext(Dispatchers.Main) {
                        if (AgentRuntime.isStopRequested()) return@withContext false
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                    if (ok) ExecutionOutcome.Success("رجوع") else ExecutionOutcome.Failure("تعذر تنفيذ أمر الرجوع.")
                }
                is AgentAction.AskUser -> ExecutionOutcome.NeedsUserIntervention(action.reason)
                is AgentAction.Done -> ExecutionOutcome.Success(action.summary)
                is AgentAction.Fail -> ExecutionOutcome.Failure(action.reason)
            }
        }

        val actionType = when (action) {
            is AgentAction.OpenApp -> AuditActionType.OPEN_APP
            is AgentAction.TapNode -> AuditActionType.TAP
            is AgentAction.TypeText -> AuditActionType.TYPE_TEXT
            is AgentAction.Scroll -> AuditActionType.SCROLL
            is AgentAction.NavigateBack -> AuditActionType.NAVIGATE_BACK
            is AgentAction.AskUser -> AuditActionType.ASK_USER
            is AgentAction.Done -> AuditActionType.DONE
            is AgentAction.Fail -> AuditActionType.FAIL
        }
        val auditOutcome = when (outcome) {
            is ExecutionOutcome.Success -> AuditOutcome.SUCCESS
            is ExecutionOutcome.Failure -> AuditOutcome.FAILURE
            is ExecutionOutcome.NeedsUserIntervention -> AuditOutcome.NEEDS_USER
            is ExecutionOutcome.RetryableUiChanged -> AuditOutcome.RETRYABLE_UI_CHANGE
        }
        // Audit failures must never change or repeat an already-dispatched UI action.
        runCatching { actionAuditLog.record(actionType, auditOutcome) }
        return outcome
    }

    private suspend fun launchAllowedApp(packageName: String): ExecutionOutcome = withContext(Dispatchers.Main) {
        val policy = SafetyPolicy(ownPackage = applicationContext.packageName)
        if (!policy.isPackageAllowed(packageName)) {
            return@withContext ExecutionOutcome.NeedsUserIntervention(
                "حزمة التطبيق المطلوب فتحه غير مسموح بها؛ المسموح هو التطبيق نفسه وخرائط Google فقط."
            )
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return@withContext ExecutionOutcome.NeedsUserIntervention(
                "التطبيق المطلوب ($packageName) غير موجود على الجهاز أو يتطلب فتحه يدوياً."
            )
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (AgentRuntime.isStopRequested()) {
            return@withContext ExecutionOutcome.NeedsUserIntervention("تم إيقاف المهمة قبل فتح التطبيق.")
        }
        runCatching {
            startActivity(launchIntent)
            ExecutionOutcome.Success("تم فتح التطبيق ($packageName)")
        }.getOrElse { err ->
            ExecutionOutcome.NeedsUserIntervention(
                "منع النظام فتح التطبيق من الخلفية (${err.message ?: "تحقق من إذن النوافذ المنبثقة في HyperOS"})."
            )
        }
    }

    private suspend fun tapTargetNode(
        action: AgentAction.TapNode,
        snapshot: ScreenSnapshot
    ): ExecutionOutcome {
        val verified = resolveLiveVerifiedHandle(action.nodeId, snapshot, requireEditable = false)
            ?: return ExecutionOutcome.RetryableUiChanged(
                "تغيّر العنصر المستهدف أو لم يعد مطابقاً لقراءة الشاشة قبل الضغط."
            )

        val tapOutcome = withContext(Dispatchers.Main) {
            if (AgentRuntime.isStopRequested()) {
                return@withContext ExecutionOutcome.NeedsUserIntervention("تم إيقاف المهمة قبل تنفيذ النقر.")
            }
            var current: AccessibilityNodeInfo? = verified.handle
            var depth = 0
            while (current != null && depth < 5) {
                if (current.isClickable) {
                    if (containsPasswordOrSensitiveSubtree(current)) {
                        return@withContext ExecutionOutcome.NeedsUserIntervention(
                            "الحاوية القابلة للنقر تحتوي حقل كلمة مرور أو بيانات حساسة؛ يرجى التعامل معها يدوياً."
                        )
                    }
                    if (AgentRuntime.isStopRequested()) {
                        return@withContext ExecutionOutcome.NeedsUserIntervention("تم إيقاف المهمة قبل النقر.")
                    }
                    if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return@withContext ExecutionOutcome.Success("تم النقر")
                    }
                }
                current = current.parent
                depth++
            }
            null
        }
        if (tapOutcome != null) return tapOutcome

        if (AgentRuntime.isStopRequested()) {
            return ExecutionOutcome.NeedsUserIntervention("تم إيقاف المهمة قبل النقر بالإحداثيات.")
        }
        val tapped = dispatchTapGesture(
            verified.liveBounds.centerX.toFloat(),
            verified.liveBounds.centerY.toFloat()
        )
        return if (tapped) {
            ExecutionOutcome.Success("تم النقر بالإحداثيات")
        } else {
            ExecutionOutcome.NeedsUserIntervention("تعذر إرسال النقر للشاشة؛ يرجى التدخل يدوياً.")
        }
    }

    private suspend fun typeIntoTargetNode(
        action: AgentAction.TypeText,
        snapshot: ScreenSnapshot
    ): ExecutionOutcome {
        val verified = resolveLiveVerifiedHandle(action.nodeId, snapshot, requireEditable = true)
            ?: return ExecutionOutcome.RetryableUiChanged(
                "تغيّر حقل الإدخال أو اختفى عن القراءة المرتبطة قبل الكتابة."
            )

        val handle = verified.handle
        val approvedNode = snapshot.findNode(action.nodeId)
            ?: return ExecutionOutcome.RetryableUiChanged("اختفى الهدف المعتمد من قراءة الشاشة.")
        val expectedPackage = approvedNode.packageName
        if (!handle.refresh() ||
            !AccessibilityFieldSafety.isExpectedPackage(
                expectedPackage,
                handle.packageName?.toString().orEmpty()
            )
        ) {
            return ExecutionOutcome.RetryableUiChanged("تغيّرت حزمة حقل الإدخال عن الهدف المعتمد؛ لم تتم الكتابة.")
        }
        if (AccessibilityFieldSafety.isSensitiveNode(
                isPassword = handle.isPassword,
                isAccessibilityDataSensitive = Build.VERSION.SDK_INT >= 34 && handle.isAccessibilityDataSensitive,
                inputType = handle.inputType
            )
        ) {
            return ExecutionOutcome.NeedsUserIntervention("الحقل يحمل علامة كلمة مرور أو بيانات حساسة؛ لم تتم الكتابة.")
        }

        if (handle.isEditable) {
            if (!AccessibilityFieldSafety.isSafeEditableField(
                    expectedPackage = expectedPackage,
                    actualPackage = handle.packageName?.toString().orEmpty(),
                    isEditable = handle.isEditable,
                    isVisible = handle.isVisibleToUser,
                    isPassword = handle.isPassword,
                    isAccessibilityDataSensitive = Build.VERSION.SDK_INT >= 34 && handle.isAccessibilityDataSensitive,
                    inputType = handle.inputType
                )
            ) {
                return ExecutionOutcome.NeedsUserIntervention("تعذّر إعادة التحقق من الحقل المعتمد بأمان؛ لم تتم الكتابة.")
            }
            return performSetTextAndVerify(
                node = handle,
                text = action.text,
                submitSearch = action.submitSearch,
                expectedPackage = expectedPackage,
                successMsg = "تمت كتابة النص والتحقق من ظهوره في الحقل"
            )
        }

        // Click-then-Type fallback for search bars (clickable container that opens the real EditText)
        val tapResult = tapTargetNode(
            action = AgentAction.TapNode(
                nodeId = action.nodeId,
                expectedLabel = action.expectedLabel,
                confidence = action.confidence,
                reason = "فتح حقل البحث بالضغط أولاً"
            ),
            snapshot = snapshot
        )
        if (tapResult !is ExecutionOutcome.Success) {
            return tapResult
        }

        // Wait ~500ms checking stopRequested for the search screen to open
        val waitStart = System.currentTimeMillis()
        while (System.currentTimeMillis() - waitStart < 500L) {
            if (AgentRuntime.isStopRequested()) {
                return ExecutionOutcome.NeedsUserIntervention("تم إيقاف المهمة أثناء انتظار فتح حقل الإدخال.")
            }
            delay(50L)
        }

        val reopenedScreen = withContext(Dispatchers.Main) {
            if (AgentRuntime.isStopRequested()) return@withContext null
            NodeTreeExtractor.extract(this@AgentAccessibilityService, overlayController).also { extracted ->
                if (extracted != null) latestExtracted = extracted
            }
        }

        if (reopenedScreen == null) {
            return ExecutionOutcome.RetryableUiChanged("تعذّرت قراءة الحقل بعد فتح الهدف المعتمد؛ لم تتم الكتابة.")
        }

        val linkedFields = withContext(Dispatchers.Main) {
            reopenedScreen.snapshot.nodes.asSequence()
                .filter { it.isEditable }
                .mapNotNull { screenNode ->
                    reopenedScreen.nodeHandles[screenNode.nodeId]?.takeIf { candidate ->
                        candidate.refresh() && candidate.isEditable && candidate.isVisibleToUser &&
                            isSameOrDescendantOfApprovedNode(candidate, handle)
                    }
                }
                .toList()
        }
        if (linkedFields.size != 1) {
            return ExecutionOutcome.NeedsUserIntervention(
                "لم أتمكن من إثبات أن حقل الإدخال المفتوح هو الهدف المعتمد أو تابع له؛ لم تتم الكتابة."
            )
        }

        val newTargetNode = linkedFields.single()
        val safeField = withContext(Dispatchers.Main) {
            newTargetNode.refresh() &&
                isSameOrDescendantOfApprovedNode(newTargetNode, handle) &&
                AccessibilityFieldSafety.isSafeEditableField(
                    expectedPackage = expectedPackage,
                    actualPackage = newTargetNode.packageName?.toString().orEmpty(),
                    isEditable = newTargetNode.isEditable,
                    isVisible = newTargetNode.isVisibleToUser,
                    isPassword = newTargetNode.isPassword,
                    isAccessibilityDataSensitive = Build.VERSION.SDK_INT >= 34 && newTargetNode.isAccessibilityDataSensitive,
                    inputType = newTargetNode.inputType
                )
        }
        if (!safeField) {
            return ExecutionOutcome.NeedsUserIntervention(
                "الحقل المرتبط تغيّر أو يحمل علامة بيانات حساسة أو ينتمي إلى حزمة مختلفة؛ لم تتم الكتابة."
            )
        }

        return performSetTextAndVerify(
            node = newTargetNode,
            text = action.text,
            submitSearch = action.submitSearch,
            expectedPackage = expectedPackage,
            successMsg = "تم فتح حقل البحث وكتابة النص والتحقق من ظهوره"
        )
    }

    private suspend fun performSetTextAndVerify(
        node: AccessibilityNodeInfo,
        text: String,
        submitSearch: Boolean,
        expectedPackage: String,
        successMsg: String
    ): ExecutionOutcome {
        val setOk = withContext(Dispatchers.Main) {
            if (AgentRuntime.isStopRequested()) return@withContext false
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (AgentRuntime.isStopRequested() || !isLiveSafeEditableField(node, expectedPackage)) {
                return@withContext false
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (AgentRuntime.isStopRequested()) return@withContext false
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        if (!setOk) {
            return ExecutionOutcome.NeedsUserIntervention("تعذر كتابة النص في الحقل تلقائياً.")
        }

        // Explicitly verify that the entered text actually appeared in the input field (ignoring placeholder hints).
        var textVerified = false
        for (attempt in 0 until TEXT_VERIFY_ATTEMPTS) {
            val matches = withContext(Dispatchers.Main) {
                if (!isLiveSafeEditableField(node, expectedPackage)) {
                    false
                } else if (node.isShowingHintText) {
                    false
                } else {
                    val observed = node.text?.toString().orEmpty()
                    TextVerificationHelper.matchesTypedText(text, observed)
                }
            }
            if (matches) {
                textVerified = true
                break
            }
            if (attempt < TEXT_VERIFY_ATTEMPTS - 1) {
                delay(TEXT_VERIFY_POLL_MS)
            }
        }

        if (!textVerified) {
            return ExecutionOutcome.NeedsUserIntervention(
                "تعذر التحقق من اكتمال الكتابة؛ توقفتُ لطلب تدخلك."
            )
        }

        if (submitSearch) {
            delay(150)
            withContext(Dispatchers.Main) {
                if (!AgentRuntime.isStopRequested() && isLiveSafeEditableField(node, expectedPackage)) {
                    node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
            }
        }
        return ExecutionOutcome.Success(successMsg)
    }

    private fun isLiveSafeEditableField(
        node: AccessibilityNodeInfo,
        expectedPackage: String
    ): Boolean {
        if (!node.refresh()) return false
        return AccessibilityFieldSafety.isSafeEditableField(
            expectedPackage = expectedPackage,
            actualPackage = node.packageName?.toString().orEmpty(),
            isEditable = node.isEditable,
            isVisible = node.isVisibleToUser,
            isPassword = node.isPassword,
            isAccessibilityDataSensitive = Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive,
            inputType = node.inputType
        )
    }

    private fun isSameOrDescendantOfApprovedNode(
        candidate: AccessibilityNodeInfo,
        approvedNode: AccessibilityNodeInfo
    ): Boolean {
        val ancestors = mutableListOf<AccessibilityNodeInfo>()
        var current = runCatching { candidate.parent }.getOrNull()
        var depth = 0
        while (current != null && depth < MAX_NODE_LINEAGE_DEPTH) {
            val ancestor = current ?: break
            ancestors += ancestor
            current = runCatching { ancestor.parent }.getOrNull()
            depth++
        }
        return AccessibilityFieldSafety.isSameOrDescendantOfApprovedNode(
            approvedNode = approvedNode,
            candidateNode = candidate,
            candidateAncestors = ancestors
        )
    }

    private data class VerifiedHandle(
        val handle: AccessibilityNodeInfo,
        val liveBounds: Bounds
    )

    private suspend fun resolveLiveVerifiedHandle(
        nodeId: Int,
        snapshot: ScreenSnapshot,
        requireEditable: Boolean
    ): VerifiedHandle? = withContext(Dispatchers.Main) {
        val current = latestExtracted ?: return@withContext null
        if (current.snapshot.snapshotId != snapshot.snapshotId) {
            return@withContext null
        }

        val plannedNode = snapshot.findNode(nodeId) ?: return@withContext null
        val handle = current.nodeHandles[nodeId] ?: return@withContext null

        if (!handle.refresh() || !handle.isVisibleToUser) {
            return@withContext null
        }
        if (requireEditable && !handle.isEditable && !handle.isClickable) {
            return@withContext null
        }
        val livePkg = handle.packageName?.toString().orEmpty()
        if (livePkg.isNotBlank() && livePkg != plannedNode.packageName) {
            return@withContext null
        }

        val rect = Rect()
        handle.getBoundsInScreen(rect)
        val liveBounds = Bounds(rect.left, rect.top, rect.right, rect.bottom)
        if (!liveBounds.isValid() || !plannedNode.bounds.isWithinShift(liveBounds)) {
            return@withContext null
        }

        VerifiedHandle(handle = handle, liveBounds = liveBounds)
    }

    private suspend fun scrollScreen(
        direction: ScrollDirection,
        snapshot: ScreenSnapshot
    ): ExecutionOutcome {
        val actionId = if (direction == ScrollDirection.DOWN) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }

        val scrolledByNode = withContext(Dispatchers.Main) {
            if (AgentRuntime.isStopRequested()) return@withContext false
            val current = latestExtracted
            val scrollableHandle = if (current?.snapshot?.snapshotId == snapshot.snapshotId) {
                snapshot.nodes
                    .firstOrNull { it.isScrollable }
                    ?.let { current.nodeHandles[it.nodeId] }
            } else {
                null
            }
            scrollableHandle != null && scrollableHandle.refresh() && scrollableHandle.performAction(actionId)
        }
        if (scrolledByNode) return ExecutionOutcome.Success("تم التمرير")
        if (AgentRuntime.isStopRequested()) {
            return ExecutionOutcome.NeedsUserIntervention("تم إيقاف المهمة قبل التمرير.")
        }

        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * 0.5f
        val startY = if (direction == ScrollDirection.DOWN) metrics.heightPixels * 0.72f else metrics.heightPixels * 0.30f
        val endY = if (direction == ScrollDirection.DOWN) metrics.heightPixels * 0.28f else metrics.heightPixels * 0.72f

        val swiped = dispatchSwipeGesture(x, startY, x, endY)
        return if (swiped) ExecutionOutcome.Success("تم التمرير") else ExecutionOutcome.NeedsUserIntervention("تعذر تمرير الشاشة.")
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): Boolean =
        dispatchStroke(Path().apply { moveTo(x, y) }, durationMs = 70L)

    private suspend fun dispatchSwipeGesture(x1: Float, y1: Float, x2: Float, y2: Float): Boolean =
        dispatchStroke(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, durationMs = 260L)

    private suspend fun dispatchStroke(path: Path, durationMs: Long): Boolean = withContext(Dispatchers.Main) {
        if (AgentRuntime.isStopRequested()) return@withContext false
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        // Cancellation closes the waiter gate, so a late Android callback cannot resume this run.
        // dispatchGesture exposes no cancellation handle; issuing another gesture merely to cancel
        // this one would itself perform an unintended touch action.
        awaitGestureDispatch(timeoutMs = 3_000L) { resultCallback ->
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        resultCallback.onResult(true)
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        resultCallback.onResult(false)
                    }
                },
                null
            )
        }
    }

    private fun containsPasswordOrSensitiveSubtree(root: AccessibilityNodeInfo): Boolean {
        var foundSensitive = false
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (foundSensitive || node == null || depth > 3 || visited >= 24) return
            visited++
            val isSensitiveFlag = Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive
            if (node.isPassword || isSensitiveFlag) {
                foundSensitive = true
                return
            }
            for (i in 0 until node.childCount) {
                if (foundSensitive || visited >= 24) break
                walk(node.getChild(i), depth + 1)
            }
        }
        walk(root, 0)
        return foundSensitive
    }

    companion object {
        private const val TEXT_VERIFY_ATTEMPTS = 6
        private const val TEXT_VERIFY_POLL_MS = 200L
        private const val TRANSITION_RETRY_ATTEMPTS = 5
        private const val TRANSITION_RETRY_INTERVAL_MS = 350L
        private const val MAX_NODE_LINEAGE_DEPTH = 32
    }
}
