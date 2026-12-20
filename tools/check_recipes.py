#!/usr/bin/env python3
"""
Checks every recipe in app/src/main/assets/recipes.json against the port's live GitHub releases,
resolving the release the same way the app does (ApkInstaller.fetchRelease / pick):

  - tag "latest": GitHub's latest full release
  - tag "newest": the most recent of the last 20 releases (pre-releases included) with a matching asset
  - any other tag: that release

and then requires an asset matching assetPattern (case-insensitive search), plus each extraAssets pattern.
Recipes marked "unavailable" or using a directUrl are skipped, and so are games PortHub builds on the device
("unity", "macos", "keepDriving" or "itb"), which have no release to look up.

Usage: python3 tools/check_recipes.py [--report report.md]
Set GITHUB_TOKEN to avoid the 60-requests-an-hour anonymous limit. Exits 1 if any recipe fails.
Standard library only.
"""
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RECIPES = ROOT / "app" / "src" / "main" / "assets" / "recipes.json"


class CheckError(Exception):
    pass


_cache = {}


def gh(path):
    if path in _cache:
        return _cache[path]
    req = urllib.request.Request("https://api.github.com" + path, headers={
        "Accept": "application/vnd.github+json",
        "User-Agent": "PortHub-recipe-check",
        **({"Authorization": "Bearer " + os.environ["GITHUB_TOKEN"]} if os.environ.get("GITHUB_TOKEN") else {}),
    })
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            data = json.load(r)
    except urllib.error.HTTPError as e:
        if e.code == 404:
            raise CheckError("not found (HTTP 404): the repository, or a release with that tag, is gone")
        if e.code in (403, 429):
            raise CheckError(f"GitHub refused the request (HTTP {e.code}, probably the rate limit)")
        raise CheckError(f"GitHub returned HTTP {e.code}")
    except (urllib.error.URLError, TimeoutError) as e:
        raise CheckError(f"network error: {e}")
    _cache[path] = data
    return data


def compile_pattern(p):
    # The app uses Kotlin (Java) regexes; the patterns in recipes.json stick to syntax both understand.
    try:
        return re.compile(p, re.IGNORECASE)
    except re.error as e:
        raise CheckError(f"pattern {p!r} doesn't compile: {e}")


def fetch_release(repo, tag, pattern):
    if tag == "newest":
        rx = compile_pattern(pattern)
        for rel in gh(f"/repos/{repo}/releases?per_page=20"):
            if any(rx.search(a["name"]) for a in rel.get("assets", [])):
                return rel
        raise CheckError(f"none of the last 20 releases has an asset matching {pattern!r}")
    if tag == "latest":
        try:
            return gh(f"/repos/{repo}/releases/latest")
        except CheckError as e:
            if "404" in str(e):
                raise CheckError("no full release, or the repository is gone (HTTP 404 for releases/latest); "
                                 "if the port only publishes pre-releases, use tag \"newest\"")
            raise
    return gh(f"/repos/{repo}/releases/tags/{tag}")


def pick(release, pattern):
    rx = compile_pattern(pattern)
    names = [a["name"] for a in release.get("assets", [])]
    matches = [n for n in names if rx.search(n)]
    if not matches:
        shown = ", ".join(names[:8]) + (" …" if len(names) > 8 else "") if names else "no assets"
        raise CheckError(f"no asset in {release.get('tag_name')} matches {pattern!r} (it has: {shown})")
    return (next((n for n in matches if "arm64" in n.lower()), None)
            or next((n for n in matches if "universal" in n.lower()), None)
            or matches[0])


def check(recipe):
    apk = recipe.get("apk") or {}
    repo = apk.get("repo")
    if not repo:
        raise CheckError("no apk.repo")
    pattern = apk.get("assetPattern", r"\.apk$")
    rel = fetch_release(repo, apk.get("tag", "latest"), pattern)
    if apk.get("patch"):
        # PortHub's fix only fits the file it was made for.
        name = pick(rel, pattern)
        digest = next(a.get("digest") for a in rel["assets"] if a["name"] == name)
        if digest and digest != "sha256:" + apk["patch"]["sha256"]:
            raise CheckError(f"{name} isn't the file apk.patch was made for")
    picked = [pick(rel, pattern)] + [pick(rel, p) for p in apk.get("extraAssets", [])]
    return f"{rel.get('tag_name')}: {', '.join(picked)}"


def main():
    report_path = None
    if "--report" in sys.argv:
        report_path = sys.argv[sys.argv.index("--report") + 1]
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    recipes = json.loads(RECIPES.read_text(encoding="utf-8"))["recipes"]
    ok, skipped, failed = [], [], []
    for r in recipes:
        label = f"{r.get('name', r['id'])} (`{r['id']}`)"
        apk = r.get("apk") or {}
        if r.get("unavailable"):
            skipped.append((label, "marked unavailable"))
            continue
        if apk.get("directUrl"):
            skipped.append((label, "direct download URL"))
            continue
        if not apk.get("repo") and any(r.get(key) is not None for key in ("unity", "macos", "keepDriving", "itb")):
            skipped.append((label, "built on the device"))
            continue
        try:
            result = check(r)
            ok.append((label, result))
            print(f"ok    {r['id']}: {result}")
        except CheckError as e:
            failed.append((label, apk.get("repo"), str(e)))
            print(f"FAIL  {r['id']}: {e}")

    print(f"\n{len(ok)} ok, {len(failed)} failed, {len(skipped)} skipped")

    if report_path:
        lines = [f"The weekly recipe check found **{len(failed)}** recipe(s) whose APK can no longer be found "
                 f"({len(ok)} ok, {len(skipped)} skipped).", "",
                 "Each one will fail with \"No asset matching …\" or an HTTP error when someone sets it up in the app. "
                 "Fix the `apk` section in `app/src/main/assets/recipes.json` (usually `assetPattern` or `tag`).", "",
                 "| Recipe | Repository | Problem |", "|---|---|---|"]
        for label, repo, err in failed:
            link = f"[{repo}](https://github.com/{repo}/releases)" if repo else "—"
            cell = err.replace("|", "\\|")
            lines.append(f"| {label} | {link} | {cell} |")
        run = os.environ.get("GITHUB_RUN_URL")
        if run:
            lines += ["", f"Full log: {run}"]
        Path(report_path).write_text("\n".join(lines) + "\n", encoding="utf-8")

    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
