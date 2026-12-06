import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    androidLibrary {
        namespace = "io.glimpse.composeapp"
        compileSdk = 37
        minSdk = 26
        androidResources.enable = true
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    sourceSets {
        val desktopMain by getting

        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.network)
            api(projects.core.media)
            api(projects.core.database)
            api(projects.extractor.api)
            api(projects.extractor.douyin)
            api(projects.extractor.x)

            api(compose.runtime)
            api(compose.foundation)
            api(compose.ui)
            implementation(compose.components.resources)

            api(libs.miuix.ui)
            api(libs.miuix.glass)
            api(libs.miuix.blur)
            implementation(libs.miuix.preference)
            implementation(libs.miuix.squircle)
            implementation(libs.coil3.compose)
            implementation(libs.coil3.network.ktor3)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }

        desktopMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
        }

        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

compose.desktop {
    application {
        mainClass = "io.glimpse.app.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Glimpse"
            packageVersion = "1.2.0"
            description = "微澜 Glimpse — 跨平台社交媒体无损媒体提取与下载工具"
            vendor = "Glimpse Contributors"
            includeAllModules = true
            windows {
                iconFile.set(project.file("src/desktopMain/resources/glimpse-icon.ico"))
                dirChooser = true
                perUserInstall = true
                menu = true
                menuGroup = "Glimpse"
                shortcut = true
                upgradeUuid = "b8c4e2f1-6a9d-4c3b-8e7a-2f5d9c1a4b6e"
            }
        }
    }
}
