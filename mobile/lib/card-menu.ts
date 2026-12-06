import { formatTimeLeft } from './time-left';

/** Press-and-hold actions for title cards. iOS shows them in the native
 * context menu; Android lifts the card over the blurred page. The first
 * action is what a tap on the card does. */
export type CardMenuActionId = 'resume' | 'play' | 'details' | 'remove';
export type CardMenuAction = { id: CardMenuActionId; label: string; subtitle?: string; destructive?: boolean };

/** SF Symbols for the native iOS menu. Android maps the same ids to Lucide icons. */
export const CARD_MENU_SYMBOLS = {
  resume: 'play.fill', play: 'play.fill', details: 'info.circle', remove: 'minus.circle',
} as const satisfies Record<CardMenuActionId, string>;

type Title = { id: string; type: 'movie' | 'series' };

const detailsLabel = (title: Title) => title.type === 'movie' ? 'Go to Movie' : 'Go to Series';

/** Play opens the title and its stream list, as the title's own Play button does. */
export function posterCardMenu(title: Title): CardMenuAction[] {
  return [
    { id: 'details', label: detailsLabel(title) },
    { id: 'play', label: 'Play' },
  ];
}

export function resumeCardMenu(title: Title & { caption?: string; duration: number; position: number }): CardMenuAction[] {
  const remaining = title.duration > 0 ? formatTimeLeft(title.duration - title.position).label : undefined;
  const subtitle = [title.caption, remaining].filter(Boolean).join(' · ') || undefined;
  return [
    { id: 'resume', label: 'Resume', subtitle },
    { id: 'details', label: detailsLabel(title) },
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

/** Raise a committed card above its siblings, except inside the iOS context
 * menu link. Expo Router keeps the trigger as that link's only real subview,
 * while Fabric also counts the preview and menu actions as its children. A
 * zIndex change reorders the trigger past them, and the later removal asks
 * for a subview index that does not exist, which aborts the app. The list
 * cell and section wrappers already raise iOS menu cards. */
export function cardTriggerZIndex(raised: boolean, platform: string, actionCount: number) {
  return raised && !(platform === 'ios' && actionCount > 0) ? 1 : undefined;
}

/** Keep the complete measured card inside the rounded native preview.
 * The preferred size includes a clear margin around all four edges. */
export const CARD_PREVIEW_PADDING = 14;
type CardSize = { width: number; height: number };

export function cardPreviewSize(card: CardSize): CardSize {
  return {
    width: Math.ceil(card.width + CARD_PREVIEW_PADDING * 2),
    height: Math.ceil(card.height + CARD_PREVIEW_PADDING * 2),
  };
}

/** UIKit can constrain either dimension independently. Scale the complete
 * original card uniformly, including its inset, rather than reflowing its
 * artwork, captions or progress row into a shorter panel. */
export function cardPreviewFit(card: CardSize, bounds: CardSize) {
  const inset = CARD_PREVIEW_PADDING * 2;
  const scale = Math.max(0, Math.min(1, (bounds.width - inset) / card.width, (bounds.height - inset) / card.height));
  return {
    scale,
    left: (bounds.width - card.width) / 2,
    top: (bounds.height - card.height) / 2,
  };
}

export type CardMenuRect = { x: number; y: number; width: number; height: number };
type Insets = { top: number; bottom: number; left: number; right: number };

export const CARD_MENU_PADDING = 6;
export const CARD_MENU_GAP = 16;
/** A thin rule before the destructive action, as in an iOS menu group. */
export const CARD_MENU_SEPARATOR = 17;
/** The frosted plate a held card lifts onto, and the radius both plates use. */
export const CARD_LIFT_PADDING = 12;
export const CARD_LIFT_POSTER_BOTTOM_PADDING = 16;
/** Concentric with the 10-point artwork corners at the plate padding. */
export const CARD_LIFT_RADIUS = 22;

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
export function cardMenuLayout({ frame, insets, anchor, menuWidth, menuHeight, plate = CARD_LIFT_PADDING, bottomPadding = plate, gap = CARD_MENU_GAP, margin = 12, edge = 8 }: {
  frame: { width: number; height: number }; insets: Insets; anchor: CardMenuRect;
  menuWidth: number; menuHeight: number; plate?: number; bottomPadding?: number; gap?: number; margin?: number; edge?: number;
}) {
  const top = insets.top + edge;
  const bottom = frame.height - insets.bottom - edge;
  const minLeft = insets.left + margin;
  const maxRight = frame.width - insets.right - margin;
  const plateWidth = anchor.width + plate * 2;
  const plateHeight = anchor.height + plate + bottomPadding;
  // The artwork center is above the plate center when the bottom inset is larger.
  const previewOffsetY = (plate - bottomPadding) / 2;
  // On a short landscape viewport, retain space for at least one menu row
  // rather than making the measured menu zero-height and never opening it.
  const availableHeight = Math.max(0, bottom - top - gap);
  const rowSpace = Math.min(48 + CARD_MENU_PADDING * 2, menuHeight, availableHeight / 2);
  const scale = Math.min(1, Math.max(0, maxRight - minLeft) / plateWidth, (availableHeight - rowSpace) / plateHeight);
  const visualWidth = plateWidth * scale;
  const visualHeight = plateHeight * scale;
  const width = Math.max(0, Math.min(menuWidth, maxRight - minLeft));
  const maxHeight = Math.max(0, bottom - top - visualHeight - gap);
  const height = Math.min(menuHeight, maxHeight);
  const centerX = anchor.x + anchor.width / 2;
  const centerY = anchor.y + anchor.height / 2 - previewOffsetY;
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
    scale, previewOffsetY, from: { x: centerX - restX, y: centerY - restY },
    menuLeft, menuTop, menuWidth: width, menuHeight: height, maxHeight, opensBelow, alignEnd,
  };
}

/** Return from the live lift pose without changing the entrance's starting scale.
 * Scaling around the plate center needs an offset to align the artwork itself. */
export function cardMenuPose(layout: Pick<ReturnType<typeof cardMenuLayout>, 'from' | 'scale' | 'previewOffsetY'>, start: number, progress: number, dismissal: number) {
  'worklet';
  const { from, scale, previewOffsetY } = layout;
  const openingScale = start + (scale - start) * progress;
  const x = from.x * (1 - progress);
  const y = (from.y + (1 - start) * previewOffsetY) * (1 - progress);
  return {
    x: x + (from.x - x) * dismissal,
    y: y + (from.y - y) * dismissal,
    scale: openingScale + (1 - openingScale) * dismissal,
  };
}

/** Pin the nearest menu edge to the transformed card rather than its
 * unscaled frame. The same clearance survives spring overshoot, wide cards
 * that scale to fit, and interrupted returns. */
export function cardMenuSurfacePose(layout: Pick<ReturnType<typeof cardMenuLayout>, 'plate' | 'scale' | 'opensBelow'>, pose: ReturnType<typeof cardMenuPose>, progress: number, dismissal: number) {
  'worklet';
  const p = Math.min(1, Math.max(0, progress * (1 - dismissal)));
  return {
    x: pose.x,
    y: pose.y + (layout.opensBelow ? 1 : -1) * (pose.scale - layout.scale) * layout.plate.height / 2,
    scale: 0.55 + 0.45 * p,
  };
}

/** Fade the material separately from the copy. Keep the artwork visible until
 * the return is complete and the real card behind it is sharp and aligned. */
export function cardMenuAlphas(progress: number, dismissal: number, handoff: number, reducedMotion: boolean) {
  'worklet';
  const open = Math.min(1, Math.max(0, progress));
  // The return springs past 1 as the copy settles into the card. Hold the
  // material at zero through that overshoot.
  const closed = Math.min(1, Math.max(0, dismissal));
  const backdrop = open * (1 - closed);
  const preview = reducedMotion ? backdrop : Math.min(1, open * 3);
  return {
    backdrop,
    chrome: preview * (reducedMotion ? 1 : 1 - closed),
    preview: preview * (1 - handoff),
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
