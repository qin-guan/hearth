# Hearth

**Home Assistant automations as plain Kotlin coroutines.**

Hearth is a Kotlin automation framework for Home Assistant and an alternative to
[NetDaemon](https://netdaemon.xyz) on the JVM. Apps are small suspending blocks, state
changes are `Flow`s, schedules and subscriptions are cancelled with the app that made them,
and the whole thing can be unit tested in virtual time without a Home Assistant.

```kotlin
import io.github.qin_guan.hearth.flow.subscribe
import io.github.qin_guan.hearth.flow.turnedOn
import io.github.qin_guan.hearth.flow.whenStateIsFor
import io.github.qin_guan.hearth.fromEnvironment
import io.github.qin_guan.hearth.hearth
import io.github.qin_guan.hearth.protocol.isOff
import kotlin.time.Duration.Companion.minutes

fun main() = hearth {
    fromEnvironment() // HA_URL and HA_TOKEN

    app("motion-lights") {
        val motion = binarySensor("binary_sensor.hallway_motion")
        val lamp = light("light.hallway")

        motion.stateChanges()
            .turnedOn()
            .subscribe { lamp.turnOn(brightness = 200) }

        motion.stateChanges()
            .whenStateIsFor(5.minutes) { it.isOff }
            .subscribe { lamp.turnOff() }
    }

    app("bins") {
        schedule.cron("0 19 * * thu") { notify("Put the bins out") }
    }
}.run()
```

## Contents

- [Installation](#installation)
- [Apps](#apps)
- [Entities and state](#entities-and-state)
- [Flow operators and subscribe](#flow-operators-and-subscribe)
- [Service calls](#service-calls)
- [Events](#events)
- [Native triggers](#native-triggers)
- [Scheduling](#scheduling)
- [Registries](#registries)
- [Home Assistant client commands](#home-assistant-client-commands)
- [MQTT entities](#mqtt-entities)
- [Text to speech](#text-to-speech)
- [Testing](#testing)
- [Configuration](#configuration)
- [Deployment](#deployment)
- [Typed code generation](#typed-code-generation)
- [NetDaemon feature parity](#netdaemon-feature-parity)
- [Building from source](#building-from-source)
- [Publishing and releasing](#publishing-and-releasing)
- [License](#license)

## Installation

| Artifact | Purpose |
|---|---|
| `io.github.qin-guan:hearth-core` | The framework |
| `io.github.qin-guan:hearth-test` | Fake Home Assistant and virtual-time test harness |

**Requirements:** JDK 21 or newer, and **Kotlin 2.4 or newer**: `subscribe` uses context
parameters. The artifacts are compiled with Kotlin 2.5.0.

Hearth logs through SLF4J, so add a binding such as `slf4j-simple` to see its output.
`@Serializable` classes (typed configuration, attributes, events) need the Kotlin
serialization plugin.

Until 0.1.0 is on Maven Central, run `./kotlin publish mavenLocal` in a checkout and add
the local Maven repository to your build.

### Gradle (Kotlin DSL)

```kts
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
}

dependencies {
    implementation("io.github.qin-guan:hearth-core:0.1.0")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.20")
    testImplementation("io.github.qin-guan:hearth-test:0.1.0")
    testImplementation(kotlin("test"))
}
```

### Maven

```xml
<dependencies>
    <dependency>
        <groupId>io.github.qin-guan</groupId>
        <artifactId>hearth-core</artifactId>
        <version>0.1.0</version>
    </dependency>
    <dependency>
        <groupId>org.slf4j</groupId>
        <artifactId>slf4j-simple</artifactId>
        <version>2.0.20</version>
        <scope>runtime</scope>
    </dependency>
    <dependency>
        <groupId>io.github.qin-guan</groupId>
        <artifactId>hearth-test</artifactId>
        <version>0.1.0</version>
        <scope>test</scope>
    </dependency>
</dependencies>
```

### Kotlin Toolchain

```yaml
# module.yaml
product: jvm/app

dependencies:
  - io.github.qin-guan:hearth-core:0.1.0
  - org.slf4j:slf4j-simple:2.0.20: runtime-only

test-dependencies:
  - io.github.qin-guan:hearth-test:0.1.0

settings:
  jvm:
    release: 21
  kotlin:
    serialization: enabled
```

The same artifacts serve all three; see
[interoperability with Maven/Gradle](https://kotlin-toolchain.org/latest/user-guide/publishing/libraries/#interoperability-with-mavengradle).

## Apps

Create a long-lived access token on your Home Assistant profile page, register apps inside
`hearth { }`, and call `run()`. It blocks until the thread is interrupted or `stop()` is
called, and throws `HaAuthenticationException` if the token is rejected.

An app is a `CoroutineScope`. When it stops, everything launched into it, including
schedules and Home Assistant subscriptions, is cancelled. An app that fails to start does
not affect the others.

### Lambdas, classes and typed configuration

```kotlin
import io.github.qin_guan.hearth.app.Automation
import io.github.qin_guan.hearth.app.ConfigSource
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.app.automation
import io.github.qin_guan.hearth.app.install
import io.github.qin_guan.hearth.fromEnvironment
import io.github.qin_guan.hearth.hearth
import kotlinx.serialization.Serializable

@Serializable
data class BedtimeConfig(val lights: List<String>, val schedule: String = "0 23 * * *")

class Bedtime(private val config: BedtimeConfig) : Automation {
    override suspend fun HearthApp.start() {
        schedule.cron(config.schedule) {
            config.lights.forEach { light(it).turnOff(transition = 10.0) }
        }
        onStop { println("Bedtime stopped") }
    }
}

// An app as a value, so that it can live in its own file.
val doorbell = automation("doorbell") {
    binarySensor("binary_sensor.doorbell").stateChanges()
    // ...
}

fun main() = hearth {
    fromEnvironment()

    apps(doorbell)

    // Reads apps/bedtime.yaml (or .yml, .json) each time the app starts.
    app("bedtime", ConfigSource.file<BedtimeConfig>()) { config -> install(Bedtime(config)) }
}.run()
```

- Unknown keys in a config file are errors; a bad file fails only that app. There are also
  `ConfigSource.env<C>("VARIABLE")` and `ConfigSource.value(config)`. Relative paths
  resolve against `configDirectory`.
- `onStop { }` hooks run while the connection is still up, limited by `stopTimeout`.
  `run()` installs a shutdown hook, so they also run on SIGTERM.

### Toggles, focus, environments and states

```kotlin
import io.github.qin_guan.hearth.app.AppState
import io.github.qin_guan.hearth.fromEnvironment
import io.github.qin_guan.hearth.hearth

val house = hearth {
    fromEnvironment()
    environment = "dev"             // toggles become input_boolean.dev_hearth_<app>
    focus("motion-lights")          // run only these apps; HEARTH_FOCUS adds to this
    restartAppsOnReconnect = true   // NetDaemon's behaviour; off by default
    cleanupOrphanToggles = true     // delete toggles of apps that no longer exist

    app("motion-lights") { /* ... */ }
}

val failed = house.appStates.value.filterValues { it == AppState.Failed }.keys
```

Each app gets an `input_boolean.hearth_<name>` helper that switches it on and off (creating
it needs an admin token; without one the app just runs). Set `manageAppToggles = false` to
opt out. `appStates` is a `StateFlow` of `Disabled`, `Starting`, `Running`, `Failed` or
`Stopped`, and `appFailure(name)` returns what a failed start threw.

## Entities and state

`entity`, `light`, `switch`, `binarySensor`, `sensor` and `climate` create handles.
`state` is a snapshot from a live in-memory cache, and `stateFlow` follows it.

```kotlin
// Typed attributes, built in for lights and climate, or your own class.
val brightness: Int? = light("light.desk").attributes?.brightness

@Serializable
data class FanAttributes(val percentage: Int? = null)
val speed = entity("fan.bedroom").attributesAs<FanAttributes>()?.percentage

// Numbers
val watts: Double? = sensor("sensor.power").value
sensor("sensor.power").stateChanges()
    .numericValues()
    .subscribe { if (it > 3_000) notify("Using $it W") }

// Several entities, one subscription, one service call per domain
val lamps = listOf(light("light.desk"), light("light.shelf"))
lamps.stateChanges().subscribe { change -> println("${change.entityId}: ${change.new?.state}") }
lamps.callService("turn_off")

// Start from the current state instead of waiting for the next change
binarySensor("binary_sensor.window").stateChangesWithCurrent()
    .subscribe { if (it.new.isOn) println("The window is open") }
```

Each state carries `lastChanged`, `lastUpdated` and `context` (who or what caused it), and
has `isOn`, `isOff`, `isAvailable` and `numericState`. After a reconnect the cache is
reloaded, and whatever changed or was removed in the meantime is emitted as a normal change.

Most helpers are extension functions, so import them from `io.github.qin_guan.hearth.flow`,
`io.github.qin_guan.hearth.entity`, `io.github.qin_guan.hearth.protocol` and friends; your IDE will suggest the import.
Import `io.github.qin_guan.hearth.flow.subscribe` by name: behind wildcard imports it is ambiguous with
a deprecated function of the same name in `kotlinx.coroutines.flow`.

## Flow operators and `subscribe`

`stateChanges()` includes attribute-only updates; `stateValueChanges()` does not. On top of
the usual operators (`filter`, `debounce`, `sample`, `combine`, ...), Hearth adds
`turnedOn()`, `turnedOff()`, `toState()`, `fromState()`, `numericValues()` and
`whenStateIsFor()`.

```kotlin
val door = binarySensor("binary_sensor.front_door")

door.stateChanges()
    .toState("on")
    .subscribe { notify("Front door opened") } // one at a time, in order

door.stateChanges()
    .whenStateIsFor(10.minutes) { it.isOn }
    .subscribeConcurrent(maxConcurrency = 4) { notify("Front door left open") }
```

Prefer `subscribe` over `onEach { }.launchIn(this)`: an exception in the handler is logged
and the next element is still handled, instead of ending the collection.

`whenStateIsFor` times each entity separately and ignores updates that do not change the
predicate. An entity that already matches when the app starts does not start a timer;
use `stateChangesWithCurrent()` if it should.

Every collector has its own bounded buffer (about a thousand items). A collector that
falls further behind loses items, with a warning, rather than stalling the others.

## Service calls

```kotlin
callService(
    "light", "turn_on",
    data = buildJsonObject { put("brightness_pct", 40) },
    target = Target.areas("kitchen") + Target.floors("upstairs"),
)
```

Targets can name entities, areas, devices, labels and floors. For services that return
data, use `callServiceForResponse`, or decode the answer directly:

```kotlin
@Serializable
data class Forecast(val datetime: String, val temperature: Double? = null)

@Serializable
data class Forecasts(val forecast: List<Forecast>)

val weather = callServiceForResponseAs<Map<String, Forecasts>>(
    "weather", "get_forecasts",
    data = buildJsonObject { put("type", "daily") },
    target = Target.entities("weather.home"),
)
val tomorrow = weather["weather.home"]?.forecast?.getOrNull(1)
```

## Events

Events are cold flows: the subscription exists only while collected.

```kotlin
@Serializable
data class ZhaEvent(val command: String, @SerialName("device_ieee") val device: String)

events("zha_event")
    .dataAs<ZhaEvent>() // events that do not fit are logged and skipped
    .subscribe { if (it.command == "toggle") light("light.desk").toggle() }

events("timer.finished", "timer.cancelled").subscribe { println(it.type) }

fireEvent("hearth_started", buildJsonObject { put("app", name) })
```

This is also how to call an automation from Home Assistant: fire an event from a script
(or use a webhook trigger) and subscribe to it.

## Native triggers

`onTrigger` lets Home Assistant evaluate any trigger, including templates and `for:`
durations, and streams only the firings. It needs an admin token.

```kotlin
onTrigger(Triggers.state("binary_sensor.garage_door", to = "on", heldFor = 10.minutes))
    .subscribe { notify("The garage door has been open for 10 minutes") }

onTrigger(
    Triggers.anyOf(
        Triggers.sun(Triggers.SunEvent.Sunset, offset = (-30).minutes),
        Triggers.webhook("movie_night"),
    ),
).subscribe { firing -> println(firing.platform) }
```

There are also builders for `numeric_state`, `template`, `time`, `time_pattern`, `event`,
`mqtt`, `homeassistant` and `zone`; any other trigger can be passed as a `JsonObject`.

## Scheduling

Times of day are in **Home Assistant's time zone**, read at startup; set `timeZone` on the
builder to override it. Schedules belong to the app and return a cancellable `Job`.

```kotlin
schedule.cron("30 7 * * mon-fri") { light("light.bedroom").turnOn(brightness = 80) }
schedule.daily("22:30") { notify("Time for bed") }
schedule.atSunset(offset = (-30).minutes) { light("light.porch").turnOn() }
schedule.every(15.minutes) { println("tick") }
val off = schedule.runIn(1.hours) { switch("switch.heater").turnOff() }
schedule.runAt(LocalDateTime.of(2027, 1, 1, 0, 0)) { notify("Happy new year") }
```

- `cron` takes 5 fields (6 with seconds) and `@daily`-style aliases, and handles daylight
  saving changes; `L`, `W` and `#` are not supported.
- Sun schedules (`atSunrise`, `atSunset`, `atDawn`, `atDusk`, `atSolarNoon`,
  `atSolarMidnight`) follow the `sun.sun` entity.
- `every` keeps a fixed rate; `interval` waits between the end of one run and the next.

## Registries

Areas, floors, labels, devices and entity registrations are loaded before apps start and
kept up to date.

```kotlin
val area = light("light.desk").area?.name

entitiesInArea("kitchen")
    .filter { it.domain == "light" }
    .callService("turn_off")

registry.floor("upstairs")?.let { floor ->
    callService("light", "turn_off", target = floor.target)
}

val tagged = entitiesWithLabel("christmas")
val unassigned = registry.snapshot.value.entities.keys.filter { registry.areaOf(it) == null }
```

## Home Assistant client commands

```kotlin
val zone = config().timeZone
val lightServices = services()["light"]?.keys
val count = renderTemplate("{{ states.light | selectattr('state', 'eq', 'on') | list | count }}")
templateFlow("{{ is_state('sun.sun', 'below_horizon') }}").subscribe { println("Dark: $it") }

val yesterday = Clock.System.now() - 24.hours
val history = history(listOf("sensor.power"), start = yesterday)
val logbook = logbook(start = yesterday, entityIds = listOf("lock.front_door"))

// Helper management needs an admin token.
val target = createInputNumber("Target temperature", min = 16.0, max = 25.0, step = 0.5)
println("${target.defaultEntityId}, of ${helpers(HelperType.InputNumber).size}")
deleteHelper(target)

// The REST API, for anything not wrapped.
val snapshot: ByteArray = rest.getBytes("/api/camera_proxy/camera.porch")
```

The same functions exist on `Hearth`. For WebSocket commands Hearth does not wrap, use
`hearth.connection.command(type, payload)`.

## MQTT entities

Create real, registered entities through MQTT discovery. No MQTT client is needed, but
Home Assistant's MQTT integration must be set up, and receiving commands needs an admin
token.

```kotlin
val mqtt = MqttEntityManager(hearth)
val garden = MqttDevice(identifiers = listOf("garden"), name = "Garden")

mqtt.create("switch.pump", MqttEntityOptions(name = "Pump", device = garden))
mqtt.commands("switch.pump").subscribe { command ->
    // command is "ON" or "OFF"; act on it, then report the new state.
    mqtt.setState("switch.pump", command)
}
```

There are also `setAttributes`, `setAvailability` and `remove`. There is no MQTT last will,
so entities stay available if your process dies.

## Text to speech

`TtsQueue` speaks announcements one at a time, so that they do not cut each other off.

```kotlin
val tts = TtsQueue(hearth, this)
val piper = TtsEngine.Speak("tts.piper") // or TtsEngine.Say("google_translate_say")

tts.speak("media_player.kitchen", "The washing is done", piper)
tts.speak("media_player.kitchen", "Dinner is ready", piper).join() // wait for playback
```

## Testing

`hearth-test` runs your apps against an in-memory Home Assistant in virtual time.

```kotlin
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.flow.subscribe
import io.github.qin_guan.hearth.flow.turnedOn
import io.github.qin_guan.hearth.flow.whenStateIsFor
import io.github.qin_guan.hearth.protocol.isOff
import io.github.qin_guan.hearth.test.runHearthTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

fun HearthApp.motionLights() {
    val motion = binarySensor("binary_sensor.motion")
    motion.stateChanges().turnedOn().subscribe { light("light.hallway").turnOn() }
    motion.stateChanges()
        .whenStateIsFor(5.minutes) { it.isOff }
        .subscribe { light("light.hallway").turnOff() }
}

class MotionLightsTest {
    @Test
    fun `the light follows motion`() = runHearthTest(
        configure = { app("motion") { motionLights() } },
        given = { setState("binary_sensor.motion", "off") },
    ) {
        ha.setState("binary_sensor.motion", "on")
        runCurrent()
        assertServiceCalled("light", "turn_on", "light.hallway")

        ha.setState("binary_sensor.motion", "off")
        advanceTimeBy(5.minutes)
        assertServiceCalled("light", "turn_off", "light.hallway")
    }
}
```

- Service calls are recorded (`ha.serviceCalls`) but only `input_boolean` states change,
  unless you set `ha.simulateServices = true` or add `ha.onService(domain, service) { }`.
- Native triggers are not evaluated; fire them with `ha.fireTrigger(...)`.
- With repeating schedules use `advanceTimeBy`; `advanceUntilIdle` would never return.

## Configuration

| Builder property | Default | |
|---|---|---|
| `url`, `token` | `http://homeassistant.local:8123` | Base URL and long-lived access token |
| `websocketPath` | `/api/websocket` | For proxies that move the WebSocket API |
| `insecureTls` | `false` | Accept an untrusted certificate chain (host name is still checked) |
| `timeZone` | Home Assistant's | Zone for schedules |
| `configDirectory` | working directory | Base of relative app config paths |

`fromEnvironment()` fills the connection settings from, in order of preference:

1. `SUPERVISOR_TOKEN` (set inside add-ons; connects through the Supervisor proxy).
2. `HEARTH_URL` or `HA_URL`, `HEARTH_TOKEN` or `HA_TOKEN`, `HEARTH_WEBSOCKET_PATH`,
   `HEARTH_INSECURE_TLS`.
3. NetDaemon's `HomeAssistant__Host`, `__Port`, `__Ssl`, `__Token`, `__WebsocketPath` and
   `__InsecureBypassCertificateErrors`.

Hearth reconnects with exponential backoff, sends keep-alive pings and replays its
subscriptions. A rejected token is fatal, to avoid getting your host IP-banned. Prefer
adding your CA to the JVM trust store over `insecureTls`, which allows interception.

## Deployment

A Hearth app is an ordinary JVM program. With the Kotlin Toolchain,
`./kotlin package -m <module> --format=executable-jar` produces a self-contained jar.

**Docker** (not yet build-tested):

```bash
docker build -f docker/Dockerfile --build-arg APP_MODULE=example -t my-automations .
docker run -d --restart unless-stopped -e HA_URL=http://homeassistant:8123 -e HA_TOKEN my-automations
```

To package your own app, add its `jvm/app` module to `project.yaml` and pass its directory
as `APP_MODULE`.

**Home Assistant add-on** (a scaffold, not yet build-tested):

```bash
./kotlin package -m example --format=executable-jar
cp build/tasks/_example_executableJarJvm/example-jvm-executable.jar docker/addon/app.jar
```

Copy `docker/addon/` to `/addons/hearth` on the Home Assistant host and install "Hearth
automations" from the add-on store. It connects with the Supervisor token.

## Typed code generation

`hearth-codegen` reads your instance's states and services and generates Kotlin for them
(`Attributes.kt`, `Entities.kt`, `Services.kt`). Run `./kotlin run -m hearth-codegen -- --help` for all options.

```bash
./kotlin run -m hearth-codegen -- \
  --url http://homeassistant.local:8123 --token env:HA_TOKEN \
  --metadata hearth-entity-metadata.json \
  --package com.example.home --output example/src
```

```kotlin
app("evening") {
    val entities = Entities(hearth)
    val services = Services(hearth)

    // Typed attributes
    val brightness: Long? = entities.light.livingRoom.attributes?.brightness

    // Entity services, and one call for several entities (import com.example.home.turnOn)
    entities.light.hallway.turnOn(brightness = brightness ?: 200)
    listOf(entities.light.livingRoom, entities.light.desk).turnOn(colorTempKelvin = 2700)

    // Every service, including domains without entities
    services.notify.mobileAppPhone(message = "Lights are on")
    services.light.turnOff(Target.areas("kitchen"))

    // Services that return data
    val forecast: JsonElement = entities.weather.home.getForecasts(type = "daily")
}
```

- Required service fields are required parameters, and date and time fields take `java.time` types.
  `select` fields are `String`s, with their options listed in the KDoc.
- Services that may return data also get a `...WithResponse` variant.
- Sensors with a unit, `state_class` or numeric device class become `NumericSensorEntity`s.
  `entities.light.all` lists every entity of a domain.
- An attribute is only known if some entity reported it. Keep the `--metadata` file in version control
  so attributes that are absent right now, such as the brightness of a light that is off, are not lost.
- For reproducible builds, `--dump <dir>` saves the fetched JSON, and `--states-file` and
  `--services-file` generate from it. Dumps can hold private data such as locations.

[`example/codegen/`](example/codegen/) has a sample snapshot and the command that generated the example's sources.

## NetDaemon feature parity

✅ available, 🟡 partial, ❌ not available.

| NetDaemon | Hearth | Notes |
|---|---|---|
| WebSocket connection, reconnect | ✅ | Backoff, keep-alive, resubscription, state resync |
| State changes, `...WithCurrent` | ✅ | `stateChanges()` includes attribute changes (NetDaemon's `StateAllChanges`) |
| Multi-entity `StateChanges`, `CallService` | ✅ | On any `Iterable<Entity>` |
| `WhenStateIsFor` | ✅ | Timed per entity |
| `SubscribeSafe`, `SubscribeAsync`, concurrent | ✅ | `subscribe`, `subscribeConcurrent` |
| Events, `Filter<T>`, `SendEvent` | ✅ | `events`, `dataAs<T>()`, `fireEvent` |
| Service calls with `ServiceTarget` | ✅ | Entities, areas, devices, labels, floors |
| `CallServiceWithResponseAsync` | ✅ | `callServiceForResponse` |
| Typed attributes, `NumericEntity` | ✅ | `attributesAs<T>()`, `TypedEntity`; no three-parameter entity generics |
| State timestamps and `Context` | ✅ | |
| Registry and navigation | ✅ | Live snapshot; no entity registry editing |
| `ITriggerManager` | ✅ | `onTrigger` with `Triggers` builders |
| `RunIn`, `RunAt`, `RunEvery`, cron | ✅ | Cron has no `L`, `W` or `#` |
| Sunrise, sunset, dawn, dusk | ✅ | Plus solar noon and midnight |
| Injectable time source | ✅ | `clock` |
| App classes, async init and dispose | ✅ | `Automation`, `onStop` |
| Typed YAML config (`IAppConfig<T>`) | ✅ | `ConfigSource` |
| `[Focus]`, app enable toggles, environments | ✅ | |
| Restart apps on reconnect | ✅ | Opt-in with `restartAppsOnReconnect` |
| App error isolation and state | ✅ | `appStates`, `appFailure` |
| `IHomeAssistantConnection` raw commands | ✅ | `connection.command`, `connection.subscribe` |
| REST API, `get_config`, `get_services` | ✅ | `rest`, `config()`, `services()` |
| Helper management | ✅ | `input_boolean`, `number`, `text`, `select`, `button` |
| Templates, history, logbook | ✅ | |
| Connection events | 🟡 | `connection.connected`, without a disconnect reason |
| Settings from environment, Supervisor, TLS | ✅ | Reads NetDaemon's `HomeAssistant__*` too |
| MQTT entity manager | ✅ | No last-will availability |
| TTS queue | ✅ | |
| Logging | ✅ | SLF4J |
| Testing support | ✅ | Published `hearth-test` module |
| Docker image, add-on | 🟡 | Scaffolds, not build-tested; no published image |
| Codegen: entity classes with typed attributes | ✅ | `TypedEntity<XAttributes>`, `entities.<domain>.all` |
| Codegen: attribute metadata merging | ✅ | `--metadata` file |
| Codegen: numeric sensor classes | ✅ | `NumericSensorEntity` |
| Codegen: `Services` for all domains, targets, rich selectors | ✅ | `select` fields are `String` |
| Codegen: entity and multi-entity extension methods | ✅ | |
| Codegen: service return values | ✅ | Returns `JsonElement` |
| Codegen: shared attribute interfaces | ❌ | |
| HA integration service callbacks | ❌ | Use a custom event or webhook trigger |
| Dependency injection container | ❌ | By design: constructor arguments and lambdas suffice; bring Koin if you like |
| Rx types (`IObservable`, `IScheduler`) | ❌ | By design: `Flow` and structured concurrency cover them |
| Runtime source compilation, hot reload | ❌ | By design: build, then restart |
| App discovery by scanning (`[NetDaemonApp]`) | ❌ | By design: explicit registration is clearer and native-image friendly |
| Serilog-style logging extension | ❌ | By design: configure your SLF4J binding |
| `SetEntityState`, `netdaemon.entity_create` | ❌ | By design: obsolete in NetDaemon; use MQTT entities |
| Service responses through `execute_script` | ❌ | By design: needs admin; `return_response` is used instead |
| YAML-to-entity configuration binder | ❌ | By design: put entity ids in config as strings |

## Building from source

The project is built with the [Kotlin Toolchain](https://kotlin-toolchain.org/latest/).
The checked-in `./kotlin` wrapper (`kotlin.bat` on Windows) downloads the toolchain and a
JDK on first use.

```bash
./kotlin build                      # compile all modules
./kotlin test                       # run the tests
./kotlin publish mavenLocal         # install the libraries into ~/.m2, unsigned
HA_TOKEN=... ./kotlin run -m example
```

| Module | Purpose |
|---|---|
| `hearth-core` | The framework (published) |
| `hearth-test` | Test harness (published) |
| `hearth-codegen` | Code generator CLI |
| `example` | A runnable sample |

## Publishing and releasing

Shared publication settings, including the version, live in
[`templates/publishing.module-template.yaml`](templates/publishing.module-template.yaml).

Maven Central releases run from GitHub Actions
([`publish.yml`](.github/workflows/publish.yml)) when a GitHub release is published, or on
manual dispatch. Bump the version before releasing. The publishing mode is `manual`, so
after the workflow succeeds, release the deployment in the
[Central Portal](https://central.sonatype.com/publishing/deployments).

One-time setup: verify the `io.github.qin-guan` namespace in the Central Portal and add
these repository secrets:

| Secret | Value |
|---|---|
| `KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME` | Username of a Central Portal user token |
| `KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD` | Password of that token |
| `KOTLIN_TOOLCHAIN_SIGNING_KEY` | ASCII-armored PGP private key (`gpg --export-secret-keys --armor <KEY_ID>`), with the public key uploaded to a keyserver |
| `KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE` | Passphrase of the key, if any |

## License

[MIT](LICENSE). Hearth is at 0.1.0; expect API changes before 1.0.
