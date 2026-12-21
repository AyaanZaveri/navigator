import { z } from "zod";
import type { Chapter } from "./chapters";

const range = z.object({ start: z.number().nonnegative(), end: z.number().positive() });
export type ChapterRange = z.infer<typeof range>;
export const chapterNameBatchSize = 64;

// Match the whole label so "Chapter 2: The Party" and years survive.
export function genericChapterTitle(text: string) {
    return /^(?:(?:chapter|ch\.?|scene)[\s._:#-]*\d+|#?\d{1,3})[.)]?$/i.test(text.trim()) || !text.trim();
}

export const chapterInput = z.object({
    title: z.string().max(500), show: z.string().max(500).optional(),
    season: z.number().int().optional(), episode: z.number().int().optional(),
    year: z.number().optional(), genres: z.array(z.string().max(100)).max(20).optional(),
    description: z.string().max(1500).optional(),
    duration: z.number().positive().max(86400),
    nameRanges: z.array(range).min(1).max(chapterNameBatchSize).optional(),
    segments: z.array(range.extend({ kind: z.enum(["intro", "credits", "recap"]) })).max(10),
    cues: z.array(z.union([z.tuple([z.number().nonnegative(), z.string().max(300), z.number().nonnegative()]),
        z.tuple([z.number().nonnegative(), z.string().max(300)])])).min(1).max(4000),
}).refine(({ cues, duration, segments, nameRanges }) =>
    (nameRanges ? nameRanges.every(({ start, end }, i) => start < end && end <= duration
        && (!i || start >= nameRanges[i - 1].end)) : cues.length >= 8)
    && cues.every(([time], i) => time < duration && (!i || time >= cues[i - 1][0]))
    && segments.every(s => s.start < s.end && s.end <= duration));
export type ChapterInput = z.infer<typeof chapterInput>;
const chapter = range.extend({
    kind: z.enum(["intro", "credits", "content"]), title: z.string().trim().min(1).max(60),
});
export const chapterOutput = z.object({ chapters: z.array(chapter).min(2).max(64) });
// A rename may cover just one chapter, or leave silent chapters unchanged.
export const chapterNameOutput = z.object({ chapters: z.array(chapter).max(512) });
type Result = z.infer<typeof chapterOutput>;

export function hasChapterSpoiler(title: string) {
    return /\b(?:dead|gone|cancer|suicide|survivor|betray(?:al|s|ed)?|dies|death|killed|killer|murder(?:s|ed)?|diagnosis|confession|reveal(?:s|ed)?|gone wrong|rescued?|escape[sd]?|sacrifice|funeral|victory|defeat)\b/i.test(title);
}

export function validTimeline(chapters: Result["chapters"], duration: number) {
    return chapters.every(({ start, end }, i) => start < end && end <= duration
        && start === (i ? chapters[i - 1].end : 0)) && chapters.at(-1)?.end === duration;
}

// Keep known skip ranges exact even when the model omits one. Split content
// around them so a cold open or post-credit scene remains navigable.
export function normalizeChapters({ chapters }: Result, { duration, cues, segments }: ChapterInput): Result {
    // Some releases have a few seconds of silent padding outside the skip
    // range. Avoid duplicating the adjoining story chapter for that sliver.
    const anchors = segments.filter(s => s.kind !== "recap").map(s => ({
        ...s,
        start: s.kind === "intro" && s.start <= 3 && !cues.some(([t]) => t < s.start) ? 0 : s.start,
        end: s.kind === "credits" && duration - s.end <= 8 && !cues.some(([t]) => t >= s.end) ? duration : s.end,
    }));
    const credits = cues.find(([time, text]) => time >= duration * .75
        && /^\s*[[（(](?:end|closing) credits(?: roll| music)?[\])）]/i.test(text));
    if (credits && !anchors.some(s => s.kind === "credits"))
        anchors.push({ kind: "credits", start: credits[0], end: duration });

    const content: Result["chapters"] = [];
    for (const [i, item] of chapters.entries()) {
        if (item.start >= item.end || item.end > duration || (i && item.start < chapters[i - 1].end))
            throw Error("Invalid chapter order or runtime");
        if (item.kind !== "content") continue;
        if (/^(?:intro|(?:end |closing )?credits|chapter\s*\d+)$/i.test(item.title) || /[\r\n]/.test(item.title))
            throw Error("Invalid content label");
        // A skip endpoint may be far from the next spoken line. Preserve it
        // instead of snapping across a silent montage or back into the cold open.
        const previous = chapters[i - 1];
        const resume = anchors.find(s => Math.abs(s.end - item.start) <= 1
            || (previous?.kind === s.kind && previous.end === item.start));
        const start = !content.length ? 0 : resume?.end ?? cues.reduce((best, [time]) =>
            Math.abs(time - item.start) < Math.abs(best - item.start) ? time : best, cues[0][0]);
        if (content.length && start <= content.at(-1)!.start) throw Error("Collapsed chapter");
        content.push({ ...item, start });
    }
    if (content.length < 2) throw Error("Insufficient chapters");
    const intro = anchors.find(s => s.kind === "intro");
    const boundaries = [...new Set([0, duration, ...anchors.flatMap(s => [s.start, s.end]),
        ...content.map(c => c.start).filter(t => !anchors.some(s => t >= s.start - 10 && t <= s.end + 10))])]
        .sort((a, b) => a - b);
    const result = boundaries.slice(0, -1).map((start, i) => {
        const end = boundaries[i + 1];
        const anchor = anchors.find(s => start >= s.start && start < s.end);
        if (anchor && anchor.kind !== "recap")
            return { start, end, kind: anchor.kind, title: anchor.kind === "intro" ? "Intro" : "Credits" };
        // Some models start the menu at Intro and omit the teaser. Never
        // borrow a later scene name for the opening footage.
        if (intro && start < intro.start && chapters[0].start >= intro.start)
            return { start, end, kind: "content" as const, title: "Cold Open" };
        const story = content.filter(c => c.start <= start + (anchors.some(s => s.end === start) ? 10 : 0)).at(-1)!;
        return { ...story, start, end };
    });
    if (intro && result[0].kind === "content" && result[1]?.kind === "intro"
        && result[0].title === result[2]?.title) result[0].title = "Cold Open";
    // Use the player's ordinary numbered fallback for overt plot reveals.
    result.forEach((chapter, i) => {
        if (chapter.kind === "content" && hasChapterSpoiler(chapter.title))
            chapter.title = `Chapter ${i + 1}`;
    });
    if (result.filter(c => c.kind === "content").length < 2 || !validTimeline(result, duration)) throw Error("Invalid chapter timeline");
    return { chapters: result };
}

export function playerChapters(result: Result): Chapter[] {
    return result.chapters.map(({ start, end, title }) => ({ startTime: start, endTime: end, text: title }));
}
