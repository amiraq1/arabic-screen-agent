package com.aledari.arabicscreenagent.storage

import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-memory consent for the current app process only. Approval is never persisted;
 * each process starts without approval, and legacy saved grants must not be restored.
 */
object SessionConsentStore {
    private val approvedInSession = AtomicBoolean(false)

    fun isApproved(): Boolean = approvedInSession.get()

    /** Explicitly clears any prior in-memory state at application process startup. */
    fun resetForProcessStart() {
        approvedInSession.set(false)
    }

    fun setApproved(approved: Boolean) {
        approvedInSession.set(approved)
    }

    fun revoke() {
        approvedInSession.set(false)
    }
}
