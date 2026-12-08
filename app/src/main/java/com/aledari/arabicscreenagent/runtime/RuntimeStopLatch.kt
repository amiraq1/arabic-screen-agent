package com.aledari.arabicscreenagent.runtime

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Stop state shared with accessibility actions. It deliberately outlives a RunSession so
 * removing a session cannot make a stop request disappear before a new run is started.
 */
internal class RuntimeStopLatch {
    private val requested = AtomicBoolean(false)

    fun requestStop() {
        requested.set(true)
    }

    fun resetForNewRun() {
        requested.set(false)
    }

    fun isRequested(): Boolean = requested.get()
}
