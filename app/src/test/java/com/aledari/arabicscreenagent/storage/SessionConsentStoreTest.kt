package com.aledari.arabicscreenagent.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionConsentStoreTest {

    @Test
    fun `session consent starts disabled and can be granted and immediately revoked in memory`() {
        SessionConsentStore.revoke()
        assertFalse(SessionConsentStore.isApproved())

        SessionConsentStore.setApproved(true)
        assertTrue(SessionConsentStore.isApproved())

        SessionConsentStore.revoke()
        assertFalse(SessionConsentStore.isApproved())
    }
}
