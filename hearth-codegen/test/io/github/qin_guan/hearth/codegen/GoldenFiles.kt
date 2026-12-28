package io.github.qin_guan.hearth.codegen

import java.io.File

/** The project root, found from wherever the tests were started. */
internal val projectRoot: File by lazy {
    generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { it.resolve("project.yaml").isFile }
        ?: error("Run the tests from within the project")
}

internal fun snapshotOf(directory: String): InstanceSnapshot = parseSnapshot(
    readSnapshot(
        projectRoot.resolve("$directory/states.json"),
        projectRoot.resolve("$directory/services.json"),
    ),
)

/**
 * Asserts that the checked-in files in [directory] are what the generator produces now.
 * Run the tests with `HEARTH_UPDATE_GENERATED=1` to rewrite them.
 */
internal fun assertUpToDate(generated: Generated, directory: String) {
    val update = System.getenv("HEARTH_UPDATE_GENERATED") != null
    for (file in generated.files) {
        val expected = projectRoot.resolve("$directory/${file.name}.kt")
        val actual = file.toString()
        if (update) {
            expected.parentFile.mkdirs()
            expected.writeText(actual)
        }
        check(expected.isFile && expected.readText() == actual) {
            "$expected is out of date; regenerate it (HEARTH_UPDATE_GENERATED=1 ./kotlin test)"
        }
    }
}
