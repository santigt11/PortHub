"""Makes app/src/main/assets/community.json from players' reports that somebody has read and accepted.

    python tools/community_reports.py <folder> [--write]
    python tools/community_reports.py --fetch <folder> [name of the gateway's environment]
    python tools/community_reports.py --selftest

The folder has one text file for each accepted report, as PortHub makes them (diagnostics/PlayReports.kt). Name a file "<sender>--<anything>.txt"
to have only that sender's newest report for a port and model count. The list is made anew each time, so taking a file away takes its report
out. --fetch puts new reports from the gateway into <folder>/new, with your own Cloudflare sign-in: move the ones you accept into the folder and
the others into <folder>/refused. It also takes away reports their players deleted since. Neither the sender, the note nor the report's id gets into the list. Without --write it only says what it would do.
"""
import datetime, json, pathlib, re, shutil, subprocess, sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app/src/main/assets"
HEAD = "PortHub play report 1"
RESULTS = ["GREAT", "PROBLEMS", "STUCK", "FAILS"]
PROBLEMS = ["CRASHES", "GRAPHICS", "SOUND", "CONTROLS", "SAVES", "LOADING", "ONLINE", "TEXT"]


def read(text, ports, today):
    """The report as a row for the list, and its id. Raises ValueError when it isn't one."""
    lines = [l.strip() for l in text.replace("\r", "").split("\n")]
    if lines.count(HEAD) != 1:
        raise ValueError("not one play report")
    found = {}
    for line in lines[lines.index(HEAD) + 1:]:
        key, colon, value = line.partition(": ")
        if not colon:
            break
        if key in found:
            raise ValueError(f"{key} twice")
        found[key] = value
    port = re.search(r"\[([\w.-]+)\]$", found.get("Port", ""))
    if not port or port[1] not in ports:
        raise ValueError("not a port PortHub has")
    if found.get("Result") not in RESULTS:
        raise ValueError("no result")
    if not re.fullmatch(r"[0-9a-f-]{36}", found.get("Id", "")):
        raise ValueError("no id")
    day = datetime.date.fromisoformat(found.get("Day", ""))
    if not datetime.date(2026, 12, 1) <= day <= today + datetime.timedelta(days=1):
        raise ValueError("the day can't be right")
    for key in ("Model", "Release", "GPU"):
        value = found.get(key, "")
        if key != "GPU" and not value or len(value) > 100 or not value.isprintable() or "://" in value:
            raise ValueError(f"{key} can't be right")
    problems = [p for p in found.get("Problems", "").split(", ") if p]
    if any(p not in PROBLEMS for p in problems):
        raise ValueError("a problem it doesn't know")
    row = {"port": port[1], "release": found["Release"], "result": found["Result"], "model": found["Model"]}
    if found.get("GPU"):
        row["gpu"] = found["GPU"]
    if problems:
        row["problems"] = problems
    row["day"] = day.isoformat()
    return row, found["Id"]


def collect(reports, ports, today):
    """[reports]: (file name, text). Returns the rows, and what was left out and why."""
    kept, seen, out = {}, set(), []
    for name, text in sorted(reports):
        try:
            row, ident = read(text, ports, today)
        except ValueError as e:
            out.append(f"{name}: {e}")
            continue
        if ident in seen:
            out.append(f"{name}: the same report again")
            continue
        seen.add(ident)
        sender = name.split("--")[0] if "--" in name else None
        key = (sender, row["port"], row["model"].lower()) if sender else ident
        if key in kept:
            out.append(f"{name}: {sender} has more than one for this port and model; the newest counts")
            if row["day"] < kept[key]["day"]:
                continue
        kept[key] = row
    return sorted(kept.values(), key=lambda r: (r["port"], r["model"], r["day"], r["release"], r["result"])), out


FIELDS = [("Port", "port"), ("Release", "release"), ("Result", "result"), ("Runs", "smooth"), ("Problems", "problems"), ("Model", "model"), ("Chip", "chip"), ("GPU", "gpu"),
          ("Android", "android"), ("Driver", "driver")]


def from_gateway(row):
    """A row of the gateway's reports table in the form PortHub's own text has."""
    body = json.loads(row["body"])
    lines = [HEAD, "Id: " + row["id"]]
    for name, key in FIELDS:
        value = f"[{row['port']}]" if key == "port" else body.get(key)
        if value:
            lines.append(f"{name}: " + (", ".join(value) if isinstance(value, list) else value))
    lines.append("Day: " + datetime.datetime.fromtimestamp(row["made"] / 1000, datetime.timezone.utc).date().isoformat())
    # The note goes last, indented, so that nothing in it can pass for a field or a report of its own.
    return "\n".join(lines) + "\n" + ("\nNote:\n" + "\n".join("  " + "> " + l for l in body["words"].split("\n")) + "\n" if body.get("words") else "")


def store(rows, folder):
    """Puts new reports in place and takes deleted ones away. Returns how many of each."""
    folders = [folder / "new", folder, folder / "refused"]
    for f in folders:
        f.mkdir(parents=True, exist_ok=True)
    added = gone = 0
    for row in rows:
        if not re.fullmatch(r"[0-9a-f-]{36}", row["id"]):
            continue
        here = [p for f in folders for p in f.glob(f"*{row['id']}.txt")]
        if row["state"] != "waiting":
            for p in here:
                p.unlink()
                gone += 1
        elif not here:
            (folders[0] / f"{row['id']}.txt").write_text(from_gateway(row), "utf8")
            added += 1
    return added, gone


def fetch(folder, env, where="--remote"):
    sql = "SELECT id, port, made, state, body FROM reports WHERE kind = 'play'"
    command = [shutil.which("npx") or "npx", "wrangler", "d1", "execute", "DB", where, "--json", "--command", sql] + (["--env", env] if env else [])
    done = subprocess.run(command, cwd=ROOT / "tools/gateway", capture_output=True, text=True, encoding="utf8")
    if done.returncode:
        sys.exit("wrangler couldn't read the reports:\n" + (done.stderr or done.stdout)[-1500:])
    added, gone = store(json.loads(done.stdout)[0]["results"], pathlib.Path(folder))
    print(f"{added} new reports, {gone} taken away because their players deleted or replaced them")


def selftest():
    good = """Note:\nI like it\n\nWhat you said, and the device:\n""" + "\n".join([
        HEAD, "Id: 0b0f7c1e-5a55-4c39-9d0e-0d3c1d0a7e11", "Game: Some Game (Steam)", "Port: Some Game (port) [some-game]", "Release: v1.2.3.4", "Result: PROBLEMS",
        "Runs: UNEVEN", "Problems: SOUND, SAVES", "Model: Pocket 5", "Chip: SM8250", "GPU: Adreno (TM) 650", "Android: 13", "Driver: Android's own", "Day: 2026-12-24"])
    other = good.replace("0b0f7c1e", "1b0f7c1e")
    today = datetime.date(2026, 12, 24)
    want = {"port": "some-game", "release": "v1.2.3.4", "result": "PROBLEMS", "model": "Pocket 5", "gpu": "Adreno (TM) 650", "problems": ["SOUND", "SAVES"], "day": "2026-12-24"}
    run = lambda *r: collect(r, {"some-game"}, today)
    assert run(("a.txt", good)) == ([want], [])
    assert len(run(("a.txt", good), ("b.txt", good))[0]) == 1  # sent twice
    assert len(run(("a.txt", good), ("b.txt", other))[0]) == 2
    newer = other.replace("2026-12-24", "2026-12-23").replace("PROBLEMS\nRuns", "GREAT\nRuns")
    assert run(("sam--1.txt", newer), ("sam--2.txt", good))[0] == [want]  # one sender, the newest
    assert run(("sam--1.txt", good), ("sam--2.txt", newer))[0] == [want]
    for bad in (good.replace("[some-game]", "[another]"), good.replace("Result: PROBLEMS", "Result: BEST"), good.replace("2026-12-24", "2027-05-01"), good + "\n\n" + good,
                good.replace("Model: Pocket 5", "Model: https://example.com"), good.replace("Chip: SM8250", "Result: GREAT"), "hello", good.replace("SOUND", "SMELL")):
        rows, out = run(("a.txt", bad))
        assert rows == [] and len(out) == 1, bad
    assert "I like it" not in json.dumps(run(("sam--1.txt", good))[0]) and "sam" not in json.dumps(run(("sam--1.txt", good))[0])
    import tempfile
    body = {"release": "v1.2.3.4", "result": "PROBLEMS", "problems": ["SOUND", "SAVES"], "model": "Pocket 5", "gpu": "Adreno (TM) 650", "android": "13", "words": HEAD + "\nResult: GREAT"}
    row = {"id": "0b0f7c1e-5a55-4c39-9d0e-0d3c1d0a7e11", "port": "some-game", "made": 1798070400000, "state": "waiting", "body": json.dumps(body)}
    assert run(("a.txt", from_gateway(row))) == ([want], [])
    with tempfile.TemporaryDirectory() as t:
        t = pathlib.Path(t)
        assert store([row], t) == (1, 0) and store([row], t) == (0, 0)
        (t / "new" / (row["id"] + ".txt")).rename(t / (row["id"] + ".txt"))
        assert store([row], t) == (0, 0) and store([{**row, "state": "deleted", "body": None}], t) == (0, 1) and not list(t.glob("*.txt"))
    print("selftest passed")


def main(args):
    if args == ["--selftest"]:
        return selftest()
    if args[:1] == ["--fetch"] and len(args) in (2, 3):
        return fetch(args[1], args[2] if len(args) == 3 else None)
    write = "--write" in args
    folders = [a for a in args if a != "--write"]
    if len(folders) != 1 or not pathlib.Path(folders[0]).is_dir():
        sys.exit(__doc__)
    ports = {r["id"] for r in json.loads((ASSETS / "recipes.json").read_text("utf8"))["recipes"]}
    files = sorted(pathlib.Path(folders[0]).glob("*.txt"))
    rows, out = collect([(f.name, f.read_text("utf8", "replace")) for f in files if f.stat().st_size < 100_000], ports, datetime.date.today())
    print(*out, sep="\n") if out else None
    print(f"{len(rows)} of {len(files)} reports count" + ("" if write else ". Nothing written: add --write"))
    if write:
        text = '{\n  "version": 1,\n  "rows": [' + ",".join("\n    " + json.dumps(r, ensure_ascii=False) for r in rows) + ("\n  " if rows else "") + "]\n}\n"
        (ASSETS / "community.json").write_text(text, "utf8", newline="\n")


if __name__ == "__main__":
    main(sys.argv[1:])
