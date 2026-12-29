package io.github.qin_guan.hearth.entity

import io.github.qin_guan.hearth.json.EmptyJsonObject
import io.github.qin_guan.hearth.protocol.StateChange
import io.github.qin_guan.hearth.protocol.Target
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonObject

/**
 * State changes of all these entities through a single subscription, in arrival order.
 * The entities must belong to the same Hearth.
 */
public fun Iterable<Entity>.stateChanges(): Flow<StateChange> {
    val hearth = firstOrNull()?.hearth ?: return emptyFlow()
    return hearth.states.changes(ids())
}

/**
 * [stateChanges], preceded by a synthetic change with a null `old` for each entity that
 * currently has a state.
 */
public fun Iterable<Entity>.stateChangesWithCurrent(): Flow<StateChange> {
    val hearth = firstOrNull()?.hearth ?: return emptyFlow()
    return hearth.states.changesWithCurrent(ids())
}

/**
 * Calls [service] on all these entities, with one call per domain targeting all of that
 * domain's entities. Does nothing if there are none. The calls run one after another,
 * and a failure skips the remaining ones.
 */
public suspend fun Iterable<Entity>.callService(service: String, data: JsonObject = EmptyJsonObject) {
    for ((domain, entities) in groupBy { it.domain }) {
        val target = Target(entityIds = entities.map { it.entityId }.distinct())
        entities.first().hearth.callService(domain, service, data, target)
    }
}

private fun Iterable<Entity>.ids(): Set<String> {
    require(distinctBy { it.hearth }.size <= 1) { "Entities must belong to the same Hearth" }
    return mapTo(LinkedHashSet()) { it.entityId }
}
