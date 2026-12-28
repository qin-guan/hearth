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

- Kotlin Toolchain / Gradle plugin wrapping codegen (regenerate on build, like HassModel's `nd-codegen`)
- Persistent app state (pluggable key-value store)
- Typed attribute classes per domain in codegen
- HA add-on packaging + GraalVM native-image profile
- Entity registry / areas / labels API surface
- Test harness with a fake HA server

## Status

Prototype (0.1.0). The protocol layer follows the documented
Home Assistant WebSocket API; expect API churn before 1.0.

[MIT licensed](LICENSE).
