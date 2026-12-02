import "server-only";
import { cookies } from "next/headers";

export type MetadataProvider = "auto" | "tmdb" | "cinemeta";
export const METADATA_PROVIDER_COOKIE = "navigator-metadata-provider";

export async function getMetadataProvider(): Promise<MetadataProvider> {
    const value = (await cookies()).get(METADATA_PROVIDER_COOKIE)?.value;
    return value === "tmdb" || value === "cinemeta" ? value : "auto";
}

export const PREFER_ADDON_METADATA_COOKIE = "navigator-prefer-addon-metadata";

export async function getPreferAddonMetadata(): Promise<boolean> {
    return (await cookies()).get(PREFER_ADDON_METADATA_COOKIE)?.value === "1";
}
