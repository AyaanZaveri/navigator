/**
 * Guests can open Home and Search. Movie, series and person pages need an
 * account. Each of those pages makes many provider requests on the server and
 * links to more of them without end, so open access let crawlers and scrapers
 * use hours of server time a day. A guest who opens one sees the sign-in sheet.
 *
 * NAVIGATOR_GUEST_TITLES=1 opens these pages to guests again. The desktop app
 * serves only its own user, so it always allows them.
 */
export function guestTitlesAllowed() {
    return process.env.NAVIGATOR_DESKTOP === "1" || process.env.NAVIGATOR_GUEST_TITLES === "1";
}

const TITLE_PATH = /^\/(?:movie|series|person|season|episode)(?:\/|$)/;

/** A movie, series, season, episode or person page. */
export function isTitlePath(pathname: string) {
    return TITLE_PATH.test(pathname);
}
