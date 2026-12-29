import Foundation
import JellyfinAPI
@testable import NavigatorKit
import Testing

struct WatchProgressTests {
    @Test func aStopInTheMiddleKeepsItsPosition() {
        #expect(WatchProgress.stopped(itemID: "movie", position: 3000, duration: 6000)
            == WatchProgress(itemID: "movie", positionSeconds: 3000, durationSeconds: 6000, played: false))
    }

    @Test func aStopNearTheEndAnEndedTitleAndAMarkedOneCountAsWatched() throws {
        #expect(WatchProgress.stopped(itemID: "movie", position: 5400, duration: 6000)?.played == true)
        #expect(WatchProgress.stopped(itemID: "movie", position: 10, duration: 6000, ended: true)?.played == true)
        let marked = try #require(WatchProgress.stopped(itemID: "movie", position: 5000, duration: 6000, markedPlayed: true))
        #expect(marked.played)
        #expect(marked.positionSeconds == 0)
    }

    // servers differ about the first minutes, so those wait for the server.
    @Test func theFirstMinutesWaitForTheServer() {
        #expect(WatchProgress.stopped(itemID: "movie", position: 200, duration: 6000) == nil)
        #expect(WatchProgress.stopped(itemID: "movie", position: 0, duration: 6000) == nil)
        #expect(WatchProgress.stopped(itemID: "movie", position: 100, duration: 0) == nil)
        #expect(WatchProgress.stopped(itemID: "movie", position: .nan, duration: 6000) == nil)
    }

    @Test func playStaysOnTheEpisodeThatStopped() throws {
        let change = try #require(try stop("e1-1", at: 1200).applied(to: episodes(), seasons: seasons))
        #expect(change.next?.id == "e1-1")
        #expect(change.next?.userData.positionSeconds == 1200)
        #expect(change.episodesBySeason[1]?.first?.userData.progress == 0.5)
        #expect(try stop("e3-1", at: 1200).applied(to: episodes(), seasons: seasons) == nil)
    }

    @Test func aFinishedEpisodeMovesPlayToTheNextOneAlsoIntoTheNextSeason() throws {
        let first = try #require(try stop("e1-1", at: 2390).applied(to: episodes(), seasons: seasons))
        #expect(first.next?.id == "e1-2")
        #expect(first.episodesBySeason[1]?.first?.userData.isPlayed == true)
        #expect(try stop("e1-2", at: 2390).applied(to: episodes(), seasons: seasons)?.next?.id == "e2-1")
        // the next episode is not out yet, so the server decides.
        let waiting = try [1: [episode(1, 1), episode(1, 2, released: .distantFuture)]]
        let change = try #require(try stop("e1-1", at: 2390).applied(to: waiting, seasons: seasons))
        #expect(change.next == nil)
    }

    @Test func theSavedPageFollowsTheStop() throws {
        let movie = TitleDetails(catalog: CatalogTitle(id: "tt1", kind: .movie, name: "Movie"), item: MediaItem(id: "movie", kind: .movie, name: "Movie"))
        let saved = LibraryTitleSnapshot(details: movie)
        #expect(try saved.applying(stop("movie", at: 1200))?.details.userData.positionSeconds == 1200)
        #expect(try saved.applying(stop("other", at: 1200)) == nil)
    }

    private let seasons = [SeriesSeason(id: "s1", number: 1, name: nil, episodeCount: 2), SeriesSeason(id: "s2", number: 2, name: nil, episodeCount: 1)]

    private func stop(_ id: String, at position: Double) throws -> WatchProgress {
        try #require(WatchProgress.stopped(itemID: id, position: position, duration: 2400))
    }

    private func episodes() throws -> [Int: [SeriesEpisode]] {
        try [1: [episode(1, 1), episode(1, 2)], 2: [episode(2, 1)]]
    }

    private func episode(_ season: Int, _ number: Int, released: Date = .distantPast) throws -> SeriesEpisode {
        try #require(SeriesEpisode(BaseItemDto(id: "e\(season)-\(number)", indexNumber: number, locationType: .fileSystem, name: "Episode",
                                               parentIndexNumber: season, premiereDate: released, runTimeTicks: 24_000_000_000, type: .episode)))
    }
}
