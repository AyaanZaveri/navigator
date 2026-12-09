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

    public private(set) var homeStore = HomeStore()

    private let keychain: KeychainStore
    private let clientInfo: JellyfinService.ClientInfo
    private let defaults: UserDefaults

    public init(keychain: KeychainStore = KeychainStore(), clientInfo: JellyfinService.ClientInfo, defaults: UserDefaults = .standard) {
        self.keychain = keychain
        self.clientInfo = clientInfo
        self.defaults = defaults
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
        if let session = try? keychain.load() {
            service = JellyfinService(session: session, clientInfo: clientInfo)
            homeStore = HomeStore(library: service, includeNextUp: false)
            phase = .signedIn
        } else {
            phase = .signedOut
        }
    }

    public func signIn(address: String, username: String, password: String) async throws {
        let session = try await JellyfinService.signIn(address: address, username: username, password: password, deviceID: deviceID, clientInfo: clientInfo)
        try keychain.save(session)
        service = JellyfinService(session: session, clientInfo: clientInfo)
        homeStore = HomeStore(library: service, includeNextUp: false)
        homeState = .idle
        phase = .signedIn
    }

    public func signOut() async {
        let current = service
        let previousHome = homeStore
        homeStore = HomeStore()
        try? keychain.delete()
        service = nil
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
            homeState = .loaded(try await service.loadHome())
        } catch is CancellationError {
            return
        } catch {
            if case .loaded = homeState { return }
            homeState = .failed(error.localizedDescription)
        }
    }
}
