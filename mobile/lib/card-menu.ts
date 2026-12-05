/** Press-and-hold actions for title cards. iOS shows them in the native
 * context menu; Android shows them in the shared blurred card menu. */
export type CardMenuActionId = 'resume' | 'details' | 'share' | 'remove';
export type CardMenuAction = { id: CardMenuActionId; label: string; subtitle?: string; destructive?: boolean };

/** SF Symbols for the native iOS menu. Android maps the same ids to Lucide icons. */
export const CARD_MENU_SYMBOLS = {
  resume: 'play.fill', details: 'info.circle', share: 'square.and.arrow.up', remove: 'minus.circle',
} as const satisfies Record<CardMenuActionId, string>;

type Title = { id: string; type: 'movie' | 'series' };

/** Share a public IMDb page only for a real IMDb id. Add-on ids have no public page. */
export function titleShareUrl(id: string) {
  return /^tt\d{1,10}$/.test(id) ? `https://www.imdb.com/title/${id}/` : undefined;
}

const detailsLabel = (title: Title) => title.type === 'movie' ? 'Go to Movie' : 'Go to Series';

export function posterCardMenu(title: Title): CardMenuAction[] {
  return [
    { id: 'details', label: detailsLabel(title) },
    ...(titleShareUrl(title.id) ? [{ id: 'share' as const, label: 'Share' }] : []),
  ];
}

export function resumeCardMenu(title: Title & { caption?: string; duration: number; position: number }): CardMenuAction[] {
  const remaining = title.duration > 0 ? `${Math.max(0, Math.ceil((title.duration - title.position) / 60))} min left` : undefined;
  const subtitle = [title.caption, remaining].filter(Boolean).join(' · ') || undefined;
  return [
    { id: 'resume', label: 'Resume', subtitle },
    { id: 'details', label: detailsLabel(title) },
    ...(titleShareUrl(title.id) ? [{ id: 'share' as const, label: 'Share' }] : []),
    { id: 'remove', label: 'Remove from Continue Watching', destructive: true },
  ];
}

/** UIKit lifts the card with a rounded mask at the card's bounds, which cuts
 * off content at the corners (a caption, or edge-to-edge artwork). Add a clear
 * inset on iOS and cancel it with a negative margin, so the rail layout and
 * gaps do not change. The smallest card gap is 12 points, so touch areas do
 * not overlap. */
export const CARD_MENU_PREVIEW_INSET = 6;
export function cardMenuTriggerStyle(width: number, platform: string) {
  if (platform !== 'ios') return { width };
  return { width: width + CARD_MENU_PREVIEW_INSET * 2, padding: CARD_MENU_PREVIEW_INSET, margin: -CARD_MENU_PREVIEW_INSET };
}

/** iOS rich preview: a rounded panel with the artwork at card size and a
 * one-line title and detail below it. UIKit sizes the preview from these
 * values, so text heights follow the system text size exactly. */
export const CARD_PREVIEW_PADDING = 14;
export const CARD_PREVIEW_TITLE = { fontSize: 15, lineHeight: 20 } as const;
export const CARD_PREVIEW_DETAIL = { fontSize: 13, lineHeight: 18 } as const;
export function cardPreviewSize(artworkWidth: number, artworkHeight: number, fontScale: number) {
  const text = Math.ceil(CARD_PREVIEW_TITLE.lineHeight * fontScale) + 2 + Math.ceil(CARD_PREVIEW_DETAIL.lineHeight * fontScale);
  return {
    width: Math.round(artworkWidth) + CARD_PREVIEW_PADDING * 2,
    height: CARD_PREVIEW_PADDING * 2 + Math.round(artworkHeight) + 10 + text,
  };
}

export type CardMenuRect = { x: number; y: number; width: number; height: number };
type Insets = { top: number; bottom: number; left: number; right: number };

export const CARD_MENU_PADDING = 6;

/** Android menu size. Rows keep a 48-point minimum and grow with system text size. */
export function cardMenuMetrics(actions: readonly CardMenuAction[], fontScale: number) {
  const scale = Math.max(1, fontScale);
  const rowHeight = (action: CardMenuAction) => Math.max(48, Math.ceil((action.subtitle ? 38 : 20) * scale) + 16);
  return {
    width: Math.round(Math.min(320, 248 * Math.min(scale, 1.3))),
    height: CARD_MENU_PADDING * 2 + actions.reduce((sum, action) => sum + rowHeight(action), 0),
    rowHeight,
  };
}

/** Keep the lifted card inside the visible area, then place the menu below it,
 * above it, or (when neither fits) move the card up so the menu fits below. */
export function cardMenuLayout({ frame, insets, anchor, menuWidth, menuHeight, rtl = false, gap = 12, margin = 12 }: {
  frame: { width: number; height: number }; insets: Insets; anchor: CardMenuRect;
  menuWidth: number; menuHeight: number; rtl?: boolean; gap?: number; margin?: number;
}) {
  const minTop = insets.top + margin;
  const maxBottom = frame.height - insets.bottom - margin;
  const minLeft = insets.left + margin;
  const maxRight = frame.width - insets.right - margin;
  const width = Math.max(0, Math.min(menuWidth, maxRight - minLeft));
  let previewY = Math.max(minTop, Math.min(anchor.y, maxBottom - anchor.height));
  let opensBelow = true;
  if (maxBottom - (previewY + anchor.height + gap) < menuHeight) {
    if (previewY - gap - minTop >= menuHeight) opensBelow = false;
    else previewY = Math.max(minTop, Math.min(previewY, maxBottom - menuHeight - gap - anchor.height));
  }
  const menuTop = opensBelow ? previewY + anchor.height + gap : previewY - gap - menuHeight;
  const preferredLeft = rtl ? anchor.x + anchor.width - width : anchor.x;
  const menuLeft = Math.min(Math.max(preferredLeft, minLeft), Math.max(minLeft, maxRight - width));
  return { previewY, menuTop, menuLeft, menuWidth: width, maxHeight: Math.max(0, maxBottom - menuTop), opensBelow };
}

/** Safe-area insets that actually overlap the host. A tab screen already ends
 * above the tab bar, so the window's bottom inset may not apply to it. */
export function hostInsets(insets: Insets, window: { width: number; height: number }, host: CardMenuRect): Insets {
  return {
    top: Math.max(0, insets.top - host.y),
    bottom: Math.max(0, insets.bottom - (window.height - host.y - host.height)),
    left: Math.max(0, insets.left - host.x),
    right: Math.max(0, insets.right - (window.width - host.x - host.width)),
  };
}
