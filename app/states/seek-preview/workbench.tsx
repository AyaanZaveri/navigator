"use client";

import { Suspense, useCallback, useEffect, useRef, useState } from "react";
import { useSearchParams } from "next/navigation";
import { ChevronDown, CornerDownRight } from "lucide-react";
import { SeekPreview } from "@/components/seek-preview";
import "@/components/player-mobile.css";
import { DURATION, fixture, fixturePlayer, formatTime, groups, readState, states, type StateId } from "./fixtures";
import styles from "./states.module.css";

function keyboardCommand(event: KeyboardEvent) {
    const target = event.target;
    if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey
        || (target instanceof Element && target.closest('input, textarea, select, [contenteditable]:not([contenteditable="false"])'))) return;
    if (event.key.toLowerCase() === "h") return "hide";
    if (event.key === "ArrowDown" || event.key === "ArrowRight") return "next";
    if (event.key === "ArrowUp" || event.key === "ArrowLeft") return "previous";
}

/** The production seek tooltip, held open over the player at one position. */
function Stage({ id }: { id: StateId }) {
    const [data] = useState(() => fixture(id));
    const [step, setStep] = useState(0);
    const [media] = useState(() => fixturePlayer(id, data, time => {
        // After a delivered frame shows, move on to the next scrub position.
        const index = data.times.indexOf(time);
        if (index >= 0 && index < data.times.length - 1) setStep(index + 1);
    }));
    const time = data.times[step];
    return <div className={styles.player} data-seek-state={id}>
        <div data-slot="media-player-seek-tooltip" data-player-glass=""
            className="dark pointer-events-none rounded-xl shadow-sm [backface-visibility:hidden] [contain:layout_style]">
            <div className="flex w-[232px] flex-col items-center rounded-[inherit] p-1 pb-0 text-foreground">
                <SeekPreview media={media} time={time} duration={DURATION} active />
                <div data-slot="media-player-seek-time" className="whitespace-nowrap py-2 text-center font-sans text-xs font-semibold tabular-nums">
                    {formatTime(time)}
                </div>
            </div>
        </div>
    </div>;
}

function Workbench() {
    const params = useSearchParams();
    const active = readState(params.get("__state"));
    const [hidden, setHidden] = useState(false);
    const nav = useRef<HTMLElement>(null);
    const selectState = useCallback((id: StateId) => {
        const url = new URL(location.href);
        url.searchParams.set("__state", id);
        history.pushState(null, "", url);
    }, []);

    useEffect(() => {
        const onKey = (event: KeyboardEvent) => {
            const command = keyboardCommand(event);
            if (!command) return;
            event.preventDefault();
            if (command === "hide") { setHidden(previous => !previous); return; }
            const index = states.findIndex(state => state.id === active);
            selectState(states[(index + (command === "next" ? 1 : -1) + states.length) % states.length].id);
        };
        window.addEventListener("keydown", onKey);
        return () => window.removeEventListener("keydown", onKey);
    }, [active, selectState]);

    useEffect(() => {
        const list = nav.current;
        const button = list?.querySelector<HTMLElement>('[aria-pressed="true"]');
        if (!list || !button) return;
        const top = button.getBoundingClientRect().top - list.getBoundingClientRect().top + list.scrollTop;
        if (top < list.scrollTop) list.scrollTop = top;
        else if (top + button.offsetHeight > list.scrollTop + list.clientHeight) list.scrollTop = top + button.offsetHeight - list.clientHeight;
    }, [active, hidden]);

    return <div className={styles.page} data-switcher-hidden={hidden || undefined}>
        <div className={styles.layout}>
            <nav ref={nav} className={styles.switcher} aria-label="States">
                {groups.map(group => <div key={group.id} role="group" aria-labelledby={`states-${group.id}`} className={styles.group}>
                    <span id={`states-${group.id}`} className={styles.heading}><CornerDownRight aria-hidden="true" size={12} />{group.title}</span>
                    {group.states.map(state => <button key={state.id} type="button" data-state={state.id} aria-pressed={active === state.id}
                        onClick={() => selectState(state.id)}>{state.label}</button>)}
                </div>)}
            </nav>
            <div className={styles.select}>
                <select aria-label="State" value={active} onChange={event => selectState(readState(event.target.value))}>
                    {groups.map(group => <optgroup key={group.id} label={group.title}>
                        {group.states.map(state => <option key={state.id} value={state.id}>{state.label}</option>)}
                    </optgroup>)}
                </select>
                <ChevronDown aria-hidden="true" size={12} />
            </div>
            <Stage key={active} id={active} />
        </div>
    </div>;
}

export default function SeekPreviewWorkbench() {
    return <Suspense><Workbench /></Suspense>;
}
