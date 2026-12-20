import { MetadataPreloadPolicy } from "@/components/metadata-preload";
import type { ReactNode } from "react";
import { JotaiProvider } from "@/components/jotai-provider";
import { FullscreenDetector } from "@/components/fullscreen-detector";
import { SettingsShortcut } from "@/components/settings-shortcut";
import { KeyboardShortcuts } from "@/components/keyboard-shortcuts";
import { LayoutContent } from "@/components/layout-content";
import { WatchHistoryProvider } from "@/contexts/watch-history-context";
import { AccountProvider } from "@/components/account-provider";
import { AppUpdateProvider } from "@/components/desktop/app-update-provider";

import { getAuthData } from "@/lib/server/auth";
import { localProvidersAllowed } from "@/lib/server/outbound-fetch";
import { readHeaderProfile } from "@/lib/server/header-profile";
import { cookies } from "next/headers";
import { decodeHeaderAvatar, HEADER_AVATAR_COOKIE } from "@/lib/header-avatar";
import { StreamQueryProvider } from "@/components/stream-query-provider";
import { HomeSnapshotProvider } from "@/components/home-snapshot-provider";
import { guestTitlesAllowed } from "@/lib/guest-access";

export default async function MainLayout({
    children,
}: {
  children: ReactNode;
}) {
    const session = await getAuthData().catch(() => null);
    const user = session?.user;
    const scope = session ? `${session.user._id}:${session.scopeKey}` : "anonymous";
    // Not awaited: the header shows the email first and adds the profile when it arrives.
    const profile = session ? readHeaderProfile(session).catch(() => null) : undefined;
    // The last picture this browser saw renders while the profile read runs.
    const avatarHint = user ? decodeHeaderAvatar((await cookies()).get(HEADER_AVATAR_COOKIE)?.value, user._id) : undefined;

    return (
        <JotaiProvider key={scope}>
            <StreamQueryProvider key={scope} scope={scope}>
                <AccountProvider key={session?.scopeKey ?? "anonymous"} authenticated={Boolean(user)} jellyfinOnly={session?.primary === "jellyfin"} localNetwork={localProvidersAllowed()} guestTitles={guestTitlesAllowed()}>
                    <AppUpdateProvider>
                        <MetadataPreloadPolicy />
                        <FullscreenDetector />
                        <KeyboardShortcuts />
                        <SettingsShortcut />
                        <WatchHistoryProvider key={session?.scopeKey ?? "anonymous"} enabled={Boolean(user)}>
                            <HomeSnapshotProvider scope={scope}>
                                <LayoutContent email={user?.email ?? ""} userId={user?._id ?? ""} profile={profile} avatarHint={avatarHint}>{children}</LayoutContent>
                            </HomeSnapshotProvider>
                        </WatchHistoryProvider>
                    </AppUpdateProvider>
                </AccountProvider>
            </StreamQueryProvider>
        </JotaiProvider>
    );
}
