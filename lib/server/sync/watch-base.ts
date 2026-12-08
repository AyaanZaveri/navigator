import "server-only";

/** What one service had watched for one title when Navigator last read it.
 * - `ids`: watched episode IDs, or `["movie"]` for a watched movie.
 * - `raw`: Stremio's encoded history, so an unchanged one is not decoded again.
 * - `drop`: IDs another service unmarked, which this service still has to drop. */
export type WatchEntry = { ids: string[]; raw?: string; drop?: string[]; dropSince?: number };

const MAX_ENTRIES = 10_000;
const SAVE_DELAY_MS = 2_000;
const FILE_NAME = "watch-sync.json";

const entries = new Map<string, WatchEntry>();
let loaded: Promise<void> | undefined;
let saveTimer: ReturnType<typeof setTimeout> | undefined;

/** The desktop app and the development server keep entries in a file. Hosted servers keep them in memory. */
function persistent() {
    return typeof process !== "undefined" && (process.env.NODE_ENV === "development"
        || (process.env.NAVIGATOR_DESKTOP === "1" && process.env.HOSTNAME === "127.0.0.1"));
}

async function filePath() {
    const [{ join }, { isLocalDesktopServer, localSettingsDirectory }] = await Promise.all([import("node:path"), import("@/lib/server/session")]);
    return join(await localSettingsDirectory(isLocalDesktopServer()), FILE_NAME);
}

function valid(value: unknown): value is WatchEntry {
    const entry = value as WatchEntry;
    return !!entry && Array.isArray(entry.ids) && entry.ids.every(id => typeof id === "string")
        && (entry.raw === undefined || typeof entry.raw === "string")
        && (entry.drop === undefined || (Array.isArray(entry.drop) && entry.drop.every(id => typeof id === "string")));
}

function load() {
    return loaded ??= (async () => {
        if (!persistent()) return;
        try {
            const fs = await import("node:fs/promises");
            const saved = JSON.parse(await fs.readFile(await filePath(), "utf8")) as Record<string, unknown>;
            for (const [key, value] of Object.entries(saved)) if (valid(value) && !entries.has(key)) entries.set(key, value);
        } catch {
            // A missing or damaged file starts empty. Removals then sync again after the next read.
        }
    })();
}

function save() {
    if (!persistent()) return;
    clearTimeout(saveTimer);
    saveTimer = setTimeout(() => void (async () => {
        try {
            const fs = await import("node:fs/promises");
            const { dirname } = await import("node:path");
            const path = await filePath();
            await fs.mkdir(dirname(path), { recursive: true, mode: 0o700 });
            const temporary = `${path}.${process.pid}.tmp`;
            await fs.writeFile(temporary, JSON.stringify(Object.fromEntries(entries)), { mode: 0o600 });
            await fs.rename(temporary, path);
        } catch (error) {
            console.error("Couldn’t save watch sync state:", error instanceof Error ? error.message : error);
        }
    })(), SAVE_DELAY_MS);
    (saveTimer as { unref?: () => void }).unref?.();
}

/** One entry per service and title. Service keys never hold a secret. */
export function entryKey(backendKey: string, type: string, id: string) {
    return `${backendKey}|${type}:${id}`;
}

export async function readEntry(key: string): Promise<WatchEntry | undefined> {
    await load();
    return entries.get(key);
}

export async function writeEntry(key: string, entry: WatchEntry) {
    await load();
    const previous = entries.get(key);
    if (previous && JSON.stringify(previous) === JSON.stringify(entry)) return;
    entries.delete(key);
    entries.set(key, entry);
    while (entries.size > MAX_ENTRIES) entries.delete(entries.keys().next().value!);
    save();
}
