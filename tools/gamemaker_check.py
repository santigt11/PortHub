#!/usr/bin/env python3
"""Tells whether a GameMaker game could run on an open-source runner, from its own data.win.

    python tools/gamemaker_check.py <data.win, or a folder with games> [...] [--runner <Butterscotch source>] [--json]

For each game: the oldest GameMaker it can be from (versions after 2.0 often still write 2.0), its data format, whether the code is bytecode (VM, which a runner can play) or
compiled into the program (YYC, which it can't), and the extensions that come with a native library. With --runner, also the
functions the game's code names that the runner doesn't have, and those it only has as a placeholder: a function that does
nothing and always gives the same answer. Both are hints, not a verdict: the game may never call them, and a function that's
there may still not behave the same. Only playing the game shows that.

Only reads the files. Standard library only.
"""
import argparse, json, pathlib, re, struct, sys

NATIVE = (".dll", ".so", ".dylib")


class Data:
    """A data.win: FORM, then chunks of a four-letter name, a size and contents. Strings are pointed at by their first letter."""

    def __init__(self, path):
        self.f = open(path, "rb")
        self.size = path.stat().st_size
        if self.at(0, 4) != b"FORM":
            raise ValueError("not a GameMaker data file")
        self.chunks, pos, end = {}, 8, min(self.size, 8 + self.int(4))
        while pos + 8 <= end:
            name, size = struct.unpack("<4sI", self.at(pos, 8))
            if not re.fullmatch(rb"[A-Z0-9]{4}", name):
                raise ValueError(f"unreadable at {pos}")
            self.chunks[name.decode()] = (pos + 8, size)
            pos += 8 + size
        if "GEN8" not in self.chunks:
            raise ValueError("no GEN8 part")

    def at(self, pos, size):
        self.f.seek(pos)
        return self.f.read(size)

    def int(self, pos):
        b = self.at(pos, 4)
        return struct.unpack("<I", b)[0] if len(b) == 4 else 0

    def string(self, pointer):
        if not 4 <= pointer < self.size:
            return None
        size = self.int(pointer - 4)
        return self.at(pointer, size).decode("utf8", "replace") if size <= 4096 else None

    def pointers(self, pos):
        count = self.int(pos)
        if count > 100_000:
            raise ValueError("unreadable list")
        return struct.unpack(f"<{count}I", self.at(pos + 4, count * 4))


def extensions(d, fmt):
    """[(extension, [its files], [its functions])]. Newer GameMakers put a version and pointers before the list of files."""
    if d.chunks.get("EXTN", (0, 0))[1] < 4:
        return []
    out = []
    table = d.pointers(d.chunks["EXTN"][0])
    first = table[0] if table else 0
    extra = 0 if fmt < 17 else 3 if d.int(first + 12) == first + 20 else 4 if d.int(first + 16) == first + 24 else 0
    for e in table:
        files = d.int(e + 4 * extra) if extra else e + 12
        listed = d.pointers(files)
        out.append((d.string(d.int(e + 4)), [d.string(d.int(p)) or "" for p in listed],
                    [d.string(d.int(q)) or "" for p in listed for q in d.pointers(p + 16)]))
    return out


def functions(d, fmt):
    start, size = d.chunks.get("FUNC", (0, 0))
    if size < 4:
        return []
    count = size // 12 if fmt <= 14 else d.int(start)
    at = start if fmt <= 14 else start + 4
    raw = d.at(at, min(count * 12, size))
    return [d.string(struct.unpack_from("<I", raw, i)[0]) for i in range(0, len(raw) - 11, 12)]


def scripts(d):
    """The game's own scripts. Before format 17 its code calls them by these names."""
    start, size = d.chunks.get("SCPT", (0, 0))
    return [d.string(d.int(p)) for p in d.pointers(start)] if size >= 4 else []


def read(path):
    d = Data(path)
    g = d.chunks["GEN8"][0]
    fmt = d.at(g + 1, 1)[0]
    version = struct.unpack("<4I", d.at(g + 44, 16)) if fmt > 9 else (1, 0, 0, 0)
    ext = extensions(d, fmt)
    return {
        "file": str(path),
        "title": d.string(d.int(g + 100)) if fmt > 9 else None,
        "version": ".".join(map(str, version)),
        "format": fmt,
        "code": "bytecode" if d.chunks.get("CODE", (0, 0))[1] > 4 else "compiled",
        "native": sorted({f for _, files, _ in ext for f in files if f.lower().endswith(NATIVE)}),
        "extensions": [n for n, _, _ in ext],
        "extensionFunctions": sorted({f for _, _, names in ext for f in names}),
        "functions": sorted({f for f in functions(d, fmt) if f and not f.startswith(("gml_", "@@"))} - set(scripts(d))),
    }


def runner_functions(source):
    """The names a Butterscotch source tree registers, in its functions table or one by one."""
    names = set()
    for f in pathlib.Path(source).glob("src/**/*.c"):
        text = f.read_text(encoding="utf8", errors="replace")
        names |= set(re.findall(r'VM_registerBuiltin\w*\(\s*\w+\s*,\s*"([^"]+)"', text))
        names |= set(re.findall(r'\{\s*"([A-Za-z_@][\w@]*)"\s*,\s*"?\w+"?\s*[,}]', text)) if "VM_registerBuiltin" in text else set()
    return names


def placeholders(source):
    """The names a Butterscotch source tree registers for functions that do nothing."""
    text = "\n".join(f.read_text(encoding="utf8", errors="replace") for f in pathlib.Path(source).glob("src/**/*.c"))
    empty = {"builtin_" + n for n in re.findall(r"^STUB_\w+\((\w+)", text, re.M)}
    # A body that is only a fixed answer: "{ return RValue_makeReal(0.0); }"
    empty |= set(re.findall(r"^static RValue (builtin_\w+)\([^)]*\)\s*\{\s*return RValue_make(?:Undefined\(\)|(?:Real|Bool|Int32)\([-\w.]+\)"
                            r"|Array\(GMLArray_create\([^()]*, 0\)\));\s*\}", text, re.M))
    return {name for name, function in re.findall(r'VM_registerBuiltin\w*\(\s*\w+\s*,\s*"([^"]+)"\s*,\s*(\w+)', text) if function in empty}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("paths", nargs="+", type=pathlib.Path)
    p.add_argument("--runner", type=pathlib.Path)
    p.add_argument("--json", action="store_true")
    a = p.parse_args()
    known = runner_functions(a.runner) if a.runner else None
    empty = placeholders(a.runner) if a.runner else set()
    if known is not None and len(known) < 500:
        sys.exit(f"Only {len(known)} functions found in {a.runner}: not a Butterscotch source folder?")
    files = [f for q in a.paths for f in ([q] if q.is_file() else sorted(x for x in q.rglob("*") if x.name.lower() in ("data.win", "game.unx", "game.ios", "game.droid")))]
    results = []
    for f in files:
        try:
            r = read(f)
        except (ValueError, struct.error, IndexError) as e:
            print(f"{f}: {e}", file=sys.stderr)
            continue
        if known is not None and r["code"] == "bytecode":
            missing, theirs = set(r["functions"]) - known, set(r["extensionFunctions"])
            r["missing"], r["missingFromExtensions"] = sorted(missing - theirs), sorted(missing & theirs)
            r["placeholders"] = sorted(set(r["functions"]) & empty)
        results.append(r)
        if not a.json:
            print(f"{r['title'] or f.parent.name}: GameMaker {r['version']} or later, format {r['format']}, {r['code']}")
            if r["native"]:
                print("  native libraries: " + ", ".join(r["native"]))
            for key, what in (("missing", "GameMaker's functions"), ("missingFromExtensions", "functions of its extensions")):
                if r.get(key):
                    print(f"  {len(r[key])} of {what} not in the runner: " + ", ".join(r[key]))
            if r.get("placeholders"):
                print(f"  {len(r['placeholders'])} do nothing in the runner: " + ", ".join(r["placeholders"]))
            if "missing" in r and not r["missing"] and not r["missingFromExtensions"]:
                print("  no function it names is missing (it can still behave differently)")
    if a.json:
        print(json.dumps(results, indent=1, ensure_ascii=False))


if __name__ == "__main__":
    main()
