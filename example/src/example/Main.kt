package example

import com.example.home.SwitchEntities
import dev.hearth.app.Automation
import dev.hearth.app.ConfigSource
import dev.hearth.app.HearthApp
import dev.hearth.app.install
import dev.hearth.flow.turnedOn
import dev.hearth.flow.whenStateIsFor
import dev.hearth.hearth
import dev.hearth.protocol.isOff
import dev.hearth.protocol.isOn
import dev.hearth.trigger.Triggers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable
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
            val motion = binarySensor("binary_sensor.hallway_motion")
            val lamp = light("light.hallway")

            motion.stateChanges()
                .turnedOn()
                .onEach { lamp.turnOn(brightness = 200, transition = 1.0) }
                .launchIn(this)

            // Off only after 5 continuous minutes without motion;
            // motion within that window cancels the pending turn-off.
            motion.stateChanges()
                .whenStateIsFor(5.minutes) { it.isOff }
                .onEach { lamp.turnOff(transition = 3.0) }
                .launchIn(this)
        }

        // Schedules: sunset lighting and a nightly reminder.
        app("evening") {
            schedule.atSunset(offset = (-30).minutes) {
                light("light.living_room").turnOn(colorTempKelvin = 2700)
            }
            schedule.daily("22:30") {
                notify("Doors check: it's 22:30.")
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
