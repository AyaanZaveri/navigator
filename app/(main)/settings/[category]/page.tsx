import { cookies } from "next/headers";
import { notFound } from "next/navigation";
import { SettingsView } from "@/components/settings/settings-view";
import { isSettingsCategory } from "@/lib/settings-navigation";
import { readAccountSession } from "@/lib/server/auth";
import { peekAccountsOverview } from "@/lib/server/account-overview";

export default async function SettingsCategoryPage({ params }: { params: Promise<{ category: string }> }) {
    const { category } = await params;
    if (!isSettingsCategory(category)) notFound();
    if (category === "accounts") {
        // The accounts and any known profiles come from the session, so the
        // page renders them at once and then refreshes the profiles.
        const session = await readAccountSession(await cookies()).catch(() => null);
        return <SettingsView category={category} accounts={session ? peekAccountsOverview(session) : []} />;
    }
    return <SettingsView category={category} />;
}
