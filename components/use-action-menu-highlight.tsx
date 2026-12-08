"use client";

import { useRef, useState, type ComponentProps } from "react";
import { motion, useReducedMotion } from "motion/react";
import { motionTokens } from "@/components/arc/lib/motion-tokens";
import userMenuStyles from "@/components/arc/user-menu/user-menu.module.css";
import type { ContextMenuGroup } from "@/components/ui/context-menu";

export function useActionMenuHighlight() {
    const reducedMotion = useReducedMotion();
    const pointerHighlight = useRef(false);
    // `hidden` fades the highlight out but keeps its row, so the next row still glides from there.
    const [highlight, setHighlight] = useState<{ top: number; height: number; glide: boolean; hidden?: boolean } | null>(null);
    const updateHighlight = (target: EventTarget | null, glide: boolean) => {
        const row = target instanceof Element ? target.closest<HTMLElement>("[data-card-menu-item]") : null;
        if (!row) { setHighlight(null); return; }
        if (row.hasAttribute("data-disabled")) {
            setHighlight(current => current && !current.hidden ? { ...current, hidden: true } : current);
            return;
        }
        setHighlight(current => {
            const next = { top: row.offsetTop, height: row.offsetHeight, glide: glide && current !== null };
            return current?.top === next.top && current.height === next.height && current.glide === next.glide && !current.hidden ? current : next;
        });
    };
    const resetHighlight = () => {
        pointerHighlight.current = false;
        setHighlight(null);
    };
    const groupProps: ComponentProps<typeof ContextMenuGroup> = {
        className: "relative",
        onPointerMoveCapture: event => {
            if (event.pointerType !== "mouse" || !window.matchMedia("(hover: hover) and (pointer: fine)").matches) return;
            pointerHighlight.current = true;
            // A portaled submenu is a React child but not a DOM child. It has its own highlight.
            if (!(event.target instanceof Element) || !event.currentTarget.contains(event.target)) return;
            // Between rows (a divider of any menu kind, its margins, a label), keep the previous row
            // as the spring's starting point. Clearing it here made the next row jump into place.
            if (!event.target.closest("[data-card-menu-item]")) return;
            updateHighlight(event.target, true);
        },
        onPointerLeave: resetHighlight,
        onKeyDownCapture: () => { pointerHighlight.current = false; },
        onFocusCapture: event => {
            if (!pointerHighlight.current && event.target instanceof Node && event.currentTarget.contains(event.target)) updateHighlight(event.target, false);
        },
        onBlurCapture: event => {
            // Radix focuses the popup between hovered rows. Keep the previous position for the next glide.
            if (!pointerHighlight.current && (!(event.relatedTarget instanceof Node) || !event.currentTarget.contains(event.relatedTarget))) setHighlight(null);
        },
    };
    const highlightElement = (
        <motion.span aria-hidden="true" className={userMenuStyles.highlight} initial={false}
            style={{ height: highlight?.height ?? 0 }}
            animate={highlight && !highlight.hidden ? { transform: `translateY(${highlight.top}px)`, opacity: 1 } : { opacity: 0 }}
            transition={{
                default: highlight?.glide && !reducedMotion ? motionTokens.spring.snappy : { duration: 0 },
                opacity: { duration: reducedMotion ? 0 : motionTokens.duration.instant },
            }} />
    );
    return { groupProps, highlightElement, resetHighlight };
}
