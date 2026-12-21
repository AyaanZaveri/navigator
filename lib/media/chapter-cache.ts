import { chapterNameOutput, chapterOutput, playerChapters, validTimeline, type ChapterRange } from "./generated-chapters";
import type { Chapter } from "./chapters";

const pending = new Map<string, Promise<Chapter[]>>();

const cacheKey = (identity: string) => "navigator:chapters:v2:" + identity;

function validate(data: unknown, duration: number, ranges?: ChapterRange[]) {
    if (ranges) {
        const names = chapterNameOutput.parse(data);
        if (!names.chapters.every(({ start, end, kind }, i) => kind === "content"
            && (!i || names.chapters[i - 1].end <= start)
            && ranges.some(r => r.start === start && r.end === end))) throw Error("Unexpected chapter range");
        return names;
    }
    const result = chapterOutput.parse(data);
    if (!validTimeline(result.chapters, duration)) throw Error("Invalid chapter timeline");
    return result;
}

export function readCachedChapters(identity: string, duration: number, ranges?: ChapterRange[]) {
    try {
        const saved = localStorage.getItem(cacheKey(identity));
        if (saved) return playerChapters(validate(JSON.parse(saved), duration, ranges));
    } catch { /* Storage may be disabled. */ }
}

export function cachedChapters(identity: string, duration: number, generate: () => Promise<unknown>, ranges?: ChapterRange[]) {
    const key = cacheKey(identity);
    const existing = pending.get(key);
    if (existing) return existing;
    const readOrGenerate = async () => {
        const saved = readCachedChapters(identity, duration, ranges);
        if (saved) return saved;
        const result = validate(await generate(), duration, ranges);
        try { localStorage.setItem(key, JSON.stringify(result)); } catch { /* Quota exceeded. */ }
        return playerChapters(result);
    };
    // Recheck storage inside the lock when another tab finishes first.
    async function exclusive() {
        if (navigator.locks) return await navigator.locks.request(key, readOrGenerate);
        return readOrGenerate();
    }
    const request = exclusive();
    pending.set(key, request);
    return request.finally(() => pending.delete(key));
}
