/** The featured hero hands its on-screen backdrop to the title page it opens.
 * The page draws that already-decoded image from its first frame, so the
 * native zoom morphs one continuous picture instead of fading the artwork to
 * the page background and back while the full-size backdrop loads. */
const OFFER_LIFETIME = 5000;
/** Keep the handoff under the full backdrop until its 300ms reveal ends. */
export const TITLE_ARTWORK_HANDOFF_RETAIN = 700;

let offer: { key: string; uri: string; at: number } | undefined;

/** Only the latest tap can hand off artwork. */
export function offerTitleArtworkHandoff(key: string, uri: string | undefined, now = Date.now()) {
  offer = uri ? { key, uri, at: now } : undefined;
}

/** Read without consuming, so a double-invoked state initializer agrees. */
export function titleArtworkHandoff(key: string, now = Date.now()) {
  return offer && offer.key === key && now - offer.at <= OFFER_LIFETIME ? offer.uri : undefined;
}
