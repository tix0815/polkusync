import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    // SFTP für das Backup (Sftp.kt): reines Java, BSD-Lizenz.
    implementation("com.github.mwiede:jsch:2.28.10")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // Die Tests lesen die Rohdaten und die Python-Exporte des Repos (captures/, exports/).
    val repo = rootDir.parentFile.absolutePath
    systemProperty("polkusync.repo", repo)
    // Nur für den Test gegen einen echten SFTP-Server (BackupTest.kt).
    providers.environmentVariable("POLKUSYNC_SFTP").orNull?.let { systemProperty("polkusync.sftp", it) }
    inputs.dir("$repo/captures").optional()
    inputs.dir("$repo/exports").optional()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}
