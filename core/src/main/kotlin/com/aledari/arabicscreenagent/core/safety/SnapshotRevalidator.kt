package com.aledari.arabicscreenagent.core.safety

import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.StepRecord

sealed class RevalidationOutcome {
    data class Confirmed(val liveSnapshot: ScreenSnapshot) : RevalidationOutcome()
    data class NeedsReRead(val reasonArabic: String, val code: String) : RevalidationOutcome()
    data class StopUnsafeOrChanged(val reasonArabic: String, val code: String) : RevalidationOutcome()
}

/**
 * Re-verifies that a planned action still targets the exact same UI element on the live screen
 * before dispatching any click or text entry, and verifies typed text appearance.
 */
object SnapshotRevalidator {

    fun revalidateBeforeExecution(
        plannedSnapshot: ScreenSnapshot,
        liveSnapshot: ScreenSnapshot?,
        action: AgentAction,
        history: List<StepRecord>,
        safetyGuard: SafetyGuard,
        taskContext: String = ""
    ): RevalidationOutcome {
        if (liveSnapshot == null) {
            return RevalidationOutcome.StopUnsafeOrChanged(
                reasonArabic = "تعذرت إعادة قراءة الشاشة قبل تنفيذ الإجراء. توقفتُ لحمايتك.",
                code = "LIVE_SCREEN_UNREADABLE"
            )
        }

        when (val screenGuard = safetyGuard.inspectScreenBeforeAi(liveSnapshot)) {
            is GuardDecision.StopAndAskUser -> return RevalidationOutcome.StopUnsafeOrChanged(
                reasonArabic = screenGuard.reasonArabic,
                code = screenGuard.code
            )
            GuardDecision.Allow -> Unit
        }

        when (val actionGuard = safetyGuard.inspectActionBeforeExecution(
            action = action,
            snapshot = liveSnapshot,
            history = history,
            taskContext = taskContext
        )) {
            is GuardDecision.StopAndAskUser -> {
                val failClosedSensitiveDecision = actionGuard.code.startsWith("SENSITIVE_ACTION_") ||
                    actionGuard.code == "RESTRICTED_ACTION_TARGET"
                return if (!failClosedSensitiveDecision &&
                    (action is AgentAction.TapNode || action is AgentAction.TypeText)
                ) {
                    RevalidationOutcome.NeedsReRead(
                        reasonArabic = actionGuard.reasonArabic,
                        code = actionGuard.code
                    )
                } else {
                    RevalidationOutcome.StopUnsafeOrChanged(
                        reasonArabic = actionGuard.reasonArabic,
                        code = actionGuard.code
                    )
                }
            }
            GuardDecision.Allow -> Unit
        }

        if (action is AgentAction.OpenApp && liveSnapshot.activePackage == action.packageName) {
            return RevalidationOutcome.NeedsReRead(
                reasonArabic = "أصبح التطبيق المطلوب مفتوحاً بالفعل؛ جارٍ إعادة قراءة شاشته.",
                code = "APP_ALREADY_FOREGROUND"
            )
        }

        val targetNodeId = when (action) {
            is AgentAction.TapNode -> action.nodeId
            is AgentAction.TypeText -> action.nodeId
            else -> return RevalidationOutcome.Confirmed(liveSnapshot)
        }

        if (liveSnapshot.snapshotId == plannedSnapshot.snapshotId &&
            liveSnapshot.signature() == plannedSnapshot.signature()
        ) {
            return RevalidationOutcome.Confirmed(liveSnapshot)
        }

        val plannedNode = plannedSnapshot.findNode(targetNodeId)
            ?: return RevalidationOutcome.NeedsReRead(
                reasonArabic = "تعذر مطابقة العنصر مع قراءة الشاشة الحالية.",
                code = "PLANNED_NODE_MISSING"
            )

        val liveNode = liveSnapshot.findNode(targetNodeId)
            ?: return RevalidationOutcome.NeedsReRead(
                reasonArabic = "اختفى العنصر المستهدف بعد تغيّر الشاشة.",
                code = "TARGET_NODE_DISAPPEARED"
            )

        if (!nodesStillMatch(plannedNode, liveNode, requireEditable = action is AgentAction.TypeText)) {
            return RevalidationOutcome.NeedsReRead(
                reasonArabic = "تغيّر العنصر المستهدف قبل التنفيذ.",
                code = "TARGET_NODE_CHANGED"
            )
        }

        return RevalidationOutcome.Confirmed(liveSnapshot)
    }

    private fun nodesStillMatch(
        planned: ScreenNode,
        live: ScreenNode,
        requireEditable: Boolean
    ): Boolean {
        if (planned.packageName != live.packageName) return false
        if (planned.className != live.className) return false
        if (planned.viewId.isNotBlank() && planned.viewId != live.viewId) return false
        if (requireEditable && !live.isEditable && !live.isClickable) return false
        if (!live.bounds.isValid() || !planned.bounds.isWithinShift(live.bounds)) return false

        val pLabel = planned.bestLabel().lowercase()
        val lLabel = live.bestLabel().lowercase()
        if (pLabel.isNotBlank() && lLabel.isNotBlank() && pLabel != lLabel) {
            // Allow expected change only if same viewId & editable text changed slightly, otherwise re-read.
            if (!requireEditable) return false
        }
        return true
    }
}

object TextVerificationHelper {

    fun matchesTypedText(expected: String, observed: String): Boolean {
        val normExpected = normalizeWhitespace(expected)
        val normObserved = normalizeWhitespace(observed)
        if (normExpected.isEmpty()) return false
        return normObserved == normExpected || normObserved.contains(normExpected)
    }

    fun verifyTypedTextInSnapshot(
        snapshot: ScreenSnapshot,
        nodeId: Int,
        expectedText: String
    ): Boolean {
        val exactNode = snapshot.findNode(nodeId)
        if (exactNode != null && exactNode.isEditable && matchesTypedText(expectedText, exactNode.text)) {
            return true
        }
        return snapshot.nodes.any { node ->
            node.isEditable && matchesTypedText(expectedText, node.text)
        }
    }

    private fun normalizeWhitespace(value: String): String =
        value.trim().replace(Regex("\\s+"), " ").lowercase()
}
