"use client";

import { useEffect, type ReactNode } from "react";
import { AnimatePresence, animate, motion, useMotionValue, useReducedMotion, useTransform } from "motion/react";
import { motionTokens } from "@/components/arc/motion-tokens";

export type StatusGlyphPhase = "plus" | "waiting" | "clock" | "progress" | "blocked" | "icon";

const spring = (duration: number) => ({ type: "spring", duration, bounce: 0 }) as const;
const fade = { duration: motionTokens.duration.fast, ease: motionTokens.ease.out };

/** The icon of a control whose work takes a moment: a plus, a turning arc while it waits, a clock once it is on
 * its way, and a ring that fills. All are built on one circle, so the circle stays from state to state and only
 * what differs draws in or out, as SF Symbols' Magic Replace does for related symbols. Swapping whole icons by
 * scale and blur read as a pop.
 *
 * It is drawn on the Lucide grid at the same stroke, so it matches the icons beside it. `icon` shows for the
 * "icon" phase: it shares no lines with the rest, so it cross-fades. Reduced motion fades the parts instead. */
export function StatusGlyph({ phase, progress = 0, icon }: { phase: StatusGlyphPhase; /** 0 to 1 */ progress?: number; icon?: ReactNode }) {
    const reduce = useReducedMotion() ?? false;
    const arc = phase === "waiting" ? .25 : phase === "clock" || phase === "blocked" ? 1 : phase === "progress" ? Math.min(1, Math.max(0, progress)) : 0;
    return <span aria-hidden="true" className="relative grid size-4 shrink-0 place-items-center">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" className="col-start-1 row-start-1 size-4 overflow-visible">
            <motion.circle cx="12" cy="12" r="10" initial={false} animate={{ opacity: phase === "progress" ? .2 : 0 }} transition={fade} />
            <TurningArc length={arc} turns={phase === "waiting"} reduce={reduce} />
            <DrawnLine d="M5 12H19" shown={phase === "plus"} fromCenter reduce={reduce} />
            <DrawnLine d="M12 5V19" shown={phase === "plus"} fromCenter reduce={reduce} />
            <DrawnLine d="M12 6V12L16 14" shown={phase === "clock"} reduce={reduce} />
            <DrawnLine d="M9 15L15 9" shown={phase === "blocked"} reduce={reduce} />
        </svg>
        <AnimatePresence initial={false}>
            {phase === "icon" && <motion.span key="icon" className="col-start-1 row-start-1 grid place-items-center"
                initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }} transition={fade}>{icon}</motion.span>}
        </AnimatePresence>
    </span>;
}

/** A line that draws itself from its start, or from its middle both ways. */
function DrawnLine({ d, shown, fromCenter = false, reduce }: { d: string; shown: boolean; fromCenter?: boolean; reduce: boolean }) {
    const drawn = useMotionValue(shown ? 1 : 0);
    useEffect(() => {
        // lines arrive a little slower than they leave, so the eye follows what is new
        const run = animate(drawn, shown ? 1 : 0, reduce ? fade : spring(shown ? .5 : .28));
        return () => run.stop();
    }, [drawn, shown, reduce]);
    const pathLength = useTransform(drawn, value => reduce ? 1 : Math.min(1, Math.max(0, value)));
    const pathOffset = useTransform(pathLength, value => fromCenter ? .5 - value / 2 : 0);
    // the round cap of an almost empty line is a dot that lingers, so the last third fades too
    const opacity = useTransform(drawn, value => reduce ? value : Math.min(1, Math.max(0, value) * 3));
    return <motion.path d={d} style={{ pathLength, pathOffset, opacity }} />;
}

/** Part of the circle, from the top. When it stops turning it runs on to the top and settles there, so a clock
 * or a progress ring starts where people expect it. */
function TurningArc({ length, turns, reduce }: { length: number; turns: boolean; reduce: boolean }) {
    const rotate = useMotionValue(-90);
    const drawn = useMotionValue(length);
    useEffect(() => {
        const run = animate(drawn, length, reduce ? { duration: 0 } : spring(.5));
        return () => run.stop();
    }, [drawn, length, reduce]);
    useEffect(() => {
        if (reduce) { rotate.set(-90); return; }
        const angle = rotate.get();
        if (turns) {
            const run = animate(rotate, [angle, angle + 360], { duration: 1, ease: "linear", repeat: Infinity });
            return () => run.stop();
        }
        const top = Math.ceil((angle + 90) / 360) * 360 - 90;
        if (top === angle) return;
        const run = animate(rotate, top, { duration: .6, ease: motionTokens.ease.out });
        return () => run.stop();
    }, [rotate, turns, reduce]);
    const pathLength = useTransform(drawn, value => Math.min(1, Math.max(0, value)));
    const opacity = useTransform(drawn, value => Math.min(1, Math.max(0, value) * 12));
    return <motion.circle cx="12" cy="12" r="10" style={{ rotate, pathLength, opacity }} />;
}
