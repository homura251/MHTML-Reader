#!/usr/bin/env python3
"""Assert scan progress geometry in the recording of the unmodified optimized APK."""
from __future__ import annotations

import json
from pathlib import Path
import re
import statistics
import subprocess
import sys
import xml.etree.ElementTree as ET


WIDTH, HEIGHT, FPS = 540, 960, 15
PIXELS = WIDTH * HEIGHT * 3
LEFT = round(WIDTH * 0.105)
RIGHT = round(WIDTH * 0.895)
ANCHOR = RIGHT - 14


def distance(a, b):
    return sum(abs(x - y) for x, y in zip(a, b))


def detect(frame, y_range):
    def color(x, y):
        p = (y * WIDTH + x) * 3
        return frame[p:p + 3]

    for y in y_range:
        track = color(ANCHOR, y)
        above = color(ANCHOR, y - 13)
        below = color(ANCHOR, y + 13)
        track_distance = distance(track, above)
        if track_distance < 24 or distance(above, below) > 22:
            continue
        # Start inside the non-rounded end cap and find where this straight line stops.
        start = ANCHOR
        for x in range(ANCHOR - 1, LEFT - 5, -1):
            if distance(color(x, y), track) > 25:
                break
            start = x
        if ANCHOR - start < 48:
            continue
        # A solid button/card is much taller than the progress stroke.
        if distance(color(ANCHOR, y - 10), track) < 20 or distance(color(ANCHOR, y + 10), track) < 20:
            continue
        if start <= LEFT + 12:
            return "discovery-straight", {"y": y, "straight_start": start}
        if start < LEFT + 65 or start > ANCHOR - 48:
            continue

        centers = []
        strong_threshold = max(48, track_distance * 1.25 + 10)
        for x in range(LEFT + 10, start - 9, 2):
            samples = []
            for v in range(y - 14, y + 15):
                c = color(x, v)
                if distance(c, above) >= strong_threshold and distance(c, track) >= 35:
                    samples.append(v)
            if 2 <= len(samples) <= 16:
                centers.append(statistics.median(samples))
        if len(centers) < ((start - LEFT - 19) / 2) * 0.70:
            continue
        # Wave crosses above and below the straight track at least twice, away from
        # endpoint taper and smoothing. A pair of straight bars cannot pass.
        states = []
        for v in centers:
            state = -1 if v <= y - 2 else 1 if v >= y + 2 else 0
            if state and (not states or states[-1] != state):
                states.append(state)
        if len(states) >= 3 and max(centers) - min(centers) >= 5:
            return "partial-wave-straight", {
                "y": y,
                "straight_start": start,
                "wave_crossings": len(states) - 1,
                "wave_vertical_span_px": max(centers) - min(centers),
            }
    return None


def expected_y(xml):
    def bounds(node):
        return tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))

    nodes = list(ET.parse(xml).iter("node"))
    viewport = max((b[3] for n in nodes if len(b := bounds(n)) == 4), default=HEIGHT)
    button = next(
        n for n in nodes
        if "扫描 Downloads" in (n.get("text"), n.get("content-desc"))
        and len(bounds(n)) == 4
    )
    base = round(bounds(button)[1] * HEIGHT / viewport)
    heading = next((n for n in nodes if n.get("text") == "0 个离线网页" and len(bounds(n)) == 4), None)
    # Progress is between the summary title and the scan control. Bound the
    # search to that card while permitting the changing subtitle to reflow.
    start = round(bounds(heading)[3] * HEIGHT / viewport) + 10 if heading is not None else base - 75
    return range(max(18, start), min(HEIGHT - 18, base + 45))


def main():
    video, xml, report = map(Path, sys.argv[1:4])
    evidence = {}
    proc = subprocess.Popen(
        ["ffmpeg", "-v", "error", "-i", str(video), "-vf", f"fps={FPS},scale={WIDTH}:{HEIGHT}",
         "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
        stdout=subprocess.PIPE,
    )
    frame_index = 0
    try:
        while len(frame := proc.stdout.read(PIXELS)) == PIXELS:
            found = detect(frame, expected_range)
            if found:
                mode, metrics = found
                if mode not in evidence:
                    evidence[mode] = {"time_seconds": frame_index / FPS, **metrics}
                    subprocess.run(
                        ["ffmpeg", "-y", "-v", "error", "-f", "rawvideo", "-pix_fmt", "rgb24",
                         "-s", f"{WIDTH}x{HEIGHT}", "-i", "-", "-frames:v", "1",
                         str(report / (mode + ".png"))],
                        input=frame, check=True,
                    )
            frame_index += 1
            if len(evidence) == 2:
                break
    finally:
        proc.stdout.close()
        if proc.poll() is None:
            proc.terminate()
        proc.wait()
    (report / "progress-geometry.json").write_text(json.dumps(
        {"frames_examined": frame_index, "search_rows": [expected_range.start, expected_range.stop], "evidence": evidence},
        indent=2,
    ) + "\n", encoding="utf-8")
    required = {"discovery-straight", "partial-wave-straight"}
    if evidence.keys() != required or evidence["discovery-straight"]["time_seconds"] > evidence["partial-wave-straight"]["time_seconds"]:
        raise SystemExit(f"Missing or out-of-order device progress geometry: {evidence!r}")
    print(json.dumps(evidence))


if __name__ == "__main__":
    expected_range = expected_y(sys.argv[2])
    main()
