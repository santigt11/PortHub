// PortHub's template APK for Godot games: Godot's own Java side and PortHub's helpers. PortHub ships it in its assets
// (godot/godot-<version>.apk); on the device GodotBuilder adds Godot's engine library, the package name, title and icon, and signs it.
plugins { id("com.android.application") }

/** The Java side has to match the engine library, so each Godot version needs a template of its own. Also in app/build.gradle.kts. */
val versions = listOf("4.1.1", "4.2.2", "4.4.1", "4.6.3")
fun flavor(version: String) = "g" + version.replace(".", "")

android {
    namespace = "dev.porthub.godotrunner"
    compileSdk = 36
    defaultConfig {
        // Placeholder, replaced per game (GodotBuilder.TEMPLATE_PACKAGE).
        applicationId = "dev.porthub.godot.template"
        minSdk = 26
        // Up to 28 so READ_EXTERNAL_STORAGE still reads the game's files in PortHub's folder.
        targetSdk = 28
        versionCode = 1
    }
    flavorDimensions += "engine"
    for (v in versions) productFlavors.create(flavor(v)) { dimension = "engine"; versionName = v }
    sourceSets["main"].apply {
        manifest.srcFile("AndroidManifest.xml")
        java.srcDirs("java", "../../bridge/java", "../../bridge/touch")
        res.srcDirs("res")
        assets.srcDirs("assets")
    }
    buildTypes {
        getByName("release") {
            // Leaves out most of AndroidX and Kotlin.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The device downloads the engine itself from Maven Central (GodotSpec.engine).
    packaging { jniLibs.excludes += "**/*.so" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    for (v in versions) add("${flavor(v)}Implementation", "org.godotengine:godot:$v.stable")
    // Godot's activity is built on it, but its library doesn't pass it on.
    implementation("androidx.fragment:fragment:1.3.6")
}
