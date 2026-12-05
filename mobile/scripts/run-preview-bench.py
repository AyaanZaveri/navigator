#!/usr/bin/env python3
"""Runs the seek preview benchmark on a disposable CI simulator or emulator.

Usage:
  run-preview-bench.py android ROWS OUTPUT MEDIA_URL REPORT_URL LABEL
  run-preview-bench.py ios ROWS OUTPUT MEDIA_URL REPORT_URL LABEL --device UDID

The app posts its rows to the collector, which appends them to ROWS. This
script opens the benchmark route, waits for the row that ends the run, and
saves a screenshot. It never touches a physical device.
"""
import argparse
import json
import shlex
import subprocess
import time
import urllib.parse
from pathlib import Path

APP_ID = 'app.navigator.mobile'
OPEN_LIMIT = 90
RUN_LIMIT = 20 * 60


def command(args, timeout=60, check=True, **kwargs):
    return subprocess.run(args, timeout=timeout, check=check, **kwargs)


def rows(path, label):
    if not path.exists():
        return []
    found = []
    for line in path.read_text().splitlines():
        try:
            row = json.loads(line)
        except ValueError:
            continue
        if row.get('label') == label:
            found.append(row)
    return found


def wait_for(path, label, scenario, limit):
    deadline = time.monotonic() + limit
    while time.monotonic() < deadline:
        if any(row.get('scenario') == scenario for row in rows(path, label)):
            return True
        time.sleep(2)
    return False


def screenshot(platform, device, target):
    try:
        if platform == 'android':
            with target.open('wb') as image:
                command(['adb', 'exec-out', 'screencap', '-p'], timeout=20, stdout=image)
        else:
            command(['xcrun', 'simctl', 'io', device, 'screenshot', str(target)], timeout=60)
    except subprocess.SubprocessError as error:
        print(f'Screenshot unavailable: {error}', flush=True)


def stop(platform, device):
    if platform == 'android':
        command(['adb', 'shell', 'am', 'force-stop', APP_ID], check=False)
    else:
        command(['xcrun', 'simctl', 'terminate', device, APP_ID], check=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=['android', 'ios'])
    parser.add_argument('rows', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('media')
    parser.add_argument('report')
    parser.add_argument('label')
    parser.add_argument('--device', default='')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    query = urllib.parse.urlencode({'media': args.media, 'report': args.report, 'label': args.label})
    link = f'navigator-mobile:///preview-bench?{query}'

    stop(args.platform, args.device)
    time.sleep(2)
    print(f'Opening {link}', flush=True)
    if args.platform == 'android':
        # adb joins its arguments into one device shell command line.
        command(['adb', 'shell', f'am start -W -a android.intent.action.VIEW -p {APP_ID} -d {shlex.quote(link)}'], timeout=120)
    else:
        command(['xcrun', 'simctl', 'openurl', args.device, link], timeout=120)

    if not wait_for(args.rows, args.label, 'open', OPEN_LIMIT):
        # iOS may ask to open the custom scheme, and a slow emulator may show
        # an "app isn't responding" dialog. Maestro only recovers the launch.
        flow = Path(__file__).with_name('preview-bench-launch.yaml')
        device = ['--device', args.device] if args.device else []
        try:
            command(['maestro', 'test', *device, '--test-output-dir', str(args.output / 'launch'), str(flow)], timeout=240, check=False)
        except subprocess.SubprocessError as error:
            print(f'Launch recovery did not complete: {error}', flush=True)
        if not wait_for(args.rows, args.label, 'open', OPEN_LIMIT):
            screenshot(args.platform, args.device, args.output / 'not-opened.png')
            stop(args.platform, args.device)
            raise SystemExit(f'The benchmark did not open for {args.label}')

    finished = wait_for(args.rows, args.label, 'done', RUN_LIMIT)
    screenshot(args.platform, args.device, args.output / 'final.png')
    stop(args.platform, args.device)
    if not finished:
        raise SystemExit(f'The benchmark did not finish for {args.label}')


if __name__ == '__main__':
    main()
