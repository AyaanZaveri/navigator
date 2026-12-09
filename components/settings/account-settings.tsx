"use client";

import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type FormEvent, type KeyboardEvent, type ReactNode, type RefObject } from "react";
import { useRouter } from "next/navigation";
import { REGEXP_ONLY_DIGITS } from "input-otp";
import { useReducedMotion } from "motion/react";
import { Lock } from "lucide-react";
import { toast } from "sonner";
import { getAccountsOverview, signOutAccount, switchProfile, type AccountOverview } from "@/app/actions/accounts";
import { LoadingPlaceholder } from "@/components/ui/loading-placeholder";
import { Button } from "@/components/ui/button";
import { InputOTP, InputOTPGroup, InputOTPSlot } from "@/components/ui/input-otp";
import { Label } from "@/components/account-ui/label";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/account-ui/dialog";
import { SignInSheet, type SignInProvider } from "@/components/account-provider";
import { disconnectJellyfin, getJellyfinStatus, type JellyfinStatus } from "@/app/actions/jellyfin";
import { ProviderLogo } from "@/components/provider-logo";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { useStreamQueries } from "@/components/stream-query-provider";
import { useAccountAccess } from "@/contexts/account-context";
import surface from "@/components/account-ui/surface.module.css";
import css from "./account-settings.module.css";
import styles from "@/app/(main)/settings/settings.module.css";
import type { AccountProfile, SyncProvider } from "@/lib/server/sync/types";

const PROVIDERS = ["stremio", "nuvio"] as const satisfies readonly SyncProvider[];
const SIGN_IN_PROVIDERS = [...PROVIDERS, "jellyfin"] as const satisfies readonly SignInProvider[];
const PROVIDER_NAMES: Record<SyncProvider, string> = { stremio: "Stremio", nuvio: "Nuvio" };
const SERVICE_NAMES: Record<SignInProvider, string> = { ...PROVIDER_NAMES, jellyfin: "Jellyfin" };

type PinRequest = { provider: SyncProvider; profile: AccountProfile; error: string | null };

/** Returns a 6-digit hex color, or null for anything else from the service. */
function parseHex(value: string | undefined) {
    const match = value?.trim().match(/^#?([0-9a-f]{3}|[0-9a-f]{6})$/i);
    if (!match) return null;
    const hex = match[1].length === 3 ? match[1].replace(/./g, digit => digit + digit) : match[1];
    return `#${hex.toLowerCase()}`;
}

/** Picks black or white text, whichever has more contrast on the fill. */
function readableOn(hex: string) {
    const channel = (offset: number) => {
        const value = parseInt(hex.slice(offset, offset + 2), 16) / 255;
        return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
    };
    const luminance = 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5);
    return (luminance + 0.05) / 0.05 > 1.05 / (luminance + 0.05) ? "#000" : "#fff";
}

function safeImageUrl(value: string | undefined) {
    if (!value) return null;
    try {
        const url = new URL(value);
        return url.protocol === "https:" || url.protocol === "http:" ? url.href : null;
    } catch { return null; }
}

function initialOf(name: string) {
    return Array.from(name.trim())[0]?.toLocaleUpperCase() ?? "?";
}

const AVATAR = "flex size-14 shrink-0 items-center justify-center overflow-hidden rounded-full text-lg font-semibold outline outline-1 -outline-offset-1 outline-[var(--image-outline)]";

function ProfileAvatar({ profile }: { profile: AccountProfile }) {
    const image = safeImageUrl(profile.imageUrl);
    const [failed, setFailed] = useState<string | null>(null);
    if (image && failed !== image) {
        // Service avatars come from arbitrary hosts, so they skip the image optimizer.
        // eslint-disable-next-line @next/next/no-img-element
        return <img src={image} alt="" aria-hidden="true" className={`${AVATAR} object-cover`} draggable={false}
            referrerPolicy="no-referrer" loading="lazy" decoding="async" onError={() => setFailed(image)} />;
    }
    const color = parseHex(profile.color);
    return <span aria-hidden="true" className={`${AVATAR} ${color ? "" : "bg-secondary text-secondary-foreground"}`}
        style={color ? { backgroundColor: color, color: readableOn(color) } : undefined}>
        {initialOf(profile.name)}
    </span>;
}

/** Profile tiles for one choice. Choosing a tile starts a server change,
 * so arrow keys only move focus. Space or Enter chooses the focused tile. */
function ProfilePicker({ provider, labelledBy, describedBy, profiles, pending, busy, onSelect }: {
    provider: SyncProvider;
    labelledBy: string;
    describedBy?: string;
    profiles: AccountProfile[];
    pending: string | null;
    busy: boolean;
    onSelect: (_profile: AccountProfile, _element: HTMLButtonElement) => void;
}) {
    const group = useRef<HTMLDivElement>(null);
    const reducedMotion = useReducedMotion();
    const [focused, setFocused] = useState<string | null>(null);
    const value = profiles.find(profile => profile.active)?.id ?? null;
    const stop = profiles.some(profile => profile.id === focused) ? focused
        : profiles.some(profile => profile.id === value) ? value : profiles[0]?.id;
    const name = PROVIDER_NAMES[provider];

    // The ring glides from the previous profile with a compositor animation, so it stays
    // smooth while the switch refreshes the page. Each avatar renders its own static ring.
    const previous = useRef(value);
    useLayoutEffect(() => {
        const from = previous.current;
        previous.current = value;
        if (reducedMotion || !from || !value || from === value) return;
        const frame = (id: string) => group.current?.querySelector<HTMLElement>(`[data-value="${CSS.escape(id)}"] [data-avatar-frame]`);
        const start = frame(from), end = frame(value);
        const ring = end?.querySelector<HTMLElement>("[data-ring]");
        if (!start || !end || !ring?.animate) return;
        ring.animate([
            { transform: `translate(${start.offsetLeft - end.offsetLeft}px, ${start.offsetTop - end.offsetTop}px)` },
            { transform: "none" },
        ], { duration: 350, easing: "cubic-bezier(0.2, 0, 0, 1)" });
    }, [value, reducedMotion]);

    function onKeyDown(event: KeyboardEvent<HTMLButtonElement>, index: number) {
        const last = profiles.length - 1;
        const target = event.key === "ArrowDown" || event.key === "ArrowRight" ? (index === last ? 0 : index + 1)
            : event.key === "ArrowUp" || event.key === "ArrowLeft" ? (index === 0 ? last : index - 1)
                : event.key === "Home" ? 0 : event.key === "End" ? last : -1;
        if (target < 0 || !profiles[target]) return;
        event.preventDefault();
        group.current?.querySelector<HTMLElement>(`[data-value="${CSS.escape(profiles[target].id)}"]`)?.focus();
    }

    return <div ref={group} role="radiogroup" aria-labelledby={labelledBy} aria-describedby={describedBy} aria-busy={busy || undefined}
        className={css.profiles}
        onBlur={event => { if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setFocused(null); }}>
        {profiles.map((profile, index) => {
            const checked = profile.id === value;
            const isPending = pending === profile.id;
            const status = profile.locked ? `Locked in ${name}` : profile.hasPin ? "PIN required" : null;
            return <button key={profile.id} type="button" role="radio" data-value={profile.id} draggable={false}
                className={css.profile} title={profile.name}
                aria-checked={checked} aria-disabled={profile.locked || undefined} aria-busy={isPending || undefined}
                tabIndex={profile.id === stop ? 0 : -1}
                onFocus={() => setFocused(profile.id)}
                onKeyDown={event => onKeyDown(event, index)}
                onClick={event => { if (!checked && !profile.locked && !busy) onSelect(profile, event.currentTarget); }}>
                <span className={css.avatarFrame} data-avatar-frame>
                    <ProfileAvatar key={profile.imageUrl ?? ""} profile={profile} />
                    {checked && <span className={css.ring} data-ring aria-hidden="true" />}
                    {isPending && <span className={css.pendingRing} aria-hidden="true" />}
                    {status && <span className={css.badge} aria-hidden="true"><Lock className="size-2.5" strokeWidth={2.5} /></span>}
                </span>
                <span className={css.name}>
                    {isPending
                        ? <ActivityTextShimmer className={css.nameText}>{profile.name}</ActivityTextShimmer>
                        : <span className={css.nameText}>{profile.name}</span>}
                </span>
                {profile.locked && <span className={css.detail} aria-hidden="true">Locked</span>}
                {status && <span className="sr-only">{`, ${status}`}</span>}
                {isPending && <span className="sr-only">, switching</span>}
            </button>;
        })}
    </div>;
}

/** One copy of a service's artwork: its brand colors with an oversized mark. */
function ArtPlane({ provider, level }: { provider: SignInProvider; level?: "soft" | "strong" }) {
    return <span className={css.artPlane} data-level={level}><ProviderLogo provider={provider} className={css.artMark} /></span>;
}

/** The service's artwork with its name and account line at the lower left, like a show title
 * over its key art. The lower edge blurs progressively under them, as on a Continue Watching card. */
function AccountArt({ provider, headingId, detail, children }: {
    provider: SignInProvider;
    headingId: string;
    /** The account line or description under the name. */
    detail: ReactNode;
    /** The action at the trailing edge. */
    children: ReactNode;
}) {
    return <div className={css.art} data-provider={provider}>
        <div className={css.artLayers} aria-hidden="true">
            <ArtPlane provider={provider} />
            <ArtPlane provider={provider} level="soft" />
            <ArtPlane provider={provider} level="strong" />
            <span className={css.artTint} />
        </div>
        <div className={css.band}>
            <div className={css.title}>
                <div className={css.lockup}>
                    <ProviderLogo provider={provider} className={css.lockupMark} />
                    <h2 id={headingId}>{SERVICE_NAMES[provider]}</h2>
                </div>
                {detail}
            </div>
            {children}
        </div>
    </div>;
}

/** The service marks, tilted toward each other, for the combined services. */
function LinkedMarks({ providers = SIGN_IN_PROVIDERS }: { providers?: readonly SignInProvider[] }) {
    return <span className={css.linkedMarks} aria-hidden="true">
        {providers.map(provider => <span key={provider} className={css.mark}><ProviderLogo provider={provider} className="size-5" /></span>)}
    </span>;
}

/** Reserves an account card while accounts load. It appears only after a short delay. */
function AccountPlaceholder() {
    return <LoadingPlaceholder className={css.card}>
        <div className={`${css.art} ${css.artPlaceholder}`} />
        <div className={css.body}>
            <div className={css.profiles}>
                {[0, 1].map(tile => <span key={tile} className={css.profile}>
                    <span className="size-14 rounded-full bg-muted" />
                    <span className="h-3 w-12 rounded-full bg-muted" />
                </span>)}
            </div>
        </div>
    </LoadingPlaceholder>;
}

/** Reserves the Jellyfin card, which has only its artwork, while its state loads. */
function JellyfinPlaceholder() {
    return <LoadingPlaceholder className={css.card}>
        <div className={`${css.art} ${css.artPlaceholder}`} />
    </LoadingPlaceholder>;
}

/** True while profiles load, fail to load, or offer a choice. */
function hasProfileBody(account: AccountOverview) {
    return !!account.profilesError || !account.profiles || account.profiles.length > 1;
}

function ProfileSection({ account, pending, busy, retrying, onRetry, onSelect }: {
    account: AccountOverview;
    pending: string | null;
    busy: boolean;
    retrying: boolean;
    onRetry: () => void;
    onSelect: (_profile: AccountProfile, _element: HTMLButtonElement) => void;
}) {
    const id = useId();
    const name = PROVIDER_NAMES[account.provider];
    if (account.profilesError) {
        return <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
            <p role="alert" className={css.hint}>{account.profilesError}</p>
            <Button type="button" variant="outline" size="sm" disabled={retrying} aria-busy={retrying || undefined} onClick={onRetry}>
                {retrying ? <ActivityTextShimmer>Trying again…</ActivityTextShimmer> : "Try again"}
            </Button>
        </div>;
    }
    if (!account.profiles) {
        return <LoadingPlaceholder className={css.profiles}>
            {[0, 1].map(tile => <span key={tile} className={css.profile}>
                <span className="size-14 rounded-full bg-muted" />
                <span className="h-3 w-12 rounded-full bg-muted" />
            </span>)}
        </LoadingPlaceholder>;
    }
    // One profile is nothing to choose, so the card shows only its header.
    if (account.profiles.length < 2) return null;
    return <>
        <span id={`${id}-label`} className="sr-only">{`${name} profile`}</span>
        <ProfilePicker provider={account.provider} labelledBy={`${id}-label`} describedBy={`${id}-description`}
            profiles={account.profiles} pending={pending} busy={busy} onSelect={onSelect} />
        <p id={`${id}-description`} className={css.hint}>
            {`Each profile has its own library, progress and add-ons. Add or edit profiles in ${name}.`}
        </p>
    </>;
}

// Stremio and Nuvio profile PINs are four digits.
const PIN_LENGTH = 4;

function PinDialog({ request, finalFocus, onClose, onPinChange, onSubmit }: {
    request: PinRequest | null;
    finalFocus: RefObject<HTMLElement | null>;
    onClose: () => void;
    onPinChange: () => void;
    onSubmit: (_pin: string) => Promise<void>;
}) {
    const id = useId();
    const input = useRef<HTMLInputElement>(null);
    const [pin, setPin] = useState("");
    const [submitting, setSubmitting] = useState(false);
    const error = request?.error ?? null;

    // Return to the field after a wrong PIN so the next attempt is one step.
    useEffect(() => { if (error) input.current?.focus(); }, [error]);

    async function send(value: string) {
        if (submitting || value.length !== PIN_LENGTH) return;
        setSubmitting(true);
        try { await onSubmit(value); } finally { setSubmitting(false); setPin(""); }
    }

    function submit(event: FormEvent) {
        event.preventDefault();
        void send(pin);
    }

    return <Dialog open={!!request} onOpenChange={open => { if (!open && !submitting) { setPin(""); onClose(); } }}>
        <DialogContent className={`${surface.surface} gap-6 p-6 sm:max-w-[400px]`} initialFocus={input} finalFocus={finalFocus}>
            <DialogHeader className="pr-8">
                <DialogTitle>Enter PIN</DialogTitle>
                <DialogDescription className="[overflow-wrap:anywhere]">
                    {request ? `${request.profile.name} is protected with a PIN` : ""}
                </DialogDescription>
            </DialogHeader>
            <form className="flex flex-col gap-3" onSubmit={submit} aria-busy={submitting}>
                <div className="flex flex-col gap-2.5">
                    <Label htmlFor={`${id}-pin`}>PIN</Label>
                    {/* The last digit opens the profile, so the button is only a fallback. */}
                    <InputOTP ref={input} id={`${id}-pin`} maxLength={PIN_LENGTH} pattern={REGEXP_ONLY_DIGITS}
                        inputMode="numeric" autoComplete="off" pushPasswordManagerStrategy="none"
                        data-1p-ignore data-lpignore="true" data-bwignore
                        value={pin} readOnly={submitting} aria-invalid={Boolean(error)}
                        aria-describedby={error ? `${id}-error` : undefined}
                        containerClassName="w-full"
                        onChange={value => { setPin(value); if (error) onPinChange(); }}
                        onComplete={(value: string) => void send(value)}>
                        <InputOTPGroup className="w-full">
                            {Array.from({ length: PIN_LENGTH }, (_, index) =>
                                <InputOTPSlot key={index} index={index} masked aria-invalid={Boolean(error) || undefined} className="w-auto flex-1" />)}
                        </InputOTPGroup>
                    </InputOTP>
                </div>
                {error && <p id={`${id}-error`} role="alert" className="text-sm text-destructive">{error}</p>}
                <Button type="submit" size="sm" className="h-10 w-full justify-center" disabled={submitting || pin.length !== PIN_LENGTH} aria-busy={submitting || undefined}>
                    {submitting ? <ActivityTextShimmer>Opening profile…</ActivityTextShimmer> : "Open profile"}
                </Button>
            </form>
        </DialogContent>
    </Dialog>;
}

/** Jellyfin plays the user's own server and syncs progress like the accounts. It has no profiles to choose. */
function JellyfinCard({ status, busy, onSignIn, onSignOut }: {
    status: JellyfinStatus;
    busy: string | null;
    onSignIn: (_element: HTMLElement) => void;
    onSignOut: () => void;
}) {
    const signingOut = busy === "signout:jellyfin";
    return <section aria-labelledby="account-jellyfin" className={css.card}>
        <AccountArt provider="jellyfin" headingId="account-jellyfin" detail={status.connected
            ? <p title={status.server ?? undefined}>
                <span className="sr-only">Signed in as </span>
                {status.userName && status.serverName ? `${status.userName} on ${status.serverName}` : status.userName ?? status.serverName}
            </p>
            : <p>Play your own movies and shows. Progress syncs with Jellyfin too.</p>}>
            {status.connected
                ? <Button type="button" size="sm" className={css.glassAction} disabled={!!busy}
                    aria-busy={signingOut || undefined} aria-label={signingOut ? undefined : "Sign out of Jellyfin"} onClick={onSignOut}>
                    {signingOut ? <ActivityTextShimmer>Signing out…</ActivityTextShimmer> : "Sign out"}
                </Button>
                : <Button type="button" size="sm" className={css.solidAction} disabled={!!busy}
                    aria-label="Sign in to Jellyfin" onClick={event => onSignIn(event.currentTarget)}>
                    Sign in
                </Button>}
        </AccountArt>
        {status.connected && status.error && <div className={css.body}>
            <p role="alert" className={css.hint}>{status.error}</p>
        </div>}
    </section>;
}

export function AccountSettings({ initial, initialJellyfin }: { initial?: AccountOverview[]; initialJellyfin?: JellyfinStatus }) {
    const router = useRouter();
    const queries = useStreamQueries();
    const { requestSignIn } = useAccountAccess();
    const [accounts, setAccounts] = useState<AccountOverview[] | null>(initial ?? null);
    const [retrying, setRetrying] = useState(false);
    const [loadError, setLoadError] = useState<string | null>(null);
    const [busy, setBusy] = useState<string | null>(null);
    const [pinRequest, setPinRequest] = useState<PinRequest | null>(null);
    const [adding, setAdding] = useState<SignInProvider | null>(null);
    // The service shown in the sign-in sheet. It stays set while the sheet animates closed.
    const [shown, setShown] = useState<SignInProvider>("nuvio");
    // The page reads it from the Jellyfin cookie, so the card renders with the
    // accounts. The check below loads apart from them, so a slow home server
    // never holds them back. Undefined while unknown, null when unavailable.
    const [jellyfin, setJellyfin] = useState<JellyfinStatus | null | undefined>(initialJellyfin);
    const returnFocus = useRef<HTMLElement | null>(null);
    const readVersion = useRef(0);
    const mounted = useRef(true);

    const load = useCallback(() => {
        const version = ++readVersion.current;
        const current = () => mounted.current && readVersion.current === version;
        return getAccountsOverview().then(next => {
            if (!current()) return;
            setAccounts(next);
            setLoadError(null);
        }, () => {
            if (current()) setLoadError("Couldn’t load your accounts. Check your connection and try again.");
        });
    }, []);
    const loadJellyfin = useCallback(() => getJellyfinStatus().then(
        next => { if (mounted.current) setJellyfin(next); },
        // A failed check keeps the card the page already showed.
        () => { if (mounted.current) setJellyfin(known => known ?? null); },
    ), []);
    useEffect(() => {
        mounted.current = true;
        void load();
        void loadJellyfin();
        return () => { mounted.current = false; };
    }, [load, loadJellyfin]);

    // An account or profile change alters the library, add-ons and resume rows.
    const afterChange = useCallback(async () => {
        queries?.metadata.invalidate();
        void queries?.client.invalidateQueries();
        router.refresh();
        await load();
    }, [queries, router, load]);

    async function run(key: string, action: () => Promise<void>, failure: string) {
        if (busy) return;
        setBusy(key);
        try { await action(); }
        catch { toast.error(failure); }
        finally { if (mounted.current) setBusy(null); }
    }

    function selectProfile(provider: SyncProvider, profile: AccountProfile, pin = "") {
        return run(`${provider}:${profile.id}`, async () => {
            const result = await switchProfile(provider, profile.id, pin);
            if (result.pinRequired) { setPinRequest({ provider, profile, error: pin ? result.error : null }); return; }
            if (result.error) { setPinRequest(null); toast.error(result.error); return; }
            setPinRequest(null);
            toast.success(`Switched to ${profile.name}`);
            await afterChange();
        }, "Couldn’t switch profiles. Check your connection and try again.");
    }

    function signOut(provider: SyncProvider) {
        return run(`signout:${provider}`, async () => {
            const result = await signOutAccount(provider);
            if (result.error) { toast.error(result.error); return; }
            if (result.signedOut) { router.push("/"); router.refresh(); return; }
            toast.success(`Signed out of ${PROVIDER_NAMES[provider]}`);
            await afterChange();
        }, `Couldn’t sign out of ${PROVIDER_NAMES[provider]}. Check your connection and try again.`);
    }

    function signOutOfJellyfin() {
        return run("signout:jellyfin", async () => {
            const result = await disconnectJellyfin();
            if (!result.success) { toast.error(result.error); return; }
            // Jellyfin can be the only service signed in. Signing out of it then ends the session.
            if (result.signedOut) { router.push("/"); router.refresh(); return; }
            toast.success("Signed out of Jellyfin");
            await Promise.all([afterChange(), loadJellyfin()]);
        }, "Couldn’t sign out of Jellyfin. Check your connection and try again.");
    }

    function openSignIn(provider: SignInProvider, element: HTMLElement) {
        returnFocus.current = element;
        setShown(provider);
        setAdding(provider);
    }

    if (loadError) {
        return <section aria-labelledby="accounts-error" className={styles.section}>
            <h2 id="accounts-error">Accounts</h2>
            <p role="alert" className={styles.description}>{loadError}</p>
            <div><Button type="button" variant="outline" size="sm" onClick={() => { setLoadError(null); void load(); }}>Try again</Button></div>
        </section>;
    }
    if (!accounts) {
        return <div aria-label="Accounts" aria-busy="true" className={css.stack}>
            <AccountPlaceholder />
            {jellyfin !== null && <JellyfinPlaceholder />}
        </div>;
    }

    if (accounts.length === 0 && !jellyfin?.connected) {
        return <section aria-labelledby="accounts-sign-in" className={css.stack}>
            <div className={css.card}>
                <div className={css.header}>
                    <LinkedMarks />
                    <div className={css.identity}>
                        <h2 id="accounts-sign-in">Accounts</h2>
                        <p>Sign in to Stremio, Nuvio or Jellyfin to sync your library, Continue Watching and progress</p>
                    </div>
                    <Button type="button" variant="outline" size="sm" onClick={requestSignIn}>Sign in</Button>
                </div>
            </div>
        </section>;
    }

    const missing = PROVIDERS.filter(provider => !accounts.some(account => account.provider === provider));
    // The services already signed in, which a new account's progress also saves to.
    const signedInNames = new Intl.ListFormat("en", { type: "conjunction" }).format([
        ...accounts.map(account => PROVIDER_NAMES[account.provider]), ...(jellyfin?.connected ? ["Jellyfin"] : []),
    ]);
    const serviceCount = accounts.length + (jellyfin?.connected ? 1 : 0);
    const pending = (prefix: string) => busy?.startsWith(prefix) ? busy.slice(prefix.length) : null;

    return <>
        <div className={css.stack}>
            {serviceCount > 1 && <div className={css.linked}>
                <LinkedMarks providers={[...accounts.map(account => account.provider), ...(jellyfin?.connected ? ["jellyfin" as const] : [])]} />
                <p className={styles.description}>
                    {`Navigator combines ${signedInNames}. Continue Watching and watched history come from each one, and your progress saves to each one.`}
                </p>
            </div>}
            {accounts.map(account => {
                const name = PROVIDER_NAMES[account.provider];
                const signingOut = busy === `signout:${account.provider}`;
                return <section key={account.provider} aria-labelledby={`account-${account.provider}`} className={css.card}>
                    <AccountArt provider={account.provider} headingId={`account-${account.provider}`}
                        detail={<p><span className="sr-only">Signed in as </span>{account.email}</p>}>
                        <Button type="button" size="sm" className={css.glassAction} disabled={!!busy}
                            aria-busy={signingOut || undefined} aria-label={signingOut ? undefined : `Sign out of ${name}`}
                            onClick={() => void signOut(account.provider)}>
                            {signingOut ? <ActivityTextShimmer>Signing out…</ActivityTextShimmer> : "Sign out"}
                        </Button>
                    </AccountArt>
                    {hasProfileBody(account) && <div className={css.body}>
                        <ProfileSection account={account} pending={pending(`${account.provider}:`)} busy={!!busy}
                            retrying={retrying} onRetry={() => { setRetrying(true); void load().finally(() => setRetrying(false)); }}
                            onSelect={(profile, element) => {
                                returnFocus.current = element;
                                void selectProfile(account.provider, profile);
                            }} />
                    </div>}
                </section>;
            })}
            {missing.map(provider => <section key={provider} aria-labelledby={`account-${provider}`} className={css.card}>
                <AccountArt provider={provider} headingId={`account-${provider}`}
                    detail={<p>{`Add its library, Continue Watching and add-ons. Progress also saves to ${signedInNames}.`}</p>}>
                    <Button type="button" size="sm" className={css.solidAction} disabled={!!busy}
                        aria-label={`Sign in to ${PROVIDER_NAMES[provider]}`}
                        onClick={event => openSignIn(provider, event.currentTarget)}>
                        Sign in
                    </Button>
                </AccountArt>
            </section>)}
            {jellyfin ? <JellyfinCard status={jellyfin} busy={busy}
                onSignIn={element => openSignIn("jellyfin", element)} onSignOut={() => void signOutOfJellyfin()} />
                : jellyfin === undefined && <JellyfinPlaceholder />}
        </div>
        <PinDialog request={pinRequest} finalFocus={returnFocus}
            onClose={() => setPinRequest(null)}
            onPinChange={() => setPinRequest(request => request && { ...request, error: null })}
            onSubmit={async pin => { if (pinRequest) await selectProfile(pinRequest.provider, pinRequest.profile, pin); }} />
        <SignInSheet open={!!adding} onOpenChange={open => { if (!open) setAdding(null); }}
            provider={shown} onProviderChange={setShown} finalFocus={returnFocus}
            providers={SIGN_IN_PROVIDERS} localNetwork={jellyfin?.localNetwork}
            signedIn={[...accounts.map(account => account.provider), ...(jellyfin?.connected ? ["jellyfin" as const] : [])]}
            onSuccess={() => {
                setAdding(null);
                // Jellyfin now holds progress too, so every view refreshes like an account change.
                void afterChange();
                if (shown === "jellyfin") void loadJellyfin();
            }} />
    </>;
}
