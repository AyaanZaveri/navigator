/** A second subtitle choice uses the same values as the main subtitle menu. */
export type SecondarySubtitleChoice = { kind: "external"; src: string } | { kind: "embedded"; id: string } | null;

export function secondaryChoiceValue(choice: SecondarySubtitleChoice, external: { src: string }[]): string {
    if (!choice) return "off";
    if (choice.kind === "embedded") return `embedded:${choice.id}`;
    const index = external.findIndex(track => track.src === choice.src);
    return index >= 0 ? `external:${index}` : "off";
}

// Picture codecs have no text for the host renderer to draw.
const PICTURE_CODECS = new Set(["hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub", "pgssub", "dvdsub", "dvbsub"]);
export function isTextSubtitleCodec(codec?: string) {
    return !codec || !PICTURE_CODECS.has(codec.toLowerCase());
}

type CueList = ArrayLike<{ startTime: number; endTime: number; text?: string }>;

/** Reads a browser text track that is kept hidden, so its cues can be drawn
 * as the second line with the subtitle delay applied. Snapshots are strings,
 * so unchanged lines keep their identity between clock events. */
export function textTrackCueLookup(track: () => { cues: CueList | null } | undefined) {
    return (time: number): string | null => {
        const cues = track()?.cues;
        if (!cues || !Number.isFinite(time)) return null;
        const lines: string[] = [];
        for (let index = 0; index < cues.length; index++) {
            const cue = cues[index];
            if (cue.startTime <= time && time < cue.endTime && cue.text) lines.push(cue.text.replace(/<[^>]+>/g, ""));
        }
        return lines.length ? lines.join("\n") : null;
    };
}
