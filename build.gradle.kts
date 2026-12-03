import org.jetbrains.compose.desktop.application.dsl.TargetFormat
plugins {
    kotlin("jvm") version "2.1.20"
    kotlin("plugin.serialization") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
    id("org.jetbrains.compose") version "1.8.2"
}
version = file("version.txt").readText().trim().also { require(it.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("net.java.dev.jna:jna-platform:5.16.0")
    implementation("com.formdev:flatlaf:3.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
    testImplementation(kotlin("test-junit"))
    testImplementation(compose.desktop.uiTestJUnit4)
}
// The publisher fingerprint is public, but must be embedded at build time.
val publisherPin = providers.environmentVariable("LISTAMIA_WINDOWS_CERT_SHA256").orElse("")
tasks.processResources {
    from(project.file("version.txt")) { rename { "listamia-version.txt" } }
    inputs.property("publisherPin", publisherPin)
    filesMatching("update-publisher.sha256") {
        filter { line: String -> line.replace("UNCONFIGURED", publisherPin.get().trim().uppercase()) }
    }
}
compose.desktop {
    application {
        mainClass = "com.listamia.app.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "Listamia"
            // Windows installer version must increase even between candidates.
            packageVersion = project.version.toString()
            description = "Listamia personal diary"
            vendor = "Listamia"
            modules("java.sql", "java.logging", "java.naming", "jdk.unsupported", "jdk.localedata", "jdk.crypto.ec")
            windows {
                iconFile.set(project.file("assets/listamia.ico"))
                menuGroup = "Listamia"
                shortcut = true
                perUserInstall = true
                dirChooser = true
                upgradeUuid = "a9152aa0-5878-47d1-9799-72c1c06ff90a"
            }
        }
    }
}
