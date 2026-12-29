package io.github.qin_guan.hearth.app

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.json.string
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/** The builder options that govern apps. */
internal class AppSettings(
    val manageToggles: Boolean,
    val environment: String?,
    val cleanupOrphanToggles: Boolean,
    /** Names of the only apps to run; empty runs all. */
    val focus: Set<String>,
    val restartOnReconnect: Boolean,
    val stopTimeout: Duration,
    val configDirectory: Path,
    val getenv: (String) -> String?,
)

/** Starts a supervisor per app and records what each is doing. */
internal class AppManager(
    private val apps: List<AppDefinition>,
    private val settings: AppSettings,
) {
    private val log = LoggerFactory.getLogger(AppManager::class.java)
    private val _states = MutableStateFlow(apps.associate { it.name to AppState.Stopped })
    private val failures = ConcurrentHashMap<String, Throwable>()

    val states: StateFlow<Map<String, AppState>> = _states.asStateFlow()

    fun failure(appName: String): Throwable? = failures[appName]

    fun update(appName: String, state: AppState, failure: Throwable? = null) {
        if (failure == null) failures -= appName else failures[appName] = failure
        _states.update { it + (appName to state) }
    }

    suspend fun start(hearth: Hearth, scope: CoroutineScope) {
        val focus = settings.focus
        val unknown = focus - apps.map { it.name }.toSet()
        if (unknown.isNotEmpty()) log.warn("Focused apps that are not registered: {}", unknown)
        if (settings.cleanupOrphanToggles && settings.manageToggles && focus.isEmpty()) removeOrphanToggles(hearth)

        val (selected, skipped) = apps.partition { focus.isEmpty() || it.name in focus }
        skipped.forEach { update(it.name, AppState.Disabled) }
        if (focus.isNotEmpty()) log.warn("Focus is set; only running {}", selected.map { it.name })
        log.info("Hearth connected; supervising {} app(s)", selected.size)
        selected.forEach { definition ->
            scope.launch { AppSupervisor(hearth, definition, this@AppManager, settings).supervise() }
        }
    }

    /** Deletes toggle helpers of this environment that belong to no registered app. */
    private suspend fun removeOrphanToggles(hearth: Hearth) {
        val prefix = toggleEntityId("", settings.environment).removePrefix("input_boolean.")
        val wanted = apps.map { toggleEntityId(it.name, settings.environment).removePrefix("input_boolean.") }.toSet()
        try {
            val helpers = hearth.connection.command("input_boolean/list") as? JsonArray ?: return
            val orphans = helpers
                .mapNotNull { (it as? JsonObject)?.string("id") }
                .filter { it.startsWith(prefix) && it !in wanted }
            for (id in orphans) {
                hearth.connection.command("input_boolean/delete", buildJsonObject { put("input_boolean_id", id) })
                log.info("Removed orphaned app toggle input_boolean.{}", id)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log.warn("Could not remove orphaned app toggles: {}", e.message)
        }
    }
}
