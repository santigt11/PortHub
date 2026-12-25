"""Draws PortHub's logo and writes every file that shows it: python tools/brand.py

The controller is drawn once, on a 24 x 15 grid, with lines thick enough for an app icon.
The letters are the app's own, the same as Wordmark in HomeScreen.kt.
"""
import pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
WHITE, PURPLE, NIGHT = "#FFFFFF", "#A352F2", "#0B0A14"


def runs(rows):
    """{row: "13-19 24"} -> the cells of it."""
    cells = set()
    for y, spans in rows.items():
        for span in spans.split():
            a, _, b = span.partition("-")
            cells |= {(x, y) for x in range(int(a), int(b or a) + 1)}
    return cells


def spread(first, last, spans):
    return {y: spans for y in range(first, last + 1)}


def halves(half, width):
    """The left half is white, its mirror image purple."""
    return set(half), {(width - 1 - x, y) for x, y in half}


def controller():
    white, purple = halves(runs({
        0: "4-6", 1: "3 7-11", 2: "2", **spread(3, 5, "1"), **spread(6, 9, "0"), 10: "0 8-11", 11: "0 7", 12: "0 6", 13: "1 5", 14: "2-4",
    }) | runs({4: "10-11", **spread(5, 9, "9")}), 24)
    white |= runs({4: "5", 5: "4-6", 6: "5"})
    purple |= runs({3: "18", 5: "16 20", 6: "12", 7: "12 18", 8: "12"})
    return white, purple, 24, 15


LETTERS = [
    (30, 17, 17, 30, 16, 16, 16), (0, 0, 14, 17, 17, 17, 14), (0, 0, 22, 25, 16, 16, 16), (8, 8, 30, 8, 8, 9, 6),
    (17, 17, 17, 31, 17, 17, 17), (0, 0, 17, 17, 17, 19, 13), (16, 16, 30, 17, 17, 17, 30),
]


def words():
    cells = lambda which: {(6 * i + x, y) for i in which for y, row in enumerate(LETTERS[i]) for x in range(5) if row & 16 >> x}
    return cells(range(4)), cells(range(4, 7)), 41, 7


def path(cells, scale=1.0, left=0.0, top=0.0):
    """One path of rectangles, as large as they go so few edges meet."""
    left_over, out = set(cells), []
    n = lambda v: f"{v:.3f}".rstrip("0").rstrip(".")
    while left_over:
        x, y = min(left_over, key=lambda c: (c[1], c[0]))
        w = 1
        while (x + w, y) in left_over: w += 1
        h = 1
        while all((x + i, y + h) in left_over for i in range(w)): h += 1
        left_over -= {(x + i, y + j) for i in range(w) for j in range(h)}
        out.append(f"M{n(left + x * scale)},{n(top + y * scale)}h{n(w * scale)}v{n(h * scale)}h{n(-w * scale)}z")
    return "".join(out)


def svg(name, width, height, parts, corner=0, glow=0.0):
    """[parts]: (drawing, scale, left, top)."""
    lines = [f'<path fill="{colour}" d="{path(cells, scale, left, top)}"/>' for (white, purple, _, _), scale, left, top in parts for colour, cells in ((WHITE, white), (PURPLE, purple))]
    body = "\n    ".join(lines)
    text = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}">\n  <title>PortHub</title>\n'
    text += f'  <rect width="{width}" height="{height}" rx="{corner}" fill="{NIGHT}"/>\n'
    if glow:
        text += f'  <defs><g id="logo" shape-rendering="crispEdges">\n    {body}\n  </g>\n  <filter id="glow" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="{glow}"/></filter></defs>\n'
        text += '  <use href="#logo" filter="url(#glow)" opacity="0.55"/>\n  <use href="#logo"/>\n'
    else: text += f'  <g shape-rendering="crispEdges">\n    {body}\n  </g>\n'
    write(f"docs/brand/{name}.svg", text + "</svg>\n")


def drawable(name, note, drawing, width, height, view, scale=1.0, one_colour=False):
    white, purple, w, h = drawing
    left, top = (view[0] - w * scale) / 2, (view[1] - h * scale) / 2
    layers = [("#FFFFFFFF", white | purple)] if one_colour else [("#FFFFFFFF", white), ("#FF" + PURPLE[1:], purple)]
    paths = "\n".join(f'    <path android:fillColor="{colour}" android:pathData="{path(cells, scale, left, top)}" />' for colour, cells in layers)
    write(f"app/src/main/res/drawable/{name}.xml", f'''<?xml version="1.0" encoding="utf-8"?>
<!-- {note} Made by tools/brand.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{width}dp" android:height="{height}dp"
    android:viewportWidth="{view[0]}" android:viewportHeight="{view[1]}">
{paths}
</vector>
''')


def write(name, text):
    (ROOT / name).write_text(text, encoding="utf-8", newline="\n")
    print(name)


if __name__ == "__main__":
    svg("porthub-logo", 1000, 1000, [(controller(), 30, 140, 185), (words(), 17.5, 141.25, 700)], glow=9)
    svg("porthub-banner", 720, 600, [(controller(), 24, 72, 60), (words(), 14, 73, 445)], corner=60, glow=7)
    svg("porthub-icon", 640, 640, [(controller(), 20, 80, 170)], corner=140)
    drawable("porthub_mark", "The controller.", controller(), 40, 25, (24, 15))
    drawable("ic_launcher_foreground", "The controller on the app icon.", controller(), 108, 108, (108, 108), 2.4)
    drawable("ic_launcher_monochrome", "The controller in one colour, for themed icons.", controller(), 108, 108, (108, 108), 2.4, one_colour=True)
