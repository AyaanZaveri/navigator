#!/usr/bin/env python3
"""Export the approved Spindle mark into platform-native icon resources.
Requires Pillow and rsvg-convert or Sharp. Use iconutil on macOS.
No application build or development server is started.
"""
from pathlib import Path
from copy import deepcopy
import json
import shutil
import struct
import subprocess
import xml.etree.ElementTree as ET
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / 'assets/icons'
RES = OUT / 'android/res'
MOBILE_IMAGES = ROOT / 'mobile/assets/images'
MASTER = ROOT / 'assets/identity/navigator-mark.svg'
SVG_NS = 'http://www.w3.org/2000/svg'
ET.register_namespace('', SVG_NS)
IDENTITY = ET.parse(MASTER).getroot()
MARK = IDENTITY.find(f'{{{SVG_NS}}}path')
assert IDENTITY.get('viewBox') == '0 0 100 100' and MARK.get('fill-rule') == 'evenodd'
# S11 extends from 8 to 92 on its 100-unit canvas. Size its visible bounds.
MARK_WIDTH = 84
APPLE_WIDTH = 612
# The single glass layer needs a little more area at notification size.
IOS_COMPOSER_WIDTH = 636
# The diagonal tips must both fit inside Android's 66dp circle.
ANDROID_MARK_DP = 47.5
BASE = ET.parse(OUT / 'source/macos-tile.svg').getroot()
DEFS = BASE.find(f'{{{SVG_NS}}}defs')
MASKED = BASE.find(f'.//{{{SVG_NS}}}g[@mask]')
BODY_SCALE = 1024 / 824
DENSITIES = {'mdpi': 1, 'hdpi': 1.5, 'xhdpi': 2, 'xxhdpi': 3, 'xxxhdpi': 4}
ICO_SIZES = [16, 20, 24, 30, 32, 36, 40, 48, 60, 64, 72, 80, 96, 128, 256]
# Reuse a single ICC profile. Creating it per run embeds the current time.
SRGB_PROFILE = (OUT / 'source/sRGB.icc').read_bytes()


def write(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content)


def svg(body, defs='', viewbox='0 0 1024 1024', width=1024):
    return f'<svg xmlns="{SVG_NS}" width="{width}" height="{width}" viewBox="{viewbox}" fill="none"><defs>{defs}</defs>{body}</svg>'


def element_text(node):
    return ET.tostring(node, encoding='unicode')


def clean_filters(node):
    # Keep vector gradients/soft background lighting, omit Figma-specific texture.
    for parent in node.iter():
        for child in list(parent):
            if child.tag.split('}')[-1] in {'feTurbulence', 'feDisplacementMap', 'feMerge'}:
                parent.remove(child)


def spindle(width, cx=512, cy=512):
    transform = f'translate({cx} {cy}) scale({width / MARK_WIDTH}) translate(-50 -50)'
    return f'<g color="white" fill="currentColor" transform="{transform}">{element_text(MARK)}</g>'


def render(source, target, size, opaque=False):
    target.parent.mkdir(parents=True, exist_ok=True)
    w, h = size if isinstance(size, tuple) else (size, size)
    if shutil.which('rsvg-convert'):
        subprocess.run(['rsvg-convert', '-w', str(w), '-h', str(h), str(source), '-o', str(target)], check=True)
    else:
        # Sharp also uses librsvg. Set the viewport before rasterization so
        # small ICO entries render at native size with no bitmap resizing.
        root = ET.parse(source).getroot()
        root.set('width', str(w))
        root.set('height', str(h))
        js = "require('sharp')(require('fs').readFileSync(0)).png().toFile(process.argv[1])"
        subprocess.run(['node', '-e', js, str(target)], cwd=ROOT, input=ET.tostring(root), check=True)
    # Normalize PNGs to 8-bit sRGB-compatible RGB/RGBA; iOS requires no alpha.
    image = Image.open(target).convert('RGBA')
    if opaque:
        assert image.getchannel('A').getextrema() == (255, 255), f'{target}: non-opaque icon'
        image = image.convert('RGB')
    image.save(target, optimize=True, icc_profile=SRGB_PROFILE)


def android_vector():
    scale = ANDROID_MARK_DP / MARK_WIDTH
    offset = 54 - 50 * scale
    return f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <group android:scaleX="{scale}" android:scaleY="{scale}"
        android:translateX="{offset}" android:translateY="{offset}">
        <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd"
            android:pathData="{MARK.get('d')}" />
    </group>
</vector>
'''


def generate_splash():
    # Keep the existing 288dp splash canvas and dark gradient previews.
    splash = OUT / 'android/splash'
    mark = spindle(144, 144, 144)
    write(splash / 'mark.svg', svg(mark, '', '0 0 288 288', 288))
    render(splash / 'mark.svg', splash / 'mark-1152.png', 1152)
    for name, w, h in [('portrait', 432, 960), ('landscape', 960, 432)]:
        defs = f'''<linearGradient id="base" x1="0" y1="0" x2="{w}" y2="{h}" gradientUnits="userSpaceOnUse"><stop stop-color="#0A0A0A"/><stop offset="1" stop-color="#042F2E"/></linearGradient>'''
        for layer, y, radius, color, opacity in [
            ('top', .05, 388.8, '#14B8A6', .55),
            ('bottom', 1.05, 410.4, '#0D9488', .5),
            ('halo', .5, 172.8, '#14B8A6', .16),
        ]:
            defs += f'<radialGradient id="{layer}" cx="{w / 2}" cy="{h * y}" r="{radius}" gradientUnits="userSpaceOnUse"><stop stop-color="{color}" stop-opacity="{opacity}"/><stop offset="1" stop-color="{color}" stop-opacity="0"/></radialGradient>'
        bg = ''.join(f'<path d="M0 0H{w}V{h}H0Z" fill="url(#{layer})"/>' for layer in ['base', 'top', 'bottom', 'halo'])
        source = splash / f'{name}.svg'
        write(source, f'<svg xmlns="{SVG_NS}" width="{w}" height="{h}" viewBox="0 0 {w} {h}"><defs>{defs}</defs>{bg}{spindle(144, w / 2, h / 2)}</svg>')
        render(source, splash / f'{name}-preview.png', (w * 2, h * 2), opaque=True)


def generate_android():
    android_bg = '<linearGradient id="android-bg" x1="0" y1="0" x2="108" y2="108" gradientUnits="userSpaceOnUse"><stop stop-color="#0D6F65"/><stop offset="0.55" stop-color="#0B403A"/><stop offset="1" stop-color="#071A18"/></linearGradient>'
    mark = spindle(ANDROID_MARK_DP, 54, 54)
    android_foreground = svg(mark, '', '0 0 108 108', 108)
    android_background = svg('<path d="M0 0H108V108H0Z" fill="url(#android-bg)"/>', android_bg, '0 0 108 108', 108)
    write(OUT / 'android/foreground.svg', android_foreground)
    write(OUT / 'android/background.svg', android_background)
    write(RES / 'drawable/ic_launcher_foreground.xml', android_vector())
    write(RES / 'drawable/ic_launcher_monochrome.xml', android_vector())
    bg_vector = '<?xml version="1.0" encoding="utf-8"?>\n<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108"><path android:pathData="M0 0H108V108H0Z"><aapt:attr name="android:fillColor"><gradient android:type="linear" android:startX="0" android:startY="0" android:endX="108" android:endY="108"><item android:offset="0" android:color="#FF0D6F65"/><item android:offset="0.55" android:color="#FF0B403A"/><item android:offset="1" android:color="#FF071A18"/></gradient></aapt:attr></path></vector>\n'
    write(RES / 'drawable/ic_launcher_background.xml', bg_vector)
    for version in [26, 33]:
        mono = '\n    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />' if version >= 33 else ''
        adaptive = '<?xml version="1.0" encoding="utf-8"?>\n<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n    <background android:drawable="@drawable/ic_launcher_background" />\n    <foreground android:drawable="@drawable/ic_launcher_foreground" />' + mono + '\n</adaptive-icon>\n'
        for name in ['ic_launcher', 'ic_launcher_round']:
            write(RES / f'mipmap-anydpi-v{version}/{name}.xml', adaptive)
    for density, scale in DENSITIES.items():
        for name, shape in [('ic_launcher', '<rect x="18" y="18" width="72" height="72" rx="16"/>'), ('ic_launcher_round', '<circle cx="54" cy="54" r="36"/>')]:
            icon = svg('<g clip-path="url(#legacy-mask)"><path d="M0 0H108V108H0Z" fill="url(#android-bg)"/>' + mark + '</g>', android_bg + '<clipPath id="legacy-mask">' + shape + '</clipPath>', '18 18 72 72', 72)
            write(OUT / f'android/{name}.svg', icon)
            render(OUT / f'android/{name}.svg', RES / f'mipmap-{density}/{name}.png', int(48 * scale))
    composite = svg('<path d="M0 0H108V108H0Z" fill="url(#android-bg)"/>' + mark, android_bg, '18 18 72 72', 512)
    write(OUT / 'android/play-store.svg', composite)
    render(OUT / 'android/play-store.svg', OUT / 'android/play-store-512.png', 512)
    render(OUT / 'android/foreground.svg', OUT / 'android/foreground-432.png', 432)
    render(OUT / 'android/background.svg', OUT / 'android/background-432.png', 432, opaque=True)
    for name in ['ic_launcher_foreground', 'ic_launcher_background', 'ic_launcher_monochrome']:
        shutil.copyfile(RES / f'drawable/{name}.xml', OUT / f'android/{name}.xml')
    generate_mobile_android()
    generate_splash()


def desktop_artwork(windows=False, small=False):
    root = deepcopy(BASE)
    if windows:
        # Leave 40px around the 824px body and remove exterior shadows.
        root.set('viewBox', '64 64 896 896')
        for child in root:
            child.attrib.pop('filter', None)
    if small:
        clean_filters(root)
    # Put the white artwork above the tile lighting so it stays neutral.
    mark = spindle(560 if small else APPLE_WIDTH / BODY_SCALE)
    root.find(f'.//{{{SVG_NS}}}g[@mask]').append(ET.fromstring(f'<g xmlns="{SVG_NS}">{mark}</g>'))
    return element_text(root)


def generate_windows():
    write(OUT / 'windows/navigator.svg', desktop_artwork(windows=True))
    write(OUT / 'windows/navigator-small.svg', desktop_artwork(windows=True, small=True))
    render(OUT / 'windows/navigator.svg', OUT / 'windows/navigator-1024.png', 1024)
    for size in ICO_SIZES:
        target = OUT / f'windows/png/navigator-{size}.png'
        source = 'navigator-small.svg' if size <= 32 else 'navigator.svg'
        render(OUT / 'windows' / source, target, size)
    write_ico(OUT / 'windows/Navigator.ico', ICO_SIZES)


def write_ico(target, sizes):
    # Every ICO entry is rendered at its exact display size, including fractional DPI.
    pngs = [(OUT / f'windows/png/navigator-{size}.png').read_bytes() for size in sizes]
    offset = 6 + 16 * len(sizes)
    entries = []
    for size, data in zip(sizes, pngs):
        entries.append(struct.pack('<BBBBHHII', 0 if size == 256 else size, 0 if size == 256 else size, 0, 0, 1, 32, len(data), offset))
        offset += len(data)
    target.write_bytes(struct.pack('<HHH', 0, 1, len(pngs)) + b''.join(entries) + b''.join(pngs))


def generate_mobile_ios():
    # Keep the appearance settings editable in Icon Composer. Only the SVG is generated.
    composer = OUT / 'ios/Navigator.icon'
    write(composer / 'Assets/Spindle.svg', svg(spindle(IOS_COMPOSER_WIDTH)))
    shutil.copytree(composer, MOBILE_IMAGES / composer.name, dirs_exist_ok=True,
                    ignore=shutil.ignore_patterns('.DS_Store'))
    shutil.copyfile(OUT / 'ios/navigator-1024.png', MOBILE_IMAGES / 'icon.png')


def generate_mobile_splash():
    for color, target in [('ink', 'splash.png'), ('white', 'splash-dark.png')]:
        shutil.copyfile(MASTER.parent / f'png/navigator-mark-{color}.png', MOBILE_IMAGES / target)


def generate_mobile_android():
    # Both adaptive and themed icons use the same white alpha mask.
    shutil.copyfile(OUT / 'android/foreground.svg', OUT / 'android/monochrome.svg')
    render(OUT / 'android/foreground.svg', MOBILE_IMAGES / 'android-icon-foreground.png', 1024)
    render(OUT / 'android/background.svg', MOBILE_IMAGES / 'android-icon-background.png', 1024, opaque=True)
    shutil.copyfile(MOBILE_IMAGES / 'android-icon-foreground.png', MOBILE_IMAGES / 'android-icon-monochrome.png')


def preview(target, items, gap=48):
    """Show each exported icon at its labeled size on light and dark surfaces."""
    font = ImageFont.truetype(str(ROOT / 'mobile/assets/fonts/SunghyunSans-Medium.otf'), 16)
    width = sum(max(30, size) + gap for _, _, size in items)
    height = max(size for _, _, size in items) + 104
    sheet = Image.new('RGB', (width, 2 * height))
    draw = ImageDraw.Draw(sheet)
    for row, (bg, fg) in enumerate([('#F4F4F5', '#27272A'), ('#18181B', '#FAFAFA')]):
        top = row * height
        draw.rectangle((0, top, width, top + height), fill=bg)
        x = 0
        for label, filename, size in items:
            column = max(30, size) + gap
            icon = Image.open(OUT / filename).convert('RGBA')
            if icon.width != size:
                icon = icon.resize((size, size), Image.Resampling.LANCZOS)
            sheet.paste(icon, (x + (column - size) // 2, top + (height - size) // 2 - 16), icon)
            draw.text((x + column // 2, top + height - 36), label, font=font, fill=fg, anchor='mm')
            x += column
    sheet.save(OUT / target, optimize=True, icc_profile=SRGB_PROFILE)


def generate_previews():
    preview('platform-preview.png', [
        ('macOS', 'macos/Navigator.iconset/icon_256x256.png', 256),
        ('iOS', 'ios/navigator-1024.png', 206),
        ('Android', 'android/res/mipmap-xxxhdpi/ic_launcher_round.png', 192),
        ('Windows', 'windows/png/navigator-256.png', 224),
    ], gap=96)
    preview('windows/preview.png', [
        (str(size), f'windows/png/navigator-{size}.png', size) for size in ICO_SIZES
    ], gap=32)
    preview('android/optical-review.png', [
        ('Round', 'android/res/mipmap-xxxhdpi/ic_launcher_round.png', 192),
        ('Rounded square', 'android/res/mipmap-xxxhdpi/ic_launcher.png', 192),
        ('Play Store', 'android/play-store-512.png', 192),
    ], gap=96)


def package_icons():
    # Include the authoritative mark without maintaining a second source SVG.
    with ZipFile(OUT / 'Navigator-platform-icons.zip', 'w') as archive:
        def add(path, name):
            archive.writestr(ZipInfo(f'Navigator-icons/{name}'), path.read_bytes(), compress_type=ZIP_DEFLATED)

        add(MASTER, 'source/navigator-mark.svg')
        for path in sorted(OUT.rglob('*')):
            if path.name == 'README.md' or path.suffix in {'.icc', '.svg', '.png', '.xml', '.json', '.ico', '.icns'}:
                add(path, path.relative_to(OUT).as_posix())


def generate():
    # Modern Apple sources: opaque, square background and crisp transparent mark.
    bg_defs = deepcopy(DEFS)
    clean_filters(bg_defs)
    backgrounds = [deepcopy(node) for node in MASKED if node.tag.endswith('rect') or node.find(f'{{{SVG_NS}}}circle') is not None]
    background = svg(f'<g transform="scale({BODY_SCALE}) translate(-100 -100)">' + ''.join(element_text(n) for n in backgrounds) + '</g>', ''.join(element_text(n) for n in bg_defs))
    mark = spindle(APPLE_WIDTH)
    foreground = svg(mark)
    write(OUT / 'source/background.svg', background)
    for platform in ['macos', 'ios']:
        write(OUT / platform / 'layers/background.svg', background)
        write(OUT / platform / 'layers/foreground.svg', foreground)
        render(OUT / platform / 'layers/background.svg', OUT / platform / 'layers/background-1024.png', 1024, opaque=True)
        render(OUT / platform / 'layers/foreground.svg', OUT / platform / 'layers/foreground-1024.png', 1024)
        root = ET.fromstring(background)
        root.append(ET.fromstring(f'<g xmlns="{SVG_NS}">{mark}</g>'))
        write(OUT / platform / 'navigator-1024.svg', element_text(root))
        render(OUT / platform / 'navigator-1024.svg', OUT / platform / 'navigator-1024.png', 1024, opaque=True)

    # Preserve the 100px macOS compatibility inset and exterior shadows.
    write(OUT / 'macos/navigator.svg', desktop_artwork())
    render(OUT / 'macos/navigator.svg', OUT / 'macos/navigator.png', 1024)
    shutil.copyfile(OUT / 'macos/navigator.png', ROOT / 'public/logo/desktop/navigator.png')
    iconset = OUT / 'macos/Navigator.iconset'
    iconset.mkdir(exist_ok=True)
    for points in [16, 32, 128, 256, 512]:
        for scale in [1, 2]:
            suffix = '@2x' if scale == 2 else ''
            render(OUT / 'macos/navigator.svg', iconset / f'icon_{points}x{points}{suffix}.png', points * scale)
    if shutil.which('iconutil'):
        subprocess.run(['iconutil', '-c', 'icns', str(iconset), '-o', str(OUT / 'macos/Navigator.icns')], check=True)

    # iOS universal asset catalog and web-app touch icon.
    catalog = OUT / 'ios/AppIcon.appiconset'
    catalog.mkdir(exist_ok=True)
    shutil.copyfile(OUT / 'ios/navigator-1024.png', catalog / 'Navigator-1024.png')
    write(catalog / 'Contents.json', json.dumps({'images': [{'filename': 'Navigator-1024.png', 'idiom': 'universal', 'platform': 'ios', 'size': '1024x1024'}], 'info': {'author': 'xcode', 'version': 1}}, indent=2) + '\n')
    render(OUT / 'ios/navigator-1024.svg', ROOT / 'app/apple-icon.png', 180, opaque=True)

    generate_mobile_ios()
    generate_mobile_splash()
    generate_android()
    generate_windows()
    # Leave both tips inside the maskable icon's 40% safe radius.
    maskable = ET.fromstring(background)
    maskable.append(ET.fromstring(f'<g xmlns="{SVG_NS}">{spindle(560)}</g>'))
    with TemporaryDirectory() as tmp:
        source = Path(tmp) / 'maskable.svg'
        write(source, element_text(maskable))
        for size in [192, 512]:
            render(source, ROOT / f'public/web-app-manifest-{size}x{size}.png', size, opaque=True)
    # Keep the default favicon small. The SVG and touch icon cover larger sizes.
    write_ico(ROOT / 'app/favicon.ico', [16, 32, 48])
    shutil.copyfile(OUT / 'windows/navigator-small.svg', ROOT / 'app/icon0.svg')
    shutil.copyfile(OUT / 'windows/png/navigator-96.png', ROOT / 'app/icon1.png')
    shutil.copyfile(OUT / 'windows/navigator-1024.png', ROOT / 'public/logo/navigator.png')
    generate_previews()
    package_icons()
    print('Generated macOS, Android, Windows and iOS icon assets in assets/icons/.')


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    platform = parser.add_mutually_exclusive_group()
    platform.add_argument('--android-only', action='store_true', help='Regenerate only Android resources')
    platform.add_argument('--windows-only', action='store_true', help='Regenerate only Windows resources')
    platform.add_argument('--mobile-ios-only', action='store_true', help='Refresh the Icon Composer layer and Expo icons')
    args = parser.parse_args()
    if args.mobile_ios_only:
        generate_mobile_ios()
        print('Updated the Spindle layer, Expo icon package and PNG fallback.')
    elif args.windows_only:
        generate_windows()
        print('Generated Windows icon resources.')
    elif args.android_only:
        generate_android()
        print('Generated Android icon resources.')
    else:
        generate()
