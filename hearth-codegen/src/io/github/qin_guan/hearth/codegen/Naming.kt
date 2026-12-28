package io.github.qin_guan.hearth.codegen

private val separators = Regex("[^\\p{L}\\p{Nd}]+")

/** Splits on anything that is not a letter or digit: `water_heater` -> `water`, `heater`. */
private fun String.words(): List<String> = split(separators).filter { it.isNotEmpty() }

/**
 * A camelCase Kotlin identifier; [fallback] if nothing usable is left. Keywords are kept,
 * since KotlinPoet escapes them.
 */
internal fun String.toCamelCase(fallback: String = "value"): String {
    val words = words()
    if (words.isEmpty()) return fallback
    val name = words.first().replaceFirstChar { it.lowercaseChar() } +
        words.drop(1).joinToString("") { word -> word.replaceFirstChar { it.uppercaseChar() } }
    return if (name.first().isDigit()) "_$name" else name
}

/** A PascalCase name for a class. */
internal fun String.toPascalCase(): String = toCamelCase().replaceFirstChar { it.uppercaseChar() }

/** Hands out identifiers that are unique within one scope, numbering collisions `name2`, `name3`... */
internal class Names(reserved: Iterable<String> = emptyList()) {
    private val taken = reserved.toHashSet()

    fun claim(preferred: String): String {
        if (taken.add(preferred)) return preferred
        return generateSequence(2) { it + 1 }.map { "$preferred$it" }.first { taken.add(it) }
    }
}

/** Text that is safe inside a KDoc block (Kotlin comments nest, so both delimiters matter). */
internal fun String.asKdoc(): String = replace("*/", "*&#47;").replace("/*", "/&#42;").trim()
