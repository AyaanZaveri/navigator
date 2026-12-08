#!/usr/bin/env python3
"""Validate platform icon exports, including the Android launcher resources."""
from pathlib import Path
import json
import math
import struct
import xml.etree.ElementTree as ET
from PIL import Image, ImageChops

ROOT = Path(__file__).resolve().parent.parent
ICONS = ROOT / 'assets/icons'
RES = ICONS / 'android/res'
ANDROID = '{http://schemas.android.com/apk/res/android}'


def check_png(path, size, opaque=False, mode=None):
    with Image.open(path) as image:
        assert image.size == (size, size), (path, image.size)
        if mode:
            assert image.mode == mode, (path, image.mode)
        assert image.info.get('icc_profile'), f'{path}: missing sRGB profile'
        if opaque:
            assert image.convert('RGBA').getchannel('A').getextrema() == (255, 255), path


for platform in ['ios', 'macos']:
    check_png(ICONS / platform / 'navigator-1024.png', 1024, opaque=True, mode='RGB')
    check_png(ICONS / platform / 'layers/background-1024.png', 1024, opaque=True)
    check_png(ICONS / platform / 'layers/foreground-1024.png', 1024, mode='RGBA')

catalog = ICONS / 'ios/AppIcon.appiconset'
for entry in json.loads((catalog / 'Contents.json').read_text())['images']:
    check_png(catalog / entry['filename'], 1024, opaque=True, mode='RGB')
check_png(ROOT / 'app/apple-icon.png', 180, opaque=True)
# The Expo app uses the same opaque full-bleed iOS icon as the asset catalog.
# All four edges must be dark artwork, with no transparent inset.
mobile_config = json.loads((ROOT / 'mobile/app.json').read_text())['expo']
assert mobile_config['ios']['icon'] == './assets/images/icon-ios.png'
mobile_ios_icon = ROOT / 'mobile' / mobile_config['ios']['icon']
check_png(mobile_ios_icon, 1024, opaque=True, mode='RGB')
with Image.open(mobile_ios_icon) as image:
    for edge in ((0, 0, 1024, 1), (0, 1023, 1024, 1024), (0, 0, 1, 1024), (1023, 0, 1024, 1024)):
        assert all(max(image.getpixel((x, y))) < 160 for x in range(edge[0], edge[2]) for y in range(edge[1], edge[3])), f'Unexpected bright or white border: {edge}'
assert mobile_ios_icon.read_bytes() == (ICONS / 'ios/navigator-1024.png').read_bytes(), 'Expo iOS icon must match the iOS asset catalog icon'

# The Expo Android adaptive icon uses the same layers as the launcher resources.
adaptive = mobile_config['android']['adaptiveIcon']
assert 'backgroundColor' not in adaptive, 'Use the teal background layer, not a flat color'
mobile_layers = {layer: ROOT / 'mobile' / adaptive[f'{layer}Image'] for layer in ['foreground', 'background', 'monochrome']}
check_png(mobile_layers['background'], 1024, opaque=True, mode='RGB')
for layer in ['foreground', 'monochrome']:
    check_png(mobile_layers[layer], 1024, mode='RGBA')
    with Image.open(mobile_layers[layer]) as image:
        layer_alpha = image.getchannel('A').resize((432, 432))
    assert layer_alpha.getbbox() is not None, layer
    for y in range(432):
        for x in range(432):
            if layer_alpha.getpixel((x, y)) > 16:
                assert math.hypot(x + 0.5 - 216, y + 0.5 - 216) <= 132, (layer, x, y)
with Image.open(mobile_layers['monochrome']) as image:
    assert all(r == g == b == 255 for r, g, b, a in image.convert('RGBA').getdata() if a > 128), 'Themed icon layer must be white'
play = ICONS / 'android/play-store-512.png'
check_png(play, 512, opaque=True, mode='RGBA')
assert play.stat().st_size <= 1024 * 1024, 'Play Store PNG exceeds 1MB'

# Test the rendered mark itself, including rounded strokes, against the central
# 66dp circle, rather than checking only the vectors' control-point bounds.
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

sizes = {16, 20, 24, 30, 32, 36, 40, 48, 60, 64, 72, 80, 96, 128, 256}
ico = Image.open(ICONS / 'windows/Navigator.ico')
assert ico.ico.sizes() == {(size, size) for size in sizes}
for size in sizes:
    frame = ico.ico.getimage((size, size)).convert('RGBA')
    png_path = ICONS / f'windows/png/navigator-{size}.png'
    check_png(png_path, size, mode='RGBA')
    with Image.open(png_path) as png:
        assert ImageChops.difference(frame, png.convert('RGBA')).getbbox(alpha_only=False) is None, size
    # Preserve the rounded transparent exterior and an opaque dark tile behind
    # the boat. The former standalone outline cannot satisfy these checks.
    assert frame.getpixel((0, 0))[3] == 0, size
    r, g, b, a = frame.getpixel((max(1, size // 8), size // 2))
    assert a == 255 and r < 80 and g < 180 and b < 180, (size, r, g, b, a)
    bounds = frame.getchannel('A').point(lambda a: 255 if a >= 250 else 0).getbbox()
    assert bounds and bounds[2] - bounds[0] >= size * 0.8, (size, bounds)

icns = (ICONS / 'macos/Navigator.icns').read_bytes()
assert icns[:4] == b'icns' and struct.unpack('>I', icns[4:8])[0] == len(icns)
assert (ROOT / 'public/logo/desktop/navigator.png').read_bytes() == (ICONS / 'macos/navigator.png').read_bytes()
for points in [16, 32, 128, 256, 512]:
    for scale in [1, 2]:
        suffix = '@2x' if scale == 2 else ''
        check_png(ICONS / f'macos/Navigator.iconset/icon_{points}x{points}{suffix}.png', points * scale)
print('PASS: Apple dimensions/opacity, Android safe area/layers/densities, sRGB, ICO sizes and ICNS integrity')

