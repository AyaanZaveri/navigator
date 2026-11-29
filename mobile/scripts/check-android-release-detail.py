#!/usr/bin/env python3
"""Verify title routes in a standalone Android release, with crash evidence."""
import importlib.util
import json
import time
from pathlib import Path

spec = importlib.util.spec_from_file_location('perf', Path(__file__).with_name('measure-android-release-performance.py'))
perf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(perf)
adb = perf.hwui.adb
output = Path('test-results/release-detail')
output.mkdir(parents=True, exist_ok=True)


def process():
    try:
        return adb('shell', 'pidof', perf.APP).strip()
    except Exception:
        return ''


def launch():
    adb('shell', 'am', 'force-stop', perf.APP)
    adb('shell', 'am', 'start', '-W', '-n', f'{perf.APP}/.MainActivity')
    perf.wait_ids('home-scroll', 'hero-primary', timeout=90)
    return process()


def confirm(folder, initial_pid, expected=None):
    xml, _ = perf.wait_ids('title-detail-page', 'title-detail-name', timeout=45)
    (folder / 'title.xml').write_text(xml)
    title = perf.title_marker(xml)
    if expected and (not title or expected.casefold() not in title.casefold()):
        raise RuntimeError(f'Expected title {expected}, got {title}')
    time.sleep(5)
    if not initial_pid or process() != initial_pid:
        raise RuntimeError(f'App process disappeared or changed after opening {title}')
    perf.screenshot(folder / 'title.png')
    return title


failures = []
for label, route, title in [('featured', None, None), ('movie', 'movie/tt1375666', 'Inception'), ('series', 'series/tt7631058', 'The Rings of Power')]:
    folder = output / label
    folder.mkdir(exist_ok=True)
    result = {'route': label, 'verified': False}
    try:
        pid = launch()
        if route:
            perf.route(route)
        else:
            _, anchors = perf.wait_ids('hero-primary')
            adb('shell', 'input', 'tap', *map(str, perf.center(anchors['hero-primary'])))
        result['title'] = confirm(folder, pid, title)
        result['verified'] = True
    except Exception as error:
        result['error'] = str(error)
        failures.append(label)
    finally:
        (folder / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
        try:
            (folder / 'crash.log').write_text(adb('logcat', '-b', 'crash', '-d', timeout=20))
        except Exception:
            pass
        print(json.dumps(result), flush=True)
if failures:
    raise RuntimeError(f'Unverified standalone title routes: {failures}')
