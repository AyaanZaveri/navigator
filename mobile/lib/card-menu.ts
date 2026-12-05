/** Press-and-hold actions for title cards. iOS shows them in the native
 * context menu; Android lifts the card over the blurred page. The first
 * action is what a tap on the card does. */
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
/** A thin rule before the destructive action, as in an iOS menu group. */
export const CARD_MENU_SEPARATOR = 17;
/** The frosted plate a held card lifts onto, and the radius both plates use. */
export const CARD_LIFT_PADDING = 8;
export const CARD_LIFT_RADIUS = 20;

export const separatedBefore = (actions: readonly CardMenuAction[], index: number) => index > 0 && !!actions[index].destructive;

/** Android menu size. Rows keep a 48-point minimum and grow with system text size. */
export function cardMenuMetrics(actions: readonly CardMenuAction[], fontScale: number) {
  const scale = Math.max(1, fontScale);
  const rowHeight = (action: CardMenuAction) => Math.max(48, Math.ceil((action.subtitle ? 38 : 20) * scale) + 16);
  const separators = actions.filter((_, index) => separatedBefore(actions, index)).length;
  return {
    width: Math.round(Math.min(320, 256 * Math.min(scale, 1.25))),
    height: CARD_MENU_PADDING * 2 + separators * CARD_MENU_SEPARATOR + actions.reduce((sum, action) => sum + rowHeight(action), 0),
    rowHeight,
  };
}

const clamp = (value: number, min: number, max: number) => Math.min(Math.max(value, min), Math.max(min, max));

/** Where a held card and its menu rest. The card lifts onto a plate centered
 * on where it was held, scaled down only when the plate is wider than the
 * screen. The menu goes below by preference and above when the card is low;
 * only when neither fits does the card move up to make room. The menu hangs
 * off the card's nearer screen edge. `from` is how far the plate travels back
 * to sit exactly over the held card. */
export function cardMenuLayout({ frame, insets, anchor, menuWidth, menuHeight, plate = CARD_LIFT_PADDING, gap = 10, margin = 12, edge = 8 }: {
  frame: { width: number; height: number }; insets: Insets; anchor: CardMenuRect;
  menuWidth: number; menuHeight: number; plate?: number; gap?: number; margin?: number; edge?: number;
}) {
  const top = insets.top + edge;
  const bottom = frame.height - insets.bottom - edge;
  const minLeft = insets.left + margin;
  const maxRight = frame.width - insets.right - margin;
  const plateWidth = anchor.width + plate * 2;
  const plateHeight = anchor.height + plate * 2;
  const scale = Math.min(1, Math.max(0, maxRight - minLeft) / plateWidth);
  const visualWidth = plateWidth * scale;
  const visualHeight = plateHeight * scale;
  const width = Math.max(0, Math.min(menuWidth, maxRight - minLeft));
  const maxHeight = Math.max(0, bottom - top - visualHeight - gap);
  const height = Math.min(menuHeight, maxHeight);
  const centerX = anchor.x + anchor.width / 2;
  const centerY = anchor.y + anchor.height / 2;
  const left = clamp(centerX - visualWidth / 2, minLeft, maxRight - visualWidth);
  let visualTop = clamp(centerY - visualHeight / 2, top, bottom - visualHeight);
  let opensBelow = true;
  if (visualTop + visualHeight + gap + height > bottom) {
    if (visualTop - gap - height >= top) opensBelow = false;
    else visualTop = Math.max(top, bottom - height - gap - visualHeight);
  }
  const alignEnd = left + visualWidth / 2 > frame.width / 2;
  const menuLeft = clamp(alignEnd ? left + visualWidth - width : left, minLeft, maxRight - width);
  const menuTop = opensBelow ? visualTop + visualHeight + gap : visualTop - gap - height;
  const restX = left + visualWidth / 2;
  const restY = visualTop + visualHeight / 2;
  return {
    plate: { x: restX - plateWidth / 2, y: restY - plateHeight / 2, width: plateWidth, height: plateHeight },
    scale, from: { x: centerX - restX, y: centerY - restY },
    menuLeft, menuTop, menuWidth: width, maxHeight, opensBelow, alignEnd,
  };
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
