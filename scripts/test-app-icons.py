#!/usr/bin/env python3
"""Validate platform icon exports, including the Android launcher resources."""
from pathlib import Path
import json
import math
import struct
import xml.etree.ElementTree as ET
from zipfile import ZipFile
from PIL import Image, ImageChops

ROOT = Path(__file__).resolve().parent.parent
ICONS = ROOT / 'assets/icons'
RES = ICONS / 'android/res'
ANDROID = '{http://schemas.android.com/apk/res/android}'
SVG = '{http://www.w3.org/2000/svg}'
MASTER = ROOT / 'assets/identity/navigator-mark.svg'
MARK = ET.parse(MASTER).find(SVG + 'path')


def check_png(path, size, opaque=False, mode=None):
    with Image.open(path) as image:
        assert image.size == (size, size), (path, image.size)
        if mode:
            assert image.mode == mode, (path, image.mode)
        assert image.info.get('icc_profile'), f'{path}: missing sRGB profile'
        if opaque:
            assert image.convert('RGBA').getchannel('A').getextrema() == (255, 255), path


def check_mark(path, width):
    with Image.open(path) as image:
        alpha = image.getchannel('A')
        margin = (image.width - width) // 2
        assert alpha.getbbox() == (margin, margin, margin + width, margin + width), path
        assert alpha.getpixel((image.width // 2, image.height // 2)) == 0, f'{path}: play cutout filled'
        assert alpha.getpixel((margin + width * 2 // 3, margin + width // 3)) == 255, path
        # A white layer has the same premultiplied intensity as alpha.
        for channel in image.convert('RGBa').split()[:3]:
            assert ImageChops.difference(channel, alpha).getbbox() is None, path


def check_tile(image, path, min_tip=220):
    # The tile must show through the play cutout, with bright tips on both sides.
    size = image.width
    assert max(image.getpixel((size // 2, size // 2))[:3]) < 160, path
    for x, y in [(.65, .35), (.35, .65)]:
        assert min(image.getpixel((int(x * size), int(y * size)))[:3]) > min_tip, path


for path in ICONS.rglob('*.svg'):
    if path.name in {'background.svg', 'macos-tile.svg'}:
        continue
    paths = ET.parse(path).iter(SVG + 'path')
    assert any(p.get('d') == MARK.get('d') and p.get('fill-rule') == 'evenodd' for p in paths), path


for platform in ['ios', 'macos']:
    check_png(ICONS / platform / 'navigator-1024.png', 1024, opaque=True, mode='RGB')
    check_png(ICONS / platform / 'layers/background-1024.png', 1024, opaque=True)
    check_png(ICONS / platform / 'layers/foreground-1024.png', 1024, mode='RGBA')
    check_mark(ICONS / platform / 'layers/foreground-1024.png', 612)
    with Image.open(ICONS / platform / 'navigator-1024.png') as image:
        check_tile(image, platform)

catalog = ICONS / 'ios/AppIcon.appiconset'
for entry in json.loads((catalog / 'Contents.json').read_text())['images']:
    check_png(catalog / entry['filename'], 1024, opaque=True, mode='RGB')
check_png(ROOT / 'app/apple-icon.png', 180, opaque=True)
native_assets = ROOT / 'apple/Navigator/Assets.xcassets'
for source, copy in [
    (ICONS / 'ios/navigator-1024.png', catalog / 'Navigator-1024.png'),
    (ICONS / 'ios/navigator-1024.png', native_assets / 'AppIcon.appiconset/Navigator-1024.png'),
    (ROOT / 'app/apple-icon.png', native_assets / 'credit-navigator.imageset/credit-navigator.png'),
    (MASTER, native_assets / 'navigator-mark.imageset/navigator-mark.svg'),
]:
    assert source.read_bytes() == copy.read_bytes(), f'{copy} must match {source}'
# Xcode uses the master package directly. Expo needs an identical local copy.
composer = ICONS / 'apple/Navigator.icon'
document = json.loads((composer / 'icon.json').read_text())
assert document['supported-platforms']['squares'] == 'shared', 'Use one source on iOS, iPadOS and macOS'
layer, = [item for group in document['groups'] for item in group['layers']]
assert layer['image-name'] == 'Spindle.svg'
for element in (document, layer):
    fills = {entry.get('appearance', 'default'): entry['value'] for entry in element['fill-specializations']}
    assert fills['default'] != fills['dark'], 'Keep separate colors for dark appearance'
artwork = ET.parse(composer / 'Assets' / layer['image-name']).getroot()
assert artwork.get('viewBox') == '0 0 1024 1024'
assert len(list(artwork.iter(SVG + 'path'))) == 1, 'The play cutout belongs to the Spindle path'
assert {node.tag for node in artwork.iter()} <= {SVG + tag for tag in ('svg', 'defs', 'g', 'path')}

for generation in ('26', '27'):
    for appearance in ('default', 'dark'):
        path = ICONS / f'apple/previews/{generation}-{appearance}.png'
        check_png(path, 256, mode='RGBA')
        with Image.open(path) as preview:
            assert preview.getpixel((0, 0))[3] == 0, path
            if appearance == 'default':
                check_tile(preview, path, min_tip=200)
            else:
                assert max(preview.getpixel((128, 128))[:3]) < 50, path
                r, g, b, a = preview.getpixel((164, 92))
                assert r < 140 and min(g, b) > 180 and a == 255, path

project = (ROOT / 'apple/Navigator.xcodeproj/project.pbxproj').read_text()
assert '../assets/icons/apple/Navigator.icon' in project
for sdk in ('iphoneos', 'iphonesimulator'):
    setting = f'"ASSETCATALOG_COMPILER_APPICON_NAME[sdk={sdk}*]" = {composer.stem};'
    assert project.count(setting) == 2, f'Check the Debug and Release icon for {sdk}'
mobile_config = json.loads((ROOT / 'mobile/app.json').read_text())['expo']
expo_package = ROOT / 'mobile' / mobile_config['ios']['icon']
for source in composer.rglob('*'):
    if source.is_file() and source.name != '.DS_Store':
        copy = expo_package / source.relative_to(composer)
        assert source.read_bytes() == copy.read_bytes(), f'Stale Expo icon file: {copy}'

# The general Expo fallback remains a full-bleed, opaque PNG.
fallback = ROOT / 'mobile' / mobile_config['icon']
check_png(fallback, 1024, opaque=True, mode='RGB')
with Image.open(fallback) as image:
    for edge in ((0, 0, 1024, 1), (0, 1023, 1024, 1024), (0, 0, 1, 1024), (1023, 0, 1024, 1024)):
        assert all(max(image.getpixel((x, y))) < 160 for x in range(edge[0], edge[2]) for y in range(edge[1], edge[3])), f'Unexpected bright or white border: {edge}'
assert fallback.read_bytes() == (ICONS / 'ios/navigator-1024.png').read_bytes(), 'Expo fallback must match the flat icon'

# The Expo Android adaptive icon uses the same layers as the launcher resources.
adaptive = mobile_config['android']['adaptiveIcon']
assert 'backgroundColor' not in adaptive, 'Use the teal background layer, not a flat color'
mobile_layers = {layer: ROOT / 'mobile' / adaptive[f'{layer}Image'] for layer in ['foreground', 'background', 'monochrome']}
check_png(mobile_layers['background'], 1024, opaque=True, mode='RGB')
for layer in ['foreground', 'monochrome']:
    check_png(mobile_layers[layer], 1024, mode='RGBA')
    check_mark(mobile_layers[layer], 452)
    with Image.open(mobile_layers[layer]) as image:
        layer_alpha = image.getchannel('A').resize((432, 432))
    assert layer_alpha.getbbox() is not None, layer
    for y in range(432):
        for x in range(432):
            if layer_alpha.getpixel((x, y)) > 16:
                assert math.hypot(x + 0.5 - 216, y + 0.5 - 216) <= 132, (layer, x, y)
play = ICONS / 'android/play-store-512.png'
check_png(play, 512, opaque=True, mode='RGBA')
assert play.stat().st_size <= 1024 * 1024, 'Play Store PNG exceeds 1MB'
with Image.open(play) as image:
    check_tile(image, play)
check_mark(ICONS / 'android/splash/mark-1152.png', 576)
check_mark(ICONS / 'android/foreground-432.png', 190)

# Both diagonal tips must fit inside the central 66dp circle.
alpha = Image.open(ICONS / 'android/foreground-432.png').getchannel('A')
assert alpha.getbbox() is not None
for y in range(alpha.height):
    for x in range(alpha.width):
        if alpha.getpixel((x, y)) > 16:
            assert math.hypot(x + 0.5 - 216, y + 0.5 - 216) <= 132, (x, y)
background = Image.open(ICONS / 'android/background-432.png').convert('RGBA')
assert background.getchannel('A').getextrema() == (255, 255)

for density, size in [('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)]:
    for name in ['ic_launcher', 'ic_launcher_round']:
        check_png(RES / f'mipmap-{density}/{name}.png', size)

for api in [26, 33]:
    for name in ['ic_launcher', 'ic_launcher_round']:
        root = ET.parse(RES / f'mipmap-anydpi-v{api}/{name}.xml').getroot()
        assert root.tag == 'adaptive-icon'
        for layer in ['background', 'foreground'] + (['monochrome'] if api >= 33 else []):
            reference = root.find(layer).attrib[ANDROID + 'drawable']
            assert reference == f'@drawable/ic_launcher_{layer}'
            vector = ET.parse(RES / f'drawable/ic_launcher_{layer}.xml').getroot()
            assert vector.attrib[ANDROID + 'viewportWidth'] == '108'
            assert vector.attrib[ANDROID + 'viewportHeight'] == '108'
            if layer != 'background':
                mark = vector.find('group/path')
                assert mark.get(ANDROID + 'pathData') == MARK.get('d')
                assert mark.get(ANDROID + 'fillType') == 'evenOdd'
                assert mark.get(ANDROID + 'fillColor') == '#FFFFFFFF'

for icon in json.loads((ROOT / 'app/manifest.json').read_text())['icons']:
    if 'maskable' not in icon['purpose']:
        continue
    path = ROOT / 'public' / icon['src'].lstrip('/')
    size = int(icon['sizes'].split('x')[0])
    check_png(path, size, opaque=True, mode='RGB')
    with Image.open(path) as image:
        check_tile(image, path)
        for i, red in enumerate(image.getchannel("R").tobytes()):
            if red > 160:
                y, x = divmod(i, size)
                assert math.hypot(x + .5 - size / 2, y + .5 - size / 2) <= .4 * size, path

favicon = Image.open(ROOT / 'app/favicon.ico')
assert favicon.ico.sizes() == {(16, 16), (32, 32), (48, 48)}
for size in favicon.ico.sizes():
    check_tile(favicon.ico.getimage(size), size)
assert any(p.get('d') == MARK.get('d') for p in ET.parse(ROOT / 'app/icon0.svg').iter(SVG + 'path'))
for target, size in [('app/icon1.png', 96), ('public/logo/navigator.png', 1024)]:
    check_png(ROOT / target, size)
    with Image.open(ROOT / target) as image:
        check_tile(image, target)

sizes = {16, 20, 24, 30, 32, 36, 40, 48, 60, 64, 72, 80, 96, 128, 256}
ico = Image.open(ICONS / 'windows/Navigator.ico')
assert ico.ico.sizes() == {(size, size) for size in sizes}
previous_width = 0
for size in sorted(sizes):
    frame = ico.ico.getimage((size, size)).convert('RGBA')
    png_path = ICONS / f'windows/png/navigator-{size}.png'
    check_png(png_path, size, mode='RGBA')
    with Image.open(png_path) as png:
        assert ImageChops.difference(frame, png.convert('RGBA')).getbbox(alpha_only=False) is None, size
    # The taskbar and Explorer show through the cutout and around the silhouette.
    alpha = frame.getchannel('A')
    center = size // 2
    assert alpha.getpixel((center, center)) == 0, size
    assert alpha.getpixel((size // 16, center)) == 0, size
    for x, y in [(.65, .35), (.35, .65)]:
        r, g, b, a = frame.getpixel((int(x * size), int(y * size)))
        assert a == 255 and r < 40 and min(g, b) > 100, (size, r, g, b, a)
    # The switch to the regular drawing at 36 px must never shrink the mark.
    left, top, right, bottom = alpha.point(lambda a: 255 if a >= 128 else 0).getbbox()
    width = right - left
    assert left == top == size - bottom == size - right and left > 0, size
    assert width > previous_width and width >= size * 0.83, (size, width)
    previous_width = width

icns = (ICONS / 'macos/Navigator.icns').read_bytes()
assert icns[:4] == b'icns' and struct.unpack('>I', icns[4:8])[0] == len(icns)
with Image.open(ICONS / 'macos/Navigator.icns') as icon, Image.open(ICONS / 'macos/navigator.png') as tile:
    assert ImageChops.difference(icon.convert('RGBA'), tile).getbbox(alpha_only=False) is None
    # Icon Composer shades the translucent lower tip against the teal background.
    check_tile(tile, 'macOS', min_tip=200)
    assert tile.getpixel((0, 0))[3] == 0 and tile.getpixel((512, 512))[3] == 255
assert (ROOT / 'public/logo/desktop/navigator.png').read_bytes() == (ICONS / 'macos/navigator.png').read_bytes()
for points in [16, 32, 128, 256, 512]:
    for scale in [1, 2]:
        suffix = '@2x' if scale == 2 else ''
        check_png(ICONS / f'macos/Navigator.iconset/icon_{points}x{points}{suffix}.png', points * scale)
with ZipFile(ICONS / 'Navigator-platform-icons.zip') as archive:
    expected = {
        'Navigator-icons/' + path.relative_to(ICONS).as_posix(): path
        for path in ICONS.rglob('*') if path.is_file() and path.suffix in {'.md', '.icc', '.svg', '.png', '.xml', '.json', '.ico', '.icns'}
    }
    expected['Navigator-icons/source/navigator-mark.svg'] = MASTER
    assert sorted(archive.namelist()) == sorted(expected), 'Stale files in the platform ZIP'
    for name, source in expected.items():
        assert archive.read(name) == source.read_bytes(), f'Stale ZIP entry {name}'
print('PASS: Spindle geometry and cutouts, Apple assets, Android safe area, sRGB, ICO, ICNS and ZIP contents')

