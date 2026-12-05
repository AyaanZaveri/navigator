export type ZoomLayer = { sections: readonly string[]; cell?: string; card: string };

/** A title can open another title. Each native arrival claims only its own
 * committed zoom source, and a pop restores the previous route's source. */
export function createZoomOwnership(onChange: (active?: ZoomLayer) => void) {
  const layers: { layer: ZoomLayer; claimed: boolean }[] = [];
  const active = () => layers.at(-1)?.layer;
  const remove = (entry: typeof layers[number]) => {
    const index = layers.indexOf(entry);
    if (index < 0) return;
    const previous = active();
    layers.splice(index, 1);
    if (active() !== previous) onChange(active());
  };
  return {
    activate(layer: ZoomLayer) {
      if (active()?.card === layer.card) return;
      layers.push({ layer, claimed: false });
      onChange(layer);
    },
    capture() {
      const entry = layers.at(-1);
      // A plain push (for example, a menu action) has no new zoom source.
      if (!entry || entry.claimed) return () => {};
      entry.claimed = true;
      return () => remove(entry);
    },
    releaseCard(card: string) {
      for (const entry of [...layers]) if (entry.layer.card === card) remove(entry);
    },
  };
}
