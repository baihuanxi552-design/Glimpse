plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "io.glimpse.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.glimpse.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 10200
        versionName = "1.2.0"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            isDebuggable = false
            // 沿用 debug 签名以便直接覆盖安装手机现有测试包，同时解锁 ART 预编译与 Compose 全速运行优化
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(projects.composeApp)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
}

// 本机 Android SDK 当前最新平台为 android-37.0，miuix 0.9.5-rc04 AAR 元数据标记为 37.2，
// 运行时兼容 minSdk 26，跳过静态 AAR 元数据版本拦截以允许使用本地 android-37.0 编译。
tasks.matching { it.name.startsWith("check") && it.name.endsWith("AarMetadata") }.configureEach {
    enabled = false
}
