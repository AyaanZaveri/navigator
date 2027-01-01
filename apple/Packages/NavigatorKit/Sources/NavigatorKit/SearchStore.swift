import Foundation
import Observation

public enum SearchFilter: String, CaseIterable, Codable, Sendable {
    case all
    case movie
    case series
    /// Channels and programs. They are in `LiveSearchStore`, and no title is one.
    case live

    /// All keeps the default movie suggestions. TV shows has its own feed.
    public var discoveryKind: CatalogKind { self == .series ? .series : .movie }
}

/// Keep the last Live TV menu choice when the viewer switches to a title filter.
public struct SearchMode: Equatable, Codable, Sendable {
    public let filter: SearchFilter
    public let prefersSports: Bool

    public init(filter: SearchFilter = .all, prefersSports: Bool = false) {
        self.filter = filter
        self.prefersSports = prefersSports
    }

    /// A guide link or unavailable source can change the screen without changing the preference.
    public func displayed(hasLiveTV: Bool, linked: Bool) -> Self {
        if linked && hasLiveTV { return Self(filter: .live) }
        if filter == .live && !hasLiveTV { return Self(filter: .all, prefersSports: prefersSports) }
        return self
    }
}

public struct SearchResults: Equatable, Sendable {
    public let term: String
    public let all: [CatalogEntry]
    /// A title is called what the viewer typed. One without a poster or a year is mostly an obscure entry and does not count.
    public let hasNamesake: Bool
    public var movieCount: Int { all.count { $0.title.kind == .movie } }
    public var seriesCount: Int { all.count { $0.title.kind == .series } }

    public init(term: String, movies: [CatalogEntry] = [], series: [CatalogEntry] = []) {
        self.term = term
        let normalized = Self.normalized(term)
        let mixed = interleave(movies, series)
        let query = LiveQuery(term)
        hasNamesake = query.map { query in mixed.contains { $0.title.hasPoster && $0.title.year != nil && query.fit($0.title.name) == .exact } } ?? false
        // a catalog also answers with names that are one letter off: "lakers" finds Takers. they go behind the titles that
        // have the word. a search with no such title can be a typing mistake, so there the catalog's order stays.
        let hasWord = query.map { query in mixed.contains { query.fit($0.title.name) != nil } } ?? false
        let typed = LiveQuery.words(term).filter { $0.count >= 5 }
        func isLookalike(_ entry: CatalogEntry) -> Bool {
            guard hasWord, query?.fit(entry.title.name) == nil else { return false }
            return LiveQuery.words(entry.title.name).contains { word in typed.contains { LiveQuery.isOneLetterOff($0, word) } }
        }
        // "spurs" also finds Zodiac, since its German name has "Spur" in it. several words are mostly a whole name in another
        // language, "la casa de papel" is Money Heist, so there the catalog knows better.
        let isOneWord = LiveQuery.words(term).count == 1
        func points(_ entry: CatalogEntry) -> Int {
            let name = entry.title.name, isOwn = entry.libraryItemID != nil, isExact = !normalized.isEmpty && Self.normalized(name) == normalized
            var points = 0
            // own titles lead: on a Jellyfin client, Search is mostly for finding them.
            if isOwn { points += 100 }
            if isExact { points += 50 }
            // a catalog title with no poster is mostly an obscure entry.
            if !isOwn, !isExact, !entry.title.hasPoster { points -= 300 }
            if isLookalike(entry) { points -= isOwn ? 90 : 400 }
            guard isOneWord, !isExact, let query else { return points }
            if query.fit(name) == nil, !query.hasSingular(in: name) { points -= 150 }
            return points
        }
        all = mixed.map { ($0, points($0)) }.enumerated().sorted { ($0.element.1, $1.offset) > ($1.element.1, $0.offset) }.map(\.element.0)
    }

    public func items(for filter: SearchFilter) -> [CatalogEntry] {
        switch filter {
        case .all: all
        case .movie: all.filter { $0.title.kind == .movie }
        case .series: all.filter { $0.title.kind == .series }
        case .live: []
        }
    }

    private static func normalized(_ text: String) -> String {
        text.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCompatibilityMapping.lowercased()
    }
}

private extension CatalogTitle {
    var hasPoster: Bool { poster != nil || textlessPoster != nil }
}

extension SearchResults {
    /// One kind's Search list: the library's matches first, then the
    /// catalog's other titles. A title on both lists keeps its library item.
    /// It keeps the catalog's card unless Jellyfin is the metadata source,
    /// so its art matches the other cards.
    static func merged(library: [CatalogEntry], catalog: [CatalogEntry], preferLibrary: Bool) -> [CatalogEntry] {
        var catalogByID: [String: CatalogEntry] = [:]
        for entry in catalog where catalogByID[entry.id] == nil { catalogByID[entry.id] = entry }
        let front = library.map { hit -> CatalogEntry in
            guard !preferLibrary, var match = catalogByID[hit.id] else { return hit }
            match.libraryItemID = hit.libraryItemID
            return match
        }
        let shown = Set(front.map(\.id))
        return unique(front + catalog.filter { !shown.contains($0.id) }, by: \.id)
    }
}

/// The Search results so far from the catalog and the library. Each answer
/// publishes the merged list for its kind, so neither side waits on the other.
private actor SearchMerge {
    private let preferLibrary: Bool
    private let onResults: (@Sendable (CatalogKind, [CatalogEntry]) async -> Void)?
    private var library: [CatalogEntry] = []
    private var catalog: [CatalogKind: [CatalogEntry]] = [:]

    init(preferLibrary: Bool, onResults: (@Sendable (CatalogKind, [CatalogEntry]) async -> Void)?) {
        self.preferLibrary = preferLibrary
        self.onResults = onResults
    }

    func setLibrary(_ hits: [CatalogEntry]) async {
        library = hits
        for kind in CatalogKind.allCases { await publish(kind) }
    }

    func setCatalog(_ kind: CatalogKind, _ entries: [CatalogEntry]) async {
        catalog[kind] = entries
        await publish(kind)
    }

    private func publish(_ kind: CatalogKind) async {
        guard let onResults, !Task.isCancelled else { return }
        let merged = SearchResults.merged(library: library.filter { $0.title.kind == kind }, catalog: catalog[kind] ?? [],
                                          preferLibrary: preferLibrary)
        guard !merged.isEmpty else { return }
        await onResults(kind, merged)
    }
}

extension MetadataClient {
    /// Searches the catalog and, when signed in, the Jellyfin library. The
    /// library's matches come first. Search still answers from the library
    /// when the catalog cannot be reached.
    public func searchTitles(query: String, library: JellyfinService? = nil, index: JellyfinLibraryIndex? = nil,
                             onResults: (@Sendable (CatalogKind, [CatalogEntry]) async -> Void)? = nil) async throws -> SearchResults {
        guard let term = query.nonBlank else { return SearchResults(term: "") }
        let preferLibrary = usesLibraryMetadata
        let merge = SearchMerge(preferLibrary: preferLibrary, onResults: onResults)
        async let movies = try? searchKind(.movie, term: term, index: index, merge: merge)
        async let series = try? searchKind(.series, term: term, index: index, merge: merge)
        async let libraryHits: [CatalogEntry]? = {
            guard let library, let hits = try? await library.searchLibrary(term: term, libraryArtwork: preferLibrary) else { return nil }
            await merge.setLibrary(hits)
            return hits
        }()
        async let libraryIndex = index == nil ? try? library?.loadLibraryIndex() : nil
        let (movieTitles, seriesTitles, hits, fetchedIndex) = await (movies, series, libraryHits, libraryIndex)
        try Task.checkCancellation()
        let found = hits ?? []
        guard movieTitles != nil || seriesTitles != nil || !found.isEmpty else { throw CatalogError.unavailable }
        let known = index ?? fetchedIndex
        func list(_ kind: CatalogKind, _ catalog: [CatalogEntry]?) -> [CatalogEntry] {
            SearchResults.merged(library: found.filter { $0.title.kind == kind }, catalog: mapToLibrary(catalog ?? [], index: known),
                                 preferLibrary: preferLibrary)
        }
        return SearchResults(term: term, movies: list(.movie, movieTitles), series: list(.series, seriesTitles))
    }

    private func searchKind(_ kind: CatalogKind, term: String, index: JellyfinLibraryIndex?, merge: SearchMerge) async throws -> [CatalogEntry] {
        let titles = try await search(kind: kind, query: term) { titles in
            guard !Task.isCancelled else { return }
            await merge.setCatalog(kind, titles.map { index?.entry($0) ?? CatalogEntry(title: $0) })
        }
        let entries = titles.map { index?.entry($0) ?? CatalogEntry(title: $0) }
        try Task.checkCancellation()
        if !entries.isEmpty { await merge.setCatalog(kind, entries) }
        return entries
    }
}

@MainActor
@Observable
public final class SearchStore {
    public enum Phase: Equatable, Sendable {
        case idle, loading, results, empty, filteredEmpty, failed
    }

    public private(set) var results = SearchResults(term: "")
    public private(set) var filter: SearchFilter = .all
    public private(set) var phase: Phase = .idle
    public private(set) var error: String?
    public private(set) var discovery: CatalogSection?
    /// A request for the next filter can still be in flight or have failed.
    public var matchingDiscovery: CatalogSection? {
        discovery?.items.first?.title.kind == filter.discoveryKind ? discovery : nil
    }

    public var items: [CatalogEntry] { phase == .idle ? matchingDiscovery?.items ?? [] : results.items(for: filter) }

    private var generation = 0
    private var partial: [CatalogKind: [CatalogEntry]] = [:]
    public private(set) var isSearching = false

    public init() {}

    public func loadDiscovery(metadata: MetadataClient = .init(), kind: CatalogKind = .movie, index: JellyfinLibraryIndex? = nil) async throws {
        let section = try await metadata.searchDiscovery(kind: kind, index: index)
        try Task.checkCancellation()
        discovery = section
    }

    public func selectFilter(_ filter: SearchFilter) {
        self.filter = filter
        if isSearching {
            phase = results.items(for: filter).isEmpty ? .loading : .results
        } else {
            switch phase {
            case .empty, .filteredEmpty, .results: updateResultPhase()
            default: break
            }
        }
    }

    public func search(_ query: String, metadata: MetadataClient = .init(), library: JellyfinService? = nil,
                       index: JellyfinLibraryIndex? = nil) async {
        generation += 1
        let request = generation
        error = nil
        partial = [:]
        let term = query.nonBlank ?? ""
        results = SearchResults(term: term)
        isSearching = !term.isEmpty
        phase = term.isEmpty ? .idle : .loading
        guard !term.isEmpty else { return }
        defer { if request == generation { isSearching = false } }
        do {
            try await Task.sleep(for: .milliseconds(300))
            guard request == generation else { return }
            let response = try await metadata.searchTitles(query: term, library: library, index: index) { [weak self] kind, entries in
                await self?.publishPartial(kind, entries: entries, term: term, request: request)
            }
            guard request == generation else { return }
            results = response
            updateResultPhase()
        } catch {
            guard request == generation else { return }
            if Task.isCancelled { phase = .idle }
            else {
                self.error = error.localizedDescription
                phase = .failed
            }
        }
    }

    private func publishPartial(_ kind: CatalogKind, entries: [CatalogEntry], term: String, request: Int) {
        guard request == generation else { return }
        partial[kind] = entries
        results = SearchResults(term: term, movies: partial[.movie] ?? [], series: partial[.series] ?? [])
        phase = results.items(for: filter).isEmpty ? .loading : .results
    }

    private func updateResultPhase() {
        phase = results.all.isEmpty ? .empty : results.items(for: filter).isEmpty ? .filteredEmpty : .results
    }
}
