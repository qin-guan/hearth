plugins {
    kotlin("plugin.serialization") version "2.1.20" apply false
    kotlin("jvm")
}

allprojects {
    group = "dev.hearth"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}
dependencies {
    implementation(kotlin("stdlib-jdk8"))
}
repositories {
    mavenCentral()
}
kotlin {
    jvmToolchain(8)
}