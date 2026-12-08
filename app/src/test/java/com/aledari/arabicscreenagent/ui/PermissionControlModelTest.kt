package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.R
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionControlModelTest {

    @Test
    fun `runtime permission transitions respect never asked single denial and permanent denial`() {
        var record = RuntimePermissionRecord()

        // Initially never requested
        assertEquals(
            RuntimePermissionState.NOT_REQUESTED,
            PermissionStatusResolver.resolveRuntimeState(
                sdkInt = 36,
                minRequiredSdk = 33,
                isGranted = false,
                shouldShowRationale = false,
                record = record
            )
        )

        // First denial where Android flips shouldShowRationale = true
        record = PermissionStatusResolver.recordPromptOutcome(
            granted = false,
            shouldShowRationale = true,
            previous = record
        )
        assertEquals(
            RuntimePermissionState.DENIED_CAN_RETRY,
            PermissionStatusResolver.resolveRuntimeState(
                sdkInt = 36,
                minRequiredSdk = 33,
                isGranted = false,
                shouldShowRationale = true,
                record = record
            )
        )

        // Second denial ("Don't allow" again): rationale becomes false after previously being true
        record = PermissionStatusResolver.recordPromptOutcome(
            granted = false,
            shouldShowRationale = false,
            previous = record
        )
        assertEquals(
            RuntimePermissionState.DENIED_PERMANENTLY,
            PermissionStatusResolver.resolveRuntimeState(
                sdkInt = 36,
                minRequiredSdk = 33,
                isGranted = false,
                shouldShowRationale = false,
                record = record
            )
        )

        // Granting resets denial history
        record = PermissionStatusResolver.recordPromptOutcome(
            granted = true,
            shouldShowRationale = false,
            previous = record
        )
        assertEquals(
            RuntimePermissionState.GRANTED,
            PermissionStatusResolver.resolveRuntimeState(
                sdkInt = 36,
                minRequiredSdk = 33,
                isGranted = true,
                shouldShowRationale = false,
                record = record
            )
        )
    }

    @Test
    fun `post notifications not required below Android 13`() {
        assertEquals(
            RuntimePermissionState.NOT_REQUIRED_ON_OS,
            PermissionStatusResolver.resolveRuntimeState(
                sdkInt = 32,
                minRequiredSdk = 33,
                isGranted = false,
                shouldShowRationale = false,
                record = RuntimePermissionRecord()
            )
        )
    }

    @Test
    fun `location state distinguishes approximate only from precise and denied`() {
        assertEquals(
            RuntimePermissionState.GRANTED_APPROXIMATE_ONLY,
            PermissionStatusResolver.resolveLocationState(
                coarseGranted = true,
                fineGranted = false,
                shouldShowCoarseRationale = false,
                shouldShowFineRationale = false,
                record = RuntimePermissionRecord(hasRequestedBefore = true)
            )
        )

        assertEquals(
            RuntimePermissionState.GRANTED,
            PermissionStatusResolver.resolveLocationState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowCoarseRationale = false,
                shouldShowFineRationale = false,
                record = RuntimePermissionRecord(hasRequestedBefore = true)
            )
        )

        val deniedTwice = RuntimePermissionRecord(
            hasRequestedBefore = true,
            sawRationale = false,
            deniedWithoutRationaleCount = 2
        )
        assertEquals(
            RuntimePermissionState.DENIED_PERMANENTLY,
            PermissionStatusResolver.resolveLocationState(
                coarseGranted = false,
                fineGranted = false,
                shouldShowCoarseRationale = false,
                shouldShowFineRationale = false,
                record = deniedTwice
            )
        )
    }

    @Test
    fun `internet policy summary reflects local lock vs external revocable consent`() {
        val local = PermissionStatusResolver.resolveInternetSummary(
            kind = ProviderKind.LOCAL_DRY_RUN,
            externalScreenSharingApproved = false
        )
        assertFalse(local.isActiveExternal)
        assertEquals(R.string.internet_policy_local_status, local.statusTextRes)

        val remoteUnapproved = PermissionStatusResolver.resolveInternetSummary(
            kind = ProviderKind.OPENROUTER,
            externalScreenSharingApproved = false
        )
        assertFalse(remoteUnapproved.isActiveExternal)
        assertEquals(R.string.internet_policy_external_disabled_status, remoteUnapproved.statusTextRes)

        val remoteApproved = PermissionStatusResolver.resolveInternetSummary(
            kind = ProviderKind.OPENROUTER,
            externalScreenSharingApproved = true
        )
        assertTrue(remoteApproved.isActiveExternal)
        assertEquals(R.string.internet_policy_external_active_status, remoteApproved.statusTextRes)
        assertTrue(remoteApproved.badgeText.contains("الإلغاء"))
    }
}
