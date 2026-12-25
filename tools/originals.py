"""Collects the checksums of the files Steam shipped, for telling a player whether their own copy is the original.

Steam's own client keeps the file lists ("manifests") of what it downloaded in its depotcache folder. This reads the lists of
games PortHub has a port for, adds what's new to app/src/main/assets/originals/<app id>.txt, and never removes anything: that is
how old versions stay known after a game is updated. Only names, sizes and checksums are read, no game files.

  python tools/originals.py [depotcache folder] [steamapps folder ...]

GOG needs no such list, since it still publishes its old versions; --gog looks up the GOG id of each game for PortHub to ask with.
Each line is "path<TAB>size:first 20 characters of the SHA-1", with one size:hash per version of that file.
"""
import io, json, os, re, struct, sys, urllib.parse, urllib.request, zipfile

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(HERE, "app/src/main/assets")
PAYLOAD, META = 0x71F617D0, 0x1F4812BE
KEEP = 20

def fields(b):
    i, n = 0, len(b)
    def varint():
        nonlocal i
        r = s = 0
        while True:
            c = b[i]; i += 1; r |= (c & 127) << s; s += 7
            if c < 128: return r
    while i < n:
        key = varint(); kind = key & 7
        if kind == 0: yield key >> 3, varint()
        elif kind == 2: size = varint(); yield key >> 3, b[i:i + size]; i += size
        elif kind == 1: yield key >> 3, b[i:i + 8]; i += 8
        elif kind == 5: yield key >> 3, b[i:i + 4]; i += 4
        else: raise ValueError("not a manifest")

def manifest(path):
    """The files of one Steam manifest as (path, size, sha1), or None when the names are still encrypted."""
    b = open(path, "rb").read()
    if b[:2] == b"PK":
        z = zipfile.ZipFile(io.BytesIO(b)); b = z.read(z.namelist()[0])
    i, parts = 0, {}
    while i + 8 <= len(b):
        magic, size = struct.unpack_from("<II", b, i)
        if magic not in (PAYLOAD, META, 0x1B81B817): break
        parts[magic] = b[i + 8:i + 8 + size]; i += 8 + size
    if dict(fields(parts[META])).get(4): return None
    out = []
    for key, body in fields(parts[PAYLOAD]):
        if key != 1: continue
        f = {k: v for k, v in fields(body) if k != 6}
        if f.get(3, 0) & 64 or 7 in f or not f.get(2): continue  # folder, link, empty file
        out.append((f[1].decode("utf-8", "replace").replace("\\", "/"), f[2], f[5].hex()))
    return out

def regex(glob):
    """The same rule as DataPlacer.globToRegex."""
    out, i = "", 0
    while i < len(glob):
        if glob.startswith("**/", i): out += "(?:.*/)?"; i += 3
        elif glob.startswith("**", i): out += ".*"; i += 2
        elif glob[i] == "*": out += "[^/]*"; i += 1
        elif glob[i] == "?": out += "[^/]"; i += 1
        else: out += re.escape(glob[i]); i += 1
    return re.compile(out, re.I)

def ports():
    d = json.load(open(os.path.join(ASSETS, "recipes.json"), encoding="utf8"))
    for r in d if isinstance(d, list) else d["recipes"]:
        if not r.get("backup") and r.get("steamAppIds") and r.get("data", {}).get("mode") != "source": yield r

def steam(cache, libraries):
    games = {}
    for r in ports():
        g = games.setdefault(r["steamAppIds"][0], {"ids": set(), "globs": set(), "depots": set(), "name": r.get("game") or r["name"]})
        g["ids"].update(r["steamAppIds"]); g["depots"].update((r.get("steam") or {}).get("depots") or [])
        g["globs"].update((r.get("steam") or {}).get("files") or r["data"].get("include") or ["**"])
    installed = {}
    for lib in libraries:
        for name in os.listdir(lib):
            if m := re.fullmatch(r"appmanifest_(\d+)\.acf", name):
                text = open(os.path.join(lib, name), encoding="utf8", errors="replace").read()
                part = text.split('"InstalledDepots"')[-1].split('"SharedDepots"')[0] if '"InstalledDepots"' in text else ""
                for depot in re.findall(r'^\t\t"(\d+)"', part, re.M): installed[int(depot)] = int(m[1])
    lists = {}
    for name in os.listdir(cache):
        if m := re.fullmatch(r"(\d+)_(\d+)\.manifest", name): lists.setdefault(int(m[1]), []).append(name)
    os.makedirs(os.path.join(ASSETS, "originals"), exist_ok=True)
    for app, g in sorted(games.items()):
        # A game's depots are numbered right after it, unless Steam's own record of the installed game says otherwise. A depot with
        # the game's own number holds Workshop mods.
        depots = [d for d in lists if d in g["depots"] or installed.get(d) in g["ids"] or d not in installed and any(0 < d - a < 10 for a in g["ids"])]
        globs = [regex(x) for x in g["globs"]]
        path = os.path.join(ASSETS, "originals", f"{app}.txt")
        known = {}
        if os.path.exists(path):
            for line in open(path, encoding="utf8").read().splitlines():
                if line and line[0] != "#": k, v = line.split("\t"); known[k] = v.split(",")
        before = sum(map(len, known.values())); used = 0
        for depot in sorted(depots):
            for name in sorted(lists[depot]):
                try: files = manifest(os.path.join(cache, name))
                except (ValueError, KeyError, IndexError, struct.error) as e: print("  unreadable:", name, e); continue
                hit = [f for f in files or [] if any(x.fullmatch(f[0]) for x in globs)]
                used += bool(hit)
                for p, size, sha in hit:
                    v = f"{size}:{sha[:KEEP]}"
                    if v not in known.setdefault(p, []): known[p].append(v)
        if not known: continue
        text = f"# {g['name']}\n" + "".join(f"{k}\t{','.join(known[k])}\n" for k in sorted(known, key=str.lower))
        open(path, "w", encoding="utf8", newline="\n").write(text)
        total = sum(map(len, known.values()))
        print(f"{app:>8} {g['name'][:34]:34} {used:3} lists {len(known):6} files {total:6} versions (+{total - before}) {len(text) // 1024:5} KB")

# Another product under the same name: the old Final Fantasy VIII, and Morrowind by the name of its engine.
NOT_ON_GOG = {39150, 22320}

def gog():
    """Asks GOG's shop for each game by its exact name. Ambiguous ones are left out: a wrong id would call every copy changed."""
    def get(url): return json.load(urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"}), timeout=20))
    plain = lambda s: re.sub(r"[^a-z0-9]", "", re.sub(r"[®™©]", "", s).lower())
    found = {}
    for r in ports():
        app, name = r["steamAppIds"][0], r.get("game") or r["name"].split(" (")[0]
        if str(app) in found or app in NOT_ON_GOG: continue
        try: hits = get("https://catalog.gog.com/v1/catalog?limit=20&productType=in:game,pack&query=like:" + urllib.parse.quote(name))["products"]
        except OSError as e: print("  no answer for", name, e); continue
        same = [p for p in hits if plain(p["title"]) in {plain(x) for x in [name, *r.get("aliases", [])]} and p["productType"] == "game"]
        if len(same) == 1: found[str(app)] = same[0]["id"]; print(f"{app:>8} {name} -> {same[0]['id']} {same[0]['title']}".encode("ascii", "replace").decode())
        else: print(f"{app:>8} {name}: {len(same)} of {len(hits)}".encode("ascii", "replace").decode())
    with open(os.path.join(ASSETS, "gog_products.json"), "w", encoding="utf8", newline="\n") as f: json.dump(found, f, indent=1); f.write("\n")

if __name__ == "__main__":
    a = sys.argv[1:]
    if a == ["--gog"]: gog()
    elif len(a) >= 2: steam(a[0], a[1:])
    else: sys.exit(__doc__)
