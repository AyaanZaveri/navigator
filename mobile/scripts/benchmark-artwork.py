#!/usr/bin/env python3
"""Paired artwork display-callback timings on disposable CI release apps.

This does not time frame presentation or title-page navigation. Each sample is
measured inside the app from timed mount through the actual composite image
onDisplay callback. Fixture bytes are local. Cold means a fresh derivative
identity, not a cold device or network cache. The native warm pair must report
an actual native disk cache hit. Compare current against native only within the
same device, not between iOS and Android runner hardware.
"""
import argparse
import json
import math
import os
from pathlib import Path
import statistics
import subprocess
import time
import traceback
import xml.etree.ElementTree as ET

APP_ID = 'app.navigator.mobile'
DEEP_LINK = 'navigator-mobile:///artwork-benchmark?run=ci'
MARKER = 'NAVIGATOR_ARTWORK_BENCHMARK:'
RESULT_FILE = 'navigator-artwork-benchmark-result.json'
PROFILES = {'episode', 'resume', 'detail', 'carousel'}
MODES = {'current-cold', 'native-cold', 'native-cached'}
REPETITIONS = 5


def command(args, timeout=60, check=True, **kwargs):
    return subprocess.run(args, timeout=timeout, check=check, **kwargs)


def finite(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) and value >= 0


def validate(data, platform):
    if data.get('version') != 1 or data.get('platform') != platform:
        raise ValueError('Unexpected benchmark version or platform')
    if data.get('status') != 'completed':
        raise ValueError('App benchmark failed: ' + str(data.get('reason', data.get('status'))))
    if data.get('repetitions') != REPETITIONS or not finite(data.get('density')) or data['density'] <= 0:
        raise ValueError('Unexpected benchmark repetitions or density')
    profiles = data.get('profiles', [])
    if len(profiles) != len(PROFILES) or {row.get('id') for row in profiles} != PROFILES:
        raise ValueError('Missing or duplicate profile geometry')
    for profile in profiles:
        if not all(finite(profile.get(axis)) and profile[axis] > 0 for axis in ('width', 'height')):
            raise ValueError('Invalid profile geometry')
        if profile['id'] == 'episode' and not (finite(profile.get('imageEnd')) and 0 < profile['imageEnd'] < 1):
            raise ValueError('Missing calibrated episode frame geometry')
    seen = set()
    for row in data.get('rows', []):
        if not isinstance(row, list) or len(row) != 7:
            raise ValueError('Invalid benchmark row')
        profile, mode, repetition, displayed, callback, rendered, cache_hit = row
        key = (profile, mode, repetition)
        if profile not in PROFILES or mode not in MODES or type(repetition) is not int or not 0 <= repetition < REPETITIONS or key in seen:
            raise ValueError('Duplicate or unexpected sample: ' + str(key))
        seen.add(key)
        if not finite(displayed) or displayed <= 0 or not finite(callback) or callback > displayed + 5:
            raise ValueError('Missing or invalid actual display callback evidence')
        if mode == 'current-cold':
            if cache_hit is not None or rendered is not None:
                raise ValueError('Current path reported native metrics')
        elif not finite(rendered) or rendered > displayed + 5 or cache_hit is not (mode == 'native-cached'):
            raise ValueError('Native path lacks the required cold/cache-hit evidence: ' + str(row))
    expected = {(profile, mode, i) for profile in PROFILES for mode in MODES for i in range(REPETITIONS)}
    if seen != expected:
        raise ValueError('Missing samples: ' + str(sorted(expected - seen)))
    return data


def stats(samples):
    values = sorted(samples)
    return {'median_ms': round(statistics.median(values), 1), 'p95_ms': values[math.ceil(len(values) * 0.95) - 1],
            'min_ms': values[0], 'max_ms': values[-1], 'individual_ms': samples}


def summarize(data):
    profiles = {}
    for profile in data['profiles']:
        name = profile['id']
        modes = {mode: stats([row[3] for row in data['rows'] if row[0] == name and row[1] == mode]) for mode in sorted(MODES)}
        for mode in ('native-cold', 'native-cached'):
            modes[mode]['native_processing'] = stats([row[5] for row in data['rows'] if row[0] == name and row[1] == mode])
        current, native = modes['current-cold']['median_ms'], modes['native-cold']['median_ms']
        profiles[name] = {'geometry': profile, 'modes': modes,
                          'native_vs_current_speedup': round(current / native, 2) if native else None,
                          'native_vs_current_delta_ms': round(native - current, 1)}
    return {'platform': data['platform'], 'density': data['density'], 'repetitions': data['repetitions'],
            'metric': 'Timed mount to completed composite image onDisplay, local fixture; not a frame-presentation or navigation measurement',
            'profiles': profiles}


def markdown(summary, device):
    lines = [f'### {device}: artwork renderer timing', '',
             'Release app; synthetic local fixture; five paired samples per profile. Cold derivative uses a unique source path. Native cached samples must be real native cache hits. All latencies stop at the completed composite image `onDisplay` callback, not frame presentation.', '',
             '| Surface | Current median / p95 | Native cold median / p95 | Native cached median / p95 | Native current/cold speedup |',
             '| --- | ---: | ---: | ---: | ---: |']
    for name, profile in summary['profiles'].items():
        def cell(mode):
            value = profile['modes'][mode]
            return f"{value['median_ms']:.1f} / {value['p95_ms']:.1f} ms"
        speedup = profile['native_vs_current_speedup']
        lines.append(f"| {name} ({profile['geometry']['width']}×{profile['geometry']['height']} pt/dp) | {cell('current-cold')} | {cell('native-cold')} | {cell('native-cached')} | {speedup:.2f}× |")
    lines += ['', 'Individual samples and native processing times are included in the benchmark artifact. Compare paired renderers within a device; CI runner hardware does not support a fair absolute iOS vs Android comparison.', '']
    return '\n'.join(lines)


def report_from_android_tree(xml):
    root = ET.fromstring(xml)
    for node in root.iter('node'):
        for field in ('content-desc', 'text'):
            value = node.attrib.get(field, '')
            if value.startswith(MARKER):
                return json.loads(value[len(MARKER):])
    return None


def android(output):
    direct = False
    report_path = f'/data/user/0/{APP_ID}/cache/{RESULT_FILE}'
    if os.environ.get('NAVIGATOR_ARTWORK_DIRECT_REPORT') == 'true':
        # On the disposable AOSP emulator only, read our own app's cache like
        # simctl does on iOS. Avoid a heavyweight accessibility tree dump.
        command(['adb', 'root'], timeout=30, check=False)
        command(['adb', 'wait-for-device'], timeout=60)
        # Restarting adbd can reconnect before Android's binder services are
        # available. Wait for the framework, not just the adb transport.
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            settings = command(['adb', 'shell', 'service', 'check', 'settings'], timeout=10, check=False, capture_output=True, text=True)
            activity = command(['adb', 'shell', 'service', 'check', 'activity'], timeout=10, check=False, capture_output=True, text=True)
            if 'found' in settings.stdout and 'not found' not in settings.stdout and 'found' in activity.stdout and 'not found' not in activity.stdout:
                break
            time.sleep(3)
        else:
            raise RuntimeError('Android framework services did not recover after adb root')
        direct = command(['adb', 'shell', 'id', '-u'], capture_output=True, text=True).stdout.strip() == '0'
        if direct:
            # AOSP may restart PackageManager along with adbd. Reinstall the
            # exact CI build after the framework recovers before resolving the
            # deep link. This never touches a physical device.
            command(['adb', 'install', '-r', 'android/app/build/outputs/apk/release/app-release.apk'], timeout=120)
            user = command(['adb', 'shell', 'am', 'get-current-user'], capture_output=True, text=True).stdout.strip()
            if not user.isdecimal():
                raise RuntimeError(f'Unexpected emulator user: {user}')
            report_path = f'/data/user/{user}/{APP_ID}/cache/{RESULT_FILE}'
            command(['adb', 'shell', 'rm', '-f', report_path])
    command(['adb', 'shell', 'settings', 'put', 'system', 'font_scale', '1.0'])
    command(['adb', 'shell', 'am', 'force-stop', APP_ID])
    # The AOSP 37 image can fail implicit custom-scheme resolution even after
    # installation. Launch this app's exported entry activity with the same
    # ACTION_VIEW data rather than asking the OS to pick an app.
    command(['adb', 'shell', 'am', 'start', '--user', 'current', '-W', '-a', 'android.intent.action.VIEW', '-d', DEEP_LINK,
             '-n', f'{APP_ID}/.MainActivity'])
    # Avoid UI automation polling while the initial measured trials render.
    time.sleep(60)
    deadline = time.monotonic() + 190
    while time.monotonic() < deadline:
        try:
            if direct:
                result = command(['adb', 'shell', 'cat', report_path], timeout=8, check=False, capture_output=True, text=True)
                data = json.loads(result.stdout) if result.returncode == 0 else None
            else:
                dumped = command(['adb', 'shell', 'uiautomator', 'dump', '/sdcard/navigator-artwork-benchmark.xml'], timeout=15, check=False, capture_output=True)
                if dumped.returncode != 0:
                    time.sleep(10)
                    continue
                tree = command(['adb', 'shell', 'cat', '/sdcard/navigator-artwork-benchmark.xml'], timeout=8, capture_output=True, text=True).stdout
                data = report_from_android_tree(tree)
                if data is not None:
                    (output / 'accessibility.xml').write_text(tree)
            if data is not None:
                (output / 'raw-report.json').write_text(json.dumps(data, indent=2) + '\n')
                try:
                    with (output / 'final-artwork.png').open('wb') as screenshot:
                        command(['adb', 'exec-out', 'screencap', '-p'], timeout=20, stdout=screenshot)
                except subprocess.SubprocessError as error:
                    print(f'Final screenshot unavailable: {error}', flush=True)
                return data, 'Android emulator'
        except (ValueError, ET.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(10)
    try:
        with (output / 'timeout-logcat.txt').open('wb') as log:
            command(['adb', 'logcat', '-d', '-t', '1000'], timeout=20, check=False, stdout=log)
    except subprocess.SubprocessError as error:
        print(f'Could not collect emulator logs: {error}', flush=True)
    raise RuntimeError('Android result marker not displayed before timeout')


def select_simulator(family):
    available = json.loads(command(['xcrun', 'simctl', 'list', 'devices', 'available', '-j'], capture_output=True, text=True).stdout)
    return next(device for devices in reversed(list(available['devices'].values())) for device in devices if device['name'].startswith(family))


def ios(output, app, family):
    device = select_simulator(family)
    identifier = device['udid']
    try:
        print(f'Booting {device["name"]} ({identifier})', flush=True)
        command(['xcrun', 'simctl', 'boot', identifier], check=False, timeout=120)
        command(['xcrun', 'simctl', 'bootstatus', identifier, '-b'], timeout=360)
        print('Installing release app', flush=True)
        command(['xcrun', 'simctl', 'install', identifier, app], timeout=300)
        container = Path(command(['xcrun', 'simctl', 'get_app_container', identifier, APP_ID, 'data'], timeout=180, capture_output=True, text=True).stdout.strip())
        report = container / 'Library' / 'Caches' / RESULT_FILE
        report.unlink(missing_ok=True)
        command(['xcrun', 'simctl', 'terminate', identifier, APP_ID], check=False)
        print('Opening benchmark route', flush=True)
        command(['xcrun', 'simctl', 'openurl', identifier, DEEP_LINK], timeout=120)
        # If the deep link opened the route directly, allow the timed work
        # to finish without launching XCTest or consuming simulator resources.
        for _ in range(30):
            if report.exists():
                break
            time.sleep(2)
        else:
            # iOS may show a custom scheme confirmation. Maestro is only a
            # recovery path. A slow driver must not discard a valid report.
            try:
                command(['maestro', 'test', '--device', identifier, '--test-output-dir', str(output / 'launch'),
                         str(Path(__file__).with_name('benchmark-artwork-launch.yaml'))], timeout=180)
            except subprocess.SubprocessError as error:
                print(f'Launch confirmation driver did not complete: {error}', flush=True)
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            if report.exists():
                try:
                    data = json.loads(report.read_text())
                except (OSError, ValueError):
                    time.sleep(1)
                    continue
                (output / 'raw-report.json').write_text(json.dumps(data, indent=2) + '\n')
                time.sleep(0.5)
                try:
                    command(['xcrun', 'simctl', 'io', identifier, 'screenshot', str(output / 'final-artwork.png')], timeout=60)
                except subprocess.SubprocessError as error:
                    print(f'Final screenshot unavailable: {error}', flush=True)
                return data, device['name'] + ' simulator'
            time.sleep(2)
        command(['xcrun', 'simctl', 'io', identifier, 'screenshot', str(output / 'timeout.png')], check=False, timeout=20)
        raise RuntimeError('iOS benchmark results not written before timeout')
    finally:
        try:
            command(['xcrun', 'simctl', 'shutdown', identifier], check=False, timeout=60)
        except subprocess.SubprocessError as error:
            print(f'Simulator shutdown failed: {error}', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--platform', choices=['ios', 'android'], required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--app', help='iOS simulator release app path')
    parser.add_argument('--device-family', choices=['iPhone', 'iPad'], default='iPhone')
    parser.add_argument('--report-file', type=Path, help='Validate and summarize a saved report without device automation')
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    if args.report_file:
        data = json.loads(args.report_file.read_text())
        device = args.platform + ' saved report'
    else:
        if os.environ.get('GITHUB_ACTIONS') != 'true':
            raise RuntimeError('Device benchmark must run on a disposable GitHub Actions runner')
        try:
            if args.platform == 'ios':
                if not args.app:
                    parser.error('--app is required for iOS device benchmarks')
                data, device = ios(output, args.app, args.device_family)
            else:
                data, device = android(output)
        except Exception:
            (output / 'device-error.txt').write_text(traceback.format_exc())
            raise
    (output / 'raw-report.json').write_text(json.dumps(data, indent=2) + '\n')
    summary = summarize(validate(data, args.platform))
    summary['device'] = device
    (output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n')
    table = markdown(summary, device)
    (output / 'summary.md').write_text(table)
    print(table)
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as f:
            f.write(table)


if __name__ == '__main__':
    main()
