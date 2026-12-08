package com.aledari.arabicscreenagent.core.safety

import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.WindowSecurityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowOverlapEvaluatorTest {

    @Test
    fun `distinguishes own stop overlay and ignores thin system bars and keyboard`() {
        val windows = listOf(
            ObservedWindow(
                windowId = 1,
                type = ObservedWindowType.APPLICATION,
                packageName = SafetyPolicy.MAPS_PACKAGE,
                isActive = true,
                isFocused = true,
                hasRootNode = true,
                bounds = Bounds(0, 0, 1220, 2712)
            ),
            ObservedWindow(
                windowId = 2,
                type = ObservedWindowType.ACCESSIBILITY_OVERLAY,
                packageName = "com.aledari.arabicscreenagent",
                title = "ArabicScreenAgentStopOverlay",
                hasRootNode = true,
                bounds = Bounds(40, 120, 780, 420),
                matchesOwnStopOverlay = true
            ),
            ObservedWindow(
                windowId = 3,
                type = ObservedWindowType.SYSTEM,
                title = "StatusBar",
                hasRootNode = true,
                bounds = Bounds(0, 0, 1220, 110)
            ),
            ObservedWindow(
                windowId = 4,
                type = ObservedWindowType.SYSTEM,
                title = "NavigationBar",
                hasRootNode = true,
                bounds = Bounds(0, 2630, 1220, 2712)
            ),
            ObservedWindow(
                windowId = 5,
                type = ObservedWindowType.INPUT_METHOD,
                packageName = "com.google.android.inputmethod.latin",
                hasRootNode = true,
                bounds = Bounds(0, 1700, 1220, 2630)
            )
        )

        val eval = WindowOverlapEvaluator.evaluate(
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            activeRootPresent = true,
            ownPackage = "com.aledari.arabicscreenagent",
            ownOverlayAttached = true,
            displayWidthPx = 1220,
            displayHeightPx = 2712,
            windows = windows
        )

        assertEquals(WindowSecurityState.UNKNOWN_UNVERIFIABLE_BY_OS, eval.windowSecurityState)
        assertFalse(eval.hasForeignOverlayWindow)
        assertFalse(eval.hasUnreadableWindow)
        assertTrue(eval.ownStopOverlayDetected)
        assertEquals(5, eval.windowCount)
    }

    @Test
    fun `detects foreign accessibility overlay when not matching our stop overlay`() {
        val windows = listOf(
            ObservedWindow(
                windowId = 1,
                type = ObservedWindowType.APPLICATION,
                packageName = SafetyPolicy.MAPS_PACKAGE,
                isActive = true,
                hasRootNode = true,
                bounds = Bounds(0, 0, 1220, 2712)
            ),
            ObservedWindow(
                windowId = 2,
                type = ObservedWindowType.ACCESSIBILITY_OVERLAY,
                packageName = "com.example.other",
                hasRootNode = true,
                bounds = Bounds(100, 500, 900, 900),
                matchesOwnStopOverlay = false
            )
        )

        val eval = WindowOverlapEvaluator.evaluate(
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            activeRootPresent = true,
            ownPackage = "com.aledari.arabicscreenagent",
            ownOverlayAttached = true,
            displayWidthPx = 1220,
            displayHeightPx = 2712,
            windows = windows
        )

        assertTrue(eval.hasForeignOverlayWindow)
        assertFalse(eval.ownStopOverlayDetected)
    }

    @Test
    fun `detects duplicate accessibility overlay even when own overlay is attached`() {
        val windows = listOf(
            ObservedWindow(
                windowId = 1,
                type = ObservedWindowType.APPLICATION,
                packageName = SafetyPolicy.MAPS_PACKAGE,
                isActive = true,
                hasRootNode = true,
                bounds = Bounds(0, 0, 1220, 2712)
            ),
            ObservedWindow(
                windowId = 2,
                type = ObservedWindowType.ACCESSIBILITY_OVERLAY,
                packageName = "com.aledari.arabicscreenagent",
                hasRootNode = true,
                bounds = Bounds(40, 120, 780, 420),
                matchesOwnStopOverlay = true
            ),
            ObservedWindow(
                windowId = 3,
                type = ObservedWindowType.ACCESSIBILITY_OVERLAY,
                packageName = "com.example.attacker",
                hasRootNode = true,
                bounds = Bounds(50, 600, 900, 1000),
                matchesOwnStopOverlay = true
            )
        )

        val eval = WindowOverlapEvaluator.evaluate(
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            activeRootPresent = true,
            ownPackage = "com.aledari.arabicscreenagent",
            ownOverlayAttached = true,
            displayWidthPx = 1220,
            displayHeightPx = 2712,
            windows = windows
        )

        assertTrue(eval.ownStopOverlayDetected)
        assertTrue(eval.hasForeignOverlayWindow)
    }

    @Test
    fun `detects foreign overlapping application split screen expanded shade and unreadable window`() {
        val splitAndShade = WindowOverlapEvaluator.evaluate(
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            activeRootPresent = true,
            ownPackage = "com.aledari.arabicscreenagent",
            ownOverlayAttached = false,
            displayWidthPx = 1220,
            displayHeightPx = 2712,
            windows = listOf(
                ObservedWindow(
                    windowId = 1,
                    type = ObservedWindowType.APPLICATION,
                    packageName = SafetyPolicy.MAPS_PACKAGE,
                    hasRootNode = true,
                    bounds = Bounds(0, 0, 1220, 1300)
                ),
                ObservedWindow(
                    windowId = 2,
                    type = ObservedWindowType.SPLIT_SCREEN_DIVIDER,
                    bounds = Bounds(0, 1300, 1220, 1320)
                ),
                ObservedWindow(
                    windowId = 3,
                    type = ObservedWindowType.SYSTEM,
                    title = "NotificationShade",
                    hasRootNode = true,
                    bounds = Bounds(0, 0, 1220, 1800)
                )
            )
        )
        assertTrue(splitAndShade.hasForeignOverlayWindow)

        val unreadableApp = WindowOverlapEvaluator.evaluate(
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            activeRootPresent = true,
            ownPackage = "com.aledari.arabicscreenagent",
            ownOverlayAttached = false,
            displayWidthPx = 1220,
            displayHeightPx = 2712,
            windows = listOf(
                ObservedWindow(
                    windowId = 1,
                    type = ObservedWindowType.APPLICATION,
                    packageName = SafetyPolicy.MAPS_PACKAGE,
                    hasRootNode = false,
                    bounds = Bounds(0, 0, 1220, 2712)
                )
            )
        )
        assertTrue(unreadableApp.hasUnreadableWindow)
        assertEquals(WindowSecurityState.UNREADABLE_OR_RESTRICTED, unreadableApp.windowSecurityState)
    }

    @Test
    fun `fails closed when window enumeration is unavailable or an unknown window has no root`() {
        val activeApp = ObservedWindow(
            windowId = 1,
            type = ObservedWindowType.APPLICATION,
            packageName = SafetyPolicy.MAPS_PACKAGE,
            isActive = true,
            hasRootNode = true,
            bounds = Bounds(0, 0, 1220, 2712)
        )
        val unavailable = WindowOverlapEvaluator.evaluate(
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            activeRootPresent = true,
            ownPackage = "com.aledari.arabicscreenagent",
            ownOverlayAttached = false,
            displayWidthPx = 1220,
            displayHeightPx = 2712,
            windows = listOf(activeApp),
            windowListReadable = false
        )
        assertTrue(unavailable.hasUnreadableWindow)
        assertEquals(WindowSecurityState.UNREADABLE_OR_RESTRICTED, unavailable.windowSecurityState)

        val unknownWindowWithoutRoot = WindowOverlapEvaluator.evaluate(
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            activeRootPresent = true,
            ownPackage = "com.aledari.arabicscreenagent",
            ownOverlayAttached = false,
            displayWidthPx = 1220,
            displayHeightPx = 2712,
            windows = listOf(
                activeApp,
                ObservedWindow(
                    windowId = 2,
                    type = ObservedWindowType.OTHER,
                    packageName = "com.example.unknown",
                    hasRootNode = false,
                    bounds = Bounds(100, 500, 900, 1000)
                )
            )
        )
        assertTrue(unknownWindowWithoutRoot.hasUnreadableWindow)
        assertTrue(unknownWindowWithoutRoot.hasForeignOverlayWindow)
        assertEquals(WindowSecurityState.UNREADABLE_OR_RESTRICTED, unknownWindowWithoutRoot.windowSecurityState)
    }
}
