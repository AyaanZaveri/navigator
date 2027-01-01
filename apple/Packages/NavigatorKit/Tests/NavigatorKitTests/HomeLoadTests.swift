import Foundation
import JellyfinAPI
@testable import NavigatorKit
import Testing

/// A first load has nothing saved to show, so each part of Home must show
/// when its own answer lands. The server here holds chosen answers back.
@Suite(.serialized)
@MainActor
struct HomeLoadTests {
    private let server = HomeServer()
    private let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    private let cache: StartupCache
    private let session = StoredSession(server: URL(string: "https://jellyfin.example.test/instance")!, serverName: "Fixture Jellyfin",
                                        userID: "test-user", userName: "Fixture", accessToken: "fixture-token", deviceID: "fixture-device")

    init() {
        cache = StartupCache(directory: directory)
        HomeServer.current = server
    }

    @Test func eachPartOfHomeShowsAsItArrives() async throws {
        defer { finish() }
        server.hold([.shows, .index, .catalog])
        let store = makeStore()
        let load = Task { await store.load() }

        // the list of what is being watched is asked for before the library list has answered.
        try await wait { server.asked(.resume) == 1 && server.asked(.index) == 1 }
        #expect(store.content == nil)

        server.release(.shows)
        try await wait { store.content?.pending == [.continueWatching, .catalogs] }
        #expect(store.content?.featured.map(\.title.id) == ["tt40", "tt500"])
        #expect(store.content?.sections.map(\.id) == ["jellyfin:recent-movies", "jellyfin:recent-shows"])

        server.release(.index)
        try await wait { store.content?.pending == [.catalogs] }
        #expect(store.content?.continueWatching.map(\.state) == [.resume, .nextUp])
        #expect(store.isRefreshing)

        server.release(.catalog)
        await load.value
        #expect(store.content?.pending == [])
        #expect(store.content?.sections.last?.id == "library:cinemeta-movie")
        #expect(store.error == nil)
        #expect(await saved() == store.content)
    }

    @Test func anEmptyContinueWatchingDoesNotWaitForTheLibraryList() async throws {
        defer { finish() }
        server.empty([.resume, .nextUp])
        server.hold([.index])
        let store = makeStore()
        let load = Task { await store.load() }
        try await wait { store.content?.pending == [.catalogs] }
        #expect(store.content?.continueWatching == [])
        server.release(.index)
        await load.value
        #expect(store.content?.pending == [])
    }

    @Test func aHomeStillLoadingIsNeverSavedAndNeverLosesAPart() async throws {
        defer { finish() }
        server.hold([.catalog])
        let store = makeStore()
        let load = Task { await store.load() }
        try await wait { store.content?.pending == [.catalogs] }
        #expect(await saved() == nil)

        // taking a title out ends this load and starts it again. the rows on screen stay while it catches up.
        server.hold([.shows])
        let next = try #require(store.content?.continueWatching.last)
        let removal = Task { try await store.removeFromContinueWatching(next) }
        try await wait { server.asked(.resume) == 2 && server.asked(.shows) == 2 }
        try await Task.sleep(for: .milliseconds(50))
        #expect(store.content?.pending == [.catalogs])
        #expect(store.content?.featured.isEmpty == false)
        #expect(store.content?.continueWatching.map(\.state) == [.resume])
        #expect(await saved() == nil)

        server.release(.shows)
        server.release(.catalog)
        try await removal.value
        await load.value
        #expect(store.content?.pending == [])
        #expect(store.content?.continueWatching.map(\.state) == [.resume])
        #expect(await saved() == store.content)
    }

    @Test func aRefreshOverWholeRowsReplacesThemOnce() async throws {
        defer { finish() }
        await makeStore().load()
        let store = makeStore()
        await store.restore()
        let old = try #require(store.content)
        #expect(old.pending == [])

        server.empty([.resume, .nextUp])
        server.hold([.catalog])
        let refresh = Task { await store.refresh() }
        try await wait { server.asked(.resume) == 2 && server.asked(.shows) == 2 }
        try await Task.sleep(for: .milliseconds(50))
        #expect(store.content == old)

        server.release(.catalog)
        await refresh.value
        #expect(store.content?.continueWatching == [])
        #expect(store.content?.pending == [])
    }

    @Test func aFailedFirstLoadKeepsThePartsThatLandedAndCanStartAgain() async throws {
        defer { finish() }
        server.hold([.shows])
        let store = makeStore()
        let load = Task { await store.load() }
        try await wait { store.content?.pending == [.recent, .catalogs] }
        server.fail([.shows])
        server.release(.shows)
        await load.value
        #expect(store.error != nil)
        #expect(store.content?.continueWatching.count == 2)
        #expect(await saved() == nil)

        server.fail([])
        await store.refresh()
        #expect(store.error == nil)
        #expect(store.content?.pending == [])
        #expect(store.content?.featured.isEmpty == false)
    }

    @Test func theFirstHomeDoesNotWaitForCardArt() async throws {
        defer { finish() }
        server.hold([.cardArt])
        let store = makeStore(preferences: .init(provider: .cinemeta, tmdbToken: "fixture-token"))
        let started = ContinuousClock.now
        await store.load()
        #expect(store.content?.pending == [])
        // the wait it used to make here was 1.5 seconds.
        #expect(started.duration(to: .now) < .milliseconds(1400))
        try await wait { server.asked(.cardArt) > 0 }
    }

    private func makeStore(preferences: MetadataPreferences = .init()) -> HomeStore {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [HomeServerProtocol.self]
        let client = JellyfinClient(configuration: .init(url: session.server, accessToken: session.accessToken, client: "Navigator",
                                                         deviceName: "Tests", deviceID: session.deviceID, version: "1"),
                                    sessionConfiguration: configuration)
        return HomeStore(library: JellyfinService(session: session, client: client),
                         metadata: MetadataClient(preferences: preferences, session: URLSession(configuration: configuration)),
                         cache: cache)
    }

    private func saved() async -> LibraryHomeContent? {
        await cache.home(scope: .init(session: session))
    }

    private func finish() {
        server.releaseAll()
        try? FileManager.default.removeItem(at: directory)
    }

    private func wait(until condition: () -> Bool) async throws {
        let deadline = ContinuousClock.now + .seconds(5)
        while !condition() {
            try #require(ContinuousClock.now < deadline, "timed out")
            try await Task.sleep(for: .milliseconds(5))
        }
    }
}

/// Which answers the fixture holds back, leaves empty or refuses.
private final class HomeServer: @unchecked Sendable {
    enum Part: Hashable { case movies, shows, index, resume, nextUp, catalog, cardArt, other }

    nonisolated(unsafe) static var current = HomeServer()

    private let lock = NSLock()
    private var held: Set<Part> = []
    private var emptied: Set<Part> = []
    private var failed: Set<Part> = []
    private var counts: [Part: Int] = [:]
    private var waiting: [Part: [@Sendable () -> Void]] = [:]

    func hold(_ parts: Set<Part>) { lock.withLock { held.formUnion(parts) } }
    func empty(_ parts: Set<Part>) { lock.withLock { emptied = parts } }
    func fail(_ parts: Set<Part>) { lock.withLock { failed = parts } }
    func asked(_ part: Part) -> Int { lock.withLock { counts[part, default: 0] } }

    func release(_ part: Part) {
        let answers = lock.withLock {
            held.remove(part)
            return waiting.removeValue(forKey: part) ?? []
        }
        for answer in answers { answer() }
    }

    func releaseAll() {
        for part in lock.withLock({ held }) { release(part) }
    }

    func receive(_ part: Part, answer: @escaping @Sendable () -> Void) {
        let now = lock.withLock {
            counts[part, default: 0] += 1
            guard held.contains(part) else { return true }
            waiting[part, default: []].append(answer)
            return false
        }
        if now { answer() }
    }

    func override(_ part: Part) -> (Int, String)? {
        lock.withLock {
            if failed.contains(part) { return (500, "{}") }
            return emptied.contains(part) ? (200, #"{"Items":[]}"#) : nil
        }
    }
}

private final class HomeServerProtocol: DataFixtureProtocol, @unchecked Sendable {
    override func startLoading() {
        let server = HomeServer.current
        let part = part
        server.receive(part) { [self] in answer(server.override(part) ?? response()) }
    }

    private var part: HomeServer.Part {
        guard let url = request.url, let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return .other }
        func value(_ key: String) -> String? { components.queryItems?.first { $0.name == key }?.value }
        if components.host == "api.themoviedb.org" { return .cardArt }
        if components.host == "v3-cinemeta.strem.io" { return .catalog }
        // the fixture knows only the older address, which the app asks second.
        if components.path.hasSuffix("/Items/Resume") { return .resume }
        if components.path.hasSuffix("/Shows/NextUp") { return .nextUp }
        guard components.path.hasSuffix("/Items") else { return .other }
        if value("sortBy") == "DateCreated" { return value("includeItemTypes") == "Movie" ? .movies : .shows }
        return .index
    }
}
