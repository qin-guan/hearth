package io.github.qin_guan.hearth.app

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.protocol.Target
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

/**
 * Runs one app whenever it should be running: while its toggle is not `off` (NetDaemon's
 * per-app enable switch) and, optionally, while connected. A missing toggle counts as
 * enabled, so apps still run with tokens that cannot create helpers.
 */
internal class AppSupervisor(
    private val hearth: Hearth,
    private val definition: AppDefinition,
    private val manager: AppManager,
    private val settings: AppSettings,
) {
    private val log = LoggerFactory.getLogger(AppSupervisor::class.java)
    private val name = definition.name
    private val toggleId = toggleEntityId(name, settings.environment)

    private enum class Desired { Run, Disabled, Offline }

    suspend fun supervise() {
        try {
            if (settings.manageToggles) ensureToggle()
            desired().distinctUntilChanged().collectLatest { desired ->
                when (desired) {
                    Desired.Run -> run()

                    Desired.Disabled -> {
                        log.info("App '{}' is disabled via {}", name, toggleId)
                        manager.update(name, AppState.Disabled)
                    }

                    Desired.Offline -> manager.update(name, AppState.Stopped)
                }
            }
        } finally {
            manager.update(name, AppState.Stopped, manager.failure(name))
        }
    }

    private fun desired(): Flow<Desired> {
        val toggle = if (settings.manageToggles) hearth.states.stateFlow(toggleId) else flowOf(null)
        val online = if (settings.restartOnReconnect) hearth.states.synced else flowOf(true)
        return combine(toggle, online) { _, isOnline ->
            // Read the toggle afresh: a resync updates it before reporting itself done.
            val disabled = settings.manageToggles && hearth.states.current(toggleId)?.state == "off"
            when {
                disabled -> Desired.Disabled
                !isOnline -> Desired.Offline
                else -> Desired.Run
            }
        }
    }

    /** One run of the app, from start to cancellation, which also stops it. */
    private suspend fun run(): Nothing {
        val parent = currentCoroutineContext()
        val job = SupervisorJob(parent.job)
        val handler = CoroutineExceptionHandler { _, e -> log.error("Uncaught exception in app '{}'", name, e) }
        val scope = CoroutineScope(parent + job + CoroutineName("app:$name") + handler)
        val app = HearthApp(name, hearth, scope)
        suspend fun shutDown() = withContext(NonCancellable) {
            job.cancelAndJoin()
            app.runStopHooks(settings.stopTimeout)
        }
        try {
            manager.update(name, AppState.Starting)
            try {
                scope.async { definition.block(app) }.await()
                manager.update(name, AppState.Running)
                log.info("App '{}' started", name)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive() // cancellation of the app is not a failure
                log.error("App '{}' failed during startup", name, e)
                shutDown()
                manager.update(name, AppState.Failed, e)
            }
            awaitCancellation()
        } finally {
            shutDown()
        }
    }

    private suspend fun ensureToggle() {
        if (hearth.states.current(toggleId) != null) return
        try {
            hearth.connection.command(
                "input_boolean/create",
                buildJsonObject {
                    put("name", toggleId.removePrefix("input_boolean."))
                },
            )
            // New helpers start "off"; default a freshly created app to enabled.
            hearth.callService("input_boolean", "turn_on", target = Target.entities(toggleId))
            withTimeoutOrNull(5.seconds) {
                hearth.states.stateFlow(toggleId).first { it?.state == "on" }
            }
            log.info("Created toggle {} for app '{}'", toggleId, name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn(
                "Could not create toggle {} for app '{}' ({}); app will run unconditionally",
                toggleId,
                name,
                e.message,
            )
        }
    }
}
