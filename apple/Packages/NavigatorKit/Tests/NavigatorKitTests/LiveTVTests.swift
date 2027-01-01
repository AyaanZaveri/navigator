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
    /// Channels in one answer, whatever the request asks for.
    var most = Int.max
    func answer(atMost most: Int) { self.most = most }
    /// How long a page of channels takes. A request that is called off fails, as a real one does.
    var pace = Duration.zero
    func answer(after pace: Duration) { self.pace = pace }

    var airing: [String: LiveProgram] = [:]

    func refuseFavorites() { refusesFavorites = true }
    func air(_ program: LiveProgram) { airing[program.channelID] = program }

    func hasLiveTV() async throws -> Bool { true }
    /// What the next requests for the groups get. Nil is a failure.
    var groupReplies: [[LiveChannelGroup]?] = []
    func replyToGroups(_ replies: [[LiveChannelGroup]?]) { groupReplies = replies }

    func liveGroups() async throws -> [LiveChannelGroup] {
        guard !groupReplies.isEmpty else { return [.named("NEWS"), .named("SPORTS")] }
        guard let reply = groupReplies.removeFirst() else { throw URLError(.timedOut) }
        return reply
    }

    func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
        channelRequests.append(startIndex)
        if pace > .zero { try await Task.sleep(for: pace) }
        let limit = min(limit, most)
        let all = !names.isEmpty ? names.map { channel in
            var channel = channel
            channel.isFavorite = favorites.contains(channel.id)
            return channel
        } : (0..<150).map { LiveChannel(id: "c\($0)", name: "Channel \($0)", isFavorite: favorites.contains("c\($0)"), current: airing["c\($0)"],
                                               group: $0 < 60 ? "NEWS" : $0 < 100 ? "SPORTS" : nil) }
        let listed = group == .favorites ? all.filter(\.isFavorite) : all
        return LiveChannelPage(channels: Array(listed.dropFirst(startIndex).prefix(limit)), total: listed.count)
    }

    /// Channels without a schedule, and whether the schedule fails to load.
    var silent: Set<String> = []
    var losesSchedules = false
    func silence(_ ids: Set<String>) { silent = ids }
    func loseSchedules(_ loses: Bool) { losesSchedules = loses }
    /// The only program in the schedule, in place of the made-up ones.
    var next: LiveProgram?
    func airNext(_ program: LiveProgram) { next = program }

    /// What a search finds, by the letters asked for.
    var names: [LiveChannel] = []
    func list(_ channels: [LiveChannel]) { names = channels }
    /// The provider of each version.
    var providers: [String: String] = [:]
    private var failedOrigins: Set<String> = []
    func provide(_ providers: [String: String], failures: Set<String> = []) {
        self.providers = providers
        failedOrigins = failures
    }
    func liveOrigin(channelID: String) async throws -> LiveOrigin? {
        if failedOrigins.contains(channelID) { throw URLError(.timedOut) }
        return providers[channelID].map { LiveOrigin(name: $0, isProvider: $0 != "Tuner") }
    }
    func searchLiveChannels(_ term: String) async throws -> [LiveChannel] { names.filter { $0.serverName.localizedCaseInsensitiveContains(term) } }

    func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] {
        scheduleRequests.append(channelIDs)
        if losesSchedules { throw URLError(.timedOut) }
        if let next { return [next] }
        // one program across the chunk's edge, so both chunks return it.
        return channelIDs.filter { !silent.contains($0) }.map {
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

    @Test func onlyTheRowsNearTheScreenLoadTheirSchedules() async {
        let server = FakeLiveTV()
        let store = LiveGuideStore(group: .all, source: server, opening: 10, pageSize: 50)
        await store.start()
        // the rows on their way show as empty ones.
        #expect(store.total == 10 + LiveGuideStore.waitingRows)
        #expect(store.channel(at: 9) != nil)
        store.show(rows: 0..<0, from: at(0))
        await until { store.total == 150 }

        store.show(rows: 100..<110, from: at(0))
        await until { store.channel(at: 105).map { store.program(on: $0.id, at: at(0.5)) != nil } == true }
        #expect(store.channel(at: 105).flatMap { store.program(on: $0.id, at: at(0.5)) }?.name == "Show")
        // the top of the list was never near the screen.
        #expect(store.program(on: "c0", at: at(0.5)) == nil)
        let asked = await server.scheduleRequests.flatMap { $0 }
        #expect(Set(asked).count == asked.count)
    }

    @Test func aScrollThatNeverRestsStillLoads() async {
        let store = LiveGuideStore(group: .all, source: FakeLiveTV(), opening: 10, pageSize: 50)
        await store.start()
        await until { store.total == 150 }
        // a new row every few milliseconds, as under a moving finger.
        for first in 0..<60 {
            store.show(rows: first..<first + 10, from: at(0))
            try? await Task.sleep(for: .milliseconds(4))
        }
        #expect((60..<70).allSatisfy { store.channel(at: $0) != nil })
        #expect(store.program(on: "c60", at: at(0.5)) != nil)
    }

    @Test func theRestOfTheListFollowsAtRest() async {
        let server = FakeLiveTV()
        let store = LiveGuideStore(group: .all, source: server, opening: 10, pageSize: 50)
        await store.start()
        store.show(rows: 0..<10, from: at(0))
        await until { store.channel(at: 149) != nil }
        #expect(store.channel(at: 149)?.id == "c149")
        #expect(await server.channelRequests == [0, 10, 60, 110])
    }

    @Test func aRowHasWhatIsOnBeforeItsSchedule() async {
        let server = FakeLiveTV()
        await server.air(program("now", 0, 1, channel: "c2"))
        let store = LiveGuideStore(group: .all, source: server)
        await store.start()
        #expect(store.program(on: "c2", at: at(0.5))?.id == "now")
        #expect(await server.scheduleRequests.isEmpty)
    }

    @Test func theLineupStopsWhereChannelsAreNotLoaded() async {
        let store = LiveGuideStore(group: .all, source: FakeLiveTV(), opening: 60, pageSize: 100)
        await store.start()
        let lineup = store.lineup(around: 58)
        #expect(lineup.first?.id == "c0")
        #expect(lineup.last?.id == "c59")
        #expect(store.lineup(around: 100).isEmpty)
    }

    @Test func theLineupCarriesWhatIsOnNow() async {
        let server = FakeLiveTV()
        await server.air(program("now", 0, 1, channel: "c2"))
        let store = LiveGuideStore(group: .all, source: server)
        await store.start()
        let lineup = store.lineup(around: 1, now: at(0.5))
        #expect(lineup.first { $0.id == "c2" }?.current?.id == "now")
        #expect(lineup.first { $0.id == "c3" }?.current == nil)
        #expect(store.lineup(around: 1, now: at(2)).first { $0.id == "c2" }?.current == nil)
    }

    // MARK: The player's channel list

    private func channels(_ count: Int, current: [Int: LiveProgram] = [:]) -> [LiveChannel] {
        (0..<count).map { LiveChannel(id: "c\($0)", name: "Channel \($0)", current: current[$0]) }
    }

    @Test func theChannelListAsksForTheProgramsNearTheViewerFirst() async {
        let server = FakeLiveTV()
        let lineup = LiveLineup(channels: channels(150, current: [100: program("known", 0, 1, channel: "c100")]), source: server)
        await lineup.refresh(around: "c100", now: at(0.5))
        let requests = await server.scheduleRequests
        #expect(requests.map(\.count) == [40, 40, 40, 29])
        #expect(Set(requests[0].prefix(2)) == ["c99", "c101"])
        #expect(!requests.joined().contains("c100"))
        #expect(lineup.program(on: "c100", at: at(0.5))?.id == "known")
        #expect(lineup.program(on: "c0", at: at(0.5))?.name == "Show")
    }

    @Test func aProgramThatEndedIsReplaced() async {
        let server = FakeLiveTV()
        let lineup = LiveLineup(channels: channels(1, current: [0: program("old", 0, 1, channel: "c0")]), source: server)
        #expect(lineup.program(on: "c0", at: at(1)) == nil)
        await lineup.refresh(around: "c0", now: at(1))
        #expect(lineup.program(on: "c0", at: at(1))?.name == "Show")
    }

    @Test func theNextProgramIsThereBeforeTheLastOneEnds() async {
        let server = FakeLiveTV()
        let lineup = LiveLineup(channels: channels(1, current: [0: program("old", 0, 1, channel: "c0")]), source: server)
        await lineup.refresh(around: "c0", now: at(0.5))
        #expect(await server.scheduleRequests.isEmpty)
        await server.airNext(program("next", 1, 2, channel: "c0"))
        await lineup.refresh(around: "c0", now: at(1).addingTimeInterval(-60))
        #expect(lineup.program(on: "c0", at: at(1).addingTimeInterval(-1))?.id == "old")
        #expect(lineup.program(on: "c0", at: at(1))?.id == "next")
    }

    @Test func aChannelWithoutAScheduleIsNotAskedEachMinute() async {
        let server = FakeLiveTV()
        await server.silence(["c1"])
        let lineup = LiveLineup(channels: channels(2), source: server)
        await lineup.refresh(around: "c0", now: at(0))
        await lineup.refresh(around: "c0", now: at(0).addingTimeInterval(60))
        #expect(await server.scheduleRequests == [["c0", "c1"]])
        await lineup.refresh(around: "c0", now: at(0).addingTimeInterval(LiveLineup.rest))
        #expect(await server.scheduleRequests.last == ["c1"])
    }

    @Test func aFailedLookIsTriedAgain() async {
        let server = FakeLiveTV()
        await server.loseSchedules(true)
        let lineup = LiveLineup(channels: channels(1), source: server)
        await lineup.refresh(around: "c0", now: at(0))
        #expect(lineup.program(on: "c0", at: at(0)) == nil)
        await server.loseSchedules(false)
        await lineup.refresh(around: "c0", now: at(0))
        #expect(lineup.program(on: "c0", at: at(0)) != nil)
    }

    @Test func theNeighborsEndWithTheList() {
        let lineup = LiveLineup(channels: channels(2), source: nil)
        #expect(lineup.neighbor(of: "c0", step: 1)?.id == "c1")
        #expect(lineup.neighbor(of: "c0", step: -1) == nil)
        #expect(lineup.neighbor(of: "c1", step: 1) == nil)
        #expect(lineup.neighbor(of: "gone", step: 1) == nil)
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

    @Test func foregroundChecksTennisOnlyWhenLiveTVIsAvailable() async {
        let model = LiveTVModel(source: FakeLiveTV(), accountKey: "a", defaults: defaults())
        var checks = 0
        model.prepareTennis = { checks += 1 }
        model.prepareTennisArtwork()
        #expect(checks == 0)
        await model.checkAvailability()
        #expect(checks == 1)
        model.prepareTennisArtwork()
        #expect(checks == 2)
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

    @Test func hiddenGroupsLeaveTheListWithoutMovingARow() async {
        let store = LiveGuideStore(group: .all, source: FakeLiveTV(), hidden: ["NEWS"], opening: 10, pageSize: 50)
        await store.start()
        // the first channels are all hidden, which is not an empty list.
        #expect(store.phase == .loading)
        store.show(rows: 0..<10, from: at(0))
        await until { store.channel(at: 0) != nil }
        #expect(store.channel(at: 0)?.id == "c60")
        await until { store.total == 90 }
        #expect(store.channel(at: 0)?.id == "c60")
        #expect(store.channel(at: 40)?.id == "c100")
        #expect(store.channel(at: 89)?.id == "c149")
        await until { store.program(on: "c60", at: at(0.5)) != nil }
        #expect(store.program(on: "c60", at: at(0.5)) != nil)
        // a reload keeps the rows it has not read again yet.
        await store.reload()
        #expect(store.total == 90)
    }

    @Test func hiddenGroupsAreSavedAndLeaveTheChoices() async {
        let defaults = defaults()
        let model = LiveTVModel(source: FakeLiveTV(), accountKey: "a", defaults: defaults)
        await model.start()
        model.select(.named("SPORTS"))
        model.setHidden(true, [.named("SPORTS"), .favorites])
        model.applyHidden()
        #expect(model.choices == [.all, .favorites, .named("NEWS")])
        #expect(model.selected == .all)
        await until { model.guide.total == 110 }
        #expect(model.guide.total == 110)

        let next = LiveTVModel(source: FakeLiveTV(), accountKey: "a", defaults: defaults)
        #expect(next.hiddenGroups == ["SPORTS"])
        next.setHidden(false, next.hiddenGroups.map { .named($0) })
        next.applyHidden()
        await until { next.guide.total == 150 }
        #expect(next.guide.total == 150)
    }

    @Test func theGroupsComeAfterAFailedRequest() async {
        let server = FakeLiveTV()
        await server.replyToGroups([nil, nil])
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults(), groupRetries: [.zero, .zero])
        await model.start()
        #expect(model.choices == [.all, .favorites, .named("NEWS"), .named("SPORTS")])
    }

    @Test func theGroupsComeBackOnTheNextLaunch() async {
        let defaults = defaults()
        await LiveTVModel(source: FakeLiveTV(), accountKey: "a", defaults: defaults).start()
        let server = FakeLiveTV()
        await server.replyToGroups([[.named("MOVIES")]])
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults)
        #expect(model.choices == [.all, .favorites, .named("NEWS"), .named("SPORTS")])
        // and the server still has the last word.
        await model.start()
        #expect(model.choices == [.all, .favorites, .named("MOVIES")])
    }

    @Test func anEmptyListOfGroupsIsAskedForAgain() async {
        let server = FakeLiveTV()
        await server.replyToGroups([[]])
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults())
        await model.start()
        #expect(model.choices == [.all, .favorites])
        // the tab opens again.
        await model.start()
        #expect(model.choices == [.all, .favorites, .named("NEWS"), .named("SPORTS")])
    }

    @Test func goingBackToAGroupShowsItsChannelsAtOnce() async throws {
        let server = FakeLiveTV()
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults())
        await model.start()
        await until { model.guide.total == 150 }
        let every = model.guide
        for group in ["NEWS", "SPORTS", "MOVIES", "KIDS", "LOCALS", "EVENTS"] {
            model.select(.named(group))
            await until { model.guide.total == 150 }
        }
        let events = model.guide, asked = await server.channelRequests.count
        // a favorite changes in all of them.
        try await model.setFavorite(true, #require(events.channel(at: 2)))
        model.select(.all)
        #expect(model.guide === every)
        #expect(model.guide.channel(at: 2)?.isFavorite == true)
        model.select(.named("EVENTS"))
        #expect(model.guide === events)
        // reading the favorites is the only request since then.
        #expect(await server.channelRequests.count == asked + 1)
        // the oldest group is gone, and a refresh forgets the rest.
        model.select(.named("NEWS"))
        #expect(model.guide.total == nil)
        await model.refresh()
        model.select(.all)
        #expect(model.guide !== every)
    }

    @Test func aGroupStartsWithTheSchedulesOfTheOneBefore() async {
        let server = FakeLiveTV()
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults())
        await model.start()
        model.guide.show(rows: 0..<10, from: at(0))
        // all of them, because the rows past the screen load in requests of their own
        await until { (0..<150).allSatisfy { model.guide.program(on: "c\($0)", at: at(0.5)) != nil } }
        let asked = await server.scheduleRequests.count
        model.select(.named("NEWS"))
        await until { model.guide.total != nil }
        #expect(model.guide.program(on: "c5", at: at(0.5)) != nil)
        model.guide.show(rows: 0..<10, from: at(0))
        try? await Task.sleep(for: .milliseconds(30))
        #expect(await server.scheduleRequests.count == asked)
    }

    @Test func aGuideFromLongAgoReadsItsListAgain() async {
        let server = FakeLiveTV()
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults(), guideLife: .zero)
        await model.start()
        await until { model.guide.total == 150 }
        let every = model.guide
        model.select(.named("NEWS"))
        await until { model.guide.total == 150 }
        await server.list([LiveChannel(id: "new", name: "DNW")])
        model.select(.all)
        // the old rows are there at once, and then the new list takes their place.
        #expect(model.guide === every)
        #expect(model.guide.total == 150)
        await until { model.guide.total == 1 }
        #expect(model.guide.channel(at: 0)?.id == "new")
    }

    @Test func aGuideOutOfSightAsksForNoSchedules() async {
        let server = FakeLiveTV()
        await server.loseSchedules(true)
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults())
        await model.start()
        model.guide.waits.rests = [.milliseconds(5)]
        model.guide.show(rows: 0..<10, from: at(0))
        // it tries again and again while its rows are on screen.
        for _ in 0..<200 {
            if await server.scheduleRequests.count > 6 { break }
            try? await Task.sleep(for: .milliseconds(10))
        }
        #expect(await server.scheduleRequests.count > 6)
        model.select(.named("NEWS"))
        try? await Task.sleep(for: .milliseconds(30))
        let asked = await server.scheduleRequests.count
        try? await Task.sleep(for: .milliseconds(80))
        #expect(await server.scheduleRequests.count == asked)
        await server.loseSchedules(false)
        model.select(.all)
        model.guide.show(rows: 0..<10, from: at(0))
        await until { model.guide.program(on: "c5", at: at(0.5)) != nil }
        #expect(model.guide.program(on: "c5", at: at(0.5)) != nil)
    }

    @Test func aRefreshOutlivesThePageThatAskedForIt() async {
        let server = FakeLiveTV()
        await server.answer(after: .milliseconds(30))
        let model = LiveTVModel(source: server, accountKey: "a", defaults: defaults())
        let page = Task { await model.refresh() }
        try? await Task.sleep(for: .milliseconds(10))
        page.cancel()
        await until { model.guide.total == 150 }
        #expect(model.guide.total == 150)
    }

    @Test func aReloadThatIsCalledOffReadsTheWholeListLater() async {
        func channels(_ count: Int) -> [LiveChannel] { (0..<count).map { LiveChannel(id: "c\($0)", name: "Channel \($0)") } }
        let server = FakeLiveTV()
        // more rows than the store reads in a hurry.
        await server.list(channels(500))
        let store = LiveGuideStore(group: .all, source: server, opening: 10, pageSize: 50)
        store.waits.rests = [.milliseconds(5)]
        await store.start()
        await until { store.total == 500 }
        await server.list(channels(520))
        await server.answer(after: .milliseconds(30))
        let page = Task { await store.reload() }
        try? await Task.sleep(for: .milliseconds(10))
        page.cancel()
        await server.answer(after: .zero)
        await until { store.total == 520 }
        #expect(store.total == 520)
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

// parity: browse.live-versions
struct ChannelIdentityTests {
    private func key(_ name: String, group: String? = nil) -> String? { ChannelIdentity(name, group: group, region: "US").key }

    @Test(arguments: [
        ["CA | Maple Pulse 31 (MP31)", "CA: MP 31", "CA: MP31 HD"],
        ["ZUM (EAST)", "ZUM (EAST SD)", "US | ZUM (East)", "US: ZUM EAST"],
        ["TSN 1 [HD]", "CA | TSN 1 [FHD]", "CA: TSN1 FHD"],
        ["US | FS1", "FOX SPORTS 1 (HD)"],
        ["CA: (GLB) PINE SPARK", "CA | Pine Spark"],
        ["CA | City TV Maple Bay", "CA: CITY MAPLE BAY"],
        ["UK: DAVE | FHD VIP", "UK| U&DAVE FHD"],
        ["AK | NORTHPORT | ABC - KQZN", "ABC (KQZN) Northport AK"],
        // a note, a country at the end, and an old name.
        ["CA | Sportsnet East [FHD]", "Sportsnet (East)"],
        ["CA | PINE TV Canada", "CA: PINE TV HD"],
        ["US | Chicago Sports Network [CHSN]", "US: CHSN"],
        ["US | NBC Sports Harbor City", "US: NBCSN HARBOR CITY"],
        ["CA | CityNews 24/7 Maple Bay", "CA: CITY NEWS MAPLE BAY"],
        ["US: MSNBC - MS NOW FHD", "US | MS NOW", "US: MSNBC"],
        ["UK | Sky Sports Main Event [UHD]", "UK| SKY SPORTS MAIN EVENTS FHD"],
        // most lists put ireland's channels with the ones of the uk.
        ["UK | RTE 1 [FHD]", "UK: RTE ONE VIP", "IE: RTÉ One"], ["UK | Virgin 1 [UHD]", "IRE: Virgin One FHD", "IE | Virgin Media One HD"],
    ])
    func copiesAreOneChannel(names: [String]) {
        #expect(Set(names.map { key($0) }).count == 1)
        #expect(key(names[0]) != nil)
    }

    @Test(arguments: [
        ("ZUM (EAST)", "ZUM (WEST)"), ("CA | Sportsreel East", "CA | Sportsreel West"), ("CA | KSN 1", "CA | KSN 2"),
        ("US | DNW", "UK | DNW"), ("OH | LAKEVIEW | ABC - WQZX", "OH | LAKEVIEW | FOX - WQZX"), ("UK | QUV 2", "UK | QUV 2 +1"),
        // the one of Wales.
        ("UK: QUV One", "UK: QUV One (W)"),
    ])
    func otherChannelsStayApart(one: String, other: String) {
        #expect(key(one) != key(other))
    }

    @Test func aKeyKnowsEveryWayToWriteItsName() throws {
        func names(_ key: String) -> [String]? { ChannelIdentity.names(of: key)?.names }
        #expect(ChannelIdentity.names(of: "us/foxsports1+backup")?.country == "us")
        #expect(names("us/foxsports1+backup") == ["foxsports1", "fs1"])
        // the station's own logo, and then its network's.
        #expect(names("us/=wabc-abc") == ["wabc", "abcwabc", "abc"])
        #expect(names("us/zum-west") == ["zum"])
        #expect(try #require(names("uk/quv2plus1")).contains("quv2"))
        #expect(names("id:42") == nil)
    }

    @Test func aStationIsNotACountryAndIrelandIsNotIran() {
        #expect(key("CW (KQZW) Harbor City") == "us/=kqzw-cw")
        #expect(key("IR| QUV ONE HD", group: "IR| IRELAND UHD") == "ie/quvone")
        #expect(key("IR| VORN 1", group: "IR| IRAN")?.hasPrefix("ir/") == true)
    }

    @Test func theGroupsCountryWinsOverTheOneInALongerTag() {
        // not from Curacao, and not from Poland.
        #expect(key("NL-CW| QUV 1", group: "NL| NEDERLAND") == key("NL: QUV 1"))
        #expect(key("OVAL PL: OVAL SPORTS 4", group: "UK| SPORTS UHD")?.hasPrefix("uk/ovalsports4") == true)
    }

    @Test func anEventFeedIsNeverACopy() {
        #expect(key("Tennis 08: NO EVENT") == nil)
        #expect(LiveChannel(id: "1", name: "PPV 01").identity != LiveChannel(id: "2", name: "PPV 01").identity)
    }

    @Test func theNameHasNoMarksAndTheMarksSayThePicture() {
        let channel = LiveChannel(id: "1", name: "US-SD | VORNews")
        #expect(channel.plainName == "VORNews")
        #expect(channel.quality.label == "SD")
        #expect(LiveChannel(id: "1", name: "UK| OVAL SPORTS 4 UHD").quality.label == "4K")
        #expect(LiveChannel(id: "1", name: "KSN 1").quality.label == nil)
    }
}

// parity: browse.live-versions
@MainActor
struct LiveVersionTests {
    private let list = [
        LiveChannel(id: "sd", name: "ZUM (EAST SD)", group: "NEWS"), LiveChannel(id: "hd", name: "ZUM (EAST)"), LiveChannel(id: "cnn", name: "DNW"),
        LiveChannel(id: "pony", name: "US | ZUM (East)"), LiveChannel(id: "old", name: "CA: MP 31"),
        LiveChannel(id: "pulse", name: "CA | Maple Pulse 31 (MP31)"), LiveChannel(id: "4k", name: "US: ZUM EAST 4K"),
    ]
    private func model(_ server: FakeLiveTV) -> LiveTVModel {
        LiveTVModel(source: server, accountKey: "a", defaults: UserDefaults(suiteName: "livetv-\(UUID().uuidString)")!)
    }

    private func until(_ condition: () -> Bool) async {
        for _ in 0..<200 where !condition() { try? await Task.sleep(for: .milliseconds(10)) }
    }

    @Test func theCopiesOfAChannelShareOneRow() async throws {
        let server = FakeLiveTV()
        await server.list(list)
        let store = LiveGuideStore(group: .all, source: server, opening: 2, pageSize: 3)
        await store.start()
        #expect(store.channel(at: 0)?.versions.map(\.id) == ["sd", "hd"])
        store.show(rows: 0..<2, from: at(0))
        await until { store.total == 3 }
        // no row moved while the rest of the list came in.
        #expect((0..<3).map { store.channel(at: $0)?.id } == ["sd", "cnn", "old"])
        #expect(store.channel(at: 0)?.versions.map(\.id) == ["sd", "hd", "pony", "4k"])
        // 4k is a choice, and sd is the last one to try.
        #expect(store.channel(at: 0)?.bestFirst.map(\.id) == ["hd", "pony", "4k", "sd"])
    }

    @Test func theScheduleComesFromTheCopyThatHasOne() async {
        let server = FakeLiveTV()
        await server.list([list[0], LiveChannel(id: "hd", name: "ZUM (EAST)", current: program("now", 0, 1, channel: "hd"))])
        let store = LiveGuideStore(group: .all, source: server)
        await store.start()
        #expect(!list[0].hasSchedule)
        #expect(store.channel(at: 0)?.hasSchedule == true)
        #expect(store.program(on: "sd", at: at(0.5))?.id == "now")
        store.show(rows: 0..<1, from: at(0))
        await until { store.program(on: "sd", at: at(0.5))?.name == "Show" }
        #expect(await server.scheduleRequests.first == ["hd"])
        #expect(store.program(on: "sd", at: at(0.5))?.name == "Show")
    }

    @Test func aServerWithItsOwnLimitLosesNoChannel() async {
        for hidden in [[], ["NEWS"]] as [Set<String>] {
            let server = FakeLiveTV()
            await server.answer(atMost: 20)
            let store = LiveGuideStore(group: .all, source: server, hidden: hidden, opening: 10, pageSize: 50)
            await store.start()
            let count = hidden.isEmpty ? 150 : 90
            store.show(rows: 0..<150, from: at(0))
            await until { store.total == count }
            #expect((0..<count).compactMap { store.channel(at: $0)?.id } == (150 - count..<150).map { "c\($0)" })
        }
    }

    @Test func aSearchFindsEverySpellingOnce() async throws {
        let server = FakeLiveTV()
        await server.list(list)
        let model = model(server)
        for term in ["MP31", "mp 31"] {
            let task = Task { await model.search(term) }
            await until { model.finder.results.term == term && !model.finder.results.isEmpty }
            let found = model.finder.results.channels.map(\.channel)
            #expect(found.map(\.identity) == ["ca/mp31"])
            #expect(Set(found[0].versions.map(\.id)) == ["old", "pulse"])
            task.cancel()
        }
        #expect(LiveTVModel.spellings(of: "MP31") == ["MP31", "MP 31"])
        #expect(LiveTVModel.clues(to: [LiveChannel(id: "1", name: "US: ZUM EAST")]) == ["ZUM", "ZUM East", "ZUM (East)"])
        #expect(LiveTVModel.clues(to: [LiveChannel(id: "1", name: "FL | Harbor City | CBS WQZP")]) == ["wqzp"])
    }

    @Test func aChannelFromARailFindsItsOtherVersions() async {
        let server = FakeLiveTV()
        await server.list(list)
        let model = model(server)
        #expect(await model.versions(of: list[1]).map(\.id) == ["hd", "pony", "4k", "sd"])
        // a hidden group stays hidden.
        model.setHidden(true, [.named("NEWS")])
        #expect(await model.versions(of: list[1]).map(\.id) == ["hd", "pony", "4k"])
        model.choose("sd", of: list[1])
        #expect(model.chosenVersion(of: list[3]) == "sd")
    }

    private actor Asked {
        var ids: [String] = []
        func add(_ id: String) { ids.append(id) }
    }

    @Test func versionsDeliverEveryProviderReplyIncludingUnnamedSources() async {
        let server = FakeLiveTV()
        let names = ["hd": "A", "sd": "A", "4k": "C"]
        await server.provide(names)
        let live = model(server)
        let versions = [list[0], list[1], list[3], list[6]]
        var replies: [String] = []
        let complete = await live.loadProviders(for: versions) { id, name in
            #expect(name == names[id])
            replies.append(id)
        }
        #expect(complete)
        #expect(replies.sorted() == ["4k", "hd", "pony", "sd"])
    }

    @Test func failedProviderRequestsAllowRetryAndKeepOtherNames() async {
        let server = FakeLiveTV()
        let names = ["sd": "A", "pony": "B", "4k": "C"]
        await server.provide(names, failures: ["hd"])
        let live = model(server)
        let versions = [list[0], list[1], list[3], list[6]]
        var replies: [String: String] = [:]
        let complete = await live.loadProviders(for: versions) { replies[$0] = $1 }
        #expect(!complete)
        #expect(replies == names)
        await server.provide(["hd": "D"])
        let retried = await live.loadProviders(for: [list[1]]) { replies[$0] = $1 }
        #expect(retried)
        #expect(replies["hd"] == "D")
    }

    @Test func theProviderThatPlaysIsLeftAlone() async {
        let server = FakeLiveTV()
        await server.provide(["hd": "A", "sd": "A", "pony": "B", "4k": "C"])
        let suite = UserDefaults(suiteName: "livetv-\(UUID().uuidString)")!
        let model = LiveTVModel(source: server, accountKey: "a", defaults: suite, closingTime: .zero)
        let versions = [list[1], list[0], list[3], list[6]], asked = Asked()
        let full = PlayerVideoFacts(width: 1920, height: 1080, frameRate: 59.94, isCounted: true)
        func measure(playing: Bool) {
            model.measurePictures(of: versions, besides: list[1], playing: playing) { version in
                await asked.add(version.id)
                return version.id == "4k" ? nil : full
            }
        }
        measure(playing: true)
        await until { model.picture(of: "pony") != nil }
        await model.waitForPictures()
        #expect(await asked.ids.sorted() == ["4k", "pony"])
        // the player says what the stream claims, which does not replace the count.
        model.remember(picture: PlayerVideoFacts(width: 1280, height: 720, frameRate: 25), of: "hd")
        model.remember(picture: PlayerVideoFacts(width: 1920, height: 1080, frameRate: 25), of: "pony")
        // after it closes, its own provider is free. what is known or silent is not asked again.
        measure(playing: false)
        await model.waitForPictures()
        // the ones of one provider keep their order.
        #expect(await asked.ids.suffix(2) == ["hd", "sd"])
        #expect(await asked.ids.count == 4)
        // the next launch still knows them.
        let next = LiveTVModel(source: server, accountKey: "a", defaults: suite)
        #expect(["hd", "sd", "pony"].map { next.picture(of: $0)?.label } == Array(repeating: "1080p · 60 fps", count: 3))
        #expect(next.picture(of: "4k") == nil)
    }

    @Test func aTunerThatPlaysIsNotAskedForMore() async {
        let server = FakeLiveTV()
        await server.provide(["hd": "Tuner", "sd": "Tuner"])
        let model = LiveTVModel(source: server, accountKey: "a", defaults: UserDefaults(suiteName: "livetv-\(UUID().uuidString)")!, closingTime: .zero)
        let asked = Asked()
        for playing in [true, false] {
            model.measurePictures(of: [list[1], list[0]], besides: list[1], playing: playing) { await asked.add($0.id); return nil }
            await model.waitForPictures()
            #expect(await asked.ids == (playing ? [] : ["hd", "sd"]))
        }
    }

    @Test func aCheckTheViewerAsksForLooksAgain() async {
        let server = FakeLiveTV()
        await server.provide(["hd": "A", "sd": "A", "pony": "B", "4k": "C"])
        let model = LiveTVModel(source: server, accountKey: "a", defaults: UserDefaults(suiteName: "livetv-\(UUID().uuidString)")!, closingTime: .zero)
        let versions = [list[1], list[0], list[3], list[6]], ids = Set(versions.map(\.id)), asked = Asked()
        let old = PlayerVideoFacts(width: 1920, height: 1080, frameRate: 60, isCounted: true)
        let new = PlayerVideoFacts(width: 1280, height: 720, frameRate: 60, isCounted: true)
        for version in versions { model.remember(picture: old, of: version.id) }
        func check(besides own: LiveChannel?) async {
            model.measurePictures(of: versions, besides: own, playing: true, again: ids) { version in
                await asked.add(version.id)
                if version.id == "4k" { throw URLError(.badServerResponse) }
                return new
            }
            #expect(model.isChecking)
            await model.waitForPictures()
            #expect(!model.isChecking && model.measuringIDs.isEmpty)
        }
        // the provider on screen is left alone, also when the viewer asks.
        await check(besides: list[1])
        #expect(await asked.ids.sorted() == ["4k", "pony"])
        #expect(model.picture(of: "pony") == new && model.picture(of: "sd") == old)
        // what gave no stream says so, and keeps the picture it had.
        #expect(model.didNotOpen("4k") && !model.didNotOpen("pony") && model.picture(of: "4k") == old)
        // nothing plays, so nothing is spared.
        await check(besides: nil)
        #expect(await asked.ids.suffix(4).sorted() == ["4k", "hd", "pony", "sd"])
        model.note(opened: true, "4k")
        #expect(!model.didNotOpen("4k"))
    }

    private actor Lanes {
        private var open: [String: Int] = [:]
        private(set) var most = 0, mostOfOne = 0
        func start(_ provider: String) {
            open[provider, default: 0] += 1
            most = max(most, open.values.reduce(0, +))
            mostOfOne = max(mostOfOne, open.values.max() ?? 0)
        }
        func end(_ provider: String) { open[provider, default: 0] -= 1 }
        var total: Int { open.values.reduce(0, +) }
    }

    @Test func providersAreLookedAtTogetherAndEachOneStreamAtATime() async {
        let server = FakeLiveTV()
        // the last two have no name, so they can be from any of the others.
        let names = ["1": "A", "2": "A", "3": "B", "4": "B", "5": "C", "6": "D"]
        await server.provide(names)
        let model = model(server), lanes = Lanes()
        let versions = (1...8).map { LiveChannel(id: "\($0)", name: "MP31") }
        model.measurePictures(of: versions, besides: nil, playing: true) { version in
            let provider = names[version.id] ?? ""
            if provider.isEmpty { #expect(await lanes.total == 0) }
            await lanes.start(provider)
            try await Task.sleep(for: .milliseconds(30))
            await lanes.end(provider)
            return PlayerVideoFacts(width: 1920, height: 1080, frameRate: 50, isCounted: true)
        }
        await model.waitForPictures()
        #expect(await lanes.most == 3)
        #expect(await lanes.mostOfOne == 1)
        #expect(versions.allSatisfy { model.picture(of: $0.id) != nil })
    }

    @Test func aRefusalRightAfterAnotherStreamGetsOneMoreTry() async {
        let server = FakeLiveTV()
        await server.provide(["1": "A", "2": "A", "3": "A", "4": "A"])
        let model = LiveTVModel(source: server, accountKey: "a", defaults: UserDefaults(suiteName: "livetv-\(UUID().uuidString)")!, closingTime: .zero)
        let asked = Asked()
        model.measurePictures(of: (1...4).map { LiveChannel(id: "\($0)", name: "MP31") }, besides: nil, playing: true) { version in
            let before = await asked.ids.count { $0 == version.id }
            await asked.add(version.id)
            // the provider still counts the first stream, and the other two are broken.
            if version.id == "2" && before == 0 || ["3", "4"].contains(version.id) { throw URLError(.badServerResponse) }
            return PlayerVideoFacts(width: 1920, height: 1080, frameRate: 50, isCounted: true)
        }
        await model.waitForPictures()
        // the fourth comes after one that did not open, so nothing can be in its way.
        #expect(await asked.ids == ["1", "2", "2", "3", "3", "4"])
        #expect((1...4).map { model.didNotOpen("\($0)") } == [false, false, true, true])
    }

    @Test func aPictureWithoutItsRateIsLookedAtAgain() async {
        let server = FakeLiveTV()
        let model = model(server), asked = Asked()
        // as saved by a version that ran out of time.
        model.remember(picture: PlayerVideoFacts(width: 3840, height: 2160, isCounted: true), of: "4k")
        for _ in 0..<2 {
            model.measurePictures(of: [list[6]], besides: nil, playing: true) { version in
                await asked.add(version.id)
                return PlayerVideoFacts(width: 3840, height: 2160)
            }
            await model.waitForPictures()
        }
        // once for each launch, not each time the drawer opens.
        #expect(await asked.ids == ["4k"])
        model.remember(picture: PlayerVideoFacts(width: 3840, height: 2160, frameRate: 50), of: "4k")
        #expect(model.picture(of: "4k")?.label == "4K · 50 fps")
    }

    @Test func aPictureKeepsTheBetterLook() {
        let counted = PlayerVideoFacts(width: 1920, height: 1080, frameRate: 50, isCounted: true)
        let claimed = PlayerVideoFacts(width: 1920, height: 1080, frameRate: 25), bare = PlayerVideoFacts(width: 1920, height: 1080)
        let other = PlayerVideoFacts(width: 1280, height: 720, frameRate: 25)
        #expect(counted.updated(with: claimed) == counted)
        #expect(claimed.updated(with: counted) == counted)
        #expect(claimed.updated(with: bare) == claimed)
        #expect(bare.updated(with: claimed) == claimed)
        #expect(counted.updated(with: other) == other)
        #expect(PlayerVideoFacts(width: 3840, height: 1608).label == "4K")
    }

    @Test func aFavoriteIsTheChannelAndNotOneCopy() async throws {
        let server = FakeLiveTV()
        await server.list(list)
        let model = model(server)
        await model.start()
        await until { model.guide.total == 3 }
        try await model.setFavorite(true, list[3])
        #expect(model.isFavorite(list[0]))
        #expect(model.guide.channel(at: 0)?.hasFavorite == true)
        try await model.setFavorite(false, try #require(model.guide.channel(at: 0)))
        #expect(await server.favorites.isEmpty)
        #expect(!model.isFavorite(list[0]))
    }
}

// parity: settings.channel-logos
struct LiveListingsTests {
    /// The files of one country as they are on the device, made just now, so nothing loads from the network.
    private func listings(_ choice: ChannelLogoSource, server: FakeLiveTV, start: Date = at(0)) throws -> LiveListings {
        let folder = FileManager.default.temporaryDirectory.appending(path: "listings-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let from = Int(start.timeIntervalSince1970)
        let text = "\(from)\t\(from + 3600)\tMP31 Breakfast\t\tNews.\n"
        try Data("ca/mp31\tMP31.ca\tMP 31\thttps://e.org/a\nca/qltv\tqltvcanada.ca\tCANADA QLTV\t\n".utf8).write(to: folder.appending(path: "ca.tsv"))
        let books = folder.appending(path: "books")
        try FileManager.default.createDirectory(at: books, withIntermediateDirectories: true)
        try Data(text.utf8).write(to: books.appending(path: "ca.txt"))
        try Data("MP31.ca\t0\t\(text.utf8.count)\n".utf8).write(to: books.appending(path: "ca.tsv"))
        let directory = EPGDirectory(folder: folder)
        return LiveListings(server: server, choice: choice, directory: directory, schedules: EPGSchedules(folder: books, directory: directory))
    }

    private let channels = [LiveChannel(id: "1", name: "CA | Maple Pulse 31 (MP31)"), LiveChannel(id: "2", name: "CA: QLTV HD")]

    @Test func theChosenSourceNamesTheChannels() async throws {
        let server = FakeLiveTV()
        #expect(await (try listings(.automatic, server: server)).named(channels).map(\.name) == ["MP 31", "QLTV"])
        #expect(await (try listings(.server, server: server)).named(channels).map(\.name) == ["CA | Maple Pulse 31 (MP31)", "CA: QLTV HD"])
    }

    @Test func onlyWhatTheListLacksTakesALogoFromElsewhere() async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "listings-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data("ca/mp31\tMP31.ca\tMP 31\thttps://e.org/a\nca/qltv\tqltvcanada.ca\tCANADA QLTV\thttps://e.org/b\nca/bare\tBare.ca\tBare\t\n".utf8).write(to: folder.appending(path: "ca.tsv"))
        // a machine picked the second logo, and the third has none. a feed is in no list.
        #expect(await EPGDirectory(folder: folder).withoutLogo(["ca/mp31", "ca/qltv", "ca/bare", "ca/new", "id:7"]) == ["ca/qltv", "ca/bare", "ca/new", "id:7"])
    }

    @Test func aListingIsASchedule() async throws {
        let server = FakeLiveTV()
        #expect(await (try listings(.automatic, server: server)).named(channels).map(\.hasSchedule) == [true, true])
        #expect(await (try listings(.server, server: server)).named(channels).map(\.hasSchedule) == [false, false])
    }

    @Test func aChannelComesWithTheProgramOfItsListing() async throws {
        let start = Date.now.addingTimeInterval(-600)
        func named(_ choice: ChannelLogoSource) async throws -> [String?] {
            let programs = channels.map { LiveProgram(id: "s\($0.id)", channelID: $0.id, name: "Server", start: start, end: start.addingTimeInterval(3600)) }
            let known = zip(channels, programs).map { LiveChannel(id: $0.id, name: $0.serverName, current: $1) }
            return await (try listings(choice, server: FakeLiveTV(), start: start)).named(known).map(\.current?.name)
        }
        // the second channel is in the list, but the guide has no programs for it.
        #expect(try await named(.automatic) == ["MP31 Breakfast", "Server"])
        #expect(try await named(.server) == ["Server", "Server"])
    }

    @Test func theServerHasTheGuideForWhatTheListingLacks() async throws {
        let server = FakeLiveTV()
        let listings = try listings(.automatic, server: server)
        let programs = try await listings.livePrograms(for: listings.named(channels), from: at(0), to: at(1))
        #expect(programs.map(\.name) == ["MP31 Breakfast", "Show"])
        #expect(programs.map(\.channelID) == ["1", "2"])
        #expect(await server.scheduleRequests == [["2"]])
        // another choice brings the server's guide back.
        listings.follow(.server)
        #expect(try await listings.livePrograms(for: listings.named(channels), from: at(0), to: at(1)).map(\.name) == ["Show", "Show"])
    }

    @Test(arguments: [1, 7, 4096])
    func keepsTheProgramsOfTheNextDays(pieceSize: Int) {
        let xml = """
            <tv><channel id="MP31.ca"/>
            <programme start="20270115080000 +0000" stop="20270115090000 +0000" channel="MP31.ca"><title lang="en">Rock &amp; Roll &#39;n&#39; More</title>\
            <sub-title>One</sub-title><desc>Two\n lines</desc></programme>
            <programme start="20270115040000 -0500" stop="20270115050000 -0500" channel="MP31.ca"><title>Later</title><desc/></programme>
            <programme start="20270115080000 +0000" stop="20270115090000 +0000" channel="Other.ca"><title>Other</title></programme>
            <programme start="20270125080000 +0000" stop="20270125090000 +0000" channel="MP31.ca"><title>Far</title></programme></tv>
            """
        // 2027-01-15 08:00 in utc.
        let scanner = ProgramScanner(ids: ["MP31.ca"], window: at(-3)...at(75))
        let bytes = Data(xml.utf8)
        for start in stride(from: 0, to: bytes.count, by: pieceSize) { scanner.add(bytes[start..<min(bytes.count, start + pieceSize)]) }
        #expect(String(decoding: scanner.kept, as: UTF8.self) == """
            1800000000\t1800003600\tRock & Roll 'n' More\tOne\tTwo lines
            1800003600\t1800007200\tLater\t\t

            """)
        #expect(scanner.places == ["MP31.ca": 0..<scanner.kept.count])
    }

    @Test func countsTheSitesOwnChannelsSinceTheLastOneThatPeopleMade() {
        func program(_ id: String) -> String {
            #"<programme start="20270115080000 +0000" stop="20270115090000 +0000" channel="\#(id)"><title>A</title></programme>"#
        }
        let scanner = ProgramScanner(ids: [], window: at(-3)...at(75))
        scanner.add(Data("<tv>\(program("dnw(hd).us"))\(program("dnw(hd).us"))\(program("zum.us"))".utf8))
        #expect(scanner.strangers == 2)
        scanner.add(Data(program("DNW.us").utf8))
        #expect(scanner.strangers == 0)
    }

    @Test func aNameInCapitalsTakesTheOnesOfItsID() {
        #expect(EPGDirectory.cased("KITE CHANNEL", like: "KiteChannel.ca") == "Kite Channel")
        #expect(EPGDirectory.cased("QUV DRAMA", like: "QUVDramaChannel.ca") == "QUV DRAMA")
        #expect(EPGDirectory.cased("KSN 1", like: "KSN1.ca") == "KSN 1")
        let found = EPGDirectory.listings([("ABCEast_WABC.us", "US - ABC East WABC", nil), ("X.us", "DKO - VORN+ 058", nil)], country: "us")
        #expect(found["us/abc"]?.name == "ABC East")
        #expect(found["us/=wabc-abc"]?.id == "ABCEast_WABC.us")
        #expect(found.count == 2)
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

    // parity: browse.live-versions
    @Test func aVersionIsNamedAfterItsProvider() async throws {
        let service = service("playlist.test")
        #expect(try await service.liveOrigin(channelID: "1") == LiveOrigin(name: "My Provider", isProvider: true))
        #expect(try await service.liveOrigin(channelID: "2") == LiveOrigin(name: "Tuner 1", isProvider: false))
        #expect(try await service.liveOrigin(channelID: "3") == nil)
    }

    @Test func aGroupWithABarInItsNameHasItsChannels() async throws {
        // straight away, as at launch with this group saved.
        let page = try await service("playlist.test").liveChannels(in: .named("24/7 | E-H"), startIndex: 0, limit: 60)
        #expect(page.channels.map(\.name) == ["Lanterns"])
    }

    @Test func aProvidersGroupsCountOnlyWhenTheServerFiltersByThem() async throws {
        #expect(try await service("playlist.test").liveGroups() == [.named("NEWS"), .named("KIDS"), .named("24/7 | E-H")])
        // this one ignores the group filter, and knows which channels show news and sports.
        #expect(try await service("tuner.test").liveGroups() == [.category(.news), .category(.sports)])
        // this one has not counted its channels yet, and gives every list the same total.
        #expect(try await service("cold.test").liveGroups() == [.named("NEWS"), .named("KIDS"), .named("24/7 | E-H")])
        // no answer is not the same as no groups.
        await #expect(throws: (any Error).self) { try await service("broken.test").liveGroups() }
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
        case "/Genres" where components.host == "broken.test":
            client?.urlProtocol(self, didFailWithError: URLError(.timedOut))
            return
        case "/Genres":
            body = #"{"Items":[{"Id":"a","Name":"NEWS"},{"Id":"b","Name":"KIDS"},{"Id":"c","Name":"NEWS"},{"Id":"d","Name":"24/7 | E-H"}]}"#
        // names are split at each "|", as a server does, so only the ID finds this one.
        // a group it does not have is empty, unless it ignores the filter.
        case "/LiveTv/Channels" where !tuner && value("genres").map { !["NEWS", "KIDS"].contains($0) } == true:
            body = #"{"TotalRecordCount":0,"Items":[]}"#
        case "/LiveTv/Channels" where value("genreIds") == "d":
            body = #"{"TotalRecordCount":1,"Items":[{"Id":"9","Name":"Lanterns"}]}"#
        case "/LiveTv/Channels":
            let filtered = tuner ? value("isNews") != nil || value("isSports") != nil : value("genres") != nil
            body = #"{"TotalRecordCount":\#(components.host == "cold.test" ? 101 : filtered ? 12 : 200),"Items":[{"Id":"1","Name":"ABC","ChannelNumber":"7","ImageTags":{"Primary":"t"},"UserData":{"IsFavorite":true}},{"Id":"2","Name":" "}]}"#
        case "/LiveTv/Programs":
            body = #"""
            {"Items":[{"Id":"p","Name":"News","ChannelId":"1","StartDate":"2026-12-21T19:00:00.000Z","EndDate":"2026-12-21T22:00:00.0000000Z"},
            {"Id":"q","Name":"Broken","ChannelId":"1","StartDate":"2026-12-21T22:00:00.000Z","EndDate":"2026-12-21T19:00:00.000Z"}]}
            """#
        case "/Items/1/PlaybackInfo":
            body = #"{"PlaySessionId":"s","MediaSources":[{"Id":"x","Name":"live\n My Provider\n HLS","aiostreams":{"name":"live","addon":"My Provider","index":0}}]}"#
        case "/Items/2/PlaybackInfo":
            body = #"{"MediaSources":[{"Name":"Tuner 1"}]}"#
        case "/Items/3/PlaybackInfo":
            body = #"{"MediaSources":[{"Name":"live\n HLS"}]}"#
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
        #expect((0..<6).map { recovery.next(at: Double($0)) } == [0.5, 2, 5, 10, 15, nil])
    }

    @Test func onlyHalfAMinuteOfPlaybackGivesTheTriesBack() {
        var recovery = LiveRecovery()
        _ = recovery.next(at: 0)
        recovery.played(at: 1)
        recovery.played(at: 30)
        #expect(recovery.next(at: 31) == 2)
        // the time counts from the last break, not from the first picture.
        recovery.played(at: 40)
        recovery.played(at: 65)
        #expect(recovery.next(at: 66) == 5)
        recovery.played(at: 100)
        recovery.played(at: 130)
        #expect(recovery.next(at: 131) == 0.5)
    }
}

struct LiveRewindTests {
    private let now = Date(timeIntervalSince1970: 1_797_878_550) // 18:42:30 utc
    private let start = Date(timeIntervalSince1970: 1_797_877_920)

    @Test func theBarIsFullUntilTheViewerGoesBack() {
        let live = LiveRewind(range: 100...700, position: 690, secondsBehindLive: 10, isBehind: false, now: now)
        #expect(live?.start == start)
        #expect(live?.progress == 1)
        let back = LiveRewind(range: 100...700, position: 400, secondsBehindLive: 300, isBehind: true, now: now)
        #expect(back?.start == start)
        #expect(back?.progress == 0.5)
    }

    @Test func aChannelThatCannotGoBackHasNoBar() {
        #expect(LiveRewind(range: nil, position: 5, secondsBehindLive: 0, isBehind: false, now: now) == nil)
        // nothing watched yet is still live.
        #expect(LiveRewind(range: 0...0, position: 0, secondsBehindLive: 0, isBehind: true, now: now)?.progress == 1)
    }
}

struct LiveEdgeTests {
    /// A stream in ten-second segments: the distance climbs and drops all the time.
    private func run(_ edge: inout LiveEdge, from start: Double, seconds: Double, offset: Double = 0, playing: Bool = true) -> Set<Bool> {
        var seen: Set<Bool> = []
        for step in 0..<Int(seconds * 4) {
            let time = start + Double(step) / 4
            edge.update(distance: offset + 4 + time.truncatingRemainder(dividingBy: 10), playing: playing, buffering: false, at: time)
            seen.insert(edge.isBehind)
        }
        return seen
    }

    @Test func aMovingBufferNeverChangesTheAnswer() {
        var edge = LiveEdge()
        #expect(run(&edge, from: 0, seconds: 120) == [false])
        edge.jumpedBack()
        #expect(run(&edge, from: 120, seconds: 120, offset: 10) == [true])
        edge.returnedToLive()
        #expect(run(&edge, from: 240, seconds: 120) == [false])
    }

    @Test func aStreamThatOpensWithABurstIsLive() {
        var edge = LiveEdge()
        for step in 0..<240 { edge.update(distance: min(22, Double(step) * 5), playing: true, buffering: false, at: Double(step) / 4) }
        #expect(!edge.isBehind)
        // it can still fall behind from there.
        for step in 240..<280 { edge.update(distance: 40, playing: true, buffering: false, at: Double(step) / 4) }
        #expect(edge.isBehind)
    }

    @Test func onlyALongPausePutsTheViewerBehind() {
        var edge = LiveEdge()
        _ = run(&edge, from: 0, seconds: 20)
        #expect(run(&edge, from: 20, seconds: 3, playing: false) == [false])
        #expect(run(&edge, from: 23, seconds: 4, playing: false).contains(true))
    }

    @Test func aJumpThatLandsNearLiveCountsAsLive() {
        var edge = LiveEdge()
        _ = run(&edge, from: 0, seconds: 20)
        edge.jumpedBack()
        edge.update(distance: 22, playing: true, buffering: false, at: 20)
        #expect(edge.reachesLive(by: 10))
        edge.update(distance: 34, playing: true, buffering: false, at: 20.25)
        #expect(!edge.reachesLive(by: 10))
    }
}

/// The public logo for a provider's name, for a viewer in one country.
private func logo(of name: String, group: String? = nil, region: String? = "US") -> ChannelLogoCatalog.Match? {
    let parsed = ChannelIdentity(name, group: group, region: region)
    let channel = LiveChannel(id: "1", serverName: name, plainName: parsed.title, identity: parsed.key ?? "id:1", quality: parsed.quality,
                              number: nil, logo: nil, isFavorite: false, group: group, airs: false)
    return ChannelLogoCatalog.shared.match(channel, region: region)
}

struct ChannelInitialsTests {
    @Test func aNoteWithTheNamesInitialsIsAName() {
        #expect(ChannelName("CA | Maple Pulse 31 (MP31)").keys.last == "mp31")
        #expect(ChannelName("CA | Maple Pulse 31 (MP31) [HD]").keys.last == "mp31")
        #expect(logo(of: "CA | Cable Pulse 24 (CP24) [UHD]")?.url.lastPathComponent == "cp24-ca.png")
    }

    @Test(arguments: ["US | Pavo (EAST)", "Pavomundo (KOREAN)", "VORN (2)", "Oval News (OVAL)", "Vorn One (VO)"])
    func anyOtherNoteIsNot(_ name: String) {
        #expect(ChannelName(name).keys == ChannelName(String(name.prefix { $0 != "(" })).keys)
    }
}

struct LogoTileTests {
    /// A 60 by 30 logo from a rule for each pixel.
    private func logo(_ pixel: (Int, Int) -> (UInt8, UInt8, UInt8, UInt8)) -> LogoTile? {
        var rgba: [UInt8] = []
        for y in 0..<30 { for x in 0..<60 { let p = pixel(x, y); rgba += [p.0, p.1, p.2, p.3] } }
        return LogoTile.make(rgba: rgba, width: 60, height: 30)
    }

    private func inside(_ x: Int, _ y: Int, _ inset: Int) -> Bool { x >= inset && x < 60 - inset && y >= inset && y < 30 - inset }

    @Test func aOneColorMarkTurnsWhiteOnItsColor() throws {
        // a red ring with a white hole.
        let tile = try #require(logo { x, y in
            inside(x, y, 10) ? (255, 255, 255, 255) : inside(x, y, 4) ? (220, 0, 0, 255) : (0, 0, 0, 0)
        })
        #expect(tile.route == .redrawn)
        #expect(tile.color == .init(220, 0, 0))
        let pixels = try #require(tile.pixels)
        #expect(Array(pixels[((5 * 60 + 30) * 4)...].prefix(3)) == [255, 255, 255])
        #expect(Array(pixels[((15 * 60 + 30) * 4)...].prefix(3)) == [220, 0, 0])
    }

    @Test func aPaleColorDarkensUntilWhiteReadsOnIt() {
        let orange = LogoTile.tile(for: .init(255, 130, 0))
        #expect(orange.ink == LogoTile.white && LogoColor.whiteContrast(orange.ground) >= 3)
        #expect(LogoTile.tile(for: .init(200, 0, 0)) == (.init(200, 0, 0), LogoTile.white))
    }

    @Test func aFilledLogoGivesTheTileItsEdgeColor() throws {
        let tile = try #require(logo { x, y in inside(x, y, 10) ? (255, 255, 255, 255) : (20, 40, 120, 255) })
        #expect(tile.route == .border)
        #expect(tile.pixels != nil)
        #expect(tile.color == .init(20, 40, 120))
        #expect(abs(tile.ink.left - 10.0 / 60) < 0.001)
    }

    @Test func whiteLetteringStaysAsItIs() throws {
        let tile = try #require(logo { x, y in
            guard inside(x, y, 8) else { return (0, 0, 0, 0) }
            return x > 48 ? (250, 180, 0, 255) : (255, 255, 255, 255)
        })
        #expect(tile.route == .plain)
        #expect(tile.pixels == nil)
    }

    @Test func blackInkTurnsWhiteOnTheNeutralTile() throws {
        let tile = try #require(logo { x, y in inside(x, y, 8) ? (0, 0, 0, 255) : (0, 0, 0, 0) })
        #expect(tile.route == .whitened)
        #expect(tile.color == nil)
    }

    @Test func darkLetteringOnAColoredBoxKeepsItsColors() throws {
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            return x % 8 < 3 && inside(x, y, 10) ? (0, 0, 0, 255) : (250, 200, 30, 255)
        })
        #expect(tile.route == .plain)
        #expect(tile.pixels == nil)
    }

    @Test func aSmallSecondColorDoesNotDecideTheTile() throws {
        // three quarters yellow and one quarter pink.
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            return x > 41 ? (255, 40, 80, 255) : (240, 240, 0, 255)
        })
        #expect(tile.route == .plain)
    }

    @Test func aWhiteLogoTakesTheColorOfAnotherVersion() throws {
        func banner(_ red: UInt8, _ green: UInt8, _ blue: UInt8) throws -> LogoTile {
            try #require(logo { x, y in inside(x, y, 10) ? (255, 255, 255, 255) : (red, green, blue, 255) })
        }
        let white = try #require(logo { x, y in inside(x, y, 8) ? (255, 255, 255, 255) : (0, 0, 0, 0) })
        #expect(white.recolored(like: try banner(0, 90, 170))?.color == .init(0, 90, 170))
        // white does not read on yellow, and a gray banner has no color to give.
        #expect(white.recolored(like: try banner(250, 220, 0)) == nil)
        #expect(white.recolored(like: try banner(60, 60, 64)) == nil)
        let red = try #require(logo { x, y in inside(x, y, 8) ? (220, 0, 0, 255) : (0, 0, 0, 0) })
        #expect(white.recolored(like: red)?.color == .init(220, 0, 0))
        #expect(red.recolored(like: try banner(0, 90, 170)) == nil)
        // the tile of a card is a dark shade, and the card has the color itself.
        let card = try #require(logo { x, _ in x % 6 < 3 ? (200, 0, 0, 255) : (240, 240, 240, 255) })
        #expect(card.isCard && white.recolored(like: card)?.color == .init(200, 0, 0))
    }

    @Test func whiteCP24ArtworkKeepsItsColorAcrossGuideGroups() throws {
        let canada = LiveChannel(id: "canada", name: "CA: CP 24 FHD")
        let favorite = LiveChannel(id: "favorite", name: "CA | Cable Pulse 24 (CP24) [UHD]")
        let url = try #require(ChannelLogoCatalog.shared.match(canada)?.url)
        #expect(url == ChannelLogoCatalog.shared.match(favorite)?.url)
        var colors = LogoTile.SharedColors()
        let white = try #require(logo { x, y in inside(x, y, 8) ? (255, 255, 255, 255) : (0, 0, 0, 0) })
        var red = white
        red.color = .init(200, 1, 2)
        #expect(colors.resolve(white, channel: canada, source: .automatic) == white)
        #expect(colors.resolve(red, channel: favorite, source: .automatic) == red)
        let reused = colors.resolve(white, channel: canada, source: .automatic)
        #expect(reused == red)
        #expect(reused.guideTint(dark: true) == red.guideTint(dark: true))
        var blue = white
        blue.color = .init(0, 90, 170)
        #expect(colors.resolve(blue, channel: canada, source: .automatic) == red)
        #expect(colors.resolve(white, channel: canada, source: .server) == white)
        let cnn = LiveChannel(id: "cnn", name: "US: DNW")
        #expect(colors.resolve(white, channel: cnn, source: .automatic) == white)
        // the next launch starts with search, before the guide has shown the channel.
        var next = LogoTile.SharedColors()
        next.add(try JSONDecoder().decode(LogoTile.SharedColors.self, from: JSONEncoder().encode(colors)))
        #expect(next.resolve(white, channel: canada, source: .automatic) == red)
        // colors from when each address of a logo had its own.
        let old = Data(#"{"colors":{"automatic\nca/cp24\nhttps://example.com/a.png":{"red":200,"green":1,"blue":2}}}"#.utf8)
        var updated = LogoTile.SharedColors()
        updated.add(try JSONDecoder().decode(LogoTile.SharedColors.self, from: old))
        #expect(updated.resolve(white, channel: canada, source: .automatic) == red)
    }

    private func pixel(_ tile: LogoTile, _ x: Int, _ y: Int) -> [UInt8]? {
        tile.pixels.map { Array($0[((y * tile.width + x) * 4)...].prefix(4)) }
    }

    @Test func yellowStaysYellowAndCarriesBlack() throws {
        let tile = try #require(logo { x, y in inside(x, y, 8) ? (255, 210, 0, 255) : (0, 0, 0, 0) })
        #expect(tile.route == .redrawn)
        #expect(tile.color == .init(255, 210, 0))
        #expect(pixel(tile, 30, 15) == [0x16, 0x16, 0x16, 255])
        // orange is dark enough to turn a little darker and keep white.
        #expect(LogoTile.tile(for: .init(240, 110, 20)).ink == LogoTile.white)
        #expect(LogoTile.tile(for: .init(120, 230, 240)).ink == LogoTile.black)
        // the shade of gold goes up to gold, and a real dark green stays.
        let gold = LogoTile.tile(for: .init(142, 133, 51))
        #expect(gold.ink == LogoTile.black && LogoColor.whiteContrast(gold.ground) < 2.5)
        #expect(LogoTile.tile(for: .init(77, 94, 36)) == (.init(77, 94, 36), LogoTile.white))
    }

    @Test func aLogoOfManyColorsSitsOnADarkTileOfItsHue() throws {
        // three quarters red and one quarter green.
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            return x > 41 ? (0, 200, 80, 255) : (230, 20, 20, 255)
        })
        #expect(tile.route == .plain)
        let ground = try #require(tile.color)
        #expect(LogoColor.turn(LogoColor(ground).hue, LogoColor(.init(230, 20, 20)).hue) < 3)
        #expect(LogoColor.whiteContrast(ground) > 7)
        let guide = try #require(tile.guideTint(dark: false))
        #expect(LogoColor.turn(LogoColor(guide).hue, LogoColor(ground).hue) < 3)
    }

    @Test func aTileIsAsLightAsTheLogoStillReadsOn() throws {
        // white lettering, and a sign of one color beside it.
        func lightness(from sign: Int, _ color: (UInt8, UInt8, UInt8)) throws -> Double {
            let tile = try #require(logo { x, y in
                guard inside(x, y, 6) else { return (0, 0, 0, 0) }
                return x >= sign ? (color.0, color.1, color.2, 255) : (255, 255, 255, 255)
            })
            #expect(tile.route == .plain)
            return LogoColor(try #require(tile.color)).lightness
        }
        // a small red sign reads on any red, and a large one only on a darker one.
        #expect(abs(try lightness(from: 48, (228, 27, 35)) - 0.37) < 0.005)
        #expect(abs(try lightness(from: 26, (228, 27, 35)) - 0.31) < 0.005)
        // a yellow one is so light that the size makes no difference.
        #expect(abs(try lightness(from: 26, (255, 214, 0)) - 0.37) < 0.005)
    }

    @Test func aDimWordGetsLighterInItsOwnHue() throws {
        // a white sign, and small lettering in one color under it.
        func signed(_ color: (UInt8, UInt8, UInt8), _ isMark: (Int, Int) -> Bool) throws -> LogoTile {
            try #require(logo { x, y in
                if inside(x, y, 6), y < 14 { return (255, 255, 255, 255) }
                return isMark(x, y) ? (color.0, color.1, color.2, 255) : (0, 0, 0, 0)
            })
        }
        func isLetter(_ x: Int, _ y: Int) -> Bool { inside(x, y, 6) && y >= 20 && x % 5 < 3 }
        func contrast(_ tile: LogoTile, _ x: Int, _ y: Int) throws -> (Double, LogoColor) {
            let mark = try #require(pixel(tile, x, y)), color = LogoTile.RGB(mark[0], mark[1], mark[2])
            return (LogoColor.whiteContrast(try #require(tile.color)) / LogoColor.whiteContrast(color), LogoColor(color))
        }
        // brick red has 1.8:1 on a light red tile. the tile gets darker, and the word lighter.
        let brick: (UInt8, UInt8, UInt8) = (160, 58, 47), hue = LogoColor(.init(160, 58, 47)).hue
        let word = try signed(brick, isLetter), (read, color) = try contrast(word, 11, 22)
        #expect(word.route == .plain && read > 4.4 && read < 4.7)
        #expect(LogoColor.turn(color.hue, hue) < 3)
        #expect(abs(LogoColor(try #require(word.color)).lightness - 0.28) < 0.005)
        #expect(pixel(word, 11, 10) == [255, 255, 255, 255])
        // the part of the row that has aired goes on from that tile.
        #expect(abs(LogoColor(try #require(word.guideTint(dark: true, aired: true))).lightness - 0.3) < 0.005)
        // a box is easy to see, so it keeps more of its color.
        let box = try signed(brick) { x, y in (26..<34).contains(x) && (16..<24).contains(y) }
        #expect(abs(try contrast(box, 30, 20).0 - 3) < 0.15)
        // orange reads as it is, on the lightest tile.
        let orange = try signed((245, 152, 54), isLetter)
        #expect(orange.pixels == nil)
        #expect(abs(LogoColor(try #require(orange.color)).lightness - 0.37) < 0.005)
        #expect(abs(LogoColor(try #require(orange.guideTint(dark: true, aired: true))).lightness - 0.36) < 0.005)
    }

    @Test func aDarkYellowIsGoldAndNotOlive() throws {
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            return x > 34 ? (255, 240, 0, 255) : (255, 255, 255, 255)
        })
        let ground = LogoColor(try #require(tile.color)), guide = LogoColor(try #require(tile.guideTint(dark: true)))
        #expect(LogoColor.turn(ground.hue, 88) < 3 && LogoColor.turn(guide.hue, 88) < 3)
        // a dusty color stays dusty.
        let dusty = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            return x > 34 ? (170, 120, 90, 255) : (255, 255, 255, 255)
        })
        #expect(LogoColor(try #require(dusty.color)).chroma < 0.07)
    }

    @Test func darkLetteringBesideAColoredSignTurnsWhite() throws {
        // a red sign with a green spot, and a black letter on its right.
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            if x > 40 { return (0, 0, 0, 255) }
            return x > 34 ? (0, 0, 0, 0) : x < 16 ? (0, 170, 60, 255) : (230, 20, 20, 255)
        })
        #expect(tile.route == .plain)
        #expect(pixel(tile, 45, 15) == [255, 255, 255, 255])
        // clear stays clear beside it: white with no alpha would add light.
        #expect(pixel(tile, 40, 15) == [0, 0, 0, 0])
        #expect(pixel(tile, 25, 15) == [230, 20, 20, 255])
        // a page without the tile still needs the file's black.
        #expect(tile.isLostOnDark)
    }

    @Test func aLogoOnAWhiteSheetLosesTheSheet() throws {
        let tile = try #require(logo { x, y in inside(x, y, 10) ? (0, 60, 170, 255) : (255, 255, 255, 255) })
        #expect(tile.route == .redrawn)
        #expect(tile.color == .init(0, 60, 170))
        #expect(pixel(tile, 2, 2) == [0, 0, 0, 0])
        #expect(pixel(tile, 30, 15) == [255, 255, 255, 255])
        #expect(abs(tile.ink.left - 10.0 / 60) < 0.001)
    }

    @Test func aWhiteSheetWithNothingOnItIsNoLogo() {
        #expect(logo { _, _ in (255, 255, 255, 255) } == nil)
        #expect(logo { _, _ in (0, 0, 0, 0) } == nil)
    }

    @Test func aFinishedPictureCoversTheTile() throws {
        // blue above and orange below: no single color can go on around it.
        let tile = try #require(logo { x, y in inside(x, y, 11) ? (255, 255, 255, 255) : y < 15 ? (20, 60, 200, 255) : (240, 120, 0, 255) })
        #expect(tile.route == .picture)
        #expect(abs(tile.aspect - 1.5) < 0.05)
        let place = tile.placement(width: 72, height: 44)
        #expect(place.x <= -14 && place.y <= -11 && place.x + place.width >= 86 && place.y + place.height >= 55)
        #expect(pixel(tile, tile.width / 2, 0) == [20, 60, 200, 255])
        #expect(pixel(tile, tile.width / 2, tile.height - 1) == [240, 120, 0, 255])
    }

    @Test func aPictureKeepsItsGuideHueWithoutItsPixels() throws {
        var tile = try #require(logo { x, y in
            inside(x, y, 11) ? (255, 255, 255, 255) : y < 12 ? (20, 60, 200, 255) : (240, 120, 0, 255)
        })
        #expect(tile.route == .picture && tile.color == nil)
        tile.pixels = nil
        let saved = try PropertyListDecoder().decode(LogoTile.self, from: PropertyListEncoder().encode(tile))
        let tint = try #require(saved.guideTint(dark: true))
        #expect(LogoColor.turn(LogoColor(tint).hue, LogoColor(.init(240, 120, 0)).hue) < 3)
    }

    @Test func aTwoColorCrestTakesTheColorThatCoversTheMost() throws {
        // navy beside red, as on a league's shield: no hue has half of it by its vivid red.
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            return x < 34 ? (0, 50, 130, 255) : (200, 20, 40, 255)
        })
        let tint = try #require(tile.guideTint(dark: true))
        #expect(LogoColor.turn(LogoColor(tint).hue, LogoColor(.init(0, 50, 130)).hue) < 5)
    }

    @Test func aRainbowLeavesTheGuideUnchanged() throws {
        let rainbow: [(UInt8, UInt8, UInt8)] = [(230, 30, 40), (250, 180, 0), (60, 180, 60), (0, 170, 180), (30, 80, 220), (150, 50, 180)]
        // half of a peacock is warm, and it is not an orange logo.
        let peacock: [(UInt8, UInt8, UInt8)] = [(252, 204, 18), (243, 112, 33), (238, 28, 79), (100, 96, 170), (0, 137, 208), (13, 177, 75)]
        for feathers in [rainbow, peacock] {
            let tile = try #require(logo { x, y in
                guard inside(x, y, 6) else { return (0, 0, 0, 0) }
                let color = feathers[(x - 6) / 8]
                return (color.0, color.1, color.2, 255)
            })
            #expect(tile.color == nil && tile.guideTint(dark: true) == nil)
        }
    }

    @Test func twoOppositeColorsAreNotARainbow() throws {
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (0, 0, 0, 0) }
            return x < 32 ? (30, 80, 220, 255) : (245, 150, 20, 255)
        })
        #expect(tile.guideTint(dark: true) != nil)
    }

    @Test func aWhiteTileGivesTheGuideTheLogosColor() throws {
        // purple with a black name on a white sheet.
        let tile = try #require(logo { x, y in
            guard inside(x, y, 6) else { return (255, 255, 255, 255) }
            return y < 15 ? (90, 45, 130, 255) : x % 6 < 3 ? (0, 0, 0, 255) : (200, 160, 0, 255)
        })
        #expect(tile.color == LogoTile.paper)
        let tint = try #require(tile.guideTint(dark: false))
        #expect(LogoColor.turn(LogoColor(tint).hue, LogoColor(.init(90, 45, 130)).hue) < 5)
    }

    @Test func aProgressBarHasTheLogosColorWhereItCanBeSeen() {
        func tile(_ route: LogoTile.Route, _ color: LogoTile.RGB?, accent: LogoTile.RGB?) -> LogoTile {
            var tile = LogoTile(route: route, color: color, pixels: nil, width: 40, height: 20, ink: .full)
            tile.accent = accent
            return tile
        }
        let red = LogoTile.RGB(204, 20, 23), lime = LogoTile.RGB(200, 224, 58), navy = LogoTile.RGB(10, 20, 60)
        let paper = tile(.paper, LogoTile.paper, accent: red)
        #expect(paper.barColor == red && paper.isLight)
        let neutral = tile(.plain, nil, accent: lime)
        #expect(neutral.barColor == lime && !neutral.isLight)
        // red on red, and navy on the dark tile, are lost.
        #expect(tile(.redrawn, red, accent: nil).barColor == nil)
        #expect(tile(.plain, nil, accent: navy).barColor == nil)
        // a picture can have any color under the bar.
        let picture = tile(.picture, nil, accent: lime)
        #expect(picture.isPicture && picture.barColor == nil)
    }

    @Test func neutralTilesLeaveTheGuideUnchanged() throws {
        let mark = try #require(logo { x, y in inside(x, y, 8) ? (0, 0, 0, 255) : (0, 0, 0, 0) })
        let picture = try #require(logo { x, _ in x < 30 ? (30, 30, 30, 255) : (140, 140, 140, 255) })
        #expect(picture.route == .picture)
        let gray = LogoTile(route: .border, color: .init(120, 119, 121), width: 60, height: 30, ink: .full)
        for tile in [mark, picture, gray] {
            #expect(tile.guideTint(dark: true) == nil && tile.guideTint(dark: false) == nil)
        }
    }

    @Test func guideTintsKeepTheHueAndTheContrastOfTheWords() throws {
        for (dark, lightness) in [(false, 0.6), (true, 0.6), (true, 0.28)] {
            let foreground = dark ? 250.0 : 10.0, page = dark ? 10.0 : 255.0
            let detail = dark ? 161.0 : 99.0
            for hue in 0..<360 {
                let brand = LogoColor(lightness: lightness, chroma: lightness == 0.6 ? 0.13 : 0.07, hue: Double(hue)).rgb
                let tile = LogoTile(route: .redrawn, color: brand, width: 60, height: 30, ink: .full)
                let tint = try #require(tile.guideTint(dark: dark))
                let shown = LogoColor(tint)
                // a pale or a dark yellow is olive, so it moves to gold.
                #expect(LogoColor.turn(shown.hue, (88..<118).contains(LogoColor(brand).hue) ? 88 : LogoColor(brand).hue) < 5)
                #expect(abs(shown.lightness - (lightness == 0.28 ? 0.2375 : dark ? 0.285 : 0.94)) < 0.005)
                #expect(shown.chroma > 0.02 && shown.chroma < (dark ? 0.058 : 0.048))
                func mix(_ color: LogoTile.RGB, _ over: Double, _ share: Double) -> LogoTile.RGB {
                    func one(_ value: UInt8) -> UInt8 { UInt8((Double(value) * (1 - share) + over * share).rounded()) }
                    return .init(one(color.red), one(color.green), one(color.blue))
                }
                func reads(_ text: LogoTile.RGB, on fill: LogoTile.RGB) -> Bool {
                    let ratio = LogoColor.whiteContrast(fill) / LogoColor.whiteContrast(text)
                    return max(ratio, 1 / ratio) >= 4.5
                }
                // what has aired is a clear step richer, in the same hue.
                let aired = try #require(tile.guideTint(dark: dark, aired: true)), richer = LogoColor(aired)
                #expect(LogoColor.turn(richer.hue, shown.hue) < 5 && richer.chroma > shown.chroma)
                #expect(abs(richer.lightness - shown.lightness) > 0.035)
                // what is on now: the channel's name is a little see-through.
                for fill in [tint, aired] { #expect(reads(mix(fill, foreground, 0.72), on: fill)) }
                // what comes later: about half of the tint, and quieter words.
                let gray = UInt8(detail)
                #expect(reads(.init(gray, gray, gray), on: mix(tint, page, 0.45)))
            }
        }
    }

    @Test func onlyAFinishedCardIsACard() throws {
        // stripes to the edge can not go on.
        let card = try #require(logo { x, _ in x % 6 < 3 ? (200, 0, 0, 255) : (0, 0, 120, 255) })
        #expect(card.route == .plain && card.isCard)
        let lettering = try #require(logo { x, y in inside(x, y, 8) ? (255, 255, 255, 255) : (0, 0, 0, 0) })
        #expect(!lettering.isCard)
    }

    @Test func aBlackBackgroundRisesToTheNeutralTile() throws {
        let tile = try #require(logo { x, y in inside(x, y, 10) ? (255, 255, 255, 255) : (0, 0, 0, 255) })
        #expect(tile.route == .border)
        #expect(tile.color == LogoTile.base)
        #expect(pixel(tile, 2, 2) == [0x26, 0x26, 0x26, 255])
        #expect(pixel(tile, 30, 15) == [255, 255, 255, 255])
    }

    @Test func aColoredBannerTintsItsBlackEdgeAndTileTogether() throws {
        let tile = try #require(logo { x, y in
            inside(x, y, 12) ? (255, 255, 255, 255) : inside(x, y, 6) ? (95, 30, 145, 255) : (0, 0, 0, 255)
        })
        let tint = try #require(tile.color)
        #expect(tile.route == .border && tile.accent == .init(95, 30, 145))
        #expect(LogoColor.turn(LogoColor(tint).hue, LogoColor(.init(95, 30, 145)).hue) < 3)
        #expect(pixel(tile, 2, 2) == [tint.red, tint.green, tint.blue, 255])
        #expect(pixel(tile, 30, 15) == [255, 255, 255, 255])
        #expect(LogoColor.whiteContrast(tint) >= 3)
    }

    @Test func aFinishedCardCanGiveItsColorWithoutLosingDetail() throws {
        let tile = try #require(logo { x, _ in x % 6 < 3 ? (95, 30, 145, 255) : (210, 210, 210, 255) })
        #expect(tile.isCard && tile.pixels == nil)
        #expect(tile.accent == .init(95, 30, 145))
        #expect(LogoColor.whiteContrast(try #require(tile.color)) > 7)
    }

    @Test func aSoftShadowIsNotPartOfTheLogo() throws {
        // a red box, and below it a shadow that fades.
        let tile = try #require(logo { x, y in
            guard x >= 10, x < 50, y >= 6 else { return (0, 0, 0, 0) }
            return y < 18 ? (220, 0, 0, 255) : (0, 0, 0, UInt8(max(0, 200 - (y - 18) * 18)))
        })
        #expect(tile.route == .redrawn)
        #expect(tile.ink.top + tile.ink.height < 0.7)
        #expect(pixel(tile, 30, 24)?.last == 0)
    }

    @Test func aBlurredLogoKeepsItsColors() throws {
        // a blue light that fades from its middle, with a white sign on it.
        func light(_ alpha: @escaping (Int) -> Int) -> LogoTile? {
            logo { x, y in
                if (28..<32).contains(x), (11..<19).contains(y) { return (255, 255, 255, 255) }
                let far = (x - 30) * (x - 30) + (y - 15) * (y - 15)
                return far < 196 ? (0, 90, 220, UInt8(alpha(far))) : (0, 0, 0, 0)
            }
        }
        let blur = try #require(light { 240 - $0 })
        #expect(blur.route == .plain)
        #expect(blur.pixels == nil)
        // glass is as clear everywhere, and has an outline to redraw.
        #expect(light { _ in 200 }?.route == .redrawn)
    }

    @Test func letteringThatWouldMeltKeepsTheColors() throws {
        // white letters that stick out of a red box: in white, their upper half is lost in it.
        let tile = try #require(logo { x, y in
            let isLetter = x >= 12 && x < 48 && x % 8 < 4 && y >= 4 && y < 20
            if isLetter { return (255, 255, 255, 255) }
            return x >= 6 && x < 54 && y >= 10 && y < 26 ? (220, 0, 0, 255) : (0, 0, 0, 0)
        })
        #expect(tile.route == .plain)
        #expect(tile.pixels == nil)
    }

    @Test func aLongNameMayBeWider() {
        func width(_ height: Double) -> Double {
            LogoTile(route: .plain, width: 60, height: 60, ink: .init(left: 0, top: 0, width: 1, height: height)).placement(width: 72, height: 44).width
        }
        #expect(abs(width(0.1) - 79.2) < 0.001)
        var card = LogoTile(route: .plain, width: 360, height: 60, ink: .full)
        card.isCard = true
        #expect(abs(card.placement(width: 72, height: 44).width - 86.4) < 0.001)
        #expect(abs(width(0.7) - 44 / 0.7) < 0.001)
    }
}

struct LogoColorTests {
    private func color(_ hex: Int) -> LogoTile.RGB { .init(UInt8(hex >> 16), UInt8(hex >> 8 & 0xFF), UInt8(hex & 0xFF)) }

    @Test(arguments: [
        (0xFF0000, 0.6280, 0.2577, 29.2), (0xFFFF00, 0.9680, 0.2110, 109.8), (0x00FF00, 0.8664, 0.2948, 142.5),
        (0x0000FF, 0.4520, 0.3132, 264.1), (0xFF7900, 0.7216, 0.1904, 50.2),
    ])
    func readsLightnessChromaAndHue(hex: Int, lightness: Double, chroma: Double, hue: Double) {
        let read = LogoColor(color(hex))
        #expect(abs(read.lightness - lightness) < 0.0001 && abs(read.chroma - chroma) < 0.0001 && abs(read.hue - hue) < 0.1)
    }

    @Test func aColorOfTheScreenComesBackTheSame() {
        for hex in stride(from: 0, through: 0xFFFFFF, by: 4_099) { #expect(LogoColor(color(hex)).rgb == color(hex)) }
    }

    @Test(arguments: [(0.65, 0.3, 142.0, 0x13AD00), (0.45, 0.3, 200.0, 0x006266), (0.8, 0.25, 350.0, 0xFF98CA), (0.27, 0.2, 100.0, 0x2D2700)])
    func aColorTheScreenDoesNotHaveLosesOnlyChroma(lightness: Double, chroma: Double, hue: Double, hex: Int) {
        let wanted = LogoColor(lightness: lightness, chroma: chroma, hue: hue)
        #expect(wanted.rgb == color(hex))
        let shown = LogoColor(wanted.rgb)
        #expect(shown.chroma < chroma && abs(shown.lightness - lightness) < 0.006 && LogoColor.turn(shown.hue, hue) < 2)
    }

    // the brand color, and the lightest form of it that white reads on.
    @Test(arguments: [
        (0xFF7900, 0xEF7000), (0x40C4FF, 0x009FD7), (0x8DC63F, 0x6EA408), (0x25BAC0, 0x00A5AB), (0xFF8FB0, 0xFF5593), (0xB0A0FF, 0x9C81FF),
    ])
    func aDarkerBrandColorKeepsItsHue(brand: Int, tile: Int) {
        let moved = LogoColor(color(brand)).moved(toWhiteContrast: 3).rgb
        #expect(moved == color(tile))
        #expect(LogoColor.whiteContrast(moved) >= 3 && LogoColor.whiteContrast(moved) < 3.1)
        #expect(LogoColor.turn(LogoColor(moved).hue, LogoColor(color(brand)).hue) < 2)
    }

    @Test func twoShadesOfOneColorDoNotDiffer() {
        #expect(!LogoColor.differs(color(0x0A3A8C), color(0x5B9BF0)))
        #expect(LogoColor.differs(color(0x004800), color(0xD8F070)))
        #expect(LogoColor.differs(color(0xFFD300), color(0x111111)))
        // red lies on both sides of zero.
        #expect(LogoColor.turn(355, 5) == 10)
    }
}

struct ChannelLogoCatalogTests {
    private func path(_ name: String, region: String? = "US") -> String? { logo(of: name, region: region)?.url.lastPathComponent }

    @Test(arguments: [
        ("CNN", "cnn-us.png"), ("CNN (FHD)", "cnn-us.png"), ("HBO HD (WEST)", "hbo-us.png"), ("US | A&E HD (West)", "a-and-e-us.png"),
        ("UK | SyFy [FHD]", "syfy-uk.png"), ("PT | SPORT TV 2 FHD", "sport-tv-2-pt.png"), ("FR | CANAL+ FOOT HD", "canal-plus-foot-fr.png"),
        ("NBA: ESPN (MATCH FEED)", "espn-us.png"), ("NAT GEO", "national-geographic-us.png"),
    ])
    func findsAChannelBehindItsProviderTags(name: String, file: String) {
        #expect(path(name) == file)
    }

    @Test func aLocalStationUsesItsOwnLogoOrItsNetworks() {
        #expect(path("ABC (KABC) Los Angeles CA HD") == "abc-7-kabc-us.png")
        // CA is California here.
        #expect(path("CA | HARBOR CITY | FOX - KSWB") == "fox-5-kswb-us.png")
        #expect(path("TX | HARBOR CITY | NBC - KQZM") == "nbc-us.png")
    }

    @Test func theCountryDecidesBetweenChannelsWithOneName() {
        #expect(path("AU: ABC", region: "US") == "abc-au.png")
        #expect(path("ABC", region: "AU") == "abc-au.png")
    }

    @Test func theNewZealandTagSelectsTheRightSkySportFeed() {
        for number in 1...9 {
            #expect(path("SKY SPORT \(number) (NZ)", region: "DE") == "sky-sport-\(number)-nz.png")
        }
        #expect(path("SKY SPORT SELECT HD (NZ)") == "sky-sport-select-nz.png")
        #expect(path("Sky Sport 1 [nz] HD") == "sky-sport-1-nz.png")
        #expect(path("DE | Sky Sport 1 (NZ)") == "sky-sport-1-de.png")
        #expect(path("Sky Sport 1") == nil)
        #expect(ChannelName("Sky Sport 1 (SD)").country == nil)
        let select = ChannelName("SKY SPORT SELECT HD (NZ)")
        #expect(select.country == "nz" && !select.isCountryGuessed)
    }

    @Test func numberedBeinAliasesKeepTheFeedNumber() throws {
        for number in 1...9 {
            let expected = try #require(path("beIN SPORTS \(number)"))
            #expect(path("Bee n Sport \(number)") == expected)
            #expect(path("Bee N Sport \(number) HD") == expected)
        }
        #expect(path("Bee N Sports 10") == path("beIN SPORTS 10"))
        #expect(path("beIN Sport 1") == path("beIN SPORTS 1 HD"))
        #expect(path("Bee n Sport 1 Extra") == nil)
        #expect(path("Bee n Sport 99") == nil)
    }

    @Test func aNetworkWithAnOrdinaryWordForANameNeedsItsCountry() {
        #expect(path("CA | City TV Maple Bay") == "city-tv-ca.png")
        #expect(path("CA | Global News Maple Bay") == "global-news-ca.png")
        #expect(path("US: City Life") == nil)
        #expect(path("US: Global Music") == nil)
    }

    @Test func aNumberedFeedIsOnlyAMatchForItsSeries() throws {
        let match = try #require(logo(of: "ESPN+ 12: Kings at Jazz Jan 9 9:00PM ET"))
        #expect(match.isSeries)
        #expect(match.url.lastPathComponent == "espn-plus-us.png")
    }

    @Test func aNameOfOneFarCountryMustBeRare() {
        #expect(path("TSN 1 HD") == "tsn-1-ca.png")
        #expect(path("Sportsnet (East)") == "sportsnet-east-ca.png")
        // a series, a number and a short name. each is a channel in one other country.
        #expect(path("Alice") == nil)
        #expect(path("Quiver TV | 24/7") == nil)
        #expect(path("MX | Fe") == nil)
        #expect(path("IT | Eurosport 1") == "eurosport-1-uk.png")
    }

    @Test(arguments: [
        ("4K: Sky Sports 1 UHD", "sky-sports-hz-uk.png"), ("4K: Now HK Sports UHD", "now-sports-4k-hk.png"),
        ("4K: Inultra UHD", "inultra-cz.png"), ("4K: Stingray Now UHD", "stingray-now-4k-ca.png"),
        // its own name still comes first.
        ("4K: ESPN2 UHD", "espn-2-us.png"), ("4K: Sky Sports F1 UHD", "sky-sports-f1-uk.png"),
    ])
    func aFourKFeedMayUseALooserName(name: String, file: String) {
        #expect(path(name) == file)
    }

    // each of these had another channel's logo, or none.
    @Test(arguments: [
        ("CA: CP 24 FHD", "cp24-ca.png"), ("US | FS1", "fox-sports-1-us.png"), ("DE | RTL II", "rtl-zwei-de.png"),
        ("US | Disney (WEST)", "disney-channel-us.png"), ("UK| ITV 2 +1", "itv-2-uk.png"), ("US | The Weather Channel HD", "weather-channel-us.png"),
        ("CA: NBA TV CANADA", "nba-tv-ca.png"), ("AT | Sky Cinema Family", "sky-cinema-family-de.png"),
    ])
    func findsAChannelByEveryNameItHas(name: String, file: String) {
        #expect(path(name) == file)
    }

    @Test func aRegionalFeedTakesTheLogoOfItsChannel() throws {
        let match = try #require(logo(of: "UK | BBC One Harbourside"))
        #expect(match.isSeries && match.url.lastPathComponent == "bbc-one-uk.png")
        // the game is not from the channel of its first team.
        #expect(logo(of: "US | Fox vs. Hound") == nil)
    }

    @Test(arguments: ["US: SEN TV", "RO | RTL II", "PRIME| THE BRIDGE", "UK | Sky Drama"])
    func aNameThatOnlyLooksLikeAnotherFindsNothing(name: String) {
        #expect(path(name) == nil)
    }

    @Test func onlyAFourKFeedUsesALooserName() {
        #expect(path("Sky Sports 1 HD") == nil)
        #expect(path("Inultra") == nil)
        #expect(path("Now HK Sports") == nil)
        #expect(path("4K: 4K Live UHD") == nil)
        #expect(path("4K: 4K Live 2 UHD") == nil)
        #expect(path("SG | Live 2") == "live-2-sg.png")
        // a known country is never swapped for another.
        #expect(ChannelName("ES | Canal 5 UHD").fallbacks.isEmpty)
    }

    @Test func aLongerTagHasItsCountryInside() {
        #expect(path("MX-QIX | Canal 5") == "canal-5-mx.png")
        #expect(path("SP-PT | Eleven Sports 2 HD") == "eleven-sports-2-pt.png")
        #expect(path("LAT | Las Estrellas HD") == "las-estrellas-mx.png")
        #expect(ChannelName("OVAL CA | Event 1").country == "ca")
        // small letters are a word.
        #expect(ChannelName("Live in HD | DNW").country == nil)
        #expect(ChannelName("TN-VA | TRI-HARBORS | CBS - WQZL").country == "us")
    }

    @Test func aFeedNumberInTheTagNamesItsService() throws {
        let match = try #require(logo(of: "US (ESPN+ 012) | Temple vs. Drake"))
        #expect(match.isSeries)
        #expect(match.url.lastPathComponent == "espn-plus-us.png")
    }

    @Test(arguments: ["", "|", "MX | Canal 5000", "24/7 LANTERNS", "Tennis 08: NO EVENT", "العربية"])
    func anUnknownNameFindsNothing(name: String) {
        #expect(logo(of: name).map { !$0.isSeries } != true)
    }

    @Test func searchesPastBothEndsOfTheIndex() {
        #expect(ChannelLogoCatalog.shared.lookup("0").isEmpty)
        #expect(ChannelLogoCatalog.shared.lookup("zzzzzz").isEmpty)
        #expect(ChannelLogoCatalog.url("t:united-states/cnn-us")?.scheme == "https")
    }
}

struct EPGDirectoryTests {
    /// A guide file cut off inside its first program, gzipped with its file name in the header.
    private static let guide = "H4sICPmtKWsAA2d1aWRlLnhtbACN0T0LwjAQgOG/cmRwa6PQSdOI1uogdBFxjmlog/koSWj13ytYkEoL3Y47eJ/hyPapFbTCeWlNilbxEm0pCS0lvGbGCAWyTFGGKCmlbxR7RYZpQa8XiCArCkjOBA8uRHJrwDueojqExq8xFrF1FU4eCFOC++ywf5jqz41zY6br+Wh9t2C62eRzBSamgeM4sM8gZz7A7TPNZTp259PQaRQqrLKV/Rd+hcbZyjGtBfSr70ODDErQQnT+DXSorFgFAgAA"

    @Test(arguments: [40, 100_000])
    func readsTheChannelListFromTheStartOfAGuide(pieceSize: Int) throws {
        let file = try #require(Data(base64Encoded: Self.guide))
        var head = GuideHead()
        for start in stride(from: 0, to: file.count, by: pieceSize) { try head.add(file[start..<min(file.count, start + pieceSize)]) }
        #expect(head.isComplete)

        let guide = EPGDirectory.guide(in: head.xml, country: "us")
        // not the one with "4K" drawn on.
        #expect(guide["us/cnn"]?.logo?.absoluteString == "https://e.org/cnn")
        #expect(guide["us/aande"]?.logo?.absoluteString == "https://e.org/ae")
        #expect(guide["us/=wabc-abc"]?.logo?.absoluteString == "https://e.org/wabc")
        #expect(guide["us/nologo"]?.logo == nil)
    }

    @Test func aPlainNameWinsRegardlessOfGuideOrder() {
        let names = ["US - One HD", "US - One", "US - Two", "US - Two (West)", "US - Solo HD", "US - Solo SD",
                     "US - TV UHD", "US - 4Kids", "US - New East", "US - ABC WABC"]
        let xml = names.enumerated().map { index, name in
            #"<channel id="C\#(index).us"><display-name>\#(name)</display-name><icon src="https://e.org/\#(index)"/></channel>"#
        }.joined()
        let guide = EPGDirectory.guide(in: Data(("<tv>" + xml).utf8), country: "us")
        #expect(guide.compactMapValues { $0.logo?.lastPathComponent } == [
            "us/one": "1", "us/two": "2", "us/two-west": "3", "us/solo": "4", "us/tv": "6", "us/4kids": "7", "us/new": "8", "us/=wabc-abc": "9",
        ])
    }

    @Test func whatPeopleMadeWinsOverAMachinesEntry() {
        let pulse = URL(string: "https://e.org/pulse"), mp31 = URL(string: "https://e.org/mp31")
        let found = EPGDirectory.listings([
            ("maplepulse31(mp31).ca", "CA - Maple Pulse 31 (MP31)", pulse), ("MP31.ca", "CA - MP 31 HD", mp31), ("lonely.ca", "CA - Lonely", nil),
        ], country: "ca")
        #expect(found["ca/mp31"]?.logo == mp31 && found["ca/mp31"]?.isCurated == true)
        #expect(found["ca/lonely"]?.isCurated == false)
    }

    @Test func theLogoOfTheChannelItselfComesFirst() {
        func url(_ name: String) -> URL { URL(string: "https://e.org/\(name)")! }
        func listing(_ id: String) -> EPGListing { EPGListing(country: "ca", id: id, name: "MP31", logo: url("guide")) }
        func order(_ source: ChannelLogoSource, isSeries: Bool = false, _ listing: EPGListing? = nil) -> [String] {
            source.logos(server: [url("one"), url("two")], match: .init(url: url("public"), isSeries: isSeries), listing: listing, identity: "ca/mp31").map(\.lastPathComponent)
        }
        #expect(order(.automatic) == ["public", "one", "two"])
        #expect(order(.automatic, isSeries: true) == ["one", "two", "public"])
        #expect(order(.server, listing("MP31.ca")) == ["one", "two"])
        #expect(order(.automatic, listing("MP31.ca")) == ["guide", "public", "one", "two"])
        // a machine gave this one the logo of a channel called pulse.
        #expect(order(.automatic, listing("maplepulse31(mp31).ca")) == ["public", "one", "two", "guide"])
        #expect(ChannelLogoSource.automatic.logos(server: [], match: nil, listing: nil, identity: "ca/mp31").isEmpty)
    }

    @Test func aNetworkKeepsTheStationsScheduleWithoutItsLogo() throws {
        let station = URL(string: "https://e.org/station")!, server = URL(string: "https://e.org/server")!
        for (network, east, west) in [("ABC", "WABC", "KABC"), ("CBS", "WCBS", "KCBS"), ("Fox", "WNYW", "KTTV"), ("NBC", "WNBC", "KNBC")] {
            for (coast, sign) in [("East", east), ("West", west)] {
                let id = "\(network)\(coast)_\(sign).us"
                let guide = EPGDirectory.listings([(id, "US - \(network) \(coast) \(sign)", station)], country: "us")
                let channel = LiveChannel(id: "1", name: "US: \(network) (\(coast))")
                let listing = try #require(guide[channel.identity])
                #expect(listing.id == id)
                let match = try #require(ChannelLogoCatalog.shared.match(channel))
                let source = ChannelLogoSource.automatic
                #expect(source.logos(server: [server], match: match, listing: listing, identity: channel.identity) == [match.url, server])
                #expect(source.logos(server: [server], match: nil, listing: listing, identity: channel.identity) == [server])
                let local = ChannelIdentity.stationKey(sign, network: network)
                #expect(source.logos(server: [server], match: nil, listing: guide[local], identity: local) == [station, server])
                #expect(source.tileKey(channel) != "iptv-epg 1 ")
                #expect(ChannelLogoSource.server.tileKey(channel) == "server 1 ")
            }
        }
        let network = EPGListing(country: "us", id: "ABCEast.us", name: "ABC East", logo: station)
        #expect(ChannelLogoSource.automatic.logos(server: [], match: nil, listing: network, identity: "us/abc") == [station])
    }

    @Test func aCopyCanHaveTheLogo() {
        func channel(_ id: String, _ tag: String?) -> LiveChannel {
            LiveChannel(id: id, name: "CA: MP31", logo: tag.map { ImageRef(itemID: id, kind: .primary, tag: $0) })
        }
        var merger = LiveChannelMerger()
        var keys: [String] = []
        for (id, tag) in [("1", nil), ("2", "a"), ("3", "a"), ("4", "b"), ("5", "c"), ("6", "d")] {
            merger.add(channel(id, tag))
            keys.append(ChannelLogoSource.automatic.tileKey(merger.rows[0]))
        }
        #expect(keys[1] == "iptv-epg 1 a")
        #expect(keys[1] == keys[2])
        #expect(keys[2] != keys[3])
        #expect(keys[3] != keys[4])
        #expect(keys[4] == keys[5])
        // the first row took the picture of the second.
        #expect(merger.rows.map { $0.logos.map(\.itemID) } == [["2", "4", "5"]])
    }

    @Test func refusesAFileThatIsNotGzip() {
        var head = GuideHead()
        #expect(throws: (any Error).self) { try head.add(Data("<!DOCTYPE html><html></html>".utf8)) }
    }
}

struct LiveChannelInSearchTests {
    @Test func aChannelListedAsAMovieIsNotATitle() {
        // aiostreams answers a movie search with live channels too.
        let channel = BaseItemDto(genres: ["SPORTS NETWORKS"], id: "1", name: "SPARKSNET", primaryImageAspectRatio: 1, type: .movie)
        let movie = BaseItemDto(id: "2", name: "Dune", primaryImageAspectRatio: 0.67, productionYear: 2021, type: .movie)
        // a home video has a wide picture, but also a length.
        let video = BaseItemDto(id: "3", name: "Beach", primaryImageAspectRatio: 1.78, runTimeTicks: 600_000_000, type: .movie)
        #expect(JellyfinService.searchEntries([channel, movie, video]).map(\.title.name) == ["Dune", "Beach"])
    }
}
