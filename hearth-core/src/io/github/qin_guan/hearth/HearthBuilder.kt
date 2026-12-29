package io.github.qin_guan.hearth

import io.github.qin_guan.hearth.app.AppDefinition
import io.github.qin_guan.hearth.app.AppSettings
import io.github.qin_guan.hearth.app.Automation
import io.github.qin_guan.hearth.app.ConfigSource
import io.github.qin_guan.hearth.app.automation
import io.github.qin_guan.hearth.app.toggleEntityId
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.transport.HaTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.nio.file.Path
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Configures a [Hearth] instance; see [hearth]. */
@HearthDsl
public class HearthBuilder internal constructor() {
    /** Base URL of Home Assistant. */
    public var url: String = "http://homeassistant.local:8123"

    /** Long-lived access token. Required unless a custom [transport] is set. */
    public var token: String = ""

    /** @see HearthConfig.websocketPath */
    public var websocketPath: String = "/api/websocket"

    /** @see HearthConfig.insecureTls */
    public var insecureTls: Boolean = false

    /** Time source used by schedules. */
    public var clock: Clock = Clock.System

    /**
     * Zone in which schedule times of day are interpreted. Leave null to use the zone
     * configured in Home Assistant.
     *
     * @see Hearth.timeZone
     */
    public var timeZone: ZoneId? = null

    /** Replaces the WebSocket connection, e.g. with an in-memory fake Home Assistant. */
    @HearthInternalApi
    public var transport: HaTransport? = null

    /** Dispatcher that runs apps and internal coroutines. */
    @HearthInternalApi
    public var dispatcher: CoroutineDispatcher = Dispatchers.Default

    /**
     * Whether each app gets an `input_boolean` helper that switches it on and off.
     * When false, no helpers are created or watched and apps always run.
     */
    public var manageAppToggles: Boolean = true

    /**
     * Name of this deployment, e.g. `dev`. Prefixes app toggles
     * (`input_boolean.dev_hearth_<app>`) so that it does not share them with production.
     */
    public var environment: String? = null

    /**
     * Whether to delete, on start, this environment's toggle helpers (ids starting with
     * `hearth_`) that no registered app uses. Skipped while focus is set. Leave off if
     * several Hearth processes share an [environment].
     */
    public var cleanupOrphanToggles: Boolean = false

    /** Whether to stop all apps when the connection drops and start them anew once it is back. */
    public var restartAppsOnReconnect: Boolean = false

    /** How long each [HearthApp.onStop] hook may take. */
    public var stopTimeout: Duration = 5.seconds

    /** Where relative app config paths resolve from. Defaults to the working directory. */
    public var configDirectory: Path = Path.of("")

    /** Looks up environment variables; replaceable for tests. */
    @HearthInternalApi
    public var getenv: (String) -> String? = System::getenv

    private val apps = mutableListOf<AppDefinition>()
    private val focused = mutableSetOf<String>()

    /**
     * Registers an automation app. [name] identifies the app in logs and determines
     * its enable toggle (see [Hearth.appToggleEntityId]), so it must be unique.
     */
    public fun app(name: String, block: suspend HearthApp.() -> Unit) {
        register(automation(name, block))
    }

    /** Registers a class-based app. */
    public fun app(name: String, automation: Automation) {
        register(automation(name, automation))
    }

    /**
     * Registers an app with typed configuration, loaded each time it starts:
     * `app("lights", ConfigSource.file<LightsConfig>()) { config -> }`.
     * Invalid configuration fails only this app.
     */
    public fun <C : Any> app(name: String, config: ConfigSource<C>, block: suspend HearthApp.(C) -> Unit) {
        register(automation(name, config, block))
    }

    /** Registers apps declared with [automation]. */
    public fun apps(vararg definitions: AppDefinition) {
        definitions.forEach(::register)
    }

    /**
     * Runs only the named apps, for development. The `HEARTH_FOCUS` environment variable
     * (comma-separated names) adds to this.
     */
    public fun focus(vararg names: String) {
        focused += names
    }

    private fun register(definition: AppDefinition) {
        require(apps.none { it.name == definition.name }) {
            "An app named '${definition.name}' is already registered"
        }
        apps += definition
    }

    @OptIn(HearthInternalApi::class)
    internal fun build(): Hearth {
        require(transport != null || token.isNotBlank()) {
            "A Home Assistant long-lived access token is required"
        }
        require(environment?.any { it.isLetterOrDigit() } != false) {
            "environment must contain letters or digits"
        }
        if (manageAppToggles) {
            val clash = apps.groupBy { toggleEntityId(it.name) }.values.firstOrNull { it.size > 1 }
            require(clash == null) {
                "Apps ${clash?.map { "'${it.name}'" }} would share one toggle; rename one of them"
            }
        }
        val envFocus = getenv("HEARTH_FOCUS").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return Hearth(
            config = HearthConfig(url, token, websocketPath, insecureTls),
            apps = apps.toList(),
            appSettings = AppSettings(
                manageToggles = manageAppToggles,
                environment = environment,
                cleanupOrphanToggles = cleanupOrphanToggles,
                focus = focused + envFocus,
                restartOnReconnect = restartAppsOnReconnect,
                stopTimeout = stopTimeout,
                configDirectory = configDirectory,
                getenv = getenv,
            ),
            customTransport = transport,
            dispatcher = dispatcher,
            clock = clock,
            configuredTimeZone = timeZone,
        )
    }
}

/**
 * Creates a configured [Hearth] instance. Call [Hearth.run] to start it.
 *
 * ```kotlin
 * fun main() = hearth {
 *     fromEnvironment() // e.g. HA_URL and HA_TOKEN
 *
 *     app("motion-lights") {
 *         binarySensor("binary_sensor.hallway_motion").stateChanges()
 *             .turnedOn()
 *             .subscribe { light("light.hallway").turnOn(brightness = 200) }
 *     }
 * }.run()
 * ```
 */
public fun hearth(configure: HearthBuilder.() -> Unit): Hearth =
    HearthBuilder().apply(configure).build()
