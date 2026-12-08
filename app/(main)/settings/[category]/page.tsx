import { cookies } from "next/headers";
import { notFound } from "next/navigation";
import { SettingsView } from "@/components/settings/settings-view";
import { isSettingsCategory } from "@/lib/settings-navigation";
import { readAccountSession } from "@/lib/server/auth";
import { peekAccountsOverview } from "@/lib/server/account-overview";
import { JELLYFIN_COOKIE } from "@/lib/server/jellyfin/session";
import { peekJellyfinStatus } from "@/lib/server/jellyfin/status";

export default async function SettingsCategoryPage({ params }: { params: Promise<{ category: string }> }) {
    const { category } = await params;
    if (!isSettingsCategory(category)) notFound();
    if (category === "accounts") {
        // The accounts and any known profiles come from the session, so the
        // page renders them at once and then refreshes the profiles.
        const jar = await cookies();
        const session = await readAccountSession(jar).catch(() => null);
        // Jellyfin's card comes from its cookie too, so it renders with the accounts.
        const jellyfin = session ? await peekJellyfinStatus(jar.get(JELLYFIN_COOKIE)?.value) : undefined;
        return <SettingsView category={category} accounts={session ? peekAccountsOverview(session) : []} jellyfin={jellyfin} />;
    }
    return <SettingsView category={category} />;
}
