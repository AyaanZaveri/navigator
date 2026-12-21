import Foundation
import JellyfinAPI
@testable import NavigatorKit
import Testing

private func at(_ hours: Double) -> Date { Date(timeIntervalSince1970: 1_800_000_000 + hours * 3600) }

private func program(_ id: String, _ from: Double, _ to: Double, channel: String = "c") -> LiveProgram {
    LiveProgram(id: id, channelID: channel, name: id, start: at(from), end: at(to))
}

/// Every chunk near the test times, so no filler reads as loading.
private let everyChunk = Set(LiveGuideTimeline.chunks(from: at(-48), to: at(72)))

struct LiveGuideTimelineTests {
    // 1_800_000_000 is 08:00 utc, on a half hour but not on a chunk edge.
    @Test func theGuideStartsAtTheLastHalfHour() {
        #expect(LiveGuideTimeline.start(for: at(0.4)) == at(0))
        #expect(LiveGuideTimeline.start(for: at(0.5)) == at(0.5))
        #expect(LiveGuideTimeline.start(for: at(0.99)) == at(0.5))
    }

    @Test func aRowIsClippedToTheGuideAndHasNoHoles() {
        let blocks = LiveGuideTimeline.blocks(channelID: "c", programs: [program("a", -1, 1), program("b", 2, 9)],
                                              loaded: everyChunk, from: at(0), to: at(4))
        #expect(blocks.map(\.start) == [at(0), at(1), at(2)])
        #expect(blocks.map(\.end) == [at(1), at(2), at(4)])
        #expect(blocks.map { $0.program?.id } == ["a", nil, "b"])
        #expect(blocks[1].content == .unknown)
    }

    @Test func anOverlappingProgramStartsAfterTheOneBeforeIt() {
        let blocks = LiveGuideTimeline.blocks(channelID: "c", programs: [program("a", 0, 1.1), program("inside", 0.2, 1), program("b", 1, 2)],
                                              loaded: everyChunk, from: at(0), to: at(2))
        #expect(blocks.map { $0.program?.id } == ["a", "b"])
        #expect(blocks[1].start == at(1.1))
        #expect(blocks[1].end == at(2))
    }

    @Test func aChannelWithNoScheduleIsOneBlock() {
        let blocks = LiveGuideTimeline.blocks(channelID: "c", programs: [], loaded: everyChunk, from: at(0), to: at(24))
        #expect(blocks.count == 1)
        #expect(blocks.first?.content == .unknown)
        #expect(blocks.first?.end == at(24))
    }

    @Test func timeThatHasNotLoadedReadsAsLoading() {
        let first = LiveGuideTimeline.chunk(at: at(0))
        let edge = LiveGuideTimeline.interval(ofChunk: first).end
        let blocks = LiveGuideTimeline.blocks(channelID: "c", programs: [], loaded: [first], from: at(0), to: at(24))
        #expect(blocks.map(\.content) == [.unknown, .loading])
        #expect(blocks.map(\.end) == [edge, at(24)])
    }

    @Test func aRangeThatEndsOnAChunkEdgeDoesNotNeedTheNextChunk() {
        let first = LiveGuideTimeline.interval(ofChunk: 10)
        #expect(LiveGuideTimeline.chunks(from: first.start, to: first.end) == 10...10)
        #expect(LiveGuideTimeline.chunks(from: first.start, to: first.end.addingTimeInterval(60)) == 10...11)
    }
}

/// A server with 150 channels, two groups and an hourly schedule.
private actor FakeLiveTV: LiveTVSource {
    var favorites: Set<String> = []
    var channelRequests: [Int] = []
    var scheduleRequests: [[String]] = []
    var refusesFavorites = false

    func refuseFavorites() { refusesFavorites = true }

    func hasLiveTV() async throws -> Bool { true }
    func liveGroups() async throws -> [LiveChannelGroup] { [.named("NEWS"), .named("SPORTS")] }

    func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
        channelRequests.append(startIndex)
        let all = (0..<150).map { LiveChannel(id: "c\($0)", name: "Channel \($0)", isFavorite: favorites.contains("c\($0)")) }
        let listed = group == .favorites ? all.filter(\.isFavorite) : all
        return LiveChannelPage(channels: Array(listed.dropFirst(startIndex).prefix(limit)), total: listed.count)
    }

    func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] {
        scheduleRequests.append(channelIDs)
        // one program across the chunk's edge, so both chunks return it.
        return channelIDs.map {
            LiveProgram(id: "\($0)-p\(Int(from.timeIntervalSince1970 / 1e6))", channelID: $0, name: "Show",
                        start: from.addingTimeInterval(-3600), end: to.addingTimeInterval(3600))
        }
    }

    func setLiveFavorite(_ favorite: Bool, channelID: String) async throws {
        if refusesFavorites { throw URLError(.badServerResponse) }
        if favorite { favorites.insert(channelID) } else { favorites.remove(channelID) }
    }
}

@MainActor
struct LiveTVStoreTests {
    private func defaults() -> UserDefaults { UserDefaults(suiteName: "livetv-\(UUID().uuidString)")! }

    private func until(_ condition: () -> Bool) async {
        for _ in 0..<200 where !condition() { try? await Task.sleep(for: .milliseconds(10)) }
    }

    @Test func onlyTheRowsOnScreenLoadTheirSchedules() async {
        let server = FakeLiveTV()
        let store = LiveGuideStore(group: .all, source: server)
        await store.start()
        #expect(store.total == 150)
        #expect(store.channel(at: 59) != nil)
        #expect(store.channel(at: 60) == nil)

        store.show(rows: 100..<110, from: at(0), to: at(1))
        await until { store.channel(at: 105).map { store.program(on: $0.id, at: at(0.5)) != nil } == true }
        #expect(store.channel(at: 105).flatMap { store.program(on: $0.id, at: at(0.5)) }?.name == "Show")
        // the top of the list was never on screen.
        #expect(store.program(on: "c0", at: at(0.5)) == nil)
        let asked = await server.scheduleRequests.flatMap { $0 }
        #expect(Set(asked).count == asked.count)
    }

    @Test func theLineupStopsWhereChannelsAreNotLoaded() async {
        let store = LiveGuideStore(group: .all, source: FakeLiveTV())
        await store.start()
        let lineup = store.lineup(around: 58)
        #expect(lineup.first?.id == "c0")
        #expect(lineup.last?.id == "c59")
        #expect(store.lineup(around: 100).isEmpty)
    }

    @Test func aFavoriteShowsAtOnceAndGoesBackWhenTheServerRefuses() async throws {
        let server = FakeLiveTV()
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults())
        await model.start()
        let channel = try #require(model.guide.channel(at: 3))
        try await model.setFavorite(true, channel)
        #expect(model.favorites.map(\.id) == ["c3"])
        #expect(model.guide.channel(at: 3)?.isFavorite == true)

        await server.refuseFavorites()
        await #expect(throws: URLError.self) { try await model.setFavorite(false, channel) }
        #expect(model.favorites.map(\.id) == ["c3"])
        #expect(model.guide.channel(at: 3)?.isFavorite == true)
    }

    @Test func theLastGroupAndTheTabComeBackOnTheNextLaunch() async {
        let defaults = defaults()
        let first = LiveTVModel(source: FakeLiveTV(), accountKey: "a", defaults: defaults)
        #expect(!first.isAvailable)
        await first.checkAvailability()
        await first.start()
        first.select(.named("SPORTS"))
        let second = LiveTVModel(source: FakeLiveTV(), accountKey: "a", defaults: defaults)
        #expect(second.isAvailable)
        #expect(second.selected == .named("SPORTS"))
        // another account has its own.
        let other = LiveTVModel(source: FakeLiveTV(), accountKey: "b", defaults: defaults)
        #expect(!other.isAvailable)
        #expect(other.selected == .all)
    }

    @Test func aGroupTheProviderDroppedFallsBackToEveryChannel() async {
        let defaults = defaults()
        defaults.set("group:GONE", forKey: "livetv.group.a")
        let model = LiveTVModel(source: FakeLiveTV(), accountKey: "a", defaults: defaults)
        #expect(model.selected == .named("GONE"))
        await model.start()
        #expect(model.selected == .all)
    }
}

struct LiveStreamTests {
    private let server = URL(string: "https://media.test/jellyfin")!

    private func streams(_ sources: [MediaSourceInfo]) -> [LiveStream] {
        JellyfinService.liveStreams(sources, server: server, channelID: "c", authorization: "token")
    }

    @Test func theProvidersStreamsOpenDirectlyInTheServersOrder() {
        let found = streams([
            MediaSourceInfo(id: "1", isRemote: true, isSupportsDirectPlay: true, path: "http://tv.test/1.m3u8"),
            MediaSourceInfo(id: "2", isRemote: true, isSupportsDirectPlay: true, path: "http://tv.test/1.ts", requiredHTTPHeaders: ["User-Agent": "x"]),
            MediaSourceInfo(id: "3", isRemote: true, isSupportsDirectPlay: true, path: "http://tv.test/1.ts"),
        ])
        #expect(found.map(\.url.absoluteString) == ["http://tv.test/1.m3u8", "http://tv.test/1.ts"])
        // a provider never gets the server's token.
        #expect(found.map(\.headers) == [[:], ["User-Agent": "x"]])
    }

    @Test func aSharedTunerStreamUsesTheServersPublicAddress() {
        let found = streams([MediaSourceInfo(id: "1", isRemote: false, isSupportsDirectPlay: true,
                                             path: "http://127.0.0.1:8096/LiveTv/LiveStreamFiles/abc/stream.ts")])
        #expect(found == [LiveStream(url: URL(string: "https://media.test/jellyfin/LiveTv/LiveStreamFiles/abc/stream.ts")!,
                                     headers: ["Authorization": "token"])])
    }

    @Test func aTranscodeComesAfterEveryDirectStream() {
        let found = streams([
            MediaSourceInfo(id: "1", isRemote: true, isSupportsDirectPlay: true, path: "/dev/tuner0", transcodingURL: "/videos/c/master.m3u8"),
            MediaSourceInfo(id: "2", isRemote: true, isSupportsDirectPlay: true, path: "http://tv.test/1.ts"),
        ])
        #expect(found.map(\.url.absoluteString) == ["http://tv.test/1.ts", "https://media.test/jellyfin/videos/c/master.m3u8"])
    }
}

/// The calls themselves, against a stub server.
struct LiveTVServiceTests {
    private func service(_ host: String) -> JellyfinService {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [LiveTVStubProtocol.self]
        let server = URL(string: "https://\(host)")!
        let client = JellyfinClient(
            configuration: .init(url: server, accessToken: "token", client: "Navigator", deviceName: "Test", deviceID: "device", version: "1"),
            sessionConfiguration: configuration
        )
        return JellyfinService(session: StoredSession(server: server, serverName: "Test", userID: "u", userName: "user", accessToken: "token", deviceID: "device"),
                               client: client)
    }

    @Test func rowsWithNoNameOrBackwardTimesAreDropped() async throws {
        let service = service("playlist.test")
        let page = try await service.liveChannels(in: .all, startIndex: 0, limit: 60)
        #expect(page.total == 200)
        #expect(page.channels == [LiveChannel(id: "1", name: "ABC", number: "7", logo: ImageRef(itemID: "1", kind: .primary, tag: "t"), isFavorite: true)])
        let programs = try await service.livePrograms(channelIDs: ["1"], from: at(0), to: at(1))
        #expect(programs.map(\.id) == ["p"])
        // servers write dates with three or seven decimals.
        #expect(programs.first.map { ($0.end.timeIntervalSince($0.start) / 60).rounded() } == 180)
        #expect(try await service.hasLiveTV())
    }

    @Test func aProvidersGroupsCountOnlyWhenTheServerFiltersByThem() async throws {
        #expect(try await service("playlist.test").liveGroups() == [.named("NEWS"), .named("KIDS")])
        // this one ignores the group filter, and knows which channels show news and sports.
        #expect(try await service("tuner.test").liveGroups() == [.category(.news), .category(.sports)])
    }
}

private final class LiveTVStubProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        let url = request.url!
        let components = URLComponents(url: url, resolvingAgainstBaseURL: false)!
        func value(_ key: String) -> String? { components.queryItems?.first { $0.name == key }?.value }
        let tuner = components.host == "tuner.test"
        let body: String
        switch components.path {
        case "/UserViews":
            body = #"{"Items":[{"Id":"l","Name":"Live TV","CollectionType":"livetv"}]}"#
        case "/Genres":
            body = #"{"Items":[{"Id":"a","Name":"NEWS"},{"Id":"b","Name":"KIDS"},{"Id":"c","Name":"NEWS"}]}"#
        case "/LiveTv/Channels":
            let filtered = tuner ? value("isNews") != nil || value("isSports") != nil : value("genres") != nil
            body = #"{"TotalRecordCount":\#(filtered ? 12 : 200),"Items":[{"Id":"1","Name":"ABC","ChannelNumber":"7","ImageTags":{"Primary":"t"},"UserData":{"IsFavorite":true}},{"Id":"2","Name":" "}]}"#
        case "/LiveTv/Programs":
            body = #"""
            {"Items":[{"Id":"p","Name":"News","ChannelId":"1","StartDate":"2026-12-21T19:00:00.000Z","EndDate":"2026-12-21T22:00:00.0000000Z"},
            {"Id":"q","Name":"Broken","ChannelId":"1","StartDate":"2026-12-21T22:00:00.000Z","EndDate":"2026-12-21T19:00:00.000Z"}]}
            """#
        default:
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

struct LiveRecoveryTests {
    @Test func aDeadChannelRunsOutOfTries() {
        var recovery = LiveRecovery()
        #expect((0..<4).map { recovery.next(at: Double($0)) } == [0.5, 2, 5, nil])
    }

    @Test func onlyAMinuteOfPlaybackGivesTheTriesBack() {
        var recovery = LiveRecovery()
        _ = recovery.next(at: 0)
        recovery.played(at: 1)
        recovery.played(at: 30)
        #expect(recovery.next(at: 31) == 2)
        // the minute counts from the last break, not from the first picture.
        recovery.played(at: 40)
        recovery.played(at: 95)
        #expect(recovery.next(at: 96) == 5)
        recovery.played(at: 100)
        recovery.played(at: 160)
        #expect(recovery.next(at: 161) == 0.5)
    }
}
