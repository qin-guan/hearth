package io.github.qin_guan.hearth.tts

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.json.putIfNotNull
import io.github.qin_guan.hearth.protocol.EntityState
import io.github.qin_guan.hearth.protocol.Target
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Speaks announcements one at a time, so that they do not cut each other off.
 *
 * After calling the service, the queue waits for the media player to start `playing`, and
 * then until it stops playing or its `media_duration` has passed, whichever is first.
 *
 * @param scope Runs the queue, typically an app. Cancelling it discards what is queued.
 * @param capacity How many announcements may wait behind the current one.
 * @param startTimeout How long to wait for the player to start before moving on.
 * @param playbackTimeout Upper bound on the duration of one announcement.
 */
public class TtsQueue(
    private val hearth: Hearth,
    scope: CoroutineScope,
    capacity: Int = 200,
    private val startTimeout: Duration = 10.seconds,
    private val playbackTimeout: Duration = 2.minutes,
) {
    private val log = LoggerFactory.getLogger(TtsQueue::class.java)

    private class Announcement(
        val mediaPlayer: String,
        val message: String,
        val engine: TtsEngine,
        val language: String?,
        val cache: Boolean,
        val options: JsonObject?,
    ) {
        val done: CompletableJob = Job()
    }

    private val queue = Channel<Announcement>(capacity, onUndeliveredElement = { it.done.cancel() })

    init {
        scope.launch {
            for (announcement in queue) play(announcement)
        }.invokeOnCompletion { queue.cancel() }
    }

    /**
     * Queues [message] for [mediaPlayer] and returns at once.
     *
     * @return A job that completes when the announcement has been played. It is cancelled
     *   if the queue is full or closed, or the service call fails. Cancel it to drop an
     *   announcement that has not started yet.
     */
    public fun speak(
        mediaPlayer: String,
        message: String,
        engine: TtsEngine,
        language: String? = null,
        cache: Boolean = true,
        options: JsonObject? = null,
    ): Job {
        val announcement = Announcement(mediaPlayer, message, engine, language, cache, options)
        if (queue.trySend(announcement).isFailure) {
            log.warn("Discarding an announcement for {}: the queue is full or closed", mediaPlayer)
            announcement.done.cancel()
        }
        return announcement.done
    }

    private suspend fun play(announcement: Announcement) {
        if (announcement.done.isCancelled) return
        try {
            val player = hearth.states.stateFlow(announcement.mediaPlayer)
            val before = player.value
            call(announcement)
            awaitPlayback(player, before)
            announcement.done.complete()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log.error("Could not speak on {}", announcement.mediaPlayer, e)
        } finally {
            // Does nothing after success.
            announcement.done.cancel()
        }
    }

    private suspend fun call(announcement: Announcement) {
        val data = buildJsonObject {
            put("message", announcement.message)
            put("cache", announcement.cache)
            putIfNotNull("language", announcement.language)
            announcement.options?.let { put("options", it) }
        }
        when (val engine = announcement.engine) {
            is TtsEngine.Speak -> hearth.callService(
                domain = "tts",
                service = "speak",
                data = JsonObject(data + ("media_player_entity_id" to JsonPrimitive(announcement.mediaPlayer))),
                target = Target.entities(engine.ttsEntityId),
            )

            is TtsEngine.Say -> hearth.callService(
                domain = "tts",
                service = engine.service,
                data = data,
                target = Target.entities(announcement.mediaPlayer),
            )
        }
    }

    private suspend fun awaitPlayback(player: StateFlow<EntityState?>, before: EntityState?) {
        val playing = withTimeoutOrNull(startTimeout) {
            player.first { it != before && it?.state == PLAYING }
        }
        if (playing == null) {
            log.debug("Player did not report playing within {}", startTimeout)
            return
        }
        val length = (playing.attributes["media_duration"] as? JsonPrimitive)?.doubleOrNull
            ?.let { it.seconds + PADDING }
        withTimeoutOrNull(minOf(length ?: playbackTimeout, playbackTimeout)) {
            player.first { it?.state != PLAYING }
        }
    }

    private companion object {
        const val PLAYING = "playing"
        val PADDING = 500.milliseconds
    }
}
