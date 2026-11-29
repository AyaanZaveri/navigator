#!/usr/bin/env python3
"""Measure real Android hero swipes using ADB and native HWUI frame statistics.

The accessibility check runs after each isolated frame sample, so UI Automator
does not add work to the recorded frame interval. Selection timing uses one
optional JS log at React commit; it is not a measurement of presented pixels.
"""
import argparse
import importlib.util
import json
import re
import statistics
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

APP_ID = "app.navigator.mobile"
MARKER = "NAVIGATOR_CAROUSEL_COMMIT"
XML_PATH = "/data/local/tmp/navigator-carousel.xml"

probe = None
probe_path = Path(__file__).with_name('carousel-frame-probe.py')
if probe_path.exists():
    spec = importlib.util.spec_from_file_location('carousel_frame_probe', probe_path)
    probe = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(probe)


def adb(*args, timeout=30):
    return subprocess.check_output(["adb", *args], text=True, timeout=timeout).replace("\r", "")


def selected_slide(xml):
    root = ET.fromstring(xml)
    dots, selected, current = set(), set(), set()
    for node in root.iter("node"):
        identifier = node.get("resource-id", "").rsplit("/", 1)[-1]
        match = re.fullmatch(r"hero-slide-(\d+)", identifier)
        if match:
            index = int(match[1])
            dots.add(index)
            if node.get("selected") == "true":
                selected.add(index)
        match = re.fullmatch(r"hero-current-(\d+)", identifier)
        if match:
            current.add(int(match[1]))
    choices = selected or current
    if len(choices) != 1:
        raise ValueError(f"Expected one selected hero slide, found {choices}")
    if selected and current and selected != current:
        raise ValueError(f"Dot and title selection differ: {selected} != {current}")
    return next(iter(choices)), dots


def hierarchy():
    adb("shell", "uiautomator", "dump", XML_PATH)
    return adb("shell", "cat", XML_PATH)


def wait_selection(output, expected=None, timeout=20):
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        try:
            xml = hierarchy()
            output.write_text(xml)
            index, dots = selected_slide(xml)
            if expected is None or index == expected:
                return index, dots
            last_error = ValueError(f"Selection {index}, expected {expected}")
        except (subprocess.SubprocessError, ET.ParseError, ValueError) as error:
            last_error = error
        time.sleep(0.2)
    raise RuntimeError(f"Hero selection not verified: {last_error}")


def frame_metrics(raw):
    def integer(label):
        match = re.search(rf"^{re.escape(label)}:\s*(\d+)", raw, re.MULTILINE)
        return int(match[1]) if match else None

    summary = {
        "total_frames": integer("Total frames rendered"),
        "janky_frames": integer("Janky frames"),
        "p50_ms": integer("50th percentile"),
        "p90_ms": integer("90th percentile"),
        "p95_ms": integer("95th percentile"),
        "p99_ms": integer("99th percentile"),
        "missed_vsync": integer("Number Missed Vsync"),
        "slow_bitmap_uploads": integer("Number Slow bitmap uploads"),
    }
    # Android's summary covers all app windows. Keep raw frame rows too,
    # using the native frame deadline when available instead of assuming 60 Hz.
    fields = None
    durations, late_frames = [], 0
    deadline_samples = 0
    for line in raw.splitlines():
        if line.startswith("Flags,"):
            columns = line.rstrip(",").split(",")
            fields = columns if {"IntendedVsync", "FrameCompleted"}.issubset(columns) else None
            continue
        if line.startswith("---PROFILEDATA---"):
            fields = None
            continue
        if not fields or not re.match(r"^\d+,", line):
            continue
        try:
            row = dict(zip(fields, map(int, line.rstrip(",").split(","))))
            if row.get("Flags") != 0:
                continue
            begin, end = row["IntendedVsync"], row["FrameCompleted"]
            if not 0 < end - begin < 5_000_000_000:
                continue
            durations.append((end - begin) / 1_000_000)
            deadline = row.get("FrameDeadline", 0)
            if deadline > begin and deadline - begin < 1_000_000_000:
                deadline_samples += 1
                late_frames += end > deadline
        except (KeyError, ValueError):
            continue
    summary.update({
        "profile_frames": len(durations),
        "profile_median_ms": round(statistics.median(durations), 2) if durations else None,
        "profile_max_ms": round(max(durations), 2) if durations else None,
        "profile_over_50ms": sum(duration > 50 for duration in durations),
        "profile_deadline_samples": deadline_samples,
        "profile_late_frames": late_frames,
    })
    gpu_memory = re.search(r"Total GPU memory usage:\s*(\d+) bytes", raw)
    summary['gpu_memory_mib'] = round(int(gpu_memory[1]) / 1048576, 2) if gpu_memory else None
    if not summary["total_frames"] or not durations:
        raise RuntimeError("Android did not report any rendered HWUI frames")
    return summary


def commit_latency(log, expected, start_ms, end_ms):
    # ReactNativeJS prints the marker followed by a JSON-like list or plain
    # strings, depending on RN's logging implementation.
    pattern = re.compile(rf"{MARKER}\D+(\d+)\D+(\d{{13}})")
    for slide, stamp in pattern.findall(log):
        stamp = int(stamp)
        if int(slide) == expected and stamp >= start_ms:
            return {"commit_from_gesture_start_ms": stamp - start_ms,
                    "commit_from_gesture_release_ms": stamp - end_ms}
    return {"commit_from_gesture_start_ms": None, "commit_from_gesture_release_ms": None}


def tap_trial(output, expected, x1, x2, y, duration):
    adb("shell", "dumpsys", "gfxinfo", APP_ID, "reset")
    command = f"date +%s%3N; input swipe {x1} {y} {x2} {y} {duration}; date +%s%3N"
    clock = adb("shell", command).strip().splitlines()
    start_ms, end_ms = map(int, clock)
    # Collect post-release work, including the animation and image decode,
    # without forcing an accessibility traversal or screen capture.
    time.sleep(1.2)
    raw = adb("shell", "dumpsys", "gfxinfo", APP_ID, "framestats")
    (output / "gfxinfo.txt").write_text(raw)
    check_start = time.monotonic()
    actual, _ = wait_selection(output / "selection.xml", expected)
    # Read the commit only after confirming selection, so slow but correct
    # transitions are measured even if they extend beyond the gfxinfo window.
    log = adb("logcat", "-d", "-s", "ReactNativeJS:V")
    (output / "react-native.log").write_text(log)
    observations = {
        "expected_slide": expected,
        "actual_slide": actual,
        "input_duration_ms": duration,
        "device_input_elapsed_ms": end_ms - start_ms,
        "accessibility_confirmation_ms": round(1200 + (time.monotonic() - check_start) * 1000),
        **frame_metrics(raw),
        **commit_latency(log, expected, start_ms, end_ms),
    }
    if probe:
        matches = [row for row in probe.probes(log) if row['index'] == expected and row['startAt'] >= start_ms]
        if matches:
            observations.update(probe.metrics(matches[0], probe.react_commits(log)))
    (output / "metrics.json").write_text(json.dumps(observations, indent=2) + "\n")
    print(json.dumps(observations), flush=True)
    return observations


def instrument(path):
    source = path.read_text()
    # One trace per commit on both revisions, with a wall clock on-device.
    needle = "const entry = items[selection % Math.max(1, items.length)];"
    if source.count(needle) != 1:
        raise ValueError("Cannot locate carousel selection in this source revision")
    trace = f"useLayoutEffect(() => {{ console.log('{MARKER}', selection, Date.now()); }}, [selection]);"
    path.write_text(source.replace(needle, needle + "\n  " + trace))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    parser.add_argument("--instrument", type=Path)
    args = parser.parse_args()
    if args.instrument:
        instrument(args.instrument)
        return
    output = args.output
    if output is None:
        parser.error("--output is required")
    output.mkdir(parents=True, exist_ok=True)
    adb("shell", "cmd", "uimode", "night", "yes")
    # Wait for initial image load and native appearance to settle equally.
    time.sleep(8)
    resolution = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1]
    width, height = map(int, resolution)
    selected, dots = wait_selection(output / "initial.xml")
    if selected != 0 or len(dots) < 3 or dots != set(range(len(dots))):
        raise RuntimeError(f"Expected fresh Home with >=3 numbered slides; found {selected}, {dots}")
    (output / "initial.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=20))
    metrics = {"resolution": [width, height], "slide_count": len(dots), "trials": []}
    # First traversal measures the cost of loading successive neighbors.
    # Reverse traversal uses slides that were already displayed. A final
    # alternating sequence measures short flicks around warmed slides.
    trials = ([("forward", 1, 300)] * len(dots)
              + [("reverse", -1, 300)] * len(dots)
              + [("flick", direction, 120) for direction in [1, -1, 1, -1]])
    for index, (phase, direction, duration) in enumerate(trials, 1):
        folder = output / f"{index:02d}-{phase}"
        folder.mkdir(exist_ok=True)
        x1, x2 = int(width * 0.86), int(width * 0.20)
        if direction < 0:
            x1, x2 = x2, x1
        expected = (selected + direction) % len(dots)
        print(f"{phase}: swipe {selected} -> {expected}", flush=True)
        result = tap_trial(folder, expected, x1, x2, int(height * 0.28), duration)
        metrics["trials"].append({"phase": phase, **result})
        selected = expected
        (output / "results.json").write_text(json.dumps(metrics, indent=2) + "\n")
        time.sleep(0.5)
    (output / "final.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=20))
    summary = {}
    for phase in ["forward", "reverse", "flick"]:
        rows = [row for row in metrics["trials"] if row["phase"] == phase]
        total = sum(row["total_frames"] for row in rows)
        janky = sum(row["janky_frames"] or 0 for row in rows)
        commits = [row["commit_from_gesture_release_ms"] for row in rows if row["commit_from_gesture_release_ms"] is not None]
        intervals = [value for row in rows for value in row.get('ui_frame_intervals', [])]
        gpu = [row['gpu_memory_mib'] for row in rows if row['gpu_memory_mib'] is not None]
        summary[phase] = {
            "trials": len(rows), "frames": total, "janky_frames": janky,
            "jank_percent": round(100 * janky / total, 1),
            "median_release_to_commit_ms": statistics.median(commits) if commits else None,
            "commit_samples": len(commits),
            "worst_profile_frame_ms": max(row["profile_max_ms"] for row in rows),
            "median_profile_frame_ms": statistics.median(row['profile_median_ms'] for row in rows),
            "profile_over_50ms": sum(row['profile_over_50ms'] for row in rows),
            "slow_bitmap_uploads": sum(row['slow_bitmap_uploads'] or 0 for row in rows),
            "median_gpu_memory_mib": statistics.median(gpu) if gpu else None,
            "ui_callback_samples": len(intervals),
            "ui_callback_median_ms": statistics.median(intervals) if intervals else None,
            "ui_callback_over_50ms": sum(value > 50 for value in intervals),
        }
    metrics["summary"] = summary
    (output / "results.json").write_text(json.dumps(metrics, indent=2) + "\n")
    print(json.dumps(summary, indent=2), flush=True)


if __name__ == "__main__":
    main()
