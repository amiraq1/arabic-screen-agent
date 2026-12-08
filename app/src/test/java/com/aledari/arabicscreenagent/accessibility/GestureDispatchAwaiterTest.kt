package com.aledari.arabicscreenagent.accessibility

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class GestureDispatchAwaiterTest {
    @Test
    fun `accepted dispatch completes from callback`() = runBlocking {
        val result = awaitGestureDispatch(timeoutMs = 1_000L) { callback ->
            callback.onResult(true)
            true
        }

        assertTrue(result)
    }

    @Test
    fun `rejected dispatch returns false`() = runBlocking {
        val result = awaitGestureDispatch(timeoutMs = 1_000L) { false }

        assertFalse(result)
    }

    @Test
    fun `cancellation ends wait and ignores a late platform callback`() = runBlocking {
        val callbackReady = CompletableDeferred<GestureDispatchResultCallback>()
        val waiter = async {
            awaitGestureDispatch(timeoutMs = 5_000L) { callback ->
                callbackReady.complete(callback)
                true
            }
        }
        val callback = callbackReady.await()

        waiter.cancelAndJoin()
        callback.onResult(true)

        assertTrue(waiter.isCancelled)
    }

    @Test
    fun `cancellation racing with callback does not double complete`() = runBlocking {
        repeat(100) {
            val callbackReady = CompletableDeferred<GestureDispatchResultCallback>()
            val waiter = async {
                awaitGestureDispatch(timeoutMs = 5_000L) { callback ->
                    callbackReady.complete(callback)
                    true
                }
            }
            val callback = callbackReady.await()
            val start = CountDownLatch(1)
            val callbackFailure = AtomicReference<Throwable?>(null)

            val cancelThread = thread {
                start.await()
                waiter.cancel()
            }
            val callbackThread = thread {
                start.await()
                try {
                    callback.onResult(true)
                } catch (error: Throwable) {
                    callbackFailure.set(error)
                }
            }

            start.countDown()
            cancelThread.join()
            callbackThread.join()
            val result = try {
                waiter.await()
            } catch (_: CancellationException) {
                null
            }

            assertNull("Late callback threw while cancellation raced", callbackFailure.get())
            assertTrue("Waiter must either complete or be cancelled", result == true || waiter.isCancelled)
        }
    }
}
