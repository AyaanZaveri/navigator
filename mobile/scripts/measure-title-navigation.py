#!/usr/bin/env python3
"""CI-only diagnostics: time committed taps to destination layout callbacks.

These are JS callback timestamps, not native touch-to-photon measurements.
Instrument only a disposable preview checkout, before Metro bundles the app.
"""
import argparse
import json
import re
import statistics
from pathlib import Path

MARKER = 'NAVIGATOR_TITLE_NAV'
EVENT = re.compile(r'NAVIGATOR_TITLE_NAV\s+(press|arrival|detail)\s+(\S+)\s+(\d{13})\s+(\S+)')


def replace(path, before, after):
    text = path.read_text()
    if text.count(before) != 1:
        raise RuntimeError(f'Expected one navigation instrumentation point in {path}: {before}')
    path.write_text(text.replace(before, after, 1))


def instrument(root):
    for filename, source in [('components/media/media-card.tsx', 'poster'), ('components/home/continue-watching.tsx', 'resume')]:
        replace(root / filename, "onPress={() => { zoomLayer.activate(); triggerHaptic('selection'); onOpen(item); }}",
                "onPress={() => { console.log(`NAVIGATOR_TITLE_NAV press ${item.type}:${item.id} ${Date.now()} " + source + "`); zoomLayer.activate(); triggerHaptic('selection'); onOpen(item); }}")
    replace(root / 'components/home/home-hero.tsx', 'onPress={() => { offerTitleArtworkHandoff(mediaKey(entry), activeArtwork); zoomLayer.activate(); onPrepare(entry); }}',
            'onPress={() => { console.log(`NAVIGATOR_TITLE_NAV press ${entry.type}:${entry.id} ${Date.now()} hero`); offerTitleArtworkHandoff(mediaKey(entry), activeArtwork); zoomLayer.activate(); onPrepare(entry); }}')
    replace(root / 'app/(tabs)/index.tsx', 'const open = useCallback((item: MediaItem) => {\n    prepareTitle(item);',
            'const open = useCallback((item: MediaItem) => {\n    console.log(`NAVIGATOR_TITLE_NAV press ${item.type}:${item.id} ${Date.now()} hero`);\n    prepareTitle(item);')
    replace(root / 'components/details/media-detail-route.tsx', 'testID="title-detail-arrival" onLayout={onLayout}',
            'testID="title-detail-arrival" onLayout={() => { if (item) console.log(`NAVIGATOR_TITLE_NAV arrival ${item.type}:${item.id} ${Date.now()} layout`); onLayout(); }}')
    replace(root / 'components/details/media-detail-screen.tsx', 'testID="title-detail-content" style=',
            'testID="title-detail-content" onLayout={() => console.log(`NAVIGATOR_TITLE_NAV detail ${type}:${id} ${Date.now()} layout`)} style=')


def report(log):
    pending = {}
    samples = []
    for event, identity, timestamp, source in EVENT.findall(log):
        now = int(timestamp)
        if event == 'press':
            if identity in pending:
                samples.append(pending.pop(identity))
            pending[identity] = {'title': identity, 'source': source, 'press_at_ms': now, 'arrival_ms': None, 'detail_ms': None}
        elif identity in pending:
            sample = pending[identity]
            elapsed = now - sample['press_at_ms']
            if elapsed < 0:
                continue
            if event == 'arrival' and sample['arrival_ms'] is None:
                sample['arrival_ms'] = elapsed
            elif event == 'detail' and sample['detail_ms'] is None:
                sample['detail_ms'] = elapsed
            # With one mounted tree, the two native layout callbacks can
            # arrive in either order in the same commit.
            if sample['arrival_ms'] is not None and sample['detail_ms'] is not None:
                samples.append(pending.pop(identity))
    samples.extend(pending.values())
    completed = [sample for sample in samples if sample['arrival_ms'] is not None and sample['detail_ms'] is not None]
    return {
        'measurement': 'Committed JS tap to native layout callback, not first presented frame',
        'sample_count': len(completed),
        'arrival_median_ms': statistics.median([sample['arrival_ms'] for sample in completed]) if completed else None,
        'detail_median_ms': statistics.median([sample['detail_ms'] for sample in completed]) if completed else None,
        'samples': samples,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    patch = commands.add_parser('instrument')
    patch.add_argument('--root', type=Path, default=Path(__file__).resolve().parent.parent)
    metrics = commands.add_parser('report')
    metrics.add_argument('metro_log', type=Path)
    metrics.add_argument('output', type=Path)
    args = parser.parse_args()
    if args.command == 'instrument':
        if __import__('os').environ.get('GITHUB_ACTIONS') != 'true':
            parser.error('Instrumentation is only for the disposable GitHub Actions checkout')
        instrument(args.root)
        return
    result = report(args.metro_log.read_text(errors='replace'))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps(result, indent=2))
    if not result['sample_count']:
        raise SystemExit('No complete tap-to-layout samples were collected')


if __name__ == '__main__':
    main()
