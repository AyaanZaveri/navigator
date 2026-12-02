import { MediaRatingBadge } from "./media-rating-badge";
import { ContentRatingBadge } from "./content-rating-badge";
import { RottenTomatoesRatingBadge } from "./rotten-tomatoes-rating-badge";
import type { MediaItem } from "@/types/stremio";
import artworkStyles from "./detail-artwork.module.css";
import type { ReactNode } from "react";
import { Badge } from "@/components/ui/badge";

// Shared by real details and the inert sample so responsive geometry stays aligned.
export function EpisodeDetailsView({
  titleId, title, seasonNumber, episodeNumber,
  released, rating, ratingMedia, thumbnail, actions, description, inertSample = false,
}: {
  titleId?: string;
  inertSample?: boolean;
  title: string;
  seasonNumber: number;
  episodeNumber: number;
  released?: string;
  rating?: string;
  ratingMedia?: Pick<MediaItem, "imdbRating" | "communityRating" | "ratingSource" | "voteCount" | "contentRating" | "rottenTomatoesRating">;
  thumbnail: ReactNode;
  actions: ReactNode;
  description?: ReactNode;
}) {
  return (
    <section
      aria-labelledby={titleId}
      className="@container"
    >
      <div className="grid min-w-0 gap-6 @4xl:grid-cols-[minmax(0,24rem)_minmax(0,1fr)] @4xl:items-start @4xl:gap-8 @4xl:pt-4">
        <div className={`${artworkStyles.surface} relative mx-auto hidden aspect-video w-full max-w-xl overflow-hidden rounded-lg bg-muted md:block @4xl:mx-0 @4xl:max-w-none`}>
          {thumbnail}
        </div>

        <div className="flex min-w-0 flex-col gap-5 text-start">
          <div className="flex min-w-0 flex-col items-center gap-3 text-center @4xl:items-start @4xl:text-start">
            <h1
              id={titleId}
              className="min-w-0 break-words text-3xl font-semibold leading-tight text-foreground text-balance @lg:text-4xl @5xl:text-5xl"
            >
              {`${episodeNumber}. ${title}`}
            </h1>

            <div className="flex flex-wrap items-center justify-center gap-2 @4xl:justify-start">
              <Badge
                variant="secondary"
              >
                S{seasonNumber} • E{episodeNumber}
              </Badge>
              {released && (
                <Badge
                  variant="secondary"
                >
                  {new Date(released).getFullYear()}
                </Badge>
              )}
              <MediaRatingBadge media={ratingMedia ?? { imdbRating: rating }} inertSample={inertSample} />
              <RottenTomatoesRatingBadge score={ratingMedia?.rottenTomatoesRating} />
              <ContentRatingBadge rating={ratingMedia?.contentRating} series />
            </div>
            {actions}
          </div>

          {/* The wide layout shares a three-line baseline with the sample.
              Longer titles and explicit synopsis expansion can still grow. */}
          <div className={`text-base leading-relaxed @4xl:min-h-[3lh]${inertSample ? " min-h-[3lh]" : ""}${description ? "" : " hidden @4xl:block"}`}>
            {description}
          </div>
        </div>
      </div>
    </section>
  );
}
