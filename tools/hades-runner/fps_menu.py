"""Assemble fps_menu.S into fps_menu_blob.h. With --check, only compare the two."""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile

parser = argparse.ArgumentParser()
parser.add_argument("ndk_bin", type=Path, help="NDK folder with clang and llvm-objcopy")
parser.add_argument("--check", action="store_true")
args = parser.parse_args()
here = Path(__file__).parent
header = here / "fps_menu_blob.h"

with tempfile.TemporaryDirectory() as scratch:
    obj, out = Path(scratch) / "fps.o", Path(scratch) / "fps.bin"
    subprocess.run([args.ndk_bin / "clang", "--target=x86_64-linux-gnu", "-c", here / "fps_menu.S", "-o", obj], check=True)
    relocations = subprocess.run([args.ndk_bin / "llvm-readelf", "-r", obj], check=True, capture_output=True, text=True).stdout
    if "no relocations" not in relocations:
        parser.error("fps_menu.S refers to something outside itself")
    subprocess.run([args.ndk_bin / "llvm-objcopy", "-O", "binary", "-j", ".text", obj, out], check=True)
    code = out.read_bytes()

if args.check:
    body = header.read_text().split("{", 1)[1]
    old = bytes(int(x, 16) for x in re.findall(r"0x([0-9a-f]{2})", body))
    if old != code:
        at = next((i for i, (a, b) in enumerate(zip(old, code)) if a != b), min(len(old), len(code)))
        parser.exit(1, f"Different from byte {at:#x} ({len(old)} and {len(code)} bytes)\n")
    print(f"Same {len(code)} bytes")
else:
    lines = ["// Made from fps_menu.S by fps_menu.py.", "static const unsigned char fps_menu_blob[] = {"]
    lines += ["    " + " ".join(f"0x{b:02x}," for b in code[i:i + 12]) for i in range(0, len(code), 12)]
    header.write_text("\n".join(lines) + "\n};\n", newline="\n")
