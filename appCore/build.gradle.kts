import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

// Everything the Mac app and the Android phone and TV app share: screens, extension management,
// storage, downloads and the player model. Shared code lives in jvmCommonMain, which both the
// desktop JVM and Android compile; each platform adds its player and extension loader.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.lint)
    alias(libs.plugins.android.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

// The app ids of the services in Settings > Trackers, and the key for TMDB on Discover. Not in the repository: from ~/.gradle/gradle.properties
// (hyperstream.traktId, hyperstream.traktSecret, hyperstream.aniListId, hyperstream.malId, hyperstream.tmdbKey), or on GitHub from
// secrets (HS_TRAKT_ID...). A service without one is left out of the app.
abstract class WriteTrackerIds : DefaultTask() {
    @get:Input abstract val ids: MapProperty<String, String>
    @get:OutputDirectory abstract val folder: DirectoryProperty

    @TaskAction
    fun write() {
        val lines = ids.get().toSortedMap().map { (name, value) ->
            require(value.all { it.isLetterOrDigit() || it in "-_" }) { "The tracker id $name has characters it can't have." }
            "    val $name: String get() = System.getProperty(\"hyperstream.$name\") ?: \"$value\""
        }
        folder.get().file("TrackerIds.kt").asFile.writeText(
            "package com.lagradost.cloudstream4.desktop.trackers\n\ninternal object TrackerIds {\n" + lines.joinToString("\n") + "\n}\n",
        )
    }
}

val writeTrackerIds by tasks.registering(WriteTrackerIds::class) {
    mapOf("traktId" to "HS_TRAKT_ID", "traktSecret" to "HS_TRAKT_SECRET", "aniListId" to "HS_ANILIST_ID", "malId" to "HS_MAL_ID", "tmdbKey" to "HS_TMDB_KEY").forEach { (name, env) ->
        ids.put(name, providers.gradleProperty("hyperstream.$name").orElse(providers.environmentVariable(env)).orElse("").map { it.trim() })
    }
    folder = layout.buildDirectory.dir("generated/trackerIds")
}

kotlin {
    android {
        namespace = "com.lagradost.cloudstream4.appcore"
        compileSdk = libs.versions.compileSdk.get().toInt()
        // java.nio.file, used for safe file writes, needs Android 8
        minSdk = 26
        compilerOptions {
            jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvmTarget.get()))
        }
        androidResources {
            enable = true
        }
    }

    jvm()

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        all {
            languageSettings {
                optIn("com.lagradost.cloudstream3.InternalAPI")
                optIn("com.lagradost.cloudstream3.Prerelease")
            }
        }

        commonMain.dependencies {
            api(project(":shared"))
            api(project(":library"))
            implementation(libs.bundles.compose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.collections.immutable)
            implementation(libs.coil.network.ktor3) // Poster images
        }

        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
            kotlin.srcDir(writeTrackerIds)
            dependencies {
                implementation(libs.nicehttp) // Same HTTP client the extensions use
                implementation(libs.jackson.module.kotlin) // Same JSON parser the extensions use
                implementation(libs.jsoup)
                implementation(libs.newpipeextractor) // YouTube, for trailers
                implementation(libs.sqlite.bundled) // The sources found for each episode
                implementation(libs.gson) // The Android app bundles Gson and many extensions use it
                implementation(libs.compose.material.icons.extended.get().toString()) {
                    // Only the icon vectors are wanted, not Material 2
                    exclude(group = "org.jetbrains.compose.material", module = "material")
                }
            }
        }

        jvmMain {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.dex2jar.tools) // Converts Android .cs3 extensions to JVM bytecode
                implementation(libs.jna) // The video player's library (libmpv), media keys, keeping the screen on
                implementation(libs.ktor.client.java)
            }
        }

        androidMain {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(libs.activity.compose)
                implementation(libs.core.ktx)
                implementation(libs.ktor.client.android)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:${libs.versions.kotlinxCoroutines.get()}")
                implementation(libs.media3.exoplayer)
                implementation(libs.media3.exoplayer.hls)
                implementation(libs.media3.exoplayer.dash)
                implementation(libs.media3.datasource.okhttp)
                implementation(libs.media3.ui)
                implementation(libs.tvprovider) // Continue watching on the TV home screen
            }
        }

        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            // Escape in menus, as a real window passes it on. The version Compose itself brings
            implementation("androidx.navigationevent:navigationevent-compose:1.1.1")
            implementation(compose.desktop.currentOs) {
                exclude(group = "org.jetbrains.compose.material", module = "material")
            }
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.lagradost.cloudstream4.appcore.resources"
    generateResClass = always
}

// Platform.appVersion reads this on desktop; Android gets it from PackageManager instead. Release
// builds pass -PappVersion, the same property desktopApp uses for its installers.
tasks.named<org.gradle.jvm.tasks.Jar>("jvmJar") {
    manifest {
        attributes["Implementation-Version"] = (findProperty("appVersion") as String?) ?: "2.3.3"
    }
}

// The desktop video player's library, for the system this runs on, from the release named in
// gradle/player-libs.properties. It ends up in build/player-libs/<system>/, the layout Compose wants
// for files that go into the app. -PplayerLibs=<folder> takes the library from a folder instead.
abstract class FetchPlayerLibs : DefaultTask() {
    @get:Input abstract val system: Property<String>
    @get:Input abstract val release: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Input @get:Optional abstract val from: Property<String>
    @get:Internal abstract val downloads: DirectoryProperty
    @get:OutputDirectory abstract val folder: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations
    @get:Inject abstract val archives: ArchiveOperations

    @TaskAction
    fun fetch() {
        val source: Any = from.orNull ?: archives.zipTree(download())
        files.sync {
            from(source) { into(system.get()) }
            into(folder)
        }
    }

    private fun download(): File {
        val name = "libmpv-${system.get()}.zip"
        val file = downloads.get().file("${release.get()}/$name").asFile
        if (!file.isFile || hash(file) != sha256.get()) {
            file.parentFile.mkdirs()
            val part = File.createTempFile(name, ".part", file.parentFile)
            try {
                URI("https://github.com/Hyperdsk/hyper-stream/releases/download/${release.get()}/$name").toURL().openStream().use { input ->
                    part.outputStream().use { input.copyTo(it) }
                }
                // Never use a file that isn't the one this was made with
                val got = hash(part)
                if (got != sha256.get()) throw GradleException("$name isn't the expected file: its SHA-256 is $got, wanted ${sha256.get()}")
                part.copyTo(file, overwrite = true)
            } finally {
                part.delete()
            }
        }
        return file
    }

    private fun hash(file: File) =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}

val playerLibs = Properties().apply { rootProject.file("gradle/player-libs.properties").inputStream().use { load(it) } }
val playerSystem = run {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch") in setOf("aarch64", "arm64")
    (if (os.startsWith("mac")) "macos" else if (os.startsWith("win")) "windows" else "linux") + if (arm) "-arm64" else "-x64"
}
val fetchPlayerLibs by tasks.registering(FetchPlayerLibs::class) {
    system = playerSystem
    release = playerLibs.getProperty("release")
    sha256 = playerLibs.getProperty(playerSystem) ?: ""
    from = providers.gradleProperty("playerLibs")
    // Outside the project, so a clean build doesn't download it again
    downloads = gradle.gradleUserHomeDir.resolve("caches/hyperstream-player")
    folder = layout.buildDirectory.dir("player-libs")
}

// The extension compatibility sweep reads this folder, so a different folder means a new run
tasks.withType<Test>().configureEach {
    inputs.property("csCompatDir", providers.environmentVariable("CS_COMPAT_DIR").orElse(""))
    // The compatibility sweep loads many extensions in one JVM
    maxHeapSize = providers.environmentVariable("CS_TEST_HEAP").orElse("2g").get()
    // Tests never touch the real app's data (library, settings, sync sign-in): the data folder is
    // chosen once per test run, so a test that reads a store before picking its own folder still
    // lands here rather than in the real data folder
    val testData = layout.buildDirectory.dir("test-data").get().asFile
    doFirst { testData.deleteRecursively(); testData.mkdirs() }
    systemProperty("cloudstream.dataDir", testData.path)
    inputs.files(fetchPlayerLibs)
    systemProperty("hyperstream.player.dir", layout.buildDirectory.dir("player-libs/$playerSystem").get().asFile.path)
}

// Index of the Android app's own classes (parent class, interface or not), read from its sources.
// Extensions reference app-only classes; their desktop placeholders use this so that, for example,
// a placeholder AniListApi is still a SyncAPI and casts between them work.
val generateAppClassIndex by tasks.registering {
    val sources = rootProject.fileTree("app/src/main/java") { include("**/*.kt") }
    val output = layout.buildDirectory.dir("generated/appClassIndex")
    inputs.files(sources)
    outputs.dir(output)
    doLast {
        // Possessive (++), as going back over long constructors overflowed the stack on some machines
        val header = Regex(
            """^(?:public |internal )?(?:abstract |open |sealed |data |enum |annotation |value |fun )*(class|interface|object)\s+(\w+)(?:<[^>{]*>)?""" +
                """(?:\s*(?:private |internal |public |protected )?(?:@\w+\s*)*(?:constructor)?\s*\((?:[^()]++|\([^()]*+\))*+\))?(?:\s*:\s*([^{\n]+))?""",
            RegexOption.MULTILINE,
        )
        val lines = sortedSetOf<String>()
        sources.forEach { file ->
            val text = file.readText()
            val pkg = Regex("""^package\s+([\w.]+)""", RegexOption.MULTILINE).find(text)?.groupValues?.get(1) ?: return@forEach
            val imports = Regex("""^import\s+([\w.]+)(?:\s+as\s+\w+)?""", RegexOption.MULTILINE).findAll(text)
                .map { it.groupValues[1] }.associateBy { it.substringAfterLast('.') }
            fun resolve(simple: String) = (imports[simple] ?: "$pkg.$simple").replace('.', '/')
            header.findAll(text).forEach { m ->
                val (kind, name, supers) = m.destructured
                val self = "$pkg.$name".replace('.', '/')
                val type = if (kind == "interface") "interface" else "class"
                val first = supers.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() }
                if (first == null) {
                    lines += "$self - $type"
                    return@forEach
                }
                val isClassParent = first.contains('(')
                val parentName = first.substringBefore('(').substringBefore('<').trim()
                if (parentName.isEmpty() || parentName.contains('.')) {
                    lines += "$self - $type"
                    return@forEach
                }
                // Only a call like Parent() makes it the superclass; otherwise it implements an interface
                lines += if (kind != "interface" && isClassParent) "$self ${resolve(parentName)} $type" else "$self - $type"
            }
        }
        val dir = output.get().asFile.apply { mkdirs() }
        File(dir, "app-class-index.txt").writeText(lines.joinToString("\n"))
    }
}
kotlin.sourceSets.named("jvmMain") { resources.srcDir(generateAppClassIndex) }
