package io.github.qin_guan.hearth.app

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.readText

/** What a [ConfigSource] may consult while loading. */
public class ConfigContext(
    /** The app whose configuration is being loaded. */
    public val appName: String,
    /** The builder's `configDirectory`, against which relative paths resolve. */
    public val directory: Path,
    /** Looks up an environment variable. */
    public val getenv: (String) -> String? = System::getenv,
)

/** Thrown when an app's configuration is missing or invalid; the app fails to start. */
public class ConfigException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Where an app's typed configuration comes from. Files and variables are decoded with
 * kotlinx.serialization, so [C] must be `@Serializable`. Unknown keys are errors, which
 * catches typos.
 */
public fun interface ConfigSource<out C : Any> {

    /**
     * Loads the configuration.
     *
     * @throws ConfigException if it cannot be read or decoded.
     */
    public fun load(context: ConfigContext): C

    public companion object {
        /**
         * A YAML or JSON file (chosen by the `.json` extension). Without a [path], the
         * first of `apps/<app name>.yaml`, `.yml` and `.json` that exists.
         */
        public inline fun <reified C : Any> file(path: String? = null): ConfigSource<C> =
            file(serializer<C>(), path)

        /** Like the reified [file], with an explicit [deserializer]. */
        public fun <C : Any> file(deserializer: DeserializationStrategy<C>, path: String? = null): ConfigSource<C> =
            ConfigSource { context ->
                val file = if (path != null) context.directory.resolve(path) else defaultFile(context)
                val text = try {
                    file.readText()
                } catch (e: IOException) {
                    throw ConfigException(
                        "Cannot read config of app '${context.appName}' from ${file.toAbsolutePath()}: $e", e,
                    )
                }
                decode(deserializer, text, file.extension.equals("json", ignoreCase = true), context, "$file")
            }

        /** YAML or JSON held in the environment variable [variable]. */
        public inline fun <reified C : Any> env(variable: String): ConfigSource<C> =
            env(serializer<C>(), variable)

        /** Like the reified [env], with an explicit [deserializer]. */
        public fun <C : Any> env(deserializer: DeserializationStrategy<C>, variable: String): ConfigSource<C> =
            ConfigSource { context ->
                val text = context.getenv(variable) ?: throw ConfigException(
                    "Cannot load config of app '${context.appName}': environment variable $variable is not set",
                )
                decode(deserializer, text, json = false, context, "environment variable $variable")
            }

        /** A configuration already at hand, e.g. in tests. */
        public fun <C : Any> value(value: C): ConfigSource<C> = ConfigSource { value }

        private fun defaultFile(context: ConfigContext): Path {
            val candidates = listOf("yaml", "yml", "json")
                .map { context.directory.resolve("apps/${context.appName}.$it") }
            return candidates.firstOrNull { it.exists() } ?: throw ConfigException(
                "No config file for app '${context.appName}'; looked for " +
                    candidates.joinToString { "${it.toAbsolutePath()}" },
            )
        }

        private fun <C : Any> decode(
            deserializer: DeserializationStrategy<C>,
            text: String,
            json: Boolean,
            context: ConfigContext,
            origin: String,
        ): C = try {
            val tree = if (json) Json.parseToJsonElement(text) else parseYaml(text)
            Json.decodeFromJsonElement(deserializer, tree)
        } catch (e: RuntimeException) {
            // Parser errors, SerializationException, and failed `require`s in C's init block.
            throw ConfigException("Invalid config of app '${context.appName}' in $origin: ${e.message}", e)
        }
    }
}
