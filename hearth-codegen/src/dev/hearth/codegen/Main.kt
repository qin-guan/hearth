package dev.hearth.codegen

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
      hearth-codegen --states states.json --services services.json \
                     --package com.example.home --output src

    Options:
      --url <url>        base URL of Home Assistant
      --token <token>    long-lived access token, or env:NAME to read a variable
      --states <file>    saved response of GET /api/states
      --services <file>  saved response of GET /api/services
      --package <name>   package of the generated code (default: hearth.generated)
      --output <dir>     source root to write into (default: build/generated/hearth)
      -h, --help         show this help
""".trimIndent()

private val OPTIONS = setOf("url", "token", "states", "services", "package", "output")

/** A mistake in how the tool was invoked. */
private class UsageException(message: String) : Exception(message)

fun main(args: Array<String>) {
    if (args.any { it == "--help" || it == "-h" }) {
        println(USAGE)
        return
    }
    try {
        generate(parseOptions(args.toList()))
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

private fun parseOptions(args: List<String>): Map<String, String> = args.chunked(2).associate { pair ->
    val name = pair.first().removePrefix("--")
    if (!pair.first().startsWith("--") || name !in OPTIONS) throw UsageException("unknown argument '${pair.first()}'")
    name to (pair.getOrNull(1) ?: throw UsageException("--$name needs a value"))
}

private fun generate(options: Map<String, String>) {
    val packageName = options["package"] ?: "hearth.generated"
    val outputDir = File(options["output"] ?: "build/generated/hearth")
    val snapshot = loadSnapshot(options)

    Generator(snapshot, packageName).generate(outputDir)

    val domains = snapshot.entities.keys.map { it.substringBefore('.') }.toSet()
    println(
        "Generated ${snapshot.entities.size} entities across ${domains.size} domains " +
            "into ${outputDir.resolve(packageName.replace('.', '/'))}",
    )
}

private fun loadSnapshot(options: Map<String, String>): InstanceSnapshot {
    val url = options["url"]
    if (url != null) {
        val token = resolveToken(options["token"] ?: throw UsageException("--token is required with --url"))
        return runBlocking { fetchSnapshot(url, token) }
    }
    val states = options["states"]
    val services = options["services"]
    if (states == null || services == null) throw UsageException("pass either --url, or both --states and --services")
    return readSnapshot(File(states), File(services))
}

private fun resolveToken(raw: String): String {
    if (!raw.startsWith("env:")) return raw
    val variable = raw.removePrefix("env:")
    return System.getenv(variable) ?: throw UsageException("environment variable $variable is not set")
}
