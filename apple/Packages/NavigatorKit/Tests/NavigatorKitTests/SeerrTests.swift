import Foundation
@testable import NavigatorKit
import Testing

struct SeerrTests {
    private func request(_ id: Int, _ status: Int, is4K: Bool = false, seasons: [Int]? = nil) -> SeerrRequestInfo {
        SeerrRequestInfo(id: id, status: status, is4K: is4K, seasons: seasons)
    }

    @Test func availableMediaReadsAsAvailable() {
        #expect(seerrState(SeerrMediaStatus.available) == .available)
        // a finished request does not matter once the media is there
        #expect(seerrState(SeerrMediaStatus.available, requests: [request(1, SeerrRequestStatus.pending)]) == .available)
    }

    @Test func blocklistedMediaReadsAsBlocked() {
        #expect(seerrState(SeerrMediaStatus.blocklisted) == .blocked)
        // Overseerr's deleted code is not a block
        #expect(seerrState(SeerrMediaStatus.deleted) == .requestable)
    }

    @Test func aPendingRequestWinsOverAnOlderDeclinedOne() {
        let requests = [request(2, SeerrRequestStatus.pending), request(1, SeerrRequestStatus.declined)]
        #expect(seerrState(SeerrMediaStatus.unknown, requests: requests) == .pending)
        #expect(seerrState(SeerrMediaStatus.pending, requests: requests) == .pending)
        // processing media with a new pending request is waiting for approval again
        #expect(seerrState(SeerrMediaStatus.processing, requests: requests) == .pending)
    }

    @Test func anApprovedRequestReadsAsProcessing() {
        #expect(seerrState(SeerrMediaStatus.processing, requests: [request(1, SeerrRequestStatus.approved)]) == .processing)
        #expect(seerrState(SeerrMediaStatus.unknown, requests: [request(1, SeerrRequestStatus.approved)]) == .processing)
        #expect(seerrState(SeerrMediaStatus.pending) == .pending)
    }

    @Test func aDeclinedLastRequestReadsAsDeclined() {
        #expect(seerrState(SeerrMediaStatus.unknown, requests: [request(1, SeerrRequestStatus.declined)]) == .declined)
        #expect(seerrState(SeerrMediaStatus.unknown, requests: [request(1, SeerrRequestStatus.failed)]) == .failed)
        // only the newest request decides between declined and requestable
        #expect(seerrState(SeerrMediaStatus.unknown, requests: [request(2, SeerrRequestStatus.completed), request(1, SeerrRequestStatus.declined)]) == .requestable)
    }

    @Test func partialMediaReadsAsPartialForTheTitle() {
        #expect(seerrState(SeerrMediaStatus.partial) == .partial)
        #expect(seerrState(SeerrMediaStatus.partial, requests: [request(1, SeerrRequestStatus.pending, seasons: [3])]) == .partial)
    }

    @Test func aPartlyAvailableSeasonIsNotRequestable() {
        // seerr answers 202 and creates nothing for a season with some episodes on the server
        #expect(seerrState(SeerrMediaStatus.partial, season: 3) == .partial)
        #expect(!SeerrSeason(seasonNumber: 3, name: "Season 3", episodeCount: 6, state: .partial).isOpen)
        // a request for another season does not count
        let other = [request(1, SeerrRequestStatus.pending, seasons: [2])]
        #expect(seerrState(SeerrMediaStatus.partial, requests: other, season: 3) == .partial)
        #expect(seerrState(SeerrMediaStatus.partial, requests: other, season: 2) == .pending)
        // a request that lists no seasons covers all of them
        #expect(seerrState(SeerrMediaStatus.partial, requests: [request(1, SeerrRequestStatus.approved)], season: 3) == .processing)
    }

    @Test func onlyARunningDownloadReadsAsDownloading() {
        // these lists are what Seerr 3.5.2 sent
        #expect(seerrState(SeerrMediaStatus.processing, season: 3) == .processing)
        for status in ["downloading", "completed"] {
            #expect(seerrState(SeerrMediaStatus.processing, season: 3, downloads: [SeerrDownload(status: status, season: 3)]) == .downloading)
        }
        for status in ["paused", "queued", "warning", "failed", "delay"] {
            #expect(seerrState(SeerrMediaStatus.processing, season: 3, downloads: [SeerrDownload(status: status, season: 3)]) == .processing)
        }
        let third = [SeerrDownload(status: "downloading", season: 3)]
        #expect(seerrState(SeerrMediaStatus.processing, season: 2, downloads: third) == .processing)
        // the jellyfin scan resets a season to unknown while it downloads
        #expect(seerrState(SeerrMediaStatus.unknown, season: 3, downloads: third) == .downloading)
        #expect(seerrState(SeerrMediaStatus.available, downloads: third) == .available)
        // a movie has no episode
        #expect(seerrState(SeerrMediaStatus.processing, downloads: [SeerrDownload(status: "downloading")]) == .downloading)
    }

    /// The first case is what Seerr sent for one file at 40% with 12 minutes left.
    @Test func progressCoversEveryQueuedFile() {
        let gb = 1_073_741_824.0
        let now = Date(timeIntervalSince1970: 1_798_000_000)
        func file(_ status: String, _ size: Double, _ left: Double, season: Int = 1, minutes: Double? = nil) -> SeerrDownload {
            SeerrDownload(status: status, season: season, size: size, sizeLeft: left,
                          estimatedCompletion: minutes.map { now.addingTimeInterval($0 * 60) })
        }
        func progress(_ files: [SeerrDownload], season: Int? = nil) -> SeerrProgress? { seerrProgress(files, season: season, now: now) }
        #expect(progress([file("downloading", 2_516_582_400, 1_509_949_440, minutes: 12)]) == SeerrProgress(percent: 40, minutesLeft: 12))
        // never 100 before the import
        #expect(progress([file("downloading", gb, 0)]) == SeerrProgress(percent: 99))
        // files that wait count too
        #expect(progress([file("downloading", gb, gb / 2, minutes: 5), file("queued", gb, gb, minutes: 20)]) == SeerrProgress(percent: 25, minutesLeft: 20))
        #expect(progress([file("downloading", gb, gb / 2), file("downloading", gb, gb, season: 2)], season: 1) == SeerrProgress(percent: 50))
        // a past estimate and a failed file are left out
        #expect(progress([file("downloading", gb, gb / 2, minutes: -3), file("failed", gb, gb)]) == SeerrProgress(percent: 50))
        #expect(progress([file("queued", gb, gb)]) == nil)
        #expect(progress([SeerrDownload(status: "downloading")]) == nil)
    }

    @Test func thePillFollowsTheSeasons() {
        func display(_ state: SeerrState, _ seasons: SeerrState...) -> SeerrState {
            SeerrTitleStatus(state: state, canRequest: true, seasons: seasons.enumerated().map {
                SeerrSeason(seasonNumber: $0.offset + 1, name: "Season", episodeCount: 15, state: $0.element)
            }, url: "").displayState(for: .tv)
        }
        #expect(display(.partial, .available, .available, .processing) == .processing)
        #expect(display(.partial, .available, .available, .downloading) == .downloading)
        // season 2 can still be requested after season 1
        #expect(display(.processing, .processing, .requestable) == .partial)
        // nothing is left to request
        #expect(display(.partial, .available, .partial) == .available)
        #expect(display(.requestable, .requestable) == .requestable)
    }

    @Test func ultraHdRequestsAreIgnored() {
        let requests = [request(2, SeerrRequestStatus.pending, is4K: true), request(1, SeerrRequestStatus.approved, is4K: true)]
        #expect(seerrState(SeerrMediaStatus.unknown, requests: requests) == .requestable)
    }

    @Test func unknownMediaWithNoRequestsIsRequestable() {
        #expect(seerrState(nil) == .requestable)
        #expect(seerrState(SeerrMediaStatus.unknown) == .requestable)
        #expect(seerrStateRequestable(.requestable) && seerrStateRequestable(.partial))
        #expect(seerrStateRequestable(.declined) && seerrStateRequestable(.failed))
        #expect(!seerrStateRequestable(.pending) && !seerrStateRequestable(.processing))
        #expect(!seerrStateRequestable(.available) && !seerrStateRequestable(.blocked))
    }

    @Test func adminsAndRequestersCanRequest() {
        #expect(seerrCanRequest(permissions: SeerrPermission.admin, type: .tv))
        #expect(seerrCanRequest(permissions: SeerrPermission.request, type: .movie))
        #expect(seerrCanRequest(permissions: SeerrPermission.request, type: .tv))
        #expect(seerrCanRequest(permissions: SeerrPermission.requestMovie, type: .movie))
        #expect(!seerrCanRequest(permissions: 0, type: .movie))
    }

    @Test func movieOnlyRequestersCannotRequestShows() {
        #expect(!seerrCanRequest(permissions: SeerrPermission.requestMovie, type: .tv))
        #expect(seerrCanRequest(permissions: SeerrPermission.requestTV, type: .tv))
        #expect(!seerrCanRequest(permissions: SeerrPermission.requestTV, type: .movie))
    }

    @Test func normalizingDropsTheApiPathAndTrailingSlash() throws {
        #expect(try normalizeSeerrServer("https://requests.example.com/") == "https://requests.example.com")
        #expect(try normalizeSeerrServer("https://requests.example.com/api/v1") == "https://requests.example.com")
        #expect(try normalizeSeerrServer("  https://requests.example.com/api/v1/status?x=1#top ") == "https://requests.example.com")
        // a reverse proxy folder stays
        #expect(try normalizeSeerrServer("https://example.com/seerr/api/v1/") == "https://example.com/seerr")
        #expect(try normalizeSeerrServer("HTTPS://Example.com:8443/seerr/") == "https://Example.com:8443/seerr")
        #expect(throws: SeerrError.self) { try normalizeSeerrServer("   ") }
        #expect(throws: SeerrError.self) { try normalizeSeerrServer("ftp://example.com") }
    }

    @Test func aBareHostGetsHttp() throws {
        #expect(try normalizeSeerrServer("192.168.1.20:5055") == "http://192.168.1.20:5055")
        #expect(try normalizeSeerrServer("localhost:5055/") == "http://localhost:5055")
        #expect(try normalizeSeerrServer("requests.example.com") == "http://requests.example.com")
    }
}
