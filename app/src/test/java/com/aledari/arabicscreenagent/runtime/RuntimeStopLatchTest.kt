package com.aledari.arabicscreenagent.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class RuntimeStopLatchTest {
    @Test
    fun `stop remains requested after active session is removed`() {
        val stopLatch = RuntimeStopLatch()
        var activeSession: String? = "running"
        val stateLock = Any()

        synchronized(stateLock) {
            stopLatch.requestStop()
            activeSession = null
        }

        assertNull(activeSession)
        assertTrue(stopLatch.isRequested())
    }

    @Test
    fun `only starting a new run clears the stop request`() {
        val stopLatch = RuntimeStopLatch()

        stopLatch.requestStop()
        assertTrue(stopLatch.isRequested())

        stopLatch.resetForNewRun()
        assertFalse(stopLatch.isRequested())
    }

    @Test
    fun `concurrent observer sees stop state after session detachment`() {
        repeat(100) {
            val stopLatch = RuntimeStopLatch()
            val activeSession = AtomicReference<String?>("running")
            val stopRegistered = CountDownLatch(1)
            val allowDetach = CountDownLatch(1)
            val lostStop = AtomicBoolean(false)

            val stopper = thread {
                stopLatch.requestStop()
                stopRegistered.countDown()
                allowDetach.await()
                activeSession.set(null)
            }
            val observer = thread {
                stopRegistered.await()
                if (!stopLatch.isRequested()) lostStop.set(true)
                allowDetach.countDown()
                while (activeSession.get() != null) Thread.yield()
                if (!stopLatch.isRequested()) {
                    lostStop.set(true)
                }
            }

            stopper.join()
            observer.join()
            assertFalse("Stop state was lost after session detachment", lostStop.get())
        }
    }
}
