pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Lets Gradle find a JDK 17 toolchain automatically when JAVA_HOME is not set.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Hosts the Xposed API artifact (compile-only; nothing from it is packaged).
        maven("https://api.xposed.info/")
    }
}

rootProject.name = "FreezerX"

include(":app", ":common", ":engine", ":xposed", ":kernel")
