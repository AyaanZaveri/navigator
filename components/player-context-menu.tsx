"use client";

import { useEffect, useRef, useState } from "react";
import { GlassesIcon, PauseIcon, PlayIcon } from "lucide-react";
import { MediaActionTypes, useMediaDispatch, useMediaSelector } from "media-chrome/react/media-store";
import {
    DropdownMenu,
    DropdownMenuContent,
    DropdownMenuGroup,
    DropdownMenuItem,
    DropdownMenuLabel,
    DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { useActionMenuHighlight } from "@/components/use-action-menu-highlight";
import playerSettingsStyles from "@/components/player-settings-menu.module.css";

// Text fields keep their own editing menu.
const nativeMenuTargets = 'input, textarea, select, [contenteditable]:not([contenteditable="false"])';

/** Replaces the browser/WebView context menu over the player with Navigator's
 * own. Touch long-presses stay with the player's hold-to-speed gesture. */
export function PlayerContextMenu({ stats }: {
  stats: { open: boolean; onOpenChange(_open: boolean): void };
}) {
    const anchorRef = useRef<HTMLSpanElement>(null);
    const [root, setRoot] = useState<HTMLElement | null>(null);
    const [position, setPosition] = useState<{ x: number; y: number } | null>(null);
    const { groupProps, highlightElement, resetHighlight } = useActionMenuHighlight();
    const dispatch = useMediaDispatch();
    const paused = useMediaSelector(state => state.mediaPaused ?? true);

    useEffect(() => {
        const player = anchorRef.current?.closest<HTMLElement>('[data-slot="media-player"]') ?? null;
        setRoot(player);
        if (!player) return;
        let pointerType = "mouse";
        const pointerDown = (event: PointerEvent) => { pointerType = event.pointerType; };
        const contextMenu = (event: MouseEvent) => {
            if (event.defaultPrevented || pointerType === "touch" || pointerType === "pen") return;
            if (event.target instanceof Element && event.target.closest(nativeMenuTargets)) return;
            event.preventDefault();
            const bounds = player.getBoundingClientRect();
            setPosition({ x: event.clientX - bounds.left, y: event.clientY - bounds.top });
        };
        player.addEventListener("pointerdown", pointerDown, true);
        player.addEventListener("contextmenu", contextMenu);
        return () => {
            player.removeEventListener("pointerdown", pointerDown, true);
            player.removeEventListener("contextmenu", contextMenu);
        };
    }, []);

    const open = position !== null;
    return (
        <DropdownMenu modal={false} open={open} onOpenChange={next => { if (!next) { setPosition(null); resetHighlight(); } }}>
            <DropdownMenuTrigger asChild>
                <span ref={anchorRef} aria-hidden="true" tabIndex={-1} data-player-context-anchor=""
                    className="pointer-events-none absolute size-0"
                    style={{ left: position?.x ?? 0, top: position?.y ?? 0 }} />
            </DropdownMenuTrigger>
            <DropdownMenuContent data-player-native-glass="" align="start" side="bottom" sideOffset={2}
                collisionPadding={12} container={root} aria-label="Player actions"
                className={`w-56 ${playerSettingsStyles.settingsMenu}`}
                onCloseAutoFocus={event => { event.preventDefault(); root?.focus({ preventScroll: true }); }}>
                <DropdownMenuLabel className="sr-only">Player actions</DropdownMenuLabel>
                <DropdownMenuGroup {...groupProps}>
                    {highlightElement}
                    <DropdownMenuItem data-card-menu-item="" className="focus:bg-transparent" onSelect={() => dispatch({
                        type: paused ? MediaActionTypes.MEDIA_PLAY_REQUEST : MediaActionTypes.MEDIA_PAUSE_REQUEST,
                    })}>
                        {paused ? <PlayIcon aria-hidden="true" /> : <PauseIcon aria-hidden="true" />}
                        {paused ? "Play" : "Pause"}
                    </DropdownMenuItem>
                    <DropdownMenuItem data-card-menu-item="" className="focus:bg-transparent" onSelect={() => stats.onOpenChange(!stats.open)}>
                        <GlassesIcon aria-hidden="true" />
                        {stats.open ? "Hide stats for nerds" : "Stats for nerds"}
                    </DropdownMenuItem>
                </DropdownMenuGroup>
            </DropdownMenuContent>
        </DropdownMenu>
    );
}
