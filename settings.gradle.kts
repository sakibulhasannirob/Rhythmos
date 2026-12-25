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
        // zemer-cipher (GPL-3.0) is published via JitPack at a pinned commit.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "Rhythmos"
include(":app")
