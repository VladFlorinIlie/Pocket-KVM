import java.io.RandomAccessFile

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

/** Libraries with machine code come per system. Compiling needs only one of them. */
val windowsNatives: Configuration by configurations.creating { isCanBeResolved = false }
val linuxNatives: Configuration by configurations.creating { isCanBeResolved = false }
val onWindows = System.getProperty("os.name").startsWith("Windows")
configurations.runtimeClasspath { extendsFrom(if (onWindows) windowsNatives else linuxNatives) }
configurations.testRuntimeClasspath { extendsFrom(if (onWindows) windowsNatives else linuxNatives) }

/** Everything a program consists of, whatever system it is built on. */
fun everythingFor(natives: Configuration): Configuration.() -> Unit = {
    isCanBeConsumed = false
    extendsFrom(configurations.implementation.get(), configurations.runtimeOnly.get(), natives)
    attributes { configurations.runtimeClasspath.get().attributes.let { a -> a.keySet().forEach { k -> @Suppress("UNCHECKED_CAST") attribute(k as Attribute<Any>, a.getAttribute(k)!!) } } }
}
val windowsClasspath: Configuration by configurations.creating(everythingFor(windowsNatives))
val linuxClasspath: Configuration by configurations.creating(everythingFor(linuxNatives))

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
    implementation(libs.aircompressor)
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

// ---- The programs -------------------------------------------------------------------------------------------------
// jpackage, which comes with Java, makes a program that brings its own small Java. It works only for the system it runs on.

/** How the machine code is called on each system. Of FFmpeg only what decoding H.264 needs. */
class Target(val name: String, val libraries: Configuration, val natives: List<Pair<Regex, List<String>>>, val folder: String, val options: () -> List<String>)

fun q(s: String) = "\"$s\""
fun path(f: File) = f.path.replace('\\', '/')

val windowsTarget = Target(
    "windows", windowsClasspath,
    listOf(
        Regex("webrtc-java-.*windows.*") to listOf("**/*.dll"),
        Regex("skiko-awt-runtime.*") to listOf("**/skiko-windows-x64.dll", "**/icudtl.dat"),
        // The rest of Microsoft's files in there are part of Windows 10 and 11
        Regex("javacpp-.*windows.*") to listOf("**/jnijavacpp.dll", "**/msvcp140.dll", "**/vcruntime140.dll", "**/vcruntime140_1.dll"),
        Regex("ffmpeg-.*windows.*") to listOf("avcodec", "avutil", "swscale", "swresample").flatMap { listOf("**/$it-*.dll", "**/jni$it.dll") },
        Regex("jna-\\d.*jar") to listOf("com/sun/jna/win32-x86-64/*.dll"),
    ),
    "\$ROOTDIR/native",
) { listOf("--name " + q("Pocket KVM"), "--icon " + q(path(file("icons/icon.ico")))) }

val linuxTarget = Target(
    "linux", linuxClasspath,
    listOf(
        Regex("webrtc-java-.*linux.*") to listOf("**/*.so"),
        Regex("skiko-awt-runtime.*") to listOf("**/libskiko-linux-x64.so"),
        Regex("javacpp-.*linux.*") to listOf("**/libjnijavacpp.so"),
        Regex("ffmpeg-.*linux.*") to listOf("avcodec", "avutil", "swscale", "swresample").flatMap { listOf("**/lib$it.so*", "**/libjni$it.so") } + listOf("**/libva*", "**/libdrm*"),
        Regex("jna-\\d.*jar") to listOf("com/sun/jna/linux-x86-64/*.so"),
    ),
    "\$APPDIR/../native", // The launcher leaves $ROOTDIR empty on Linux
) { listOf("--name PocketKVM", "--icon " + q(path(file("src/main/resources/icon.png")))) }

val here = if (onWindows) windowsTarget else linuxTarget
fun Target.folder() = layout.buildDirectory.dir(name)

/** Only the Java part; the machine code goes next to it. */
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

for (t in listOf(windowsTarget, linuxTarget)) {
    /** The libraries, without the machine code inside them. */
    val jars = tasks.register<Sync>("${t.name}Jars") {
        val split = Regex("(ffmpeg|javacpp|webrtc-java)-.*${t.name}.*|skiko-awt-runtime.*|jna-\\d.*|material-icons-extended.*")
        from(tasks.jar)
        from({ t.libraries.filterNot { it.name.matches(split) } })
        from(slimJna, slimIcons)
        // Google's and JetBrains' half of Compose use the same file names for different things
        val from = HashMap<String, String>()
        doFirst { from.clear() }
        eachFile { val first = from.getOrPut(name) { file.path }; if (first != file.path) name = "2-$name" }
        into(t.folder().map { it.dir("app") })
    }
    val natives = tasks.register<Sync>("${t.name}NativeFiles") {
        for ((jar, files) in t.natives) from({ t.libraries.filter { it.name.matches(jar) }.map(::zipTree) }) { include(files) }
        eachFile { path = name }
        includeEmptyDirs = false
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        into(t.folder().map { it.dir("native") })
    }
    /** The licences of everything that is in the program. */
    val licences = tasks.register<Sync>("${t.name}Licences") {
        from(rootProject.file("LICENSE")) { rename { "Pocket KVM - GPL-3.0.txt" } }
        from(rootProject.file("docs/THIRD-PARTY.md"), "licenses")
        from({ t.libraries.filter { it.name.matches(Regex("webrtc-java-.*${t.name}.*")) }.map(::zipTree) }) {
            include("META-INF/licenses/webrtc/*", "META-INF/licenses/libva/*")
            eachFile { path = (if ("libva" in path) "libva" else "WebRTC") + " - $name" }
            includeEmptyDirs = false
        }
        into(t.folder().map { it.dir("licenses") })
    }
    /** What goes to jpackage, one argument per line, so that it can also be called by hand. */
    tasks.register("${t.name}Arguments") {
        dependsOn(jars, natives, licences)
        val out = t.folder().map { it.file("jpackage.txt") }
        val base = path(t.folder().get().asFile)
        outputs.file(out)
        inputs.property("version", appVersion)
        doLast {
            val native = t.folder
            out.get().asFile.writeText(
                (t.options() + listOf(
                    "--app-version $appVersion", "--vendor " + q("Vlad Ilie"), "--description " + q("Pocket KVM"), "--copyright " + q("GPL-3.0"),
                    "--input " + q("$base/app"), "--main-jar pocketkvm.jar", "--main-class dev.pocketkvm.MainKt",
                    // Beside the libraries, where the options below look for it
                    "--app-content " + q("$base/native,$base/licenses"),
                    "--add-modules java.base,java.desktop,java.logging,java.management,java.naming,jdk.unsupported,jdk.crypto.ec,jdk.accessibility,jdk.zipfs",
                    "--jlink-options " + q("--strip-debug --no-man-pages --no-header-files --compress=zip-6"),
                ) + listOf(
                    "-Xmx512m", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=8", "-Dfile.encoding=UTF-8", "-Dsun.awt.noerasebackground=true",
                    "-Dskiko.library.path=$native", "-Dwebrtc.java.library.dir=$native", "-Djava.library.path=$native", "-Djna.boot.library.path=$native", "-Djna.nounpack=true",
                    "-Dorg.bytedeco.javacpp.pathsFirst=true",
                ).map { "--java-options " + q(it) }).joinToString("\n") + "\n",
            )
        }
    }
}

val jpackage = "${System.getProperty("java.home")}${File.separator}bin${File.separator}jpackage"
val arguments = here.folder().map { "@" + it.file("jpackage.txt").asFile.path }

/** Gradle doesn't know by itself what jpackage reads, and would keep an old program. */
val programParts = files(listOf("app", "native", "licenses", "jpackage.txt").map { n -> here.folder().map { it.file(n) } })

/**
 * Takes the signature off a Windows program. Java's launcher comes signed by whoever built that Java. jpackage then puts our icon
 * into it, and the signature stays although it doesn't fit any more, which makes the program look tampered with.
 */
fun removeSignature(exe: File) {
    exe.setWritable(true) // jpackage makes it read-only
    RandomAccessFile(exe, "rw").use { f ->
        fun short(at: Long): Int { f.seek(at); return f.readUnsignedByte() or (f.readUnsignedByte() shl 8) }
        fun int(at: Long): Long = short(at).toLong() or (short(at + 2).toLong() shl 16)
        val header = int(0x3C)
        val optional = header + 24
        check(int(header) == 0x4550L && short(optional) == 0x20B) { "$exe isn't a 64-bit Windows program" }
        val entry = optional + 112 + 4 * 8 // The fifth of the data directories says where the signature is
        if (int(entry + 4) == 0L) return
        // jpackage moves the signature without saying so there, so look behind the last section instead
        val sections = optional + short(header + 20)
        val end = (0 until short(header + 6)).maxOf { int(sections + it * 40 + 20) + int(sections + it * 40 + 16) }
        if (end < f.length()) {
            check(short(end + 4) == 0x200 && short(end + 6) == 2) { "Something else than a signature is at the end of $exe" }
            f.setLength(end)
        }
        f.seek(entry)
        f.write(ByteArray(8))
        f.seek(optional + 64) // The checksum, which only drivers need
        f.write(ByteArray(4))
    }
}

/** The program as a folder: `gradlew :desktop:program`. */
val program by tasks.registering(Exec::class) {
    dependsOn("${here.name}Arguments")
    val out = here.folder().map { it.dir("program") }
    inputs.files(programParts)
    outputs.dir(out)
    doFirst { out.get().asFile.deleteRecursively() }
    commandLine(jpackage, "--type", "app-image", arguments.get(), "--dest", out.get().asFile.path)
    if (onWindows) doLast { removeSignature(out.get().file("Pocket KVM/Pocket KVM.exe").asFile) }
}
/** The same in one file to unpack anywhere. */
val portable = if (onWindows) tasks.register<Zip>("portable") { archiveFileName = "PocketKVM-$appVersion-windows-portable.zip" }
else tasks.register<Tar>("portable") { archiveFileName = "PocketKVM-$appVersion-linux-x64.tar.gz"; compression = Compression.GZIP }
portable.configure {
    dependsOn(program)
    from(here.folder().map { it.dir("program") })
    destinationDirectory = here.folder().map { it.dir("release") }
}
/** The installer. On Windows it needs the WiX Toolset 3, which GitHub's machines have; on Linux it is a package for Debian and Ubuntu. */
val installer by tasks.registering(Exec::class) {
    val to = listOf("--dest", here.folder().get().dir("release").asFile.path)
    if (onWindows) {
        // Made from the finished program, because its signature is taken care of there
        dependsOn(program)
        commandLine(
            listOf(
                jpackage, "--type", "msi", "--app-image", here.folder().get().dir("program/Pocket KVM").asFile.path,
                "--name", "Pocket KVM", "--app-version", appVersion, "--vendor", "Vlad Ilie", "--description", "Pocket KVM", "--copyright", "GPL-3.0",
                "--license-file", rootProject.file("LICENSE").path, "--win-per-user-install", "--win-menu", "--win-shortcut-prompt", "--win-dir-chooser",
                // Must never change, or Windows would install new versions beside the old one
                "--win-upgrade-uuid", "6e0f7a52-6b0d-4f0a-9d0c-2f5a3c1b7e44",
            ) + to,
        )
    } else {
        dependsOn("${here.name}Arguments")
        commandLine(
            listOf(
                jpackage, "--type", "deb", arguments.get(),
                "--linux-package-name", "pocketkvm", "--linux-deb-maintainer", "VladFlorinIlie@users.noreply.github.com", "--linux-shortcut", "--linux-app-category", "net",
                "--linux-menu-group", "Network;RemoteAccess;", "--resource-dir", file("icons/linux").path,
            ) + to,
        )
    }
}

tasks.test {
    maxHeapSize = "2g"
    systemProperty("java.awt.headless", System.getenv("DISPLAY") == null && !onWindows)
    systemProperty("pocketkvm.data", layout.buildDirectory.dir("test-data").get().asFile.path)
    // Set by testing/run-integration.sh; the end-to-end tests are skipped without it.
    listOf("KVMD_TEST_URL", "KVMD_TEST_TLS_URL", "KVMD_TEST_MODEL").forEach { k -> System.getenv(k)?.let { environment(k, it) } }
    inputs.property("kvmdUrl", System.getenv("KVMD_TEST_URL") ?: "")
    inputs.property("kvmdModel", System.getenv("KVMD_TEST_MODEL") ?: "")
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
