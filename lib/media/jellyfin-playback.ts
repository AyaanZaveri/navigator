/** Navigator plays a Jellyfin stream as `{server}/Videos/{itemId}/stream?static=true&mediaSourceId={id}&ApiKey={token}`.
 * These helpers find the item and version in that address, so playback can be reported to the server. */

const ITEM_ID = /^[0-9a-f]{32}$|^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const SOURCE_ID = /^[\w-]{1,128}$/;
const STREAM_PATH = /\/Videos\/([^/]+)\/stream$/i;
const TOKEN_PARAMS = ["ApiKey", "api_key", "apiKey"];

function parse(value: string): URL | null {
    try { return new URL(value); } catch { return null; }
}

/** The stream address without its access token, or undefined when it is not a Jellyfin direct-play address.
 * The token never leaves the browser in a progress report. The server already has it. */
export function jellyfinReportSource(streamUrl: string | null | undefined): string | undefined {
    const url = streamUrl && streamUrl.length <= 8192 ? parse(streamUrl) : null;
    if (!url || !/^https?:$/.test(url.protocol) || !STREAM_PATH.test(url.pathname) || !url.searchParams.get("mediaSourceId")) return undefined;
    for (const name of TOKEN_PARAMS) url.searchParams.delete(name);
    url.hash = "";
    return url.href;
}

/** The item and version a report is for, only when the address is on the connected server. */
export function parseJellyfinStream(source: unknown, server: string): { itemId: string; mediaSourceId: string } | null {
    if (typeof source !== "string" || source.length > 8192) return null;
    const url = parse(source), base = parse(server);
    if (!url || !base || url.origin !== base.origin || url.username || url.password) return null;
    const prefix = base.pathname.replace(/\/+$/, "");
    if (!url.pathname.startsWith(`${prefix}/`)) return null;
    const match = STREAM_PATH.exec(url.pathname.slice(prefix.length));
    if (!match || match.index !== 0) return null;
    let itemId: string;
    try { itemId = decodeURIComponent(match[1]); } catch { return null; }
    const mediaSourceId = url.searchParams.get("mediaSourceId") ?? "";
    return ITEM_ID.test(itemId) && SOURCE_ID.test(mediaSourceId) ? { itemId, mediaSourceId } : null;
}
