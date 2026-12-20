#!/usr/bin/env python3
"""Package the Keep Driving probe APK (developer test). No game files are bundled."""
import argparse, os, shutil
from pathlib import Path
from subprocess import run
from zipfile import ZipFile, ZIP_DEFLATED

parser = argparse.ArgumentParser()
parser.add_argument("build", type=Path, help="Android CMake build directory")
parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
parser.add_argument("--tools", default="36.0.0")
parser.add_argument("--ndk", default="27.2.12479018")
parser.add_argument("--dxvk", type=Path, default=os.environ.get("KD_DXVK_DIR"),
                    help="directory with DXVK x64 dxgi.dll and d3d11.dll")
parser.add_argument("--driver", type=Path, default=os.environ.get("KD_DRIVER_DIR"),
                    help="AdrenoTools driver directory (vulkan.radeon.so, meta.json)")
parser.add_argument("--portlib", type=Path,
                    default=Path("/home/santiago/Proyectos/PortHub/app/src/main/jniLibs/arm64-v8a"),
                    help="PortHub arm64 jniLibs directory with libporthub_vkproxy and hooks")
args = parser.parse_args()
if not args.sdk:
    parser.error("Set ANDROID_HOME or pass --sdk")
args.sdk = args.sdk.resolve()
tools = args.sdk / "build-tools" / args.tools
ndk = args.sdk / "ndk" / args.ndk
host, = (ndk / "toolchains/llvm/prebuilt").glob("*-x86_64")
out = args.build.resolve()
src = Path(__file__).resolve().parent
android = args.sdk / "platforms/android-36/android.jar"


def execute(*cmd):
    print("+", " ".join(map(str, cmd)))
    run(cmd, cwd=out, check=True)


execute(host / "bin/llvm-strip", "-o", "probe.so", "libkdprobe.so")
execute(host / "bin/llvm-strip", "-o", "vkloader.so", "libkdvkloader.so")
execute(host / "bin/llvm-strip", "-o", "vulkan-stripped.so", "libvulkan.so")
classes = out / "classes"
classes.mkdir(exist_ok=True)
execute("javac", "--release", "11", "-encoding", "UTF-8", "-classpath", android, "-d", classes,
        src / "GameActivity.java")
execute("java", "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--lib", android,
        "--min-api", "31", "--output", out, *classes.rglob("*.class"))
execute(tools / "aapt2", "link", "-I", android,
        "--manifest", src / "AndroidManifest.xml", "-o", "unsigned.apk")
with ZipFile(out / "unsigned.apk", "a") as apk:
    apk.write(out / "classes.dex", "classes.dex", compress_type=ZIP_DEFLATED)
    apk.write(out / "stub-x64", "assets/stub-x64", compress_type=ZIP_DEFLATED)
    apk.write(src / "Box64-LICENSE.txt", "assets/Box64-LICENSE.txt", compress_type=ZIP_DEFLATED)
    apk.write(out / "probe.so", "lib/arm64-v8a/libkdprobe.so", compress_type=ZIP_DEFLATED)
    apk.write(out / "vkloader.so", "lib/arm64-v8a/libkdvkloader.so", compress_type=ZIP_DEFLATED)
    apk.write(out / "vulkan-stripped.so", "lib/arm64-v8a/libvulkan.so", compress_type=ZIP_DEFLATED)
    if args.dxvk:
        for name in ("dxgi.dll", "d3d11.dll"):
            apk.write(args.dxvk / name, "assets/dxvk/" + name, compress_type=ZIP_DEFLATED)
        license_file = args.dxvk / "LICENSE"
        if license_file.is_file():
            apk.write(license_file, "assets/dxvk/LICENSE.txt", compress_type=ZIP_DEFLATED)
    if args.portlib:
        for name in ("libhook_impl.so", "libmain_hook.so"):
            p = args.portlib / name
            if p.is_file():
                apk.write(p, "lib/arm64-v8a/" + name, compress_type=ZIP_DEFLATED)
    if args.driver:
        for name in ("vulkan.radeon.so", "meta.json", "NOTICE.txt"):
            p = args.driver / name
            if p.is_file():
                apk.write(p, "assets/driver/" + name, compress_type=ZIP_DEFLATED)
execute(tools / "zipalign", "-f", "4", "unsigned.apk", "aligned.apk")
if not (out / "kdprobe.jks").exists():
    execute("keytool", "-genkeypair", "-keystore", "kdprobe.jks", "-storepass", "android",
            "-keypass", "android", "-alias", "debug", "-keyalg", "RSA",
            "-dname", "CN=PortHub Test", "-validity", "90")
execute("java", "-jar", tools / "lib/apksigner.jar", "sign", "--ks", "kdprobe.jks",
        "--ks-pass", "pass:android", "--out", "kdprobe.apk", "aligned.apk")
print("APK:", out / "kdprobe.apk")
