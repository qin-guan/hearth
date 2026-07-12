plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation(project(":hearth-core"))
    implementation("org.slf4j:slf4j-simple:2.0.16")
}

application {
    mainClass.set("example.MainKt")
}

kotlin {
    jvmToolchain(21)
}
