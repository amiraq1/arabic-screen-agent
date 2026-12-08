package com.aledari.arabicscreenagent.core.model

import kotlinx.serialization.Serializable
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.abs

/** Screen coordinates for an accessibility node in physical display pixels. */
@Serializable
data class Bounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2

    fun isValid(): Boolean =
        width > 0 && height > 0 && right > 0 && bottom > 0 && centerX >= 0 && centerY >= 0

    fun isWithinShift(other: Bounds, maxCenterDeltaPx: Int = 40): Boolean =
        abs(centerX - other.centerX) <= maxCenterDeltaPx &&
            abs(centerY - other.centerY) <= maxCenterDeltaPx
}

/**
 * Snapshot of a single visible UI node extracted purely from accessibility metadata.
 * No screenshots or bitmap pixels are captured in v1.
 */
@Serializable
data class ScreenNode(
    val nodeId: Int,
    val packageName: String,
    val className: String,
    val viewId: String = "",
    val text: String = "",
    val contentDescription: String = "",
    val hintText: String = "",
    val isClickable: Boolean = false,
    val isEditable: Boolean = false,
    val isScrollable: Boolean = false,
    val isFocused: Boolean = false,
    val isPassword: Boolean = false,
    val isSensitive: Boolean = false,
    val isSensitiveInputType: Boolean = false,
    val bounds: Bounds
) {
    fun bestLabel(): String = when {
        text.isNotBlank() -> text.trim()
        contentDescription.isNotBlank() -> contentDescription.trim()
        hintText.isNotBlank() -> hintText.trim()
        viewId.isNotBlank() -> viewId.trim()
        else -> className.substringAfterLast('.')
    }
}

@Serializable
enum class WindowSecurityState {
    /**
     * Android public non-screenshot Accessibility APIs cannot verify whether another app's
     * window carries WindowManager.LayoutParams.FLAG_SECURE. Never treat this as verified safe.
     */
    UNKNOWN_UNVERIFIABLE_BY_OS,

    /**
     * Window root was unreadable, missing, or restricted by the OS; this does NOT prove
     * FLAG_SECURE by itself (could also be a transition, dialog, or OS filtering).
     */
    UNREADABLE_OR_RESTRICTED
}

/**
 * Full structural snapshot of the active screen at a point in time,
 * tagged with a [snapshotId] to bind proposed actions strictly to the observed screen.
 */
@Serializable
data class ScreenSnapshot(
    val timestampMs: Long,
    val activePackage: String,
    val windowCount: Int,
    val windowSecurityState: WindowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
    val hasForeignOverlayWindow: Boolean = false,
    val foreignOverlayReason: String = "",
    val hasUnreadableWindow: Boolean = false,
    val ownStopOverlayDetected: Boolean = false,
    val containsPasswordNode: Boolean = false,
    val containsSensitiveDataFlag: Boolean = false,
    val nodes: List<ScreenNode>,
    val snapshotId: String = "${timestampMs}_${activePackage.hashCode()}_${nodes.size}",
    /** False when the bounded accessibility traversal could not inspect the complete security scan scope. */
    val securityScanComplete: Boolean = true
) {
    fun findNode(nodeId: Int): ScreenNode? = nodes.firstOrNull { it.nodeId == nodeId }

    /**
     * Cryptographic structural fingerprint used to detect stale UI before actions and external sends.
     * It covers every extracted node and security flag without storing raw text in the fingerprint.
     */
    fun signature(): String {
        val canonical = buildString {
            fun field(value: String) {
                append(value.length).append(':').append(value).append(';')
            }

            fun number(value: Int) {
                append(value).append(';')
            }

            fun flag(value: Boolean) {
                append(if (value) '1' else '0').append(';')
            }

            field(activePackage)
            number(windowCount)
            field(windowSecurityState.name)
            flag(hasForeignOverlayWindow)
            field(foreignOverlayReason)
            flag(hasUnreadableWindow)
            flag(ownStopOverlayDetected)
            flag(containsPasswordNode)
            flag(containsSensitiveDataFlag)
            flag(securityScanComplete)
            nodes.forEach { node ->
                number(node.nodeId)
                field(node.packageName)
                field(node.className)
                field(node.viewId)
                field(node.text)
                field(node.contentDescription)
                field(node.hintText)
                flag(node.isClickable)
                flag(node.isEditable)
                flag(node.isScrollable)
                flag(node.isFocused)
                flag(node.isPassword)
                flag(node.isSensitive)
                flag(node.isSensitiveInputType)
                number(node.bounds.left)
                number(node.bounds.top)
                number(node.bounds.right)
                number(node.bounds.bottom)
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
