import type { ChapterInput } from "@/lib/media/generated-chapters";

type Opening = { cue: number; time: number; dialogue: string };

/** Candidate cuts are actual cue starts. Keep skip points separate from
 * dialogue, including openings that have no spoken lines for a while. */
export function sceneChoices({ cues, segments, duration, episode, nameRanges }: ChapterInput) {
    let id = 0;
    function opening(time: number, limit: number): Opening {
        const first = cues.findIndex(([t]) => t >= time && t < limit);
        const dialogue = first < 0 ? "" : cues.slice(first, first + 12)
            .filter(([t]) => t < limit && t < cues[first][0] + 45)
            .map(([, text]) => text).join(" ").slice(0, 380);
        return { cue: ++id, time, dialogue };
    }
    if (nameRanges) {
        // One fixed choice per authored chapter. Never use the next scene's
        // dialogue when a chapter is silent or opens with a long montage.
        // Some OCR tracks substitute capital I for lowercase L throughout.
        // Only repair interior letters when this pattern repeats in the track.
        const ocr = cues.filter(([, text]) => /[a-z]I[a-z]/.test(text)).length >= 3;
        return nameRanges.flatMap(({ start, end }) => {
            const choice = opening(start, Math.min(end, start + 60));
            if (!choice.dialogue) return [];
            if (ocr) choice.dialogue = choice.dialogue.replace(/([a-z])I(?=[a-z])/g, "$1l");
            return [[choice]];
        });
    }
    const intro = segments.find(s => s.kind === "intro");
    const credits = segments.find(s => s.kind === "credits");
    const start = intro?.end ?? 0, end = credits?.start ?? duration;
    const length = end - start;
    const target = episode === undefined ? Math.max(2, Math.min(37, Math.round(length / 220)))
        : Math.max(2, Math.min(7, Math.round(length / 185)));
    if (length <= 0) throw Error("No story between skip markers");
    const spacing = length / target;
    const transitions = cues.flatMap(([time, text], i) => {
        if (!i || time < start + spacing * .45 || time > end - spacing * .45) return [];
        const [prev, line, finish] = cues[i - 1];
        const pause = Math.max(0, time - (finish ?? prev + 2));
        // Mid-sentence holds and continuations seldom mark a new scene.
        const continuation = /[,–-]$|\.\.\.$/.test(line) || /^([a-z]|\.\.\.)/.test(text);
        const score = Math.log1p(pause) + (/[.!?]$/.test(line) ? .4 : 0) - (continuation ? 1.8 : 0);
        return [{ time, score }];
    }).sort((a, b) => b.score - a.score);
    // Pick the strongest break in each neighborhood. Permit substantial
    // variation without spending every chapter on one quiet stretch.
    const starts = [start];
    for (let i = 1; i < target; i++) {
        const center = start + spacing * i;
        let best = -Infinity, next = 0;
        for (const { time, score } of transitions) {
            const distance = Math.abs(time - center) / spacing;
            if (distance > .45 || time - starts.at(-1)! < spacing * .48) continue;
            const weight = score - 2 * distance;
            if (weight > best) { best = weight; next = time; }
        }
        if (Number.isFinite(best)) starts.push(next);
    }
    const groups: Opening[][] = [];
    if (intro && intro.start > 3) groups.push([opening(0, intro.start)]);
    starts.forEach((time, i) => {
        const limit = starts[i + 1] ?? end;
        const choices = [opening(time, limit)];
        if (i) {
            const alternate = transitions.find(t => t.score >= 1 && Math.abs(t.time - time) >= 20
                && Math.abs(t.time - time) <= Math.min(80, spacing * .25)
                && t.time - starts[i - 1] >= spacing * .62 && limit - t.time >= spacing * .62);
            if (alternate) choices.push(opening(alternate.time, limit));
        }
        groups.push(choices);
    });
    if (credits && duration - credits.end > 8 && cues.some(([time]) => time >= credits.end))
        groups.push([opening(credits.end, duration)]);
    return groups;
}
