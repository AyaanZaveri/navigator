"use client";

import { useEffect, useRef, useState, type ReactNode } from "react";
import { AnimatePresence, motion, useReducedMotion } from "motion/react";
import { motionTokens } from "@/components/arc/motion-tokens";

/** A button label that dissolves into its next one while the button takes its new width, instead of
 * blinking. Labels start at the same edge, so words they share, as in "Requesting…" and "Requested",
 * stay in place. `id` names the label; content that changes under one id, such as a percent, updates in place. */
export function LabelSwap({ id, children }: { id: string; children: ReactNode }) {
    const reduce = useReducedMotion();
    const [width, setWidth] = useState<number>();
    const current = useRef<HTMLSpanElement>(null);
    useEffect(() => {
        const label = current.current;
        if (!label) return;
        // the border box ignores the button's press scale, which a bounding rect would include
        const observer = new ResizeObserver(([entry]) => setWidth(entry.borderBoxSize[0].inlineSize));
        observer.observe(label);
        return () => observer.disconnect();
    }, [id]);
    const blur = `blur(${reduce ? 0 : motionTokens.blur.subtle}px)`;
    return <motion.span className="relative inline-flex justify-start whitespace-nowrap" initial={false}
        animate={{ width: width ?? "auto" }} transition={reduce ? { duration: 0 } : motionTokens.spring.smooth}>
        <AnimatePresence initial={false} mode="popLayout">
            <motion.span key={id} ref={current} className="inline-block shrink-0"
                initial={{ opacity: 0, filter: blur }} animate={{ opacity: 1, filter: "blur(0px)", transition: { duration: .24, ease: motionTokens.ease.out } }}
                exit={{ opacity: 0, filter: blur, transition: { duration: .16, ease: motionTokens.ease.out } }}>
                {children}
            </motion.span>
        </AnimatePresence>
    </motion.span>;
}

/** The icon beside a LabelSwap: the old one shrinks away as the new one grows in its place. */
export function IconSwap({ id, children }: { id: string; children: ReactNode }) {
    const reduce = useReducedMotion();
    const hidden = reduce ? { opacity: 0 } : { opacity: 0, scale: .25, filter: `blur(${motionTokens.blur.soft}px)` };
    return <span aria-hidden="true" className="relative grid size-4 shrink-0 place-items-center">
        <AnimatePresence initial={false}>
            <motion.span key={id} className="col-start-1 row-start-1 grid place-items-center" initial={hidden}
                animate={reduce ? { opacity: 1 } : { opacity: 1, scale: 1, filter: "blur(0px)" }} exit={hidden} transition={motionTokens.spring.snappy}>
                {children}
            </motion.span>
        </AnimatePresence>
    </span>;
}
