package com.aledari.arabicscreenagent.accessibility

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

internal fun interface GestureDispatchResultCallback {
    fun onResult(completed: Boolean)
}

/**
 * Awaits an asynchronous dispatch result. Cancellation closes the callback gate and cancels
 * this wait; Android's dispatchGesture API exposes no handle for cancelling an injected gesture.
 */
internal suspend fun awaitGestureDispatch(
    timeoutMs: Long,
    dispatch: (GestureDispatchResultCallback) -> Boolean
): Boolean = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { continuation ->
        val state = AtomicInteger(PENDING)
        continuation.invokeOnCancellation {
            state.compareAndSet(PENDING, CANCELLED)
        }

        val accepted = dispatch { completed ->
            if (state.compareAndSet(PENDING, FINISHED) && continuation.isActive) {
                continuation.resume(completed)
            }
        }
        if (!accepted && state.compareAndSet(PENDING, FINISHED) && continuation.isActive) {
            continuation.resume(false)
        }
    }
} ?: false

private const val PENDING = 0
private const val FINISHED = 1
private const val CANCELLED = 2
