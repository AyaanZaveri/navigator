import type { StremioStream } from "@/types/stremio";

/** Why a stream has no playable link, or undefined when it can be played.
 * Add-ons such as Torrentio return only a torrent hash until a debrid
 * service is set up in the add-on, or TorBox is connected in Navigator and
 * has the torrent cached. Navigator cannot play a raw torrent. */
export function streamUnplayableNote(stream: StremioStream): string | undefined {
    if (stream.url || stream.externalUrl) return undefined;
    if (stream.torbox === "uncached") return "Not cached on TorBox";
    return stream.infoHash ? "Needs a debrid service" : "Can’t be played in Navigator";
}
