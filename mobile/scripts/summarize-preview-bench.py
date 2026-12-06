#!/usr/bin/env python3
"""Prints a Markdown table of seek preview benchmark rows.

Usage: summarize-preview-bench.py ROWS [ROWS...]

Each column is one run (platform, engine and origin profile). Times are in
milliseconds; 6000 means no picture within the limit.
"""
import json
import statistics
import sys
from pathlib import Path


def load(paths):
    runs = {}
    for path in paths:
        if not Path(path).exists():
            continue
        for line in Path(path).read_text().splitlines():
            try:
                row = json.loads(line)
            except ValueError:
                continue
            key = f"{row.get('platform')} {row.get('engine')} {row.get('label')}"
            runs.setdefault(key, []).append(row)
    return runs


def pick(rows, scenario, **match):
    return [row for row in rows if row.get('scenario') == scenario and all(row.get(k) == v for k, v in match.items())]


def ms(value):
    return '' if value is None else f'{round(value)}'


def median(values):
    values = [value for value in values if value is not None]
    return statistics.median(values) if values else None


def metrics(rows):
    one = lambda scenario, field, **match: (pick(rows, scenario, **match) or [{}])[0].get(field)
    pictures = lambda scenario: sum(1 for row in pick(rows, scenario) if row.get('image'))
    jump = pick(rows, 'jump-scrub')
    later = pick(rows, 'later-hover')
    hunt = pick(rows, 'watched-hover')
    origin = {row.get('phase'): row for row in pick(rows, 'origin')}
    opened = {row.get('phase'): row for row in pick(rows, 'open')}
    paths = {row.get('phase'): row.get('path') + (f" ({row['reason']})" if row.get('reason') else '') for row in pick(rows, 'path')}
    failures = one('summary', 'failures') or []
    return [
        ('Player opened (main, fast, watched)', ' / '.join(
            ('yes' if opened.get(phase, {}).get('ok') else 'no') + (' (failed)' if opened.get(phase, {}).get('failed') else '')
            for phase in ('main', 'fast', 'watched'))),
        ('Preview path (main, fast, watched)', ' / '.join(paths.get(phase) or 'old' for phase in ('main', 'fast', 'watched'))),
        ('First hover', ms(one('first-hover', 'ms'))),
        ('Same keyframe again', ms(one('cached-intra-gop', 'ms'))),
        ('Later hovers, median', ms(median([row.get('ms') for row in later]))),
        ('Later hovers with a picture', f'{pictures("later-hover")} of {len(later)}'),
        ('Jump, first picture in new area, median', ms(median([row.get('firstMs') for row in jump]))),
        ('Jump, final picture, median', ms(median([row.get('settleMs') for row in jump]))),
        ('Continuous scrub, final picture', ms(one('continuous-scrub', 'settleMs'))),
        ('Continuous scrub, pictures while moving', str(one('continuous-scrub', 'picturesDuringMotion') or 0)),
        ('After a seek', ms(one('after-seek', 'ms'))),
        ('After idle, seen before', ms(one('after-idle', 'ms'))),
        ('After idle, new position', ms(one('after-idle-uncached', 'ms'))),
        ('Fast sweep, final picture', ms(one('fast-scrub', 'settleMs'))),
        ('Fast sweep, passed frames shown', str(one('fast-scrub', 'passedKeyframesShown') or 0)),
        ('Watched: frames kept after 90 s', str(one('watched-grid', 'frames') or 0)),
        ('Watched: picture at once', f'{sum(1 for row in hunt if row.get("instant"))} of {len(hunt)}'),
        ('Watched: useful picture, median', ms(median([row.get('usefulMs') for row in hunt]))),
        ('Watched: exact picture, median', ms(median([row.get('exactMs') for row in hunt]))),
        ('Slow local scrub, frames while moving', str(one('local-scrub', 'keyframesShownWhileMoving') or 0)),
        ('Slow local scrub, final picture', ms(one('local-scrub', 'settleMs'))),
        ('Origin connections (main, fast, watched)', ' / '.join(str(origin.get(phase, {}).get('connections', '')) for phase in ('main', 'fast', 'watched'))),
        ('Origin MB (main, fast, watched)', ' / '.join(
            f"{origin[phase]['bytes'] / 1e6:.0f}" if phase in origin else '' for phase in ('main', 'fast', 'watched'))),
        ('Checks over the limit', str(len(failures))),
    ]


def main():
    runs = load(sys.argv[1:])
    if not runs:
        print('No seek preview benchmark rows were recorded.')
        return
    keys = sorted(runs)
    table = {key: metrics(runs[key]) for key in keys}
    names = [name for name, _ in table[keys[0]]]
    print('| Metric | ' + ' | '.join(keys) + ' |')
    print('| --- | ' + ' | '.join('---:' for _ in keys) + ' |')
    for index, name in enumerate(names):
        print(f'| {name} | ' + ' | '.join(table[key][index][1] for key in keys) + ' |')
    for key in keys:
        errors = pick(runs[key], 'error')
        for row in errors:
            print(f"\n{key}: error: {row.get('message')}")


if __name__ == '__main__':
    main()
