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
rootProject.name = "PortHub"
include(":app")
// Template APK for games run on Unity's Android player (see tools/unity-runner/template).
include(":unity-template", ":unity-template-stubs")
project(":unity-template").projectDir = file("tools/unity-runner/template")
project(":unity-template-stubs").projectDir = file("tools/unity-runner/template/stubs")
// Template APK for a home-screen app per game played in a shared runner (see tools/home-app/template).
include(":home-template")
project(":home-template").projectDir = file("tools/home-app/template")
// Template APK for games run by the macOS runner (see tools/macos-runner/template).
include(":macos-template")
project(":macos-template").projectDir = file("tools/macos-runner/template")
// Template APK for Keep Driving run by PortHub's Box64 + DXVK runner (see tools/keepdriving-runner/template).
include(":keepdriving-template")
project(":keepdriving-template").projectDir = file("tools/keepdriving-runner/template")
// Template APK for Into the Breach run by PortHub's Box64 + SDL2/gl4es/FMOD runner (see tools/itb-runner/template).
include(":itb-template")
project(":itb-template").projectDir = file("tools/itb-runner/template")
// Template APK for Godot games (see tools/godot-runner/template).
include(":godot-template")
project(":godot-template").projectDir = file("tools/godot-runner/template")
