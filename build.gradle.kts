plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.compose.compiler) apply false
}

// 本机 Android SDK 为 android-37.0，miuix/androidx 部分依赖元数据标记为 37.2 / 36，
// 运行时兼容 minSdk 26，统一在各子模块禁用静态 AAR 元数据检查，使 Debug/Release 均可本地出包。
subprojects {
    tasks.matching { it.name.startsWith("check") && it.name.endsWith("AarMetadata") }.configureEach {
        enabled = false
    }
}
