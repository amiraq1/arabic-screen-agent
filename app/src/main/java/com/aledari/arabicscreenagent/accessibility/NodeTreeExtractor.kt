package com.aledari.arabicscreenagent.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.WindowSecurityState
import com.aledari.arabicscreenagent.overlay.AgentOverlayController
import java.util.concurrent.atomic.AtomicLong

data class ExtractedScreen(
    val snapshot: ScreenSnapshot,
    val nodeHandles: Map<Int, AccessibilityNodeInfo>
)

/**
 * Extracts visible UI accessibility nodes strictly from [AccessibilityService.rootInActiveWindow]
 * without taking screenshots. Still protects password fields (`isPassword`), sensitive input types,
 * and Android 14+ `accessibilityDataSensitive` flags without blocking on side/system windows or node caps.
 */
object NodeTreeExtractor {

    private const val MAX_DEPTH = 28
    private const val MAX_NODES = 140
    private const val MAX_SECURITY_SCAN_NODES = 1_000
    private val sequence = AtomicLong(0L)

    fun extract(
        service: AccessibilityService,
        overlayController: AgentOverlayController? = null
    ): ExtractedScreen? {
        val root = resolveRootNode(service) ?: return null
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        val activePkg = root.packageName?.toString().orEmpty().ifBlank {
            (0 until root.childCount).firstNotNullOfOrNull { idx ->
                root.getChild(idx)?.packageName?.toString()?.takeIf { it.isNotBlank() }
            }.orEmpty()
        }
        val ownOverlayAttached = overlayController?.isAttached() == true

        val nodes = mutableListOf<ScreenNode>()
        val handles = linkedMapOf<Int, AccessibilityNodeInfo>()
        var containsPassword = false
        var containsSensitiveData = false
        var visitedCount = 0
        var nextId = 1

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_DEPTH || visitedCount >= MAX_SECURITY_SCAN_NODES) return
            visitedCount++

            val isSensitiveFlag = if (Build.VERSION.SDK_INT >= 34) {
                node.isAccessibilityDataSensitive
            } else {
                false
            }
            val isPassword = node.isPassword
            val isSensitiveInput = isSensitiveInputType(node.inputType)

            if (isPassword || isSensitiveInput) containsPassword = true
            if (isSensitiveFlag) containsSensitiveData = true

            val rawText = node.text?.toString().orEmpty()
            val rawDesc = node.contentDescription?.toString().orEmpty()
            val rawHint = node.hintText?.toString().orEmpty()
            val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()

            if (nodes.size < MAX_NODES) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom)

                val hideNodeStrings = isPassword || isSensitiveFlag || isSensitiveInput
                val text = if (hideNodeStrings) "" else rawText
                val desc = if (hideNodeStrings) "" else rawDesc
                val hint = if (hideNodeStrings) "" else rawHint

                val shouldInclude = node.isVisibleToUser && bounds.isValid() && (
                    node.isClickable ||
                        node.isEditable ||
                        node.isScrollable ||
                        isPassword ||
                        isSensitiveFlag ||
                        text.isNotBlank() ||
                        desc.isNotBlank() ||
                        hint.isNotBlank()
                    )

                if (shouldInclude) {
                    val id = nextId++
                    nodes += ScreenNode(
                        nodeId = id,
                        packageName = node.packageName?.toString().orEmpty().ifBlank { activePkg },
                        className = node.className?.toString().orEmpty(),
                        viewId = viewId,
                        text = text,
                        contentDescription = desc,
                        hintText = hint,
                        isClickable = node.isClickable,
                        isEditable = node.isEditable,
                        isScrollable = node.isScrollable,
                        isFocused = node.isFocused,
                        isPassword = isPassword,
                        isSensitive = isSensitiveFlag,
                        isSensitiveInputType = isSensitiveInput,
                        bounds = bounds
                    )
                    handles[id] = node
                }
            }

            for (i in 0 until node.childCount) {
                if (visitedCount >= MAX_SECURITY_SCAN_NODES) break
                traverse(node.getChild(i), depth + 1)
            }
        }

        traverse(root, 0)

        val now = System.currentTimeMillis()
        val seq = sequence.incrementAndGet()
        val snapshot = ScreenSnapshot(
            timestampMs = now,
            activePackage = activePkg,
            windowCount = windows.size.coerceAtLeast(1),
            windowSecurityState = WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS,
            hasForeignOverlayWindow = false,
            foreignOverlayReason = "",
            hasUnreadableWindow = false,
            ownStopOverlayDetected = ownOverlayAttached,
            containsPasswordNode = containsPassword,
            containsSensitiveDataFlag = containsSensitiveData,
            nodes = nodes,
            snapshotId = "${seq}_$now"
        )
        return ExtractedScreen(snapshot = snapshot, nodeHandles = handles)
    }

    private fun resolveRootNode(service: AccessibilityService): AccessibilityNodeInfo? {
        val activeRoot = service.rootInActiveWindow
        if (activeRoot != null) {
            return activeRoot
        }
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        // Fallback for HyperOS/custom ROMs when popups/BottomSheets/dialogs cause rootInActiveWindow to be temporarily null:
        // Search in service.windows for active or focused window of TYPE_APPLICATION with root != null
        val appWindows = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val candidateWindow = appWindows.firstOrNull { (it.isActive || it.isFocused) && it.root != null }
            ?: appWindows.firstOrNull { it.root != null }
            ?: windows.firstOrNull { (it.isActive || it.isFocused) && it.root != null }

        return candidateWindow?.root
    }

    private fun isSensitiveInputType(inputType: Int): Boolean {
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
