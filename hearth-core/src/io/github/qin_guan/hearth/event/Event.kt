package io.github.qin_guan.hearth.event

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.json.EmptyJsonObject
import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.json.LenientJson
import io.github.qin_guan.hearth.protocol.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory
import kotlin.time.Instant

/** An event from the Home Assistant event bus. */
@Serializable
public data class Event(
    @SerialName("event_type") val type: String,
    val data: JsonObject = EmptyJsonObject,
    /** `LOCAL` or `REMOTE`. */
    val origin: String = "LOCAL",
    @SerialName("time_fired") val timeFired: Instant? = null,
    val context: Context? = null,
)

private val log = LoggerFactory.getLogger(Event::class.java)

/**
 * The [Event.data] of each event, decoded into [T]. Unknown keys are ignored. An event
 * whose data does not fit [T] is logged and skipped; the flow keeps going.
 *
 * ```kotlin
 * @Serializable
 * data class ZhaEvent(val command: String, @SerialName("device_ieee") val device: String)
 *
 * events("zha_event").dataAs<ZhaEvent>()
 * ```
 */
public inline fun <reified T> Flow<Event>.dataAs(): Flow<T> = dataAs(serializer<T>())

/** Like [dataAs], with an explicit [deserializer]. */
public fun <T> Flow<Event>.dataAs(deserializer: DeserializationStrategy<T>): Flow<T> = transform { event ->
    val decoded = try {
        LenientJson.decodeFromJsonElement(deserializer, event.data)
    } catch (e: IllegalArgumentException) { // includes SerializationException
        log.warn("Skipping '{}' event with unexpected data: {}", event.type, e.message)
        return@transform
    }
    emit(decoded)
}

/**
 * Events of several types, with one subscription per type. Ordering is preserved within
 * a type, but not guaranteed across types.
 */
public fun Hearth.events(first: String, second: String, vararg more: String): Flow<Event> =
    listOf(first, second, *more).distinct().map { events(it) }.merge()

/** @see Hearth.events */
public fun HearthApp.events(first: String, second: String, vararg more: String): Flow<Event> =
    hearth.events(first, second, *more)

/** Decodes `subscribe_events` payloads, skipping unreadable ones. */
internal fun Flow<JsonObject>.decodeEvents(): Flow<Event> = mapNotNull { payload ->
    try {
        HaJson.decodeFromJsonElement(Event.serializer(), payload)
    } catch (e: IllegalArgumentException) {
        log.warn("Ignoring unreadable event: {}", e.message)
        null
    }
}
