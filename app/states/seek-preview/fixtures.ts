import early from "./frame-early.jpg";
import late from "./frame-late.jpg";
import letterboxed from "./frame-letterboxed.jpg";
import portrait from "./frame-portrait.jpg";

export const groups = [
    { id: "loading", title: "Loading", states: [
        { id: "first-frame", label: "First frame" },
        { id: "next-frame", label: "Next frame" },
        { id: "portrait-first-frame", label: "Portrait first frame" },
    ] },
    { id: "frame", title: "Frame", states: [
        { id: "ready", label: "Ready" },
        { id: "letterboxed", label: "Letterboxed film" },
        { id: "portrait", label: "Portrait video" },
    ] },
] as const;

export type StateId = typeof groups[number]["states"][number]["id"];
export const states: ReadonlyArray<{ id: StateId; label: string }> = groups.flatMap(group => [...group.states]);
export const readState = (value: string | null): StateId => states.find(state => state.id === value)?.id ?? "first-frame";

export const DURATION = 36;

export type Fixture = {
    /** Scrub positions in order. The last one is what the viewer is hovering. */
    times: number[];
    /** Frames the player already has, by second. */
    cached: Record<number, string>;
    /** Frames that arrive when requested. Seconds missing here stay pending. */
    delivered: Record<number, string>;
    ratio: number;
};

export function fixture(id: StateId): Fixture {
    switch (id) {
    case "first-frame": return { times: [21], cached: {}, delivered: {}, ratio: 16 / 9 };
    case "next-frame": return { times: [6, 21], cached: {}, delivered: { 6: early.src }, ratio: 16 / 9 };
    case "portrait-first-frame": return { times: [21], cached: {}, delivered: {}, ratio: 9 / 16 };
    case "ready": return { times: [21], cached: { 21: late.src }, delivered: {}, ratio: 16 / 9 };
    case "letterboxed": return { times: [21], cached: { 21: letterboxed.src }, delivered: {}, ratio: 16 / 9 };
    case "portrait": return { times: [21], cached: { 21: portrait.src }, delivered: {}, ratio: 9 / 16 };
    }
}

/**
 * The player element SeekPreview receives in the desktop app: a media node
 * whose controller extracts keyframes. Requests for frames the fixture does
 * not deliver stay pending until the state changes.
 */
export function fixturePlayer(id: StateId, data: Fixture, onDelivered: (_time: number) => void) {
    const width = 1920;
    const controller = {
        previewSession: `states-seek-preview-${id}`,
        cachedPreview: (time: number) => data.cached[time] ?? null,
        preview(time: number) {
            const src = data.delivered[time];
            if (!src) return new Promise<string | null>(() => {});
            const result = Promise.resolve(src);
            void result.then(() => requestAnimationFrame(() => onDelivered(time)));
            return result;
        },
        cancelScrubPreview() {},
        addEventListener() {},
        removeEventListener() {},
    };
    return {
        controller,
        src: "",
        readyState: 4,
        videoWidth: width,
        videoHeight: Math.round(width / data.ratio),
        getAttribute: () => null,
        addEventListener() {},
        removeEventListener() {},
    } as unknown as HTMLVideoElement;
}

export function formatTime(seconds: number) {
    return `${Math.floor(seconds / 60)}:${String(Math.floor(seconds % 60)).padStart(2, "0")}`;
}
