#!/usr/bin/env python3
"""
Checks an APK before it's published as a PortHub release:

  - it's signed with PortHub's release key, and with nothing else (another key can't update anyone's PortHub)
  - it's PortHub, not debuggable, for arm64 only, with the version in app/build.gradle.kts
  - that version is newer than the latest release on GitHub, in both name and code
  - its version code is above every preview's too, so that a preview can move to it
  - for a preview ("0.5.0-preview.1"): its exact source is on GitHub under its tag, as the GPL asks (docs/supporter-preview.md)
  - it has the Hades runner bundled in app/src/main/assets/hades/
  - it knows the report server, which a build without -Pporthub.reportsUrl doesn't (0.5.0 went out like that)

Usage: python3 tools/check_release.py dist/PortHub-X-arm64.apk
Needs the Android SDK (ANDROID_HOME) and Java (JAVA_HOME or on the path). Exits 1 if anything is wrong.
Standard library only.
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO = "PepePondo/PortHub"
# SHA-256 of the release certificate. Changing the key needs a plan: Android 8 can't move to a new one at all.
CERT = "75c153dcc2c91342b9c87d17be790429f3e8595b4f60a6b9080eeeb50307c840"
REPORTS = "https://reports.needsome.space"


def run(*cmd):
    r = subprocess.run([str(c) for c in cmd], capture_output=True, text=True, encoding="utf-8", errors="replace")
    return r.returncode, r.stdout + r.stderr


def version_in(gradle):
    return int(re.search(r"versionCode = (\d+)", gradle)[1]), re.search(r'versionName = "([^"]+)"', gradle)[1]


def parts(version):
    """For comparing: a preview comes before the version it's for."""
    main, _, preview = version.partition("-")
    m = re.fullmatch(r"preview\.(\d+)", preview)
    if preview and not m:
        sys.exit(f"FAILED: {version} isn't like 0.5.0 or 0.5.0-preview.1")
    return [int(p) for p in main.split(".")], (0, int(m[1])) if m else (1, 0)


def git(*cmd):
    return run("git", "-C", ROOT, *cmd)


def source_problem(tag):
    """Why somebody with this preview can't get its source yet, or None. [tag] has to be what's checked out here."""
    if git("status", "--porcelain", "--untracked-files=no")[1].strip():
        return "there are changes that aren't committed"
    here = git("rev-parse", "HEAD")[1].strip()
    code, out = git("ls-remote", "--tags", f"https://github.com/{REPO}", f"refs/tags/{tag}", f"refs/tags/{tag}^{{}}")
    if code != 0:
        return f"can't ask GitHub for its tags: {out.strip()[:200]}"
    if here not in re.findall(r"^([0-9a-f]{40})", out, re.M):
        return f"the tag {tag} isn't on GitHub, or isn't this commit"
    return None


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "check_release"}), timeout=30) as r:
        return r.read().decode()


def main(apk):
    sdk = Path(os.environ["ANDROID_HOME"])
    tools = max((sdk / "build-tools").iterdir(), key=lambda d: [int(n) for n in re.findall(r"\d+", d.name)])
    java = Path(os.environ["JAVA_HOME"]) / "bin" / "java" if os.environ.get("JAVA_HOME") else shutil.which("java")
    exe = ".exe" if os.name == "nt" else ""
    problems = []

    code, out = run(java, "-jar", tools / "lib" / "apksigner.jar", "verify", "--print-certs", apk)
    certs = re.findall(r"certificate SHA-256 digest: (\w+)", out)
    if code != 0:
        problems.append(f"the signature doesn't verify: {out.strip()[:300]}")
    elif set(certs) != {CERT}:
        problems.append(f"signed with another key: {', '.join(certs)}")

    _, out = run(tools / f"aapt2{exe}", "dump", "badging", apk)
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", out)
    if not m:
        sys.exit(f"FAILED: can't read {apk}")
    name, vcode, vname = m[1], int(m[2]), m[3]
    if name != "dev.porthub":
        problems.append(f"the package is {name}")
    if "application-debuggable" in out:
        problems.append("it's debuggable")
    want = version_in((ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8"))
    if (vcode, vname) != want:
        problems.append(f"it's {vname} ({vcode}), but app/build.gradle.kts says {want[1]} ({want[0]})")

    archive = zipfile.ZipFile(apk)
    files = archive.namelist()
    abis = {f.split("/")[1] for f in files if f.startswith("lib/")}
    if abis != {"arm64-v8a"}:
        problems.append(f"it's for {', '.join(sorted(abis))}; build with -Pporthub.deviceOnly=true")
    for f in ("assets/hades/runner.apk", "assets/hades/recipe.json"):
        if f not in files:
            problems.append(f"{f} is missing; the build isn't bundling app/src/main/assets/hades/")

    if not any(REPORTS.encode() in archive.read(f) for f in files if re.fullmatch(r"classes\d*\.dex", f)):
        problems.append(f"it can't send reports; build with -Pporthub.reportsUrl={REPORTS}")

    tag = json.loads(get(f"https://api.github.com/repos/{REPO}/releases/latest"))["tag_name"]
    old_code, _ = version_in(get(f"https://raw.githubusercontent.com/{REPO}/{tag}/app/build.gradle.kts"))
    if parts(vname) <= parts(tag.removeprefix("v")) or vcode <= old_code:
        problems.append(f"{vname} ({vcode}) isn't newer than the latest release, {tag} ({old_code})")

    for t in json.loads(get(f"https://api.github.com/repos/{REPO}/tags?per_page=50")):
        t = t["name"]
        if "-preview." in t and t != f"v{vname}":
            code, _ = version_in(get(f"https://raw.githubusercontent.com/{REPO}/{t}/app/build.gradle.kts"))
            if vcode <= code:
                problems.append(f"the version code {vcode} isn't above {t}'s ({code}), so that preview can't move to it")
    if "-" in vname:
        why = source_problem(f"v{vname}")
        if why:
            problems.append(f"its source isn't public: {why}")

    for p in problems:
        print(f"FAILED: {p}")
    if not problems:
        print(f"PortHub {vname} ({vcode}) is ready to release over {tag} ({old_code})")
        print(f"SHA-256: {hashlib.sha256(Path(apk).read_bytes()).hexdigest()}")
    return 1 if problems else 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
