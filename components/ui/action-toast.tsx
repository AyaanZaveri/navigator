"use client";

import { X } from "lucide-react";
import Image from "next/image";
import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
import floatingSurface from "@/components/arc/floating-surface.module.css";

export type ActionToastAction = {
    label: ReactNode;
    onClick?: () => void;
    /** Opens in a new tab. */
    href?: string;
    /** A third-party mark shown before the label. */
    icon?: string;
};

// Compact buttons sized to the 13px description, so they don't outweigh the message.
const actionClass = "h-8 gap-1.5 rounded-[10px] px-2.5 text-[0.8125rem] has-[[data-icon=inline-start]]:ps-2";

function ActionButton({ action, variant }: { action: ActionToastAction; variant: "default" | "ghost" }) {
    const content = <>
        {action.icon && <Image src={action.icon} width={14} height={14} className="size-3.5 shrink-0 object-contain" alt="" unoptimized data-icon="inline-start" />}
        {action.label}
    </>;
    return action.href
        ? <Button asChild variant={variant} className={actionClass}>
            <a draggable={false} href={action.href} target="_blank" rel="noreferrer" onClick={action.onClick}>{content}</a>
        </Button>
        : <Button type="button" variant={variant} className={actionClass} onClick={action.onClick}>{content}</Button>;
}

/**
 * A toast with a message and actions under it, for prompts rendered with
 * `toast.custom`. Actions sit under the text so a long label never squeezes
 * the message into a narrow column. The primary action is solid, and the
 * secondary one is a ghost button that reads as the fallback.
 */
export function ActionToast({ title, description, primary, secondary, onClose, overPlayer }: {
    title: ReactNode;
    description: ReactNode;
    primary: ActionToastAction;
    secondary?: ActionToastAction;
    onClose: () => void;
    /** Backdrop blur can't see the playing video, so sample it like the player's menus. */
    overPlayer?: boolean;
}) {
    return (
        <div role="status" data-player-glass={overPlayer ? "" : undefined} className={`${floatingSurface.surface} relative flex w-[min(356px,calc(100vw-2rem))] flex-col items-start gap-3 rounded-2xl border border-border p-4 text-popover-foreground shadow-lg`}>
            <div className="flex flex-col gap-1">
                <p className="pe-8 text-sm font-medium leading-[1.4] tracking-[var(--tracking-body)]">{title}</p>
                <p className="text-[0.8125rem] leading-normal text-muted-foreground">{description}</p>
            </div>
            <div className="flex flex-wrap gap-2">
                <ActionButton action={primary} variant="default" />
                {secondary && <ActionButton action={secondary} variant="ghost" />}
            </div>
            <Button type="button" variant="ghost" size="icon-sm" aria-label="Close" onClick={onClose} className="absolute end-2 top-2 text-muted-foreground">
                <X aria-hidden="true" />
            </Button>
        </div>
    );
}
