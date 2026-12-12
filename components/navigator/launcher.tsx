"use client";

import { NavigatorMark } from "@/components/navigator-mark";
import { Button } from "@/components/ui/button";
import { Kbd, KbdGroup } from "./focus-ui/kbd";
import "./launcher.css";
import { useNavigatorShortcut } from "@/hooks/use-navigator-shortcut";

/** The launcher can render without the chat SDK, Markdown or motion runtime. */
export function NavigatorLauncher({ onClick, onIntent, busy = false, expanded = false }: {
    onClick: () => void;
    onIntent?: () => void;
    busy?: boolean;
    expanded?: boolean;
}) {
    const shortcut = useNavigatorShortcut();
    return <Button
        data-navigator-launcher=""
        aria-expanded={expanded}
        aria-busy={busy || undefined}
        aria-keyshortcuts="Meta+K Control+K"
        className="h-9 rounded-full border border-border/60 focus-visible:border-ring dark:border-white/8 dark:focus-visible:border-ring backdrop-blur-sm bg-popover/85 dark:bg-popover/75 px-3.5 shadow-xl shadow-primary/7 dark:shadow-primary/6 hover:bg-muted/75! transition-[color,background-color,border-color,box-shadow,transform]"
        // Ask Navigator fades this variable; the blurred pill applies it itself.
        style={{ opacity: "var(--navigator-launcher-opacity, 1)" }}
        onClick={onClick} onPointerEnter={onIntent} onFocus={onIntent}
        type="button" variant="outline"
    >
        <NavigatorMark className="size-4 text-muted-foreground" />
        <span>Ask Navigator</span>
        <KbdGroup className="ml-1 hidden sm:inline-flex">{shortcut.map(key => <Kbd key={key}>{key}</Kbd>)}</KbdGroup>
    </Button>;
}
