import { MediaZoomCell } from '@/components/media/media-zoom-layer';
import { useCardMenuOpen } from '@/components/media/card-menu';
import { useRailArtworkReadAhead } from '@/lib/rail-artwork-read-ahead';
import { railRenderPolicy, type RailKind } from '@/lib/list-render-policy';
import { useCallback, useEffect, useId, useMemo, useSyncExternalStore, type ReactElement } from 'react';
import { FlatList, Platform, StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';

// Only one Home catalog gets the larger render window at a time. A global
// subscription avoids updating unrelated rows on every horizontal gesture.
let activeCatalog: string | undefined;
const catalogListeners = new Set<() => void>();
function setActiveCatalog(id?: string) {
  if (activeCatalog === id) return;
  activeCatalog = id;
  catalogListeners.forEach(notify => notify());
}
function subscribeCatalog(notify: () => void) {
  catalogListeners.add(notify);
  return () => { catalogListeners.delete(notify); };
}

type RailProps<T> = {
  kind: RailKind;
  data: readonly T[];
  viewport: number;
  itemWidth: number;
  gap: number;
  leadingInset?: number;
  artworkForItem?: (item: T) => string | undefined;
  keyExtractor: (item: T, index: number) => string;
  renderItem: (info: { item: T; index: number }) => ReactElement | null;
  contentContainerStyle?: StyleProp<ViewStyle>;
  style?: StyleProp<ViewStyle>;
};

/** Shared horizontal rail: choose the renderer and budget in one place.
 * Keep stable item identity, fixed geometry and platform clipping in one component. */
export function HorizontalRail<T>({ kind, data, viewport, itemWidth, gap, leadingInset = 0, artworkForItem, keyExtractor, renderItem, contentContainerStyle, style }: RailProps<T>) {
  const stride = itemWidth + gap;
  const readAhead = useRailArtworkReadAhead(data, artworkForItem);
  const id = useId();
  const active = useSyncExternalStore(subscribeCatalog, () => kind === 'catalog' && activeCatalog === id, () => false);
  const beginDrag = useCallback(() => { if (kind === 'catalog') setActiveCatalog(id); }, [id, kind]);
  useEffect(() => () => { if (activeCatalog === id) setActiveCatalog(); }, [id]);
  const menuOpen = useCardMenuOpen();
  const Separator = useMemo(() => function RailSeparator() { return <View style={{ width: gap }} />; }, [gap]);
  return <FlatList horizontal showsHorizontalScrollIndicator={false} data={data} keyExtractor={keyExtractor} renderItem={renderItem}
    CellRendererComponent={Platform.OS === 'ios' && (kind === 'resume' || kind === 'catalog') ? MediaZoomCell : undefined}
    onScrollBeginDrag={beginDrag} scrollEnabled={!menuOpen} {...readAhead} ItemSeparatorComponent={Separator} contentContainerStyle={contentContainerStyle}
    // These two Home rails span the window. Let the enclosing vertical scroll
    // view own the real viewport edge rather than clipping the zoom source at
    // the much shorter horizontal rail bounds.
    style={[style, Platform.OS === 'ios' && (kind === 'resume' || kind === 'catalog') && styles.zoomRail]}
    getItemLayout={(_, index) => ({ length: itemWidth, offset: leadingInset + stride * index, index })}
    {...railRenderPolicy(kind, data.length, viewport, stride, Platform.OS, active)} />;
}

const styles = StyleSheet.create({ zoomRail: { overflow: 'visible' } });
