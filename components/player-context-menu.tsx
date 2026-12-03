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
    DropdownMenuSeparator,
    DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { useSetMediaPlayerMenuOpen } from "@/components/ui/media-player";
import playerSettingsStyles from "@/components/player-settings-menu.module.css";

// Text fields keep their own editing menu.
const nativeMenuTargets = 'input, textarea, select, [contenteditable]:not([contenteditable="false"])';

type ContextMenuPosition = { x: number; y: number; id: number };

/** Replaces the browser/WebView context menu over the player with Navigator's
 * own. Touch long-presses stay with the player's hold-to-speed gesture. */
export function PlayerContextMenu({ stats }: {
    stats: { open: boolean; onOpenChange(_open: boolean): void };
}) {
    const anchorRef = useRef<HTMLSpanElement>(null);
    const nextId = useRef(0);
    const [root, setRoot] = useState<HTMLElement | null>(null);
    const [position, setPosition] = useState<ContextMenuPosition | null>(null);
    const setMenuOpen = useSetMediaPlayerMenuOpen();
    const dispatch = useMediaDispatch();
    const paused = useMediaSelector(state => state.mediaPaused ?? true);

    const open = position !== null;
    useEffect(() => {
        setMenuOpen(open);
        return () => { if (open) setMenuOpen(false); };
    }, [open, setMenuOpen]);

    useEffect(() => {
        const player = anchorRef.current?.closest<HTMLElement>('[data-slot="media-player"]') ?? null;
        setRoot(player);
        if (!player) return;
        let lastPointerType = "mouse";
        const pointerDown = (event: PointerEvent) => { lastPointerType = event.pointerType; };
        const keyDown = () => { lastPointerType = ""; };
        const contextMenu = (event: MouseEvent) => {
            const eventPointerType = "pointerType" in event && typeof event.pointerType === "string"
                ? event.pointerType : null;
            const activePointerType = eventPointerType !== null
                ? eventPointerType || (event.button === 2 || event.ctrlKey ? lastPointerType : "")
                : lastPointerType;
            if (event.defaultPrevented || activePointerType === "touch" || activePointerType === "pen") return;
            if (event.target instanceof Element && event.target.closest(nativeMenuTargets)) return;
            event.preventDefault();
            const bounds = player.getBoundingClientRect();
            const keyboardTriggered = event.clientX === 0 && event.clientY === 0 && event.button !== 2 && !event.ctrlKey;
            const x = keyboardTriggered ? Math.round(bounds.width / 2) : event.clientX - bounds.left;
            const y = keyboardTriggered ? Math.round(bounds.height / 2) : event.clientY - bounds.top;
            setPosition({ x, y, id: ++nextId.current });
        };
        player.addEventListener("pointerdown", pointerDown, true);
        player.addEventListener("keydown", keyDown, true);
        player.addEventListener("contextmenu", contextMenu);
        return () => {
            player.removeEventListener("pointerdown", pointerDown, true);
            player.removeEventListener("keydown", keyDown, true);
            player.removeEventListener("contextmenu", contextMenu);
        };
    }, []);

    return (
        <DropdownMenu modal={false} open={open} onOpenChange={next => { if (!next) setPosition(null); }}>
            <DropdownMenuTrigger asChild>
                <span ref={anchorRef} aria-hidden="true" tabIndex={-1} data-player-context-anchor=""
                    className="pointer-events-none absolute size-0"
                    style={{ left: position?.x ?? 0, top: position?.y ?? 0 }} />
            </DropdownMenuTrigger>
            <DropdownMenuContent key={position?.id ?? 0} data-player-native-glass="" align="start" side="bottom" sideOffset={2}
                collisionPadding={12} container={root} aria-label="Player actions"
                className={playerSettingsStyles.settingsMenu}
                onCloseAutoFocus={event => { event.preventDefault(); root?.focus({ preventScroll: true }); }}>
                <DropdownMenuLabel className="sr-only">Player actions</DropdownMenuLabel>
                <DropdownMenuGroup>
                    <DropdownMenuItem onSelect={() => dispatch({
                        type: paused ? MediaActionTypes.MEDIA_PLAY_REQUEST : MediaActionTypes.MEDIA_PAUSE_REQUEST,
                    })}>
                        {paused ? "Play" : "Pause"}
                        {paused
                            ? <PlayIcon aria-hidden="true" strokeWidth={1.75} className="ms-auto size-4 shrink-0 text-muted-foreground" />
                            : <PauseIcon aria-hidden="true" strokeWidth={1.75} className="ms-auto size-4 shrink-0 text-muted-foreground" />}
                    </DropdownMenuItem>
                    <DropdownMenuSeparator />
                    <DropdownMenuItem onSelect={() => stats.onOpenChange(!stats.open)}>
                        {stats.open ? "Hide stats for nerds" : "Stats for nerds"}
                        <GlassesIcon aria-hidden="true" strokeWidth={1.75} className="ms-auto size-4 shrink-0 text-muted-foreground" />
                    </DropdownMenuItem>
                </DropdownMenuGroup>
            </DropdownMenuContent>
        </DropdownMenu>
    );
}
