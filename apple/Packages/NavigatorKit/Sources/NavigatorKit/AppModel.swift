import CryptoKit
import Foundation
import Observation

/// App-wide state: the session and Home content. Views read it from the
/// environment; it owns all network work.
@MainActor
@Observable
public final class AppModel {
    public enum Phase: Equatable {
        case launching
        case signedOut
        case signedIn
    }

    public enum HomeState: Equatable {
        case idle
        case loading
        case loaded(HomeContent)
        case failed(String)
    }

    public private(set) var phase: Phase = .launching
    public private(set) var homeState: HomeState = .idle
    public private(set) var service: JellyfinService?
    /// The signed-in user's name and picture tag, read once per session.
    /// Nil while it loads, when signed out, or when the server did not answer.
    public private(set) var account: AccountProfile?
    /// Goes up each time the player closes and its last progress report is
    /// sent, so open title pages can reload what Play continues.
    public private(set) var watchProgressRevision = 0
    /// Where the last title stopped, set the moment its player closes and
    /// before the server knows.
    public private(set) var watchProgress: WatchProgress?
    /// Goes up with every `watchProgress`, so stopping twice at one place counts twice.
    public private(set) var watchStops = 0

    public let metadataSettings = MetadataSettings()
    /// Skip segment actions, online skip timings and the still watching check.
    public let playbackPreferences = PlaybackPreferences()

    /// Signed in, Home's discovery rows show only titles in the library
    /// (the mobile store build's Home). Off, they show every title, and the
    /// ones the library lacks open the provider's title page.
    public var homeLibraryOnly: Bool {
        didSet {
            guard homeLibraryOnly != oldValue else { return }
            defaults.set(homeLibraryOnly, forKey: Self.homeLibraryOnlyKey)
            if service != nil { reloadHome() }
        }
    }

    public static let homeLibraryOnlyKey = "navigator.home.libraryOnly"
    public private(set) var homeStore = HomeStore()

    /// Live TV on the signed-in server. Nil when signed out.
    public private(set) var liveTV: LiveTVModel?
    @ObservationIgnored private var liveListings: LiveListings?
    @ObservationIgnored private var listingsTask: Task<Void, Never>?
    /// Where the names and the guide data of the channels come from.
    @ObservationIgnored public var channelSource = ChannelLogoSource.automatic {
        didSet { liveListings?.follow(channelSource) }
    }

    private let keychain: KeychainStore
    private let clientInfo: JellyfinService.ClientInfo
    private let defaults: UserDefaults

    public init(keychain: KeychainStore = KeychainStore(), clientInfo: JellyfinService.ClientInfo, defaults: UserDefaults = .standard) {
        self.keychain = keychain
        self.clientInfo = clientInfo
        self.defaults = defaults
        homeLibraryOnly = defaults.object(forKey: Self.homeLibraryOnlyKey) as? Bool ?? true
        // A new provider or token changes the titles, so Home loads them again
        // under the new revision instead of showing the old provider's cache.
        metadataSettings.onTitleRevisionChange = { [weak self] in self?.reloadHome() }
    }

    /// A stable per-install device ID. Jellyfin uses it to manage sessions.
    var deviceID: String {
        if let id = defaults.string(forKey: "navigator.deviceID") { return id }
        let id = UUID().uuidString
        defaults.set(id, forKey: "navigator.deviceID")
        return id
    }

    public func restore() {
        guard phase == .launching else { return }
        metadataSettings.restore()
        if let session = try? keychain.load() {
            service = JellyfinService(session: session, clientInfo: clientInfo)
            homeStore = makeHomeStore(library: service)
            phase = .signedIn
            loadAccount()
            loadLiveTV()
        } else {
            homeStore = makeHomeStore(library: nil)
            phase = .signedOut
        }
    }

    /// Home reads titles through the selected provider and caches them under
    /// its title revision, as mobile keys its queries.
    private func makeHomeStore(library: JellyfinService?) -> HomeStore {
        HomeStore(library: library, metadata: metadataSettings.client,
                  titleRevision: metadataSettings.titleRevision, includeNextUp: false, libraryOnly: homeLibraryOnly)
    }

    private func reloadHome() {
        homeStore.retire()
        homeStore = makeHomeStore(library: service)
    }

    public func signIn(address: String, username: String, password: String) async throws {
        let session = try await JellyfinService.signIn(address: address, username: username, password: password, deviceID: deviceID, clientInfo: clientInfo)
        try adopt(session)
    }

    // MARK: Quick Connect

    /// The Jellyfin server behind what the user typed.
    public func resolveServer(address: String) async throws -> ResolvedServer {
        try await JellyfinService.resolveServer(address: address, deviceID: deviceID, clientInfo: clientInfo)
    }

    /// True when the server offers Quick Connect sign-in.
    public func isQuickConnectEnabled(on server: ResolvedServer) async -> Bool {
        await JellyfinService.isQuickConnectEnabled(on: server, deviceID: deviceID, clientInfo: clientInfo)
    }

    /// Gets a new code to show the user.
    public func initiateQuickConnect(on server: ResolvedServer) async throws -> QuickConnectCode {
        try await JellyfinService.initiateQuickConnect(on: server, deviceID: deviceID, clientInfo: clientInfo)
    }

    /// Waits until a signed-in device approves the code, then signs in and
    /// saves the session to the Keychain, as password sign-in does. Cancel
    /// the calling task to stop polling.
    public func signIn(with code: QuickConnectCode, on server: ResolvedServer, polling: QuickConnectPolling = .standard) async throws {
        let deviceID = deviceID
        let clientInfo = clientInfo
        try await polling.waitForApproval {
            try await JellyfinService.quickConnectState(code, on: server, deviceID: deviceID, clientInfo: clientInfo)
        }
        try Task.checkCancellation()
        let session = try await JellyfinService.authenticateWithQuickConnect(code, on: server, deviceID: deviceID, clientInfo: clientInfo)
        try Task.checkCancellation()
        try adopt(session)
    }

    /// Saves a new session and opens it.
    private func adopt(_ session: StoredSession) throws {
        try keychain.save(session)
        service = JellyfinService(session: session, clientInfo: clientInfo)
        homeStore = makeHomeStore(library: service)
        homeState = .idle
        phase = .signedIn
        loadAccount()
        loadLiveTV()
    }

    /// Reads the user's picture tag once for this session. A failure keeps
    /// the letter avatar; the next launch tries again.
    private func loadAccount() {
        guard let service else { return }
        account = nil
        Task {
            guard let profile = try? await service.loadAccountProfile(), self.service === service else { return }
            account = profile
        }
    }

    /// Finds out whether this server has live TV, which decides its tab.
    private func loadLiveTV() {
        guard let service else { return }
        let session = service.session
        let listings = LiveListings(server: service, choice: channelSource)
        liveListings = listings
        let account = "\(session.server.absoluteString)|\(session.userID)"
        let index = LiveSearchIndex(source: listings, file: Self.liveSearchFile(account: account)) {
            let network = NetworkConditions.shared
            return network.isConstrained ? .nothing : network.isExpensive ? .metered : .free
        }
        let model = LiveTVModel(source: listings, accountKey: account, defaults: defaults, index: index)
        model.prepareTennis = { TennisArtwork.shared.prepare() }
        liveTV = model
        listingsTask?.cancel()
        listingsTask = Task { [weak model] in
            for await _ in listings.changes() { await model?.relist() }
        }
        Task { [weak model] in
            await model?.checkAvailability()
            // home and the first video come first.
            try? await Task.sleep(for: .seconds(20))
            if model?.isAvailable == true { await model?.prepareSearch(opened: false) }
        }
    }

    /// Where Search keeps the server's channels and guide. It loads again, so the system may remove it.
    private static func liveSearchFile(account: String) -> URL {
        let name = SHA256.hash(data: Data(account.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
        return URL.cachesDirectory.appending(path: "Navigator/LiveSearch/\(name)")
    }

    public func signOut() async {
        try? await signOutReportingFailure()
    }

    /// Signs out, or throws without signing out when the stored session
    /// cannot be removed, so Settings can say so.
    public func signOutReportingFailure() async throws {
        let current = service
        try keychain.delete()
        let previousHome = homeStore, previousLive = liveTV
        service = nil
        account = nil
        liveTV = nil
        listingsTask?.cancel()
        liveListings = nil
        homeStore = makeHomeStore(library: nil)
        homeState = .idle
        phase = .signedOut
        await previousHome.clear()
        await previousLive?.close()
        await current?.signOut()
    }

    /// Call as the player closes, so Continue Watching and open title pages
    /// show where it stopped at once.
    public func playbackStopped(_ progress: WatchProgress) {
        homeStore.apply(progress)
        watchStops += 1
        watchProgress = progress
    }

    /// Call after the player's final progress report reaches the server.
    public func watchProgressChanged() {
        watchProgressRevision += 1
    }

    public func loadHome(force: Bool = false) async {
        guard let service else { return }
        if case .loaded = homeState, !force { return }
        if case .idle = homeState { homeState = .loading }
        do {
            let content = try await service.loadHome()
            guard self.service === service else { return }
            homeState = .loaded(content)
        } catch is CancellationError {
            return
        } catch {
            guard self.service === service else { return }
            if case .loaded = homeState { return }
            homeState = .failed(error.localizedDescription)
        }
    }
}
