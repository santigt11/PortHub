// PortHub's template APK for Into the Breach run by its Box64 + SDL2/gl4es/FMOD runner. PortHub ships it in its
// assets (itb/itb-template.apk); ItbBuilder adds the runner libraries, FMOD, x64 libs, the game's package name and
// title, and signs it.
plugins { id("com.android.application") }
android {
    namespace = "dev.porthub.itbprobe"
    compileSdk = 36
    defaultConfig {
        // Placeholder, replaced per game (ItbBuilder.TEMPLATE_PACKAGE).
        applicationId = "dev.porthub.intothebreach.template"
        minSdk = 31
        // Up to 28 so READ/WRITE_EXTERNAL_STORAGE still reach Internal storage/PortHub/Into the Breach.
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"
    }
    sourceSets["main"].apply {
        manifest.srcFile("AndroidManifest.xml")
        java.srcDirs("java", "../../bridge/java", "../../bridge/touch")
        res.srcDirs("res")
    }
    buildTypes { getByName("release") { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
}
