"use client";

import { useEffect, useMemo, useState } from "react";
import type { MediaToPlay } from "@/lib/atoms";
import type { MediaItem } from "@/types/stremio";
import type { SubtitleQueries } from "@/lib/media/subtitle-queries";
import type { SkipSegment } from "@/lib/media/skip-segments";
import type { Chapter } from "@/lib/media/chapters";
import { chapterNameBatchSize, placeholderChapters } from "@/lib/media/generated-chapters";
import { getPlaybackTitles } from "@/lib/media/playback-titles";
import { cachedChapters, readCachedChapters } from "@/lib/media/chapter-cache";
import { useSettings } from "@/contexts/settings-context";

function providerOptions(s: ReturnType<typeof useSettings>) {
    const { aiProvider, openaiBaseUrl, openaiModel, openaiAuthMethod, chatGPTModel, anthropicModel,
        ollamaBaseUrl, ollamaModel, geminiModel, groqModel, openrouterModel, openrouterReasoningEffort,
        cerebrasModel, cerebrasReasoningEffort, opencodeModel } = s;
    const credentials = {
        openai: { openaiApiKey: openaiAuthMethod === "chatgpt" ? undefined : s.openaiApiKey },
        gemini: { googleApiKey: s.googleApiKey }, anthropic: { anthropicApiKey: s.anthropicApiKey },
        ollama: { ollamaApiKey: s.ollamaApiKey }, groq: { groqApiKey: s.groqApiKey },
        openrouter: { openrouterApiKey: s.openrouterApiKey }, cerebras: { cerebrasApiKey: s.cerebrasApiKey },
        opencode: { opencodeApiKey: s.opencodeApiKey, opencodeSessionId: aiProvider === "opencode" ? crypto.randomUUID() : undefined },
    };
    return { aiProvider, openaiBaseUrl, openaiModel, openaiAuthMethod, chatGPTModel, anthropicModel,
        ollamaBaseUrl, ollamaModel, geminiModel, groqModel, openrouterModel, openrouterReasoningEffort,
        cerebrasModel, cerebrasReasoningEffort, opencodeModel, ...credentials[aiProvider] };
}

export type ChapterContext = {
    media: MediaToPlay | null; details: MediaItem | null; subtitles?: SubtitleQueries;
    segments?: SkipSegment[]; scope?: string; ready: boolean; transcriptReady: boolean;
};

function embeddedMenu(chapters: Chapter[], segments?: SkipSegment[]) {
    const labels = { intro: "Intro", credits: "Credits", recap: "Recap" };
    const unnamed = placeholderChapters(chapters.map(c => c.text));
    const ranges: { start: number; end: number }[] = [];
    const menu = chapters.map((chapter, i) => {
        if (!unnamed[i]) return chapter;
        // A short intro inside a long story chapter doesn't name that chapter.
        const skip = segments?.find(s => Math.abs(s.start - chapter.startTime) <= 3
            && Math.abs(s.end - chapter.endTime) <= 8 && s.start < chapter.endTime && s.end > chapter.startTime);
        if (skip) return { ...chapter, text: labels[skip.kind] };
        ranges.push({ start: chapter.startTime, end: chapter.endTime });
        return chapter;
    });
    return { menu, ranges };
}

export function useGeneratedChapters(source: string | null, duration: number, context: ChapterContext, embedded: Chapter[]) {
    const { media, details, subtitles, segments, scope, transcriptReady } = context;
    const settings = useSettings();
    const enabled = context.ready && settings.playbackPreferences.aiChapters;
    const plan = useMemo(() => embedded.length ? embeddedMenu(embedded, segments) : undefined, [embedded, segments]);
    const nameRanges = plan?.ranges;
    const ready = enabled && (!nameRanges || (nameRanges.length > 0 && nameRanges.length <= 512));
    const [result, setResult] = useState<{ key: string; chapters: Chapter[] }>();
    const titles = media && getPlaybackTitles(media, details);
    const identity = media && titles && scope && scope !== "anonymous" && (media.type === "movie"
        || (media.type === "series" && titles.season !== undefined && titles.episodeNumber !== undefined))
        ? JSON.stringify([scope.split(":")[0], media.type, media.seriesId || media.id, titles.season, titles.episodeNumber, duration]) : null;
    // Equal runtimes can have different cuts. Keep generated timelines and
    // sparse names separate, and never cache the file's original labels.
    const key = identity && nameRanges ? identity + ":names:" + JSON.stringify(nameRanges) : identity;

    useEffect(() => {
        if (!ready || !source || !key || !media || !(duration > 0) || !Number.isFinite(duration)) return;
        const platform = window.navigatorDesktop?.platform;
        if (platform === "ios" || platform === "android") return;
        let active = true;
        const saved = readCachedChapters(key, duration, nameRanges);
        if (saved) {
            queueMicrotask(() => { if (active) setResult({ key, chapters: saved }); });
            return () => { active = false; };
        }
        if (!transcriptReady || !subtitles || !segments) return;
        void cachedChapters(key, duration, async () => {
            const snapshot = await subtitles.snapshot(media, undefined, duration);
            if (!snapshot || !active) throw Error("No current English transcript");
            const { primaryTitle, showTitle, season, episodeNumber, episode } = getPlaybackTitles(media, details);
            const transcript = snapshot.cues.map(c => [Math.max(0, c.timestamp + snapshot.delay),
                c.text.replace(/<[^>]*>/g, "").replace(/\s+/g, " ").trim().slice(0, 300),
                Math.max(0, (c.endTimestamp ?? c.timestamp + 2) + snapshot.delay)] as const)
                .filter(([time, text]) => time < duration && text && (!nameRanges
                    || nameRanges.some(r => time >= r.start && time < r.end && time < r.start + 60)));
            if (!transcript.length || (!nameRanges && transcript.length < 8)) throw Error("Insufficient transcript");
            const stride = Math.ceil(transcript.length / 4000);
            const cues = transcript.filter(([, text], i) => i % stride === 0 || /credits/i.test(text)).slice(0, 4000);
            const chapterRequest = {
                title: primaryTitle, show: showTitle, season, episode: episodeNumber, year: details?.year,
                genres: details?.genres?.slice(0, 20), description: (episode?.overview || details?.description)?.slice(0, 1500),
                duration, segments: segments.map(({ kind, start, end }) => ({ kind, start, end: Math.min(end, duration) })),
            };
            const request = async (batch: typeof nameRanges, lines: typeof cues) => {
                const response = await fetch("/api/chat", { method: "POST", headers: { "Content-Type": "application/json" },
                    body: JSON.stringify({ ...providerOptions(settings), messages: [],
                        chapterRequest: { ...chapterRequest, cues: lines, nameRanges: batch } }) });
                if (!response.ok) throw Error("Chapter generation failed");
                return response.json();
            };
            if (!nameRanges || nameRanges.length <= chapterNameBatchSize) return request(nameRanges, cues);
            // Long discs can exceed one structured response. Keep the same
            // per-title lock and cache entry, and bound each provider request.
            const chapters = [];
            for (let i = 0; i < nameRanges.length && active; i += chapterNameBatchSize) {
                const batch = nameRanges.slice(i, i + chapterNameBatchSize);
                const lines = cues.filter(([time]) => time >= batch[0].start && time < batch.at(-1)!.end);
                if (lines.length) chapters.push(...(await request(batch, lines)).chapters);
            }
            if (!active) throw Error("Playback changed");
            return { chapters };
        }, nameRanges).then(chapters => { if (active) setResult({ key, chapters }); })
            .catch(() => { /* Optional navigation must never interrupt playback. */ });
        return () => { active = false; };
    }, [source, key, media, details, duration, subtitles, segments, ready, transcriptReady, settings, nameRanges]);
    return useMemo(() => {
        if (!enabled) return embedded;
        const generated = ready && result?.key === key ? result.chapters : undefined;
        if (!plan) return generated ?? embedded;
        if (!generated?.length) return plan.menu;
        const names = new Map(generated.map(c => [c.startTime, c.text]));
        const used = new Set(plan.menu.map(c => c.text.toLowerCase()));
        // The cache only accepts names for the plan's own unnamed ranges.
        return plan.menu.map(chapter => {
            const text = names.get(chapter.startTime);
            if (!text || used.has(text.toLowerCase())) return chapter;
            used.add(text.toLowerCase());
            return { ...chapter, text };
        });
    }, [enabled, embedded, ready, result, key, plan]);
}
