import Foundation
import NavigatorKit
import Observation

/// The connected Seerr server, if any. The session lives in the Keychain
/// under its own account, apart from the Jellyfin one. Signing out of
/// Jellyfin in Settings disconnects it too, as on the web.
@MainActor
@Observable
final class SeerrAccount {
    private(set) var session: SeerrSession?
    /// Goes up when the connection changes, so open title pages read their
    /// request state again.
    private(set) var revision = 0

    @ObservationIgnored let client: SeerrClient
    /// What Seerr said about each title, so a page a card prefetched draws
    /// its Request pill on the first frame. Pages still ask again.
    @ObservationIgnored private var known: [String: (status: SeerrTitleStatus?, at: Date)] = [:]
    /// Reads on their way, shared by a card's prefetch, its poster and the page.
    @ObservationIgnored private var running: [String: Task<SeerrTitleStatus?, any Error>] = [:]
    @ObservationIgnored private var tmdbIDs: [String: Int] = [:]
    @ObservationIgnored private let keychain: KeychainStore

    init(keychain: KeychainStore = KeychainStore(account: "seerr"), client: SeerrClient = SeerrClient()) {
        self.keychain = keychain
        self.client = client
        session = try? keychain.load(SeerrSession.self)
    }

    /// Checks the address and credentials, then keeps the session.
    func connect(_ input: SeerrConnectInput) async throws {
        let connected = try await client.connect(input)
        try keychain.save(connected)
        session = connected
        forget()
    }

    /// Forgets the connection on this device, and ends the account session
    /// on the server when it answers. An API key stays valid there.
    func disconnect() throws {
        let previous = session
        try keychain.delete()
        session = nil
        forget()
        guard let previous else { return }
        let client = client
        Task { try? await client.signOut(previous) }
    }

    private func forget() {
        known = [:]
        running = [:]
        tmdbIDs = [:]
        revision += 1
    }

    // MARK: Titles

    private static func key(_ title: CatalogTitle, _ type: SeerrMediaType) -> String { "\(type.rawValue)-\(title.id)" }

    /// The last answer for a title. Nil when nobody asked yet; an inner nil
    /// means Seerr does not know the title.
    func knownStatus(for title: CatalogTitle, type: SeerrMediaType) -> SeerrTitleStatus?? {
        known[Self.key(title, type)].map(\.status)
    }

    /// Reads a title's state. Callers that ask at the same time share one request.
    func titleStatus(for title: CatalogTitle, type: SeerrMediaType, metadata: MetadataClient) async throws -> SeerrTitleStatus? {
        guard let session else { return nil }
        let key = Self.key(title, type)
        let task = running[key] ?? Task { () async throws -> SeerrTitleStatus? in
            guard let id = try await tmdbID(for: title, type: type, metadata: metadata) else { return nil }
            return try await client.titleStatus(session, type: type, tmdbID: id)
        }
        running[key] = task
        let started = revision
        // a connection that changed meanwhile dropped this request, so its answer is not kept
        defer { if started == revision, running[key] == task { running[key] = nil } }
        let status = try await task.value
        if started == revision { remember(status, for: title, type: type) }
        return status
    }

    func remember(_ status: SeerrTitleStatus?, for title: CatalogTitle, type: SeerrMediaType) {
        if known.count > 200 { known.removeAll() }
        known[Self.key(title, type)] = (status, .now)
    }

    /// Asks ahead for a card on screen, at most once a minute.
    func warm(_ title: CatalogTitle, type: SeerrMediaType, metadata: MetadataClient) async {
        if let entry = known[Self.key(title, type)], entry.at.timeIntervalSinceNow > -60 { return }
        _ = try? await titleStatus(for: title, type: type, metadata: metadata)
    }

    /// TMDB's poster through Seerr, for a title whose own source has none.
    func poster(for title: CatalogTitle, metadata: MetadataClient) async -> URL? {
        let type: SeerrMediaType = title.kind == .movie ? .movie : .tv
        if let status = knownStatus(for: title, type: type) { return status?.poster }
        return try? await titleStatus(for: title, type: type, metadata: metadata)?.poster
    }

    func tmdbID(for title: CatalogTitle, type: SeerrMediaType, metadata: MetadataClient) async throws -> Int? {
        let key = Self.key(title, type)
        if let id = title.tmdbID ?? tmdbIDs[key] { return id }
        var found = await metadata.tmdbID(for: title)
        // without a TMDB token a Cinemeta title has only its IMDb ID, which Seerr can look up itself
        if found == nil, let session { found = try await client.tmdbID(session, imdbID: title.id, type: type) }
        if let found { tmdbIDs[key] = found }
        return found
    }

    /// The server's host, as Settings shows it.
    var host: String? {
        guard let server = session?.server else { return nil }
        return URL(string: server)?.host() ?? server
    }
}
