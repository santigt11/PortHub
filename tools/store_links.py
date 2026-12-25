#!/usr/bin/env python3
"""Writes app/src/main/assets/store_links.json: the shop pages of the games PortHub sets up, each one checked.

    python tools/store_links.py          check everything and write the file
    python tools/store_links.py --play   also check the Google Play and hand-written links in recipes.json

Steam: PortHub knows the app id, so only games Steam no longer sells are listed ("gone").
GOG:   the product from gog_products.json, else the address Wikidata (CC0) has for the Steam app id, if its page is up.
itch:  Wikidata's address, if its page is up. Wikidata's have to name the game.
Any other page somebody checked by hand goes into the recipe's "storeLinks".
Standard library only."""
import html, json, os, re, sys, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor

ASSETS = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "app", "src", "main", "assets")
AGENT = {"User-Agent": "Mozilla/5.0 porthub-store-links"}
WIKIDATA = 'SELECT ?s ?url WHERE { VALUES ?s {%s} ?item wdt:P1733 ?s; wdt:%s ?url. }'
# Wikidata's GOG page is another release than Steam's: the old Final Fantasy VIII.
OTHER_RELEASE = {39150}

def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=AGENT), timeout=60) as r: return r.geturl(), r.read().decode("utf8", "replace")

def page(url):
    """The page's title, or None if it's gone. A shop that sends a dead page to its front page counts as gone."""
    try: at, text = get(url)
    except OSError: return None
    if urllib.parse.urlparse(at).path.strip("/").split("/")[-1] != urllib.parse.urlparse(url).path.strip("/").split("/")[-1]: return None
    m = re.search(r"<title[^>]*>(.*?)</title>", text, re.S)
    return html.unescape(m.group(1)).strip() if m else ""

def load(name):
    with open(os.path.join(ASSETS, name), encoding="utf8") as f: return json.load(f)

def plain(s): return re.sub(r"[^a-z0-9]", "", s.lower())

def gone(ids):
    """The apps Steam doesn't sell or give away any more."""
    out = []
    for i in range(0, len(ids), 50):
        ask = {"ids": [{"appid": a} for a in ids[i:i + 50]], "context": {"country_code": "US", "language": "english"}, "data_request": {}}
        items = json.loads(get("https://api.steampowered.com/IStoreBrowseService/GetItems/v1/?input_json=" + urllib.parse.quote(json.dumps(ask)))[1])["response"]["store_items"]
        there = {x["appid"]: x for x in items if x.get("success") == 1 and x.get("visible")}
        for a in ids[i:i + 50]:
            x = there.get(a)
            if not x or x.get("unlisted") or not (x.get("best_purchase_option") or x.get("is_free") or x.get("is_coming_soon")):
                out.append(a); print(f"{a:>8} not for sale on Steam: {(x or {}).get('name', 'no page')}".encode("ascii", "replace").decode())
    return out

def main(play):
    found = load("recipes.json"); recipes = found if isinstance(found, list) else found["recipes"]
    ids = sorted({a for r in recipes for a in r.get("steamAppIds", [])})
    names = {a: r.get("game") or r["name"] for r in reversed(recipes) for a in r.get("steamAppIds", [])}
    links = {"gone": gone(ids), "gog": {}, "itch": {}}
    products = {k: v for k, v in load("gog_products.json").items() if int(k) in names}
    def gog(app):
        try: j = json.loads(get("https://api.gog.com/products/" + products[app])[1])
        except OSError: return None
        return j["slug"] if page("https://www.gog.com/en/game/" + j["slug"]) is not None else None
    def wikidata(what):
        asked = WIKIDATA % (" ".join(f'"{a}"' for a in ids), what)
        rows = json.loads(get("https://query.wikidata.org/sparql?format=json&query=" + urllib.parse.quote(asked))[1])["results"]["bindings"]
        return {b["s"]["value"]: b["url"]["value"] for b in rows}
    def ours(app, title):
        """The page is about the same game: its title holds the start of the name."""
        return bool(title) and plain(re.sub(r"^The Elder Scrolls [IV]+: ", "", names[int(app)]).split(" (")[0])[:8] in plain(title)
    itch = wikidata("P7294")
    with ThreadPoolExecutor(4) as pool:
        for app, slug in zip(products, pool.map(gog, products)):
            if slug: links["gog"][app] = slug
            else: print(f"{app:>8} no page on GOG: {names[int(app)]}")
        more = {a: v.removeprefix("game/") for a, v in wikidata("P2725").items() if a not in links["gog"] and int(a) not in OTHER_RELEASE and re.fullmatch(r"game/\w+", v)}
        for (app, slug), title in zip(more.items(), pool.map(lambda v: page("https://www.gog.com/en/game/" + v), more.values())):
            if ours(app, title): links["gog"][app] = slug
            print(f"{app:>8} GOG from Wikidata, {'added' if ours(app, title) else 'left out'}: {names[int(app)]} -> {slug} ({title})".encode("ascii", "replace").decode())
        for (app, url), title in zip(itch.items(), pool.map(page, itch.values())):
            if ours(app, title): links["itch"][app] = url
            else: print(f"{app:>8} itch.io left out: {url} ({title})")
        if play:
            more = ["https://play.google.com/store/apps/details?hl=en&gl=US&id=" + r["androidApp"] for r in recipes if r.get("androidApp")]
            more += [l["url"] for r in recipes for l in r.get("storeLinks", [])]
            for url, title in zip(more, pool.map(page, more)): print(("ok   " if title is not None else "DEAD ") + f"{url} {title}".encode("ascii", "replace").decode())
    with open(os.path.join(ASSETS, "store_links.json"), "w", encoding="utf8", newline="\n") as f: json.dump(links, f, indent=1, sort_keys=True); f.write("\n")
    print(f"{len(ids)} games: {len(links['gone'])} gone from Steam, {len(links['gog'])} on GOG, {len(links['itch'])} on itch.io")

if __name__ == "__main__":
    if sys.argv[1:] not in ([], ["--play"]): sys.exit(__doc__)
    main("--play" in sys.argv)
