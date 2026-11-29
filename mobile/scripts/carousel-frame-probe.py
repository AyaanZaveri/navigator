#!/usr/bin/env python3
"""CI-only, cross-platform carousel UI-runtime frame callback probe.

Delivery intervals are the spacing of Reanimated UI-runtime callbacks during a
real gesture and its settle. They are NOT compositor frame presentation times.
Collect on the UI runtime and report once at successful slide commit; no
per-frame JS thread calls or console output. Application source is patched only
in the disposable CI checkout and never committed with the probe enabled.
"""
import argparse
import json
import re
import statistics
from pathlib import Path

MARKER = 'NAVIGATOR_CAROUSEL_UI_PROBE'
COMMIT = 'NAVIGATOR_CAROUSEL_COMMIT'


def replace_once(text, source, target):
    if text.count(source) != 1:
        raise ValueError(f'Expected exactly one probe insertion point: {source!r}')
    return text.replace(source, target, 1)


def instrument_hook(path, diagnostics=False):
    source = path.read_text()
    source = replace_once(source, 'export function useHeroCarousel(', '''function reportCarouselUIProbe(index: number, startAt: number, releaseAt: number, finishAt: number, intervals: number[]) {
  console.log('NAVIGATOR_CAROUSEL_UI_PROBE ' + JSON.stringify({ index, startAt, releaseAt, finishAt, intervals }));
}

export function useHeroCarousel(''')
    if diagnostics:
        source = replace_once(source, 'export function useHeroCarousel(', '''function reportCarouselGestureStart(startAt: number) {
  console.log('NAVIGATOR_CAROUSEL_GESTURE_START ' + startAt);
}

function reportCarouselGestureRelease(startAt: number, releaseAt: number, success: boolean, translation: number, velocity: number, snap: number, next: number, ready: boolean) {
  console.log('NAVIGATOR_CAROUSEL_GESTURE_RELEASE ' + JSON.stringify({ startAt, releaseAt, success, translation, velocity, snap, next, ready }));
}

export function useHeroCarousel(''')
    marker = '  const [selection, setSelection] = useState(0);'
    source = replace_once(source, marker, marker + '''
  const probe = useSharedValue({ startAt: 0, releaseAt: 0, lastFrame: -1, intervals: [] as number[] });
  const probeFrame = useFrameCallback(({ timestamp }) => {
    'worklet';
    if (probe.get().startAt === 0) return;
    probe.modify(value => {
      if (value.lastFrame >= 0 && timestamp > value.lastFrame && value.intervals.length < 1200) {
        value.intervals.push(timestamp - value.lastFrame);
      }
      if (timestamp > value.lastFrame) value.lastFrame = timestamp;
      return value;
    });
  }, false);
  useEffect(() => {
    probeFrame.setActive(focused);
    return () => probeFrame.setActive(false);
  }, [focused, probeFrame]);''')
    marker = '    if (index !== committed.get()) {'
    source = replace_once(source, marker, marker + '''
      const measurement = probe.get();
      if (measurement.startAt > 0) {
        scheduleOnRN(reportCarouselUIProbe, index, measurement.startAt, measurement.releaseAt, Date.now(), measurement.intervals);
        probe.set({ startAt: 0, releaseAt: 0, lastFrame: -1, intervals: [] });
      }''')
    # Scope gesture instrumentation to the hero pan, not rail scrub gestures.
    before, marker, pan = source.partition('  const pan = useMemo(() => Gesture.Pan()')
    if not marker:
        raise ValueError('Cannot locate hero pan gesture')
    pan = replace_once(pan, '    .onStart(() => {', '''    .onStart(() => {
      probe.set({ startAt: Date.now(), releaseAt: 0, lastFrame: -1, intervals: [] });''')
    pan = replace_once(pan, '    .onEnd((event, success) => {', '''    .onEnd((event, success) => {
      probe.modify(value => { value.releaseAt = Date.now(); return value; });''')
    if diagnostics:
        start = '      probe.set({ startAt: Date.now(), releaseAt: 0, lastFrame: -1, intervals: [] });'
        pan = replace_once(pan, start, start + '\n      scheduleOnRN(reportCarouselGestureStart, probe.get().startAt);')
        release = '      const advances = !!snap && readyArtwork.get().includes(next);'
        if release not in pan:
            release = '      const advances = !!snap && (ANDROID && swipePreviewActive.get() ? readyPreview.get() : readyArtwork.get()).includes(next);'
        pan = replace_once(pan, release, release + '''
      const sample = probe.get();
      scheduleOnRN(reportCarouselGestureRelease, sample.startAt, sample.releaseAt, success, event.translationX, event.velocityX, snap, next, advances);''')
    path.write_text(before + marker + pan)


def probes(log):
    """Read marker JSON only, ignoring unrelated warnings and color escapes."""
    result = []
    for match in re.finditer(rf'{MARKER}\s+(\{{[^\n]*?\}})', log):
        try:
            row = json.loads(match[1])
            if isinstance(row.get('index'), int) and row.get('releaseAt', 0) >= row.get('startAt', 1) > 0:
                if row.get('finishAt', 0) >= row['releaseAt'] and all(isinstance(v, (int, float)) and v > 0 for v in row.get('intervals', [])):
                    result.append(row)
        except (ValueError, TypeError):
            continue
    return result


def react_commits(log):
    return [(int(index), int(timestamp)) for index, timestamp in re.findall(rf'{COMMIT}\D+(\d+)\D+(\d{{13}})', log)]


def metrics(row, commits):
    intervals = row['intervals']
    finish = row['finishAt']
    commit = next((stamp for index, stamp in commits if index == row['index'] and stamp >= finish), None)
    return {
        'ui_frame_intervals': intervals,
        'ui_callback_samples': len(intervals),
        'ui_callback_median_ms': round(statistics.median(intervals), 2) if intervals else None,
        'ui_callback_over_25ms': sum(v > 25 for v in intervals),
        'ui_callback_over_50ms': sum(v > 50 for v in intervals),
        'ui_callback_max_ms': round(max(intervals), 2) if intervals else None,
        'gesture_activity_ms': row['releaseAt'] - row['startAt'],
        'release_to_ui_finish_ms': finish - row['releaseAt'],
        'release_to_react_commit_ms': commit - row['releaseAt'] if commit is not None else None,
    }


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('hook', type=Path, help='use-hero-carousel.ts in CI checkout')
    parser.add_argument('--diagnostics', action='store_true', help='Log pan start/release even if no slide commit follows')
    args = parser.parse_args()
    instrument_hook(args.hook, args.diagnostics)
