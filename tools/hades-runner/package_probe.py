"""Package the Hades runner or test activity. No game files are put in the APK."""
import argparse
import os
import shutil
from pathlib import Path
from subprocess import run
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument("build", type=Path, help="Android CMake build directory")
parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
parser.add_argument("--tools", default="36.0.0")
parser.add_argument("--ndk", default="28.2.13676358")
parser.add_argument("--assets", type=Path, help="Prepare the optional PortHub runner asset directory")
parser.add_argument("--extra-libs", type=Path, nargs="*", default=[], help="Libraries to add to the standalone debug APK")
parser.add_argument("--properties", type=Path, help="porthub.properties for the standalone debug APK")
args = parser.parse_args()
if not args.sdk:
    parser.error("Set ANDROID_HOME or pass --sdk")
args.sdk = args.sdk.resolve()
tools = args.sdk / "build-tools" / args.tools
ndk = args.sdk / "ndk" / args.ndk
host, = (ndk / "toolchains/llvm/prebuilt").glob("*-x86_64")
out = args.build.resolve()
src = Path(__file__).resolve().parent
manifest = (src / "runner" if args.assets else src) / "AndroidManifest.xml"
resources = out / "runner-res.zip"


def execute(*cmd):
    run(cmd, cwd=out, check=True)


execute(host / "bin/llvm-strip", "-o", "probe.so", "libhadesprobe.so")
android = args.sdk / "platforms/android-36/android.jar"
classes = out / "classes"
classes.mkdir(exist_ok=True)
touch_dir = src.parent / "bridge/touch/dev/porthub/touch"
touch_extra = touch_dir / "VirtualXboxPad.java"
execute("javac", "--release", "11", "-encoding", "UTF-8", "-classpath", android, "-d", classes,
        *([touch_extra] if touch_extra.is_file() else []),
        src / "GameActivity.java", src / "SetupActivity.java", src / "DriverStart.java", src / "installer/GameFiles.java",
        src / "SaveProvider.java", src / "installer/SaveFiles.java",
        src.parent / "bridge/java/dev/porthub/bridge/BridgeProvider.java",
        src.parent / "bridge/java/dev/porthub/bridge/Starts.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchControl.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchProfile.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchSettings.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchStore.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchEngine.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchEdit.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchView.java",
        src.parent / "bridge/touch/dev/porthub/touch/TouchOverlay.java",
        *(src.parent / "unity-runner/template/java/org/fmod").glob("*.java"))
execute("java", "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--lib", android,
        "--min-api", "30", "--output", out, *classes.rglob("*.class"))
if args.assets:
    if resources.exists():
        resources.unlink()
    execute(tools / "aapt2", "compile", "--dir", src / "runner/res", "-o", resources)
    execute(tools / "aapt2", "link", "-I", args.sdk / "platforms/android-36/android.jar",
            "--manifest", manifest, "-o", "unsigned.apk", resources)
else:
    execute(tools / "aapt2", "link", "-I", args.sdk / "platforms/android-36/android.jar",
            "--manifest", manifest, "-o", "unsigned.apk")
with ZipFile(out / "unsigned.apk", "a") as apk:
    apk.write(out / "classes.dex", "classes.dex")
    apk.write(out / "stub-x64", "assets/stub-x64")
    apk.write(src / "Box64-LICENSE.txt", "assets/Box64-LICENSE.txt")
    apk.write(src / "WIDESCREEN-LICENSES.txt", "assets/WIDESCREEN-LICENSES.txt")
    apk.write(out / "probe.so", "lib/arm64-v8a/libhadesprobe.so")
    if not args.assets:
        # Sin los hooks de AdrenoTools el driver personalizado no carga en el probe standalone.
        extra = list(args.extra_libs)
        jni = src.parent.parent / "app/src/main/jniLibs/arm64-v8a"
        for hook in ("libhook_impl.so", "libmain_hook.so"):
            p = jni / hook
            if p.is_file() and all(q.name != hook for q in extra):
                extra.append(p)
            elif not p.is_file():
                print("warning: falta %s; el driver personalizado no cargara en el probe" % p)
        for lib in extra:
            apk.write(lib, "lib/arm64-v8a/" + lib.name)
        if args.properties:
            apk.write(args.properties, "assets/porthub.properties")
execute(tools / "zipalign", "-f", "4", "unsigned.apk", "aligned.apk")
if args.assets:
    target = args.assets.resolve() / "hades"
    target.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(out / "aligned.apk", target / "runner.apk")
    shutil.copyfile(src / "recipe.json", target / "recipe.json")
    raise SystemExit(0)
if not (out / "probe.jks").exists():
    execute("keytool", "-genkeypair", "-keystore", "probe.jks", "-storepass", "android",
            "-keypass", "android", "-alias", "debug", "-keyalg", "RSA",
            "-dname", "CN=PortHub Test", "-validity", "90")
execute("java", "-jar", tools / "lib/apksigner.jar", "sign", "--ks", "probe.jks",
        "--ks-pass", "pass:android", "--out", "hades-probe.apk", "aligned.apk")
