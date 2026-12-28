package io.github.qin_guan.hearth.codegen

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec

/** The generated files, and the metadata to keep for the next run. */
internal class Generated(val files: List<FileSpec>, val metadata: Metadata)

/**
 * Turns an instance snapshot into Kotlin source in [packageName]:
 *
 *  - `Attributes.kt`: typed attribute classes inferred from the states
 *  - `Entities.kt`: entity classes with their services, and `Entities(hearth).light.kitchen`
 *  - `Services.kt`: `Services(hearth).light.turnOn(target, ...)` for every service
 *
 * The output depends only on the arguments, so it can be checked in and diffed.
 */
internal fun generate(
    snapshot: InstanceSnapshot,
    packageName: String,
    previous: Metadata = Metadata(),
): Generated {
    val metadata = Metadata.infer(snapshot.entities, previous)
    val groups = snapshot.entities
        .groupBy { it.domain to (it.entityId in metadata.numericEntities) }
        .entries
        .sortedWith(compareBy({ it.key.first }, { it.key.second }))
        .map { (key, entities) ->
            val (domain, numeric) = key
            val prefix = (if (numeric && domain == "sensor") "Numeric" else "") + domain.toPascalCase()
            EntityGroup(
                domain = domain,
                numeric = numeric,
                entityClass = ClassName(packageName, "${prefix}Entity"),
                attributesClass = ClassName(packageName, "${prefix}Attributes"),
                attributes = metadata.group(domain, numeric).attributes,
                entities = entities.distinctBy { it.entityId }.sortedBy { it.entityId },
            )
        }
    val functions = snapshot.services.toSortedMap().mapValues { (domain, services) ->
        val names = Names()
        services.toSortedMap().flatMap { (name, definition) ->
            serviceFunctions(parseService(domain, name, definition), names)
        }
    }.filterValues { it.isNotEmpty() }
    val files = listOf(
        generateAttributes(packageName, groups),
        generateEntities(packageName, groups, functions),
        generateServices(packageName, functions),
    )
    return Generated(files, metadata)
}
