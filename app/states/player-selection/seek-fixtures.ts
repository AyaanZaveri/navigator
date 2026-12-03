/** The silent sample the stage plays. Seek states decode thumbnails from its bytes. */
export const seekPreviewSource = "/images/player-workbench-preview.mp4";
/** The seek bar's thumbnail source in seek states. See ./seek-preview.mp4/route.ts. */
export const seekFixtureSource = "/states/player-selection/seek-preview.mp4";

export const seekStates = [
    { id: "seek-first-frame", label: "Loading first frame" },
    { id: "seek-next-frame", label: "Loading over previous frame" },
    { id: "seek-ready", label: "Frame ready" },
] as const;

type SeekStateId = typeof seekStates[number]["id"];
type SeekFixture = {
    /** Hover positions in seconds, in order. The last one stays hovered. */
    times: readonly number[];
    /** How many positions get their frame. Later frames stay pending. */
    delivered: number;
};

const seekFixtures: Record<SeekStateId, SeekFixture> = {
    "seek-first-frame": { times: [30], delivered: 0 },
    // The 0:04 frame shows first, then the pointer moves to 0:30.
    "seek-next-frame": { times: [4, 30], delivered: 1 },
    "seek-ready": { times: [30], delivered: 1 },
};

export function seekPreviewFixture(state: string): SeekFixture | null {
    return seekFixtures[state as SeekStateId] ?? null;
}

/**
 * Thumbnail byte reads stay pending while this is closed. The fetch fixture
 * reads it, and the hover sequence closes it once the fixture's delivered
 * frames are on screen.
 */
export const seekGate = { open: true };

/** Serve or hold a thumbnail request for the fixture source. */
export function seekFixtureFetch(url: URL, options: Parameters<typeof fetch>[1], previous: typeof fetch, pending: () => Promise<Response>) {
    // The source resolver probes the URL first. Leave it unresolved.
    if (url.pathname === "/api/playback/source" && typeof options?.body === "string" && options.body.includes(seekFixtureSource)) {
        return Promise.resolve(new Response(null, { status: 404 }));
    }
    if (url.pathname !== seekFixtureSource) return null;
    return seekGate.open ? previous(seekPreviewSource, options) : pending();
}

function thumbnailShown() {
    const thumbnail = document.querySelector('[data-slot="media-player-seek-thumbnail"]');
    const image = thumbnail?.querySelector("img");
    return thumbnail?.getAttribute("aria-busy") === "false" && !!image?.getAttribute("src")
        && image.style.visibility !== "hidden";
}

/** Hold the real seek bar hovered at each fixture position, in order. */
export function hoverSeekBar(root: HTMLElement, fixture: SeekFixture, duration: number) {
    let step = 0;
    let frame = 0;
    const observer = new MutationObserver(() => advance());
    const point = (time: number) => {
        const slider = root.querySelector<HTMLElement>('[data-slot="media-player-seek"]');
        if (!slider) return false;
        const rect = slider.getBoundingClientRect();
        const init: ConstructorParameters<typeof PointerEvent>[1] = {
            bubbles: true, cancelable: true, pointerType: "mouse", isPrimary: true,
            clientX: rect.left + rect.width * Math.min(1, time / duration), clientY: rect.top + rect.height / 2,
        };
        slider.dispatchEvent(new PointerEvent("pointerover", init));
        slider.dispatchEvent(new PointerEvent("pointermove", init));
        return true;
    };
    const advance = () => {
        // Wait for each delivered frame before moving the pointer on.
        if (step >= fixture.times.length - 1 || !thumbnailShown()) return;
        step += 1;
        if (step >= fixture.delivered) seekGate.open = false;
        point(fixture.times[step]);
    };
    const start = () => {
        if (!point(fixture.times[0])) { frame = requestAnimationFrame(start); return; }
        observer.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: ["aria-busy", "src", "style"] });
    };
    frame = requestAnimationFrame(start);
    return () => { cancelAnimationFrame(frame); observer.disconnect(); };
}
