// PortHub's template APK for games run by its Keep Driving (Box64 + DXVK) runner. PortHub ships it in its assets
// (keepdriving/keepdriving-template.apk); on the device KeepDrivingBuilder adds the runner libraries, DXVK, the game's
// package name and title, and signs it.
plugins { id("com.android.application") }
android {
    namespace = "dev.porthub.kdprobe"
    compileSdk = 36
    defaultConfig {
        // Placeholder, replaced per game (KeepDrivingBuilder.TEMPLATE_PACKAGE).
        applicationId = "dev.porthub.keepdriving.template"
        minSdk = 31
        // Up to 28 so READ/WRITE_EXTERNAL_STORAGE still reach Internal storage/PortHub/Keep Driving.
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
