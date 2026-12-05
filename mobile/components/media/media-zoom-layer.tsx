import { createContext, useCallback, useContext, useEffect, useId, useMemo, useSyncExternalStore, type ReactNode } from 'react';
import { StyleSheet, View, type ViewProps } from 'react-native';
import type { CellRendererProps } from '@react-native/virtualized-lists';

type ZoomLayer = { sections: readonly string[]; cell?: string; card: string };
let active: ZoomLayer | undefined;
const listeners = new Set<() => void>();
const SectionContext = createContext<readonly string[]>([]);
const CellContext = createContext<string | undefined>(undefined);

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}
function select(layer?: ZoomLayer) {
  if (active?.card === layer?.card) return;
  active = layer;
  listeners.forEach(listener => listener());
}
const inactive = () => false;

/** Keep the exact activated source in front of its siblings during UIKit's
 * push and interactive pop. Elevate its real native ancestors, not its art.
 * Raise only on a committed press. Fabric sorts native children by zIndex,
 * so a raise on press-in (and its release when a scroll cancels the press)
 * removes and re-inserts the rail's native ancestors, which stops a fling. */
export function useMediaZoomLayer(enabled: boolean) {
  const sections = useContext(SectionContext);
  const cell = useContext(CellContext);
  const card = useId();
  const raised = useSyncExternalStore(subscribe, () => enabled && active?.card === card, inactive);
  const activate = useCallback(() => { if (enabled) select({ sections, cell, card }); }, [enabled, sections, cell, card]);
  useEffect(() => () => { if (active?.card === card) select(); }, [card]);
  return { activate, raised };
}

/** Release only the source belonging to this native route after its pop. */
export function captureMediaZoomLayerRelease() {
  const owner = active;
  return () => { if (owner && active === owner) select(); };
}

/** FlatList inserts a native cell between a tile and its siblings, so a
 * zIndex on the tile alone cannot fix overlap with the adjacent cells. */
export function MediaZoomCell<T>({ children, style, onLayout, onFocusCapture }: CellRendererProps<T>) {
  const id = useId();
  const raised = useSyncExternalStore(subscribe, () => active?.cell === id, inactive);
  return <View collapsable={false} style={[style, raised && styles.raised]} onLayout={onLayout} {...{ onFocusCapture }}>
    <CellContext.Provider value={id}>{children}</CellContext.Provider>
  </View>;
}

/** Also keep the selected Home rail above the other vertical sections. */
export function MediaZoomSection({ children, style, ...props }: ViewProps & { children: ReactNode }) {
  const id = useId();
  const ancestors = useContext(SectionContext);
  const sections = useMemo(() => [...ancestors, id], [ancestors, id]);
  const raised = useSyncExternalStore(subscribe, () => !!active?.sections.includes(id), inactive);
  return <View {...props} collapsable={false} style={[style, raised && styles.raised]}>
    <SectionContext.Provider value={sections}>{children}</SectionContext.Provider>
  </View>;
}
const styles = StyleSheet.create({ raised: { zIndex: 10 } });
