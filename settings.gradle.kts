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
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "FlockYou"
include(":app")
// Java bridge to the LiteRT-LM runtime (.litertlm models); see its build file
include(":litertlm-bridge")
// Baseline Profile generator and Macrobenchmarks (sideload flavor only; needs a device to run)
include(":baselineprofile")
