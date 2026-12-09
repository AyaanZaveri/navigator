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

    public let metadataSettings = MetadataSettings()
    public private(set) var homeStore = HomeStore()

    private let keychain: KeychainStore
    private let clientInfo: JellyfinService.ClientInfo
    private let defaults: UserDefaults

    public init(keychain: KeychainStore = KeychainStore(), clientInfo: JellyfinService.ClientInfo, defaults: UserDefaults = .standard) {
        self.keychain = keychain
        self.clientInfo = clientInfo
        self.defaults = defaults
        // A new provider or token changes the titles, so Home loads them again
        // under the new revision instead of showing the old provider's cache.
        metadataSettings.onTitleRevisionChange = { [weak self] in self?.reloadHomeForMetadata() }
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
        } else {
            homeStore = makeHomeStore(library: nil)
            phase = .signedOut
        }
    }

    /// Home reads titles through the selected provider and caches them under
    /// its title revision, as mobile keys its queries.
    private func makeHomeStore(library: JellyfinService?) -> HomeStore {
        HomeStore(library: library, metadata: metadataSettings.client,
                  titleRevision: metadataSettings.titleRevision, includeNextUp: false)
    }

    private func reloadHomeForMetadata() {
        homeStore.retire()
        homeStore = makeHomeStore(library: service)
    }

    public func signIn(address: String, username: String, password: String) async throws {
        let session = try await JellyfinService.signIn(address: address, username: username, password: password, deviceID: deviceID, clientInfo: clientInfo)
        try keychain.save(session)
        service = JellyfinService(session: session, clientInfo: clientInfo)
        homeStore = makeHomeStore(library: service)
        homeState = .idle
        phase = .signedIn
    }

    public func signOut() async {
        try? await signOutReportingFailure()
    }

    /// Signs out, or throws without signing out when the stored session
    /// cannot be removed, so Settings can say so.
    public func signOutReportingFailure() async throws {
        let current = service
        try keychain.delete()
        let previousHome = homeStore
        service = nil
        homeStore = makeHomeStore(library: nil)
        homeState = .idle
        phase = .signedOut
        await previousHome.clear()
        await current?.signOut()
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
