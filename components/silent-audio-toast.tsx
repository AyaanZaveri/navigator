"use client";

import { useState } from "react";
import { AllowCorsIcon } from "@/components/icons/allow-cors";
import { ActionToast } from "@/components/ui/action-toast";
import { CORS_EXTENSION_NAME, type CorsExtensionStore } from "@/lib/media/cors-extension";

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
        primary={{ label: "Enable proxy", onClick: onEnableProxy }} onClose={onClose} overPlayer />;
    // The toolbar mark, in the text color and at cap height on the baseline,
    // so people know what to look for. A space on each side keeps it a word.
    const extension = <span className="whitespace-nowrap">
        <AllowCorsIcon className="inline-block h-[0.7em] w-[0.63em] align-baseline" /> {CORS_EXTENSION_NAME}
    </span>;
    // The page can't tell "installed but off" from "not installed", so the
    // first message covers both. Playback restarts by itself once it's on.
    return <ActionToast title={title}
        description={storeOpened
            ? <>Turn on {extension} from your toolbar to play the audio</>
            : <>Add the free {extension} extension and turn it on from your toolbar</>}
        primary={storeOpened
            ? { label: "Try again", onClick: onRetry }
            : { label: `Add to ${store.browser}`, href: store.url, icon: store.icon, onClick: () => setStoreOpened(true) }}
        secondary={{ label: "Use proxy instead", onClick: onEnableProxy }}
        onClose={onClose} overPlayer />;
}
