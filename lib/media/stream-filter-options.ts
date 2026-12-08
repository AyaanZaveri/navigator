export const streamFilterGroups = [
  { label: "Resolution", options: [
    { value: "2160p", label: "2160p" },
    { value: "1440p", label: "1440p" },
    { value: "1080p", label: "1080p" },
    { value: "720p", label: "720p" },
    { value: "480p", label: "480p" },
  ] },
  { label: "Source", options: [
    { value: "bluray", label: "Blu-ray" },
    { value: "remux", label: "Remux" },
    { value: "webdl", label: "WEB-DL" },
    { value: "webrip", label: "WEBRip" },
    { value: "hdtv", label: "HDTV" },
    { value: "dvd", label: "DVD" },
  ] },
  { label: "Dynamic range", options: [
    { value: "dolby-vision", label: "Dolby Vision" },
    { value: "hdr10plus", label: "HDR10+" },
    { value: "hdr10", label: "HDR10" },
    { value: "hdr", label: "HDR" },
    { value: "sdr", label: "SDR" },
  ] },
  { label: "Presentation", options: [
    { value: "imax", label: "IMAX" },
  ] },
  { label: "Audio", options: [
    { value: "atmos", label: "Dolby Atmos" },
    { value: "truehd", label: "TrueHD" },
    { value: "dts-x", label: "DTS:X" },
    { value: "dts-hd", label: "DTS-HD" },
    { value: "ddp", label: "DD+" },
    { value: "dd", label: "DD" },
    { value: "dts", label: "DTS" },
    { value: "aac", label: "AAC" },
  ] },
  { label: "Video codec", options: [
    { value: "hevc", label: "HEVC / H.265" },
    { value: "h264", label: "H.264" },
    { value: "av1", label: "AV1" },
  ] },
] as const;

/** Alternatives within a group match any selected tag; different groups must all match. */
export function matchesStreamFilters(tags: ReadonlySet<string>, selected: readonly string[]) {
  return streamFilterGroups.every(group => {
    const active = group.options.filter(option => selected.includes(option.value));
    return active.length === 0 || active.some(option => tags.has(option.value));
  });
}

/** Derive facets from unfiltered results for the selected add-on (null means all). */
export function getAvailableStreamFilterGroups(
  streams: readonly { addonId: string; tags: ReadonlySet<string> }[],
  addonId: string | null,
) {
  const available = new Set<string>();
  for (const stream of streams) {
    if (addonId !== null && stream.addonId !== addonId) continue;
    for (const tag of stream.tags) available.add(tag);
  }
  return streamFilterGroups.map(group => ({
    label: group.label,
    options: group.options.filter(option => available.has(option.value)),
  })).filter(group => group.options.length > 0);
}

export type AvailableStreamFilterGroups = ReturnType<typeof getAvailableStreamFilterGroups>;

export function retainAvailableStreamFilters(filters: string[], groups: AvailableStreamFilterGroups) {
  const available = new Set<string>(groups.flatMap(group => group.options.map(option => option.value)));
  const retained = filters.filter(value => available.has(value));
  return retained.length === filters.length ? filters : retained;
}
