#!/usr/bin/env python3
"""Choose the latest compatible single-display iOS simulator for UI CI."""
import argparse
import json
import re
import sys


def select_simulator(available, family):
    candidates = []
    for runtime, devices in available['devices'].items():
        match = re.search(r'\.iOS-(\d+(?:-\d+)*)$', runtime)
        if not match:
            continue
        version = tuple(map(int, match.group(1).split('-')))
        for device in devices:
            name = device['name']
            if not name.startswith(family) or not device.get('isAvailable', True):
                continue
            # One-screen Maestro and simctl capture flows cannot interpret the
            # dual-display iPhone Duo's viewport or choose its primary display.
            if family == 'iPhone' and 'duo' in (name + ' ' + (device.get('deviceTypeIdentifier') or '')).lower():
                continue
            candidates.append((version, runtime, device))
    if not candidates:
        raise ValueError(f'No compatible single-display {family} simulator is available')
    version, runtime, device = max(candidates, key=lambda candidate: candidate[0])
    return {**device, 'runtime': runtime, 'version': '.'.join(map(str, version))}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('family', choices=['iPhone', 'iPad'])
    parser.add_argument('--json', action='store_true', help='Print device and runtime metadata instead of the UUID')
    args = parser.parse_args()
    try:
        selected = select_simulator(json.load(sys.stdin), args.family)
    except ValueError as error:
        parser.exit(1, f'{error}\n')
    print(json.dumps(selected, indent=2) if args.json else selected['udid'])
