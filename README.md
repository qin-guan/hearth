# Hearth

A Kotlin automation framework for Home Assistant — a NetDaemon alternative for the JVM.

Write automations as small coroutine-based apps with a Flow-first reactive API, run them anywhere a JVM runs (a Docker container on your NAS, a systemd unit, k8s), and optionally generate strongly-typed accessors for *your* instance's entities and services.

```kotlin
import dev.hearth.flow.turnedOn
import dev.hearth.flow.whenStateIsFor
import dev.hearth.hearth
import dev.hearth.protocol.isOff
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlin.time.Duration.Companion.minutes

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
            .whenStateIsFor(5.minutes) { it.isOff }
            .onEach { lamp.turnOff() }
            .launchIn(this)
    }
}.run()
```

## Modules

| Module | Purpose |
|---|---|
| `hearth-core` | WebSocket connection, state store, entities, Flow operators, scheduler, trigger passthrough, app model |
| `hearth-codegen` | CLI that generates typed entity/service accessors from your instance (the HassModel equivalent) |
| `example` | A runnable sample with four apps |

## Feature parity with NetDaemon

✅ available, 🟡 partial, ❌ not yet.

| NetDaemon | Hearth | Notes |
|---|---|---|
| WebSocket connection, auto-reconnect | ✅ | backoff, keep-alive pings, resubscription, state resync; a rejected token is fatal |
| State change streams | ✅ | `Flow<StateChange>` with `turnedOn()`, `toState()`, ... |
| `WhenStateIsFor` | ✅ | `whenStateIsFor(duration) { ... }`, timed per entity |
| Events, sending events | 🟡 | `events(type)` yields raw JSON; `fireEvent` |
| Service calls with targets | 🟡 | entities, areas, devices, labels; no floors, no service responses |
| Entity state | 🟡 | raw JSON attributes; no typed attributes, context or multi-entity helpers |
| Entity/device/area registry | ❌ | |
| Scheduler | 🟡 | `daily`, `interval`, `atSunrise`, `atSunset`; no cron or one-off `runIn`/`runAt` |
| App model | 🟡 | each app is a supervised `CoroutineScope` with an `input_boolean` switch; no per-app config or discovery |
| HassModel code generator | 🟡 | typed entity ids and service parameters (number, boolean, text); no typed attributes or services class |
| MQTT entity manager, TTS queue | ❌ | |
| Testing support | ❌ | `HaTransport` can be replaced, but no test module is published |
| HA add-on / Docker image | ❌ | run it as a plain container |

In addition, `onTrigger` (with the `Triggers` builders) lets Home Assistant evaluate any
native trigger, including Jinja templates and `for:` durations, and stream the firings to
your app. It requires an admin token.

## Quick start

1. Create a long-lived access token in your HA profile.
2. Add the dependency (available once 0.1.0 is released; until then, run `./kotlin publish mavenLocal` and add the local Maven repository to your build).

Gradle (Kotlin DSL):

```kotlin
dependencies {
    implementation("io.github.qin-guan:hearth-core:0.1.0")
}
```

Maven:

```xml
<dependency>
    <groupId>io.github.qin-guan</groupId>
    <artifactId>hearth-core</artifactId>
    <version>0.1.0</version>
</dependency>
```

Kotlin Toolchain (`module.yaml`):

```yaml
dependencies:
  - io.github.qin-guan:hearth-core:0.1.0
```

The published artifacts work with any of these; see
[interoperability with Maven/Gradle](https://kotlin-toolchain.org/latest/user-guide/publishing/libraries/#interoperability-with-mavengradle).

3. Write apps inside a `hearth { }` block and call `.run()`.

`run()` blocks until the thread is interrupted, and throws `HaAuthenticationException`
if Home Assistant rejects the token.

### Apps

Inside `app("name") { }` you have:

- entities: `entity`, `light`, `switch`, `binarySensor`, `sensor`, `climate`
- actions: `callService`, `fireEvent`, `notify`
- streams: `events(type)`, `onTrigger(trigger)`, `states.changes`
- schedules: `schedule.daily / interval / atSunrise / atSunset`

The app is a `CoroutineScope`. Disabling its `input_boolean.hearth_<name>` helper cancels
everything it started, including schedules and Home Assistant subscriptions.

Streams are cold: `events` and `onTrigger` subscribe when collected and unsubscribe when
the collector stops. State changes and events are buffered per collector; one that falls
more than about a thousand items behind loses items (with a warning) instead of stalling
the others. `whenStateIsFor` reacts to changes it sees, so an entity already in the
matching state when the app starts does not start a timer.

Schedule times use the JVM's time zone unless you set `timeZone` on the builder.

### Generating typed accessors for your house

```bash
./kotlin run -m hearth-codegen -- \
  --url http://homeassistant.local:8123 \
  --token env:HA_TOKEN \
  --package com.example.home \
  --output example/src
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

Commit the generated file, or wire the CLI into your build scripts and regenerate
whenever you add devices. Offline mode (`--states/--services` JSON dumps) is
supported for CI.

## Running it

Any way you'd run a JVM app. `./kotlin package -m <your-module> --format=executable-jar`
produces a self-contained jar. Minimal Dockerfile, with that jar copied next to it:

```dockerfile
FROM eclipse-temurin:21-jre
COPY my-automations.jar /app.jar
ENV HA_URL=http://homeassistant:8123
ENTRYPOINT ["java", "-jar", "/app.jar"]
```

## Building

The project is built with the [Kotlin Toolchain](https://kotlin-toolchain.org/latest/).
The checked-in `./kotlin` wrapper (`kotlin.bat` on Windows) downloads the toolchain
and a JDK on first use, so nothing needs to be installed.

```bash
./kotlin build                 # compile all modules
./kotlin test                  # run tests
HA_TOKEN=... ./kotlin run -m example
```

## Publishing

Only `hearth-core` is published (`io.github.qin-guan:hearth-core`). Shared
publication settings, including the version, live in
[`templates/publishing.module-template.yaml`](templates/publishing.module-template.yaml).

```bash
./kotlin publish mavenLocal    # install into ~/.m2 (unsigned)
```

Maven Central releases run from GitHub Actions
([`publish.yml`](.github/workflows/publish.yml)) when a GitHub release is
published, or on manual dispatch. Bump the version before releasing. The
publishing mode is `manual`, so after the workflow succeeds, release the
deployment in the [Central Portal](https://central.sonatype.com/publishing/deployments).

One-time setup: verify the `io.github.qin-guan` namespace in the Central Portal
and add these repository secrets:

| Secret | Value |
|---|---|
| `KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_USERNAME` | Username of a Central Portal user token |
| `KOTLIN_TOOLCHAIN_MAVEN_CENTRAL_PASSWORD` | Password of that token |
| `KOTLIN_TOOLCHAIN_SIGNING_KEY` | ASCII-armored PGP private key (`gpg --export-secret-keys --armor <KEY_ID>`), with the public key uploaded to a keyserver |
| `KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE` | Passphrase of the key, if any |

## Architecture notes

- **Transport** (`HaTransport`): commands and cold subscription flows. The WebSocket
  implementation has one reader coroutine that never waits for consumers, correlates
  responses by message id, and replays subscriptions after reconnecting.
- **StateStore**: `get_states` snapshot on every (re)connect plus `state_changed` events.
  After a reconnect, differences (including removed entities) are published as changes.
- **Apps**: each runs under its own supervisor job; an uncaught exception is logged with
  the app name and leaves other coroutines and apps running.
- **Scheduler**: sun times come from the `sun.sun` entity, so they follow the location
  configured in Home Assistant.

## Roadmap

- Service responses, typed attributes, registries, cron schedules, per-app config
- MQTT entities and a test harness module
- Kotlin Toolchain / Gradle plugin wrapping codegen
- HA add-on packaging

## Status

Prototype (0.1.0). The protocol layer follows the documented
Home Assistant WebSocket API; expect API churn before 1.0.

[MIT licensed](LICENSE).
