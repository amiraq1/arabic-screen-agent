package com.aledari.arabicscreenagent.core.safety

import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.WindowSecurityState

enum class ObservedWindowType {
    APPLICATION,
    INPUT_METHOD,
    ACCESSIBILITY_OVERLAY,
    SYSTEM,
    SPLIT_SCREEN_DIVIDER,
    MAGNIFICATION_OVERLAY,
    OTHER
}

data class ObservedWindow(
    val windowId: Int = 0,
    val type: ObservedWindowType,
    val packageName: String = "",
    val title: String = "",
    val isActive: Boolean = false,
    val isFocused: Boolean = false,
    val isInPictureInPicture: Boolean = false,
    val hasRootNode: Boolean = false,
    val bounds: Bounds = Bounds(0, 0, 0, 0),
    val matchesOwnStopOverlay: Boolean = false
)

data class WindowOverlapEvaluation(
    val windowSecurityState: WindowSecurityState,
    val hasForeignOverlayWindow: Boolean,
    val foreignOverlayReason: String,
    val hasUnreadableWindow: Boolean,
    val ownStopOverlayDetected: Boolean,
    val windowCount: Int
)

/**
 * Evaluates visible Accessibility windows to:
 * 1) Distinguish our own floating STOP overlay so local operation is not disrupted.
 * 2) Detect foreign overlapping apps, PiP, split-screen, notification shades/dialogs, and unreadable windows.
 * 3) Explicitly mark other apps' window security as [WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS]
 *    rather than falsely claiming FLAG_SECURE is absent.
 */
object WindowOverlapEvaluator {

    fun evaluate(
        activePackage: String,
        activeRootPresent: Boolean,
        ownPackage: String,
        ownOverlayAttached: Boolean,
        displayWidthPx: Int,
        displayHeightPx: Int,
        windows: List<ObservedWindow>,
        windowListReadable: Boolean = true
    ): WindowOverlapEvaluation {
        var ownStopOverlayDetected = false
        var hasForeignOverlay = false
        var foreignReason = ""
        var hasUnreadable = !activeRootPresent || !windowListReadable || windows.isEmpty()

        for (window in windows) {
            when (window.type) {
                ObservedWindowType.ACCESSIBILITY_OVERLAY -> {
                    if (!window.hasRootNode) {
                        hasUnreadable = true
                    }
                    val isOurOverlay = ownOverlayAttached &&
                        window.matchesOwnStopOverlay &&
                        !ownStopOverlayDetected
                    if (isOurOverlay) {
                        ownStopOverlayDetected = true
                    } else if (!hasForeignOverlay) {
                        hasForeignOverlay = true
                        foreignReason = "تم رصد نافذة إمكانية وصول خارجية متداخلة على الشاشة."
                    }
                }

                ObservedWindowType.APPLICATION -> {
                    if (!window.hasRootNode) {
                        hasUnreadable = true
                    }
                    val otherAppPkg = window.packageName.isNotBlank() &&
                        window.packageName != activePackage &&
                        window.packageName != ownPackage
                    val foreignPip = window.isInPictureInPicture &&
                        window.packageName != activePackage &&
                        window.packageName != ownPackage
                    if ((otherAppPkg || foreignPip) && !hasForeignOverlay) {
                        hasForeignOverlay = true
                        foreignReason = "تم رصد نافذة تطبيق أخرى متداخلة أو عائمة على الشاشة."
                    }
                }

                ObservedWindowType.SPLIT_SCREEN_DIVIDER -> {
                    if (!hasForeignOverlay) {
                        hasForeignOverlay = true
                        foreignReason = "الشاشة في وضع التقسيم مع نافذة أخرى."
                    }
                }

                ObservedWindowType.SYSTEM -> {
                    val isEdgeBar = isThinSystemEdgeBar(window.bounds, displayWidthPx, displayHeightPx)
                    if (!isEdgeBar && window.bounds.isValid() && !hasForeignOverlay) {
                        hasForeignOverlay = true
                        foreignReason = "توجد نافذة نظام أو لوحة إشعارات متداخلة فوق التطبيق."
                    }
                }

                ObservedWindowType.INPUT_METHOD,
                ObservedWindowType.MAGNIFICATION_OVERLAY -> {
                    // Soft keyboard (IME) and system magnification are expected during normal search input;
                    // their node trees are never read or forwarded.
                }

                ObservedWindowType.OTHER -> {
                    if (!window.hasRootNode) {
                        hasUnreadable = true
                    }
                    if (!window.isActive && window.bounds.isValid() &&
                        !isThinSystemEdgeBar(window.bounds, displayWidthPx, displayHeightPx) &&
                        !hasForeignOverlay
                    ) {
                        hasForeignOverlay = true
                        foreignReason = "تم رصد نافذة غير معروفة متداخلة على الشاشة."
                    }
                }
            }
        }

        val securityState = if (!activeRootPresent || hasUnreadable) {
            WindowSecurityState.UNREADABLE_OR_RESTRICTED
        } else {
            WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS
        }

        val effectiveWindowCount = windows.size.coerceAtLeast(if (activeRootPresent) 1 else 0)
        return WindowOverlapEvaluation(
            windowSecurityState = securityState,
            hasForeignOverlayWindow = hasForeignOverlay,
            foreignOverlayReason = foreignReason,
            hasUnreadableWindow = hasUnreadable,
            ownStopOverlayDetected = ownStopOverlayDetected,
            windowCount = effectiveWindowCount
        )
    }

    private fun isThinSystemEdgeBar(bounds: Bounds, displayWidthPx: Int, displayHeightPx: Int): Boolean {
        if (!bounds.isValid()) return true
        if (displayWidthPx <= 0 || displayHeightPx <= 0) {
            return bounds.height <= 180
        }
        val topEdgeThreshold = (displayHeightPx * 0.05).toInt().coerceAtLeast(24)
        val horizontalBarMaxHeight = (displayHeightPx * 0.14).toInt().coerceAtLeast(140)
        val bottomEdgeStart = (displayHeightPx * 0.86).toInt()
        val verticalBarMaxWidth = (displayWidthPx * 0.14).toInt().coerceAtLeast(100)

        val isTopStatusBar = bounds.top <= topEdgeThreshold && bounds.height <= horizontalBarMaxHeight
        val isBottomNavBar = bounds.bottom >= bottomEdgeStart && bounds.height <= horizontalBarMaxHeight
        val isLeftEdgeStrip = bounds.left <= (displayWidthPx * 0.05).toInt() && bounds.width <= verticalBarMaxWidth
        val isRightEdgeStrip = bounds.right >= (displayWidthPx * 0.90).toInt() && bounds.width <= verticalBarMaxWidth
        return isTopStatusBar || isBottomNavBar || isLeftEdgeStrip || isRightEdgeStrip
    }
}
