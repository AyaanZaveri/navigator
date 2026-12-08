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
      <div className="grid min-w-0 gap-6 min-[54rem]:grid-cols-[minmax(0,24rem)_minmax(0,1fr)] min-[54rem]:items-start min-[54rem]:gap-8 min-[54rem]:pt-4">
        <div className={`${artworkStyles.surface} relative mx-auto hidden aspect-video w-full max-w-xl overflow-hidden rounded-lg bg-muted min-[54rem]:block min-[54rem]:mx-0 min-[54rem]:max-w-none`}>
          {thumbnail}
        </div>

        <div className="flex min-w-0 flex-col gap-5 text-start">
          <div className="flex min-w-0 flex-col items-center gap-3 text-center min-[54rem]:items-start min-[54rem]:text-start">
            <h1
              id={titleId}
              className="min-w-0 break-words text-3xl font-semibold leading-tight text-foreground text-balance @lg:text-4xl @5xl:text-5xl"
            >
              {`${episodeNumber}. ${title}`}
            </h1>

            <div className="flex flex-wrap items-center justify-center gap-2 min-[54rem]:justify-start">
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
          <div className={`text-base leading-relaxed min-[54rem]:min-h-[3lh]${inertSample ? " min-h-[3lh]" : ""}${description ? "" : " hidden min-[54rem]:block"}`}>
            {description}
          </div>
        </div>
      </div>
    </section>
  );
}
