import { getTMDBTextlessBackdrop } from "@/lib/tmdb-artwork";
import type { MediaItem } from "@/types/stremio";
import { BackdropImage } from "@/components/media-page/backdrop-image";
import styles from "@/components/media-page/backdrop-transition.module.css";

/** Leave the title's Aurora visible while loading and when no clean image exists. */
export async function TextlessBackdrop({ title, type }: {
  title: Pick<MediaItem, "name" | "id" | "tmdbId">;
  type: "movie" | "series";
}) {
    const id = title.tmdbId ? `tmdb:${title.tmdbId}` : title.id;
    const image = await getTMDBTextlessBackdrop(id, type).catch(() => undefined);
    if (!image) return null;
    return <BackdropImage name={title.name} backdropImage={image} className={`${styles.artwork} w-full h-full object-cover`} />;
}
