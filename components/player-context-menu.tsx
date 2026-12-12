"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import { CirclePlayIcon, CopyIcon, ExternalLinkIcon, GlassesIcon, Maximize2Icon, Minimize2Icon, PauseIcon, PictureInPicture2Icon, PictureInPictureIcon, PlayIcon } from "lucide-react";
import { MediaActionTypes, useMediaDispatch, useMediaSelector } from "media-chrome/react/media-store";
import { toast } from "sonner";
import {
    DropdownMenu,
    DropdownMenuContent,
    DropdownMenuGroup,
    DropdownMenuItem,
    DropdownMenuLabel,
    DropdownMenuPortal,
    DropdownMenuSeparator,
    DropdownMenuSub,
    DropdownMenuSubContent,
    DropdownMenuSubTrigger,
    DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { desktopBridge } from "@/lib/desktop/bridge";
import {
    availableExternalPlayers,
    browserPlatform,
    externalPlayerLink,
    externalPlayersById,
    shareableStreamUrl,
    type ExternalPlayer,
    type ExternalPlayerId,
} from "@/lib/media/external-players";
import { useSetMediaPlayerMenuOpen } from "@/components/ui/media-player";
import { useActionMenuHighlight } from "@/components/use-action-menu-highlight";
import glass from "@/components/arc/floating-surface.module.css";
import playerSettingsStyles from "@/components/player-settings-menu.module.css";

// Text fields keep their own editing menu.
const nativeMenuTargets = 'input, textarea, select, [contenteditable]:not([contenteditable="false"])';

type ContextMenuPosition = { x: number; y: number; id: number };

/** Replaces the browser/WebView context menu over the player with Navigator's
 * own. Touch long-presses stay with the player's hold-to-speed gesture. */
export function PlayerContextMenu({ stats, pip = false, streamUrl, externalPlayers }: {
    stats: { open: boolean; onOpenChange(_open: boolean): void };
    /** Offer Picture in picture only where the control bar does. */
    pip?: boolean;
    /** The source address to copy or hand to another player. */
    streamUrl?: string | null;
    /** Workbench only: show these players and report a choice instead of opening it. */
    externalPlayers?: { ids: readonly ExternalPlayerId[]; onOpen(_player: ExternalPlayer): void };
}) {
    const anchorRef = useRef<HTMLSpanElement>(null);
    const nextId = useRef(0);
    const [root, setRoot] = useState<HTMLElement | null>(null);
    const [position, setPosition] = useState<ContextMenuPosition | null>(null);
    const setMenuOpen = useSetMediaPlayerMenuOpen();
    const dispatch = useMediaDispatch();
    const paused = useMediaSelector(state => state.mediaPaused ?? true);
    const fullscreen = useMediaSelector(state => state.mediaIsFullscreen ?? false);
    const inPip = useMediaSelector(state => state.mediaIsPip ?? false);
    const pipUnavailable = useMediaSelector(state => Boolean(state.mediaPipUnavailable));
    const { groupProps, highlightElement, resetHighlight } = useActionMenuHighlight();
    const playerMenu = useActionMenuHighlight();
    const open = position !== null;
    // The menu opens only on the client, so it can read the browser while open.
    const environment = useMemo(() => {
        if (!open) return null;
        const platform = browserPlatform(navigator);
        const players = externalPlayers ? externalPlayersById(externalPlayers.ids) : availableExternalPlayers(desktopBridge(), platform);
        return { platform, players, shareUrl: shareableStreamUrl(streamUrl, location.href) };
    }, [open, streamUrl, externalPlayers]);
    const shareUrl = environment?.shareUrl ?? null;

    const copyStreamUrl = async () => {
        if (!shareUrl) return;
        try {
            await navigator.clipboard.writeText(shareUrl);
            toast.success("Stream link copied");
        } catch {
            toast.error("Could not copy stream link");
        }
    };
    const openExternal = (player: ExternalPlayer) => {
        if (!shareUrl || !environment) return;
        const bridge = desktopBridge();
        if (externalPlayers) {
            externalPlayers.onOpen(player);
        } else if (bridge) {
            bridge.send({ type: "open-external", player: player.id, url: shareUrl });
        } else {
            const link = externalPlayerLink(player.id, shareUrl, environment.platform);
            if (!link) return;
            window.location.assign(link);
        }
        // Two players would play the same audio at once.
        dispatch({ type: MediaActionTypes.MEDIA_PAUSE_REQUEST });
    };

    const togglePip = () => {
        const video = root?.querySelector("video");
        dispatch({ type: inPip ? MediaActionTypes.MEDIA_EXIT_PIP_REQUEST : MediaActionTypes.MEDIA_ENTER_PIP_REQUEST });
        if (!video) return;
        void (inPip ? document.exitPictureInPicture() : video.requestPictureInPicture()).catch(() => { /* The browser refused. The toolbar button reports the same case. */ });
    };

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
        <DropdownMenu modal={false} open={open} onOpenChange={next => { if (!next) { setPosition(null); resetHighlight(); } }}>
            <DropdownMenuTrigger asChild>
                <span ref={anchorRef} aria-hidden="true" tabIndex={-1} data-player-context-anchor=""
                    className="pointer-events-none absolute size-0"
                    style={{ left: position?.x ?? 0, top: position?.y ?? 0 }} />
            </DropdownMenuTrigger>
            {/* Both menus are positioned so they clip the window-sized sampled glass
                canvas the Windows app adds. Unpositioned, it escaped and covered the window. */}
            <DropdownMenuContent key={position?.id ?? 0} data-player-native-glass="" align="start" side="bottom" sideOffset={2}
                collisionPadding={12} container={root} aria-label="Player actions"
                className={`relative w-56 ${glass.surface} ${playerSettingsStyles.settingsMenu}`}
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
                    <DropdownMenuItem data-card-menu-item="" className="focus:bg-transparent" onSelect={() => dispatch({
                        type: fullscreen ? MediaActionTypes.MEDIA_EXIT_FULLSCREEN_REQUEST : MediaActionTypes.MEDIA_ENTER_FULLSCREEN_REQUEST,
                    })}>
                        {fullscreen ? <Minimize2Icon aria-hidden="true" /> : <Maximize2Icon aria-hidden="true" />}
                        {fullscreen ? "Exit fullscreen" : "Fullscreen"}
                    </DropdownMenuItem>
                    {pip && <DropdownMenuItem data-card-menu-item="" className="focus:bg-transparent" disabled={pipUnavailable} onSelect={togglePip}>
                        {inPip ? <PictureInPicture2Icon aria-hidden="true" /> : <PictureInPictureIcon aria-hidden="true" />}
                        {inPip ? "Exit picture in picture" : "Picture in picture"}
                    </DropdownMenuItem>}
                    <DropdownMenuItem data-card-menu-item="" className="focus:bg-transparent" onSelect={() => stats.onOpenChange(!stats.open)}>
                        <GlassesIcon aria-hidden="true" />
                        {stats.open ? "Hide stats for nerds" : "Stats for nerds"}
                    </DropdownMenuItem>
                    {shareUrl && <>
                        <DropdownMenuSeparator />
                        <DropdownMenuItem data-card-menu-item="" className="focus:bg-transparent" onSelect={() => void copyStreamUrl()}>
                            <CopyIcon aria-hidden="true" />
                            Copy stream link
                        </DropdownMenuItem>
                        {environment && environment.players.length > 0 && <DropdownMenuSub onOpenChange={next => { if (!next) playerMenu.resetHighlight(); }}>
                            <DropdownMenuSubTrigger data-card-menu-item=""
                                className="gap-2 focus:bg-transparent data-[state=open]:bg-transparent [&_svg]:shrink-0 [&_svg:not([class*='size-'])]:size-4 [&_svg:not([class*='text-'])]:text-muted-foreground">
                                <ExternalLinkIcon aria-hidden="true" />
                                Open in external player
                            </DropdownMenuSubTrigger>
                            <DropdownMenuPortal container={root}>
                                <DropdownMenuSubContent data-player-native-glass="" sideOffset={6} collisionPadding={12} aria-label="Open in external player"
                                    className={`relative min-w-44 ${glass.surface} ${playerSettingsStyles.settingsMenu}`}>
                                    <DropdownMenuGroup {...playerMenu.groupProps}>
                                        {playerMenu.highlightElement}
                                        {environment.players.map(player => (
                                            <DropdownMenuItem key={player.id} data-card-menu-item="" className="focus:bg-transparent" onSelect={() => openExternal(player)}>
                                                <ExternalPlayerLogo player={player} />
                                                {player.name}
                                            </DropdownMenuItem>
                                        ))}
                                    </DropdownMenuGroup>
                                </DropdownMenuSubContent>
                            </DropdownMenuPortal>
                        </DropdownMenuSub>}
                    </>}
                </DropdownMenuGroup>
            </DropdownMenuContent>
        </DropdownMenu>
    );
}

function ExternalPlayerLogo({ player }: { player: ExternalPlayer }) {
    if (!player.logo) return <CirclePlayIcon aria-hidden="true" />;
    // eslint-disable-next-line @next/next/no-img-element
    return <img src={player.logo} alt="" width={16} height={16} draggable={false} decoding="async" className="size-4 shrink-0 object-contain" />;
}
