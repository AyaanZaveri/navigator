#!/usr/bin/env python3
"""Swipe iOS simulator Home with Maestro and collect carousel UI callback timing.

The trace uses shared instrumentation with Android. It does not measure actual
frame presentation; Android HWUI jank and these iOS values are not equivalent.
"""
import argparse
import importlib.util
import json
import re
import statistics
import subprocess
import time
from pathlib import Path

spec = importlib.util.spec_from_file_location('carousel_frame_probe', Path(__file__).with_name('carousel-frame-probe.py'))
probe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(probe)


def instrument_hero(path):
    source = path.read_text()
    needle = 'const entry = items[selection % Math.max(1, items.length)];'
    source = probe.replace_once(source, needle, needle + "\n  useLayoutEffect(() => { console.log('NAVIGATOR_CAROUSEL_COMMIT', selection, Date.now()); }, [selection]);")
    # Count is emitted after React has received the live featured catalog.
    source = probe.replace_once(source, needle, needle + "\n  useLayoutEffect(() => { console.log('NAVIGATOR_CAROUSEL_COUNT', items.length); }, [items.length]);")
    path.write_text(source)


def log_text(log):
    return log.read_text(errors='replace')


def flow_source(direction, duration, expected):
    start, end = ('86%,28%', '20%,28%') if direction > 0 else ('20%,28%', '86%,28%')
    return f'''appId: app.navigator.mobile
---
- swipe:
    start: {start}
    end: {end}
    duration: {duration}
- extendedWaitUntil:
    visible:
      id: hero-current-{expected}
    timeout: 20000
'''


def selected_index_from_hierarchy(folder):
    """A failed visual assertion leaves a snapshot of the actual selected UI."""
    candidates = sorted(folder.glob('**/screen-hierarchy/*.json'), key=lambda path: path.stat().st_mtime, reverse=True)
    if not candidates:
        return None
    try:
        tree = json.loads(candidates[0].read_text())
    except (OSError, ValueError):
        return None
    current = set()
    stack = [tree]
    while stack:
        node = stack.pop()
        identifier = node.get('attributes', {}).get('resource-id', '')
        match = re.fullmatch(r'hero-current-(\d+)', identifier)
        if match:
            current.add(int(match[1]))
        stack.extend(node.get('children', []))
    return next(iter(current)) if len(current) == 1 else None


def gesture_diagnostics(log):
    starts = [int(value) for value in re.findall(r'NAVIGATOR_CAROUSEL_GESTURE_START\D+(\d{13})', log)]
    releases = []
    for value in re.findall(r'NAVIGATOR_CAROUSEL_GESTURE_RELEASE\s+(\{[^\n]*?\})', log):
        try:
            releases.append(json.loads(value))
        except ValueError:
            continue
    return {'gesture_start_count': len(starts), 'gesture_releases': releases}


def trial_result(phase, selected, expected, duration, log, driver, observed):
    commits = probe.react_commits(log)
    actual = commits[-1][0] if commits else observed if observed is not None else selected
    # The most recent React selection controls the next interaction. Record
    # the independent hierarchy snapshot as well; stale or contradictory
    # observations are a failure, not a valid successful latency sample.
    verified = driver == 'passed' and actual == expected and observed in (None, expected)
    matches = [row for row in probe.probes(log) if row['index'] == expected]
    timing = probe.metrics(matches[-1], commits) if verified and matches else {}
    complete = bool(timing.get('ui_callback_samples') and timing.get('release_to_react_commit_ms') is not None)
    return {'phase': phase, 'start_slide': selected, 'expected_slide': expected, 'actual_slide': actual,
            'hierarchy_slide': observed, 'driver': driver, 'selection_verified': verified,
            'timing_complete': complete, 'input_duration_ms': duration,
            **gesture_diagnostics(log), **timing}


def run(device, output, metro_log):
    output.mkdir(parents=True, exist_ok=True)
    subprocess.run(['xcrun', 'simctl', 'ui', device, 'appearance', 'dark'], check=True, timeout=20)
    time.sleep(8)
    counts = re.findall(r'NAVIGATOR_CAROUSEL_COUNT\D+(\d+)', log_text(metro_log))
    if not counts or int(counts[-1]) < 3:
        raise RuntimeError('Expected a live carousel with at least three slides')
    count = int(counts[-1])
    commits = probe.react_commits(log_text(metro_log))
    if not commits or commits[-1][0] != 0:
        raise RuntimeError('Expected a fresh Home carousel at slide zero')
    selected = 0
    last_commit_seen = commits[-1][1]
    subprocess.run(['xcrun', 'simctl', 'io', device, 'screenshot', str(output / 'initial.png')], check=True, timeout=20)
    trials = ([('forward', 1, 300)] * count + [('reverse', -1, 300)] * count
              + [('flick', direction, 120) for direction in [1, -1, 1, -1]])
    result = {'slide_count': count, 'metric': 'Reanimated UI-runtime frame callback delivery, not compositor presentation', 'trials': []}
    for seq, (phase, direction, duration) in enumerate(trials, 1):
        # An image-gated transition from the previous swipe may settle late.
        # Re-read the current committed index rather than following a fixed
        # list of expectations after a failure.
        commits = probe.react_commits(log_text(metro_log))
        if commits and commits[-1][1] > last_commit_seen:
            selected = commits[-1][0]
            last_commit_seen = commits[-1][1]
        destination = (selected + direction) % count
        folder = output / f'{seq:02d}-{phase}'
        folder.mkdir(exist_ok=True)
        flow = folder / 'swipe.yaml'
        flow.write_text(flow_source(direction, duration, destination))
        offset = metro_log.stat().st_size
        print(f'{phase}: attempt swipe {selected} -> {destination}', flush=True)
        try:
            run_result = subprocess.run(['maestro', 'test', '--device', device, '--test-output-dir', str(folder / 'maestro'), str(flow)], check=False, timeout=100)
            driver = 'passed' if run_result.returncode == 0 else 'failed'
        except subprocess.TimeoutExpired:
            driver = 'timeout'
        # Read logs from this isolated gesture only. Wait for the Metro output
        # bridge without triggering another accessibility check or frame probe.
        deadline = time.monotonic() + (8 if driver == 'passed' else 2)
        while time.monotonic() < deadline:
            with metro_log.open('rb') as handle:
                handle.seek(offset)
                log = handle.read().decode(errors='replace')
            matches = [row for row in probe.probes(log) if row['index'] == destination]
            if matches and any(index == destination for index, _ in probe.react_commits(log)):
                break
            time.sleep(0.2)
        (folder / 'metro.log').write_text(log)
        observed = destination if driver == 'passed' else selected_index_from_hierarchy(folder / 'maestro')
        row = trial_result(phase, selected, destination, duration, log, driver, observed)
        (folder / 'metrics.json').write_text(json.dumps(row, indent=2) + '\n')
        result['trials'].append(row)
        (output / 'results.json').write_text(json.dumps(result, indent=2) + '\n')
        print(json.dumps(row), flush=True)
        selected = row['actual_slide']
        commits = probe.react_commits(log)
        if commits:
            last_commit_seen = max(last_commit_seen, commits[-1][1])
        time.sleep(0.5)
    subprocess.run(['xcrun', 'simctl', 'io', device, 'screenshot', str(output / 'final.png')], check=True, timeout=20)
    summary = {}
    for phase in ('forward', 'reverse', 'flick'):
        rows = [row for row in result['trials'] if row['phase'] == phase]
        measured = [row for row in rows if row['selection_verified'] and row['timing_complete']]
        intervals = [interval for row in measured for interval in row['ui_frame_intervals']]
        summary[phase] = {'trials': len(rows), 'selection_verified': sum(row['selection_verified'] for row in rows),
                          'timing_samples': len(measured), 'ui_callback_samples': len(intervals),
                          'median_ui_callback_interval_ms': round(statistics.median(intervals), 2) if intervals else None,
                          'ui_callback_over_25ms': sum(v > 25 for v in intervals),
                          'ui_callback_over_50ms': sum(v > 50 for v in intervals),
                          'max_ui_callback_interval_ms': round(max(intervals), 2) if intervals else None,
                          'median_release_to_ui_finish_ms': statistics.median(row['release_to_ui_finish_ms'] for row in measured) if measured else None,
                          'median_release_to_react_commit_ms': statistics.median(row['release_to_react_commit_ms'] for row in measured) if measured else None}
    result['summary'] = summary
    (output / 'results.json').write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps(summary, indent=2), flush=True)
    if any(not row['selection_verified'] or not row['timing_complete'] for row in result['trials']):
        raise RuntimeError('One or more swipes failed selection verification or timing; see preserved per-trial results')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--instrument', type=Path)
    parser.add_argument('--device')
    parser.add_argument('--output', type=Path)
    parser.add_argument('--metro-log', type=Path)
    args = parser.parse_args()
    if args.instrument:
        instrument_hero(args.instrument)
        return
    if not args.device or not args.output or not args.metro_log:
        parser.error('--device, --output, and --metro-log are required')
    run(args.device, args.output, args.metro_log)


if __name__ == '__main__':
    main()
