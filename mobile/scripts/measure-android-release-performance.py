#!/usr/bin/env python3
"""Measure ordinary Android browsing in installed release and development APKs.

No source instrumentation, Metro logs, sign-in, or playback are required. Each
native HWUI window contains only the gesture/navigation and its settle period.
Accessibility queries and screenshots run after the frame sample. Emulator
rendering costs (especially native-bridge translation) are not phone FPS.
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

spec = importlib.util.spec_from_file_location('carousel_hwui', Path(__file__).with_name('measure-android-carousel.py'))
hwui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hwui)
APP = hwui.APP_ID


def nodes(root):
    result = {}
    for node in root.iter('node'):
        identifier = node.get('resource-id', '').rsplit('/', 1)[-1]
        bounds = hwui.visible_bounds(node)
        if identifier and bounds:
            result[identifier] = bounds
    return result


def screenshot(path):
    path.write_bytes(subprocess.check_output(['adb', 'exec-out', 'screencap', '-p'], timeout=20))


def wait_ids(*identifiers, timeout=45):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        try:
            xml = hwui.hierarchy()
            anchors = nodes(ET.fromstring(xml))
            if all(identifier in anchors for identifier in identifiers):
                return xml, anchors
            last = sorted(anchors)
        except (ET.ParseError, subprocess.SubprocessError) as error:
            last = str(error)
        time.sleep(.3)
    raise RuntimeError(f'Visible IDs {identifiers} not verified: {last}')


def center(bounds):
    left, top, right, bottom = bounds
    return (left + right) // 2, (top + bottom) // 2


def swipe(bounds, axis, direction, duration=400, fraction=.44):
    left, top, right, bottom = bounds
    x, y = center(bounds)
    if axis == 'horizontal':
        distance = round((right-left)*fraction/2)
        # Stay inside the artwork, away from the primary button and controls.
        y = round(top+(bottom-top)*.28)
        return (x+distance*direction, y, x-distance*direction, y, duration)
    distance = round((bottom-top)*fraction/2)
    return (x, y+distance*direction, x, y-distance*direction, duration)


def send_swipe(gesture):
    hwui.adb('shell', 'input', 'swipe', *map(str, gesture))


def route(path):
    hwui.adb('shell', 'am', 'start', '-W', '-a', 'android.intent.action.VIEW', '-d', f'navigator-mobile:///{path}', '-p', APP)


def title_marker(xml):
    for node in ET.fromstring(xml).iter('node'):
        if node.get('resource-id', '').rsplit('/', 1)[-1] == 'title-detail-name':
            return node.get('content-desc') or node.get('text')
    return None


def measure(folder, action):
    folder.mkdir(parents=True, exist_ok=True)
    hwui.adb('shell', 'dumpsys', 'gfxinfo', APP, 'reset')
    started = time.monotonic()
    action()
    duration = round((time.monotonic()-started)*1000)
    time.sleep(1.2)
    raw = hwui.adb('shell', 'dumpsys', 'gfxinfo', APP, 'framestats')
    (folder/'gfxinfo.txt').write_text(raw)
    return {'action_wall_ms': duration, **hwui.frame_metrics(raw)}


def verify_move(before, after, viewport):
    # Scroll containers and fixed overlays do not establish content movement.
    # Detail and Home both expose stable, test-ID-labelled descendants.
    keys = set(before) | set(after)
    relevant = lambda key: key not in {viewport, 'title-detail-page', 'title-detail-back', 'title-detail-compact-name'} and (
        key.startswith(('hero-', 'catalog-', 'media-card-', 'title-detail-', 'episode-', 'cast-', 'company-')))
    moved = [key for key in sorted(keys) if relevant(key) and before.get(key) != after.get(key)]
    if not moved:
        raise RuntimeError(f'Scroll did not change visible landmarks in {viewport}')
    return moved


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--variant', required=True)
    parser.add_argument('--home-only', action='store_true', help='Measure only Home; useful on a physical device')
    parser.add_argument('--tap-only-rail', action='store_true', help='Historical APKs have tap-only carousel dots')
    parser.add_argument('--rapid-swipes', action='store_true', help='Also verify interrupted same-direction swipe bursts after rail scrubbing')
    args = parser.parse_args()
    output = args.output
    output.mkdir(parents=True, exist_ok=True)
    results = {'variant': args.variant, 'trials': [], 'metric': 'Android native HWUI frame timing, not presented FPS'}
    result_path = output/'results.json'
    fails = []

    def record(phase, action, verification):
        folder = output/f'{len(results["trials"])+1:02d}-{phase}'
        trial = {'phase': phase, 'verified': False}
        try:
            trial.update(measure(folder, action))
            trial.update(verification(folder))
            trial['verified'] = True
        except (RuntimeError, ValueError, subprocess.SubprocessError, ET.ParseError) as error:
            trial['error'] = str(error)
            fails.append(phase)
        results['trials'].append(trial)
        folder.mkdir(parents=True, exist_ok=True)
        try:
            screenshot(folder/'screen.png')
        except subprocess.SubprocessError as error:
            trial['screenshot_error'] = str(error)
        (folder/'metrics.json').write_text(json.dumps(trial, indent=2)+'\n')
        result_path.write_text(json.dumps(results, indent=2)+'\n')
        print(json.dumps(trial), flush=True)
        return trial['verified']

    def selection(folder, expected):
        actual, dots = hwui.wait_selection(folder/'selection.xml', timeout=20)
        # A cold flick may finish after the initial verification snapshot.
        # Confirm the destination before accepting the sample.
        if actual != expected:
            actual, dots = hwui.wait_selection(folder/'selection.xml', expected, timeout=10)
        return {'actual_slide': actual, 'expected_slide': expected, 'slide_count': len(dots)}

    def confirm_detail(folder, expected_title):
        deadline = time.monotonic() + 45
        last = None
        while time.monotonic() < deadline:
            xml, _ = wait_ids('title-detail-page', 'title-detail-name', timeout=10)
            (folder/'selection.xml').write_text(xml)
            last = title_marker(xml)
            if last and expected_title.casefold() in last.casefold():
                return {'visible_ids': ['title-detail-page', 'title-detail-name'], 'title': last}
            time.sleep(.3)
        raise RuntimeError(f'Expected title {expected_title!r}, got {last!r}')

    def scroll_trial(phase, viewport, direction):
        xml, before = wait_ids(viewport)
        gesture = swipe(before[viewport], 'vertical', direction)
        def verify(folder):
            after_xml, after = wait_ids(viewport)
            (folder/'before.xml').write_text(xml)
            (folder/'after.xml').write_text(after_xml)
            return {'moved_landmarks': verify_move(before, after, viewport), 'scroll_direction': direction}
        return record(phase, lambda: send_swipe(gesture), verify)

    def home():
        xml, anchors = wait_ids('home-scroll', 'hero-primary', timeout=90)
        time.sleep(8)
        screenshot(output/'initial.png')
        selected, dots = hwui.selected_slide(hwui.hierarchy())
        for direction in [1, -1, 1, -1]:
            xml, anchors = wait_ids('home-hero', 'hero-primary')
            selected, dots = hwui.selected_slide(xml)
            expected = (selected+direction)%len(dots)
            gesture = swipe(anchors['home-hero'], 'horizontal', direction, duration=300, fraction=.66)
            record('carousel', lambda: send_swipe(gesture), lambda folder: selection(folder, expected))
        # Direct taps are supported by both historical and current releases.
        for expected in [len(dots)-1, 0]:
            xml, _ = wait_ids('home-hero', 'hero-primary')
            centers = hwui.dot_centers(hwui.screen_position(xml), len(dots))
            record('rail-tap', lambda: hwui.adb('shell', 'input', 'tap', *map(str, centers[expected])), lambda folder: selection(folder, expected))
        if not args.tap_only_rail:
            # Current releases also support physical drag scrubbing. Use real
            # touch-target bounds and verify the final selected detent.
            for start, end, repeats in [(0, len(dots)-1, 1), (len(dots)-1, 0, 1), (0, len(dots)-1, 3), (len(dots)-1, 0, 3)]:
                xml, _ = wait_ids('home-hero', 'hero-primary')
                centers = hwui.dot_centers(hwui.screen_position(xml), len(dots))
                gestures = []
                for _ in range(repeats):
                    gestures.append((*centers[start], *centers[end], 180))
                    start, end = end, start
                def scrub():
                    commands = '; '.join('input swipe ' + ' '.join(map(str, gesture)) for gesture in gestures)
                    hwui.adb('shell', commands)
                record('rail-burst' if repeats > 1 else 'rail-scrub', scrub, lambda folder: selection(folder, start))
        if args.rapid_swipes:
            for direction in [1, -1, 1]:
                xml, anchors = wait_ids('home-hero', 'hero-primary')
                selected, dots = hwui.selected_slide(xml)
                expected = (selected + 3 * direction) % len(dots)
                gesture = swipe(anchors['home-hero'], 'horizontal', direction, duration=160, fraction=.66)
                command = '; '.join(['input swipe ' + ' '.join(map(str, gesture))] * 3)
                record('swipe-burst', lambda: hwui.adb('shell', command), lambda folder: selection(folder, expected))
        for direction in [1, -1, 1, -1]:
            scroll_trial('home-scroll', 'home-scroll', direction)

    def detail(kind, id_, prefix, expected_title):
        # Use the same live title IDs in both revisions, independent of the
        # featured catalog's daily ordering. No authenticated requests.
        success = record(f'{prefix}-navigation', lambda: route(f'{kind}/{id_}'),
                         lambda folder: confirm_detail(folder, expected_title))
        if not success:
            return
        # Isolate warm browsing from initial metadata/artwork loading.
        time.sleep(8)
        for direction in [1, -1, 1, -1]:
            scroll_trial(f'{prefix}-scroll', 'title-detail-scroll', direction)

    try:
        home()
        if not args.home_only:
            detail('movie', 'tt1375666', 'movie', 'Inception')
            detail('series', 'tt7631058', 'series', 'The Rings of Power')
    finally:
        summaries = {}
        for phase in dict.fromkeys(trial['phase'] for trial in results['trials']):
            rows = [trial for trial in results['trials'] if trial['phase'] == phase]
            valid = [row for row in rows if row.get('verified') and row.get('total_frames')]
            total = sum(row['total_frames'] for row in valid)
            gaps = [gap for row in valid for gap in row['rendered_frame_gaps_ms']]
            summaries[phase] = {
                'attempts': len(rows), 'verified': len(valid), 'total_frames': total,
                'jank_percent': round(100*sum(row['janky_frames'] for row in valid)/total, 1) if total else None,
                'median_hwui_frame_ms': round(statistics.median(row['profile_median_ms'] for row in valid), 2) if valid else None,
                'worst_hwui_frame_ms': max((row['profile_max_ms'] for row in valid), default=None),
                'median_rendered_frame_gap_ms': round(statistics.median(gaps), 2) if gaps else None,
                'rendered_frame_gaps_over_50ms': sum(gap > 50 for gap in gaps),
                'rendered_frame_gap_samples': len(gaps),
            }
        results['summary'] = summaries
        result_path.write_text(json.dumps(results, indent=2)+'\n')
        print(json.dumps(summaries, indent=2), flush=True)
    if fails:
        raise RuntimeError(f'Unverified interactions: {fails}; see per-trial evidence')


if __name__ == '__main__':
    main()
