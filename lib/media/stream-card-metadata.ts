import type { StremioStream } from "@/types/stremio";
import { getStreamPresentation } from "@/lib/media/stream-presentation";
import { getStreamFilterTags } from "@/lib/media/stream-release-info";

// Ported from the Expo stream card (mobile/lib/stream-selection.ts) so both
// apps show the same heading, file size and format badges. The badges report
// the add-on's metadata, not an inspection of the media itself.

const RESOLUTION = /(?<![a-z0-9])(4320p|2160p|1440p|1080p|720p|576p|480p|360p|8k|4k|uhd)(?![a-z0-9])/i;
const SOURCE = /(?<![a-z0-9])(web[ ._-]*dl|web[ ._-]*rip|blu[ ._-]*ray|bd[ ._-]*rip|br[ ._-]*rip|dvd[ ._-]*rip|hdtv|remux|hdcam|cam|telesync|telecine)(?![a-z0-9])/i;
const STAR_RUN = /[★☆⭐](?:[\uFE0F \t]*[★☆⭐])*\uFE0F?/u;
const FILENAME = /\.(mkv|mp4|webm|avi|mov|m4v|m2ts|ts)\b/i;
const RELEASE_START = /\b(?:\d{3,4}p|4k|8k|uhd|blu[ .-]?ray|bd[ .-]?rip|br[ .-]?rip|web[ .-]?(?:dl|rip)|hdtv|remux|dvd[ .-]?rip)\b/i;
const IMAX_FORMAT = /\bimax(?:[ ._-]+enhanced)?\b/i;
const VIDEO_CODEC = /\b(?:[hx][ .-]?26[45]|avc|hevc|av1|vp9|mpeg[ .-]?2|xvid|divx|vc[ .-]?1)\b/i;
const AUDIO_CODEC = /\b(?:aac|opus|vorbis|mp3|flac|pcm|dts(?:[ .:-]?(?:hd|ma|hra|x))?|true[ .-]?hd|e?[ .-]?ac[ .-]?3|ddp?|atmos)\b/i;
const CODEC_TAGS = /\b(?:[hx][ .-]?26[45]|avc|hevc|av1|vp9|mpeg[ .-]?2|xvid|divx|vc[ .-]?1|aac|opus|vorbis|mp3|flac|pcm|dts(?:[ .:-]?(?:hd|ma|hra|x))?|true[ .-]?hd|e?[ .-]?ac[ .-]?3|ddp?|atmos|dv|dovi|hdr10\+?|hdr|dolby[ .-]?vision|[0-9][ .][01]|(?:8|10|12)[ .-]?bit)\b/gi;
const DISPLAY_SIZE = /(?<![\w.])\d+(?:[.,]\d+)?\s*(?:[KMGT]i?B)(?![\w/]|\s*\/\s*s\b)/gi;
const FILE_PREFIX = /^(?:(?:📄|📑|📁|📂|🗎|📃)\s*|(?:file(?:name)?\s*:\s*))/iu;
const DISPLAY_AUDIO: Array<[RegExp, string]> = [
    [/\batmos\b/i, "Dolby Atmos"], [/\btrue[ ._-]?hd\b/i, "TrueHD"],
    [/\bdts[ ._:-]?x\b/i, "DTS:X"], [/\bdts[ ._-]?hd\b/i, "DTS-HD"],
    [/\b(?:ddp(?=\b|\d)|dd\s*\+|e[ ._-]?ac[ ._-]?3|dolby[ ._-]?digital[ ._-]?plus)/i, "DD+"],
    [/\b(?:ac[ ._-]?3|dd(?!\s*\+|p)(?=\b|\d))/i, "DD"], [/\baac\b/i, "AAC"], [/\bopus\b/i, "Opus"],
    [/\bflac\b/i, "FLAC"], [/\bdts\b/i, "DTS"],
];
const DISPLAY_VIDEO: Array<[RegExp, string]> = [
    [/\b(?:hevc|[hx][ ._-]?265)\b/i, "HEVC"], [/\b(?:avc|[hx][ ._-]?264)\b/i, "H.264"],
    [/\bav1\b/i, "AV1"], [/\bvp9\b/i, "VP9"],
];
const DISPLAY_RANGE: Array<[RegExp, string]> = [
    [/\b(?:dv|dovi|dolby[ ._-]?vision)\b/i, "Dolby Vision"], [/\bhdr10(?:\+|[ ._-]?plus)/i, "HDR10+"],
    [/\bhdr10\b(?!\+|[ ._-]?plus)/i, "HDR10"], [/\b(?:hdr|hlg)\b/i, "HDR"], [/\bsdr\b/i, "SDR"],
];
const TECHNICAL_LABELS: ReadonlyArray<readonly [RegExp, string]> = [...DISPLAY_AUDIO, ...DISPLAY_VIDEO, ...DISPLAY_RANGE, [IMAX_FORMAT, "IMAX"]];
const CHANNELS = /(?<!\d)([1-7]\.[01])(?!\d|\s*(?:[KMGT]i?B|Mbps)\b)/i;
const SOURCE_ORDER = ["bluray", "webdl", "webrip", "hdtv", "dvd"] as const;
const SOURCE_LABELS: Record<string, string> = {
    bluray: "Blu-ray", remux: "Remux", webdl: "WEB-DL", webrip: "WEBRip", hdtv: "HDTV", dvd: "DVD",
};
const RANGE_LABELS: Array<[string, string]> = [
    ["dolby-vision", "Dolby Vision"], ["hdr10plus", "HDR10+"], ["hdr10", "HDR10"], ["hdr", "HDR"], ["sdr", "SDR"],
];

function cleanText(value = "") {
    return value.replace(/[\u200B-\u200D\u2060\uFEFF]/g, "").split(/\r\n|\r|\n/)
        .map(line => line.replace(/[^\S\r\n]+/g, " ").trim()).filter(Boolean).join("\n");
}

// Inspect release tags, not words in the title prefix.
function releaseContext(raw: string) {
    const text = raw.replace(/[\u200B-\u200f\u2060\uFEFF]/g, "").replace(/_+/g, " ");
    const tags = Array.from(text.matchAll(/\[([^\]]+)\]/g), match => match[1]);
    let start = text.search(RELEASE_START);
    if (start >= 0) {
        const precedingFormat = text.slice(0, start).match(/\bimax(?:[ .-]+enhanced)?[ .-]+$/i);
        if (precedingFormat?.index !== undefined) start = precedingFormat.index;
    }
    const videoStart = text.search(VIDEO_CODEC);
    if (videoStart >= 0 && (start < 0 || videoStart < start)) {
        const prefix = text.slice(videoStart, start < 0 ? undefined : start);
        const onlyTags = prefix.replace(CODEC_TAGS, "").replace(/[\s.\-+:[\](),|/]/g, "") === "";
        if (onlyTags && (start >= 0 || AUDIO_CODEC.test(prefix) || tags.length)) start = videoStart;
    }
    let tail = start >= 0 ? text.slice(start) : "";
    if (!tail && (/^\s*(?:audio|video|codecs?)\s*:/i.test(text) || (AUDIO_CODEC.test(text) && /\b[1-7][ .][01]\b/.test(text)))) tail = text;
    return [...tags, tail].join(" ");
}

function filePart(line: string) {
    const value = line.replace(FILE_PREFIX, "").trim();
    const match = value.match(FILENAME);
    if (!match || match.index === undefined) return undefined;
    const end = match.index + match[0].length;
    return { filename: value.slice(0, end), remainder: value.slice(end).replace(/^[\s·|:–-]+/, "").trim() };
}

const filenameIdentity = (filename: string) => filename.toLowerCase().normalize("NFC").replace(/[\s._-]+/g, "");
const sizeIdentity = (size: string) => size.toUpperCase().replace(/\s/g, "");

export function formatStreamFileSize(bytes?: number) {
    if (typeof bytes !== "number" || !Number.isFinite(bytes) || bytes <= 0) return undefined;
    const units = ["B", "KB", "MB", "GB", "TB"];
    const index = Math.min(units.length - 1, Math.max(0, Math.floor(Math.log(bytes) / Math.log(1024))));
    return `${Number((bytes / 1024 ** index).toFixed(2))} ${units[index]}`;
}

/** A standalone technical line is metadata. Words in a movie name or in an
 * add-on's arbitrary prose are not. */
function isTechnicalLine(line: string) {
    let remainder = line.replace(RESOLUTION, "").replace(SOURCE, "").replace(STAR_RUN, "").replace(/⚡/gu, "");
    for (const [pattern] of TECHNICAL_LABELS) remainder = remainder.replace(pattern, "");
    remainder = remainder.replace(CHANNELS, "").replace(/\b(?:8|10|12)[ ._-]?bit\b/gi, "")
        .replace(/\b(?:audio|video|codecs?)\s*:/gi, "")
        .replace(/[💿📀🎞📺🎧📽🎥🔊🔉🎦🎬]|\uFE0F/gu, "")
        .replace(/[\s\p{P}\p{S}]/gu, "");
    return !remainder && (RESOLUTION.test(line) || SOURCE.test(line) || STAR_RUN.test(line) || line.includes("⚡")
        || TECHNICAL_LABELS.some(([pattern]) => pattern.test(line)));
}

/** Move a repeated quality heading and star-only rows to the card's identity
 * area. Technical metadata and arbitrary provider prose remain visible. */
function stripRepeatedCardHeading(line: string) {
    if (FILENAME.test(line)) return line;
    const resolutionStart = line.search(RESOLUTION);
    const leadingResolution = resolutionStart >= 0 && (resolutionStart === 0 || /^(?:[\s[({]|⚡|\uFE0F)+$/u.test(line.slice(0, resolutionStart)));
    const remainder = line.replace(RESOLUTION, "").replace(SOURCE, "").replace(STAR_RUN, "").replace(/⚡\uFE0F?/gu, "")
        .replace(/\[\s*\]|\(\s*\)|\{\s*\}/g, "").replace(/\s+/g, " ")
        .replace(/^[\s·|:–-]+|[\s·|:–-]+$/g, "").trim();
    const headerMarker = resolutionStart >= 0 || SOURCE.test(line) || STAR_RUN.test(line) || line.includes("⚡");
    const onlyHeader = headerMarker && !remainder.replace(/[\s\p{P}\uFE0F]/gu, "");
    return onlyHeader ? "" : leadingResolution ? remainder : line;
}

export interface StreamCardMetadata {
    resolution?: string;
    source?: string;
    lightning: boolean;
    stars: boolean[];
    badges: string[];
    filename?: string;
    fileSize?: string;
    label?: string;
    details: string[];
}

/** Compact stream-card metadata: a quality heading, file size, provider
 * detail lines and format badges such as Dolby Vision, HEVC or Atmos. */
export function getStreamCardMetadata(stream: StremioStream): StreamCardMetadata {
    const lines = Array.from(new Set([stream.name, stream.title, stream.description]
        .flatMap(value => cleanText(value).split("\n")).filter(Boolean)));
    const presentation = getStreamPresentation({ ...stream, title: [stream.title, stream.description].filter(Boolean).join("\n") });
    const tags = getStreamFilterTags(stream);
    const filename = cleanText(stream.behaviorHints?.filename) || lines.map(filePart).find(Boolean)?.filename;
    const textSize = lines.flatMap(line => line.match(DISPLAY_SIZE) ?? [])[0];
    const fileSize = formatStreamFileSize(stream.behaviorHints?.videoSize) ?? textSize;
    const resolution = [...tags].find(tag => /^\d+p$/.test(tag)) ?? presentation.resolution;
    const sourceTag = tags.has("remux") ? "remux" : SOURCE_ORDER.find(option => tags.has(option));
    const source = sourceTag === "bluray" && ["BDRip", "BRRip"].includes(presentation.source ?? "") ? presentation.source
        : sourceTag ? SOURCE_LABELS[sourceTag]
            : presentation.source === "WebDL" ? "WEB-DL" : presentation.source === "BluRay" ? "Blu-ray" : presentation.source;

    // Release tails suit parsed filenames. Standalone technical lines also
    // matter when a provider does not supply a filename.
    const contexts = [filename, stream.title, stream.description, stream.name]
        .filter((value): value is string => !!value).map(releaseContext);
    const technical = lines.filter(isTechnicalLine).join(" ");
    const firstMatches = (patterns: Array<[RegExp, string]>) => {
        for (const context of [...contexts, technical]) {
            const matches = patterns.filter(([pattern]) => pattern.test(context)).map(([, label]) => label);
            if (matches.length) return matches;
        }
        return [];
    };
    const video = firstMatches(DISPLAY_VIDEO);
    const taggedRange = RANGE_LABELS.filter(([tag]) => tags.has(tag)).map(([, label]) => label);
    const range = taggedRange.length ? taggedRange : firstMatches(DISPLAY_RANGE);
    const audio = firstMatches(DISPLAY_AUDIO);
    if (range.some(label => label === "Dolby Vision" || label === "HDR10" || label === "HDR10+")) {
        const generic = range.indexOf("HDR");
        if (generic >= 0) range.splice(generic, 1);
    }
    if (audio.some(label => label === "DTS-HD" || label === "DTS:X")) {
        const generic = audio.indexOf("DTS");
        if (generic >= 0) audio.splice(generic, 1);
    }
    const channels = [...contexts, technical].filter(context => DISPLAY_AUDIO.some(([pattern]) => pattern.test(context)))
        .map(context => context.match(CHANNELS)?.[1]).find(Boolean);
    const badges = [...(tags.has("imax") ? ["IMAX"] : []), ...range, ...video, ...audio, ...(channels ? [channels] : [])];

    const seen = new Set<string>();
    const details = lines.flatMap(original => {
        const part = filePart(original);
        const withoutFilename = filename && part && filenameIdentity(part.filename) === filenameIdentity(filename) ? part.remainder : original;
        let removedSize = false;
        let line = withoutFilename.replace(DISPLAY_SIZE, size => {
            if (![textSize, fileSize].some(display => display && sizeIdentity(size) === sizeIdentity(display))) return size;
            removedSize = true;
            return "";
        });
        if (removedSize) line = line.replace(/(?:📦|💾|💽)\uFE0F?|\b(?:file\s+)?size\s*:/giu, "");
        line = stripRepeatedCardHeading(line.replace(/\s+/g, " ").replace(/^[\s·|:–-]+|[\s·|:–-]+$/g, "").trim());
        if (!line || seen.has(line)) return [];
        seen.add(line);
        return [line];
    });
    const label = resolution || source ? undefined
        : cleanText(stream.name).split("\n").find(line => !isTechnicalLine(line) && !filePart(line));
    return { resolution, source, lightning: presentation.lightning, stars: presentation.stars, badges, filename, fileSize, label, details };
}
