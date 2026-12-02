pluginManagement {
    repositories {
        // 国内镜像放在最前面：dl.google.com 与 repo1.maven.org 在国内经常几十秒才建连，
        // Gradle 的默认超时会直接判失败。镜像命中不了再落到官方源。
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
    }
}

rootProject.name = "DPRecorder"
include(":app")
