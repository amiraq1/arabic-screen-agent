package com.aledari.arabicscreenagent.storage

import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-memory per-process session consent store.
 * Starts as false on every cold app start so external screen sharing
 * is never silently carried over across sessions or device restarts.
 */
object SessionConsentStore {
    private val approvedInSession = AtomicBoolean(false)

    fun isApproved(): Boolean = approvedInSession.get()

    fun setApproved(approved: Boolean) {
        approvedInSession.set(approved)
    }

    fun revoke() {
        approvedInSession.set(false)
    }
}
