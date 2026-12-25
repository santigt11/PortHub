"""Starts the 32-bit Unity games that are installed on a device and checks that they still run.

    python tools/check_unity_games.py <adb serial> [--out folder] [--seconds 45] [package ...]

For each game: the app and its process are 32-bit, it's still running and in front after the wait, nothing crashed, and its
screen isn't one plain colour. Look at the screenshots in --out too: they show how far it got. It presses nothing in the
games and closes each one afterwards. Exit code 1 when a game fails.
"""
import argparse, json, pathlib, re, struct, subprocess, sys, time, zlib

RECIPES = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/recipes.json"


def games():
    for r in json.loads(RECIPES.read_text(encoding="utf8"))["recipes"]:
        u = r.get("unity")
        if u and u["player"].get("abi", "armeabi-v7a") == "armeabi-v7a":
            yield u["packageName"], r.get("game") or r["name"]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("serial")
    p.add_argument("--out", type=pathlib.Path, default=pathlib.Path("unity-check"))
    p.add_argument("--seconds", type=int, default=45)
    p.add_argument("packages", nargs="*")
    a = p.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)

    def adb(*args, raw=False):
        out = subprocess.run(["adb", "-s", a.serial, *args], capture_output=True, timeout=60).stdout
        return out if raw else out.decode("utf8", "replace").replace("\r", "")

    def sh(cmd):
        return adb("shell", cmd)

    installed = set(re.findall(r"package:(\S+)", sh("pm list packages")))
    failed = 0
    for pkg, name in games():
        if a.packages and pkg not in a.packages:
            continue
        if pkg not in installed:
            print(f"-    {name}: not installed")
            continue
        problems = []
        abi = re.search(r"primaryCpuAbi=(\S+)", sh(f"dumpsys package {pkg}"))
        if not abi or abi[1] != "armeabi-v7a":
            problems.append(f"the app is {abi[1] if abi else 'unknown'}, not armeabi-v7a")
        sh(f"am force-stop {pkg}; logcat -c; monkey -p {pkg} -c android.intent.category.LAUNCHER 1")
        time.sleep(a.seconds)
        pid = sh(f"pidof {pkg}").strip()
        if not pid:
            problems.append("it isn't running any more")
        else:
            zygote = sh(f"ps -A -o PID,PPID | awk '$1=={pid.split()[0]}{{print $2}}'").strip()
            parent = sh(f"ps -A -o PID,NAME | awk '$1=={zygote or 0}{{print $2}}'").strip()
            if parent != "zygote":
                problems.append(f"its process came from {parent or 'nowhere'}, not the 32-bit zygote")
        if pkg not in "".join(re.findall(r"topResumedActivity=.*", sh("dumpsys activity activities"))):
            problems.append("it isn't in front")
        log = sh("logcat -d -b main,crash,system")
        problems += {m[:140] for m in re.findall(rf"(?:ANR in|Fatal signal|FATAL EXCEPTION).*", log) if pkg in m or "FATAL" in m}
        shot = adb("exec-out", "screencap", "-p", raw=True)
        (a.out / f"{pkg}.png").write_bytes(shot)
        if colours(shot) < 8:
            problems.append("its screen is one plain colour")
        sh(f"am force-stop {pkg}")
        print(f"{'FAIL' if problems else 'ok  '} {name}" + "".join(f"\n       {x}" for x in problems), flush=True)
        failed += bool(problems)
    sys.exit(1 if failed else 0)


def colours(png):
    """How many different byte values the picture's data has once unpacked: next to none for a plain screen."""
    data, i = b"", 8
    while i + 8 <= len(png):
        size, kind = struct.unpack(">I4s", png[i:i + 8])
        if kind == b"IDAT":
            data += png[i + 8:i + 8 + size]
        i += 12 + size
    try:
        return len(set(zlib.decompress(data))) if data else 0
    except zlib.error:
        return 0


if __name__ == "__main__":
    main()
