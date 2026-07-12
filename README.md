# Hearth

A Kotlin automation framework for Home Assistant — a NetDaemon alternative for the JVM.

Write automations as small coroutine-based apps with a Flow-first reactive API, run them anywhere a JVM runs (a Docker container on your NAS, a systemd unit, k8s), and optionally generate strongly-typed accessors for *your* instance's entities and services.

```kotlin
fun main() = hearth {
    url = "http://homeassistant.local:8123"
    token = System.getenv("HA_TOKEN")

    app("motion-lights") {
        val motion = binarySensor("binary_sensor.hallway_motion")
        val lamp = light("light.hallway")

        motion.stateChanges()
            .turnedOn()
            .onEach { lamp.turnOn(brightness = 200) }
            .launchIn(this)

        motion.stateChanges()
            .whenStateIsFor(5.minutes) { it?.state == "off" }
            .onEach { lamp.turnOff() }
            .launchIn(this)
    }
}.run()
```

## Modules

| Module | Purpose |
|---|---|
| `hearth-core` | WebSocket connection, state store, entities, Flow DSL, scheduler, trigger passthrough, app model |
| `hearth-codegen` | CLI that generates typed entity/service accessors from your instance (the HassModel equivalent) |
| `example` | A runnable sample with three apps |

## Feature parity with NetDaemon

| NetDaemon | Hearth |
|---|---|
| Resilient WS connection, auto-reconnect | ✅ exponential backoff + automatic resubscription + state resync |
| `StateChanges()` Rx streams | ✅ `Flow<StateChange>` with `turnedOn()`, `toState()`, … |
| `WhenStateIsFor()` | ✅ `whenStateIsFor(duration) { … }` (via `flatMapLatest`) |
| Service calls with rich targets | ✅ entities / areas / devices / labels |
| Scheduler (daily, interval, sun) | ✅ `schedule.daily / interval / atSunrise / atSunset` |
| HassModel codegen (typed entities + services) | ✅ `hearth-codegen` (REST snapshot → KotlinPoet) |
| App model with lifecycle | ✅ apps are supervised `CoroutineScope`s |
| HA add-on packaging | 🚧 roadmap — run as a plain container for now |
| Persistent app state | 🚧 roadmap |

Bonus over NetDaemon: `subscribe_trigger` passthrough (`Triggers.state / numericState / template / time / zone`) lets Home Assistant evaluate any native trigger — including Jinja templates and `for:` durations — server-side, and just stream firings to your app.

## Quick start

1. Create a long-lived access token in your HA profile.
2. Add the dependency (once published; for now, `./gradlew :hearth-core:publishToMavenLocal`):

```kotlin
dependencies {
    implementation("dev.hearth:hearth-core:0.1.0-SNAPSHOT")
}
```

3. Write apps inside a `hearth { }` block and call `.run()`.

### Generating typed accessors for your house

```bash
./gradlew :hearth-codegen:run --args="\
  --url http://homeassistant.local:8123 \
  --token env:HA_TOKEN \
  --package com.example.home \
  --output src/main/kotlin"
```

This emits an `Entities` class mirroring your instance:

```kotlin
val entities = Entities(hearth)
entities.light.kitchenSpots.turnOn(brightness = 180)   // typed from *your* service registry
entities.binarySensor.hallwayMotion.stateChanges()      // autocompletes your entity ids
```

Service parameter types are derived from each service's selector schema
(`number` → `Long`/`Double`, `boolean` → `Boolean`, everything else → `String`),
with all parameters optional/nullable — matching how HA treats service data.

Commit the generated file, or wire the CLI into a Gradle task and regenerate
whenever you add devices. Offline mode (`--states/--services` JSON dumps) is
supported for CI.

## Running it

Any way you'd run a JVM app. Minimal Dockerfile:

```dockerfile
FROM eclipse-temurin:21-jre
COPY build/libs/my-automations-all.jar /app.jar
ENV HA_URL=http://homeassistant:8123
ENTRYPOINT ["java", "-jar", "/app.jar"]
```

## Architecture notes

- **Connection** (`HaConnection`): one reader coroutine dispatches messages by
  `id`. Commands are request/response via `CompletableDeferred`; subscriptions
  are stable handles that survive reconnects — on reconnect the original
  subscribe command is replayed with a fresh id and mapped back to the same
  `SharedFlow`, so collectors never notice.
- **StateStore**: full `get_states` snapshot on every (re)connect, then
  incremental `state_changed` updates. Per-entity `StateFlow`s are cheap and
  lazily created.
- **Apps**: each app gets its own supervised scope; one app crashing doesn't
  take down its siblings. `HearthApp` implements `CoroutineScope`, so
  `launchIn(this)` "just works".
- **Scheduler**: solar times come from the `sun.sun` entity, so they follow
  the location configured in HA — no astronomy math client-side.

## Roadmap

- Gradle plugin wrapping codegen (regenerate on build, like HassModel's `nd-codegen`)
- Persistent app state (pluggable key-value store)
- Typed attribute classes per domain in codegen
- HA add-on packaging + GraalVM native-image profile
- Entity registry / areas / labels API surface
- Test harness with a fake HA server

## Status

Prototype (0.1.0-SNAPSHOT). The protocol layer follows the documented
Home Assistant WebSocket API; expect API churn before 1.0.

MIT licensed.
