import Foundation
import Get
import JellyfinAPI
@testable import NavigatorKit
import Testing

private func at(_ hours: Double) -> Date { Date(timeIntervalSince1970: 1_800_000_000 + hours * 3600) }

/// A server whose schedule answers the tests can hold back or fail.
private actor GuideServer: LiveTVSource {
    let count: Int
    private(set) var pageStarts: [Int] = []
    /// The channels of every schedule request, and the times it asked between.
    var asks: [[String]] = []
    var times: [(from: Date, to: Date)] = []
    /// The first channel of each request that was cancelled.
    var cancelled: [String] = []
    private var running = 0
    var most = 0
    var holds = false
    /// A request with one of these channels fails.
    var broken: Set<String> = []
    var isDown = false
    /// No request gets to the server.
    var isAway = false
    /// Requests to turn down as one too many.
    var busy = 0
    var title = "Show"
    private var airing: LiveProgram?
    /// Channels in place of the numbered ones.
    private var list: [LiveChannel]?
    /// Holds back every page but the first.
    private var holdsPages = false
    /// Holds back the first page too.
    private var holdsFirst = false
    /// How many first pages fail.
    private var failures = 0
    /// The channels of the last visit.
    private var kept: [LiveChannel] = []
    var saves: [[String]] = []

    init(count: Int = 150, airing: LiveProgram? = nil) {
        self.count = count
        self.airing = airing
    }

    func hold(_ holds: Bool) { self.holds = holds }
    func holdPages(_ holds: Bool) { holdsPages = holds }
    func holdFirst(_ holds: Bool) { holdsFirst = holds }
    func failFirst(_ times: Int) { failures = times }
    func keep(_ channels: [LiveChannel]) { kept = channels }
    func answer(with channels: [LiveChannel]) { list = channels }
    func breakRequests(with ids: Set<String>) { broken = ids }
    func goDown(_ isDown: Bool) { self.isDown = isDown }
    func goAway(_ isAway: Bool) { self.isAway = isAway }
    func turnDown(_ requests: Int) { busy = requests }
    func rename(_ title: String) { self.title = title }

    func hasLiveTV() async throws -> Bool { true }
    func liveGroups() async throws -> [LiveChannelGroup] { [] }
    func setLiveFavorite(_ favorite: Bool, channelID: String) async throws {}
    func savedLiveChannels(in group: LiveChannelGroup) async -> [LiveChannel] { kept }
    func saveLiveChannels(_ channels: [LiveChannel], in group: LiveChannelGroup) async { saves.append(channels.map(\.id)) }

    func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
        pageStarts.append(startIndex)
        while holdsPages, startIndex > 0 { try await Task.sleep(for: .milliseconds(2)) }
        while holdsFirst { try await Task.sleep(for: .milliseconds(2)) }
        if failures > 0 {
            failures -= 1
            throw URLError(.notConnectedToInternet)
        }
        let all = list ?? (0..<count).map { LiveChannel(id: "c\($0)", name: "Channel \($0)", current: airing?.on("c\($0)")) }
        return LiveChannelPage(channels: Array(all.dropFirst(startIndex).prefix(limit)), total: all.count)
    }

    func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] {
        asks.append(channelIDs)
        times.append((from, to))
        running += 1
        most = max(most, running)
        defer { running -= 1 }
        do {
            while holds { try await Task.sleep(for: .milliseconds(2)) }
        } catch {
            cancelled.append(channelIDs.first ?? "")
            throw error
        }
        if busy > 0 {
            busy -= 1
            throw APIError.unacceptableStatusCode(429)
        }
        if isAway { throw URLError(.notConnectedToInternet) }
        if isDown || !broken.isDisjoint(with: channelIDs) { throw URLError(.timedOut) }
        return channelIDs.map { LiveProgram(id: "\($0)-\(title)", channelID: $0, name: title, start: from, end: to) }
    }
}

// parity: browse.live-tv
@MainActor
struct LiveGuideStoreTests {
    private func guide(_ server: GuideServer, rest: Duration = .milliseconds(10)) async -> LiveGuideStore {
        let store = LiveGuideStore(group: .all, source: server, opening: server.count, pageSize: server.count)
        store.waits.rests = [rest]
        await store.start()
        return store
    }

    private func until(_ condition: () async -> Bool) async {
        for _ in 0..<500 {
            if await condition() { return }
            try? await Task.sleep(for: .milliseconds(10))
        }
    }

    private func pause(_ milliseconds: Int = 50) async { try? await Task.sleep(for: .milliseconds(milliseconds)) }

    private func shows(_ store: LiveGuideStore, _ row: Int) -> String? { store.program(on: "c\(row)", at: at(1))?.name }

    private func isLoading(_ store: LiveGuideStore, _ row: Int, from: Double = 0, to: Double = 24) -> Bool {
        guard let channel = store.channel(at: row) else { return true }
        return store.blocks(for: channel, from: at(from), to: at(to)).contains { $0.content == .loading }
    }

    private func program(_ name: String, from: Double, to: Double) -> LiveProgram {
        LiveProgram(id: name, channelID: "", name: name, start: .now.addingTimeInterval(from * 3600), end: .now.addingTimeInterval(to * 3600))
    }

    @Test func theLastVisitsChannelsShowUntilTheServerAnswers() async {
        let server = GuideServer(count: 90, airing: program("New", from: -1, to: 1))
        await server.keep([LiveChannel(id: "c1", name: "Channel 1", current: program("Old", from: -1, to: 1)),
                           LiveChannel(id: "gone", name: "Gone", current: program("Over", from: -2, to: -1))])
        await server.holdFirst(true)
        let store = LiveGuideStore(group: .all, source: server)
        let load = Task { await store.start() }
        await until { store.total != nil }
        #expect(store.total == 2)
        #expect(store.phase == .loaded)
        #expect(store.program(on: "c1", at: .now)?.name == "Old")
        // it ended while the app was closed.
        #expect(store.program(on: "gone", at: .now.addingTimeInterval(-5400)) == nil)
        // the rows need not wait for the channels to ask for their schedules.
        store.show(rows: 0..<2, from: .now)
        await until { await !server.asks.isEmpty }
        #expect(await server.asks == [["c1", "gone"]])
        await server.holdFirst(false)
        await load.value
        #expect(store.channel(at: 0)?.id == "c0")
        #expect(store.row(like: "id:gone") == nil && !(0..<90).contains { store.channel(at: $0)?.id == "gone" })
        await until { await !server.saves.isEmpty }
        #expect(await server.saves == [(0..<60).map { "c\($0)" }])
    }

    @Test func aServerThatIsAwayKeepsTheLastVisitsChannels() async {
        let server = GuideServer(count: 3)
        await server.keep([LiveChannel(id: "old", name: "Old")])
        await server.failFirst(3)
        let store = LiveGuideStore(group: .all, source: server)
        store.waits.rests = [.milliseconds(50)]
        await store.start()
        // the file can be read before or after the request has failed.
        await until { store.total != nil }
        #expect(store.phase == .loaded)
        #expect(store.channel(at: 0)?.id == "old")
        await until { store.total == 3 }
        #expect(store.channel(at: 0)?.id == "c0")
        #expect(store.total == 3)
    }

    @Test func theWholeDayLoadsInOneRequest() async throws {
        let server = GuideServer(count: 30)
        let store = await guide(server)
        store.show(rows: 0..<10, from: at(0))
        await until { !isLoading(store, 29) }
        #expect(await server.asks.map(\.count) == [30])
        let asked = try #require(await server.times.first)
        #expect(asked.from <= at(0) && asked.to >= at(24))
    }

    @Test func aSidewaysChangeOfTheHoursSendsNothing() async {
        let server = GuideServer(count: 30)
        let store = await guide(server)
        store.show(rows: 0..<10, from: at(0))
        await until { !isLoading(store, 0) }
        #expect((0..<22).allSatisfy { !isLoading(store, 0, from: Double($0), to: Double($0) + 2) })
        store.show(rows: 0..<10, from: at(0))
        // the guide moves on by a half hour within the same chunks.
        store.show(rows: 0..<10, from: at(0.5))
        await pause()
        #expect(await server.asks.count == 1)
    }

    @Test func theGuideMovingOnAsksOnlyForTheNewHours() async throws {
        let server = GuideServer(count: 30)
        let store = await guide(server)
        store.show(rows: 0..<10, from: at(0))
        await until { !isLoading(store, 0) }
        store.show(rows: 0..<10, from: at(4.5))
        await until { await server.asks.count == 2 }
        let asked = try #require(await server.times.last)
        #expect(asked.from == at(28))
        #expect(asked.to == at(34))
    }

    @Test func aCutAnswerIsReadToItsEnd() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [CutGuideProtocol.self]
        let server = URL(string: "https://cut.test")!
        let client = JellyfinClient(
            configuration: .init(url: server, accessToken: "token", client: "Navigator", deviceName: "Test", deviceID: "device", version: "1"),
            sessionConfiguration: configuration
        )
        let service = JellyfinService(session: StoredSession(server: server, serverName: "Test", userID: "u", userName: "user",
                                                             accessToken: "token", deviceID: "device"), client: client)
        let programs = try await service.livePrograms(channelIDs: ["1"], from: at(0), to: at(24))
        #expect(programs.map(\.id) == ["p0", "p1", "p2", "p3", "p4"])
    }

    @Test func aFailedBatchDoesNotStopAnotherBatch() async {
        let server = GuideServer(count: 500)
        await server.breakRequests(with: ["c0"])
        let store = await guide(server, rest: .seconds(60))
        store.show(rows: 0..<10, from: at(0))
        await until { shows(store, 40) != nil }
        #expect(shows(store, 40) == "Show")
        store.show(rows: 300..<310, from: at(0))
        await until { shows(store, 305) != nil }
        #expect(shows(store, 305) == "Show")
        #expect(isLoading(store, 0))
    }

    @Test func theRowsOnScreenAreAskedAgainAfterAFailureAndAfterScrollingAwayAndBack() async {
        let server = GuideServer(count: 500)
        await server.goDown(true)
        let store = await guide(server)
        store.show(rows: 200..<210, from: at(0))
        // more than the requests of the first try.
        await until { await server.asks.count > 3 }
        #expect(await server.asks.count > 3)
        store.show(rows: 0..<10, from: at(0))
        await pause()
        await server.goDown(false)
        store.show(rows: 200..<210, from: at(0))
        await until { shows(store, 205) != nil }
        #expect(shows(store, 205) == "Show")
    }

    @Test func aBatchThatKeepsFailingGetsSmallerUntilTheBadChannelIsAlone() async {
        let server = GuideServer()
        await server.breakRequests(with: ["c3"])
        let store = await guide(server)
        store.show(rows: 0..<10, from: at(0))
        await until { await server.asks.contains(["c3"]) && (0..<10).allSatisfy { $0 == 3 || shows(store, $0) != nil } }
        let failed = await server.asks.filter { $0.contains("c3") }.map(\.count)
        #expect(Array(failed.prefix(6)) == [40, 20, 10, 5, 2, 1])
        #expect((0..<10).filter { shows(store, $0) == nil } == [3])
    }

    @Test func aReloadSkipsPagesQueuedByThePreviousRead() async {
        let server = GuideServer(count: 3)
        let store = LiveGuideStore(group: .all, source: server, opening: 1, pageSize: 2)
        await store.start()
        // Reload before the queued page at 1 runs. The new first page already includes 1.
        await store.reload()
        await until { store.channel(at: 2) != nil }
        #expect(await server.pageStarts == [0, 0, 2])
        #expect((0..<3).compactMap { store.channel(at: $0)?.id } == ["c0", "c1", "c2"])
    }

    @Test func aLaterCopyWithGuideDataIsAskedForItsSchedule() async {
        let server = GuideServer()
        let now = LiveProgram(id: "now", channelID: "hd", name: "Now", start: at(0), end: at(2))
        await server.answer(with: [LiveChannel(id: "sd", name: "ABC (EAST SD)"), LiveChannel(id: "hd", name: "ABC (EAST)", current: now)])
        await server.holdPages(true)
        let store = LiveGuideStore(group: .all, source: server, opening: 1, pageSize: 1)
        await store.start()
        store.show(rows: 0..<1, from: at(0))
        await until { !isLoading(store, 0) }
        await server.holdPages(false)
        await until { await server.asks.count == 2 }
        #expect(await server.asks == [["sd"], ["hd"]])
        #expect(!isLoading(store, 0))
    }

    @Test func aPassedRequestMakesRoomForTheRowsOnScreen() async {
        let server = GuideServer(count: 1000)
        await server.hold(true)
        let store = await guide(server)
        // before the first request, so a busy machine can not make its time look shorter.
        let start = ContinuousClock.now
        store.show(rows: 0..<10, from: at(0))
        await until { await server.asks.count == 3 }
        // no wait between these two, so a busy machine can not let the scroll rest at 200.
        store.show(rows: 200..<210, from: at(0))
        store.show(rows: 600..<610, from: at(0))
        await until { await server.asks.count == 4 }
        #expect(ContinuousClock.now - start >= .milliseconds(150))
        #expect(await server.asks.last?.first == "c600")
        // the one farthest from the screen.
        await until { await server.cancelled == ["c0"] }
        #expect(await server.cancelled == ["c0"])
        await server.hold(false)
        await until { shows(store, 605) != nil }
        #expect(shows(store, 605) == "Show")
    }

    @Test func aRefreshNeverTurnsAKnownCellIntoALoadingOne() async {
        let server = GuideServer(count: 30, airing: LiveProgram(id: "now", channelID: "", name: "Now", start: at(0), end: at(2)))
        let store = await guide(server)
        store.show(rows: 0..<10, from: at(0))
        await until { shows(store, 0) == "Show" }
        await server.hold(true)
        await server.rename("Later")
        await store.reload()
        #expect((0..<30).allSatisfy { !isLoading(store, $0) && shows(store, $0) == "Show" })
        await store.relist()
        #expect((0..<30).allSatisfy { !isLoading(store, $0) && shows(store, $0) == "Show" })
        // a failure leaves them too.
        await server.goDown(true)
        await server.hold(false)
        await pause()
        #expect((0..<30).allSatisfy { !isLoading(store, $0) && shows(store, $0) == "Show" })
        await server.goDown(false)
        await until { shows(store, 0) == "Later" }
        #expect(shows(store, 0) == "Later")
    }

    @Test func atMostThreeRequestsRunAtOnce() async {
        let server = GuideServer(count: 500)
        await server.hold(true)
        let store = await guide(server)
        store.show(rows: 0..<400, from: at(0))
        await until { await server.asks.count == 3 }
        store.show(rows: 0..<400, from: at(0))
        await pause(200)
        #expect(await server.asks.count == 3)
        await server.hold(false)
        await until { shows(store, 399) != nil }
        #expect(shows(store, 399) == "Show")
        #expect(await server.most == 3)
    }

    @Test func aFlingOverAThousandRowsSendsFewRequests() async {
        let server = GuideServer(count: 1100)
        await server.hold(true)
        let store = await guide(server)
        for first in 0...1000 {
            store.show(rows: first..<first + 10, from: at(0))
            await Task.yield()
        }
        await pause(400)
        // three on the way, and one that takes the place of a passed one once the fling rests.
        #expect(await server.asks.count == 4)
        await server.hold(false)
        await until { (1000..<1010).allSatisfy { shows(store, $0) != nil } }
        await pause(200)
        #expect(await server.asks.count == 6)
        #expect((1000..<1010).allSatisfy { shows(store, $0) == "Show" })
    }

    @Test func aServerWithTooManyRequestsGetsOneRestForAllOfThem() async {
        let server = GuideServer()
        await server.turnDown(2)
        let store = await guide(server)
        store.waits.busy = .milliseconds(200)
        let start = ContinuousClock.now
        store.show(rows: 0..<10, from: at(0))
        await until { await server.asks.count == 5 }
        #expect(ContinuousClock.now - start >= .milliseconds(200))
        // no channel was at fault, so none goes in a smaller request.
        #expect(await server.asks.map(\.count) == [40, 40, 40, 40, 40])
        await until { shows(store, 0) != nil }
        #expect(shows(store, 0) == "Show")
    }

    @Test func aServerThatWasAwayGetsFullRequestsAgain() async {
        let server = GuideServer()
        await server.goAway(true)
        let store = await guide(server)
        store.show(rows: 0..<10, from: at(0))
        await until { await server.asks.count >= 12 }
        await server.goAway(false)
        await until { (0..<90).allSatisfy { shows(store, $0) != nil } }
        #expect((0..<90).allSatisfy { shows(store, $0) == "Show" })
        // no channel was at fault, so none ever goes in a smaller request.
        #expect(await server.asks.filter { $0.first == "c0" }.allSatisfy { $0.count == 40 })
    }
}

/// Answers two programs of five at a time, as a server with a limit of its own.
private final class CutGuideProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        let url = request.url!
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)!.queryItems ?? []
        func value(_ key: String) -> String? { query.first { $0.name == key }?.value }
        guard value("enableTotalRecordCount") == "true", value("limit") == "2000", let start = value("startIndex").flatMap(Int.init) else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        let rows = (0..<5).dropFirst(start).prefix(2).map {
            #"{"Id":"p\#($0)","Name":"News","ChannelId":"1","StartDate":"2026-12-21T1\#($0):00:00Z","EndDate":"2026-12-21T1\#($0):30:00Z"}"#
        }
        let body = #"{"TotalRecordCount":5,"Items":[\#(rows.joined(separator: ","))]}"#
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
