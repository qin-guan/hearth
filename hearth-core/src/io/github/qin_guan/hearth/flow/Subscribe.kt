package io.github.qin_guan.hearth.flow

import io.github.qin_guan.hearth.app.HearthApp
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("io.github.qin_guan.hearth.flow.Subscribe")

/**
 * Runs [action] for each element, one at a time, until [scope] or the returned job is
 * cancelled. An exception thrown by [action] is logged and the next element is still
 * handled, unlike with `onEach { }.launchIn(scope)`, where it ends the collection.
 *
 * Collection has started by the time this returns, so nothing emitted afterwards is
 * missed by a directly collected source. A failure of the flow itself is not caught.
 */
public fun <T> Flow<T>.subscribe(scope: CoroutineScope, action: suspend (T) -> Unit): Job =
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        collect { value -> runIsolated(value, action) }
    }

/**
 * Like [subscribe], running up to [maxConcurrency] actions at once, so a slow one does
 * not hold up the next. Completion order is not guaranteed. While all slots are busy,
 * the flow is not collected further.
 */
public fun <T> Flow<T>.subscribeConcurrent(
    scope: CoroutineScope,
    maxConcurrency: Int = 16,
    action: suspend (T) -> Unit,
): Job {
    require(maxConcurrency > 0) { "maxConcurrency must be positive, was $maxConcurrency" }
    return scope.launch(start = CoroutineStart.UNDISPATCHED) {
        val slots = Semaphore(maxConcurrency)
        collect { value ->
            slots.acquire()
            launch {
                try {
                    runIsolated(value, action)
                } finally {
                    slots.release()
                }
            }
        }
    }
}

/**
 * [subscribe] bound to the surrounding app:
 *
 * ```kotlin
 * app("motion-lights") {
 *     binarySensor("binary_sensor.motion").stateChanges()
 *         .turnedOn()
 *         .subscribe { light("light.hallway").turnOn() }
 * }
 * ```
 */
context(app: HearthApp)
public fun <T> Flow<T>.subscribe(action: suspend (T) -> Unit): Job = subscribe(app, action)

/** [subscribeConcurrent] bound to the surrounding app. */
context(app: HearthApp)
public fun <T> Flow<T>.subscribeConcurrent(
    maxConcurrency: Int = 16,
    action: suspend (T) -> Unit,
): Job = subscribeConcurrent(app, maxConcurrency, action)

private suspend fun <T> runIsolated(value: T, action: suspend (T) -> Unit) {
    try {
        action(value)
    } catch (e: Exception) {
        // A timeout inside the action is a failure; cancellation of the subscription is not.
        val context = currentCoroutineContext()
        context.ensureActive()
        log.error("Subscriber failed in '{}'; continuing", context[CoroutineName]?.name ?: "unnamed scope", e)
    }
}
