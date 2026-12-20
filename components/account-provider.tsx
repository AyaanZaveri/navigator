"use client";

import { Suspense, useCallback, useEffect, useMemo, useRef, useState, type ReactNode, type RefObject } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { Check } from "lucide-react";
import { AccountContext } from "@/contexts/account-context";
import { LoginForm } from "@/components/login-form";
import { NuvioLoginForm } from "@/components/nuvio-login-form";
import { JellyfinLoginForm } from "@/components/jellyfin-login-form";
import { ProviderLogo } from "@/components/provider-logo";
import SegmentedControl from "@/components/arc/segmented-control/segmented-control";
import { Drawer, DrawerContent, DrawerDescription, DrawerHeader, DrawerTitle } from "@/components/account-ui/drawer";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/account-ui/dialog";
import styles from "@/components/account-ui/surface.module.css";
import { isTitlePath } from "@/lib/guest-access";

function SignInQuery({ requestSignIn }: { requestSignIn: () => void }) {
    const params = useSearchParams();
    const requested = params.get("signIn") === "1";
    useEffect(() => {
        if (!requested) return;
        requestSignIn();
        const url = new URL(window.location.href);
        url.searchParams.delete("signIn");
        window.history.replaceState(null, "", `${url.pathname}${url.search}${url.hash}`);
    }, [requested, requestSignIn]);
    return null;
}

// Same breakpoint and presentation switch as Portalhop's AuthDialog.
function useIsMobile() {
    const [isMobile, setIsMobile] = useState(false);
    useEffect(() => {
        const query = window.matchMedia("(max-width: 639px)");
        const update = () => setIsMobile(query.matches);
        update();
        query.addEventListener("change", update);
        return () => query.removeEventListener("change", update);
    }, []);
    return isMobile;
}

export type SignInProvider = "stremio" | "nuvio" | "jellyfin";

const PROVIDER_LABELS: Record<SignInProvider, string> = { stremio: "Stremio", nuvio: "Nuvio", jellyfin: "Jellyfin" };
const SIGN_IN_PROVIDERS = ["stremio", "nuvio", "jellyfin"] as const satisfies readonly SignInProvider[];

// Each service works on its own, and any mix can stay signed in at once. Navigator merges what they hold.
const SIGN_IN_DESCRIPTION = "Use Stremio, Nuvio, Jellyfin or any mix of them. Navigator combines them and keeps your progress in sync on each one.";
// Jellyfin plays the user's own files and keeps progress like the other services.
const JELLYFIN_DESCRIPTION = "Sign in to your Jellyfin server to play your own movies and shows and keep your progress in sync.";

/** The account surface: a dialog on wider screens and a drawer on phones. Sign-in and
 * other server connections, such as Seerr, share it so they look and move the same. */
export function AccountSheet({ open, onOpenChange, title, description, finalFocus, children }: {
    open: boolean;
    onOpenChange: (_open: boolean) => void;
    title: ReactNode;
    description: ReactNode;
    finalFocus: RefObject<HTMLElement | null>;
    children: ReactNode;
}) {
    const isMobile = useIsMobile();
    return isMobile ? (
        <Drawer open={open} onOpenChange={onOpenChange} showSwipeHandle>
            <DrawerContent className={`${styles.surface} [--drawer-inset:0.5rem] after:hidden`} finalFocus={finalFocus}>
                <DrawerHeader className="p-6 pb-0">
                    <DrawerTitle>{title}</DrawerTitle>
                    <DrawerDescription>{description}</DrawerDescription>
                </DrawerHeader>
                <div className="min-h-0 overflow-y-auto overscroll-contain p-6 pb-4">
                    {children}
                </div>
            </DrawerContent>
        </Drawer>
    ) : (
        <Dialog open={open} onOpenChange={onOpenChange}>
            <DialogContent className={`${styles.surface} max-h-[calc(100dvh-2rem)] overflow-y-auto overscroll-contain gap-6 p-6 sm:max-w-[440px]`} finalFocus={finalFocus}>
                <DialogHeader className="pr-8">
                    <DialogTitle>{title}</DialogTitle>
                    <DialogDescription>{description}</DialogDescription>
                </DialogHeader>
                {children}
            </DialogContent>
        </Dialog>
    );
}

/** The sign-in sheet. The first sign-in and adding a second account both use it. */
export function SignInSheet({ open, onOpenChange, provider, onProviderChange, providers = SIGN_IN_PROVIDERS, signedIn = [], localNetwork = false, finalFocus, onSuccess }: {
    open: boolean;
    onOpenChange: (_open: boolean) => void;
    provider: SignInProvider;
    onProviderChange: (_provider: SignInProvider) => void;
    /** The services to offer. Each one can be the only sign-in. */
    providers?: readonly SignInProvider[];
    /** True in the desktop app, where a Jellyfin server can use a home network address. */
    localNetwork?: boolean;
    /** Services that are already signed in. They stay visible with a check but can't be chosen. */
    signedIn?: readonly SignInProvider[];
    finalFocus: RefObject<HTMLElement | null>;
    onSuccess: () => void;
}) {
    const description = provider === "jellyfin" ? JELLYFIN_DESCRIPTION : SIGN_IN_DESCRIPTION;
    const choice = <div className="flex flex-col gap-5">
        <SegmentedControl label="Account type" value={provider} fill
            options={providers.map(value => {
                const done = signedIn.includes(value);
                return {
                    value, label: PROVIDER_LABELS[value], icon: <ProviderLogo provider={value} />, disabled: done,
                    accessory: done ? <><Check className="size-4" strokeWidth={2} absoluteStrokeWidth aria-hidden="true" /><span className="sr-only">, signed in</span></> : undefined,
                };
            })}
            onValueChange={next => { const match = providers.find(value => value === next); if (match) onProviderChange(match); }} />
        {provider === "jellyfin" ? <JellyfinLoginForm localNetwork={localNetwork} onSuccess={onSuccess} />
            : provider === "nuvio" ? <NuvioLoginForm onSuccess={onSuccess} /> : <LoginForm onSuccess={onSuccess} />}
    </div>;

    return <AccountSheet open={open} onOpenChange={onOpenChange} title="Sign in" description={description} finalFocus={finalFocus}>
        {choice}
    </AccountSheet>;
}

/** Guests who open a title, series or person page see the sign-in sheet
 * instead. Modified clicks open a new tab, where the proxy shows the same
 * sheet on Home. */
function SignInForTitles({ requestSignIn }: { requestSignIn: () => void }) {
    useEffect(() => {
        const onClick = (event: MouseEvent) => {
            if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
            const link = event.target instanceof Element ? event.target.closest("a[href]") : null;
            if (!(link instanceof HTMLAnchorElement) || (link.target && link.target !== "_self") || link.hasAttribute("download")) return;
            const url = new URL(link.href, window.location.href);
            if (url.origin !== window.location.origin || !isTitlePath(url.pathname)) return;
            // Capture on the document runs before Next.js Link handles the click.
            event.preventDefault();
            event.stopPropagation();
            requestSignIn();
        };
        document.addEventListener("click", onClick, true);
        return () => document.removeEventListener("click", onClick, true);
    }, [requestSignIn]);
    return null;
}

export function AccountProvider({ authenticated, localNetwork = false, guestTitles = true, children }: {
    authenticated: boolean;
    /** True in the desktop app, where a Jellyfin server can use a home network address. */
    localNetwork?: boolean;
    /** Whether guests may open title, series and person pages. */
    guestTitles?: boolean;
    children: ReactNode;
}) {
    const router = useRouter();
    const [open, setOpen] = useState(false);
    const [provider, setProvider] = useState<SignInProvider>("stremio");
    const returnFocus = useRef<HTMLElement | null>(null);
    const requestSignIn = useCallback(() => {
        returnFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        setOpen(true);
    }, []);
    const gated = !authenticated && !guestTitles;
    const requiresSignIn = useCallback((path: string) => gated && isTitlePath(new URL(path, "http://navigator.local").pathname), [gated]);
    const value = useMemo(() => ({ authenticated, requestSignIn, requiresSignIn }), [authenticated, requestSignIn, requiresSignIn]);

    return (
        <AccountContext.Provider value={value}>
            {children}
            {!authenticated && <>
                <Suspense fallback={null}><SignInQuery requestSignIn={requestSignIn} /></Suspense>
                {gated && <SignInForTitles requestSignIn={requestSignIn} />}
                <SignInSheet open={open} onOpenChange={setOpen} provider={provider} onProviderChange={setProvider}
                    localNetwork={localNetwork} finalFocus={returnFocus} onSuccess={() => { setOpen(false); router.refresh(); }} />
            </>}
        </AccountContext.Provider>
    );
}
