#!/usr/bin/env node
// Generates Navigator's Lucide icon data for the native Apple app.
//
// It combines the pinned lucide-react-native package with additional paths
// listed below and writes them as Swift to NavigatorKit. The SwiftUI view `LucideIcon` strokes
// them at any size and stroke width. It also copies Lucide's ISC license
// next to the other bundled licenses.
//
// Usage, from the repository root:
//
//   node apple/scripts/generate-lucide-icons.mjs [path/to/lucide-react-native]
//
// Pass the package path, or set LUCIDE_DIR. To get the package:
//
//   npm pack lucide-react-native@1.82.0 && tar -xzf lucide-react-native-1.82.0.tgz
//   node apple/scripts/generate-lucide-icons.mjs package
//
// To add an icon, add its Lucide component name to EXTRA_ICONS and run again.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const LUCIDE_VERSION = '1.82.0';

// The icons the Expo app imported. It was archived at the archive/expo-app
// tag, so the list is kept here.
const EXPO_ICONS = [
  'ArrowRight', 'Captions', 'CaptionsOff', 'Check', 'ChevronLeft', 'ChevronRight', 'ChevronsLeft',
  'ChevronsRight', 'ChevronsUpDown', 'CircleHelp', 'CircleMinus', 'Clapperboard', 'Crop', 'ExternalLink',
  'FastForward', 'Film', 'Gauge', 'Globe2', 'Heart', 'House', 'Info', 'ListVideo', 'Lock', 'Moon',
  'MoveHorizontal', 'Pause', 'Play', 'RefreshCw', 'RotateCcw', 'Scan', 'Search', 'SearchX', 'Server',
  'ServerOff', 'Settings', 'Shuffle', 'SlidersHorizontal', 'Star', 'Sun', 'Tv', 'User', 'X', 'Zap',
];

const EXTRA_ICONS = [
  // Genre chips on the title page (NavigatorKit `GenreIcon`).
  'BookUser', 'Camera', 'Cctv', 'Compass', 'Dices', 'Drama', 'FingerprintPattern', 'Flame', 'Ghost',
  'HeartCrack', 'Landmark', 'Laugh', 'MicVocal', 'Music', 'Newspaper', 'Palette', 'Rocket', 'Rose',
  'ScrollText', 'Sparkles', 'Swords', 'ToyBrick', 'Trophy', 'UsersRound', 'VenetianMask', 'WandSparkles',
  // The download ring's ready state.
  'ArrowDown',
  // Title page actions.
  'ChevronDown', 'Download', 'Eye', 'EyeOff',
  // Ask Navigator's Send button.
  'ArrowUp',
  // The Request pill's states on the title page.
  'CircleSlash', 'Clock', 'Plus',
  // The Ashes urn and mixed martial arts in Sports.
  'Amphora', 'HandFist',
  // Live TV's channel groups (NavigatorKit `LiveGroupIcon`).
  'Church', 'Crown', 'Globe', 'LayoutGrid', 'List', 'RadioTower', 'Repeat', 'Ticket', 'TreePine',
];

// Icons from Lucide Lab (github.com/lucide-icons/lucide-lab), Lucide's own
// set for icons drawn to its design guide but not yet in the main package.
// Same ISC license and copyright as Lucide. Copied from icons/<name>.svg.
const LAB_ICONS = {
  Cactus: {
    node: [
      ['path', { d: 'M5 8v6a2 2 0 0 0 2 2h2' }],
      ['path', { d: 'M15 14h2a2 2 0 0 0 2-2V6' }],
      ['path', { d: 'M9 22V5a3 3 0 1 1 6 0v17' }],
      ['path', { d: 'M7 22h10' }],
    ],
  },
  // @lucide/lab 0.25.0, icon-nodes.json.
  CricketWicket: {
    node: [
      ['path', { d: 'm6 2 4 2' }],
      ['path', { d: 'm14 3 4-1' }],
      ['circle', { cx: 12, cy: 13, r: 2 }],
      ['path', { d: 'M6 7v15' }],
      ['path', { d: 'm13 7-.3 4.1' }],
      ['path', { d: 'M12.5 14.9 12 22' }],
      ['path', { d: 'M18 7v15' }],
    ],
  },
  TennisRacket: {
    node: [
      ['path', { d: 'M10.7 4.7c3-3 7.4-3.6 9.8-1.2s1.8 6.8-1.2 9.8a9.5 9.5 0 0 1-4.3 2.5c-2.1.5-4.1.1-5.5-1.3S7.7 11.1 8.2 9a9.5 9.5 0 0 1 2.5-4.3' }],
      ['path', { d: 'M8.2 9 6 18l9-2.2' }],
      ['path', { d: 'm2 22 4-4' }],
      ['circle', { cx: 20, cy: 20, r: 2 }],
    ],
  },
  GoalNet: {
    node: [
      ['path', { d: 'M2 20V6a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v14' }],
      ['path', { d: 'M8 8v12' }],
      ['path', { d: 'M12 8v12' }],
      ['path', { d: 'M16 8v12' }],
      ['path', { d: 'M6 10h12' }],
      ['path', { d: 'M6 14h12' }],
      ['path', { d: 'M6 18h12' }],
    ],
  },
};

// These sports were added after the app's pinned Lucide version.
// Copied from lucide 1.98.0, dist/esm/icons/<name>.mjs (same ISC license).
const SPORT_ICONS = {
  Baseball: {
    node: [
      ['circle', { cx: 12, cy: 12, r: 10 }],
      ['path', { d: 'M2 12A10 10 0 0 0 12 2' }],
      ['path', { d: 'M22 12a10 10 0 0 0-10 10' }],
      ['path', { d: 'm11.5 8.5-2-2' }],
      ['path', { d: 'm14.5 17.5-2-2' }],
      ['path', { d: 'm17.5 14.5-2-2' }],
      ['path', { d: 'm8.5 11.5-2-2' }],
    ],
  },
  Basketball: {
    node: [
      ['path', { d: 'M19 4.9 5 19.1' }],
      ['path', { d: 'M2 12A10 10 0 0 0 12 2' }],
      ['path', { d: 'M22 12a10 10 0 0 0-10 10' }],
      ['path', { d: 'm5 4.9 14 14.2' }],
      ['circle', { cx: 12, cy: 12, r: 10 }],
    ],
  },
  BoxingGlove: {
    node: [
      ['path', { d: 'M12 17h3' }],
      ['path', { d: 'M5 7a2 2 0 0 0-2 2v2.5a5.5 5.5 0 0 0 4.1 5.32c.501.132.9.554.9 1.072V20a2 2 0 0 0 2 2h7a2 2 0 0 0 2-2v-2a1 1 0 0 1 .293-.707C20.293 16.293 21 14 21 12V7a5 5 0 0 0-5-5h-4a5 5 0 0 0-5 5z' }],
      ['path', { d: 'M7 7v4' }],
    ],
  },
  Football: {
    node: [
      ['path', { d: 'm12 7.055-4.703 3.417-2.905-.944' }],
      ['path', { d: 'm15.651 21.312 1.051-2.84-1.795-2.471 1.797-5.53L12 7.056V4' }],
      ['path', { d: 'm16.702 18.472 3.026-.122' }],
      ['path', { d: 'm16.704 10.472 2.905-.944.819-2.915' }],
      ['path', { d: 'm19.609 9.528 2.376 1.877' }],
      ['path', { d: 'm3.573 6.612.819 2.916-2.376 1.877' }],
      ['path', { d: 'M7.297 10.472 9.094 16h5.813' }],
      ['path', { d: 'm8.35 21.312-1.052-2.84-3.026-.122' }],
      ['path', { d: 'm9.094 16-1.796 2.472' }],
      ['path', { d: 'M9.48 2.32 12 4l2.52-1.68' }],
      ['circle', { cx: 12, cy: 12, r: 10 }],
    ],
  },
  FootballHelmet: {
    node: [
      ['path', { d: 'M11 13a3 3 0 0 1 3-3h6.577c.632 0 1.107-.582.906-1.181A10 10 0 1 0 4.797 18.936 3.63 3.63 0 0 0 11 16.368z' }],
      ['path', { d: 'M11 14h9a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2 5 5 0 0 1-5-5v-3' }],
      ['path', { d: 'M22 18H10.7' }],
      ['path', { d: 'M7 14h.01' }],
    ],
  },
};

// Navigator's own glyphs on the Lucide grid: Back 10 and Forward 10 from the
// Expo app's mobile/components/playback/player-icons.tsx, and 4K.
const CUSTOM_ICONS = {
  // Lucide has `hd` but no 4K. The same frame and letters: the 4 is its H
  // without the lower left leg, and the K has Lucide's 45 degree strokes.
  UltraHd: {
    source: 'apple/scripts/generate-lucide-icons.mjs',
    strokeWidth: 2,
    node: [
      ['rect', { x: 2, y: 5, width: 20, height: 14, rx: 2 }],
      ['path', { d: 'M10 12H6V9' }],
      ['path', { d: 'M10 15V9' }],
      ['path', { d: 'M14 15V9' }],
      ['path', { d: 'm18 9-4 4' }],
      ['path', { d: 'm15 12 3 3' }],
    ],
  },
  Seek10Backward: {
    source: 'mobile/components/playback/player-icons.tsx',
    strokeWidth: 1.75,
    node: [
      ['path', { d: 'M10 4.5h2a8.5 8.5 0 1 1-7.36 4.25' }],
      ['path', { d: 'M12.5 2 10 4.5 12.5 7' }],
      ['path', { d: 'M7.75 11 9.25 9.5v7' }],
      ['rect', { x: 12.25, y: 9.5, width: 4.25, height: 7, rx: 2.125 }],
    ],
  },
  Seek10Forward: {
    source: 'mobile/components/playback/player-icons.tsx',
    strokeWidth: 1.75,
    node: [
      ['path', { d: 'M14 4.5h-2a8.5 8.5 0 1 0 7.36 4.25' }],
      ['path', { d: 'M11.5 2 14 4.5 11.5 7' }],
      ['path', { d: 'M7.75 11 9.25 9.5v7' }],
      ['rect', { x: 12.25, y: 9.5, width: 4.25, height: 7, rx: 2.125 }],
    ],
  },
};

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '../..');
const lucideArg = process.argv[2] ?? process.env.LUCIDE_DIR;
const output = path.join(repo, 'apple/Packages/NavigatorKit/Sources/NavigatorKit/LucideIcons.swift');
const licenseOutput = path.join(repo, 'apple/Navigator/DesignSystem/Licenses/Lucide-LICENSE.txt');

function fail(message) {
  console.error(message);
  process.exit(1);
}

if (!lucideArg) fail(`Pass the path to lucide-react-native ${LUCIDE_VERSION}, or set LUCIDE_DIR.`);
const lucideDir = path.resolve(lucideArg);
const installed = JSON.parse(fs.readFileSync(path.join(lucideDir, 'package.json'), 'utf8')).version;
if (installed !== LUCIDE_VERSION) fail(`${lucideDir} is lucide-react-native ${installed}; Navigator pins ${LUCIDE_VERSION}.`);

const SPORT_HEADINGS = ['HockeyStick', 'RugbyBall', 'Volleyball'];
const names = new Set([...EXPO_ICONS, ...EXTRA_ICONS, ...SPORT_HEADINGS]);

const iconsDir = path.join(lucideDir, 'dist/esm/icons');

function kebab(name) {
  return name
    .replace(/Icon$/, '')
    .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
    .replace(/([A-Za-z])([0-9])/g, '$1-$2')
    .toLowerCase();
}

/** Reads an icon module, following alias re-exports such as circle-help. */
function iconData(file, seen = new Set()) {
  if (seen.has(file)) fail(`Alias loop at ${file}`);
  seen.add(file);
  const text = fs.readFileSync(file, 'utf8');
  const alias = text.match(/export\s*\{\s*default\s*\}\s*from\s*['"]\.\/([^'"]+)['"]/);
  if (alias) return iconData(path.join(path.dirname(file), alias[1]), seen);
  const literal = text.match(/const __iconData = (\{[\s\S]*?\n\});/);
  if (!literal) fail(`No icon data in ${file}`);
  // The package is a local, pinned dependency; its literal is plain data.
  return new Function(`return ${literal[1]};`)();
}

const SWIFT_KEYWORDS = new Set(['repeat', 'return', 'switch', 'case', 'default', 'import', 'in', 'is', 'as', 'do', 'if', 'else', 'for', 'while', 'let', 'var', 'func', 'class', 'struct', 'enum', 'protocol', 'extension', 'self', 'super', 'true', 'false', 'nil', 'where', 'try', 'throw', 'defer', 'guard', 'operator', 'static', 'subscript', 'init', 'deinit', 'internal', 'private', 'public', 'fileprivate', 'open', 'inout', 'any', 'some', 'Type']);

function caseName(name) {
  const base = name.replace(/Icon$/, '');
  const result = base[0].toLowerCase() + base.slice(1);
  return SWIFT_KEYWORDS.has(result) ? `\`${result}\`` : result;
}

function number(value, attribute) {
  const parsed = Number(value);
  if (!Number.isFinite(parsed)) fail(`Bad number ${value} for ${attribute}`);
  return Number.isInteger(parsed) ? `${parsed}` : `${parsed}`;
}

function swiftString(value) {
  return JSON.stringify(value);
}

function points(list) {
  return list.trim().split(/[\s,]+/).map(value => number(value, 'points')).join(', ');
}

function element([tag, attributes]) {
  const a = attributes;
  switch (tag) {
    case 'path': return `.path(${swiftString(a.d)})`;
    case 'circle': return `.circle(cx: ${number(a.cx, 'cx')}, cy: ${number(a.cy, 'cy')}, r: ${number(a.r, 'r')})`;
    case 'ellipse': return `.ellipse(cx: ${number(a.cx, 'cx')}, cy: ${number(a.cy, 'cy')}, rx: ${number(a.rx, 'rx')}, ry: ${number(a.ry, 'ry')})`;
    case 'rect': {
      const rx = a.rx ?? a.ry ?? 0;
      const ry = a.ry ?? a.rx ?? 0;
      return `.rect(x: ${number(a.x ?? 0, 'x')}, y: ${number(a.y ?? 0, 'y')}, width: ${number(a.width, 'width')}, height: ${number(a.height, 'height')}, rx: ${number(rx, 'rx')}, ry: ${number(ry, 'ry')})`;
    }
    case 'line': return `.line(x1: ${number(a.x1, 'x1')}, y1: ${number(a.y1, 'y1')}, x2: ${number(a.x2, 'x2')}, y2: ${number(a.y2, 'y2')})`;
    case 'polyline': return `.polyline([${points(a.points)}])`;
    case 'polygon': return `.polygon([${points(a.points)}])`;
    default: fail(`Unsupported SVG element <${tag}>`);
  }
}

const icons = [];
for (const name of [...names].sort()) {
  const file = path.join(iconsDir, `${kebab(name)}.mjs`);
  if (!fs.existsSync(file)) fail(`No Lucide icon file for ${name} (${file})`);
  const data = iconData(file);
  icons.push({ name, swift: caseName(name), raw: kebab(name), lucide: data.name, node: data.node, strokeWidth: 2 });
}
for (const [name, sport] of Object.entries(SPORT_ICONS)) {
  icons.push({ name, swift: caseName(name), raw: kebab(name), lucide: kebab(name), node: sport.node, strokeWidth: 2 });
}
for (const [name, lab] of Object.entries(LAB_ICONS)) {
  icons.push({ name, swift: caseName(name), raw: `lab-${kebab(name)}`, lucide: null, lab: kebab(name), node: lab.node, strokeWidth: 2 });
}
for (const [name, custom] of Object.entries(CUSTOM_ICONS)) {
  icons.push({ name, swift: caseName(name), raw: `navigator-${kebab(name)}`, lucide: null, source: custom.source, node: custom.node, strokeWidth: custom.strokeWidth });
}

const lines = [];
lines.push('// Generated by apple/scripts/generate-lucide-icons.mjs. Do not edit by hand.');
lines.push(`// Icon geometry from lucide-react-native ${installed} (ISC License).`);
lines.push('');
lines.push('import Foundation');
lines.push('');
lines.push('/// Every Lucide icon the Expo app imports, the extra icons the Apple app');
lines.push('/// uses, Lucide Lab icons, and Navigator glyphs drawn on the Lucide grid.');
lines.push('/// Draw them with the app\'s `LucideIcon` view.');
lines.push('public enum Lucide: String, CaseIterable, Sendable {');
for (const icon of icons) {
  const doc = SPORT_ICONS[icon.name] ? `Lucide 1.98.0 \`${icon.raw}\`.`
    : SPORT_HEADINGS.includes(icon.name) ? `Lucide \`${icon.lucide}\`.`
    : icon.lucide ? `Lucide \`${icon.lucide}\` (\`${icon.name}\` in ${EXTRA_ICONS.includes(icon.name) ? 'the Apple app only' : 'mobile'}).`
    : icon.lab ? `Lucide Lab \`${icon.lab}\`.` : `Navigator glyph from \`${icon.source}\`.`;
  lines.push(`    /// ${doc}`);
  lines.push(`    case ${icon.swift} = ${swiftString(icon.raw)}`);
}
lines.push('');
lines.push(`    /// The lucide-react-native version the geometry comes from.`);
lines.push(`    public static let packageVersion = ${swiftString(installed)}`);
lines.push('');
lines.push('    /// The SVG elements on the 24 x 24 grid.');
lines.push('    public var elements: [IconElement] {');
lines.push('        switch self {');
for (const icon of icons) {
  lines.push(`        case .${icon.swift.replace(/`/g, '')}:`);
  lines.push('            [');
  for (const node of icon.node) lines.push(`                ${element(node)},`);
  lines.push('            ]');
}
lines.push('        }');
lines.push('    }');
lines.push('');
lines.push('    /// The stroke width mobile draws the icon with by default.');
lines.push('    public var defaultStrokeWidth: Double {');
const widths = new Map();
for (const icon of icons.filter(icon => icon.strokeWidth !== 2)) {
  widths.set(icon.strokeWidth, [...(widths.get(icon.strokeWidth) ?? []), '.' + icon.swift.replace(/`/g, '')]);
}
if (widths.size) {
  lines.push('        switch self {');
  for (const [width, cases] of widths) lines.push(`        case ${cases.join(', ')}: ${width}`);
  lines.push('        default: 2');
  lines.push('        }');
} else {
  lines.push('        2');
}
lines.push('    }');
lines.push('}');
lines.push('');

fs.writeFileSync(output, lines.join('\n'));
fs.mkdirSync(path.dirname(licenseOutput), { recursive: true });
fs.copyFileSync(path.join(lucideDir, 'LICENSE'), licenseOutput);
console.log(`Wrote ${icons.length} icons (lucide-react-native ${installed}) to ${path.relative(repo, output)}`);
