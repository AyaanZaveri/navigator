import { createContext, useCallback, useContext, useEffect, useId, useMemo, useRef, useSyncExternalStore, type ReactNode } from 'react';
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
 * push and interactive pop. Elevate its real native ancestors, not its art. */
export function useMediaZoomLayer(enabled: boolean) {
  const sections = useContext(SectionContext);
  const cell = useContext(CellContext);
  const card = useId();
  const raised = useSyncExternalStore(subscribe, () => enabled && active?.card === card, inactive);
  const committed = useRef(false);
  const raise = useCallback(() => { if (enabled) select({ sections, cell, card }); }, [enabled, sections, cell, card]);
  const prepare = useCallback(() => { committed.current = false; raise(); }, [raise]);
  const activate = useCallback(() => { committed.current = true; raise(); }, [raise]);
  const releasePress = useCallback(() => {
    if (!enabled) return;
    // PressOut precedes Press on a successful tap. Only lower a cancelled
    // press after Press has had a chance to commit the native link.
    requestAnimationFrame(() => { if (!committed.current && active?.card === card) select(); });
  }, [enabled, card]);
  useEffect(() => () => { if (active?.card === card) select(); }, [card]);
  return { prepare, activate, releasePress, raised };
}

/** The artwork link raised a source before navigating to the title. */
export function hasActiveMediaZoomSource() { return active !== undefined; }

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
