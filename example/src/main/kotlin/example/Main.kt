package example

import com.example.home.SwitchEntities
import dev.hearth.entity.turnedOff
import dev.hearth.entity.turnedOn
import dev.hearth.entity.whenStateIsFor
import dev.hearth.hearth
import dev.hearth.trigger.Triggers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
fun main() {
    hearth {
        url = System.getenv("HA_URL") ?: "http://homeassistant.local:8123"
        token = System.getenv("HA_TOKEN") ?: error("Set HA_TOKEN")

        app("water heater") {
            var heater = SwitchEntities(hearth).waterHeaterSwitch.stateChanges().onEach { state -> {
            }}
        }

        // ------------------------------------------------------------------
        // App 1: classic motion lighting, done entirely client-side with Flows
        // ------------------------------------------------------------------
        app("motion-lights") {
            val motion = binarySensor("binary_sensor.hallway_motion")
            val lamp = light("light.hallway")

            motion.stateChanges()
                .turnedOn()
                .onEach { lamp.turnOn(brightness = 200, transition = 1.0) }
                .launchIn(this)

            // Off only after 5 continuous minutes without motion —
            // a fresh 'on' within the window cancels the pending turn-off.
            motion.stateChanges()
                .whenStateIsFor(5.minutes) { it?.state == "off" }
                .onEach { lamp.turnOff(transition = 3.0) }
                .launchIn(this)
        }

        // ------------------------------------------------------------------
        // App 2: schedules — sunset lighting and a nightly reminder
        // ------------------------------------------------------------------
        app("evening") {
            schedule.atSunset(offset = (-30).minutes) {
                light("light.living_room").turnOn(colorTempKelvin = 2700)
            }
            schedule.daily("22:30") {
                notify("Doors check: it's 22:30.")
            }
        }

        // ------------------------------------------------------------------
        // App 3: HA-native triggers — server-side evaluation via
        // subscribe_trigger, including templates and 'for:' durations
        // ------------------------------------------------------------------
        app("garage-watch") {
            onTrigger(
                Triggers.state(
                    "binary_sensor.garage_door",
                    to = "on",
                    heldFor = 10.minutes,
                ),
            )
                .onEach { notify("Garage door has been open for 10 minutes") }
                .launchIn(this)
        }
    }.run()
}
