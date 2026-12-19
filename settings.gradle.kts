// Gradle 设置：让 Android Studio / 命令行可直接打开并构建本工程
// （不依赖 Gradle 也能用 tools/build.sh 手工出包，两条路径产物等价）
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "CadViewer"
include(":app")
