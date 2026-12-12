#!/usr/bin/env python3
"""Verify the current adaptive icon paths fit Android's central safe circle."""

import math
from pathlib import Path
import re
import xml.etree.ElementTree as ET

NS = "{http://schemas.android.com/apk/res/android}"
RES = Path("app/src/main/res")
COLOR = "ic_launcher_foreground"
MONOCHROME = "ic_launcher_monochrome"
CENTER = 54.0
SAFE_RADIUS = 33.0
# Current VectorDrawable paths use absolute M/H/V/Q/Z. Fail on a new
# command rather than silently ignoring geometry the checker cannot prove.
TOKEN = re.compile(r"[A-Za-z]|[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)")


def need(condition, reason):
    if not condition:
        raise SystemExit(reason)


def points(path):
    words = iter(TOKEN.findall(path))
    position = subpath = None
    for command in words:
        if command == "M":
            position = subpath = (float(next(words)), float(next(words)))
            yield position, 0.0
        elif command in {"H", "V", "Z"}:
            need(position is not None, "Path segment without starting point")
            x, y = position
            position = ((float(next(words)), y) if command == "H"
                        else (x, float(next(words))) if command == "V" else subpath)
            yield position, 0.0
        elif command == "Q":
            need(position is not None, "Quadratic segment without starting point")
            control = (float(next(words)), float(next(words)))
            end = (float(next(words)), float(next(words)))
            # At a point between samples, speed is at most twice the larger
            # control-edge length. This bounds deviation from nearest sample.
            intervals = 64
            uncertainty = max(math.dist(position, control), math.dist(control, end)) / intervals
            for i in range(intervals + 1):
                t = i / intervals
                u = 1.0 - t
                yield tuple(u*u*a + 2*u*t*b + t*t*c for a, b, c in zip(position, control, end)), uncertainty
            position = end
        else:
            raise SystemExit(f"Unsupported path command in icon: {command}")


def check_vector(name):
    root = ET.parse(RES / "drawable" / f"{name}.xml").getroot()
    need(root.tag == "vector", f"{name}: not a vector")
    for key, val in (("width", "108dp"), ("height", "108dp"), ("viewportWidth", "108"), ("viewportHeight", "108")):
        need(root.get(NS + key) == val, f"{name}: adaptive-icon canvas must stay 108×108dp")
    need(len(root) == 1 and root[0].tag == "group", f"{name}: foreground must use one centered scale")
    group = root[0]
    allowed = {"pivotX", "pivotY", "scaleX", "scaleY"}
    need(set(group.attrib) <= {NS + a for a in allowed}, f"{name}: unsupported transform")
    sx, sy, px, py = (float(group.get(NS + k, "nan")) for k in ("scaleX", "scaleY", "pivotX", "pivotY"))
    need(0 < sx == sy <= 1 and px == py == CENTER, f"{name}: non-uniform or off-center transform")
    need(bool(list(group)) and all(p.tag == "path" and not list(p) for p in group),
         f"{name}: expected direct vector paths")
    hull = []
    for node in group:
        need(node.get(NS + "strokeColor") is None and node.get(NS + "strokeWidth") is None,
             f"{name}: stroked paths require stroke-aware checking")
        hull.extend(((x-CENTER)*sx, (y-CENTER)*sy, error*sx)
                    for (x, y), error in points(node.get(NS + "pathData", "")))
    need(bool(hull), f"{name}: no artwork")
    radius = max(math.hypot(x, y) + e for x, y, e in hull)
    width = max(x for x, _, _ in hull) - min(x for x, _, _ in hull)
    height = max(y for _, y, _ in hull) - min(y for _, y, _ in hull)
    need(radius <= SAFE_RADIUS, f"{name}: foreground reaches {radius:.2f}dp beyond the 33dp radius")
    need(width >= 48 and height >= 48, f"{name}: artwork is too small")
    print(f"{name}: {width:.2f}×{height:.2f}dp; proven radius ≤ {radius:.2f}dp (safe ≤ 33dp)")
    return sx, [p.get(NS + "pathData") for p in group]


def main():
    zoom, paths = check_vector(COLOR)
    monochrome_zoom, _ = check_vector(MONOCHROME)
    need(zoom == monochrome_zoom, "Color and themed artwork have different padding")
    for api in (26, 33):
        for filename in ("ic_launcher.xml", "ic_launcher_round.xml"):
            root = ET.parse(RES / f"mipmap-anydpi-v{api}" / filename).getroot()
            expected = {"background": "@color/ic_launcher_background", "foreground": f"@drawable/{COLOR}"}
            if api == 33:
                expected["monochrome"] = f"@drawable/{MONOCHROME}"
            need(root.tag == "adaptive-icon" and {c.tag: c.get(NS + "drawable") for c in root} == expected,
                 f"Android {api} {filename}: incorrect adaptive-icon layers")
    design = ET.parse("design/app-icon.svg").getroot()
    group = design.find("{http://www.w3.org/2000/svg}g")
    need(group is not None and group.get("transform") == f"translate(54 54) scale({zoom:g}) translate(-54 -54)"
         and [p.get("d") for p in group] == paths, "Design preview and Android drawable differ")
    print("PASS API 26/33 regular and round icons, themed artwork, and design preview")


if __name__ == "__main__":
    main()
