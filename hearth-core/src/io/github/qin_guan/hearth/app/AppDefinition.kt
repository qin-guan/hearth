package io.github.qin_guan.hearth.app

/**
 * A named automation that has not been started yet. Declare one with [automation] to keep
 * apps in their own files, and register it with `apps(...)` in `hearth { }`.
 */
public class AppDefinition internal constructor(
    /** Identifies the app in logs and determines its enable toggle. */
    public val name: String,
    internal val block: suspend HearthApp.() -> Unit,
) {
    init {
        require(name.isNotBlank()) { "App name must not be blank" }
    }
}

internal fun toggleEntityId(appName: String, environment: String? = null): String {
    val prefix = environment?.let { "${slug(it)}_" }.orEmpty()
    return "input_boolean.${prefix}hearth_${slug(appName)}"
}

private fun slug(text: String): String = text.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
