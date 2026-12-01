/** Native hit regions inspired by the wide upper-leading artwork grab area.
 * The bottom gutter is deliberately narrower than the content inset so it
 * never steals touches from episode cards, actions, or the vertical list. */
export function titleBackdropGrabLayout(
  width: number, height: number, artworkHeight: number, topInset: number,
  bottomInset: number, leadingGutter: number, rtl = false,
) {
  const top = Math.max(0, topInset);
  const end = Math.max(top, height - bottomInset);
  const artworkEnd = Math.min(end, Math.max(top, artworkHeight));
  // Cover the upper-left area shown in the reference, including the artwork
  // behind the noninteractive wordmark. The center/right remains scrollable.
  const wideEnd = Math.min(artworkEnd, Math.max(top, artworkHeight * .78));
  const wideWidth = Math.min(width * .40, Math.max(112, width * .38));
  const topHeight = Math.min(112, Math.max(0, (wideEnd - top) * .30));
  const edgeWidth = Math.min(96, Math.max(56, width * .09), width / 3);
  const gutterWidth = Math.max(0, Math.min(edgeWidth, leadingGutter - 4));
  const leading = (w: number) => rtl ? width - w : 0;
  const trailing = (w: number) => rtl ? 0 : width - w;
  return {
    top: { top, left: 0, width, height: topHeight },
    leadingArtwork: { top: top + topHeight, left: leading(wideWidth), width: wideWidth, height: Math.max(0, wideEnd - top - topHeight) },
    leadingLowerArtwork: { top: wideEnd, left: leading(edgeWidth), width: edgeWidth, height: Math.max(0, artworkEnd - wideEnd) },
    trailingArtwork: { top: top + topHeight, left: trailing(edgeWidth), width: edgeWidth, height: Math.max(0, artworkEnd - top - topHeight) },
    leadingBody: { top, left: leading(gutterWidth), width: gutterWidth, height: end - top },
  };
}
