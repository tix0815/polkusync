import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signatur der Release-Fassung. Schlüssel und Kennwort liegen außerhalb des Repositorys:
// eine Datei mit storeFile, storePassword, keyAlias und keyPassword, zu finden über die
// Umgebungsvariable POLKUSYNC_SIGNING oder unter ~/.android/polkusync-release.properties.
// Fehlt sie, entsteht die Release-Fassung unsigniert; die Debug-Fassung baut immer.
val releaseSigning = Properties().apply {
    val source = File(System.getenv("POLKUSYNC_SIGNING") ?: "${System.getProperty("user.home")}/.android/polkusync-release.properties")
    if (source.isFile) source.inputStream().use { load(it) }
}

android {
    namespace = "polkusync.app"
    // Die Compose-Bibliotheken verlangen mindestens API-Stand 37.1.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "local.polkusync.export"
        minSdk = 33 // Bluetooth-API mit Wert im Callback, keine Standort-Berechtigung nötig
        targetSdk = 36
        versionCode = 5
        versionName = "0.4.1"
    }

    signingConfigs {
        if (releaseSigning.getProperty("storeFile") != null) {
            create("release") {
                storeFile = File(releaseSigning.getProperty("storeFile"))
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Ohne Verkleinerung: dieselben Klassen wie in der an der Uhr geprüften Debug-Fassung.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
        )
    }
}

dependencies {
    implementation(project(":core"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    // Zeitplan und Netzbedingungen des Backups (BackupWork.kt).
    implementation("androidx.work:work-runtime:2.12.0")
}
