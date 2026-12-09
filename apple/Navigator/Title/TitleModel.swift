import NavigatorKit
import SwiftUI

/// Everything one title page shows: the title's details, a show's seasons
/// and episodes, saved progress, related titles and the local like.
///
/// The page draws the summary it was opened with on the first frame, then
/// fills in Jellyfin details, then provider metadata (ratings, cast,
/// networks), as the mobile title cache does.
@MainActor
@Observable
final class TitleModel {
    let summary: MediaItem
    private(set) var details: TitleDetails?
    private(set) var loadFailed = false
    private(set) var seasons: [SeriesSeason] = []
    private(set) var episodesBySeason: [Int: [SeriesEpisode]] = [:]
    private(set) var loadingSeasons: Set<Int> = []
    /// The episode Jellyfin would resume or play next.
    private(set) var resume: SeriesEpisode?
    private(set) var seasonFacts: [Int: [Int: EpisodeMetadata]] = [:]
    private(set) var related: [MediaItem] = []
    private(set) var liked: Bool

    /// A season picked in the season menu.
    var chosenSeason: Int?
    /// The episode Play starts, once one was picked (episode route, a card,
    /// Shuffle).
    var selectedEpisode: EpisodeCoordinates?
    /// The card the rail scrolls to (episode route, Shuffle). Ordinary taps
    /// never move the rail.
    var railFocus: EpisodeCoordinates?

    init(summary: MediaItem, episode: EpisodeCoordinates? = nil) {
        self.summary = summary
        chosenSeason = episode?.season
        selectedEpisode = episode
        railFocus = episode
        liked = LocalLikes.isLiked(kind: summary.kind, id: summary.id)
    }

    var item: MediaItem { details?.item ?? summary }
    var isSeries: Bool { summary.kind == .series }

    // MARK: Seasons and episodes

    var season: Int {
        JellyfinService.selectedSeason(seasons, chosen: chosenSeason, resume: resume?.coordinates)
    }

    var seasonEpisodes: [SeriesEpisode] { episodesBySeason[season] ?? [] }

    var isLoadingEpisodes: Bool { loadingSeasons.contains(season) && seasonEpisodes.isEmpty }

    /// The episode Play starts: the picked one in this season, else the
    /// resume episode when it is in this season, else the season's first.
    var playEpisode: SeriesEpisode? {
        let episodes = seasonEpisodes
        let requested = selectedEpisode ?? resume.flatMap { $0.coordinates.season == season ? $0.coordinates : nil }
        guard let target = JellyfinService.selectedEpisode(episodes, season: season, requested: requested) else { return nil }
        return episodes.first { $0.coordinates.episode <= target.episode && target.episode <= $0.lastEpisodeNumber }
            ?? episodes.first
    }

    /// Provider facts for an episode: names, ratings, runtimes and dates
    /// from the title's catalog entry, with TMDB season facts applied.
    func catalogEpisode(_ episode: SeriesEpisode) -> CatalogEpisode? {
        let coordinates = episode.coordinates
        let entry = details?.metadata?.episodes?.first { $0.coordinates == coordinates }
        return entry?.applying(seasonFacts[coordinates.season]?[coordinates.episode])
    }

    func choose(season: Int) {
        guard season != self.season else { return }
        chosenSeason = season
        selectedEpisode = nil
        railFocus = nil
    }

    // MARK: Play

    /// Saved progress for what Play starts, in seconds.
    var resumeSeconds: Double? {
        if isSeries {
            guard let episode = playEpisode, episode.userData.positionSeconds > 0 else { return nil }
            return episode.userData.positionSeconds
        }
        let seconds = details?.userData.positionSeconds ?? 0
        return seconds > 0 ? seconds : nil
    }

    /// The movie or episode Play starts.
    var playTarget: MediaItem? {
        isSeries ? playEpisode?.item : (details?.item ?? summary)
    }

    // MARK: Likes

    func toggleLike() {
        liked.toggle()
        LocalLikes.set(liked, kind: summary.kind, id: summary.id)
    }

    // MARK: Loading

    func load(service: JellyfinService, metadata: MetadataClient) async {
        async let library: Void = loadLibrary(service: service)
        async let seriesData: Void = isSeries ? loadSeries(service: service) : ()
        _ = await (library, seriesData)
        guard let details else { return }
        async let full: Void = loadMetadata(service: service, metadata: metadata)
        async let similar: Void = loadRelated(service: service)
        _ = await (full, similar)
        if isSeries, let tmdbID = self.details?.metadata?.tmdbID ?? details.tmdbID {
            await loadSeasonFacts(metadata: metadata, tmdbID: tmdbID, season: season)
        }
    }

    private func loadLibrary(service: JellyfinService) async {
        do {
            let loaded = try await service.loadTitleDetails(id: summary.id)
            if details == nil { details = loaded }
            loadFailed = false
        } catch {
            if details == nil && !Task.isCancelled { loadFailed = true }
        }
    }

    private func loadMetadata(service: JellyfinService, metadata: MetadataClient) async {
        guard let full = try? await service.loadTitleDetails(id: summary.id, metadata: metadata), full.metadata != nil || full.rottenTomatoesRating != nil else { return }
        details = full
    }

    private func loadRelated(service: JellyfinService) async {
        related = (try? await service.loadRelatedItems(id: summary.id)) ?? []
    }

    private func loadSeries(service: JellyfinService) async {
        async let seasonList = try? service.loadSeasons(seriesID: summary.id)
        async let nextUp = try? service.loadNextUpEpisode(seriesID: summary.id)
        let (loadedSeasons, loadedResume) = await (seasonList, nextUp)
        seasons = loadedSeasons ?? []
        resume = loadedResume ?? nil
        await loadEpisodes(service: service, season: season)
    }

    /// Loads a season's episodes once. Switching back to a season reuses them.
    func loadEpisodes(service: JellyfinService, season: Int) async {
        guard episodesBySeason[season] == nil, !loadingSeasons.contains(season) else { return }
        loadingSeasons.insert(season)
        defer { loadingSeasons.remove(season) }
        if let episodes = try? await service.loadEpisodes(seriesID: summary.id, season: season) {
            episodesBySeason[season] = episodes
        }
    }

    func loadSeasonFacts(metadata: MetadataClient, tmdbID: Int, season: Int) async {
        guard seasonFacts[season] == nil, let facts = try? await metadata.seasonFacts(tmdbID: tmdbID, season: season) else { return }
        seasonFacts[season] = facts
    }

    var tmdbID: Int? { details?.metadata?.tmdbID ?? details?.tmdbID }
}
