import { SeriesDetailsFrame } from "@/components/media-page/series-details-frame";
import { MetadataPage as PlaybackPageProvider } from "@/components/metadata-hydration";
import { TextlessBackdrop } from "@/components/media-page/textless-backdrop";
import { CastSection } from "@/components/media-page/cast-section";
import { ProductionCompanies } from "@/components/media-page/production-companies";
import { SimilarMoviesSection } from "@/components/media-page/movie-details-view";
import { redirect } from "next/navigation";
import { SeriesEpisodesRouteAware } from "@/components/series-episodes-route-aware";
import { SeriesOverviewPlaybackProvider } from "@/components/series-overview-playback";
import { EpisodeStreamsRouteAware } from "@/components/episode-streams-route-aware";
import {
  buildEpisodePath,
  parseSeriesRouteId,
} from "@/lib/series-route";
import { getSeriesLayoutData } from "./_shared/series-data";
import { Suspense } from "react";
import type { Metadata } from "next";
import { shareMetadata } from "@/lib/share-metadata";
import { fetchSimilarItems } from "@/app/actions";

async function SimilarShows({ showId }: { showId: string }) {
  const items = await fetchSimilarItems(showId, "series", 12);
  return <SimilarMoviesSection items={items} />;
}

export async function generateMetadata({ params }: { params: Promise<{ id: string }> }): Promise<Metadata> {
  // getSeriesLayoutData is cached per request, so the layout reuses this fetch.
  const show = (await getSeriesLayoutData((await params).id).catch(() => null))?.show;
  if (!show) return { title: "Series · Navigator" };
  return shareMetadata({
    title: show.name,
    description: show.description,
    image: show.background || show.poster,
    wide: !!show.background,
  });
}

export default async function SeriesLayout({
  children,
  params,
}: {
  children: React.ReactNode;
  params: Promise<{ id: string }>;
}) {
  const { id } = await params;
  const parsed = parseSeriesRouteId(id);

  if (parsed.isEpisodeTarget && parsed.season && parsed.episode) {
    redirect(buildEpisodePath(parsed.seriesId, parsed.season, parsed.episode));
  }

  try {
    const layoutData = await getSeriesLayoutData(id);

    if (!layoutData) {
      return <div className="p-4">Show not found</div>;
    }

    const { show } = layoutData;

    return (
      <PlaybackPageProvider media={show}>
      <SeriesDetailsFrame show={show} routeId={parsed.seriesId}
        textlessBackdrop={<Suspense fallback={null}><TextlessBackdrop title={show} type="series" /></Suspense>}
        cast={<Suspense fallback={null}><CastSection id={show.id} type="series" names={show.cast} /></Suspense>}
        companies={<Suspense fallback={null}><ProductionCompanies id={show.tmdbId ? `tmdb:${show.tmdbId}` : show.id} type="series" /></Suspense>}
        recommendations={<Suspense fallback={null}><SimilarShows showId={show.id} /></Suspense>}>
        <SeriesOverviewPlaybackProvider show={show}>
          {children}
          <div className="mt-5" data-series-episode-rail="">
            <SeriesEpisodesRouteAware
              showId={show.id}
              routeId={parsed.seriesId}
              backdrop={show.background}
              prefetchedVideos={show.videos}
              prefetchedSeasons={show.seasons}
            />
          </div>
        </SeriesOverviewPlaybackProvider>
        <EpisodeStreamsRouteAware show={show} prefetchedVideos={show.videos} />
      </SeriesDetailsFrame>
      </PlaybackPageProvider>
    );
  } catch (error: any) {
    if (error.message?.includes("Authentication expired")) {
      redirect("/login");
    }
    console.error("Error loading show layout:", error);
    return <div className="p-4">Couldn’t load this show. Reload to try again.</div>;
  }
}
