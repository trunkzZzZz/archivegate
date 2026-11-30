import java.util.Properties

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
    packaging {
        // GeckoView-.so komprimiert ablegen: ~60 % kleinere APK für Sideload/Download.
        // Preis: Android entpackt die Libs bei der Installation (mehr Speicher, minimal längere Installation).
        jniLibs { useLegacyPackaging = true }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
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
