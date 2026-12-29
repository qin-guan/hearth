package example

import com.example.home.Entities
import com.example.home.Services
import com.example.home.SwitchEntities
import com.example.home.turnOn
import io.github.qin_guan.hearth.app.Automation
import io.github.qin_guan.hearth.app.ConfigSource
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.app.install
import io.github.qin_guan.hearth.flow.turnedOn
import io.github.qin_guan.hearth.flow.whenStateIsFor
import io.github.qin_guan.hearth.hearth
import io.github.qin_guan.hearth.protocol.isOff
import io.github.qin_guan.hearth.protocol.isOn
import io.github.qin_guan.hearth.trigger.Triggers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Read from `example/apps/bedtime.yaml`. */
@Serializable
data class BedtimeConfig(
    val lights: List<String>,
    val schedule: String = "0 23 * * *",
)

/** A class-based app: turns lights off on a cron schedule. */
class Bedtime(private val config: BedtimeConfig) : Automation {
    override suspend fun HearthApp.start() {
        schedule.cron(config.schedule) {
            config.lights.forEach { light(it).turnOff(transition = 10.0) }
        }
        onStop { println("Bedtime stopped") }
    }
}

fun main() {
    hearth {
        url = System.getenv("HA_URL") ?: "http://homeassistant.local:8123"
        token = System.getenv("HA_TOKEN") ?: error("Set HA_TOKEN")
        // `./kotlin run` keeps the caller's working directory, normally the project root.
        configDirectory = Path.of(System.getenv("HEARTH_CONFIG_DIR") ?: "example")

        app("bedtime", ConfigSource.file<BedtimeConfig>()) { install(Bedtime(it)) }

        // Generated accessors: don't let the water heater run for more than two hours.
        app("water heater") {
            val heater = SwitchEntities(hearth).waterHeaterSwitch

            heater.stateChanges()
                .whenStateIsFor(2.hours) { it.isOn }
                .onEach { heater.turnOff() }
                .launchIn(this)
        }

        // Classic motion lighting, done client-side with Flows.
        app("motion-lights") {
            val entities = Entities(hearth)
            val motion = entities.binarySensor.hallwayMotion
            val lamp = entities.light.hallway

            motion.stateChanges()
                .turnedOn()
                .onEach {
                    // Typed attributes: stay as bright as the living room, if it is on.
                    val brightness = entities.light.livingRoom.attributes?.brightness ?: 200
                    lamp.turnOn(brightness = brightness, transition = 1)
                }
                .launchIn(this)

            // Off only after 5 continuous minutes without motion;
            // motion within that window cancels the pending turn-off.
            motion.stateChanges()
                .whenStateIsFor(5.minutes) { it.isOff }
                .onEach { lamp.turnOff(transition = 3) }
                .launchIn(this)
        }

        // Schedules: sunset lighting, a morning forecast and a nightly reminder.
        app("evening") {
            val entities = Entities(hearth)
            val services = Services(hearth)

            schedule.atSunset(offset = (-30).minutes) {
                // One service call targeting both lights.
                listOf(entities.light.livingRoom, entities.light.desk).turnOn(colorTempKelvin = 2700)
            }
            schedule.daily("07:00") {
                // A service that returns data, keyed by entity id.
                val home = entities.weather.home
                val response = home.getForecasts(type = "daily")
                val today = response.jsonObject[home.entityId]?.jsonObject?.get("forecast")?.jsonArray?.firstOrNull()
                val condition = today?.jsonObject?.get("condition")?.jsonPrimitive?.content ?: "unknown"
                services.notify.mobileAppPhone(message = "Today: $condition", title = "Weather")
            }
            schedule.daily("22:30") {
                val on = entities.light.all.count { it.isOn }
                services.notify.mobileAppPhone(message = "Doors check: it's 22:30, $on lights are on.")
            }
        }

        // Native triggers, evaluated by Home Assistant, including 'for:' durations.
        app("garage-watch") {
            onTrigger(Triggers.state("binary_sensor.garage_door", to = "on", heldFor = 10.minutes))
                .onEach { notify("Garage door has been open for 10 minutes") }
                .launchIn(this)
        }
    }.run()
}
