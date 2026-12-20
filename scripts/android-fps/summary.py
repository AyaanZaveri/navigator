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
    """Counts ready and late first frames by kind, in total and by part.

    run.sh writes a "part <name>" line before each flow, so a card is counted
    under the flow that first drew it. Lines before the first marker are
    "launch".
    """
    counts: dict = {}
    by_part: dict = {}
    part = "launch"
    if not path.exists():
        return {"total": counts, "parts": by_part}
    for line in path.read_text(errors="replace").splitlines():
        marker = re.search(r"NavigatorArt\s*:\s*part (\S+)", line)
        if marker:
            part = marker.group(1)
            continue
        match = re.search(r"NavigatorArt\s*:\s*(\S+) (ready|late)", line)
        if not match:
            continue
        kind, state = match.groups()
        for table in (counts, by_part.setdefault(part, {})):
            table.setdefault(kind, {"ready": 0, "late": 0})[state] += 1
    return {"total": counts, "parts": by_part}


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
        if not build["art"]["total"]:
            lines.append(f"| {build['label']} | (no trace in this build) | | | |")
        for kind, entry in sorted(build["art"]["total"].items()):
            lines.append(f"| {build['label']} | {kind} | {entry['ready']} | {entry['late']} | {share(entry)} |")
    lines += ["", "The same, by the flow that first drew each card:", ""]
    lines += ["| Build | Flow | Kind | Ready | Late | Ready share |", "| --- | --- | --- | ---: | ---: | ---: |"]
    for build in (base, head):
        for part, kinds in build["art"]["parts"].items():
            for kind, entry in sorted(kinds.items()):
                lines.append(
                    f"| {build['label']} | {part} | {kind} | {entry['ready']} | {entry['late']} | {share(entry)} |"
                )
    return "\n".join(lines)


def share(entry: dict) -> str:
    total = entry["ready"] + entry["late"]
    return f"{100 * entry['ready'] / total:.0f}%" if total else "n/a"


if __name__ == "__main__":
    if sys.argv[1] == "--compare":
        print(compare(summarize(Path(sys.argv[2])), summarize(Path(sys.argv[3]))))
    else:
        print(json.dumps(summarize(Path(sys.argv[1])), indent=2))
