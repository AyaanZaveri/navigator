import { copyFileSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';

// Keep mobile assets local to Metro, without introducing a web server or adding
// a dependency. Use the exact Circle Flags and language map the web player uses.
const web = new URL('../../public/flags/circle/', import.meta.url);
const webMap = new URL('../../lib/media/track-flags.ts', import.meta.url);
const mobile = new URL('../assets/track-flags/', import.meta.url);
const names = new Intl.DisplayNames(['en'], { type: 'language', fallback: 'none' });
const flags = {};
const languages = {};

for (const name of readdirSync(web).filter(name => name.endsWith('.svg')).sort()) {
  flags[name.slice(0, -4).toUpperCase()] = readFileSync(new URL(name, web), 'utf8');
}

const source = readFileSync(webMap, 'utf8');
const map = /const languageCountries[^{]*(\{[\s\S]*?\});/.exec(source);
if (!map) throw new Error('Missing languageCountries in lib/media/track-flags.ts');
for (const [language, country] of Object.entries(JSON.parse(map[1]))) {
  if (!flags[country]) throw new Error(`Missing representative country flag for ${language}`);
  const name = names.of(language);
  if (!name) throw new Error(`Missing English name for ${language}`);
  languages[language] = { country, name };
}

mkdirSync(mobile, { recursive: true });
writeFileSync(new URL('flags.json', mobile), `${JSON.stringify({ flags, languages }, null, 2)}\n`);
copyFileSync(new URL('LICENSE', web), new URL('LICENSE', mobile));
