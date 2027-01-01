import NavigatorKit
import SwiftUI

/// Everything one title page shows: the title's details, a show's seasons
/// and episodes, saved progress, related titles and the local like.
///
/// The page draws the summary it was opened with on the first frame, then
/// the details from one source. With Jellyfin as the source, a library
/// title shows the server's details and artwork only. With Cinemeta or
/// TMDB, the server's details wait for the provider's, so the page never
/// draws one source's logo, text or genres and then swaps to another.
/// The Rotten Tomatoes score, a show's full cast, related titles and the
/// movie's collection come after, because they only add to the page.
///
/// A catalog title (signed out, or not in the library) has no Jellyfin
/// details: the page fills from Cinemeta or TMDB alone, as mobile does.
///
/// A library title saves what it loaded, in memory for this launch and on
/// disk (`StartupCache`) for the next. Opened again, the page draws the
/// saved copy at once, then refreshes it from the server. The copy that
/// `prepare` loads for a page about to open is not loaded twice.
@MainActor
@Observable
final class TitleModel {
    let summary: MediaItem
    private(set) var details: TitleDetails?
    private(set) var loadFailed = false
    private(set) var seasons: [SeriesSeason] = []
    private(set) var episodesBySeason: [Int: [SeriesEpisode]] = [:]
    private(set) var loadingSeasons: Set<Int> = []
    /// Seasons picked in the menu whose load has not started yet. The load
    /// runs in a task, so without this the rail would show "not available"
    /// for a frame and the page would jump.
    private var pendingSeasons: Set<Int> = []
    /// The episode Jellyfin would resume or play next.
    private(set) var resume: SeriesEpisode?
    private(set) var seasonFacts: [Int: [Int: EpisodeMetadata]] = [:]
    /// A show's seasons and first episodes are here, or could not load. Until
    /// then the page keeps the place of what they decide.
    private(set) var seriesLoaded = false
    private(set) var related: [MediaItem] = []
    /// Related catalog titles, for a catalog page.
    private(set) var relatedCatalog: [CatalogEntry] = []
    // parity: title.collection
    /// The TMDB collection a movie belongs to (such as Dune Collection),
    /// with this movie left out. Nil for series, without a TMDB token, or
    /// when the movie is in none.
    private(set) var collection: MovieCollection?
    /// The public catalog entry, for a title with no library item.
    let catalog: CatalogEntry?
    private(set) var loadingCatalog = false
    // parity: title.like
    private(set) var liked: Bool
    /// The library title uses the server's details only (Jellyfin source).
    private(set) var usesLibraryMetadata = false
    /// The metadata revision the details came from. A new source or token
    /// clears them, so the old source's art does not stay on screen.
    private var loadedRevision: Int?
    /// The metadata revision a catalog page opened with. Its summary came
    /// from that source, so after a change its artwork is not a fallback.
    private var catalogRevision: Int?
    /// The IMDb ID the opening card knew, so the provider is asked at the
    /// same time as the server.
    private let knownIMDbID: String?
    /// The provider copy on screen came from this device or an earlier
    /// visit, so it still needs a refresh.
    private var providerIsSaved = false
    /// A catalog page's provider has not answered yet, so a logo may come.
    private var awaitsCatalog: Bool
    /// The facts on screen are the ones saved with a download. They have no
    /// episodes or related titles, so they never replace a full saved page.
    private var isDownloadCopy = false
    /// The server answered during this visit, so the watched state is current.
    private(set) var reachedServer = false

    /// A season picked in the season menu.
    var chosenSeason: Int?
    /// The episode the page was opened for (an episode route). Play starts
    /// it until an episode plays; then it is the one that stopped, or the
    /// next one after a finished episode.
    private(set) var selectedEpisode: EpisodeCoordinates?
    /// The page moved Play itself when the player closed.
    private var playMoved = false
    /// The card the rail scrolls to (episode route, Shuffle). Ordinary taps
    /// never move the rail.
    var railFocus: EpisodeCoordinates?

    init(summary: MediaItem, episode: EpisodeCoordinates? = nil, catalog: CatalogEntry? = nil, imdbID: String? = nil) {
        self.summary = summary
        self.catalog = catalog
        knownIMDbID = imdbID.flatMap { $0.hasPrefix("tt") ? $0 : nil }
        awaitsCatalog = catalog != nil
        chosenSeason = episode?.season
        selectedEpisode = episode
        railFocus = episode
        liked = LocalLikes.isLiked(kind: summary.kind, id: summary.id)
        if let catalog {
            apply(catalog.title)
            // the first frame waits for the description, not "none available".
            loadingCatalog = details?.overview?.isEmpty != false
        } else if let saved = LibraryTitleMemory.saved[summary.id] {
            // Drawn on the first frame. `load` drops it if the metadata
            // source changed since.
            restore(saved.snapshot)
            loadedRevision = saved.revision
        }
    }

    var item: MediaItem { details?.item ?? summary }
    var isSeries: Bool { summary.kind == .series }
    var isCatalog: Bool { catalog != nil }

    /// Details are still on their way, and there is no synopsis yet.
    var isLoadingDetails: Bool {
        isCatalog ? loadingCatalog : details == nil && !loadFailed
    }

    /// A logo may still come, so the page leaves the name's place empty.
    /// The text title is only for a title with no logo: text first and then
    /// a logo reads as a jump.
    var mayFindLogo: Bool { isCatalog ? awaitsCatalog : details == nil && !loadFailed }

    // MARK: Seasons and episodes

    var season: Int {
        JellyfinService.selectedSeason(seasons, chosen: chosenSeason, resume: resume?.coordinates)
    }

    var seasonEpisodes: [SeriesEpisode] { episodesBySeason[season] ?? [] }

    var isLoadingEpisodes: Bool {
        (loadingSeasons.contains(season) || pendingSeasons.contains(season)) && seasonEpisodes.isEmpty
    }

    /// The season Play continues in: the opened episode's, else the resume
    /// episode's, else the first. Browsing seasons in the menu does not
    /// move it, so Play always means "continue where I am".
    var playSeason: Int {
        JellyfinService.selectedSeason(seasons, chosen: selectedEpisode?.season, resume: resume?.coordinates)
    }

    /// The episode Play starts: the opened episode, else the resume episode,
    /// else the play season's first.
    var playEpisode: SeriesEpisode? {
        let season = playSeason
        let episodes = episodesBySeason[season] ?? []
        return JellyfinService.playEpisode(episodes, season: season, requested: selectedEpisode ?? resume?.coordinates)
    }

    /// Provider facts for an episode: names, ratings, runtimes and dates
    /// from the title's catalog entry, with TMDB season facts applied.
    func catalogEpisode(_ episode: SeriesEpisode) -> CatalogEpisode? {
        let coordinates = episode.coordinates
        let entry = details?.metadata?.episodes?.first { $0.coordinates == coordinates }
        return entry?.applying(seasonFacts[coordinates.season]?[coordinates.episode])
    }

    /// `loads` says a `loadEpisodes` call for the season follows.
    func choose(season: Int, loads: Bool) {
        guard season != self.season else { return }
        chosenSeason = season
        if loads, !isCatalog, episodesBySeason[season] == nil { pendingSeasons.insert(season) }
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

    /// How far into what Play starts, and the time left, once started.
    var resumeProgress: (fraction: Double, left: TimeLeftLabel)? {
        let position = resumeSeconds ?? 0
        let duration = isSeries ? playEpisode?.durationSeconds ?? 0 : details?.durationSeconds ?? 0
        guard position > 0, duration > position else { return nil }
        return (position / duration, TimeLeftLabel(seconds: duration - position))
    }

    // MARK: After the player closes

    /// Play shows where the player stopped at once: it resumes the title or
    /// episode that stopped, or starts the next episode after a finished one.
    /// The server's copy follows in `reloadAfterPlayback`.
    func playbackStopped(_ progress: WatchProgress) {
        guard !isCatalog else { return }
        if isSeries {
            guard let change = progress.applied(to: episodesBySeason, seasons: seasons) else { return }
            episodesBySeason = change.episodesBySeason
            selectedEpisode = change.next?.coordinates
        } else {
            guard summary.id == progress.itemID, let details else { return }
            self.details?.userData = details.userData.applying(progress)
        }
        playMoved = true
    }

    /// Reads the server's copy after playback. Play stays on what stopped
    /// here; when this page could not tell, it follows the server's Next Up.
    func reloadAfterPlayback(service: JellyfinService, metadata: MetadataClient) async {
        if !playMoved { selectedEpisode = nil }
        playMoved = false
        await load(service: service, metadata: metadata, warmOnly: true)
    }

    /// Brings the saved page of the title that just stopped up to date, so
    /// opening it again never shows the old position.
    static func updateSaved(_ progress: WatchProgress) { LibraryTitleMemory.apply(progress) }

    // MARK: Watched

    // parity: title.mark-watched
    /// True when the server marks the whole title played. A change shows at
    /// once and stays until the server's copy reloads.
    var isWatched: Bool { watchedOverride ?? details?.userData.isPlayed ?? false }
    /// A library title with its details loaded can be marked watched.
    var canMarkWatched: Bool { !isCatalog && details != nil }
    private var watchedOverride: Bool?

    /// Marks the movie or series played or unplayed on the server, then
    /// reloads the page so progress, episodes and Play follow.
    func setWatched(_ watched: Bool, service: JellyfinService, metadata: MetadataClient) async throws {
        watchedOverride = watched
        do {
            try await service.setPlayed(watched, itemID: summary.id)
        } catch {
            watchedOverride = nil
            throw error
        }
        await load(service: service, metadata: metadata, warmOnly: true)
        watchedOverride = nil
    }

    // MARK: Likes

    func toggleLike() {
        liked.toggle()
        LocalLikes.set(liked, kind: summary.kind, id: summary.id)
    }

    // MARK: Loading

    /// True when this library title's page is already in memory for the
    /// current metadata source, so it draws whole on its first frame.
    static func isSaved(id: String, revision: Int) -> Bool {
        LibraryTitleMemory.saved[id]?.revision == revision
    }

    /// Loads the library page for `title`, found in the library as `id`, and
    /// keeps it in memory, so the page that opens with it is whole on its
    /// first frame. Returns the library item, or nil when it could not load.
    static func prepare(id: String, for title: CatalogTitle, service: JellyfinService, metadata: MetadataClient) async -> MediaItem? {
        if let saved = LibraryTitleMemory.saved[id], saved.revision == metadata.titleRevision { return saved.snapshot.details.item }
        let model = TitleModel(summary: MediaItem(id: id, kind: title.kind == .series ? .series : .movie, name: title.name),
                               imdbID: title.id)
        await model.load(service: service, metadata: metadata, warmOnly: true)
        if model.details != nil { LibraryTitleMemory.markPrepared(id: id) }
        return model.details?.item
    }

    /// The loaded details, for prefetching the page's art.
    var loadedDetails: TitleDetails? { details }

    /// Loads what the page shows first (the details, seasons and episodes)
    /// and keeps it in memory, without the related titles and season facts
    /// that load after. `extras` adds a provider's Rotten Tomatoes score and
    /// a show's full cast, one more request each.
    func warm(service: JellyfinService, metadata: MetadataClient, extras: Bool = true) async {
        await load(service: service, metadata: metadata, warmOnly: true)
        guard extras, !usesLibraryMetadata, details != nil, !Task.isCancelled else { return }
        async let rating: Void = loadRating(metadata: metadata)
        async let cast: Void = refreshProvider(metadata: metadata, fetches: false)
        _ = await (rating, cast)
        save(scope: StartupCache.Scope(session: service.session), revision: metadata.titleRevision)
    }

    func load(service: JellyfinService, metadata: MetadataClient, warmOnly: Bool = false) async {
        if loadedRevision != metadata.titleRevision {
            if loadedRevision != nil {
                details = nil
                loadFailed = false
                seasonFacts = [:]
            }
            loadedRevision = metadata.titleRevision
        }
        usesLibraryMetadata = metadata.usesLibraryMetadata
        let scope = StartupCache.Scope(session: service.session)
        let revision = metadata.titleRevision
        if details == nil || isDownloadCopy,
           let saved = await StartupCache.shared.libraryTitle(id: summary.id, scope: scope, titleRevision: revision),
           details == nil || isDownloadCopy, !Task.isCancelled {
            restore(saved)
        }
        // parity: title.recommendations
        // related titles need only the ID, so they do not wait for the rest.
        async let similar: [MediaItem]? = warmOnly ? nil : loadRelated(service: service)
        let isPrepared = LibraryTitleMemory.takePrepared(id: summary.id) && !warmOnly && details != nil && (!isSeries || seriesLoaded)
        if !isPrepared {
            async let library: Void = loadLibrary(service: service, metadata: usesLibraryMetadata ? nil : metadata)
            async let seriesData: Void = isSeries ? loadSeries(service: service) : ()
            _ = await (library, seriesData)
            guard details != nil else { return }
            save(scope: scope, revision: revision)
        }
        if warmOnly { return }
        // These only add to the page, so none of them holds it back.
        async let rating: Void = loadRating(metadata: metadata)
        async let provider: Void = usesLibraryMetadata ? () : refreshProvider(metadata: metadata, fetches: providerIsSaved)
        async let facts: Void = loadShownSeasonFacts(metadata: metadata)
        // the collection sits above related titles, so both show at once.
        async let collected = loadCollection(metadata: metadata)
        let (foundCollection, foundRelated) = await (collected, similar)
        guard !Task.isCancelled else { return }
        if let foundCollection { collection = foundCollection }
        if let foundRelated { showRelated(foundRelated) }
        _ = await (rating, provider, facts)
        save(scope: scope, revision: revision)
    }

    private func loadShownSeasonFacts(metadata: MetadataClient) async {
        guard isSeries, let tmdbID else { return }
        await loadSeasonFacts(metadata: metadata, tmdbID: tmdbID, season: season)
    }

    private func restore(_ snapshot: LibraryTitleSnapshot) {
        isDownloadCopy = false
        details = snapshot.details
        seasons = snapshot.seasons
        episodesBySeason = snapshot.episodesBySeason
        resume = snapshot.resume
        related = snapshot.related ?? related
        collection = snapshot.collection ?? collection
        // an episode route can open a season the saved copy does not have.
        seriesLoaded = episodesBySeason[season] != nil && episodesBySeason[playSeason] != nil
    }

    /// Saves the loaded page for the next visit, after a load that reached
    /// the server.
    private func save(scope: StartupCache.Scope, revision: Int) {
        guard !isCatalog, !isDownloadCopy, let details, !Task.isCancelled else { return }
        #if os(iOS)
        saveForDownload(scope: scope, revision: revision)
        #endif
        let snapshot = LibraryTitleSnapshot(details: details, seasons: seasons, episodesBySeason: episodesBySeason,
                                            resume: resume, related: related, collection: collection)
        LibraryTitleMemory.store(snapshot, id: summary.id, revision: revision)
        let id = summary.id
        Task { try? await StartupCache.shared.saveLibraryTitle(snapshot, id: id, scope: scope, titleRevision: revision) }
    }

    #if os(iOS)
    // parity: downloads.offline-title
    /// Draws the facts saved with a download, when nothing newer is here.
    func restore(_ saved: DownloadDetails, titleRevision: Int) {
        guard details == nil else { return }
        details = saved.details
        seasons = saved.seasons
        seasonFacts = saved.seasonFacts
        isDownloadCopy = true
        // facts from the metadata source before this one still beat an empty page. with no
        // revision, `load` keeps them until the new source answers
        loadedRevision = saved.titleRevision == titleRevision ? titleRevision : nil
    }

    /// A title with files keeps its facts beside them, with no end date.
    private func saveForDownload(scope: StartupCache.Scope, revision: Int) {
        let downloads = DownloadManager.shared
        guard let details, !downloads.isPreviewing,
              let title = DownloadTitle.title(id: summary.id, in: downloads.records),
              title.lead.account.server == scope.server, title.lead.account.userID == scope.userID else { return }
        let saved = DownloadDetails(id: title.id, titleRevision: revision, details: details, seasons: seasons, seasonFacts: seasonFacts)
        let account = title.lead.account
        Task {
            try? await DownloadDetailsStore.shared.save(saved, account: account)
            DownloadDetailsLoader.shared.didSave()
        }
    }

    /// TMDB's facts for the seasons a download has, which a warm load skips.
    func loadSeasonFacts(for title: DownloadTitle, service: JellyfinService, metadata: MetadataClient) async {
        guard isSeries, let tmdbID else { return }
        for season in Set(title.records.compactMap(\.item.seasonNumber)).sorted() {
            await loadSeasonFacts(metadata: metadata, tmdbID: tmdbID, season: season)
        }
        saveForDownload(scope: StartupCache.Scope(session: service.session), revision: metadata.titleRevision)
    }
    #endif

    /// One publish per source: the server's details alone (Jellyfin), or
    /// together with the provider's title (Cinemeta or TMDB). The provider
    /// copy already on screen or on this device comes first; a refresh
    /// follows in `refreshProvider`.
    private func loadLibrary(service: JellyfinService, metadata: MetadataClient?) async {
        let kind: CatalogKind = isSeries ? .series : .movie
        let shown = details?.metadata
        let early = shown == nil ? details?.imdbID ?? knownIMDbID : nil
        async let earlyTitle = Self.pageTitle(metadata, kind: kind, imdbID: early)
        do {
            var loaded = try await service.loadTitleDetails(id: summary.id)
            if let metadata {
                if let shown {
                    loaded.metadata = shown
                    providerIsSaved = true
                } else if let imdbID = loaded.imdbID {
                    let found = if imdbID == early { await earlyTitle } else { await Self.pageTitle(metadata, kind: kind, imdbID: imdbID) }
                    loaded.metadata = found?.title
                    providerIsSaved = found?.isSaved ?? true
                }
            }
            guard !Task.isCancelled else { return }
            loaded.rottenTomatoesRating = details?.rottenTomatoesRating
            details = loaded
            isDownloadCopy = false
            reachedServer = true
            loadFailed = false
        } catch {
            if details == nil && !Task.isCancelled { loadFailed = true }
        }
    }

    private static func pageTitle(_ metadata: MetadataClient?, kind: CatalogKind, imdbID: String?) async -> (title: CatalogTitle, isSaved: Bool)? {
        guard let metadata, let imdbID else { return nil }
        return await metadata.pageTitle(kind: kind, imdbID: imdbID)
    }

    /// The provider's fresh copy of a page that drew a saved one, with a
    /// show's cast across every season. One publish, so the cast on screen
    /// does not shrink and grow again.
    private func refreshProvider(metadata: MetadataClient, fetches: Bool) async {
        guard let imdbID = details?.imdbID else { return }
        let shown = details?.metadata
        let fresh = fetches ? try? await metadata.title(kind: isSeries ? .series : .movie, imdbID: imdbID) : nil
        guard var title = fresh ?? shown else { return }
        if let full = await metadata.addingFullCast(to: title) {
            title = full
        } else if isSeries {
            title.people = shown?.people ?? title.people
        }
        guard !Task.isCancelled, details?.metadata != title else { return }
        details?.metadata = title
        providerIsSaved = false
    }

    private func loadRating(metadata: MetadataClient) async {
        guard let imdbID = details?.imdbID else { return }
        let kind: CatalogKind = isSeries ? .series : .movie
        guard let rating = try? await metadata.rottenTomatoesRating(kind: kind, imdbID: imdbID), !Task.isCancelled else { return }
        details?.rottenTomatoesRating = rating
    }

    /// Nil when the request failed, so saved titles stay.
    private func loadRelated(service: JellyfinService) async -> [MediaItem]? {
        try? await service.loadRelatedItems(id: summary.id)
    }

    /// The same titles in a new order keep the order on screen.
    private func showRelated(_ items: [MediaItem]) {
        let fresh = Dictionary(items.map { ($0.id, $0) }) { first, _ in first }
        related = Set(related.map(\.id)) == Set(fresh.keys) ? related.compactMap { fresh[$0.id] } : items
    }

    /// A library movie's collection, looked up by its TMDB ID or, without
    /// one, its IMDb ID. The server knows no collections across libraries,
    /// so TMDB lists them, as on the web app.
    private func loadCollection(metadata: MetadataClient) async -> MovieCollection? {
        guard !isSeries else { return nil }
        let imdbID = (details?.imdbID ?? details?.metadata?.id).flatMap { $0.hasPrefix("tt") ? $0 : nil }
        guard tmdbID != nil || imdbID != nil else { return nil }
        var key = CatalogTitle(id: imdbID ?? "tmdb:\(tmdbID ?? 0)", kind: .movie, name: summary.name)
        key.tmdbID = tmdbID
        return try? await metadata.movieCollection(for: key)
    }

    private func loadSeries(service: JellyfinService) async {
        async let seasonList = try? service.loadSeasons(seriesID: summary.id)
        async let nextUp = try? service.loadNextUpEpisode(seriesID: summary.id)
        let (loadedSeasons, loadedResume) = await (seasonList, nextUp)
        // A failed request keeps the saved seasons and resume episode.
        if let loadedSeasons { seasons = loadedSeasons }
        if let loadedResume { resume = loadedResume }
        await loadEpisodes(service: service, season: season, refresh: true)
        // Play's season can differ from the one on screen, for example after
        // the last episode of a season, when Next Up moves to the next one.
        if playSeason != season { await loadEpisodes(service: service, season: playSeason, refresh: true) }
        if !Task.isCancelled { seriesLoaded = true }
    }

    /// Loads a season's episodes once. Switching back to a season reuses them.
    /// `refresh` reloads saved episodes, for their watched state.
    func loadEpisodes(service: JellyfinService, season: Int, refresh: Bool = false) async {
        pendingSeasons.remove(season)
        guard !isCatalog, refresh || episodesBySeason[season] == nil, !loadingSeasons.contains(season) else { return }
        loadingSeasons.insert(season)
        defer { loadingSeasons.remove(season) }
        if let episodes = try? await service.loadEpisodes(seriesID: summary.id, season: season) {
            episodesBySeason[season] = episodes
        }
    }

    /// The season after the one on screen, once the page's own load is done.
    var nextSeason: Int? {
        guard isSeries, isCatalog || seriesLoaded else { return nil }
        return JellyfinService.nextSeason(seasons, after: season)
    }

    /// Loads the next season, so picking it shows its cards at once.
    // its own task: picking the season while it loads must join it, not cancel it.
    func loadNextSeason(service: JellyfinService?, metadata: MetadataClient) {
        guard let next = nextSeason else { return }
        Task {
            // refreshed even when saved: the saved copy can hold an old watched state.
            if let service { await loadEpisodes(service: service, season: next, refresh: true) }
            if let tmdbID { await loadSeasonFacts(metadata: metadata, tmdbID: tmdbID, season: next) }
        }
    }

    func loadSeasonFacts(metadata: MetadataClient, tmdbID: Int, season: Int) async {
        // TMDB episode facts apply to provider episodes. Library episodes
        // keep the server's.
        guard isCatalog || !usesLibraryMetadata else { return }
        guard seasonFacts[season] == nil, let facts = try? await metadata.seasonFacts(tmdbID: tmdbID, season: season) else { return }
        seasonFacts[season] = facts
    }

    var tmdbID: Int? { details?.metadata?.tmdbID ?? details?.tmdbID }

    /// The title's IMDb identity, for its plain light-mode logo.
    var plainLogoTitle: PlainLogoTitle? {
        if let catalog {
            return PlainLogoTitle(kind: catalog.title.kind, imdbID: catalog.title.id, tmdbID: catalog.title.tmdbID ?? tmdbID)
        }
        return PlainLogoTitle(kind: isSeries ? .series : .movie, imdbID: details?.imdbID ?? details?.metadata?.id, tmdbID: tmdbID)
    }

    // MARK: Catalog

    /// Fills a catalog page: the cached title first, then the provider's,
    /// its Rotten Tomatoes score, a show's full cast, related titles and the
    /// shown season's TMDB facts.
    func loadCatalog(metadata: MetadataClient) async {
        guard let entry = catalog else { return }
        let kind = entry.title.kind
        let imdbID = entry.title.id
        var summary = entry.title
        if let catalogRevision, catalogRevision != metadata.titleRevision {
            summary.poster = nil
            summary.textlessPoster = nil
            summary.backdrop = nil
            summary.textlessBackdrop = nil
            summary.logo = nil
        }
        catalogRevision = catalogRevision ?? metadata.titleRevision
        loadingCatalog = details?.overview?.isEmpty != false
        defer {
            loadingCatalog = false
            awaitsCatalog = false
        }
        if let cached = await metadata.cachedTitle(kind: kind, imdbID: imdbID) {
            apply(CatalogTitle.merge(summary, cached) ?? summary)
            loadingCatalog = false
        }
        async let fresh = try? metadata.title(kind: kind, imdbID: imdbID)
        // the score only adds a badge, so nothing waits for it.
        async let score: Void = loadRating(metadata: metadata)
        guard let loaded = await fresh.flatMap({ CatalogTitle.merge(summary, $0) }), !Task.isCancelled else { return }
        apply(loaded)
        loadingCatalog = false
        awaitsCatalog = false
        // a show's full cast adds to the page; it does not hold it back.
        async let cast: Void = loadFullCast(loaded, metadata: metadata)
        async let similar = try? metadata.related(to: loaded)
        async let collected: MovieCollection? = isSeries ? nil : try? metadata.movieCollection(for: loaded)
        async let facts: Void = loadShownSeasonFacts(metadata: metadata)
        // the collection sits above related titles, so both show at once.
        let (foundCollection, foundRelated) = await (collected, similar)
        guard !Task.isCancelled else { return }
        collection = foundCollection
        if let foundRelated { relatedCatalog = foundRelated.map { CatalogEntry(title: $0) } }
        _ = await (cast, facts, score)
    }

    private func loadFullCast(_ title: CatalogTitle, metadata: MetadataClient) async {
        guard let full = await metadata.addingFullCast(to: title), !Task.isCancelled else { return }
        details?.metadata = full
    }

    private func apply(_ title: CatalogTitle) {
        // the score can arrive before the title it belongs to.
        let score = details?.rottenTomatoesRating
        details = TitleDetails(catalog: title, item: title.mediaSummary)
        details?.rottenTomatoesRating = score
        guard isSeries else { return }
        let grouped = SeriesEpisode.catalogSeasons(title)
        episodesBySeason = grouped
        let listed = (title.seasons ?? []).filter { grouped[$0.number]?.isEmpty == false }
        seasons = listed.isEmpty ? (title.seasons ?? []) : listed
    }
}

/// Library title pages loaded in this launch, by item ID, so a page opened
/// again draws its details on the first frame. The most recent stay: enough
/// for every card on a long iPad Home and a few screens of the Library. At
/// 48, the last rows pushed out the first ones before they were opened.
@MainActor
private enum LibraryTitleMemory {
    static private(set) var saved: [String: (revision: Int, snapshot: LibraryTitleSnapshot)] = [:]
    /// When `prepare` loaded a page that has not opened yet.
    private static var prepared: [String: ContinuousClock.Instant] = [:]
    private static var order: [String] = []

    static func store(_ snapshot: LibraryTitleSnapshot, id: String, revision: Int) {
        saved[id] = (revision, snapshot)
        order.removeAll { $0 == id }
        order.append(id)
        while order.count > 240 { saved[order.removeFirst()] = nil }
    }

    static func apply(_ progress: WatchProgress) {
        for (id, page) in saved {
            if let snapshot = page.snapshot.applying(progress) { saved[id] = (page.revision, snapshot) }
        }
    }

    static func markPrepared(id: String) { prepared[id] = .now }

    /// True once, for a page that opens within 10 seconds of `prepare`. A
    /// later visit reads the server again, for its watched state.
    static func takePrepared(id: String) -> Bool {
        prepared.removeValue(forKey: id).map { .now - $0 < .seconds(10) } ?? false
    }
}
