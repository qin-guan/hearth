package io.github.qin_guan.hearth.codegen

import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import kotlin.system.exitProcess

private val USAGE = """
    hearth-codegen: generate typed entities and services for your Home Assistant instance

    Usage (live instance):
      hearth-codegen --url http://homeassistant.local:8123 --token env:HA_TOKEN \
                     --package com.example.home --output src

    Usage (offline, from saved JSON):
      hearth-codegen --states-file states.json --services-file services.json \
                     --package com.example.home --output src

    Options:
      --url <url>             base URL of Home Assistant
      --token <token>         long-lived access token, or env:NAME to read a variable
      --states-file <file>    saved response of GET /api/states
      --services-file <file>  saved response of GET /api/services
      --dump <dir>            also save the two responses as states.json and services.json
                              (states can hold private data such as locations)
      --metadata <file>       remember attribute types between runs, e.g.
                              hearth-entity-metadata.json
      --package <name>        package of the generated code (default: hearth.generated)
      --output <dir>          source root to write into (default: build/generated/hearth)
      -h, --help              show this help
""".trimIndent()

private val OPTIONS =
    setOf("url", "token", "states-file", "services-file", "dump", "metadata", "package", "output")

/** A mistake in how the tool was invoked. */
internal class UsageException(message: String) : Exception(message)

fun main(args: Array<String>) {
    if (args.any { it == "--help" || it == "-h" }) {
        println(USAGE)
        return
    }
    try {
        run(parseOptions(args.toList()))
    } catch (e: UsageException) {
        fail("${e.message}\nRun with --help for usage.", status = 2)
    } catch (e: SnapshotException) {
        fail(e.message.orEmpty())
    } catch (e: IOException) {
        fail("I/O error: ${e.message}")
    }
}

private fun fail(message: String, status: Int = 1): Nothing {
    System.err.println("hearth-codegen: $message")
    exitProcess(status)
}

internal fun parseOptions(args: List<String>): Map<String, String> = args.chunked(2).associate { pair ->
    val name = pair.first().removePrefix("--")
    if (!pair.first().startsWith("--") || name !in OPTIONS) throw UsageException("unknown argument '${pair.first()}'")
    name to (pair.getOrNull(1) ?: throw UsageException("--$name needs a value"))
}

internal fun run(options: Map<String, String>) {
    val packageName = options["package"] ?: "hearth.generated"
    val outputDir = File(options["output"] ?: "build/generated/hearth")
    val raw = loadSnapshot(options)
    options["dump"]?.let { raw.writeTo(File(it)) }
    val snapshot = parseSnapshot(raw)

    val metadataFile = options["metadata"]?.let(::File)
    val generated = generate(snapshot, packageName, metadataFile?.let(Metadata::read) ?: Metadata())
    generated.files.forEach { it.writeTo(outputDir) }
    metadataFile?.let(generated.metadata::write)

    println(
        "Generated ${snapshot.entities.size} entities and ${snapshot.services.values.sumOf { it.size }} services " +
            "into ${outputDir.resolve(packageName.replace('.', '/'))}",
    )
}

private fun loadSnapshot(options: Map<String, String>): RawSnapshot {
    val url = options["url"]
    if (url != null) {
        val token = resolveToken(options["token"] ?: throw UsageException("--token is required with --url"))
        return runBlocking { fetchSnapshot(url, token) }
    }
    val states = options["states-file"]
    val services = options["services-file"]
    if (states == null || services == null) {
        throw UsageException("pass either --url, or both --states-file and --services-file")
    }
    return readSnapshot(File(states), File(services))
}

private fun resolveToken(raw: String): String {
    if (!raw.startsWith("env:")) return raw
    val variable = raw.removePrefix("env:")
    return System.getenv(variable) ?: throw UsageException("environment variable $variable is not set")
}
