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

function withShortLanguageCode(canonical: string): string {
  // Hermes on iOS keeps ISO 639-2 codes such as "eng" instead of aliasing them.
  const [base, ...rest] = canonical.split('-');
  const short = iso6392[base.toLowerCase()];
  return short ? [short, ...rest].join('-') : canonical;
}

export function canonicalTrackLanguage(language?: string): string | undefined {
  const raw = language?.trim().replaceAll('_', '-').toLowerCase();
  if (!raw || unknownCodes.has(raw.split('-')[0])) return;
  const normalized = aliases[raw] ?? raw;
  try {
    if (typeof Intl !== 'undefined' && typeof Intl.getCanonicalLocales === 'function') {
      return withShortLanguageCode(Intl.getCanonicalLocales(normalized)[0]);
    }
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

// Readable names for the codecs that native engines report.
const codecNames: Record<string, string> = {
  aac: 'AAC', ac3: 'Dolby Digital', eac3: 'Dolby Digital Plus', 'e-ac-3': 'Dolby Digital Plus',
  truehd: 'Dolby TrueHD', dts: 'DTS', flac: 'FLAC', opus: 'Opus', vorbis: 'Vorbis', mp3: 'MP3',
  alac: 'ALAC', subrip: 'SRT', srt: 'SRT', ass: 'ASS', ssa: 'SSA', webvtt: 'WebVTT', vtt: 'WebVTT',
  hdmv_pgs_subtitle: 'PGS', pgs: 'PGS', pgssub: 'PGS', dvd_subtitle: 'VobSub', dvdsub: 'VobSub',
  mov_text: 'Timed Text', tx3g: 'Timed Text',
};

export function formatTrackCodec(codec?: string): string | undefined {
  const value = codec?.trim();
  if (!value) return;
  return codecNames[value.toLowerCase()] ?? value.toUpperCase();
}

/** Use language as the primary label and retain native track descriptions and codecs. */
export function formatLanguageTrack(
  track: { name?: string; label?: string; language?: string; codec?: string },
  index: number,
): Pick<PlayerTrack, 'label' | 'detail' | 'language'> {
  const info = languageInfo(track.language);
  const codec = formatTrackCodec(track.codec);
  if (!info) {
    const display = formatTrackDisplay({ ...track, codec: undefined }, index);
    return { ...display, detail: [display.detail, codec].filter(Boolean).join(' · ') || undefined };
  }

  const names = [track.name, track.label].map(value => value?.trim()).filter(Boolean) as string[];
  const redundant = [track.language, info.canonical, info.canonical.split('-')[0], info.label, info.baseName, 'unknown']
    .map(value => value?.toLowerCase());
  const details: string[] = [];
  for (const name of names) {
    // Engines name untitled tracks "ENG (eac3)". The codec is shown separately.
    const generated = /^(.*?)\s*\(([^)]+)\)$/.exec(name);
    const suffix = generated?.[2].trim().toLowerCase();
    const base = generated && suffix && (suffix === track.codec?.trim().toLowerCase() || Object.hasOwn(codecNames, suffix))
      ? generated[1].trim()
      : name;
    if (!base || redundant.includes(base.toLowerCase())) continue;
    // "English SDH" and similar native labels already include the primary name.
    const prefix = [info.label, info.baseName].find(value => value && base.toLowerCase().startsWith(`${value.toLowerCase()} `));
    const detail = prefix ? base.slice(prefix.length).trim() : base;
    if (detail && !details.some(existing => existing.toLowerCase() === detail.toLowerCase())) details.push(detail);
  }
  if (codec && !details.some(detail => detail.toUpperCase().includes(codec.toUpperCase()))) details.push(codec);

  return {
    label: info.label,
    detail: details.length ? details.join(' · ') : undefined,
    language: info.canonical,
  };
}

/** Match the web track menus: known languages first, English first, then by name. */
export function sortLanguageTracks<T extends Pick<PlayerTrack, 'label' | 'language'>>(tracks: readonly T[]): T[] {
  return tracks
    .map((track, index) => {
      const info = languageInfo(track.language);
      return { track, index, known: !!info, english: info?.canonical.split('-')[0] === 'en' };
    })
    .sort((a, b) => Number(b.known) - Number(a.known)
      || Number(b.english) - Number(a.english)
      || a.track.label.localeCompare(b.track.label, 'en')
      || a.index - b.index)
    .map(({ track }) => track);
}
