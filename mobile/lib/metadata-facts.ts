export type MetadataFact = string | { text: string; icon: 'imdb' | 'star'; accessibilityLabel: string };

export function metadataFactLabel(fact: MetadataFact) {
  return typeof fact === 'string' ? fact : fact.accessibilityLabel;
}
