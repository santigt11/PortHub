"""Adds function names and source lines to the native calls in a problem report.

  python tools/symbolize.py report.txt [folder with .debug.so files ...]

Without folders it looks in the runners' out folders. A library only counts if its build id is the one in the report, since
lines from another build would be wrong. Needs the Android NDK (NDK=<folder>).
"""
import glob
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
FRAME = re.compile(r"#\d\d pc ([0-9a-f]+) .*\(BuildId: ([0-9a-f]+)\)")


def tool(name):
    found = glob.glob(os.path.join(os.environ.get("NDK", ""), "toolchains/llvm/prebuilt/*/bin", name + "*"))
    if not found:
        sys.exit("Set NDK to the Android NDK's folder")
    return found[0]


def build_ids(folders):
    ids = {}
    for folder in folders:
        for f in glob.glob(os.path.join(folder, "**", "*.so"), recursive=True):
            notes = subprocess.run([tool("llvm-readelf"), "-n", f], capture_output=True, text=True).stdout
            m = re.search(r"Build ID: ([0-9a-f]+)", notes)
            # The build with symbols, if both are there.
            if m and (m[1] not in ids or f.endswith(".debug.so")):
                ids[m[1]] = f
    return ids


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    ids = build_ids(sys.argv[2:] or glob.glob(os.path.join(HERE, "*", "out")) + glob.glob(os.path.join(HERE, "*", "*", "out")))
    for line in open(sys.argv[1], encoding="utf-8", errors="replace"):
        print(line, end="")
        m = FRAME.search(line)
        if m and m[2] in ids:
            out = subprocess.run([tool("llvm-symbolizer"), "--obj=" + ids[m[2]], "0x" + m[1]], capture_output=True, text=True).stdout.split("\n")
            for name, place in zip(out[::2], out[1::2]):
                if name and name != "??":
                    print(f"        {name} at {place}")


if __name__ == "__main__":
    main()
