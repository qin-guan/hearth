package dev.hearth.app

internal class AppDefinition(
    val name: String,
    val block: suspend HearthApp.() -> Unit,
)

internal fun toggleEntityId(appName: String): String {
    val slug = appName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
    return "input_boolean.hearth_$slug"
}
