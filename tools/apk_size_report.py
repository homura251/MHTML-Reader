#!/usr/bin/env python3
"""Compare actual APK file sizes, not installed size."""
import argparse
from pathlib import Path
from zipfile import ZipFile

BASELINE = 20_082_871
BASELINE_NAME = "pre-60 (f15f56a)"


def inspect(path):
    totals = dict(dex=0, resources=0, native=0, assets=0, other=0)
    with ZipFile(path) as apk:
        for entry in apk.infolist():
            name = entry.filename
            if name.startswith("classes") and name.endswith(".dex"):
                kind = "dex"
            elif name == "resources.arsc" or name.startswith("res/"):
                kind = "resources"
            elif name.startswith("lib/"):
                kind = "native"
            elif name.startswith("assets/"):
                kind = "assets"
            else:
                kind = "other"
            totals[kind] += entry.compress_size
    return path.stat().st_size, totals


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("debug", type=Path)
    parser.add_argument("release", type=Path)
    args = parser.parse_args()
    debug_size, debug = inspect(args.debug)
    release_size, release = inspect(args.release)
    print("## APK size report (actual file bytes)")
    print()
    print("| Build | Bytes | MB (decimal) |")
    print("|---|---:|---:|")
    for name, size in ((BASELINE_NAME, BASELINE), ("Current debug", debug_size), ("R8 release", release_size)):
        print(f"| {name} | {size:,} | {size / 1_000_000:.2f} |")
    print()
    print(f"Published baseline reduction: {BASELINE - release_size:,} bytes ({(1 - release_size / BASELINE) * 100:.2f}%).")
    print(f"Current debug-to-release reduction: {debug_size - release_size:,} bytes ({(1 - release_size / debug_size) * 100:.2f}%).")
    print()
    print("| Compressed ZIP category | Debug bytes | Release bytes |")
    print("|---|---:|---:|")
    for key in debug:
        print(f"| {key} | {debug[key]:,} | {release[key]:,} |")
    print()
    print("APK signing blocks, ZIP headers and alignment account for remaining bytes.")
    if release_size >= BASELINE:
        raise SystemExit("Optimized APK is not smaller than the published baseline.")


if __name__ == "__main__":
    main()
