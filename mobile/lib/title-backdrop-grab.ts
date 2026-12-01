/** Invisible native hit areas over uncovered artwork, not the title, action
 * row or scrolling content. The middle retains ordinary scrolling. */
export function titleBackdropGrabLayout(width: number, artworkHeight: number, topInset: number) {
  const top = Math.max(0, topInset);
  const bottom = Math.max(top, artworkHeight - Math.min(160, artworkHeight * .28));
  const available = bottom - top;
  const edge = Math.min(96, Math.max(56, width * .09), width / 3);
  const cap = Math.min(112, available * .35);
  return {
    top: { top, left: 0, width, height: cap },
    left: { top: top + cap, left: 0, width: edge, height: available - cap },
    right: { top: top + cap, left: width - edge, width: edge, height: available - cap },
  };
}
