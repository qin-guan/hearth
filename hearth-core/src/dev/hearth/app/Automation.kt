package dev.hearth.app

/**
 * An automation written as a class.
 *
 * ```kotlin
 * class MotionLights(private val lamp: String) : Automation {
 *     override suspend fun HearthApp.start() {
 *         binarySensor("binary_sensor.motion").stateChanges()
 *             .turnedOn()
 *             .onEach { light(lamp).turnOn() }
 *             .launchIn(this)
 *     }
 * }
 * ```
 *
 * [start] is called each time the app is started, on the same instance, so keep per-run
 * state in local variables and release resources with [HearthApp.onStop].
 */
public fun interface Automation {
    /** Sets the automation up. Launch long-running work into the receiver and return. */
    public suspend fun HearthApp.start()
}

/** Runs [automation] as part of this app, e.g. to pass it typed configuration. */
public suspend fun HearthApp.install(automation: Automation): Unit = with(automation) { start() }

/** An app as a value, for `val motionLights = automation("motion-lights") { ... }`. */
public fun automation(name: String, block: suspend HearthApp.() -> Unit): AppDefinition =
    AppDefinition(name, block)

/** A class-based app as a value. */
public fun automation(name: String, automation: Automation): AppDefinition =
    AppDefinition(name) { install(automation) }

/** An app with typed configuration as a value; the configuration is read on every start. */
public fun <C : Any> automation(
    name: String,
    config: ConfigSource<C>,
    block: suspend HearthApp.(C) -> Unit,
): AppDefinition = AppDefinition(name) {
    val settings = hearth.appSettings
    block(config.load(ConfigContext(name, settings.configDirectory, settings.getenv)))
}
