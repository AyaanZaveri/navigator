#!/usr/bin/env python3
"""Make the images for the AltStore and SideStore source in apple/altstore/.

AltStore and SideStore mask the app icon to the app icon shape and the source
icon to a circle, so app-icon.png is a full-bleed square with no corners of its own.
It follows the Icon Composer package in assets/icons/apple/Navigator.icon: the
teal gradient, the white Spindle layer and its neutral shadow and highlight.

Run from the repository root. It needs Pillow and the repository's npm packages
(sharp renders the SVG):

    python3 apple/altstore/generate-assets.py
"""

import json
import re
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'apple/altstore'
COMPOSER = ROOT / 'assets/icons/apple/Navigator.icon'
FONTS = ROOT / 'apple/Navigator/DesignSystem/Fonts'
GALLERY = ROOT / 'docs/media/reddit/dark'

# The Spindle box's width on a 1024-pixel icon. Icon Composer's iOS render
# (assets/icons/apple/previews/27-default.png) draws the mark at 61.7% of the
# icon's width, larger than its 636-point layer, so this matches the render.
MARK_WIDTH = 760


def render_svg(svg, target, width, height):
    """Rasterize an SVG string with sharp, at its own pixel size."""
    js = ("require('sharp')(require('fs').readFileSync(0), {density: 72})"
          ".png().toFile(process.argv[1])")
    subprocess.run(['node', '-e', js, str(target)], cwd=ROOT, input=svg.encode(), check=True)
    with Image.open(target) as image:
        assert image.size == (width, height), image.size


def composer_colors():
    """The background gradient stops from icon.json, as hex."""
    icon = json.loads((COMPOSER / 'icon.json').read_text())
    stops = icon['fill-specializations'][0]['value']['linear-gradient']

    def hex_color(value):
        r, g, b, _ = (float(part) for part in value.split(':')[1].split(','))
        return '#%02X%02X%02X' % tuple(round(channel * 255) for channel in (r, g, b))

    return [hex_color(stop) for stop in stops]


def spindle_path():
    svg = (COMPOSER / 'Assets/Spindle.svg').read_text()
    return re.search(r' d="([^"]+)"', svg).group(1)


def icon_svg(size=1024):
    top, bottom = composer_colors()
    scale = MARK_WIDTH / 100 * size / 1024
    mark = (f'<path fill-rule="evenodd" d="{spindle_path()}" '
            f'transform="translate({size / 2} {size / 2}) scale({scale}) translate(-50 -50)"')
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 {size} {size}">
  <defs>
    <linearGradient id="bg" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="{top}"/>
      <stop offset="1" stop-color="{bottom}"/>
    </linearGradient>
    <radialGradient id="glow" cx="0.5" cy="0" r="0.75">
      <stop offset="0" stop-color="#FFFFFF" stop-opacity="0.10"/>
      <stop offset="1" stop-color="#FFFFFF" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="face" x1="0.15" y1="0.1" x2="0.85" y2="0.95">
      <stop offset="0" stop-color="#FFFFFF"/>
      <stop offset="0.55" stop-color="#F4F8F8"/>
      <stop offset="1" stop-color="#D2DEDD"/>
    </linearGradient>
    <filter id="shadow" x="-30%" y="-30%" width="160%" height="160%">
      <feGaussianBlur stdDeviation="{size * 0.018}"/>
    </filter>
  </defs>
  <rect width="{size}" height="{size}" fill="url(#bg)"/>
  <rect width="{size}" height="{size}" fill="url(#glow)"/>
  <g filter="url(#shadow)" opacity="0.45" transform="translate(0 {size * 0.014})">{mark} fill="#001A1D"/></g>
  {mark} fill="url(#face)"/>
  {mark} fill="none" stroke="#FFFFFF" stroke-opacity="0.8" stroke-width="{4 * size / 1024 / scale}"/>
</svg>'''


def header_svg(width, height):
    top, bottom = composer_colors()
    big = height * 1.55 / 100
    mark = f'<path fill-rule="evenodd" d="{spindle_path()}" transform="translate({width * 0.80} {height * 0.56}) scale({big}) translate(-50 -50)"'
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}">
  <defs>
    <linearGradient id="bg" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0" stop-color="{top}"/>
      <stop offset="0.55" stop-color="{bottom}"/>
      <stop offset="1" stop-color="#061214"/>
    </linearGradient>
    <radialGradient id="glow" cx="0.78" cy="0.45" r="0.55">
      <stop offset="0" stop-color="#74F6E5" stop-opacity="0.22"/>
      <stop offset="1" stop-color="#74F6E5" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="glass" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0" stop-color="#FFFFFF" stop-opacity="0.20"/>
      <stop offset="1" stop-color="#FFFFFF" stop-opacity="0.03"/>
    </linearGradient>
    <linearGradient id="rim" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0" stop-color="#FFFFFF" stop-opacity="0.55"/>
      <stop offset="1" stop-color="#FFFFFF" stop-opacity="0.08"/>
    </linearGradient>
  </defs>
  <rect width="{width}" height="{height}" fill="url(#bg)"/>
  <rect width="{width}" height="{height}" fill="url(#glow)"/>
  {mark} fill="url(#glass)"/>
  {mark} fill="none" stroke="url(#rim)" stroke-width="{2.5 / big}"/>
</svg>'''


def make_header(width=1800, height=900):
    target = OUT / 'header.png'
    render_svg(header_svg(width, height), target, width, height)
    header = Image.open(target).convert('RGBA')
    lockup = Image.open(ROOT / 'assets/identity/png/navigator-lockup-white.png').convert('RGBA')
    lockup_width = round(width * 0.40)
    lockup = lockup.resize((lockup_width, round(lockup.height * lockup_width / lockup.width)), Image.LANCZOS)
    left = round(width * 0.075)
    top = round(height * 0.36)
    header.alpha_composite(lockup, (left, top))
    draw = ImageDraw.Draw(header)
    title = ImageFont.truetype(str(FONTS / 'SunghyunSans-Medium.otf'), round(height * 0.062))
    small = ImageFont.truetype(str(FONTS / 'SunghyunSans-Regular.otf'), round(height * 0.040))
    line = top + lockup.height + round(height * 0.06)
    draw.text((left + round(width * 0.004), line), 'Jellyfin for iPhone and iPad', font=title, fill=(255, 255, 255, 235))
    draw.text((left + round(width * 0.004), line + round(height * 0.095)), 'Free and open source', font=small, fill=(255, 255, 255, 150))
    header.convert('RGB').save(target, optimize=True)


def make_icon():
    render_svg(icon_svg(), OUT / 'app-icon.png', 1024, 1024)
    with Image.open(OUT / 'app-icon.png') as image:
        image.convert('RGB').save(OUT / 'app-icon.png', optimize=True)


if __name__ == '__main__':
    make_icon()
    make_header()
    print('Wrote app-icon.png and header.png in apple/altstore/')
