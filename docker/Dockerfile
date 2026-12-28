# syntax=docker/dockerfile:1
# Build from the repository root:
#   docker build -f docker/Dockerfile --build-arg APP_MODULE=example -t my-automations .
# APP_MODULE is the directory of your `jvm/app` module, as listed in project.yaml.

FROM eclipse-temurin:21-jdk AS build
ARG APP_MODULE=example
ENV KOTLIN_CLI_NO_WELCOME_BANNER=1
WORKDIR /src
COPY . .
# The wrapper downloads the Kotlin Toolchain on first use; the cache mount keeps it between builds.
RUN --mount=type=cache,target=/root/.cache \
    ./kotlin package -m "$APP_MODULE" --format=executable-jar \
    && cp "build/tasks/_${APP_MODULE}_executableJarJvm/${APP_MODULE}-jvm-executable.jar" /app.jar

FROM eclipse-temurin:21-jre
COPY --from=build /app.jar /app/app.jar
RUN useradd --system --uid 10001 hearth
USER hearth
# Pass HA_URL and HA_TOKEN at run time. Schedules use the time zone configured in
# Home Assistant; set TZ to get log timestamps in your local time.
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
