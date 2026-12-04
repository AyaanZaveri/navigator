// Chooses the file to play from a torrent's file list. The order of checks
// follows Nuvio's debrid file selection (NuvioTV, GPL-3.0), except that a
// movie whose file name does not match still plays its largest video:
// https://github.com/NuvioMedia/NuvioTV/blob/dev/app/src/main/java/com/nuvio/tv/core/debrid/DebridFileSelection.kt

export type SelectableFile = { id?: number; name?: string; short_name?: string; absolute_path?: string; mimetype?: string; size?: number };
export type FileHints = { filename?: string; fileIdx?: number; season?: number; episode?: number };

const VIDEO = /\.(mp4|mkv|webm|avi|mov|m4v|ts|m2ts|wmv|flv)$/i;

function path(file: SelectableFile) {
    return [file.name, file.absolute_path, file.short_name].find(value => value?.trim())?.trim() ?? "";
}

function normalized(value: string) {
    return value.trim().replace(/\\/g, "/").replace(/^\/+/, "");
}

function basename(value: string) {
    return value.slice(value.lastIndexOf("/") + 1);
}

function playable(file: SelectableFile) {
    return /^video\//i.test(file.mimetype ?? "") || VIDEO.test(basename(path(file)));
}

/** Full path first, then the file name alone. Each step tries exact case
 * before ignoring case, and then again with " & " read as " and ". */
function matching<T extends SelectableFile>(files: T[], name: string): T[] {
    for (const convert of [(value: string) => value, (value: string) => value.replace(/ & /g, " and ")]) {
        const target = convert(name);
        const steps: ((_file: T, _same: (_a: string, _b: string) => boolean) => boolean)[] = [
            (file, same) => {
                const filePath = convert(normalized(path(file)));
                return same(filePath, target) || (target.includes("/") && same(filePath.slice(-(target.length + 1)), `/${target}`));
            },
            (file, same) => same(basename(convert(normalized(path(file)))), basename(target)),
        ];
        for (const step of steps) {
            for (const same of [(a: string, b: string) => a === b, (a: string, b: string) => a.toLowerCase() === b.toLowerCase()]) {
                const matches = files.filter(file => step(file, same));
                if (matches.length) return matches;
            }
        }
    }
    return [];
}

/** Returns the file to play, or null when the hints match no single file. */
export function selectTorrentFile<T extends SelectableFile>(files: T[], hints: FileHints): T | null {
    const videos = files.filter(playable);
    if (!videos.length) return null;
    const name = hints.filename ? normalized(hints.filename) : "";
    if (name) {
        const matches = matching(videos, name);
        if (matches.length) return matches.length === 1 ? matches[0] : null;
    }
    const episode = hints.season !== undefined && hints.episode !== undefined;
    if (episode) {
        const pattern = new RegExp(`(?<![a-z0-9])(?:s0*${hints.season}e0*${hints.episode}|0*${hints.season}x0*${hints.episode})(?![0-9])`, "i");
        const matches = videos.filter(file => pattern.test(basename(normalized(path(file)))));
        if (matches.length) return matches.length === 1 ? matches[0] : null;
    }
    // An episode must match its own file. A movie falls back to the add-on's
    // file index, then to the largest video, as Stremio does.
    if (episode) return null;
    if (hints.fileIdx !== undefined) {
        const file = files[hints.fileIdx];
        return file && playable(file) ? file : null;
    }
    return videos.reduce((largest, file) => (file.size ?? 0) > (largest.size ?? 0) ? file : largest);
}
