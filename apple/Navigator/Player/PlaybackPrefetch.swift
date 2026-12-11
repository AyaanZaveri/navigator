import Foundation
import Network
import NavigatorKit
import NavigatorPlayer

/// Starts playback before Play is pressed: the server's playback lookup,
/// then the file's opening bytes in AetherEngine.
///
/// On a Stremio-backed server the first lookup for a title gathers every
/// add-on's releases, 6 to 11 seconds measured, and the debrid link takes
/// another 2 to 3 seconds to send its first bytes. A title page spends
/// both while the viewer reads it, as the desktop app does
/// (`use-title-playback-warmup.ts`), and the stream page warms the first
/// streams in its list.
///
/// - The player takes a lookup with `take`, joining one still in flight.
///   The lookup carries its play session ID in the stream URL, and
///   AetherEngine keys warmed bytes by that exact URL, so only the session
///   handed over here can use them.
/// - Lookups last five minutes. Playing a title drops its others, because
///   their resume point is now old.
/// - The default lookup also keeps the title's version list, so the
///   stream page and the Download button open with it ready. The lookup
///   above has already warmed the server, so the list costs about 0.35 s.
/// - Off with the Playback setting or in Low Data Mode. On cellular only
///   the lookups run, not the bytes.
@MainActor
final class PlaybackPrefetch {
    static let shared = PlaybackPrefetch()

    private struct Entry {
        let created: Date
        let task: Task<PlaybackSession?, Never>
        var resolved: PlaybackSession?
        var warm: Task<Void, Never>?
    }

    private var entries: [PlaybackPrefetchKey: Entry] = [:]
    /// Version lists, keyed with a nil source.
    private var lists: [PlaybackPrefetchKey: (created: Date, task: Task<StreamSelection?, Never>)] = [:]
    private let network = NetworkConditions()

    /// Whether prefetching may run now, given the viewer's setting.
    func allowed(by preferences: PlaybackPreferences) -> Bool {
        preferences.prefetchPlayback && !network.isConstrained
    }

    /// Starts the lookup for `item` (and its bytes, when the network allows)
    /// unless a fresh one exists. `sourceID` nil is the default version.
    func prepare(_ item: MediaItem, sourceID: String?, service: JellyfinService) {
        let key = Self.key(item.id, sourceID: sourceID, service: service)
        prune()
        if entries[key] != nil { return }
        let task = Task<PlaybackSession?, Never> {
            try? await service.playbackSession(for: item, client: .aether, mediaSourceID: sourceID)
        }
        entries[key] = Entry(created: .now, task: task)
        let warmBytes = !network.isExpensive
        Task { [weak self] in
            let session = await task.value
            // the version list follows the default lookup, not alongside
            // it: two cold requests would make the server gather twice.
            if sourceID == nil { self?.prepareList(item, service: service) }
            guard let session else {
                // a failed lookup must not block a fresh one on Play.
                self?.entries[key] = nil
                return
            }
            guard let self, self.entries[key]?.task == task else { return }
            self.entries[key]?.resolved = session
            guard warmBytes else { return }
            self.entries[key]?.warm = Task.detached(priority: .utility) {
                await AetherPlayerEngine.prewarm(session, bytes: PlaybackPrefetchPolicy.warmBytes)
            }
        }
    }

    /// The prefetched session for `item`, waiting for a lookup still in
    /// flight. Nil when there is none, it failed or it expired; the player
    /// then asks the server itself.
    func take(_ item: MediaItem, sourceID: String?, service: JellyfinService) async -> PlaybackSession? {
        let request = Self.key(item.id, sourceID: sourceID, service: service)
        let stored = entries.mapValues { (created: $0.created, resolvedSourceID: $0.resolved?.mediaSourceID) }
        guard let key = PlaybackPrefetchPolicy.match(request, in: stored, now: .now), let entry = entries[key] else {
            forget(itemID: item.id)
            return nil
        }
        forget(itemID: item.id, cancellingWarms: false)
        guard let session = await entry.task.value else { return nil }
        // a source chosen on the stream page must match what was fetched.
        if let sourceID, session.mediaSourceID != sourceID { return nil }
        return session
    }

    /// The item's version list: a prefetched one (joining it in flight)
    /// or a fresh request.
    func versions(for item: MediaItem, service: JellyfinService) async throws -> StreamSelection {
        let key = Self.key(item.id, sourceID: nil, service: service)
        if let entry = lists[key], PlaybackPrefetchPolicy.isFresh(created: entry.created, now: .now),
           let selection = await entry.task.value {
            return selection
        }
        return try await service.loadMediaSources(for: item)
    }

    private func prepareList(_ item: MediaItem, service: JellyfinService) {
        let key = Self.key(item.id, sourceID: nil, service: service)
        if let entry = lists[key], PlaybackPrefetchPolicy.isFresh(created: entry.created, now: .now) { return }
        let task = Task<StreamSelection?, Never> { try? await service.loadMediaSources(for: item) }
        lists[key] = (created: .now, task: task)
        Task { [weak self] in
            // a failed list must not stand in for a fresh request.
            if await task.value == nil, self?.lists[key]?.task == task { self?.lists[key] = nil }
        }
    }

    /// Drops every lookup for an item, as its resume point moves.
    func forget(itemID: String, cancellingWarms: Bool = true) {
        for (key, entry) in entries where key.itemID == itemID {
            if cancellingWarms { entry.warm?.cancel() }
            entries[key] = nil
        }
    }

    private func prune() {
        let now = Date.now
        for (key, entry) in entries where !PlaybackPrefetchPolicy.isFresh(created: entry.created, now: now) {
            entry.task.cancel()
            entry.warm?.cancel()
            entries[key] = nil
        }
        for (key, entry) in lists where !PlaybackPrefetchPolicy.isFresh(created: entry.created, now: now) {
            entry.task.cancel()
            lists[key] = nil
        }
    }

    private static func key(_ itemID: String, sourceID: String?, service: JellyfinService) -> PlaybackPrefetchKey {
        PlaybackPrefetchKey(account: "\(service.session.server.absoluteString)|\(service.session.userID)",
                            itemID: itemID, sourceID: sourceID)
    }
}

/// Low Data Mode and cellular, from the system's network path.
private final class NetworkConditions: @unchecked Sendable {
    private let monitor = NWPathMonitor()
    private let lock = NSLock()
    private var constrained = false
    private var expensive = false

    init() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            self.lock.withLock {
                self.constrained = path.isConstrained
                self.expensive = path.isExpensive
            }
        }
        monitor.start(queue: DispatchQueue(label: "navigator.prefetch.network", qos: .utility))
    }

    /// Low Data Mode is on.
    var isConstrained: Bool { lock.withLock { constrained } }
    /// Cellular or a personal hotspot.
    var isExpensive: Bool { lock.withLock { expensive } }
}
