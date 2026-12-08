"use client";

import Image from "next/image";
import { useState } from "react";
import { ActionToast } from "@/components/ui/action-toast";
import { CORS_EXTENSION_NAME, CORS_EXTENSION_OFF_ICON, type CorsExtensionStore } from "@/lib/media/cors-extension";

/**
 * Shown when browser playback has video but the browser can't decode the
 * audio. The extension is the main action, because it plays at full speed;
 * the proxy is the fallback. After the store opens, the main action becomes
 * "Try again" for people who turn it on before playback notices.
 */
export function SilentAudioToast({ store, onRetry, onEnableProxy, onClose }: {
    store?: CorsExtensionStore;
    onRetry: () => void;
    onEnableProxy: () => void;
    onClose: () => void;
}) {
    const [storeOpened, setStoreOpened] = useState(false);
    const title = "This browser can’t play the audio";
    if (!store) return <ActionToast title={title} description="Enable the in-house proxy to play it"
        primary={{ label: "Enable proxy", onClick: onEnableProxy }} onClose={onClose} />;
    const extension = <><Image src={CORS_EXTENSION_OFF_ICON} width={12} height={12} alt="" unoptimized
        className="me-1 inline-block size-3 rounded-[2px] align-[-0.0625rem]" />{CORS_EXTENSION_NAME}</>;
    // The page can't tell "installed but off" from "not installed", so the
    // first message covers both. Playback restarts by itself once it's on.
    return <ActionToast title={title}
        description={storeOpened
            ? <>Turn on {extension} from your toolbar to play the audio</>
            : <>Turn on {extension} from your toolbar, or add the free extension</>}
        primary={storeOpened
            ? { label: "Try again", onClick: onRetry }
            : { label: `Add to ${store.browser}`, href: store.url, icon: store.icon, onClick: () => setStoreOpened(true) }}
        secondary={{ label: "Use proxy instead", onClick: onEnableProxy }}
        onClose={onClose} />;
}
