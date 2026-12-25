import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "dev.porthub"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.porthub"
        minSdk = 26
        targetSdk = 36
        versionCode = 48
        testInstrumentationRunner = "dev.porthub.BridgeCheck"
        versionName = "0.5.1"
        // Where reports go that players choose to send (docs/report-gateway.md). Releases set it, and tools/check_release.py checks that. Empty: PortHub offers no sending.
        buildConfigField("String", "REPORTS_URL", "\"${project.findProperty("porthub.reportsUrl") ?: ""}\"")
        // The Ko-fi page (docs/supporter-preview.md). Empty: PortHub doesn't show one yet.
        buildConfigField("String", "SUPPORT_URL", "\"${project.findProperty("porthub.supportUrl") ?: ""}\"")
        // x86_64 is only for the emulator; -Pporthub.deviceOnly=true leaves it out (a smaller APK for phones).
        ndk {
            abiFilters += if (project.findProperty("porthub.deviceOnly") == "true") listOf("arm64-v8a")
            else listOf("arm64-v8a", "x86_64")
        }
    }

    // The screenshot helpers in androidTest aren't part of the app.
    lint { ignoreTestSources = true }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets.getByName("test").java.srcDirs("../tools/hades-runner/installer", "../tools/bridge/java")
    // The touch controls are drawn by the same code in PortHub's editor and in the games' apps.
    sourceSets.getByName("main").java.srcDir("../tools/bridge/touch")
    // Supply the generated runner and recipe together, without any Steam game files.
    providers.gradleProperty("porthub.hadesAssets").orNull?.let { assetsDir ->
        val root = file(assetsDir)
        require(listOf("runner.apk", "recipe.json").all { root.resolve("hades/$it").isFile }) {
            "Generate the Hades assets with tools/hades-runner/package_probe.py before building."
        }
        listOf("debug", "release").forEach { variant ->
            sourceSets.getByName(variant).apply {
                assets.srcDir(root)
                manifest.srcFile("src/hades/AndroidManifest.xml")
                res.srcDir("src/hades/res")
            }
        }
    }
    packaging {
        // Extract native libs on install: libhactool.so is an executable the .nsp/.xci converter runs.
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += listOf(
                "META-INF/{AL2.0,LGPL2.1}",
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/io.netty.versions.properties",
                "**/*.proto",
            )
        }
    }
}

/** Copies a template APK built by another module into PortHub's assets as [assetPath]. */
abstract class TemplateAsset : DefaultTask() {
    @get:InputFiles abstract val apkDir: DirectoryProperty
    @get:Input abstract val assetPath: Property<String>
    @get:OutputDirectory abstract val outDir: DirectoryProperty
    @TaskAction fun copy() {
        val apk = apkDir.get().asFile.walkTopDown().firstOrNull { it.name.endsWith(".apk") }
            ?: throw GradleException("template APK not built in ${apkDir.get()}")
        val dest = outDir.get().file(assetPath.get()).asFile.apply { parentFile.mkdirs() }
        apk.copyTo(dest, overwrite = true)
    }
}
/** The Unity template (tools/unity-runner/template) as unity/unity-template.apk. */
val unityTemplateAsset = tasks.register<TemplateAsset>("unityTemplateAsset") {
    dependsOn(":unity-template:assembleRelease")
    apkDir.set(project(":unity-template").layout.buildDirectory.dir("outputs/apk/release"))
    assetPath.set("unity/unity-template.apk")
}
/** The home-screen app template (tools/home-app/template) as home/home-template.apk. */
val homeTemplateAsset = tasks.register<TemplateAsset>("homeTemplateAsset") {
    dependsOn(":home-template:assembleRelease")
    apkDir.set(project(":home-template").layout.buildDirectory.dir("outputs/apk/release"))
    assetPath.set("home/home-template.apk")
}
/** The macOS runner's template (tools/macos-runner/template) as macos/macos-template.apk. */
val macosTemplateAsset = tasks.register<TemplateAsset>("macosTemplateAsset") {
    dependsOn(":macos-template:assembleRelease")
    apkDir.set(project(":macos-template").layout.buildDirectory.dir("outputs/apk/release"))
    assetPath.set("macos/macos-template.apk")
}
/** The Keep Driving runner's template (tools/keepdriving-runner/template) as keepdriving/keepdriving-template.apk. */
val keepDrivingTemplateAsset = tasks.register<TemplateAsset>("keepDrivingTemplateAsset") {
    dependsOn(":keepdriving-template:assembleRelease")
    apkDir.set(project(":keepdriving-template").layout.buildDirectory.dir("outputs/apk/release"))
    assetPath.set("keepdriving/keepdriving-template.apk")
}
/** The Into the Breach runner's template (tools/itb-runner/template) as itb/itb-template.apk. */
val itbTemplateAsset = tasks.register<TemplateAsset>("itbTemplateAsset") {
    dependsOn(":itb-template:assembleRelease")
    apkDir.set(project(":itb-template").layout.buildDirectory.dir("outputs/apk/release"))
    assetPath.set("itb/itb-template.apk")
}
/** The Godot runner's template (tools/godot-runner/template) as godot/godot-<version>.apk. */
val godotTemplateAssets = listOf("4.1.1", "4.2.2", "4.4.1", "4.6.3").map { version ->
    val flavor = "g" + version.replace(".", "")
    tasks.register<TemplateAsset>("godotTemplateAsset$flavor") {
        dependsOn(":godot-template:assemble${flavor.replaceFirstChar { it.uppercase() }}Release")
        apkDir.set(project(":godot-template").layout.buildDirectory.dir("outputs/apk/$flavor/release"))
        assetPath.set("godot/godot-$version.apk")
    }

}
/** Sends DepotDownloader's file writes through dev.porthub.steam.SlowCard, which says why. */
abstract class PacedWrites : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className.removePrefix("in.dragonbra.javasteam.depotdownloader.DepotDownloader\$") in
        listOf("downloadSteam3DepotFile\$2", "processFileWrites\$2")

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor {
        val expected = if ("downloadSteam3DepotFile" in classContext.currentClassData.className) 3 else 1
        return object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private var replaced = 0
            private var chunkLists = 0

            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor =
                object : MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                        val paced = (owner == "java/io/RandomAccessFile" && name == "setLength") ||
                            (owner == "okio/FileHandle" && name == "write" && descriptor == "(J[BII)V")
                        // In the first class, the other writes are the few chunks an update can reuse.
                        if (name == "getChunks" && descriptor == "()Ljava/util/List;") {
                            chunkLists++
                            return super.visitMethodInsn(Opcodes.INVOKESTATIC, "dev/porthub/steam/SlowCard", "chunksOf", "(L$owner;)Ljava/util/List;", false)
                        }
                        if (paced && (expected == 1 || name == "setLength")) {
                            replaced++
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "dev/porthub/steam/SlowCard", name, "(L$owner;" + descriptor.drop(1), false)
                        } else super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    }
                }

            override fun visitEnd() {
                check(replaced == expected && (expected == 1 || chunkLists > 0)) { "DepotDownloader changed ($replaced of $expected writes found): see whether PacedWrites still fits" }
                super.visitEnd()
            }
        }
    }
}

/** Makes JavaSteam's DepotManifest.saveToFile write through dev.porthub.steam.ManifestFile, which says why. */
abstract class BufferedManifest : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className == "in.dragonbra.javasteam.types.DepotManifest"

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private var replaced = 0

            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                if (name != "saveToFile") return next
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                        if (name == "serialize" && descriptor == "(Ljava/io/OutputStream;)V") {
                            replaced++
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "dev/porthub/steam/ManifestFile", "write", "(L$owner;Ljava/io/OutputStream;)V", false)
                        } else super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    }
                }
            }

            override fun visitEnd() {
                check(replaced == 1) { "JavaSteam's DepotManifest.saveToFile changed: see whether BufferedManifest is still needed" }
                super.visitEnd()
            }
        }
}

androidComponents {
    onVariants { it.instrumentation.transformClassesWith(BufferedManifest::class.java, InstrumentationScope.ALL) {} }
    onVariants { it.instrumentation.transformClassesWith(PacedWrites::class.java, InstrumentationScope.ALL) {} }
    onVariants { variant ->
        godotTemplateAssets.forEach { variant.sources.assets?.addGeneratedSourceDirectory(it, TemplateAsset::outDir) }
        variant.sources.assets?.addGeneratedSourceDirectory(macosTemplateAsset, TemplateAsset::outDir)
        variant.sources.assets?.addGeneratedSourceDirectory(keepDrivingTemplateAsset, TemplateAsset::outDir)
        variant.sources.assets?.addGeneratedSourceDirectory(itbTemplateAsset, TemplateAsset::outDir)
        variant.sources.assets?.addGeneratedSourceDirectory(unityTemplateAsset, TemplateAsset::outDir)
        variant.sources.assets?.addGeneratedSourceDirectory(homeTemplateAsset, TemplateAsset::outDir)
    }
}

dependencies {
    // Building Unity games on the device (UnityBuilder): d8 turns Unity's player classes into dex, apksig signs.
    implementation("com.android.tools:r8:9.5.34")
    implementation("com.android.tools.build:apksig:9.5.3")
    testImplementation("junit:junit:4.13.2")
    // Steam (login, PICS, depot downloads)
    implementation("in.dragonbra:javasteam:1.8.0")
    implementation("in.dragonbra:javasteam-depotdownloader:1.8.0")
    // JavaSteam declares these as runtime-only or expects the app to supply them
    implementation("com.google.protobuf:protobuf-java:4.31.1")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.luben:zstd-jni:1.5.7-4@aar")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    implementation(platform("androidx.compose:compose-bom:2025.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("io.coil-kt:coil-compose:2.7.0")
}

// The unit tests read these files themselves, so Gradle has to be told: without this it skips the tests when only a
// recipe changed.
tasks.withType<Test>().configureEach {
    inputs.files(fileTree("src/main/assets") { include("*.json") }, "../tools/hades-runner/recipe.json")
        .withPropertyName("recipes").withPathSensitivity(PathSensitivity.RELATIVE)
}
