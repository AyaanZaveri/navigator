"use client";

import { X } from "lucide-react";
import Image from "next/image";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import floatingSurface from "@/components/arc/floating-surface.module.css";
import { CORS_EXTENSION_NAME, type CorsExtensionStore } from "@/lib/media/cors-extension";

/**
 * Shown when browser playback has video but the browser can't decode the
 * audio. The extension is the main action, because it plays at full speed;
 * the proxy is the fallback. After the store opens, the main action becomes
 * "Try again" so people can resume once the extension is on.
 */
export function SilentAudioToast({ store, onRetry, onEnableProxy, onClose }: {
    store?: CorsExtensionStore;
    onRetry: () => void;
    onEnableProxy: () => void;
    onClose: () => void;
}) {
    const [storeOpened, setStoreOpened] = useState(false);
    const message = !store ? "Enable the in-house proxy to play it."
        : storeOpened ? `Turn on ${CORS_EXTENSION_NAME} from your toolbar, then try again.`
            : `Add the free ${CORS_EXTENSION_NAME} extension to play it.`;
    return (
        <div role="status" className={`${floatingSurface.surface} relative flex w-[min(356px,calc(100vw-2rem))] flex-col items-start gap-3 rounded-2xl border border-border p-4 text-popover-foreground shadow-lg`}>
            <div className="flex flex-col gap-1">
                <p className="pe-8 text-sm font-medium leading-[1.4] tracking-[var(--tracking-body)]">This browser can’t play the audio</p>
                <p className="text-[0.8125rem] leading-normal text-muted-foreground">{message}</p>
            </div>
            <div className="flex flex-wrap gap-2">
                {store && !storeOpened && <Button asChild size="sm">
                    <a draggable={false} href={store.url} target="_blank" rel="noreferrer" onClick={() => setStoreOpened(true)}>
                        <Image src={store.icon} width={16} height={16} className="size-4 shrink-0 object-contain" alt="" unoptimized data-icon="inline-start" />
                        Add to {store.browser}
                    </a>
                </Button>}
                {store && storeOpened && <Button type="button" size="sm" onClick={onRetry}>Try again</Button>}
                <Button type="button" size="sm" variant={store ? "ghost" : "default"} onClick={onEnableProxy}>
                    {store ? "Use proxy instead" : "Enable proxy"}
                </Button>
            </div>
            <Button type="button" variant="ghost" size="icon-sm" aria-label="Close" onClick={onClose} className="absolute end-2 top-2 text-muted-foreground">
                <X aria-hidden="true" />
            </Button>
        </div>
    );
}
