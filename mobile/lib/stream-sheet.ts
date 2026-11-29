import { seasonSheetLayout } from './season-sheet';

type Insets = { left: number; right: number; top: number; bottom: number };

/** Detached margins with room for a scrolling result list. */
export function streamSheetLayout(width: number, height: number, insets: Insets) {
  const layout = seasonSheetLayout(width, height, insets, 1);
  const availableHeight = Math.max(1, height - layout.topInset - layout.bottomInset);
  return { ...layout, snapHeight: Math.min(availableHeight, Math.round(availableHeight * 0.94)) };
}

export function streamSideSheetLayout(width: number, insets: Insets) {
  const gutter = 12;
  const safeWidth = width - insets.left - insets.right;
  return {
    // Keep the backdrop easy to tap if a window narrows while the sheet is open.
    width: Math.min(480, Math.max(1, safeWidth - gutter - 48)),
    right: insets.right + gutter,
    top: insets.top + gutter,
    bottom: Math.max(insets.bottom, gutter),
  };
}

export function signInPresentation(width: number, insets: Pick<Insets, 'left' | 'right'>) {
  return width - insets.left - insets.right >= 720 ? 'dialog' : 'sheet';
}

/** The compact account form measures its own height. */
export function signInSheetLayout(width: number, height: number, insets: Insets) {
  const layout = seasonSheetLayout(width, height, insets, 1);
  const margin = Math.max(12, (width - insets.left - insets.right - 440) / 2);
  return {
    ...layout,
    marginLeft: insets.left + margin,
    marginRight: insets.right + margin,
    snapHeight: Math.max(1, height - layout.topInset - layout.bottomInset),
  };
}
