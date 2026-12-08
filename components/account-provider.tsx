"use client";

import { Suspense, useCallback, useEffect, useMemo, useRef, useState, type ReactNode, type RefObject } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { Check } from "lucide-react";
import { AccountContext } from "@/contexts/account-context";
import { LoginForm } from "@/components/login-form";
import { NuvioLoginForm } from "@/components/nuvio-login-form";
import { ProviderLogo } from "@/components/provider-logo";
import SegmentedControl from "@/components/arc/segmented-control/segmented-control";
import { Drawer, DrawerContent, DrawerDescription, DrawerHeader, DrawerTitle } from "@/components/account-ui/drawer";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/account-ui/dialog";
import styles from "@/components/account-ui/surface.module.css";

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

export type SignInProvider = "stremio" | "nuvio";

const PROVIDER_LABELS: Record<SignInProvider, string> = { stremio: "Stremio", nuvio: "Nuvio" };

// Both services can stay signed in at once. Navigator merges what they hold.
const SIGN_IN_DESCRIPTION = "Use Stremio, Nuvio or both. Navigator combines their libraries and keeps your progress in sync.";

/** The one sign-in surface: a dialog on wider screens and a drawer on phones.
 * The first sign-in and adding a second account both use it. */
export function SignInSheet({ open, onOpenChange, provider, onProviderChange, signedIn = [], finalFocus, onSuccess }: {
    open: boolean;
    onOpenChange: (_open: boolean) => void;
    provider: SignInProvider;
    onProviderChange: (_provider: SignInProvider) => void;
    /** Services that are already signed in. They stay visible with a check but can't be chosen. */
    signedIn?: readonly SignInProvider[];
    finalFocus: RefObject<HTMLElement | null>;
    onSuccess: () => void;
}) {
    const isMobile = useIsMobile();
    const choice = <div className="flex flex-col gap-5">
        <SegmentedControl label="Account type" value={provider} fill
            options={(["stremio", "nuvio"] as const).map(value => {
                const done = signedIn.includes(value);
                return {
                    value, label: PROVIDER_LABELS[value], icon: <ProviderLogo provider={value} />, disabled: done,
                    accessory: done ? <><Check className="size-4" strokeWidth={2} absoluteStrokeWidth aria-hidden="true" /><span className="sr-only">, signed in</span></> : undefined,
                };
            })}
            onValueChange={next => { if (next === "stremio" || next === "nuvio") onProviderChange(next); }} />
        {provider === "nuvio" ? <NuvioLoginForm onSuccess={onSuccess} /> : <LoginForm onSuccess={onSuccess} />}
    </div>;

    return isMobile ? (
        <Drawer open={open} onOpenChange={onOpenChange} showSwipeHandle>
            <DrawerContent className={`${styles.surface} [--drawer-inset:0.5rem] after:hidden`} finalFocus={finalFocus}>
                <DrawerHeader className="p-6 pb-0">
                    <DrawerTitle>Sign in</DrawerTitle>
                    <DrawerDescription>{SIGN_IN_DESCRIPTION}</DrawerDescription>
                </DrawerHeader>
                <div className="min-h-0 overflow-y-auto overscroll-contain p-6 pb-4">
                    {choice}
                </div>
            </DrawerContent>
        </Drawer>
    ) : (
        <Dialog open={open} onOpenChange={onOpenChange}>
            <DialogContent className={`${styles.surface} max-h-[calc(100dvh-2rem)] overflow-y-auto overscroll-contain gap-6 p-6 sm:max-w-[440px]`} finalFocus={finalFocus}>
                <DialogHeader className="pr-8">
                    <DialogTitle>Sign in</DialogTitle>
                    <DialogDescription>{SIGN_IN_DESCRIPTION}</DialogDescription>
                </DialogHeader>
                {choice}
            </DialogContent>
        </Dialog>
    );
}

export function AccountProvider({ authenticated, children }: { authenticated: boolean; children: ReactNode }) {
    const router = useRouter();
    const [open, setOpen] = useState(false);
    const [provider, setProvider] = useState<SignInProvider>("stremio");
    const returnFocus = useRef<HTMLElement | null>(null);
    const requestSignIn = useCallback(() => {
        returnFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        setOpen(true);
    }, []);
    const value = useMemo(() => ({ authenticated, requestSignIn }), [authenticated, requestSignIn]);

    return (
        <AccountContext.Provider value={value}>
            {children}
            {!authenticated && <>
                <Suspense fallback={null}><SignInQuery requestSignIn={requestSignIn} /></Suspense>
                <SignInSheet open={open} onOpenChange={setOpen} provider={provider} onProviderChange={setProvider}
                    finalFocus={returnFocus} onSuccess={() => { setOpen(false); router.refresh(); }} />
            </>}
        </AccountContext.Provider>
    );
}
