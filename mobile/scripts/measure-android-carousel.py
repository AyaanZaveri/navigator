#!/usr/bin/env python3
"""Measure Android hero swipes, rail scrubs and Home scrolls using ADB/HWUI.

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


def visible_bounds(node):
    bounds = tuple(map(int, re.findall(r"-?\d+", node.get("bounds", ""))))
    if len(bounds) == 4 and bounds[0] < bounds[2] and bounds[1] < bounds[3]:
        return bounds
    return None


def screen_position(xml):
    """Report visible anchors rather than assume a fixed hero or rail size."""
    nodes = {}
    for node in ET.fromstring(xml).iter("node"):
        identifier = node.get("resource-id", "").rsplit("/", 1)[-1]
        bounds = visible_bounds(node)
        if bounds and identifier:
            nodes[identifier] = bounds
    scroll = nodes.get("home-scroll")
    if scroll is None:
        raise ValueError("Home scroll viewport not found")
    hero = nodes.get("home-hero")
    catalogs = {key: value for key, value in nodes.items() if key.startswith("catalog-")}
    return {"viewport": scroll, "hero": hero, "primary": nodes.get("hero-primary"),
            "dots": {int(key.rsplit("-", 1)[-1]): value for key, value in nodes.items()
                     if re.fullmatch(r"hero-slide-\d+", key)}, "catalogs": catalogs}


def dot_centers(position, count):
    dots = position["dots"]
    if set(dots) != set(range(count)):
        raise ValueError("All carousel dots must be visible before scrubbing")
    centers = {index: ((left + right) // 2, (top + bottom) // 2)
               for index, (left, top, right, bottom) in dots.items()}
    return centers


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
    durations, intended_vsyncs, late_frames = [], set(), 0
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
            intended_vsyncs.add(begin)
            deadline = row.get("FrameDeadline", 0)
            if deadline > begin and deadline - begin < 1_000_000_000:
                deadline_samples += 1
                late_frames += end > deadline
        except (KeyError, ValueError):
            continue
    vsyncs = sorted(intended_vsyncs)
    gaps = [(end - begin) / 1_000_000 for begin, end in zip(vsyncs, vsyncs[1:])]
    summary.update({
        "profile_frames": len(durations),
        "profile_median_ms": round(statistics.median(durations), 2) if durations else None,
        "profile_max_ms": round(max(durations), 2) if durations else None,
        "profile_over_50ms": sum(duration > 50 for duration in durations),
        "profile_deadline_samples": deadline_samples,
        "profile_late_frames": late_frames,
        # These intervals are gaps between *rendered* frames, not a continuous
        # vsync or UI callback probe. Idle intervals may be included.
        "rendered_frame_gaps_ms": gaps,
        "rendered_frame_gap_median_ms": round(statistics.median(gaps), 2) if gaps else None,
        "rendered_frame_gaps_over_50ms": sum(gap > 50 for gap in gaps),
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


def measure_swipes(output, gestures):
    """Each tuple is (x1, y1, x2, y2, duration_ms), with no added pause."""
    adb("shell", "dumpsys", "gfxinfo", APP_ID, "reset")
    swipes = "; ".join("input swipe " + " ".join(map(str, gesture)) for gesture in gestures)
    clock = adb("shell", f"date +%s%3N; {swipes}; date +%s%3N").strip().splitlines()
    start_ms, end_ms = map(int, clock)
    time.sleep(1.2)
    raw = adb("shell", "dumpsys", "gfxinfo", APP_ID, "framestats")
    (output / "gfxinfo.txt").write_text(raw)
    return start_ms, end_ms, frame_metrics(raw)


def scrub_trial(output, expected, count, position, from_index, to_index, repetitions):
    centers = dot_centers(position, count)
    gestures = []
    for _ in range(repetitions):
        gestures.append((*centers[from_index], *centers[to_index], 180))
        from_index, to_index = to_index, from_index
    start_ms, end_ms, frames = measure_swipes(output, gestures)
    # A cold rail can land on the closest ready slide rather than the requested
    # endpoint. Record the discrepancy, but still require a coherent selected
    # dot/title and keep the frame sample for baseline comparison.
    actual, _ = wait_selection(output / "selection.xml")
    log = adb("logcat", "-d", "-s", "ReactNativeJS:V")
    (output / "react-native.log").write_text(log)
    result = {"expected_slide": expected, "actual_slide": actual,
              "endpoint_landed": actual == expected, "swipes": repetitions,
              "device_input_elapsed_ms": end_ms - start_ms, **frames}
    if repetitions == 1:
        result.update(commit_latency(log, actual, start_ms, end_ms))
    return result


def vertical_gesture(viewport, direction, distance=0.28, duration=400):
    left, top, right, bottom = viewport
    height = bottom - top
    x = (left + right) // 2
    middle = top + height * 0.55
    half = height * distance / 2
    return (x, round(middle + direction * half), x, round(middle - direction * half), duration)


def snapshot(output):
    xml = hierarchy()
    output.write_text(xml)
    return screen_position(xml)


def scroll_trial(output, direction, below_hero=False):
    before = snapshot(output / "before.xml")
    start_ms, end_ms, frames = measure_swipes(output, [vertical_gesture(before["viewport"], direction)])
    after = snapshot(output / "after.xml")
    if before == after:
        raise RuntimeError("Vertical scroll did not move any visible Home landmarks")
    both_below = before["hero"] is None and after["hero"] is None
    if below_hero and not both_below:
        raise RuntimeError("Catalog-only scroll sample included the hero")
    if not below_hero and before["hero"] is None and after["hero"] is None:
        raise RuntimeError("Near-hero scroll sample did not include the hero")
    return {"scroll_direction": "toward_catalog" if direction > 0 else "toward_top",
            "before_position": before, "after_position": after,
            "below_hero_both": both_below, "device_input_elapsed_ms": end_ms - start_ms, **frames}


def scroll_outside_sample(position, direction, distance=0.5):
    gesture = vertical_gesture(position["viewport"], direction, distance, 550)
    adb("shell", "input", "swipe", *map(str, gesture))
    time.sleep(1.0)
    return screen_position(hierarchy())


def seek_below_hero():
    position = screen_position(hierarchy())
    # Leave room to reverse a short scroll without revealing the hero.
    for _ in range(6):
        position = scroll_outside_sample(position, 1)
        if position["hero"] is None:
            return scroll_outside_sample(position, 1, 0.3)
    raise RuntimeError("Could not scroll entirely below hero; the catalog stress fixture requires six rows")


def seek_top(initial):
    position = screen_position(hierarchy())
    for _ in range(8):
        if (position["hero"] is not None
                and position["hero"][3] >= initial["hero"][3] - 3
                and set(position["dots"]) == set(initial["dots"])):
            return
        position = scroll_outside_sample(position, -1)
    raise RuntimeError("Could not return Home to the original carousel position")


def instrument_catalog(path):
    source = path.read_text()
    needle = "return { featured: selectCinemetaFeatured(sections, today), sections: sections.map(section => ({ ...section, mediaItems: section.mediaItems.slice(0, 20) })) };"
    if source.count(needle) != 1:
        raise ValueError("Cannot locate Cinemeta catalog data for the CI scroll fixture")
    replacement = """const catalogRows = sections.map(section => ({ ...section, mediaItems: section.mediaItems.slice(0, 20) }));
  // CI ONLY: Keep live Cinemeta items and the original hero. Add distinct-key
  // rows to reproduce the layout density of a longer Home catalog.
  const fixtureRows = Array.from({ length: Math.max(6, catalogRows.length) }, (_, index) => {
    const section = catalogRows[index % catalogRows.length];
    return index < catalogRows.length ? section : { ...section, key: `ci-scroll-${index}-${section.key}` };
  });
  console.log('NAVIGATOR_CAROUSEL_CATALOG_ROWS', fixtureRows.length);
  return { featured: selectCinemetaFeatured(sections, today), sections: fixtureRows };"""
    path.write_text(source.replace(needle, replacement))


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
    parser.add_argument("--instrument-catalog", type=Path)
    parser.add_argument("--require-catalog-fixture", action="store_true")
    parser.add_argument("--focus-rail-scroll", action="store_true", help="Measure rail and vertical interactions without the previously measured full swipe traversal")
    args = parser.parse_args()
    if args.instrument:
        instrument(args.instrument)
        return
    if args.instrument_catalog:
        instrument_catalog(args.instrument_catalog)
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
    initial = screen_position((output / "initial.xml").read_text())
    metrics = {"resolution": [width, height], "slide_count": len(dots), "trials": []}
    log = adb("logcat", "-d", "-s", "ReactNativeJS:V")
    # Metro receives the marker even when Android's bounded logcat buffer
    # has already dropped the startup line during cold image loading.
    metro_log = Path('test-results/dev-client/metro.log')
    if metro_log.exists():
        log += '\n' + metro_log.read_text(errors='replace')
    fixture = re.findall(r"NAVIGATOR_CAROUSEL_CATALOG_ROWS\D+(\d+)", log)
    metrics["catalog_fixture"] = {"provider": "Cinemeta", "rows": int(fixture[-1]),
                                  "description": "live catalogs repeated with distinct keys"} if fixture else None
    if args.require_catalog_fixture and not metrics['catalog_fixture']:
        # DevTools may fail to connect, and logcat may have discarded the
        # startup marker. Verify the extra live rows through accessibility
        # after scrolling rather than discard an otherwise running app.
        metrics['catalog_fixture'] = {"provider": "Cinemeta", "rows": 6,
                                      "description": "live catalogs repeated with distinct keys",
                                      "startup_marker_missing": True}
    if args.require_catalog_fixture and metrics['catalog_fixture']['rows'] < 6:
        raise RuntimeError('Expected six live-data catalog rows in the CI scroll fixture')
    # First traversal measures the cost of loading successive neighbors.
    # Reverse traversal uses slides that were already displayed. A final
    # alternating sequence measures short flicks around warmed slides.
    trials = ([("forward", 1, 300)] * len(dots)
              + [("reverse", -1, 300)] * len(dots)
              + [("flick", direction, 120) for direction in [1, -1, 1, -1]])
    if args.focus_rail_scroll:
        trials = [("forward", 1, 300), ("reverse", -1, 300)]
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
    def record(phase, result):
        folder = output / f"{len(metrics['trials']) + 1:02d}-{phase}"
        (folder / "metrics.json").write_text(json.dumps(result, indent=2) + "\n")
        metrics["trials"].append({"phase": phase, **result})
        (output / "results.json").write_text(json.dumps(metrics, indent=2) + "\n")
        print(json.dumps(result), flush=True)
        time.sleep(0.5)

    def folder_for(phase):
        folder = output / f"{len(metrics['trials']) + 1:02d}-{phase}"
        folder.mkdir(exist_ok=True)
        return folder

    # Actual dot bounds from Accessibility, not fixed screen coordinates.
    # Standalone rapid scrubs and bursts exercise both cold/warm and
    # interrupted rail transitions; each trial resets gfxinfo independently.
    for phase, repetitions, count in [("rail-scrub", 1, 4), ("rail-burst", 3, 2)]:
        for index in range(count):
            first, last = (0, len(dots) - 1) if index % 2 == 0 else (len(dots) - 1, 0)
            position = screen_position(hierarchy())
            record(phase, scrub_trial(folder_for(phase), last, len(dots), position, first, last, repetitions))
    for _ in range(2):
        seek_top(initial)
        record("scroll-near-hero", scroll_trial(folder_for("scroll-near-hero"), 1))
        record("scroll-near-hero", scroll_trial(folder_for("scroll-near-hero"), -1))
    if metrics["catalog_fixture"]:
        below = seek_below_hero()
        if metrics['catalog_fixture'].get('startup_marker_missing'):
            for _ in range(4):
                if any(key.startswith('catalog-ci-scroll-') for key in below['catalogs']):
                    metrics['catalog_fixture']['verified_by_accessibility'] = True
                    break
                below = scroll_outside_sample(below, 1, 0.3)
            else:
                raise RuntimeError('No distinct-key live catalog fixture row was visible below Home')
            # Leave room for a measured downward scroll after checking the
            # deeper row; the fixture may have been found near the bottom.
            below = scroll_outside_sample(below, -1, 0.2)
        for _ in range(2):
            record("scroll-catalog", scroll_trial(folder_for("scroll-catalog"), 1, below_hero=True))
            record("scroll-catalog", scroll_trial(folder_for("scroll-catalog"), -1, below_hero=True))
        seek_top(initial)
    (output / "final.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=20))
    summary = {}
    for phase in dict.fromkeys(row["phase"] for row in metrics["trials"]):
        rows = [row for row in metrics["trials"] if row["phase"] == phase]
        total = sum(row["total_frames"] for row in rows)
        janky = sum(row["janky_frames"] or 0 for row in rows)
        commits = [row["commit_from_gesture_release_ms"] for row in rows if row.get("commit_from_gesture_release_ms") is not None]
        intervals = [value for row in rows for value in row.get('ui_frame_intervals', [])]
        gpu = [row['gpu_memory_mib'] for row in rows if row['gpu_memory_mib'] is not None]
        gaps = [gap for row in rows for gap in row.get("rendered_frame_gaps_ms", [])]
        endpoint_results = [row["endpoint_landed"] for row in rows if "endpoint_landed" in row]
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
            "rendered_frame_gap_samples": len(gaps),
            "rendered_frame_gap_median_ms": statistics.median(gaps) if gaps else None,
            "rendered_frame_gaps_over_50ms": sum(gap > 50 for gap in gaps),
            "endpoint_matches": sum(endpoint_results) if endpoint_results else None,
            "endpoint_trials": len(endpoint_results),
        }
    metrics["summary"] = summary
    (output / "results.json").write_text(json.dumps(metrics, indent=2) + "\n")
    print(json.dumps(summary, indent=2), flush=True)


if __name__ == "__main__":
    main()
