package dev.hearth.codegen

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """
hearth-codegen — generate typed entities & services for your HA instance

Usage (live instance):
  hearth-codegen --url http://homeassistant.local:8123 --token <token> \
                 --package com.example.home --output src/main/kotlin

Usage (offline, from saved JSON):
  hearth-codegen --states states.json --services services.json \
                 --package com.example.home --output src/main/kotlin

The token is a long-lived access token from your HA profile page.
Pass --token env:HA_TOKEN to read it from an environment variable.
"""

fun main(args: Array<String>) {
    val opts = args.toList().chunked(2).associate {
        require(it.size == 2 && it[0].startsWith("--")) { USAGE }
        it[0].removePrefix("--") to it[1]
    }

    val packageName = opts["package"] ?: "hearth.generated"
    val outputDir = File(opts["output"] ?: "build/generated/hearth")

    val snapshot = when {
        "url" in opts -> {
            val rawToken = opts["token"] ?: error("--token is required with --url\n$USAGE")
            val token = if (rawToken.startsWith("env:")) {
                System.getenv(rawToken.removePrefix("env:"))
                    ?: error("Environment variable ${rawToken.removePrefix("env:")} is not set")
            } else rawToken
            runBlocking { fetchSnapshot(opts.getValue("url"), token) }
        }

        "states" in opts && "services" in opts ->
            readSnapshot(File(opts.getValue("states")), File(opts.getValue("services")))

        else -> {
            System.err.println(USAGE)
            exitProcess(2)
        }
    }

    Generator(snapshot, packageName).generate(outputDir)
    println(
        "Generated ${snapshot.entities.size} entities across " +
            "${snapshot.entities.keys.map { it.substringBefore('.') }.toSet().size} domains " +
            "into ${outputDir.resolve(packageName.replace('.', '/'))}",
    )
}
