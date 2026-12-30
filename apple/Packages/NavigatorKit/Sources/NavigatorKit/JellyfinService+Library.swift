import Foundation
import Get
import JellyfinAPI

public struct JellyfinLibraryIndex: Hashable, Codable, Sendable {
    public var movies: [String: String]
    public var series: [String: String]
    public let updatedAt: Date

    public init(movies: [String: String] = [:], series: [String: String] = [:], updatedAt: Date = .now) {
        self.movies = movies
        self.series = series
        self.updatedAt = updatedAt
    }

    public func itemID(kind: CatalogKind, imdbID: String) -> String? {
        (kind == .movie ? movies : series)[imdbID]
    }

    public func entry(_ title: CatalogTitle) -> CatalogEntry {
        CatalogEntry(title: title, libraryItemID: itemID(kind: title.kind, imdbID: title.id))
    }

    init(_ rows: [BaseItemDto]) {
        self.init()
        for row in rows {
            guard let kind = row.catalogKind, let imdbID = row.imdbID, let id = row.id else { continue }
            switch kind {
            case .movie: movies[imdbID] = movies[imdbID] ?? id
            case .series: series[imdbID] = series[imdbID] ?? id
            }
        }
    }
}

public enum LibraryAvailability: Equatable, Sendable {
    case available(itemID: String)
    case missing
    case unknown
}

actor LibraryIndexMemory {
    private var cached: JellyfinLibraryIndex?
    /// The server lists any titles for a provider ID filter, so later lookups
    /// go straight to its search.
    private(set) var ignoresProviderFilter = false

    func noteIgnoredProviderFilter() { ignoresProviderFilter = true }

    private var inFlight: Task<JellyfinLibraryIndex, Error>?

    func load(force: Bool, fetch: @escaping @Sendable () async throws -> JellyfinLibraryIndex) async throws -> JellyfinLibraryIndex {
        if !force, let cached, cached.updatedAt.timeIntervalSinceNow > -300 { return cached }
        if let inFlight { return try await inFlight.value }
        let task = Task { try await fetch() }
        inFlight = task
        defer { inFlight = nil }
        do {
            let result = try await task.value
            cached = result
            return result
        } catch {
            if let cached, !force { return cached }
            throw error
        }
    }
}

public struct ContinueWatchingEntry: Identifiable, Hashable, Codable, Sendable {
    public enum State: String, Codable, Sendable { case resume, nextUp }

    public let entry: CatalogEntry
    public let playableItem: MediaItem
    public let coordinates: EpisodeCoordinates?
    public let state: State
    public let positionSeconds: Double
    public let durationSeconds: Double

    public var id: String { entry.id }
    public var caption: String? { coordinates?.code }
    public var progress: Double? { state == .resume && durationSeconds > 0 ? min(1, positionSeconds / durationSeconds) : nil }
    public var timeLeft: TimeLeftLabel? {
        state == .resume && durationSeconds > 0 ? TimeLeftLabel(seconds: durationSeconds - positionSeconds) : nil
    }
    public var resumeMenuSubtitle: String? {
        let text = [caption, timeLeft?.label].compactMap { $0 }.joined(separator: " · ")
        return text.isEmpty ? nil : text
    }

    func stopped(at progress: WatchProgress) -> Self {
        Self(entry: entry, playableItem: playableItem, coordinates: coordinates, state: .resume,
             positionSeconds: progress.positionSeconds, durationSeconds: progress.durationSeconds)
    }
}

/// The parts of Home that load on their own.
public enum HomePart: Hashable, Sendable {
    /// The hero and the recently added rows.
    case recent
    case continueWatching
    case catalogs
}

public struct LibraryHomeContent: Hashable, Codable, Sendable {
    public var featured: [CatalogEntry]
    public var sections: [CatalogSection]
    public var continueWatching: [ContinueWatchingEntry]
    public var index: JellyfinLibraryIndex?
    /// What is still on its way in a first load, which shows each part as it
    /// arrives. Home draws a loading shape in its place. Never saved.
    public var pending: Set<HomePart> = []

    private enum CodingKeys: String, CodingKey {
        case featured, sections, continueWatching, index
    }

    public init(featured: [CatalogEntry] = [], sections: [CatalogSection] = [],
                continueWatching: [ContinueWatchingEntry] = [], index: JellyfinLibraryIndex? = nil,
                pending: Set<HomePart> = []) {
        self.featured = featured
        self.sections = sections
        self.continueWatching = continueWatching
        self.index = index
        self.pending = pending
    }
}

extension JellyfinService {
    public func loadLibraryIndex(force: Bool = false) async throws -> JellyfinLibraryIndex {
        let index = try await libraryIndexMemory.load(force: force) { [self] in
            var parameters = libraryParameters()
            parameters.includeItemTypes = [.movie, .series]
            parameters.fields = [.providerIDs]
            let result = try await client.send(Paths.getItems(parameters: parameters)) { request in
                request.timeoutInterval = 30
            }.value
            return JellyfinLibraryIndex(result.items ?? [])
        }
        try Task.checkCancellation()
        return index
    }

    public func findLibraryItem(kind: CatalogKind, imdbID: String, index: JellyfinLibraryIndex? = nil) async throws -> String? {
        guard imdbID.isIMDbID else { return nil }
        let known = if let index { index } else { try? await loadLibraryIndex() }
        try Task.checkCancellation()
        if let id = known?.itemID(kind: kind, imdbID: imdbID) { return id }
        if await !libraryIndexMemory.ignoresProviderFilter {
            let rows = try await libraryRows(kind: kind, filter: ("anyProviderIdEquals", "imdb.\(imdbID)"))
            // aiostreams ignores this filter and lists any titles, so a row with
            // another id means the server did not look. its search takes an imdb id.
            guard rows.contains(where: { $0.imdbID != imdbID }) else {
                return Self.exactLibraryMatch(rows, kind: kind, imdbID: imdbID)
            }
            await libraryIndexMemory.noteIgnoredProviderFilter()
        }
        let found = try await libraryRows(kind: kind, filter: ("searchTerm", imdbID))
        return Self.exactLibraryMatch(found, kind: kind, imdbID: imdbID)
    }

    private func libraryRows(kind: CatalogKind, filter: (String, String)) async throws -> [BaseItemDto] {
        var parameters = libraryParameters()
        parameters.includeItemTypes = [kind == .movie ? .movie : .series]
        parameters.fields = [.providerIDs]
        parameters.limit = 2
        var request = Paths.getItems(parameters: parameters)
        request.query = (request.query ?? []) + [filter]
        return try await client.send(request).value.items ?? []
    }

    /// What the library index says about a title, without asking the server
    /// about that one title. A card on screen uses it; the page it opens
    /// still checks with `libraryAvailability(for:)`, which also finds a
    /// title added in the last five minutes.
    public func indexedAvailability(for title: CatalogTitle) async -> LibraryAvailability {
        guard title.id.isIMDbID, let index = try? await loadLibraryIndex() else { return .unknown }
        return index.itemID(kind: title.kind, imdbID: title.id).map { .available(itemID: $0) } ?? .missing
    }

    public func libraryAvailability(for entry: CatalogEntry) async throws -> LibraryAvailability {
        if let id = entry.libraryItemID { return .available(itemID: id) }
        return try await libraryAvailability(for: entry.title)
    }

    public func libraryAvailability(for title: CatalogTitle, index: JellyfinLibraryIndex? = nil) async throws -> LibraryAvailability {
        do {
            if let id = try await findLibraryItem(kind: title.kind, imdbID: title.id, index: index) { return .available(itemID: id) }
            return .missing
        } catch {
            try Task.checkCancellation()
            return .unknown
        }
    }

    static func exactLibraryMatch(_ rows: [BaseItemDto], kind: CatalogKind, imdbID: String) -> String? {
        guard rows.count == 1, let row = rows.first, row.catalogKind == kind, row.imdbID == imdbID else { return nil }
        return row.id
    }

    /// The server's own poster, backdrop and logo for a library row, used
    /// when Jellyfin is the metadata source.
    public struct LibraryArtwork: Hashable, Sendable {
        public var poster: URL?
        public var backdrop: URL?
        public var logo: URL?
    }

    func libraryArtwork(_ dto: BaseItemDto) -> LibraryArtwork? {
        guard let item = Self.mediaItem(dto) else { return nil }
        return LibraryArtwork(poster: item.poster.flatMap { imageURL($0, maxWidth: 780) },
                              backdrop: item.backdrop.flatMap { imageURL($0, maxWidth: 1920) },
                              logo: item.logo.flatMap { imageURL($0, maxWidth: 1000) })
    }

    public func loadRecentlyAdded(kind: CatalogKind, limit: Int = 24, libraryArtwork useLibraryArtwork: Bool = false) async throws -> [CatalogEntry] {
        guard limit > 0 else { return [] }
        var parameters = libraryParameters()
        parameters.includeItemTypes = [kind == .movie ? .movie : .series]
        parameters.sortBy = [.dateCreated]
        parameters.sortOrder = [.descending]
        parameters.limit = limit
        parameters.fields = [.providerIDs, .genres, .overview]
        withCardImages(&parameters)
        let result = try await client.send(Paths.getItems(parameters: parameters)).value
        return Self.recentEntries(result.items ?? [], kind: kind, libraryArtwork: useLibraryArtwork) { self.libraryArtwork($0) }
    }

    /// Library movies and shows whose names match `term`, as Search cards.
    /// Search lists them with the catalog's results, so it finds titles the
    /// catalog does not list and titles with no IMDb ID.
    public func searchLibrary(term: String, limit: Int = 24, libraryArtwork useLibraryArtwork: Bool = false) async throws -> [CatalogEntry] {
        guard limit > 0, let term = term.nonBlank else { return [] }
        var parameters = libraryParameters()
        parameters.searchTerm = term
        parameters.includeItemTypes = [.movie, .series]
        parameters.limit = limit
        parameters.fields = [.providerIDs, .genres, .overview]
        withCardImages(&parameters)
        let result = try await client.send(Paths.getItems(parameters: parameters)) { request in
            // a slow server must not hold the catalog's results back for long.
            request.timeoutInterval = 10
        }.value
        return Self.searchEntries(result.items ?? [], libraryArtwork: useLibraryArtwork) { self.libraryArtwork($0) }
    }

    public func loadContinueWatching(index: JellyfinLibraryIndex, includeNextUp: Bool = true,
                                     libraryArtwork useLibraryArtwork: Bool = false) async throws -> [ContinueWatchingEntry] {
        let (resume, next) = try await loadWatchingItems(includeNextUp: includeNextUp)
        let items = Self.continueWatching(resume: resume, nextUp: next, index: index,
                                          libraryArtwork: useLibraryArtwork) { self.libraryArtwork($0) }
        try Task.checkCancellation()
        return items
    }

    /// The titles in progress and the next episodes, as the server lists them.
    private func loadWatchingItems(includeNextUp: Bool) async throws -> (resume: [BaseItemDto], next: [BaseItemDto]) {
        async let resume = loadResumeItems()
        async let next = includeNextUp ? (try? loadNextUpItems()) ?? [] : []
        return try await (resume, next)
    }

    /// An answer Home waits for.
    private enum HomeArrival: Sendable {
        case recent(movies: [CatalogEntry], shows: [CatalogEntry])
        case index(JellyfinLibraryIndex?)
        case watching((resume: [BaseItemDto], next: [BaseItemDto])?)
        case discovery([CatalogSection]?)
    }

    /// `libraryOnly` keeps a discovery row only where it has at least three
    /// library titles, as the mobile store build does. Without it, every
    /// discovery row shows in full, as Home does when signed out.
    ///
    /// `onPart` gets Home each time another part of it lands, until the last
    /// one, which is in the returned content.
    public func loadLibraryHome(metadata: MetadataClient = .init(), cached: LibraryHomeContent? = nil,
                                includeNextUp: Bool = true, libraryOnly: Bool = true,
                                onPart: (@MainActor @Sendable (LibraryHomeContent) -> Void)? = nil) async throws -> LibraryHomeContent {
        // With Jellyfin as the source, library cards show the server's
        // artwork, as the title pages they open do.
        let libraryArtwork = metadata.usesLibraryMetadata
        return try await withThrowingTaskGroup(of: HomeArrival.self) { group in
            group.addTask {
                async let movies = self.loadRecentlyAdded(kind: .movie, libraryArtwork: libraryArtwork)
                async let shows = self.loadRecentlyAdded(kind: .series, libraryArtwork: libraryArtwork)
                return try await .recent(movies: movies, shows: shows)
            }
            group.addTask { .index(try? await self.loadLibraryIndex()) }
            // asked for with the rest. it needs the library list only to name its shows, and that list is the slowest answer.
            group.addTask { .watching(try? await self.loadWatchingItems(includeNextUp: includeNextUp)) }
            group.addTask { .discovery(try? await metadata.discoverySections()) }

            var home = LibraryHomeContent(pending: [.recent, .continueWatching, .catalogs])
            var librarySections: [CatalogSection] = []
            // the outer nil is an answer still on its way, the inner one a failed request.
            var index: JellyfinLibraryIndex??
            var watching: (resume: [BaseItemDto], next: [BaseItemDto])??
            var discovery: [CatalogSection]??
            for try await arrival in group {
                let waited = home.pending
                switch arrival {
                case let .recent(movies, shows):
                    librarySections = [
                        CatalogSection(id: "jellyfin:recent-movies", name: "Recently added movies", items: movies),
                        CatalogSection(id: "jellyfin:recent-shows", name: "Recently added shows", items: shows),
                    ].filter { !$0.items.isEmpty }
                    home.featured = Self.featuredEntries(movies: movies, shows: shows)
                    home.sections = librarySections
                    home.pending.remove(.recent)
                case let .index(loaded):
                    index = .some(loaded ?? cached?.index)
                    home.index = loaded ?? cached?.index
                case let .watching(loaded): watching = .some(loaded)
                case let .discovery(loaded): discovery = .some(loaded)
                }
                if home.pending.contains(.continueWatching), let watching {
                    func entries(_ index: JellyfinLibraryIndex) -> [ContinueWatchingEntry] {
                        Self.continueWatching(resume: watching?.resume ?? [], nextUp: watching?.next ?? [], index: index,
                                              libraryArtwork: libraryArtwork) { self.libraryArtwork($0) }
                    }
                    if watching != nil, entries(.init()).isEmpty {
                        // nobody is watching anything: the library list would not change that.
                        home.pending.remove(.continueWatching)
                    } else if let index {
                        home.continueWatching = (watching == nil ? nil : index.map(entries)) ?? cached?.continueWatching ?? []
                        home.pending.remove(.continueWatching)
                    }
                }
                // under the recent rows, so they wait for those and never push them down.
                if home.pending.contains(.catalogs), !home.pending.contains(.recent), let index, let discovery {
                    home.sections = librarySections + catalogSections(discovery, index: index, cached: cached, shown: librarySections,
                                                                      libraryOnly: libraryOnly)
                    home.pending.remove(.catalogs)
                }
                if home.pending != waited, !home.pending.isEmpty, let onPart {
                    try Task.checkCancellation()
                    await onPart(home)
                }
            }
            try Task.checkCancellation()
            return home
        }
    }

    /// The discovery rows. `discovery` is nil when they could not load.
    private func catalogSections(_ discovery: [CatalogSection]?, index: JellyfinLibraryIndex?, cached: LibraryHomeContent?,
                                 shown: [CatalogSection], libraryOnly: Bool) -> [CatalogSection] {
        if !libraryOnly {
            // Library titles open their library page; the rest open the
            // provider's title page. A failed fetch keeps the cached rows.
            let rows = discovery ?? (cached?.sections ?? []).compactMap { section in
                section.id.hasPrefix("catalog:")
                    ? CatalogSection(id: String(section.id.dropFirst("catalog:".count)), name: section.name, items: section.items)
                    : nil
            }
            return rows.map {
                CatalogSection(id: "catalog:\($0.id)", name: $0.name, items: mapToLibrary($0.items, index: index))
            }
        }
        if let discovery, let index {
            return Self.libraryDiscoverySections(discovery, index: index, shown: shown)
        }
        // Recheck cached matches against the refreshed index and recent rail.
        let previous = (cached?.sections ?? []).filter { $0.id.hasPrefix("library:") }
        let original = previous.map { CatalogSection(id: String($0.id.dropFirst("library:".count)), name: $0.name, items: $0.items) }
        return index.map { Self.libraryDiscoverySections(original, index: $0, shown: shown) } ?? []
    }

    /// The Home hero's titles. A slide is a full-width backdrop, so a title
    /// without one (often a home video with no IMDb ID) stays on its row.
    static func featuredEntries(movies: [CatalogEntry], shows: [CatalogEntry]) -> [CatalogEntry] {
        Array(interleave(movies, shows).filter { $0.title.backdrop != nil }.prefix(HomeLayout.heroLimit))
    }

    static func libraryDiscoverySections(_ sections: [CatalogSection], index: JellyfinLibraryIndex,
                                         shown: [CatalogSection], minimum: Int = 3) -> [CatalogSection] {
        let shownIDs = Set(shown.flatMap(\.items).map(\.id))
        return sections.compactMap { section in
            let matches = mapToLibrary(section.items, index: index).filter { $0.libraryItemID != nil && !shownIDs.contains($0.id) }
            guard matches.count >= minimum else { return nil }
            return CatalogSection(id: "library:\(section.id)", name: section.name, items: matches)
        }
    }

    /// A library movie or show as a card. A title with no IMDb ID keeps its
    /// item ID as its title ID, so it still shows on Home and in Search.
    /// Its art always comes from the server, because the catalog art
    /// services look titles up by IMDb ID.
    static func libraryEntry(_ row: BaseItemDto, kind: CatalogKind, libraryArtwork: Bool,
                             artwork: (BaseItemDto) -> LibraryArtwork?) -> CatalogEntry? {
        guard row.catalogKind == kind, !row.looksLikeLiveChannel, let id = row.id, let name = row.name?.nonBlank else { return nil }
        let imdb = row.imdbID
        var title = CatalogTitle(id: imdb ?? id, kind: kind, name: name)
        if let imdb, !libraryArtwork {
            title.poster = metahubArtwork("poster", size: "small", id: imdb)
            title.backdrop = metahubArtwork("background", id: imdb)
            title.logo = metahubArtwork("logo", id: imdb)
        } else {
            let server = artwork(row)
            title.poster = server?.poster
            title.backdrop = server?.backdrop
            title.logo = server?.logo
        }
        title.overview = row.overview?.nonBlank
        title.year = row.productionYear
        title.releaseInfo = row.productionYear.map(String.init)
        title.certification = row.officialRating?.nonBlank
        title.genres = row.genres?.compactMap(\.nonBlank)
        return CatalogEntry(title: title, libraryItemID: id)
    }

    /// `libraryArtwork` gives every card the server's art, as the Jellyfin
    /// metadata source does. Otherwise only titles with no IMDb ID use it.
    static func recentEntries(_ rows: [BaseItemDto], kind: CatalogKind, libraryArtwork: Bool = false,
                              artwork: (BaseItemDto) -> LibraryArtwork? = { _ in nil }) -> [CatalogEntry] {
        unique(rows.compactMap { libraryEntry($0, kind: kind, libraryArtwork: libraryArtwork, artwork: artwork) }, by: \.id)
    }

    static func searchEntries(_ rows: [BaseItemDto], libraryArtwork: Bool = false,
                              artwork: (BaseItemDto) -> LibraryArtwork? = { _ in nil }) -> [CatalogEntry] {
        unique(rows.compactMap { row in
            row.catalogKind.flatMap { libraryEntry(row, kind: $0, libraryArtwork: libraryArtwork, artwork: artwork) }
        }, by: \.id)
    }

    static func continueWatching(resume: [BaseItemDto], nextUp: [BaseItemDto], index: JellyfinLibraryIndex,
                                 libraryArtwork: Bool = false,
                                 artwork: (BaseItemDto) -> LibraryArtwork? = { _ in nil }) -> [ContinueWatchingEntry] {
        var movieIMDb: [String: String] = [:]
        var seriesIMDb: [String: String] = [:]
        for (imdb, id) in index.movies.sorted(by: { $0.key < $1.key }) { movieIMDb[id] = movieIMDb[id] ?? imdb }
        for (imdb, id) in index.series.sorted(by: { $0.key < $1.key }) { seriesIMDb[id] = seriesIMDb[id] ?? imdb }
        func entry(_ dto: BaseItemDto, state: ContinueWatchingEntry.State) -> ContinueWatchingEntry? {
            guard let item = mediaItem(dto), dto.locationType != .virtual else { return nil }
            let position = secondsFromTicks(dto.userData?.playbackPositionTicks)
            guard state == .nextUp || position > 0 else { return nil }
            let title: CatalogTitle
            let titleID: String
            let imdb: String?
            let coordinates = dto.episodeCoordinates
            // a title with no IMDb ID keeps its item ID, as on the recent rows.
            if item.kind == .movie, state == .resume, let name = dto.name?.nonBlank {
                imdb = dto.imdbID ?? movieIMDb[item.id]
                titleID = item.id
                title = CatalogTitle(id: imdb ?? item.id, kind: .movie, name: name)
            } else if item.kind == .episode, coordinates != nil, let seriesID = dto.seriesID, let name = dto.seriesName?.nonBlank {
                imdb = seriesIMDb[seriesID]
                titleID = seriesID
                title = CatalogTitle(id: imdb ?? seriesID, kind: .series, name: name)
            } else { return nil }
            var artworkTitle = title
            if let imdb, !libraryArtwork {
                artworkTitle.backdrop = metahubArtwork("background", id: imdb)
            } else {
                // An episode's row carries its show's backdrop and logo.
                let server = artwork(dto)
                artworkTitle.backdrop = server?.backdrop
                artworkTitle.logo = server?.logo
            }
            return ContinueWatchingEntry(entry: CatalogEntry(title: artworkTitle, libraryItemID: titleID), playableItem: item,
                                         coordinates: coordinates, state: state, positionSeconds: state == .resume ? position : 0,
                                         durationSeconds: secondsFromTicks(dto.runTimeTicks))
        }
        let merged = resume.compactMap { entry($0, state: .resume) } + nextUp.compactMap { entry($0, state: .nextUp) }
        return Array(unique(merged, by: \.id).prefix(24))
    }

    private func loadResumeItems() async throws -> [BaseItemDto] {
        var parameters = Paths.GetResumeItemsParameters()
        parameters.userID = session.userID
        parameters.limit = 24
        parameters.mediaTypes = [.video]
        parameters.enableUserData = true
        parameters.fields = [.providerIDs]
        parameters.enableTotalRecordCount = false
        var request = Paths.getResumeItems(parameters: parameters)
        do {
            return try await client.send(request).value.items ?? []
        } catch APIError.unacceptableStatusCode(404) {
            request.url = URL(string: "/Users/\(session.userID)/Items/Resume")
            return try await client.send(request).value.items ?? []
        }
    }

    /// Asks for the image tags a card draws, one of each kind. The library
    /// index leaves them out to stay small.
    private func withCardImages(_ parameters: inout Paths.GetItemsParameters) {
        parameters.enableImages = true
        parameters.imageTypeLimit = 1
        parameters.enableImageTypes = [.primary, .backdrop, .logo]
    }

    private func libraryParameters() -> Paths.GetItemsParameters {
        var parameters = Paths.GetItemsParameters()
        parameters.userID = session.userID
        parameters.isRecursive = true
        parameters.enableImages = false
        parameters.enableUserData = false
        parameters.enableTotalRecordCount = false
        return parameters
    }
}
