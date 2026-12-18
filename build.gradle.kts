plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}

val forageVersion = providers.gradleProperty("forage.version").get()

subprojects {
    group = "forage"
    version = forageVersion

    // A test that hangs fails after a few minutes, named, instead of holding the run until its
    // time is up (it runs on a thread of its own, so even one stuck reading a socket is let go);
    // and each test is said as it starts, so a log cut short still shows where.
    tasks.withType<Test>().configureEach {
        systemProperty("junit.jupiter.execution.timeout.default", "3 m")
        systemProperty("junit.jupiter.execution.timeout.thread.mode.default", "SEPARATE_THREAD")
        testLogging {
            events("started", "failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

// The version as a constant both apps compile (they share the app sources), so each knows what it
// is: for the update check, and to say so in Settings. Written only when it changes.
val versionSource = "package forage.app\n\n/** This build's version, from gradle.properties (forage.version). */\n" +
    "const val FORAGE_VERSION = \"$forageVersion\"\n"
layout.buildDirectory.file("generated/version/forage/app/ForageVersion.kt").get().asFile.let { file ->
    if (!file.isFile || file.readText() != versionSource) {
        file.parentFile.mkdirs()
        file.writeText(versionSource)
    }
}
