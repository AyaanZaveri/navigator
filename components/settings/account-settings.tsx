"use client";

import { useCallback, useEffect, useId, useRef, useState, type FormEvent, type KeyboardEvent, type ReactNode, type RefObject } from "react";
import { useRouter } from "next/navigation";
import { REGEXP_ONLY_DIGITS } from "input-otp";
import { Check, Lock } from "lucide-react";
import { toast } from "sonner";
import { getAccountsOverview, setPrimaryAccount, signOutAccount, switchProfile, type AccountOverview } from "@/app/actions/accounts";
import { Button } from "@/components/ui/button";
import { InputOTP, InputOTPGroup, InputOTPSlot } from "@/components/ui/input-otp";
import { Label } from "@/components/account-ui/label";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/account-ui/dialog";
import { LoginForm } from "@/components/login-form";
import { NuvioLoginForm } from "@/components/nuvio-login-form";
import { ProviderLogo } from "@/components/provider-logo";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { useStreamQueries } from "@/components/stream-query-provider";
import { useAccountAccess } from "@/contexts/account-context";
import surface from "@/components/account-ui/surface.module.css";
import styles from "@/app/(main)/settings/settings.module.css";
import type { AccountProfile, SyncProvider } from "@/lib/server/sync/types";

const PROVIDERS = ["stremio", "nuvio"] as const satisfies readonly SyncProvider[];
const PROVIDER_NAMES: Record<SyncProvider, string> = { stremio: "Stremio", nuvio: "Nuvio" };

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

const AVATAR = "flex size-7 shrink-0 items-center justify-center overflow-hidden rounded-full text-xs font-semibold outline outline-1 -outline-offset-1 outline-[var(--image-outline)]";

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

type RadioRow = {
    value: string;
    label: string;
    detail?: ReactNode;
    leading?: ReactNode;
    /** A status icon shown in the checkmark column while the row is not chosen. */
    status?: ReactNode;
    /** Keeps the row focusable and announced, but it can't be chosen. */
    unavailable?: boolean;
};

/** Checkmarked radio rows for one choice. Choosing a row starts a server change,
 * so arrow keys only move focus. Space or Enter chooses the focused row. */
function RadioRows({ labelledBy, describedBy, rows, value, pending, busy, pendingLabel, onSelect }: {
    labelledBy: string;
    describedBy?: string;
    rows: RadioRow[];
    value: string | null;
    pending: string | null;
    busy: boolean;
    pendingLabel: string;
    onSelect: (_value: string, _element: HTMLButtonElement) => void;
}) {
    const group = useRef<HTMLDivElement>(null);
    const [focused, setFocused] = useState<string | null>(null);
    const stop = rows.some(row => row.value === focused) ? focused
        : rows.some(row => row.value === value) ? value : rows[0]?.value;

    function onKeyDown(event: KeyboardEvent<HTMLButtonElement>, index: number) {
        const last = rows.length - 1;
        const target = event.key === "ArrowDown" || event.key === "ArrowRight" ? (index === last ? 0 : index + 1)
            : event.key === "ArrowUp" || event.key === "ArrowLeft" ? (index === 0 ? last : index - 1)
                : event.key === "Home" ? 0 : event.key === "End" ? last : -1;
        if (target < 0 || !rows[target]) return;
        event.preventDefault();
        group.current?.querySelector<HTMLElement>(`[data-value="${CSS.escape(rows[target].value)}"]`)?.focus();
    }

    return <div ref={group} role="radiogroup" aria-labelledby={labelledBy} aria-describedby={describedBy} aria-busy={busy || undefined}
        className="flex min-w-0 max-w-[32rem] flex-col gap-1"
        onBlur={event => { if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setFocused(null); }}>
        {rows.map((row, index) => {
            const checked = row.value === value;
            const isPending = pending === row.value;
            return <button key={row.value} type="button" role="radio" data-value={row.value} draggable={false}
                aria-checked={checked} aria-disabled={row.unavailable || undefined} aria-busy={isPending || undefined}
                tabIndex={row.value === stop ? 0 : -1}
                onFocus={() => setFocused(row.value)}
                onKeyDown={event => onKeyDown(event, index)}
                onClick={event => { if (!checked && !row.unavailable && !busy) onSelect(row.value, event.currentTarget); }}
                className="flex min-h-11 w-full min-w-0 items-center gap-3 rounded-[.75rem] border border-transparent px-3 py-1.5 text-left text-sm transition-[background-color,border-color] duration-[var(--duration-fast)] motion-reduce:transition-none not-aria-checked:not-aria-disabled:hover:bg-[color-mix(in_oklab,var(--surface)_45%,transparent)] aria-checked:border-[var(--border)] aria-checked:bg-[color-mix(in_oklab,var(--surface)_85%,transparent)] aria-disabled:cursor-not-allowed aria-disabled:opacity-[0.52]">
                {row.leading}
                <span className="flex min-w-0 flex-1 flex-col">
                    <span className="truncate font-medium" title={row.label}>
                        {isPending ? <ActivityTextShimmer>{pendingLabel}</ActivityTextShimmer> : row.label}
                    </span>
                    {row.detail && <span className="text-[.8125rem] leading-[1.4] text-muted-foreground [overflow-wrap:anywhere]">{row.detail}</span>}
                </span>
                {/* One fixed column keeps the checkmark and status icons aligned on every row. */}
                <span aria-hidden="true" className="grid size-4 shrink-0 place-items-center">
                    {checked ? <Check className="size-4" /> : row.status}
                </span>
            </button>;
        })}
    </div>;
}

function ProfileList({ account, pending, busy, onSelect }: {
    account: AccountOverview;
    pending: string | null;
    busy: boolean;
    onSelect: (_profile: AccountProfile, _element: HTMLButtonElement) => void;
}) {
    const id = useId();
    const name = PROVIDER_NAMES[account.provider];
    if (account.profilesError) return <p role="alert" className="text-sm text-destructive">{account.profilesError}</p>;
    if (account.profiles.length < 2) {
        return <p className={styles.description}>
            {account.provider === "stremio" && account.profileLimit <= 1
                ? "Stremio profiles need a Supporter plan. Profiles you add in Stremio appear here."
                : `Profiles you add in ${name} appear here.`}
        </p>;
    }
    const active = account.profiles.find(profile => profile.active)?.id ?? null;
    return <div className="flex min-w-0 flex-col gap-2">
        <p id={`${id}-label`} className="text-sm font-medium">Profile</p>
        <p id={`${id}-description`} className={styles.description}>
            {`Each profile has its own library, progress and add-ons. Add or edit profiles in ${name}.`}
        </p>
        <RadioRows labelledBy={`${id}-label`} describedBy={`${id}-description`} value={active} pending={pending} busy={busy}
            pendingLabel="Switching…"
            rows={account.profiles.map(profile => ({
                value: profile.id,
                label: profile.name,
                leading: <ProfileAvatar key={profile.imageUrl ?? ""} profile={profile} />,
                detail: profile.locked ? `Locked in ${name}` : profile.hasPin ? "PIN required" : undefined,
                status: (profile.locked || profile.hasPin) ? <Lock className="size-3.5 text-muted-foreground" /> : undefined,
                unavailable: profile.locked,
            }))}
            onSelect={(value, element) => {
                const profile = account.profiles.find(item => item.id === value);
                if (profile) onSelect(profile, element);
            }} />
    </div>;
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

export function AccountSettings() {
    const router = useRouter();
    const queries = useStreamQueries();
    const { requestSignIn } = useAccountAccess();
    const [accounts, setAccounts] = useState<AccountOverview[] | null>(null);
    const [loadError, setLoadError] = useState<string | null>(null);
    const [busy, setBusy] = useState<string | null>(null);
    const [pinRequest, setPinRequest] = useState<PinRequest | null>(null);
    const [adding, setAdding] = useState<SyncProvider | null>(null);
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
    useEffect(() => {
        mounted.current = true;
        void load();
        return () => { mounted.current = false; };
    }, [load]);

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

    function makePrimary(provider: SyncProvider) {
        return run(`primary:${provider}`, async () => {
            const result = await setPrimaryAccount(provider);
            if (result.error) { toast.error(result.error); return; }
            toast.success(`${PROVIDER_NAMES[provider]} is now your main account`);
            await afterChange();
        }, "Couldn’t change your main account. Check your connection and try again.");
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

    if (loadError) {
        return <section aria-labelledby="accounts-error" className={styles.section}>
            <h2 id="accounts-error">Accounts</h2>
            <p role="alert" className={styles.description}>{loadError}</p>
            <div><Button type="button" variant="outline" size="sm" onClick={() => { setLoadError(null); void load(); }}>Try again</Button></div>
        </section>;
    }
    if (!accounts) {
        return <section aria-labelledby="accounts-loading" aria-busy="true" className={styles.section}>
            <h2 id="accounts-loading">Accounts</h2>
            <p role="status" className={styles.description}><ActivityTextShimmer>Loading accounts…</ActivityTextShimmer></p>
        </section>;
    }

    if (accounts.length === 0) {
        return <section aria-labelledby="accounts-sign-in" className={styles.section}>
            <h2 id="accounts-sign-in">Accounts</h2>
            <p className={styles.description}>Sign in to Stremio or Nuvio to sync your library, Continue Watching and add-ons.</p>
            <div><Button type="button" variant="outline" size="sm" onClick={requestSignIn}>Sign in</Button></div>
        </section>;
    }

    const missing = PROVIDERS.filter(provider => !accounts.some(account => account.provider === provider));
    const primary = accounts.find(account => account.primary)?.provider ?? accounts[0].provider;
    const other = (provider: SyncProvider) => PROVIDER_NAMES[provider === "stremio" ? "nuvio" : "stremio"];
    const pending = (prefix: string) => busy?.startsWith(prefix) ? busy.slice(prefix.length) : null;

    return <>
        {accounts.length > 1 && <section aria-labelledby="accounts-main" className={styles.section}>
            <h2 id="accounts-main">Main account</h2>
            <p id="accounts-main-description" className={styles.description}>
                Navigator shows your library, Continue Watching and add-ons from both accounts, and saves your progress to both. Your main account’s add-ons and settings come first.
            </p>
            <RadioRows labelledBy="accounts-main" describedBy="accounts-main-description" value={primary}
                pending={pending("primary:")} busy={!!busy} pendingLabel="Saving…"
                rows={accounts.map(account => ({ value: account.provider, label: PROVIDER_NAMES[account.provider], detail: account.email,
                    leading: <ProviderLogo provider={account.provider} className="size-7" /> }))}
                onSelect={value => { if (value === "stremio" || value === "nuvio") void makePrimary(value); }} />
        </section>}
        {accounts.map(account => {
            const name = PROVIDER_NAMES[account.provider];
            const signingOut = busy === `signout:${account.provider}`;
            return <section key={account.provider} aria-labelledby={`account-${account.provider}`} className={styles.section}>
                <h2 id={`account-${account.provider}`}>{name}</h2>
                <p className={`${styles.description} [overflow-wrap:anywhere]`}>
                    {"Signed in as "}<span className="text-foreground">{account.email}</span>
                </p>
                <ProfileList account={account} pending={pending(`${account.provider}:`)} busy={!!busy}
                    onSelect={(profile, element) => {
                        returnFocus.current = element;
                        void selectProfile(account.provider, profile);
                    }} />
                <div>
                    <Button type="button" variant="outline" size="sm" disabled={!!busy} aria-busy={signingOut || undefined}
                        onClick={() => void signOut(account.provider)}>
                        {signingOut ? <ActivityTextShimmer>Signing out…</ActivityTextShimmer> : `Sign out of ${name}`}
                    </Button>
                </div>
            </section>;
        })}
        {missing.map(provider => <section key={provider} aria-labelledby={`account-${provider}`} className={styles.section}>
            <h2 id={`account-${provider}`}>{PROVIDER_NAMES[provider]}</h2>
            <p className={styles.description}>
                {`Sign in to ${PROVIDER_NAMES[provider]} to combine its library, Continue Watching and add-ons with your ${other(provider)} account. Navigator saves your progress to both.`}
            </p>
            <div>
                <Button type="button" variant="outline" size="sm" disabled={!!busy}
                    onClick={event => { returnFocus.current = event.currentTarget; setAdding(provider); }}>
                    <ProviderLogo provider={provider} />
                    {`Sign in to ${PROVIDER_NAMES[provider]}`}
                </Button>
            </div>
        </section>)}
        <PinDialog request={pinRequest} finalFocus={returnFocus}
            onClose={() => setPinRequest(null)}
            onPinChange={() => setPinRequest(request => request && { ...request, error: null })}
            onSubmit={async pin => { if (pinRequest) await selectProfile(pinRequest.provider, pinRequest.profile, pin); }} />
        <Dialog open={!!adding} onOpenChange={open => { if (!open) setAdding(null); }}>
            <DialogContent className={`${surface.surface} max-h-[calc(100dvh-2rem)] overflow-y-auto gap-6 p-6 sm:max-w-[440px]`} finalFocus={returnFocus}>
                <DialogHeader className="pr-8">
                    <DialogTitle>{adding ? `Sign in to ${PROVIDER_NAMES[adding]}` : "Sign in"}</DialogTitle>
                    <DialogDescription>{adding ? `Your ${other(adding)} account stays signed in` : ""}</DialogDescription>
                </DialogHeader>
                {adding === "stremio" && <LoginForm onSuccess={() => { setAdding(null); void afterChange(); }} />}
                {adding === "nuvio" && <NuvioLoginForm onSuccess={() => { setAdding(null); void afterChange(); }} />}
            </DialogContent>
        </Dialog>
    </>;
}
