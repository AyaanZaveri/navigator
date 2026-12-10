import Foundation
import Observation

@MainActor
@Observable
public final class HomeStore {
    public private(set) var content: LibraryHomeContent?
    public private(set) var isRefreshing = false
    public private(set) var error: String?

    private let cache: StartupCache
    private let library: JellyfinService?
    private let scope: StartupCache.Scope
    private let metadata: MetadataClient
    private let titleRevision: Int
    private let includeNextUp: Bool
    private let libraryOnly: Bool
    private var generation = 0
    private var hiddenEpisodeIDs: [String] = []
    private var updatedAt: Date?
    private var isActive = true

    public init(library: JellyfinService? = nil, metadata: MetadataClient = .init(), titleRevision: Int = 0,
                cache: StartupCache = .shared, includeNextUp: Bool = true, libraryOnly: Bool = true) {
        self.library = library
        self.metadata = metadata
        self.titleRevision = titleRevision
        self.cache = cache
        self.includeNextUp = includeNextUp
        self.libraryOnly = libraryOnly
        scope = library.map { StartupCache.Scope(session: $0.session) } ?? .publicDiscovery
    }

    /// Publishes the disk snapshot before any network work.
    public func restore() async {
        guard isActive, content == nil,
              let cached = await cache.homeRecord(scope: scope, titleRevision: titleRevision),
              // Rows saved under the other catalog setting are not this Home.
              (cached.libraryOnly ?? true) == libraryOnly || library == nil,
              isActive, content == nil else { return }
        hiddenEpisodeIDs = cached.hiddenEpisodeIDs
        updatedAt = cached.updatedAt
        var restored = cached.content
        if !includeNextUp { restored.continueWatching.removeAll { $0.state == .nextUp } }
        content = restored
    }

    public func load(force: Bool = false) async {
        guard isActive else { return }
        await restore()
        if !force, let updatedAt, updatedAt.timeIntervalSinceNow > (library == nil ? -300 : -60) { return }
        await refresh()
    }

    public func refresh() async {
        guard isActive, !isRefreshing else { return }
        generation += 1
        let request = generation
        isRefreshing = true
        error = nil
        defer { if generation == request { isRefreshing = false } }
        do {
            var result = if let library {
                try await library.loadLibraryHome(metadata: metadata, cached: content, includeNextUp: includeNextUp,
                                                  libraryOnly: libraryOnly)
            } else {
                try await metadata.loadPublicHome()
            }
            try Task.checkCancellation()
            guard isActive, generation == request else { return }
            let resumed = Set(result.continueWatching.filter { $0.state == .resume }.map(\.playableItem.id))
            hiddenEpisodeIDs.removeAll { resumed.contains($0) }
            result.continueWatching.removeAll { $0.state == .nextUp && hiddenEpisodeIDs.contains($0.playableItem.id) }
            content = result
            updatedAt = .now
            await persist()
        } catch {
            guard generation == request, !Task.isCancelled else { return }
            self.error = error.localizedDescription
        }
    }

    public func removeFromContinueWatching(_ entry: ContinueWatchingEntry) async throws {
        guard isActive, let library else { return }
        let request = generation
        _ = try await library.removeFromContinueWatching(itemID: entry.playableItem.id)
        guard isActive else { return }
        if entry.playableItem.kind == .episode, !hiddenEpisodeIDs.contains(entry.playableItem.id) {
            hiddenEpisodeIDs = Array((hiddenEpisodeIDs + [entry.playableItem.id]).suffix(96))
        }
        await remove(entry, since: request)
    }

    public func markPlayed(_ entry: ContinueWatchingEntry) async throws {
        guard isActive, let library else { return }
        let request = generation
        try await library.setPlayed(true, itemID: entry.playableItem.id)
        guard isActive else { return }
        await remove(entry, since: request)
    }

    private func remove(_ entry: ContinueWatchingEntry, since request: Int) async {
        // An in-flight refresh may have fetched the old resume list.
        if isRefreshing || generation != request {
            generation += 1
            isRefreshing = false
        }
        content?.continueWatching.removeAll { $0.id == entry.id }
        await persist()
    }

    /// Call when a new store replaces this one. Its cache stays, and an
    /// in-flight refresh cannot publish or save.
    public func retire() {
        isActive = false
        generation += 1
        isRefreshing = false
    }

    /// Call when the account signs out. An in-flight refresh cannot restore its data.
    public func clear() async {
        isActive = false
        generation += 1
        isRefreshing = false
        content = nil
        error = nil
        updatedAt = nil
        hiddenEpisodeIDs = []
        try? await cache.clearHome(scope: scope)
    }

    private func persist() async {
        guard let content else { return }
        try? await cache.saveHomeRecord(.init(scope: scope, revision: titleRevision, updatedAt: updatedAt ?? .now,
                                              content: content, hiddenEpisodeIDs: hiddenEpisodeIDs, libraryOnly: libraryOnly))
    }
}
