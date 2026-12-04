/** Animated scrolling for carousels, rails and transcripts.
 *
 * In Navigator's macOS app, WKWebView runs `scrollBy`/`scrollTo` with
 * `behavior: "smooth"` at roughly 10 fps with uneven steps, while Safari keeps
 * about 57 fps on the same page and per-frame scrolling in the same web view
 * holds 55-60 fps (see .github/workflows/scroll-fps.yml). The macOS app
 * therefore animates these scrolls one frame at a time. Every other engine
 * keeps its own smooth scrolling. */

type Position = { left?: number; top?: number };
type Animation = { left: number; top: number; frame: number; stop: () => void };

const running = new WeakMap<Element, Animation>();
const STOP_EVENTS = ["wheel", "pointerdown", "touchstart", "keydown"] as const;

function viewOf(element: Element) {
    return element.ownerDocument?.defaultView ?? (typeof window === "undefined" ? undefined : window);
}

function prefersReducedMotion(element: Element) {
    return viewOf(element)?.matchMedia?.("(prefers-reduced-motion: reduce)").matches ?? false;
}

function framesScroll(element: Element) {
    return viewOf(element)?.document?.documentElement?.dataset.nativePlatform === "macos";
}

const clamp = (value: number, max: number) => Math.min(Math.max(0, value), Math.max(0, max));
/** Starts at full speed and settles gently, like the engines' own animation. */
const easeOutCubic = (t: number) => 1 - (1 - t) ** 3;

/** Stops an animation started here, leaving the current position in place. */
export function stopSmoothScroll(element: Element) {
    running.get(element)?.stop();
}

/** Scrolls `element` to `target`, animated unless `animate` is false or the
 * person prefers reduced motion. */
export function smoothScrollTo(element: HTMLElement, target: Position, animate = true) {
    if (!animate || prefersReducedMotion(element)) {
        stopSmoothScroll(element);
        element.scrollTo({ ...target, behavior: "instant" });
        return;
    }
    if (!framesScroll(element)) {
        element.scrollTo({ ...target, behavior: "smooth" });
        return;
    }
    const view = viewOf(element);
    if (!view) return;
    const previous = running.get(element);
    const to = {
        left: clamp(target.left ?? previous?.left ?? element.scrollLeft, element.scrollWidth - element.clientWidth),
        top: clamp(target.top ?? previous?.top ?? element.scrollTop, element.scrollHeight - element.clientHeight),
    };
    previous?.stop();
    const from = { left: element.scrollLeft, top: element.scrollTop };
    const distance = Math.hypot(to.left - from.left, to.top - from.top);
    if (distance < 1) {
        element.scrollTo({ ...to, behavior: "instant" });
        return;
    }
    // About 330 ms for a carousel page, up to 650 ms for long jumps.
    const duration = Math.min(650, 260 + distance * 0.25);
    let start: number | undefined;
    const animation: Animation = {
        ...to,
        frame: 0,
        stop() {
            view.cancelAnimationFrame(animation.frame);
            for (const type of STOP_EVENTS) element.removeEventListener(type, animation.stop);
            if (running.get(element) === animation) running.delete(element);
        },
    };
    // A person's own scrolling or press takes over immediately.
    for (const type of STOP_EVENTS) element.addEventListener(type, animation.stop, { passive: true });
    const step = (now: number) => {
        start ??= now;
        const progress = Math.min(1, (now - start) / duration);
        const eased = easeOutCubic(progress);
        element.scrollLeft = from.left + (to.left - from.left) * eased;
        element.scrollTop = from.top + (to.top - from.top) * eased;
        if (progress < 1 && element.isConnected) animation.frame = view.requestAnimationFrame(step);
        else animation.stop();
    };
    running.set(element, animation);
    animation.frame = view.requestAnimationFrame(step);
}

/** Scrolls `element` by `delta`. Repeated calls add to the pending target,
 * as the engines' own smooth scrolling does. */
export function smoothScrollBy(element: HTMLElement, delta: Position, animate = true) {
    const instant = !animate || prefersReducedMotion(element);
    if (!framesScroll(element) || (instant && !running.has(element))) {
        element.scrollBy({ ...delta, behavior: instant ? "instant" : "smooth" });
        return;
    }
    const base = running.get(element) ?? { left: element.scrollLeft, top: element.scrollTop };
    smoothScrollTo(element, {
        left: delta.left === undefined ? undefined : base.left + delta.left,
        top: delta.top === undefined ? undefined : base.top + delta.top,
    }, animate);
}
