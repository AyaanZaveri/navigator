import { copyFileSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';

// Keep mobile assets local to Metro, without introducing a web server or adding
// a dependency. Use the exact assets already vendored by the web player.
const web = new URL('../../public/flags/3x2/', import.meta.url);
const mobile = new URL('../assets/track-flags/', import.meta.url);
const names = new Intl.DisplayNames(['en'], { type: 'language', fallback: 'none' });
const flags = {};
const languages = {};

for (const name of readdirSync(web).filter(name => name.endsWith('.svg')).sort()) {
  flags[name.slice(0, -4)] = readFileSync(new URL(name, web), 'utf8');
}
for (const name of readdirSync(new URL('language/', web)).filter(name => name.endsWith('.svg')).sort()) {
  const language = name.slice(0, -4);
  const svg = readFileSync(new URL(`language/${name}`, web), 'utf8');
  const country = Object.keys(flags).find(code => flags[code] === svg);
  if (!country) throw new Error(`Missing representative country flag for ${language}`);
  languages[language] = { country, name: names.of(language) };
}

mkdirSync(mobile, { recursive: true });
writeFileSync(new URL('flags.json', mobile), `${JSON.stringify({ flags, languages }, null, 2)}\n`);
copyFileSync(new URL('LICENSE', web), new URL('LICENSE', mobile));
