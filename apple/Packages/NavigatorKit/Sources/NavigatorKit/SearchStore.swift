import Foundation
import Observation

public enum SearchFilter: String, CaseIterable, Codable, Sendable {
    case all
    case movie
    case series
}

public struct SearchResults: Equatable, Sendable {
    public let term: String
    public let all: [CatalogEntry]
    public var movieCount: Int { all.count { $0.title.kind == .movie } }
    public var seriesCount: Int { all.count { $0.title.kind == .series } }

    public init(term: String, movies: [CatalogEntry] = [], series: [CatalogEntry] = []) {
        self.term = term
        let normalized = Self.normalized(term)
        let mixed = interleave(movies, series)
        if normalized.isEmpty {
            all = mixed
        } else {
            all = mixed.filter { Self.normalized($0.title.name) == normalized }
                + mixed.filter { Self.normalized($0.title.name) != normalized }
        }
    }

    public func items(for filter: SearchFilter) -> [CatalogEntry] {
        switch filter {
        case .all: all
        case .movie: all.filter { $0.title.kind == .movie }
        case .series: all.filter { $0.title.kind == .series }
        }
    }

    private static func normalized(_ text: String) -> String {
        text.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCompatibilityMapping.lowercased()
    }
}

extension MetadataClient {
    public func searchTitles(query: String, library: JellyfinService? = nil, index: JellyfinLibraryIndex? = nil,
                             onResults: (@Sendable (CatalogKind, [CatalogEntry]) async -> Void)? = nil) async throws -> SearchResults {
        guard let term = query.nonBlank else { return SearchResults(term: "") }
        async let movies = try? searchKind(.movie, term: term, index: index, onResults: onResults)
        async let series = try? searchKind(.series, term: term, index: index, onResults: onResults)
        async let libraryIndex = index == nil ? try? library?.loadLibraryIndex() : nil
        let (movieTitles, seriesTitles, fetchedIndex) = await (movies, series, libraryIndex)
        try Task.checkCancellation()
        guard movieTitles != nil || seriesTitles != nil else { throw CatalogError.unavailable }
        let known = index ?? fetchedIndex
        return SearchResults(term: term, movies: mapToLibrary(movieTitles ?? [], index: known), series: mapToLibrary(seriesTitles ?? [], index: known))
    }

    private func searchKind(_ kind: CatalogKind, term: String, index: JellyfinLibraryIndex?,
                            onResults: (@Sendable (CatalogKind, [CatalogEntry]) async -> Void)?) async throws -> [CatalogEntry] {
        let titles = try await search(kind: kind, query: term) { titles in
            guard !Task.isCancelled, let onResults else { return }
            await onResults(kind, titles.map { index?.entry($0) ?? CatalogEntry(title: $0) })
        }
        let entries = titles.map { index?.entry($0) ?? CatalogEntry(title: $0) }
        try Task.checkCancellation()
        if !entries.isEmpty, let onResults { await onResults(kind, entries) }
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
    public var items: [CatalogEntry] { phase == .idle ? discovery?.items ?? [] : results.items(for: filter) }

    private var generation = 0
    private var partial: [CatalogKind: [CatalogEntry]] = [:]
    public private(set) var isSearching = false

    public init() {}

    public func loadDiscovery(metadata: MetadataClient = .init(), index: JellyfinLibraryIndex? = nil) async throws {
        let section = try await metadata.searchDiscovery(index: index)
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
        filter = .all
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
