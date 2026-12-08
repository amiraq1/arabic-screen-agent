package com.aledari.arabicscreenagent.accessibility

import android.text.InputType

/** String fields copied from an accessibility node into a screen snapshot. */
internal data class AccessibilityNodeStrings(
    val text: String,
    val contentDescription: String,
    val hintText: String
)

/**
 * Pure policy shared by the accessibility service and local unit tests. A reopened input is
 * writable only when it is in the expected app, is visible/editable, is linked to the approved
 * node, and has no password or platform-sensitive signal.
 */
internal object AccessibilityFieldSafety {

    fun isExpectedPackage(expectedPackage: String, actualPackage: String): Boolean =
        expectedPackage.isNotBlank() && actualPackage.isNotBlank() && actualPackage == expectedPackage

    fun isSafeEditableField(
        expectedPackage: String,
        actualPackage: String,
        isEditable: Boolean,
        isVisible: Boolean,
        isPassword: Boolean,
        isAccessibilityDataSensitive: Boolean,
        inputType: Int
    ): Boolean =
        isExpectedPackage(expectedPackage, actualPackage) &&
            isEditable &&
            isVisible &&
            !isSensitiveNode(isPassword, isAccessibilityDataSensitive, inputType)

    fun isSensitiveNode(
        isPassword: Boolean,
        isAccessibilityDataSensitive: Boolean,
        inputType: Int
    ): Boolean =
        isPassword || isAccessibilityDataSensitive || isSensitiveInputType(inputType)

    /**
     * Tests node identity/lineage, not focus or ordering. The service supplies the candidate's
     * live accessibility ancestors, so unrelated editable nodes cannot qualify as a match.
     */
    fun <NodeIdentity> isSameOrDescendantOfApprovedNode(
        approvedNode: NodeIdentity,
        candidateNode: NodeIdentity,
        candidateAncestors: Iterable<NodeIdentity>
    ): Boolean =
        candidateNode == approvedNode || candidateAncestors.any { it == approvedNode }

    fun redactSensitiveStrings(
        text: String,
        contentDescription: String,
        hintText: String,
        isPassword: Boolean,
        isAccessibilityDataSensitive: Boolean,
        inputType: Int
    ): AccessibilityNodeStrings {
        if (isSensitiveNode(isPassword, isAccessibilityDataSensitive, inputType)) {
            return AccessibilityNodeStrings("", "", "")
        }
        return AccessibilityNodeStrings(text, contentDescription, hintText)
    }

    fun isSensitiveInputType(inputType: Int): Boolean {
        if (inputType == InputType.TYPE_NULL) return false
        val klass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (klass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }
}
