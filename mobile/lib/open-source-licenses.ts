// Data helpers for the Open source licenses screens. The data comes from
// lib/open-source-licenses.json, which scripts/generate-open-source-licenses.mjs writes.

export type LicenseGroup = 'app' | 'playback' | 'images' | 'design' | 'javascript';

export type LicenseEntry = {
  id: string;
  name: string;
  version?: string;
  license: string;
  url?: string;
  platforms?: string[];
  group: LicenseGroup;
  /** Indexes into LicenseData.texts. */
  texts: number[];
};

export type LicenseData = { entries: LicenseEntry[]; texts: string[] };

export type LicenseRow =
  | { type: 'header'; key: string; title: string }
  | { type: 'entry'; key: string; entry: LicenseEntry };

const GROUP_TITLES: Record<LicenseGroup, string> = {
  app: 'Navigator',
  playback: 'Playback',
  images: 'Images',
  design: 'Fonts and components',
  javascript: 'JavaScript packages',
};

/** Entries that ship on this platform. Entries without a platform list ship everywhere. */
export function licenseEntriesFor(data: LicenseData, platform: string): LicenseEntry[] {
  return data.entries.filter(entry => !entry.platforms || entry.platforms.includes(platform));
}

/** Flat rows for a virtualized list: a header before each group, then its entries. */
export function licenseRows(entries: LicenseEntry[]): LicenseRow[] {
  const rows: LicenseRow[] = [];
  let group: LicenseGroup | undefined;
  for (const entry of entries) {
    if (entry.group !== group) {
      group = entry.group;
      rows.push({ type: 'header', key: `header-${group}`, title: GROUP_TITLES[group] });
    }
    rows.push({ type: 'entry', key: entry.id, entry });
  }
  return rows;
}

/** The muted line under a package name, for example "7.76.0 · MIT". */
export function licenseSummary(entry: LicenseEntry): string {
  return entry.version ? `${entry.version} · ${entry.license}` : entry.license;
}

export function licenseTexts(data: LicenseData, entry: LicenseEntry): string[] {
  return entry.texts.map(index => data.texts[index]).filter((text): text is string => typeof text === 'string');
}
