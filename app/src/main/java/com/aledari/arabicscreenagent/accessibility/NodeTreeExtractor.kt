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
import com.aledari.arabicscreenagent.core.safety.ObservedWindow
import com.aledari.arabicscreenagent.core.safety.ObservedWindowType
import com.aledari.arabicscreenagent.core.safety.WindowOverlapEvaluator
import com.aledari.arabicscreenagent.overlay.AgentOverlayController
import java.util.concurrent.atomic.AtomicLong

data class ExtractedScreen(
    val snapshot: ScreenSnapshot,
    val nodeHandles: Map<Int, AccessibilityNodeInfo>
)

/**
 * Extracts visible UI accessibility nodes without taking screenshots.
 * Detects password flags, Android 14+ accessibilityDataSensitive flags, sensitive InputTypes,
 * and overlapping windows while distinguishing our own floating STOP button overlay.
 * Explicitly sets unknown window FLAG_SECURE state rather than claiming the window is safe.
 */
object NodeTreeExtractor {

    private const val MAX_DEPTH = 28
    private const val MAX_NODES = 140
    private val sequence = AtomicLong(0L)

    fun extract(
        service: AccessibilityService,
        overlayController: AgentOverlayController? = null
    ): ExtractedScreen? {
        val root = service.rootInActiveWindow ?: return null
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        val activePkg = root.packageName?.toString().orEmpty()
        val metrics = service.resources.displayMetrics
        val ownOverlayAttached = overlayController?.isAttached() == true
        val ownOverlayBounds = overlayController?.currentBounds()

        val observedWindows = windows.map { window ->
            mapObservedWindow(
                window = window,
                ownPackage = service.packageName,
                ownOverlayAttached = ownOverlayAttached,
                ownOverlayBounds = ownOverlayBounds
            )
        }
        val windowEval = WindowOverlapEvaluator.evaluate(
            activePackage = activePkg,
            activeRootPresent = true,
            ownPackage = service.packageName,
            ownOverlayAttached = ownOverlayAttached,
            displayWidthPx = metrics.widthPixels,
            displayHeightPx = metrics.heightPixels,
            windows = observedWindows
        )

        val nodes = mutableListOf<ScreenNode>()
        val handles = linkedMapOf<Int, AccessibilityNodeInfo>()
        var containsPassword = false
        var containsSensitiveData = false
        var nextId = 1

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_DEPTH || nodes.size >= MAX_NODES) return

            val isSensitiveFlag = if (Build.VERSION.SDK_INT >= 34) {
                node.isAccessibilityDataSensitive
            } else {
                false
            }
            val isPassword = node.isPassword
            val isSensitiveInput = isSensitiveInputType(node.inputType)

            if (isPassword || isSensitiveInput) containsPassword = true
            if (isSensitiveFlag) containsSensitiveData = true

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom)

            val hideNodeStrings = isPassword || isSensitiveFlag || isSensitiveInput
            val text = if (hideNodeStrings) "" else node.text?.toString().orEmpty()
            val desc = if (hideNodeStrings) "" else node.contentDescription?.toString().orEmpty()
            val hint = if (hideNodeStrings) "" else node.hintText?.toString().orEmpty()
            val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()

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

            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }

        traverse(root, 0)

        val now = System.currentTimeMillis()
        val seq = sequence.incrementAndGet()
        val snapshot = ScreenSnapshot(
            timestampMs = now,
            activePackage = activePkg,
            windowCount = windowEval.windowCount,
            windowSecurityState = windowEval.windowSecurityState,
            hasForeignOverlayWindow = windowEval.hasForeignOverlayWindow,
            foreignOverlayReason = windowEval.foreignOverlayReason,
            hasUnreadableWindow = windowEval.hasUnreadableWindow,
            ownStopOverlayDetected = windowEval.ownStopOverlayDetected,
            containsPasswordNode = containsPassword,
            containsSensitiveDataFlag = containsSensitiveData,
            nodes = nodes,
            snapshotId = "${seq}_$now"
        )
        return ExtractedScreen(snapshot = snapshot, nodeHandles = handles)
    }

    private fun mapObservedWindow(
        window: AccessibilityWindowInfo,
        ownPackage: String,
        ownOverlayAttached: Boolean,
        ownOverlayBounds: Bounds?
    ): ObservedWindow {
        val windowRoot = runCatching { window.root }.getOrNull()
        val pkg = windowRoot?.packageName?.toString().orEmpty()
        val title = runCatching { window.title?.toString().orEmpty() }.getOrDefault("")
        val rect = Rect()
        runCatching { window.getBoundsInScreen(rect) }
        val bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom)

        val mappedType = when (window.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> ObservedWindowType.APPLICATION
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> ObservedWindowType.INPUT_METHOD
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> ObservedWindowType.ACCESSIBILITY_OVERLAY
            AccessibilityWindowInfo.TYPE_SYSTEM -> ObservedWindowType.SYSTEM
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> ObservedWindowType.SPLIT_SCREEN_DIVIDER
            AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> ObservedWindowType.MAGNIFICATION_OVERLAY
            else -> ObservedWindowType.OTHER
        }

        val matchesOwnOverlay = ownOverlayAttached &&
            mappedType == ObservedWindowType.ACCESSIBILITY_OVERLAY &&
            (
                title == AgentOverlayController.OVERLAY_WINDOW_TITLE ||
                    pkg == ownPackage ||
                    (ownOverlayBounds != null && bounds.isValid() && ownOverlayBounds.isWithinShift(bounds, 60))
                )

        return ObservedWindow(
            windowId = window.id,
            type = mappedType,
            packageName = pkg,
            title = title,
            isActive = window.isActive,
            isFocused = window.isFocused,
            isInPictureInPicture = window.isInPictureInPictureMode,
            hasRootNode = windowRoot != null,
            bounds = bounds,
            matchesOwnStopOverlay = matchesOwnOverlay
        )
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
