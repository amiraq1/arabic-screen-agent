package com.aledari.arabicscreenagent.core.safety

import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.Bounds
import com.aledari.arabicscreenagent.core.model.ScreenNode
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotRevalidatorTest {

    private val guard = SafetyGuard()

    private fun node(
        id: Int = 1,
        text: String = "ابحث هنا",
        viewId: String = "search_omnibox",
        editable: Boolean = false,
        password: Boolean = false,
        bounds: Bounds = Bounds(20, 40, 500, 140)
    ) = ScreenNode(
        nodeId = id,
        packageName = SafetyPolicy.MAPS_PACKAGE,
        className = if (editable) "android.widget.EditText" else "android.widget.TextView",
        viewId = viewId,
        text = text,
        isClickable = true,
        isEditable = editable,
        isPassword = password,
        bounds = bounds
    )

    @Test
    fun `confirms exact matching snapshot and node`() {
        val snap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node()),
            snapshotId = "s1"
        )
        val result = SnapshotRevalidator.revalidateBeforeExecution(
            plannedSnapshot = snap,
            liveSnapshot = snap,
            action = AgentAction.TapNode(1, "ابحث هنا", 0.9, "tap"),
            history = emptyList(),
            safetyGuard = guard
        )
        assertTrue(result is RevalidationOutcome.Confirmed)
    }

    @Test
    fun `requests re-read when target node shifts significantly before execution`() {
        val planned = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(bounds = Bounds(20, 40, 500, 140))),
            snapshotId = "s1"
        )
        val shifted = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(bounds = Bounds(20, 260, 500, 360))),
            snapshotId = "s2"
        )
        val result = SnapshotRevalidator.revalidateBeforeExecution(
            plannedSnapshot = planned,
            liveSnapshot = shifted,
            action = AgentAction.TapNode(1, "ابحث هنا", 0.9, "tap"),
            history = emptyList(),
            safetyGuard = guard
        )
        assertTrue(result is RevalidationOutcome.NeedsReRead)
    }

    @Test
    fun `requests re-read when node label changes before tap`() {
        val planned = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(text = "ابحث هنا")),
            snapshotId = "s1"
        )
        val changed = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(text = "ابدأ الملاحة")),
            snapshotId = "s2"
        )
        val result = SnapshotRevalidator.revalidateBeforeExecution(
            plannedSnapshot = planned,
            liveSnapshot = changed,
            action = AgentAction.TapNode(1, "ابحث هنا", 0.9, "tap"),
            history = emptyList(),
            safetyGuard = guard
        )
        assertTrue(result is RevalidationOutcome.NeedsReRead)
    }

    @Test
    fun `stops immediately if live screen turns into sensitive password screen`() {
        val planned = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(editable = true)),
            snapshotId = "s1"
        )
        val passwordLive = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            containsPasswordNode = true,
            nodes = listOf(node(text = "", editable = true, password = true)),
            snapshotId = "s2"
        )
        val result = SnapshotRevalidator.revalidateBeforeExecution(
            plannedSnapshot = planned,
            liveSnapshot = passwordLive,
            action = AgentAction.TypeText(1, "أقرب صيدلية", true, "ابحث هنا", 0.9, "type"),
            history = emptyList(),
            safetyGuard = guard
        )
        assertTrue(result is RevalidationOutcome.StopUnsafeOrChanged)
    }

    @Test
    fun `stops immediately if live screen turns into OTP or verification screen`() {
        val planned = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node()),
            snapshotId = "planned-search"
        )
        val otpLive = ScreenSnapshot(
            timestampMs = 2L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(text = "أدخل رمز التحقق", viewId = "verification_code", editable = true)),
            snapshotId = "live-otp"
        )
        val result = SnapshotRevalidator.revalidateBeforeExecution(
            plannedSnapshot = planned,
            liveSnapshot = otpLive,
            action = AgentAction.TapNode(1, "ابحث هنا", 0.9, "tap"),
            history = emptyList(),
            safetyGuard = guard
        )
        assertTrue(result is RevalidationOutcome.StopUnsafeOrChanged)
        assertTrue((result as RevalidationOutcome.StopUnsafeOrChanged).code == "OTP_OR_VERIFICATION_SCREEN")
    }

    @Test
    fun `task context sensitive action stops immediately during revalidation`() {
        val snap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node()),
            snapshotId = "safe-search"
        )
        val result = SnapshotRevalidator.revalidateBeforeExecution(
            plannedSnapshot = snap,
            liveSnapshot = snap,
            action = AgentAction.TapNode(1, "ابحث هنا", 0.9, "tap"),
            history = emptyList(),
            safetyGuard = guard,
            taskContext = "احذف الحساب"
        )
        assertTrue(result is RevalidationOutcome.StopUnsafeOrChanged)
        assertTrue((result as RevalidationOutcome.StopUnsafeOrChanged).code == "SENSITIVE_ACTION_DELETE_OR_UNINSTALL")
    }

    @Test
    fun `verifies typed Arabic text in snapshot ignoring extra whitespace`() {
        val snap = ScreenSnapshot(
            timestampMs = 1L,
            activePackage = SafetyPolicy.MAPS_PACKAGE,
            windowCount = 1,
            nodes = listOf(node(id = 1, text = "  أقرب   صيدلية ", editable = true))
        )
        assertTrue(TextVerificationHelper.verifyTypedTextInSnapshot(snap, 1, "أقرب صيدلية"))
        assertFalse(TextVerificationHelper.verifyTypedTextInSnapshot(snap, 1, "مطعم"))
    }
}
