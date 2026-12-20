#!/usr/bin/env python3
"""Reads the frame counters and art trace that run.sh saved.

    summary.py <label dir>            prints one build's results as JSON
    summary.py --compare <dir> <dir>  prints a Markdown table of two builds
"""
import json
import re
import sys
from pathlib import Path

PARTS = ["home", "episodes", "library"]


def gfxinfo(path: Path) -> dict:
    if not path.exists():
        return {}
    text = path.read_text(errors="replace")

    def number(pattern: str):
        match = re.search(pattern, text)
        return float(match.group(1)) if match else None

    frames = number(r"Total frames rendered: (\d+)")
    janky = number(r"Janky frames: (\d+)")
    return {
        "frames": int(frames) if frames is not None else None,
        "janky": int(janky) if janky is not None else None,
        "jankyPercent": round(100 * janky / frames, 2) if frames and janky is not None else None,
        "p50": number(r"50th percentile: (\d+)ms"),
        "p90": number(r"90th percentile: (\d+)ms"),
        "p95": number(r"95th percentile: (\d+)ms"),
        "p99": number(r"99th percentile: (\d+)ms"),
        "slowUI": number(r"Number Slow UI thread: (\d+)"),
        "slowDraw": number(r"Number Slow issue draw commands: (\d+)"),
    }


def art(path: Path) -> dict:
    counts: dict = {}
    if not path.exists():
        return counts
    for line in path.read_text(errors="replace").splitlines():
        match = re.search(r"NavigatorArt\s*:\s*(\S+) (ready|late)", line)
        if not match:
            continue
        kind, state = match.groups()
        entry = counts.setdefault(kind, {"ready": 0, "late": 0})
        entry[state] += 1
    return counts


def summarize(folder: Path) -> dict:
    return {
        "label": folder.name,
        "parts": {part: gfxinfo(folder / f"{part}-gfxinfo.txt") for part in PARTS},
        "art": art(folder / "art-trace.txt"),
    }


def cell(value, suffix=""):
    return "n/a" if value is None else f"{value:g}{suffix}"


def compare(base: dict, head: dict) -> str:
    rows = [
        "| Part | Build | Frames | Janky | p50 | p90 | p95 | p99 |",
        "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for part in PARTS:
        for build in (base, head):
            stats = build["parts"].get(part) or {}
            rows.append(
                f"| {part} | {build['label']} | {cell(stats.get('frames'))} | {cell(stats.get('jankyPercent'), '%')} "
                f"| {cell(stats.get('p50'), ' ms')} | {cell(stats.get('p90'), ' ms')} | {cell(stats.get('p95'), ' ms')} "
                f"| {cell(stats.get('p99'), ' ms')} |"
            )
    lines = rows + ["", "Cards with their final art on the first frame they drew (ArtTrace):", ""]
    lines += ["| Build | Kind | Ready | Late | Ready share |", "| --- | --- | ---: | ---: | ---: |"]
    for build in (base, head):
        if not build["art"]:
            lines.append(f"| {build['label']} | (no trace in this build) | | | |")
        for kind, entry in sorted(build["art"].items()):
            total = entry["ready"] + entry["late"]
            share = f"{100 * entry['ready'] / total:.0f}%" if total else "n/a"
            lines.append(f"| {build['label']} | {kind} | {entry['ready']} | {entry['late']} | {share} |")
    return "\n".join(lines)


if __name__ == "__main__":
    if sys.argv[1] == "--compare":
        print(compare(summarize(Path(sys.argv[2])), summarize(Path(sys.argv[3]))))
    else:
        print(json.dumps(summarize(Path(sys.argv[1])), indent=2))
