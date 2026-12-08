package com.aledari.arabicscreenagent.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.WindowSecurityState
import com.aledari.arabicscreenagent.core.safety.ObservedWindow
import com.aledari.arabicscreenagent.core.safety.ObservedWindowType
import com.aledari.arabicscreenagent.core.safety.WindowOverlapEvaluator
import com.aledari.arabicscreenagent.overlay.AgentOverlayController
import java.util.concurrent.atomic.AtomicLong

data class ExtractedScreen(
    val snapshot: ScreenSnapshot,
    val nodeHandles: Map<Int, AccessibilityNodeInfo>
)

internal class NodeScanBudget(
    private val maxNodes: Int,
    private val maxDepth: Int
) {
    var scannedNodes: Int = 0
        private set
    var isComplete: Boolean = true
        private set

    fun reserveNode(depth: Int): Boolean {
        if (depth > maxDepth || scannedNodes >= maxNodes) {
            isComplete = false
            return false
        }
        scannedNodes++
        return true
    }

    fun markIncomplete() {
        isComplete = false
    }
}

/**
 * Extracts visible UI accessibility nodes strictly from [AccessibilityService.rootInActiveWindow]
 * without taking screenshots. Still protects password fields (`isPassword`), sensitive input types,
 * and Android 14+ `accessibilityDataSensitive` flags. If depth or node budgets cut short the security scan,
 * the snapshot is marked incomplete so the safety guard can fail closed.
 */
object NodeTreeExtractor {

    private const val MAX_DEPTH = 28
    private const val MAX_NODES = 140
    internal const val MAX_SECURITY_SCAN_NODES = 1_000
    private val sequence = AtomicLong(0L)

    fun extract(
        service: AccessibilityService,
        overlayController: AgentOverlayController? = null
    ): ExtractedScreen? {
        val windowListResult = runCatching { service.windows }
        val windowListReadable = windowListResult.isSuccess && windowListResult.getOrNull() != null
        val windows = windowListResult.getOrNull().orEmpty()
        val root = resolveRootNode(service, windows) ?: return null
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
        val scanBudget = NodeScanBudget(MAX_SECURITY_SCAN_NODES, MAX_DEPTH)
        var nextId = 1

        fun traverse(node: AccessibilityNodeInfo?, depth: Int, nodeReserved: Boolean = false) {
            if (node == null) {
                scanBudget.markIncomplete()
                return
            }
            if (!nodeReserved && !scanBudget.reserveNode(depth)) return

            val isSensitiveFlag = if (Build.VERSION.SDK_INT >= 34) {
                node.isAccessibilityDataSensitive
            } else {
                false
            }
            val isPassword = node.isPassword
            val isSensitiveInput = AccessibilityFieldSafety.isSensitiveInputType(node.inputType)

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

                val safeStrings = AccessibilityFieldSafety.redactSensitiveStrings(
                    text = rawText,
                    contentDescription = rawDesc,
                    hintText = rawHint,
                    isPassword = isPassword,
                    isAccessibilityDataSensitive = isSensitiveFlag,
                    inputType = node.inputType
                )

                val shouldInclude = node.isVisibleToUser && bounds.isValid() && (
                    node.isClickable ||
                        node.isEditable ||
                        node.isScrollable ||
                        isPassword ||
                        isSensitiveFlag ||
                        safeStrings.text.isNotBlank() ||
                        safeStrings.contentDescription.isNotBlank() ||
                        safeStrings.hintText.isNotBlank()
                    )

                if (shouldInclude) {
                    val id = nextId++
                    nodes += ScreenNode(
                        nodeId = id,
                        packageName = node.packageName?.toString().orEmpty().ifBlank { activePkg },
                        className = node.className?.toString().orEmpty(),
                        viewId = viewId,
                        text = safeStrings.text,
                        contentDescription = safeStrings.contentDescription,
                        hintText = safeStrings.hintText,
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
                if (!scanBudget.reserveNode(depth + 1)) break
                traverse(node.getChild(i), depth + 1, nodeReserved = true)
            }
        }

        traverse(root, 0)

        val ownPackage = service.applicationContext.packageName
        val windowEvaluation = WindowOverlapEvaluator.evaluate(
            activePackage = activePkg,
            activeRootPresent = true,
            ownPackage = ownPackage,
            ownOverlayAttached = ownOverlayAttached,
            displayWidthPx = service.resources.displayMetrics.widthPixels,
            displayHeightPx = service.resources.displayMetrics.heightPixels,
            windows = windows.map { observeWindow(it, ownPackage) },
            windowListReadable = windowListReadable
        )

        val now = System.currentTimeMillis()
        val seq = sequence.incrementAndGet()
        val snapshot = ScreenSnapshot(
            timestampMs = now,
            activePackage = activePkg,
            windowCount = windowEvaluation.windowCount,
            windowSecurityState = windowEvaluation.windowSecurityState,
            hasForeignOverlayWindow = windowEvaluation.hasForeignOverlayWindow,
            foreignOverlayReason = windowEvaluation.foreignOverlayReason,
            hasUnreadableWindow = windowEvaluation.hasUnreadableWindow,
            ownStopOverlayDetected = windowEvaluation.ownStopOverlayDetected,
            containsPasswordNode = containsPassword,
            containsSensitiveDataFlag = containsSensitiveData,
            nodes = nodes,
            snapshotId = "${seq}_$now",
            securityScanComplete = scanBudget.isComplete
        )
        return ExtractedScreen(snapshot = snapshot, nodeHandles = handles)
    }

    private fun observeWindow(
        window: AccessibilityWindowInfo,
        ownPackage: String
    ): ObservedWindow {
        val root = runCatching { window.root }.getOrNull()
        val packageName = runCatching { root?.packageName?.toString().orEmpty() }.getOrDefault("")
        val title = runCatching { window.title?.toString().orEmpty() }.getOrDefault("")
        val type = when (runCatching { window.type }.getOrNull()) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> ObservedWindowType.APPLICATION
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> ObservedWindowType.INPUT_METHOD
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> ObservedWindowType.ACCESSIBILITY_OVERLAY
            AccessibilityWindowInfo.TYPE_SYSTEM -> ObservedWindowType.SYSTEM
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> ObservedWindowType.SPLIT_SCREEN_DIVIDER
            AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> ObservedWindowType.MAGNIFICATION_OVERLAY
            else -> ObservedWindowType.OTHER
        }
        val bounds = runCatching {
            Rect().also { window.getBoundsInScreen(it) }
        }.getOrNull()?.let { rect ->
            Bounds(rect.left, rect.top, rect.right, rect.bottom)
        } ?: Bounds(0, 0, 0, 0)

        return ObservedWindow(
            windowId = runCatching { window.id }.getOrDefault(0),
            type = type,
            packageName = packageName,
            title = title,
            isActive = runCatching { window.isActive }.getOrDefault(false),
            isFocused = runCatching { window.isFocused }.getOrDefault(false),
            isInPictureInPicture = runCatching { window.isInPictureInPictureMode }.getOrDefault(false),
            hasRootNode = root != null,
            bounds = bounds,
            matchesOwnStopOverlay = packageName == ownPackage &&
                title == AgentOverlayController.OVERLAY_WINDOW_TITLE
        )
    }

    private fun resolveRootNode(
        service: AccessibilityService,
        windows: List<AccessibilityWindowInfo>
    ): AccessibilityNodeInfo? {
        val activeRoot = service.rootInActiveWindow
        if (activeRoot != null) {
            return activeRoot
        }
        // Fallback for HyperOS/custom ROMs when popups/BottomSheets/dialogs cause rootInActiveWindow to be temporarily null:
        // Search in service.windows for active or focused window of TYPE_APPLICATION with root != null
        val appWindows = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val candidateWindow = appWindows.firstOrNull { (it.isActive || it.isFocused) && it.root != null }
            ?: appWindows.firstOrNull { it.root != null }
            ?: windows.firstOrNull { (it.isActive || it.isFocused) && it.root != null }

        return candidateWindow?.root
    }

}
