"use client";

import { useEffect, useState } from "react";
import type { MediaToPlay } from "@/lib/atoms";
import type { MediaItem } from "@/types/stremio";
import type { SubtitleQueries } from "@/lib/media/subtitle-queries";
import type { SkipSegment } from "@/lib/media/skip-segments";
import type { Chapter } from "@/lib/media/chapters";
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

export function useGeneratedChapters(source: string | null, duration: number, context: ChapterContext) {
    const { media, details, subtitles, segments, scope, transcriptReady } = context;
    const settings = useSettings();
    const ready = context.ready && settings.playbackPreferences.aiChapters;
    const [result, setResult] = useState<{ key: string; chapters: Chapter[] }>();
    const titles = media && getPlaybackTitles(media, details);
    const key = media && titles && scope && scope !== "anonymous" && (media.type === "movie"
        || (media.type === "series" && titles.season !== undefined && titles.episodeNumber !== undefined))
        ? JSON.stringify([scope.split(":")[0], media.type, media.seriesId || media.id, titles.season, titles.episodeNumber, duration]) : null;

    useEffect(() => {
        if (!ready || !source || !key || !media || !(duration > 0) || !Number.isFinite(duration)) return;
        const platform = window.navigatorDesktop?.platform;
        if (platform === "ios" || platform === "android") return;
        let active = true;
        const saved = readCachedChapters(key, duration);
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
                .filter(([time, text]) => time < duration && text);
            if (transcript.length < 8) throw Error("Insufficient transcript");
            const stride = Math.ceil(transcript.length / 4000);
            const cues = transcript.filter(([, text], i) => i % stride === 0 || /credits/i.test(text)).slice(0, 4000);
            const chapterRequest = {
                title: primaryTitle, show: showTitle, season, episode: episodeNumber, year: details?.year,
                genres: details?.genres?.slice(0, 20), description: (episode?.overview || details?.description)?.slice(0, 1500),
                duration, cues, segments: segments.map(({ kind, start, end }) => ({ kind, start, end: Math.min(end, duration) })),
            };
            const response = await fetch("/api/chat", { method: "POST", headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ ...providerOptions(settings), messages: [], chapterRequest }) });
            if (!response.ok) throw Error("Chapter generation failed");
            return response.json();
        }).then(chapters => { if (active) setResult({ key, chapters }); })
            .catch(() => { /* Optional navigation must never interrupt playback. */ });
        return () => { active = false; };
    }, [source, key, media, details, duration, subtitles, segments, ready, transcriptReady, settings]);
    return ready && result?.key === key ? result.chapters : [];
}
