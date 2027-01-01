import Foundation
import Observation

/// Home's rows for the signed-in library, or public discovery while signed
/// out. It draws the disk snapshot first, then refreshes from the network.
/// With no snapshot, each part of Home shows as it arrives.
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
        var restored = cached.content
        if !includeNextUp { restored.continueWatching.removeAll { $0.state == .nextUp } }
        // the saved card art and provider copies go into memory before the
        // rows publish, so the first frame draws composed posters and the
        // provider's hero art, not the summary's and then a swap.
        await metadata.restoreCardArtwork()
        for title in providerTitles(restored) {
            _ = await metadata.cachedTitle(kind: title.kind, imdbID: title.id)
        }
        guard isActive, content == nil else { return }
        hiddenEpisodeIDs = cached.hiddenEpisodeIDs
        updatedAt = cached.updatedAt
        content = restored
    }

    /// The hero and Continue Watching titles that load the provider's copy
    /// (see `loadHomeDetail`). With Jellyfin as the source, library titles
    /// keep the server's copy.
    private func providerTitles(_ content: LibraryHomeContent) -> [CatalogTitle] {
        let shown = content.featured + content.continueWatching.map(\.entry)
        return shown.filter { !(metadata.usesLibraryMetadata && $0.libraryItemID != nil) }.map(\.title)
    }

    /// Titles whose poster cards look up card art, most visible first: the
    /// first eight of every row, then the rest. Library rows drawn with the
    /// server's art are skipped (HomeView's `showsServerArtwork`).
    nonisolated static func cardArtworkTitles(_ content: LibraryHomeContent, usesLibraryMetadata: Bool,
                                              visible: Int = 8) -> (first: [CatalogTitle], rest: [CatalogTitle]) {
        let rows = content.sections
            .filter { !($0.id.hasPrefix("jellyfin:") && usesLibraryMetadata) }
            .map { $0.items.map(\.title) }
        return (rows.flatMap { $0.prefix(visible) }, rows.flatMap { $0.dropFirst(visible) })
    }

    /// Finds the card art for the new rows before they publish, so cards
    /// draw composed from their first frame. Waits for the visible titles
    /// up to `deadline`; the rest keep loading into the shared cache.
    private func prefetchCardArtwork(_ content: LibraryHomeContent, deadline: Duration) async {
        guard metadata.findsCardArtwork else { return }
        let (first, rest) = Self.cardArtworkTitles(content, usesLibraryMetadata: metadata.usesLibraryMetadata)
        let metadata = metadata
        let visible = Task { await metadata.prefetchCardArtwork(first) }
        // unstructured, so the rows below the fold fill after this returns.
        Task { await visible.value; await metadata.prefetchCardArtwork(rest) }
        await TaskDeadline.wait(for: visible, within: deadline)
    }

    public func load(force: Bool = false) async {
        guard isActive else { return }
        await restore()
        if !force, let updatedAt, updatedAt.timeIntervalSinceNow > (library == nil ? -300 : -60) {
            // a recent snapshot skips the network, but rows saved before
            // their card art was found still fill it in now.
            if let content { Task { await prefetchCardArtwork(content, deadline: .zero) } }
            return
        }
        await refresh()
    }

    public func refresh() async {
        guard isActive, !isRefreshing else { return }
        generation += 1
        let request = generation
        isRefreshing = true
        error = nil
        defer { if generation == request { isRefreshing = false } }
        // with whole rows on screen, a refresh replaces them once, when it has everything.
        let isFirstLoad = content?.pending.isEmpty != true
        do {
            let loaded = if let library {
                try await library.loadLibraryHome(metadata: metadata, cached: content, includeNextUp: includeNextUp,
                                                  libraryOnly: libraryOnly) { [weak self] part in
                    guard let self, isFirstLoad, isActive, generation == request else { return }
                    showPart(part)
                }
            } else {
                try await metadata.loadPublicHome()
            }
            try Task.checkCancellation()
            guard isActive, generation == request else { return }
            if !isFirstLoad {
                // the old rows stay on screen meanwhile, so there is time to wait.
                await prefetchCardArtwork(loaded, deadline: .seconds(4))
                try Task.checkCancellation()
                guard isActive, generation == request else { return }
            }
            show(loaded)
            updatedAt = .now
            await persist()
        } catch {
            guard generation == request, !Task.isCancelled else { return }
            self.error = error.localizedDescription
        }
    }

    /// Publishes an unfinished Home, unless a load that ended early already showed more of it.
    private func showPart(_ part: LibraryHomeContent) {
        guard content?.pending.isSuperset(of: part.pending) != false else { return }
        show(part)
    }

    /// Publishes rows from the server, without the episodes the person took out of Continue Watching.
    private func show(_ loaded: LibraryHomeContent) {
        var shown = loaded
        let resumed = Set(shown.continueWatching.filter { $0.state == .resume }.map(\.playableItem.id))
        hiddenEpisodeIDs.removeAll { resumed.contains($0) }
        shown.continueWatching.removeAll { $0.state == .nextUp && hiddenEpisodeIDs.contains($0.playableItem.id) }
        content = shown
        // titles already found, on their way or waiting are skipped. a card keeps its plain surface until its own lands.
        Task { await prefetchCardArtwork(shown, deadline: .zero) }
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

    /// Moves the title that just stopped to the front of Continue Watching, or
    /// takes it out once watched.
    // the refresh after the player's last report brings the server's list.
    public func apply(_ progress: WatchProgress) {
        guard isActive, var row = content?.continueWatching,
              let index = row.firstIndex(where: { $0.playableItem.id == progress.itemID }) else { return }
        if isRefreshing {
            // it may have read the list from before this.
            generation += 1
            isRefreshing = false
        }
        let entry = row.remove(at: index)
        if !progress.played { row.insert(entry.stopped(at: progress), at: 0) }
        content?.continueWatching = row
    }

    private func remove(_ entry: ContinueWatchingEntry, since request: Int) async {
        // An in-flight refresh may have fetched the old resume list.
        if isRefreshing || generation != request {
            generation += 1
            isRefreshing = false
        }
        content?.continueWatching.removeAll { $0.id == entry.id }
        // the first load ended above with parts still missing, so it starts over.
        if content?.pending.isEmpty == false { await refresh() } else { await persist() }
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
        // half a home on disk would be the next launch's whole home.
        guard let content, content.pending.isEmpty else { return }
        try? await cache.saveHomeRecord(.init(scope: scope, revision: titleRevision, updatedAt: updatedAt ?? .now,
                                              content: content, hiddenEpisodeIDs: hiddenEpisodeIDs, libraryOnly: libraryOnly))
    }
}
