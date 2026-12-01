import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
}

fun contactUrl(): String {
    val fromGradle = providers.gradleProperty("archivegate.contactUrl").orNull
    val fromLocal = rootProject.file("local.properties").takeIf { it.isFile }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }.getProperty("archivegate.contactUrl")
    }
    val url = (fromGradle ?: fromLocal).orEmpty().trim()
    require(url.isEmpty() || url.matches(Regex("""https://[^\s"\\]+"""))) {
        "archivegate.contactUrl muss eine https-URL ohne Leerzeichen/Anführungszeichen sein: '$url'"
    }
    if (url.isEmpty()) {
        logger.warn("w: archivegate.contactUrl fehlt – Wikidata/Wikipedia blockieren die App dann (HTTP 403). Siehe README.")
    }
    return url
}

android {
    namespace = "de.archivegate"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "de.archivegate"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Nur 64-Bit-ARM: GeckoView bringt ~80 MB native Libs pro ABI mit.
        ndk { abiFilters += "arm64-v8a" }

        // Kontakt-URL für den User-Agent (Wikimedia-Policy). Quelle: gradle.properties,
        // ~/.gradle/gradle.properties oder local.properties – nie hart im Code.
        buildConfigField("String", "CONTACT_URL", "\"${contactUrl()}\"")
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    androidResources {
        // Standardmuster ohne "<dir>_*": WebExtensions brauchen ihren Ordner "_locales"
        // (ohne ihn gilt uBlock Origin als ungültig und wird nicht geladen).
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~"
    }
    packaging {
        // GeckoView-.so komprimiert ablegen: ~60 % kleinere APK für Sideload/Download.
        // Preis: Android entpackt die Libs bei der Installation (mehr Speicher, minimal längere Installation).
        jniLibs { useLegacyPackaging = true }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

// --- uBlock Origin (GPL-3.0) als eingebaute Erweiterung ---------------------------------
// Offizielles Release von github.com/gorhill/uBlock, Version und SHA-256 gepinnt. Der uBO-Code
// bleibt unverändert; gepatcht wird nur die Listen-Registry (assets/assets.json), siehe unten.
val ublockVersion = "1.77.4"
val ublockSha256 = "5ffd52b863d5a02a639423e90252f7a7f8866c5599e360970f4d1f69dfc4b74a"

abstract class PrepareUblockTask : DefaultTask() {
    @get:Input abstract val version: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:InputFile abstract val customFilters: RegularFileProperty
    @get:Internal abstract val cacheDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val xpi = fetchVerified()
        val target = outputDir.get().asFile.resolve("extensions/ublock")
        target.deleteRecursively()
        unzip(xpi, target)
        patchRegistry(target.resolve("assets/assets.json"))
        customFilters.get().asFile.copyTo(target.resolve(CUSTOM_PATH), overwrite = true)
    }

    private fun fetchVerified(): File {
        val name = "uBlock0_${version.get()}.firefox.signed.xpi"
        val file = cacheDir.get().asFile.apply { mkdirs() }.resolve(name)
        if (file.isFile && sha(file) == sha256.get()) return file
        val url = "https://github.com/gorhill/uBlock/releases/download/${version.get()}/$name"
        logger.lifecycle("Lade uBlock Origin ${version.get()} …")
        val tmp = File(file.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val actual = sha(tmp)
        if (actual != sha256.get()) {
            tmp.delete()
            throw GradleException("uBlock-Origin-Download: SHA-256 stimmt nicht ($actual) – Abbruch")
        }
        tmp.renameTo(file)
        return file
    }

    private fun unzip(zip: File, target: File) {
        val root = target.canonicalFile
        ZipFile(zip).use { z ->
            z.entries().asSequence().filterNot { it.name.startsWith("META-INF/") }.forEach { e ->
                val out = File(root, e.name).canonicalFile
                // Zip-Slip-Schutz: nichts außerhalb des Zielordners schreiben.
                require(out.path.startsWith(root.path + File.separator)) { "Unzulässiger Pfad im Archiv: ${e.name}" }
                if (e.isDirectory) out.mkdirs()
                else {
                    out.parentFile.mkdirs()
                    z.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it) } }
                }
            }
        }
    }

    /**
     * - EasyList Germany immer aktiv (uBO aktiviert sie sonst nur bei deutscher Browsersprache).
     * - Eigene Liste gegen Fake-Download-Buttons, standardmäßig aktiv, nur lokal.
     * - Registry nicht aus dem Netz ersetzen – sonst fiele die eigene Liste wieder heraus.
     *   Die Filterlisten selbst aktualisiert uBO weiterhin aus dem Netz.
     */
    @Suppress("UNCHECKED_CAST")
    private fun patchRegistry(file: File) {
        val registry = groovy.json.JsonSlurper().parse(file) as MutableMap<String, Any?>
        (registry.getValue("assets.json") as MutableMap<String, Any?>).apply {
            put("contentURL", listOf("assets/assets.json"))
            remove("cdnURLs")
        }
        (registry["DEU-0"] as? MutableMap<String, Any?> ?: throw GradleException("EasyList Germany (DEU-0) fehlt in uBO"))
            .put("off", false)
        registry["archivegate-0"] = linkedMapOf(
            "content" to "filters",
            "group" to "ads",
            "title" to "ArchiveGate – Fake-Download-Buttons",
            "contentURL" to listOf(CUSTOM_PATH),
        )
        file.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(registry)))
    }

    private fun sha(f: File): String = MessageDigest.getInstance("SHA-256")
        .digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val CUSTOM_PATH = "assets/archivegate/fake-download-buttons.txt"
    }
}

val prepareUblock = tasks.register<PrepareUblockTask>("prepareUblock") {
    version.set(ublockVersion)
    sha256.set(ublockSha256)
    customFilters.set(layout.projectDirectory.file("blocker/fake-download-buttons.txt"))
    cacheDir.set(File(gradle.gradleUserHomeDir, "caches/archivegate-ublock"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(prepareUblock, PrepareUblockTask::outputDir)
    }
}

dependencies {
    implementation(project(":core"))

    // Compose / AndroidX
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)

    // DI
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.hilt.viewmodel.compose)
    ksp(libs.androidx.hilt.compiler)

    // Persistenz / Hintergrund
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)

    // Browser-Engine
    implementation(libs.geckoview)
    implementation(libs.androidx.documentfile)

    // Netzwerkstufen: Tor (+ Bridges), WireGuard, QR-Import
    implementation(libs.tor.android)
    implementation(libs.jtorctl)
    implementation(libs.iptproxy)
    implementation(libs.wireguard.tunnel)
    implementation(libs.zxing.embedded)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
