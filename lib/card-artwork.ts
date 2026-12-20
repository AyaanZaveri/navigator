import { fetchCardArtwork } from "@/app/actions/media";
import { prepareWordmark } from "@/components/hero-wordmark";

/** A poster card's textless poster and title logo, as the native apps draw them. */
export interface CardArtwork { poster: string; logo?: string }

type Title = { id: string; type: "movie" | "series" };

// Results last for the session, including misses, so a card that mounts
// again (rail recycling, back navigation) draws its final art on the first frame.
const results = new Map<string, CardArtwork | null>();
type Entry = { title: Title; resolve: ((_artwork: CardArtwork | null) => void)[] };
const waiting = new Map<string, Entry>();
// Sent but not answered yet. A card that asks now joins the same request.
const sent = new Map<string, Entry>();
const BATCH = 48;
const PARALLEL = 2;
let scheduled = false;
let running = 0;

export function cardArtworkKey(title: Title) {
    return `${title.type}:${title.id}`;
}

/** The cached result: artwork, null for a title without a textless poster, or undefined when not asked yet. */
export function cachedCardArtwork(title: Title): CardArtwork | null | undefined {
    return results.get(cardArtworkKey(title));
}

/** Forgets every result, after a metadata setting changes. */
export function clearCardArtwork() {
    results.clear();
}

// Textless posters decoded this session. A card that mounts again with one
// of these draws it, its blur and its logo on the first frame.
const prepared = new Set<string>();
const preparing = new Map<string, Promise<boolean>>();

/** True when the poster has decoded and the logo is measured. */
export function isCardArtworkPrepared(artwork: CardArtwork) {
    return prepared.has(artwork.poster);
}

/**
 * Decodes the textless poster and measures its logo (or `fallbackLogo`),
 * so the card can show poster, logo and genre together. Resolves false
 * when the poster cannot load; a missing logo does not fail it.
 */
export function prepareCardArtwork(artwork: CardArtwork, fallbackLogo?: string): Promise<boolean> {
    if (prepared.has(artwork.poster)) return Promise.resolve(true);
    if (typeof Image === "undefined") return Promise.resolve(false);
    const running = preparing.get(artwork.poster);
    if (running) return running;
    const logo = artwork.logo ?? fallbackLogo;
    const poster = new Promise<boolean>(resolve => {
        const image = new Image();
        image.src = artwork.poster;
        if (typeof image.decode === "function") void image.decode().then(() => resolve(true), () => resolve(false));
        else { image.onload = () => resolve(true); image.onerror = () => resolve(false); }
    });
    const task = Promise.all([poster, logo ? prepareWordmark(logo) : undefined]).then(([ok]) => {
        preparing.delete(artwork.poster);
        if (ok) prepared.add(artwork.poster);
        return ok;
    });
    preparing.set(artwork.poster, task);
    return task;
}

function pump() {
    scheduled = false;
    while (running < PARALLEL && waiting.size) {
        const batch = [...waiting].slice(0, BATCH);
        batch.forEach(([key, entry]) => { waiting.delete(key); sent.set(key, entry); });
        running++;
        // A failed request is not cached, so a card that mounts later asks again.
        void Promise.resolve().then(() => fetchCardArtwork(batch.map(([, entry]) => entry.title))).catch(() => null).then(found => {
            for (const [key, entry] of batch) {
                const artwork = found?.[key] ?? null;
                if (found) results.set(key, artwork);
                sent.delete(key);
                entry.resolve.forEach(resolve => resolve(artwork));
            }
        }).finally(() => {
            running--;
            if (waiting.size) pump();
        });
    }
}

/** Asks for one title's card artwork. Requests made in the same moment share one server call. */
export function loadCardArtwork(title: Title): Promise<CardArtwork | null> {
    const key = cardArtworkKey(title);
    if (results.has(key)) return Promise.resolve(results.get(key)!);
    return new Promise(resolve => {
        const entry = waiting.get(key) ?? sent.get(key);
        if (entry) entry.resolve.push(resolve);
        else waiting.set(key, { title, resolve: [resolve] });
        if (!scheduled && waiting.size) {
            scheduled = true;
            // A short pause lets every card in a row or page ask together.
            setTimeout(pump, 30);
        }
    });
}
