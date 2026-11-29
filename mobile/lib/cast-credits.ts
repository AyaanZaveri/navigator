import type { MediaCastMember } from './home-catalog';

/** Prefer the complete series cast; preserve regular credits and name-only
 * fallback entries if a provider omits them. Never truncate the cast rail. */
export function mergeCastCredits(aggregate?: MediaCastMember[], regular?: MediaCastMember[], names?: string[]): MediaCastMember[] {
  const cast = new Map<string, MediaCastMember>();
  for (const person of [...(aggregate ?? []), ...(regular ?? [])]) {
    const current = cast.get(person.id);
    cast.set(person.id, current ? { ...current, role: current.role ?? person.role, image: current.image ?? person.image } : person);
  }
  const knownNames = new Set(Array.from(cast.values(), person => person.name.trim().toLowerCase()));
  for (const value of names ?? []) {
    const name = value.trim();
    const key = name.toLowerCase();
    if (!name || knownNames.has(key)) continue;
    knownNames.add(key);
    cast.set(`name:${key}`, { id: `name:${key}`, name });
  }
  return [...cast.values()];
}

/** All virtualized cast cells share one cross-axis size. Reserve the full
 * three-line budget even for people with short or missing roles. */
export function castRailLayout(fontScale: number, roomy = false) {
  const scale = Math.max(1, fontScale);
  const avatarSize = roomy ? 112 : 96;
  const width = Math.ceil((avatarSize + 16) * Math.min(scale, 1.6));
  const avatarGap = 8;
  const textGap = 2;
  const lineHeight = 19;
  const copyHeight = Math.ceil(3 * lineHeight * scale) + textGap;
  const itemGap = 16;
  return { width, avatarSize, avatarGap, textGap, lineHeight, copyHeight, itemGap,
    height: avatarSize + avatarGap + copyHeight, itemExtent: width + itemGap };
}

/** Give the performer's name priority, but always reserve a role line. */
export function castRoleLineLimit(nameLines: number) {
  return 3 - Math.max(1, Math.min(2, nameLines));
}
