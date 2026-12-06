rootProject.name = "Glimpse"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
    }
}

include(
    ":core:model",
    ":core:network",
    ":core:media",
    ":core:database",
    ":extractor:api",
    ":extractor:douyin",
    ":extractor:x",
    ":composeApp",
    ":androidApp"
)
