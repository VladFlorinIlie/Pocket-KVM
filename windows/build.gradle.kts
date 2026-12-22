plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    application
}

// Release builds on GitHub pass this in, see .github/workflows/release.yml
val appVersion = providers.gradleProperty("appVersionName").orNull ?: "1.0.0"

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21) } }
java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

/** Libraries with machine code come per system. The app ships for Windows; Linux is there to develop and test on. */
val windowsNatives: Configuration by configurations.creating { isCanBeResolved = false }
val linuxNatives: Configuration by configurations.creating { isCanBeResolved = false }
val onWindows = System.getProperty("os.name").startsWith("Windows")
configurations.runtimeClasspath { extendsFrom(if (onWindows) windowsNatives else linuxNatives) }
configurations.testRuntimeClasspath { extendsFrom(if (onWindows) windowsNatives else linuxNatives) }

/** Everything the Windows program consists of, whatever system it is built on. */
val windowsClasspath: Configuration by configurations.creating {
    isCanBeConsumed = false
    extendsFrom(configurations.implementation.get(), configurations.runtimeOnly.get(), windowsNatives)
    attributes { configurations.runtimeClasspath.get().attributes.let { a -> a.keySet().forEach { k -> @Suppress("UNCHECKED_CAST") attribute(k as Attribute<Any>, a.getAttribute(k)!!) } } }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.desktop.material3)
    implementation(libs.desktop.icons)
    implementation(libs.coroutines.swing)
    implementation(libs.webrtc.desktop)
    implementation(libs.ffmpeg)
    implementation(libs.javacpp)
    implementation(libs.jna)
    implementation(libs.jna.platform)
    implementation(libs.jediterm)
    runtimeOnly(libs.slf4j.nop)

    fun natives(to: Configuration, system: String) {
        to(variantOf(libs.webrtc.desktop) { classifier(system) })
        to(variantOf(libs.ffmpeg) { classifier(system) })
        to(variantOf(libs.javacpp) { classifier(system) })
    }
    windowsNatives(libs.desktop.windows)
    natives(windowsNatives, "windows-x86_64")
    linuxNatives(libs.desktop.linux)
    natives(linuxNatives, "linux-x86_64")
    compileOnly(libs.desktop.windows)
    testCompileOnly(libs.desktop.windows)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.desktop.ui.test)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.processResources {
    inputs.property("version", appVersion)
    filesMatching("version.txt") { expand("version" to appVersion) }
}

application { mainClass = "dev.pocketkvm.MainKt" }
tasks.jar { archiveBaseName = "pocketkvm" }

// ---- The Windows program ------------------------------------------------------------------------------------------
// jpackage, which comes with Java, makes a program that brings its own small Java. It has to run on Windows.

val windowsFolder = layout.buildDirectory.dir("windows")

val slimJna by tasks.registering(Jar::class) {
    from({ windowsClasspath.filter { it.name.matches(Regex("jna-\\d.*jar")) }.map(::zipTree) }) { exclude("com/sun/jna/*-*/**", "META-INF/MANIFEST.MF") }
    archiveBaseName = "jna-slim"
    destinationDirectory = layout.buildDirectory.dir("slim")
}
/** The icon library has thousands; only those the app names are kept. */
val slimIcons by tasks.registering(Jar::class) {
    val sources = fileTree("src/main/kotlin")
    inputs.files(sources)
    val used by lazy { sources.flatMap { f -> Regex("""Icons\.(AutoMirrored\.)?Filled\.(\w+)""").findAll(f.readText()).map { "${it.groupValues[2]}Kt.class" } }.toSet() }
    from({ windowsClasspath.filter { it.name.startsWith("material-icons-extended") }.map(::zipTree) }) {
        exclude { !it.isDirectory && it.name.endsWith(".class") && it.name !in used }
    }
    archiveBaseName = "icons-slim"
    includeEmptyDirs = false
    destinationDirectory = layout.buildDirectory.dir("slim")
}
/** The libraries, without the machine code inside them, which goes next to them as ordinary files. */
val windowsJars by tasks.registering(Sync::class) {
    val split = Regex("(ffmpeg|javacpp|webrtc-java)-.*windows.*|skiko-awt-runtime.*|jna-\\d.*|material-icons-extended.*")
    from(tasks.jar)
    from({ windowsClasspath.filterNot { it.name.matches(split) } })
    from(slimJna, slimIcons)
    // Google's and JetBrains' half of Compose use the same file names for different things
    val from = HashMap<String, String>()
    doFirst { from.clear() }
    eachFile { val first = from.getOrPut(name) { file.path }; if (first != file.path) name = "2-$name" }
    into(windowsFolder.map { it.dir("app") })
}
val windowsNativeFiles by tasks.registering(Sync::class) {
    from({ windowsClasspath.filter { it.name.matches(Regex("webrtc-java-.*windows.*")) }.map(::zipTree) }) { include("**/*.dll") }
    from({ windowsClasspath.filter { it.name.startsWith("skiko-awt-runtime") }.map(::zipTree) }) { include("**/skiko-windows-x64.dll", "**/icudtl.dat") }
    from({ windowsClasspath.filter { it.name.contains("javacpp-") && it.name.contains("windows") }.map(::zipTree) }) {
        // The rest of Microsoft's files in there are part of Windows 10 and 11
        include("**/jnijavacpp.dll", "**/msvcp140.dll", "**/vcruntime140.dll", "**/vcruntime140_1.dll")
    }
    // Of FFmpeg only what decoding H.264 needs
    from({ windowsClasspath.filter { it.name.startsWith("ffmpeg-") && it.name.contains("windows") }.map(::zipTree) }) {
        include("**/avcodec*.dll", "**/avutil*.dll", "**/swscale*.dll", "**/swresample*.dll", "**/jniavcodec.dll", "**/jniavutil.dll", "**/jniswscale.dll", "**/jniswresample.dll")
    }
    from({ windowsClasspath.filter { it.name.matches(Regex("jna-\\d.*jar")) }.map(::zipTree) }) { include("com/sun/jna/win32-x86-64/*.dll") }
    eachFile { path = name }
    includeEmptyDirs = false
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    into(windowsFolder.map { it.dir("native") })
}

/** The licences of everything that is in the program. */
val windowsLicences by tasks.registering(Sync::class) {
    from(rootProject.file("LICENSE")) { rename { "Pocket KVM - GPL-3.0.txt" } }
    from(rootProject.file("docs/THIRD-PARTY.md"), "licenses")
    from({ windowsClasspath.filter { it.name.matches(Regex("webrtc-java-.*windows.*")) }.map(::zipTree) }) {
        include("META-INF/licenses/webrtc/*")
        eachFile { path = "WebRTC - $name" }
        includeEmptyDirs = false
    }
    into(windowsFolder.map { it.dir("licenses") })
}

/** What goes to jpackage, one argument per line, so that it can also be called by hand. */
val windowsArguments by tasks.registering {
    dependsOn(windowsJars, windowsNativeFiles, windowsLicences)
    val out = windowsFolder.map { it.file("jpackage.txt") }
    val version = appVersion
    val icon = file("icons/icon.ico").path.replace('\\', '/')
    val base = windowsFolder.get().asFile.path.replace('\\', '/')
    outputs.file(out)
    inputs.property("version", version)
    doLast {
        fun q(s: String) = "\"$s\""
        out.get().asFile.writeText(
            listOf(
                "--name " + q("Pocket KVM"), "--app-version $version", "--vendor " + q("Vlad Ilie"), "--description " + q("Pocket KVM"),
                "--copyright " + q("GPL-3.0"), "--icon " + q(icon),
                "--input " + q("$base/app"), "--main-jar pocketkvm.jar", "--main-class dev.pocketkvm.MainKt",
                // Beside the libraries, where the options below look for it
                "--app-content " + q("$base/native,$base/licenses"),
                "--add-modules java.base,java.desktop,java.logging,java.management,java.naming,jdk.unsupported,jdk.crypto.ec,jdk.accessibility,jdk.zipfs",
                "--jlink-options " + q("--strip-debug --no-man-pages --no-header-files --compress=zip-6"),
                "--java-options " + q("-Xmx512m"), "--java-options " + q("-XX:+UseG1GC"), "--java-options " + q("-XX:MaxGCPauseMillis=8"),
                "--java-options " + q("-Dfile.encoding=UTF-8"), "--java-options " + q("-Dsun.awt.noerasebackground=true"),
                "--java-options " + q("-Dskiko.library.path=\$ROOTDIR/native"),
                "--java-options " + q("-Dwebrtc.java.library.dir=\$ROOTDIR/native"),
                "--java-options " + q("-Djava.library.path=\$ROOTDIR/native"),
                "--java-options " + q("-Djna.boot.library.path=\$ROOTDIR/native"), "--java-options " + q("-Djna.nounpack=true"),
                "--java-options " + q("-Dorg.bytedeco.javacpp.pathsFirst=true"),
            ).joinToString("\n") + "\n",
        )
    }
}

val jpackage = "${System.getProperty("java.home")}${File.separator}bin${File.separator}jpackage"

/** The program as a folder: `gradlew :windows:program`. */
val program by tasks.registering(Exec::class) {
    dependsOn(windowsArguments)
    onlyIf { onWindows }
    val out = windowsFolder.map { it.dir("program") }
    outputs.dir(out)
    doFirst { out.get().asFile.deleteRecursively() }
    commandLine(jpackage, "--type", "app-image", "@${windowsFolder.get().file("jpackage.txt").asFile.path}", "--dest", out.get().asFile.path)
}
val portableZip by tasks.registering(Zip::class) {
    dependsOn(program)
    from(windowsFolder.map { it.dir("program") })
    archiveFileName = "PocketKVM-$appVersion-windows-portable.zip"
    destinationDirectory = windowsFolder.map { it.dir("release") }
}
/** The installer. Needs the WiX Toolset 3, which GitHub's Windows machines have. */
val installer by tasks.registering(Exec::class) {
    dependsOn(windowsArguments)
    onlyIf { onWindows }
    commandLine(
        jpackage, "--type", "msi", "@${windowsFolder.get().file("jpackage.txt").asFile.path}", "--dest", windowsFolder.get().dir("release").asFile.path,
        "--license-file", rootProject.file("LICENSE").path, "--win-per-user-install", "--win-menu", "--win-shortcut-prompt", "--win-dir-chooser",
        // Must never change, or Windows would install new versions beside the old one
        "--win-upgrade-uuid", "6e0f7a52-6b0d-4f0a-9d0c-2f5a3c1b7e44",
    )
}

tasks.test {
    maxHeapSize = "2g"
    systemProperty("java.awt.headless", System.getenv("DISPLAY") == null && !onWindows)
    systemProperty("pocketkvm.data", layout.buildDirectory.dir("test-data").get().asFile.path)
    // Set by testing/run-integration.sh; the end-to-end tests are skipped without it.
    listOf("KVMD_TEST_URL", "KVMD_TEST_TLS_URL").forEach { k -> System.getenv(k)?.let { environment(k, it) } }
    inputs.property("kvmdUrl", System.getenv("KVMD_TEST_URL") ?: "")
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
