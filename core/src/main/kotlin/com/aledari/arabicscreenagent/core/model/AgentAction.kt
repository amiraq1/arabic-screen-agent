package com.aledari.arabicscreenagent.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ScrollDirection {
    DOWN,
    UP
}

/**
 * Restricted MVP action set. Messaging, payments, deletions, and system settings edits
 * are intentionally absent from the action schema.
 */
sealed class AgentAction {
    abstract val reason: String

    data class OpenApp(
        val packageName: String,
        override val reason: String
    ) : AgentAction()

    data class TapNode(
        val nodeId: Int,
        val expectedLabel: String,
        val confidence: Double,
        override val reason: String
    ) : AgentAction()

    data class TypeText(
        val nodeId: Int,
        val text: String,
        val submitSearch: Boolean,
        val expectedLabel: String,
        val confidence: Double,
        override val reason: String
    ) : AgentAction()

    data class Scroll(
        val direction: ScrollDirection,
        override val reason: String
    ) : AgentAction()

    data class NavigateBack(
        override val reason: String
    ) : AgentAction()

    data class AskUser(
        override val reason: String
    ) : AgentAction()

    data class Done(
        val summary: String,
        override val reason: String = summary
    ) : AgentAction()

    data class Fail(
        override val reason: String
    ) : AgentAction()

    fun dedupKey(): String = when (this) {
        is OpenApp -> "open:$packageName"
        is TapNode -> "tap:$nodeId:$expectedLabel"
        is TypeText -> "type:$nodeId:$text:$submitSearch"
        is Scroll -> "scroll:$direction"
        is NavigateBack -> "back"
        is AskUser -> "ask:$reason"
        is Done -> "done"
        is Fail -> "fail"
    }
}

data class StepRecord(
    val stepNumber: Int,
    val screenPackage: String,
    val screenSignature: String,
    val actionSummary: String,
    val actionKey: String
)

sealed class ExecutionOutcome {
    data class Success(val message: String) : ExecutionOutcome()

    /** Indicates the live UI shifted right before action dispatch so a bounded re-read is safer than acting on stale data. */
    data class RetryableUiChanged(val reason: String) : ExecutionOutcome()

    data class NeedsUserIntervention(val reason: String) : ExecutionOutcome()
    data class Failure(val reason: String) : ExecutionOutcome()
}

sealed class AgentState {
    data object Idle : AgentState()
    data class Running(val step: Int, val maxSteps: Int, val statusArabic: String) : AgentState()
    data class WaitingForUser(val reasonArabic: String, val detailArabic: String) : AgentState()
    data class Completed(val summaryArabic: String) : AgentState()
    data object StoppedByUser : AgentState()
    data class Failed(val reasonArabic: String) : AgentState()
}
