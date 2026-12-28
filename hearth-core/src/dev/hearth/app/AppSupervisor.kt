package dev.hearth.app

import dev.hearth.Hearth
import dev.hearth.protocol.Target
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

/**
 * NetDaemon-style per-app enable switch: ensures the toggle helper exists, then starts
 * and stops the app as it flips. A missing toggle counts as enabled, so apps still run
 * with tokens that cannot create helpers.
 */
internal class AppSupervisor(
    private val hearth: Hearth,
    private val definition: AppDefinition,
) {
    private val log = LoggerFactory.getLogger(AppSupervisor::class.java)
    private val toggleId = toggleEntityId(definition.name)

    suspend fun supervise() {
        ensureToggle()
        val parent = currentCoroutineContext()
        var running: Job? = null
        hearth.states.stateFlow(toggleId)
            .map { it?.state != "off" }
            .distinctUntilChanged()
            .collect { enabled ->
                if (enabled) {
                    running = start(CoroutineScope(parent + SupervisorJob(parent.job)))
                } else {
                    running?.let {
                        log.info("App '{}' disabled via {}; stopping", definition.name, toggleId)
                        it.cancelAndJoin()
                    }
                    running = null
                }
            }
    }

    /** Launches the app's block in a fresh scope and returns the job that owns everything it starts. */
    private fun start(parent: CoroutineScope): Job {
        val name = definition.name
        val handler = CoroutineExceptionHandler { _, e -> log.error("Uncaught exception in app '{}'", name, e) }
        val scope = CoroutineScope(parent.coroutineContext + CoroutineName("app:$name") + handler)
        val app = HearthApp(name, hearth, scope)
        scope.launch {
            try {
                definition.block(app)
                log.info("App '{}' started", name)
            } catch (e: Exception) {
                ensureActive() // cancellation of the app itself is not a startup failure
                log.error("App '{}' failed during startup", name, e)
            }
        }
        return scope.coroutineContext.job
    }

    private suspend fun ensureToggle() {
        if (hearth.states.current(toggleId) != null) return
        try {
            hearth.connection.command("input_boolean/create", buildJsonObject {
                put("name", toggleId.removePrefix("input_boolean."))
            })
            // New helpers start "off"; default a freshly created app to enabled.
            hearth.callService("input_boolean", "turn_on", target = Target.entities(toggleId))
            withTimeoutOrNull(5.seconds) {
                hearth.states.stateFlow(toggleId).first { it?.state == "on" }
            }
            log.info("Created toggle {} for app '{}'", toggleId, definition.name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn(
                "Could not create toggle {} for app '{}' ({}); app will run unconditionally",
                toggleId, definition.name, e.message,
            )
        }
    }
}
