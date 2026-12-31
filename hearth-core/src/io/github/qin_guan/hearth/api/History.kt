package io.github.qin_guan.hearth.api

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.entity.Entity
import io.github.qin_guan.hearth.json.EmptyJsonObject
import io.github.qin_guan.hearth.json.obj
import io.github.qin_guan.hearth.json.string
import io.github.qin_guan.hearth.protocol.EntityState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.floor
import kotlin.time.Instant

/** A line of the logbook. Which fields are present depends on what was logged. */
public data class LogbookEntry(
    val time: Instant,
    val entityId: String?,
    val state: String?,
    val name: String?,
    val message: String?,
    val domain: String?,
    /** The complete entry, including the `context_*` fields. */
    val raw: JsonObject,
)

/**
 * Recorded states of [entityIds] between [start] and [end] (default: now), oldest first.
 * Entities without recorded states are absent from the result.
 *
 * @param includeStartTimeState also return the state each entity had at [start].
 * @param significantChangesOnly skip most attribute-only changes.
 * @param includeAttributes pass false to make large queries much cheaper.
 */
public suspend fun Hearth.history(
    entityIds: Collection<String>,
    start: Instant,
    end: Instant? = null,
    includeStartTimeState: Boolean = true,
    significantChangesOnly: Boolean = true,
    includeAttributes: Boolean = true,
): Map<String, List<EntityState>> {
    if (entityIds.isEmpty()) return emptyMap()
    val command = "history/history_during_period"
    val result = connection.command(
        command,
        buildJsonObject {
            put("start_time", start.toString())
            if (end != null) put("end_time", end.toString())
            put("entity_ids", JsonArray(entityIds.map(::JsonPrimitive)))
            put("include_start_time_state", includeStartTimeState)
            put("significant_changes_only", significantChangesOnly)
            put("no_attributes", !includeAttributes)
        },
    ) as? JsonObject ?: throw unexpectedResult(command)

    return result.mapValues { (entityId, states) ->
        (states as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.toState(entityId) }
    }
}

/** Recorded states of this entity. @see Hearth.history */
public suspend fun Entity.history(start: Instant, end: Instant? = null): List<EntityState> = hearth.history(listOf(entityId), start, end)[entityId].orEmpty()

/** @see Hearth.history */
public suspend fun HearthApp.history(
    entityIds: Collection<String>,
    start: Instant,
    end: Instant? = null,
    includeStartTimeState: Boolean = true,
    significantChangesOnly: Boolean = true,
    includeAttributes: Boolean = true,
): Map<String, List<EntityState>> = hearth.history(entityIds, start, end, includeStartTimeState, significantChangesOnly, includeAttributes)

/** Logbook entries between [start] and [end] (default: now), optionally only for [entityIds]. */
public suspend fun Hearth.logbook(
    start: Instant,
    end: Instant? = null,
    entityIds: Collection<String> = emptyList(),
): List<LogbookEntry> {
    val command = "logbook/get_events"
    val result = connection.command(
        command,
        buildJsonObject {
            put("start_time", start.toString())
            if (end != null) put("end_time", end.toString())
            if (entityIds.isNotEmpty()) put("entity_ids", JsonArray(entityIds.map(::JsonPrimitive)))
        },
    ) as? JsonArray ?: throw unexpectedResult(command)

    return result.mapNotNull { element ->
        val entry = element as? JsonObject ?: return@mapNotNull null
        LogbookEntry(
            time = entry.epochSeconds("when") ?: return@mapNotNull null,
            entityId = entry.string("entity_id"),
            state = entry.string("state"),
            name = entry.string("name"),
            message = entry.string("message"),
            domain = entry.string("domain"),
            raw = entry,
        )
    }
}

/** @see Hearth.logbook */
public suspend fun HearthApp.logbook(
    start: Instant,
    end: Instant? = null,
    entityIds: Collection<String> = emptyList(),
): List<LogbookEntry> = hearth.logbook(start, end, entityIds)

/** Expands the compressed state format: `s`tate, `a`ttributes, `lu`/`lc` as epoch seconds. */
private fun JsonObject.toState(entityId: String): EntityState? {
    val updated = epochSeconds("lu")
    return EntityState(
        entityId = entityId,
        state = string("s") ?: return null,
        attributes = obj("a") ?: EmptyJsonObject,
        lastChanged = epochSeconds("lc") ?: updated, // omitted when equal to lu
        lastUpdated = updated,
    )
}

private fun JsonObject.epochSeconds(key: String): Instant? {
    val seconds = (get(key) as? JsonPrimitive)?.doubleOrNull ?: return null
    val whole = floor(seconds)
    // Doubles only resolve current epoch times to about a microsecond.
    return Instant.fromEpochSeconds(whole.toLong(), ((seconds - whole) * 1e6).toLong() * 1000)
}
