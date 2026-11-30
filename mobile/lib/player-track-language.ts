import assets from '../assets/track-flags/flags.json';
import { formatTrackDisplay, type PlayerTrack } from './player-presentation';

const flags: Record<string, string | undefined> = assets.flags;
const languages: Record<string, { country: string; name: string } | undefined> = assets.languages;
const unknownCodes = new Set(['unknown', 'und', 'mul', 'zxx']);

// These legacy codes are also normalized by the web player. The ISO 639-2
// codes support native tracks on clients without Intl.getCanonicalLocales.
const aliases: Record<string, string> = { pob: 'pt-BR', pb: 'pt-BR', scc: 'sr', scr: 'hr' };
const iso6392: Record<string, string> = {
  ara: 'ar', ben: 'bn', bos: 'bs', bul: 'bg', cat: 'ca', chi: 'zh', zho: 'zh',
  hrv: 'hr', ces: 'cs', cze: 'cs', dan: 'da', dut: 'nl', nld: 'nl', eng: 'en',
  est: 'et', fin: 'fi', fra: 'fr', fre: 'fr', deu: 'de', ger: 'de', ell: 'el',
  gre: 'el', heb: 'he', hin: 'hi', hun: 'hu', isl: 'is', ice: 'is', ind: 'id',
  ita: 'it', jpn: 'ja', kor: 'ko', lav: 'lv', lit: 'lt', msa: 'ms', may: 'ms',
  nor: 'no', nob: 'nb', nno: 'nn', fas: 'fa', per: 'fa', pol: 'pl', por: 'pt',
  ron: 'ro', rum: 'ro', rus: 'ru', srp: 'sr', slk: 'sk', slo: 'sk', slv: 'sl',
  spa: 'es', swe: 'sv', tgl: 'tl', tam: 'ta', tel: 'te', tha: 'th', tur: 'tr',
  ukr: 'uk', urd: 'ur', vie: 'vi',
};

export function canonicalTrackLanguage(language?: string): string | undefined {
  const raw = language?.trim().replaceAll('_', '-').toLowerCase();
  if (!raw || unknownCodes.has(raw.split('-')[0])) return;
  const normalized = aliases[raw] ?? raw;
  try {
    if (typeof Intl !== 'undefined' && typeof Intl.getCanonicalLocales === 'function') return Intl.getCanonicalLocales(normalized)[0];
  } catch { return; }

  // Older native Intl environments may not support canonical locale methods.
  const match = /^([a-z]{2,3})(?:-([a-z]{4}))?(?:-([a-z]{2}|\d{3}))?$/.exec(normalized.toLowerCase());
  if (!match) return;
  const [, base, script, region] = match;
  return [iso6392[base] ?? base, script && script[0].toUpperCase() + script.slice(1), region?.toUpperCase()]
    .filter(Boolean).join('-');
}

let displayNames: Intl.DisplayNames | undefined;
try { displayNames = new Intl.DisplayNames(['en'], { type: 'language', fallback: 'none' }); } catch { /* Use local language names. */ }

function languageInfo(language?: string) {
  const canonical = canonicalTrackLanguage(language);
  if (!canonical) return;
  const match = /^([a-z]{2,8})(?:-[A-Z][a-z]{3})?(?:-([A-Z]{2}|\d{3}))?(?:-|$)/.exec(canonical);
  if (!match) return;
  const [, base, region] = match;
  const representative = languages[base];
  let label: string | undefined;
  try { label = displayNames?.of(canonical); } catch { /* Use local language names. */ }
  label ??= representative && (region ? `${representative.name} (${region})` : representative.name);
  if (!label) return;
  const country = region && Object.hasOwn(flags, region) ? region : representative?.country;
  return { canonical, baseName: representative?.name, label, flag: country ? flags[country] : undefined };
}

export function playerTrackFlag(language?: string): string | undefined {
  return languageInfo(language)?.flag;
}

/** Use language as the primary label and retain native track descriptions and codecs. */
export function formatLanguageTrack(
  track: { name?: string; label?: string; language?: string; codec?: string },
  index: number,
): Pick<PlayerTrack, 'label' | 'detail' | 'language'> {
  const info = languageInfo(track.language);
  if (!info) return formatTrackDisplay(track, index);

  const names = [track.name, track.label].map(value => value?.trim()).filter(Boolean) as string[];
  const redundant = [track.language, info.canonical, info.label, info.baseName, 'unknown']
    .map(value => value?.toLowerCase());
  const details: string[] = [];
  for (const name of names) {
    if (redundant.includes(name.toLowerCase())) continue;
    // "English SDH" and similar native labels already include the primary name.
    const prefix = [info.label, info.baseName].find(value => value && name.toLowerCase().startsWith(`${value.toLowerCase()} `));
    const detail = prefix ? name.slice(prefix.length).trim() : name;
    if (detail && !details.some(existing => existing.toLowerCase() === detail.toLowerCase())) details.push(detail);
  }
  const codec = track.codec?.trim().toUpperCase();
  if (codec && !details.some(detail => detail.toUpperCase().includes(codec))) details.push(codec);

  return {
    label: info.label,
    detail: details.length ? details.join(' · ') : undefined,
    language: info.canonical,
  };
}
