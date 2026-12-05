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
        // sherpa-onnx publishes the Android AAR (native keyword spotter) here.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "KAI"
include(":app")

// Nested desktop-mobile-assistant/android_companion is a separate Android project
// shipped for reference/porting only. Never include it as a Gradle subproject —
// doing so would collide with :app and pick up a second applicationId.
val nestedCompanion = file("desktop-mobile-assistant/android_companion")
if (nestedCompanion.exists()) {
    // Explicitly keep Gradle from auto-discovering the nested settings.gradle.kts.
    // Do not call include() for any path under desktop-mobile-assistant/.
}
