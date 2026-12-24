import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.compose)
}

// Which version of Forage to build: "full" (the default: Pornhub in the private vault) or
// "standard" (without it, and without any of its code): gradle -Pedition=standard …
val edition = (findProperty("edition") ?: "full").toString()
require(edition == "full" || edition == "standard") { "edition is full or standard, not $edition" }
/** The Linux package's name: forage, or forage-full. */
val debName = if (edition == "full") "forage-full" else "forage"

kotlin {
    jvmToolchain(21)
    // The model and screens shared with the Android app, and this version's own part of them.
    sourceSets.main {
        kotlin.srcDir("../app/src/main/kotlin")
        kotlin.srcDir("../app/src/$edition/kotlin")
        kotlin.srcDir("../build/generated/version")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":source-youtube"))
    if (edition == "full") implementation(project(":source-pornhub"))
    implementation(project(":embedding-onnx"))
    implementation(libs.onnxruntime)
    implementation(project(":language-lingua"))
    implementation(libs.sqldelight.sqlite.driver)
    implementation(libs.sqlite.jdbc)
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    // Large, but packaging strips the icons that aren't used.
    implementation(libs.compose.icons)
    // Reading what mpv says over its control socket.
    implementation(libs.serialization.json)
    runtimeOnly(libs.slf4j.nop)
    testImplementation(libs.kotlin.test)
}

compose.desktop {
    application {
        mainClass = "forage.desktop.MainKt"
        // The language detector's models need more than the JVM's default heap, and so does importing a catalogue.
        jvmArgs += listOf("-Xmx3g")
        // Lets Forage name its window after its menu entry, so the taskbar shows its icon and name (WindowClass.kt).
        jvmArgs += listOf("--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED")
        // The native window mpv draws into, inside Forage's (NativeWindow.kt): AWT's peers
        // (Windows' own on Windows; each package is built on the system it's for).
        jvmArgs += listOf("--add-exports=java.desktop/sun.awt=ALL-UNNAMED")
        if ("win" in System.getProperty("os.name").lowercase()) jvmArgs += listOf("--add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED")
        // Java's foreign function interface (a preview in Java 21), for switching ONNX Runtime's
        // telemetry off before it loads (ProcessEnvironment.kt).
        jvmArgs += listOf("--enable-preview", "--enable-native-access=ALL-UNNAMED")
        buildTypes.release.proguard {
            configurationFiles.from(project.file("rules.pro"))
            obfuscate.set(false)
            optimize.set(false)
        }
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg, TargetFormat.Msi)
            // The name people see; Debian's package name below must be lowercase.
            packageName = "Forage"
            packageVersion = project.version.toString()
            description = "Your account-free home for YouTube"
            vendor = "Forage"
            licenseFile.set(rootProject.file("LICENSE"))
            // From suggestRuntimeModules, plus what HTTPS and the database driver need at run time.
            modules(
                "java.compiler", "java.instrument", "java.management", "java.net.http", "java.sql",
                "jdk.dynalink", "jdk.unsupported", "jdk.crypto.ec", "java.naming",
            )
            linux {
                packageName = debName
                iconFile.set(project.file("icons/forage.png"))
                shortcut = true
                menuGroup = "AudioVideo"
                appCategory = "AudioVideo"
            }
            // Windows (a preview): an installer per user (no admin rights), in the Start menu, with
            // its own upgrade code per version, so Standard and Full install side by side and
            // each new release replaces its own. Built on Windows (packageMsi).
            windows {
                // Only when building there: the packaging tool takes this name for the Linux package's
                // launcher and menu entry too (forage-full-Forage_Full.desktop), which Linux relies on.
                if ("win" in System.getProperty("os.name").lowercase()) packageName = if (edition == "full") "Forage Full" else "Forage"
                iconFile.set(project.file("icons/forage.ico"))
                perUserInstall = true
                shortcut = true
                menu = true
                menuGroup = "Forage"
                dirChooser = false
                upgradeUuid = if (edition == "full") "6b1f2d43-6d0e-4a8e-9a4f-3f6c7d8e9a01" else "2c9e4b17-8a3d-4f52-b6e1-7d0a9c3e5f12"
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
}

// Renders the screens headlessly: gradle :desktop:screenshots -Pdata=DIR -Pout=DIR
tasks.register<JavaExec>("screenshots") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "forage.desktop.ScreenshotsKt"
    jvmArgs("-Djava.awt.headless=true", "-Xmx2g")
    args(
        (project.findProperty("data") ?: rootProject.file("data").path).toString(),
        (project.findProperty("out") ?: layout.buildDirectory.dir("screenshots").get().asFile.path).toString(),
    )
}

// The shared screens at a phone's size: gradle :desktop:phoneScreenshots -Pdata=DIR -Pout=DIR
tasks.register<JavaExec>("phoneScreenshots") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "forage.desktop.PhoneScreenshotsKt"
    jvmArgs("-Djava.awt.headless=true", "-Xmx2g")
    args(
        (project.findProperty("data") ?: rootProject.file("data").path).toString(),
        (project.findProperty("out") ?: layout.buildDirectory.dir("screenshots").get().asFile.path).toString(),
    )
}

// Packaging builds for the machine it runs on, so the packaged jars only need that platform's
// native libraries. Several libraries ship them for every platform; together with language models
// Forage never loads, that more than doubled the package. This trims the jars after ProGuard.
val hostNatives: Map<String, String>? = run {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch").lowercase().let { it == "aarch64" || it == "arm64" }
    when {
        "linux" in os && !arm -> mapOf("onnx" to "linux-x64", "sqlite" to "Linux/x86_64")
        "linux" in os -> mapOf("onnx" to "linux-aarch64", "sqlite" to "Linux/aarch64")
        "mac" in os && arm -> mapOf("onnx" to "osx-aarch64", "sqlite" to "Mac/aarch64")
        "win" in os && !arm -> mapOf("onnx" to "win-x64", "sqlite" to "Windows/x86_64")
        else -> null // unknown platform: keep everything
    }
}

// Must match LinguaDetector.COMMON_LANGUAGES.
val linguaLanguages = setOf(
    "en", "de", "fr", "es", "pt", "it", "nl", "pl", "hr", "sv", "tr", "id", "vi",
    "ru", "uk", "el", "ar", "he", "hi", "th", "zh", "ja", "ko",
)

fun keepEntry(name: String): Boolean {
    fun onlyHost(prefix: String, key: String): Boolean =
        !name.startsWith(prefix) || hostNatives == null || name == prefix || name.startsWith(prefix + hostNatives.getValue(key) + "/") ||
            // Files beside the platform folders are needed everywhere.
            '/' !in name.removePrefix(prefix) ||
            // Directory entries on the way to the kept folder.
            (name.endsWith("/") && (prefix + hostNatives.getValue(key) + "/").startsWith(name))
    if (name.startsWith("language-models/")) {
        val code = name.removePrefix("language-models/").substringBefore('/')
        return code.isEmpty() || code in linguaLanguages
    }
    return onlyHost("ai/onnxruntime/native/", "onnx") && onlyHost("org/sqlite/native/", "sqlite") &&
        // Debug symbols for the macOS library alone are 58 MB.
        !name.contains(".dSYM/")
}

fun slimJar(jar: File) {
    val names = ZipFile(jar).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
    if (names.all(::keepEntry)) return
    val slim = File(jar.path + ".slim")
    ZipFile(jar).use { zip ->
        ZipOutputStream(slim.outputStream().buffered()).use { out ->
            for (entry in zip.entries()) {
                if (!keepEntry(entry.name)) continue
                out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                zip.getInputStream(entry).use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }
    jar.delete()
    slim.renameTo(jar)
}

tasks.matching { it.name == "proguardReleaseJars" }.configureEach {
    doLast {
        outputs.files.asFileTree.matching { include("**/*.jar") }.forEach(::slimJar)
    }
}

// A library of public videos for the README's screenshots: gradle :desktop:demoLibrary -Pout=DIR
tasks.register<JavaExec>("demoLibrary") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "forage.desktop.DemoLibraryKt"
    jvmArgs("-Djava.awt.headless=true", "-Xmx3g")
    args((project.findProperty("out") ?: layout.buildDirectory.dir("demo-library").get().asFile.path).toString())
}

// The README's screenshots, from a copy of a library: gradle :desktop:readmeScreenshots -Pdata=DIR
tasks.register<JavaExec>("readmeScreenshots") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "forage.desktop.ReadmeScreenshotsKt"
    jvmArgs("-Djava.awt.headless=true")
    args((project.findProperty("data") ?: "").toString(), rootProject.file("docs/screenshots").path)
}

// The Linux package as released: the one packageDeb makes, declaring that it replaces the other
// version (forage and forage-full install to different places, but are one app with one library),
// so installing one swaps out the other. Lands in build/release/<name>-<version>.deb, named like the other
// release files (Debian's own name_version_arch isn't needed: apt reads the package, not its name).
tasks.register("packageReleaseDebFile") {
    dependsOn("packageDeb")
    val other = if (edition == "full") "forage" else "forage-full"
    // A test build's package says so (-PdebVersionSuffix=test.42: 0.23.0+test.42), one step above
    // the release it's built on: apt then takes it as an update rather than the same version again,
    // and the next release is above every test build.
    val version = project.version.toString() + (providers.gradleProperty("debVersionSuffix").orNull?.let { "+$it" } ?: "")
    val debDir = layout.buildDirectory.dir("compose/binaries/main/deb")
    val out = layout.buildDirectory.file("release/${debName}-${version}.deb")
    // Made again whenever packageDeb's package changes (without inputs, an existing file counted as up to date).
    inputs.dir(debDir)
    inputs.property("version", version)
    outputs.file(out)
    doLast {
        val deb = debDir.get().asFile.listFiles { f -> f.name.startsWith("${debName}_") && f.name.endsWith(".deb") }.orEmpty().single()
        val work = temporaryDir.resolve("root").apply { deleteRecursively() }
        providers.exec { commandLine("dpkg-deb", "-R", deb.path, work.path) }.result.get()
        val control = work.resolve("DEBIAN/control")
        control.writeText(
            control.readText().trimEnd().lines().joinToString("\n") { if (it.startsWith("Version:")) "Version: $version" else it } +
                "\nConflicts: $other\nReplaces: $other\n",
        )
        // The menu entry names the window it belongs to (the name WindowClass.kt gives it), so the
        // taskbar shows Forage's icon and name rather than Java's.
        val entry = work.resolve("opt/$debName/lib/$debName-Forage.desktop")
        check(entry.isFile) { "No menu entry at $entry" }
        // The system learns at once that it takes forage:// links (the menu entry's MimeType).
        val postinst = work.resolve("DEBIAN/postinst")
        if (postinst.isFile) {
            postinst.writeText(postinst.readText().replace(
                Regex("(xdg-desktop-menu install [^\\n]*\\n)"),
                "$1if command -v update-desktop-database >/dev/null 2>&1; then update-desktop-database -q /usr/share/applications || true; fi\n",
            ))
        }
        // It also takes forage:// links (the browser's "Open in Forage" button), handed to it as its argument.
        entry.writeText(
            entry.readText().trimEnd().lines()
                .filterNot { it.startsWith("StartupWMClass=") || it.startsWith("MimeType=") }
                // Started with ONNX Runtime's telemetry off from the outset (else Forage starts itself again so).
                .map { if (it.startsWith("Exec=") && "%u" !in it) "Exec=env ORT_DISABLE_TELEMETRY=1 ${it.removePrefix("Exec=")} %u" else it }
                .joinToString("\n") + "\nMimeType=x-scheme-handler/forage;\nStartupWMClass=$debName-Forage\n"
        )
        out.get().asFile.parentFile.mkdirs()
        providers.exec { commandLine("dpkg-deb", "--root-owner-group", "-b", work.path, out.get().asFile.path) }.result.get()
    }
}


// Forage's own player on a computer, checked for real where there's a screen (the Windows workflow):
// gradle :desktop:embedCheck -Pshot=FILE. mpv must be on the PATH.
tasks.register<JavaExec>("embedCheck") {
    mainClass = "forage.desktop.EmbedCheckKt"
    classpath = sourceSets["test"].runtimeClasspath
    jvmArgs(
        "--add-exports=java.desktop/sun.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED",
    )
    args(providers.gradleProperty("shot").getOrElse("build/embed-check.png"))
    // -Ppoll: ask mpv as Windows does, to check that way elsewhere.
    if (providers.gradleProperty("poll").isPresent) systemProperty("forage.mpv.poll", "true")
}
