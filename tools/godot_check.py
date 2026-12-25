#!/usr/bin/env python3
"""Tells whether a Godot game could run on Godot's own Android player, from the game's files.

    python tools/godot_check.py <a .pck, an .exe with one inside, or a folder with games> [...] [--json]

A Godot game is a pack (.pck) that Godot's player opens, and the player exists for Android. For each game: the Godot version (the player has to
match it), whether the pack or its scripts are encrypted (then it's left alone), and the add-ons with native code, which need an Android
version of their own. The library files beside the pack also show a Steam build of Godot, whose Steam functions the plain player doesn't have.

Only reads the files. Standard library only. Only playing a game shows whether it works.
"""
import argparse, collections, json, pathlib, struct, sys

ENCRYPTED, RELATIVE = 1, 2


def pack_start(f, size):
    """Where the pack starts: at 0 in a .pck, or near the end of a program that has one inside."""
    f.seek(0)
    if f.read(4) == b"GDPC":
        return 0
    if size < 12:
        return None
    f.seek(size - 12)
    length, magic = struct.unpack("<Q4s", f.read(12))
    start = size - 12 - length
    if magic != b"GDPC" or start < 0:
        return None
    f.seek(start)
    return start if f.read(4) == b"GDPC" else None


def read(path):
    size = path.stat().st_size
    with open(path, "rb") as f:
        def take(fmt):
            n = struct.calcsize(fmt)
            b = f.read(n)
            if len(b) != n:
                raise ValueError("cut off")
            return struct.unpack(fmt, b)

        start = pack_start(f, size)
        if start is None:
            return None
        fmt, major, minor, patch = take("<4I")
        if not 1 <= fmt <= 4:
            raise ValueError(f"pack format {fmt} isn't known")
        flags = take("<IQ")[0] if fmt >= 2 else 0
        table = take("<Q")[0] if fmt >= 3 else 0
        f.read(64)
        if table:
            f.seek(start + table)
        names = []
        if not flags & ENCRYPTED:
            count, = take("<I")
            if count > 1_000_000:
                raise ValueError("unreadable list")
            for _ in range(count):
                length, = take("<I")
                if length > 65536:
                    raise ValueError("unreadable name")
                names.append(f.read(length).rstrip(b"\0").decode("utf8", "replace").removeprefix("res://"))
                f.read(36 if fmt >= 2 else 32)
    kinds = collections.Counter(n.rsplit(".", 1)[-1].lower() for n in names)
    return {
        "file": str(path),
        "godot": f"{major}.{minor}.{patch}",
        "format": fmt,
        "files": len(names),
        "encrypted": "pack" if flags & ENCRYPTED else "scripts" if kinds["gde"] else None,
        "csharp": any(p.is_dir() and p.name.startswith("data_") for p in path.parent.iterdir()) or kinds["cs"] > 1,
        "nativeAddons": sorted(n for n in names if n.endswith((".gdextension", ".gdnlib"))),
        "librariesBeside": sorted(p.name for p in path.parent.iterdir() if p.suffix.lower() in (".dll", ".so")),
    }


def main():
    p = argparse.ArgumentParser()
    p.add_argument("paths", nargs="+", type=pathlib.Path)
    p.add_argument("--json", action="store_true")
    a = p.parse_args()
    files = [f for q in a.paths for f in ([q] if q.is_file() else sorted(
        x for depth in ("*", "*/*", "*/*/*") for x in q.glob(depth) if x.suffix.lower() in (".pck", ".exe", ".x86_64") and x.is_file()))]
    results = []
    for f in files:
        try:
            r = read(f)
        except (ValueError, struct.error, OSError) as e:
            print(f"{f}: {e}", file=sys.stderr)
            continue
        if r is None:
            continue
        results.append(r)
        if not a.json:
            print(f"{f.parent.name}/{f.name}: Godot {r['godot']}, {r['files']} files" + (", C#" if r["csharp"] else ""))
            if r["encrypted"]:
                print(f"  its {r['encrypted']} is encrypted: not possible" if r["encrypted"] == "pack" else "  its scripts are encrypted: not possible")
            if r["nativeAddons"]:
                print("  add-ons with native code: " + ", ".join(r["nativeAddons"]))
            if r["librariesBeside"]:
                print("  libraries beside it: " + ", ".join(r["librariesBeside"]))
    if a.json:
        print(json.dumps(results, indent=1, ensure_ascii=False))


if __name__ == "__main__":
    main()
