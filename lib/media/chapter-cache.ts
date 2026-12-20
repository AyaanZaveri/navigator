import { chapterOutput, playerChapters, validTimeline } from "./generated-chapters";
import type { Chapter } from "./chapters";

const pending = new Map<string, Promise<Chapter[]>>();

export function cachedChapters(identity: string, duration: number, generate: () => Promise<unknown>) {
    const key = "navigator:chapters:v1:" + identity;
    const existing = pending.get(key);
    if (existing) return existing;
    const readOrGenerate = async () => {
        try {
            const saved = chapterOutput.safeParse(JSON.parse(localStorage.getItem(key) || "null"));
            if (saved.success && validTimeline(saved.data.chapters, duration)) return playerChapters(saved.data);
        } catch { /* Storage may be disabled. */ }
        const result = chapterOutput.parse(await generate());
        if (!validTimeline(result.chapters, duration)) throw Error("Invalid chapter timeline");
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
