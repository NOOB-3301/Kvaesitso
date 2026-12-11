import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.plugin.serialization)
}

// Client ID: env SPOTIFY_CLIENT_ID, then gradle property / local.properties "spotify.clientId", else empty.
fun spotifyClientId(): String {
    System.getenv("SPOTIFY_CLIENT_ID")?.takeIf { it.isNotBlank() }?.let { return it.trim() }
    (findProperty("spotify.clientId") as String?)?.takeIf { it.isNotBlank() }?.let { return it.trim() }
    val f = rootProject.file("local.properties")
    if (f.exists()) {
        val props = Properties().apply { f.inputStream().use { load(it) } }
        props.getProperty("spotify.clientId")?.takeIf { it.isNotBlank() }?.let { return it.trim() }
    }
    return ""
}

android {
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"${spotifyClientId()}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }
    namespace = "de.mm20.launcher2.spotify"
}

dependencies {
    implementation(libs.bundles.kotlin)
    implementation(libs.androidx.core)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.browser)

    implementation(libs.bundles.androidx.lifecycle)

    implementation(libs.bundles.ktor)

    implementation(libs.koin.android)

    implementation(project(":core:preferences"))
    implementation(project(":core:base"))
    implementation(project(":core:ktx"))
    implementation(project(":core:crashreporter"))

    testImplementation(libs.junit)
}
