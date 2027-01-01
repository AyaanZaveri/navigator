import Foundation
import Testing
@testable import NavigatorKit

/// The pictures saved with a download, from servers that send them and from
/// servers that only say where they are.
@Suite(.serialized)
@MainActor
struct DownloadArtworkTests {
    private static let account = DownloadAccount(server: URL(string: "https://library.example.test/jellyfin")!, userID: "A")
    private static let source = "22222222222222222222222222222222"

    private let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)

    private func manager() -> DownloadManager {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [PictureServer.self]
        let manager = DownloadManager(directory: directory, configuration: config)
        manager.activate(account: Self.account)
        return manager
    }

    private static func server(_ path: String) -> URLRequest {
        var request = URLRequest(url: account.server.appending(path: path))
        request.setValue("Token test-credential", forHTTPHeaderField: "Authorization")
        return request
    }

    private static func plan(_ artwork: [DownloadArtwork: URLRequest], subtitles: [DownloadSubtitlePlan] = [],
                             revision: Int? = 3) -> JellyfinDownloadPlan {
        JellyfinDownloadPlan(
            account: account, item: MediaItem(id: "item", kind: .movie, name: "Pictures"), mediaSourceID: source,
            container: "mkv", technicalLine: nil, expectedBytes: 64, durationSeconds: 600, streams: [], chapters: [],
            request: server("Items/\(source)/Download"), artworkRequests: artwork, subtitleRequests: subtitles,
            artworkRevision: revision
        )
    }

    private func wait(_ condition: () -> Bool) async throws {
        let deadline = ContinuousClock.now + .seconds(5)
        while !condition(), ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(20)) }
    }

    /// AIOStreams keeps no images. Every request for one gets a redirect to
    /// its public address.
    @Test func picturesBehindARedirectAreSavedWithoutTheAccountsToken() async throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let subtitle = DownloadSubtitlePlan(streamIndex: 2, language: nil, title: nil, codec: "webvtt", isForced: false,
                                            isDefault: false, request: Self.server("Videos/item/Stream.vtt"))
        PictureServer.reset([
            "/jellyfin/poster": .redirect("https://image.tmdb.org/t/p/original/poster.jpg"),
            "/jellyfin/backdrop": .redirect("https://images.metahub.space/background/medium/tt1/img"),
            "/jellyfin/logo": .redirect("http://insecure.example.test/logo.png"),
            "/jellyfin/Videos/item/Stream.vtt": .redirect("https://elsewhere.example.test/Stream.vtt"),
        ])
        let manager = manager()
        try manager.enqueue(Self.plan([.poster: Self.server("poster"), .backdrop: Self.server("backdrop"), .logo: Self.server("logo")],
                                      subtitles: [subtitle]))
        let id = try #require(manager.records.first?.id)
        try await wait { manager.records.first?.artworkRevision != nil && manager.records.first?.state == .ready }

        #expect(manager.artworkURL(for: id, kind: .poster) != nil)
        #expect(manager.artworkURL(for: id, kind: .backdrop) != nil)
        #expect(manager.artworkURL(for: id, kind: .logo) == nil)
        #expect(manager.localPlaybackSession(for: id)?.externalSubtitles.isEmpty == true)
        // the original is megabytes, and the server cannot pass our width on
        let publicRequests = PictureServer.requests().filter { $0.url?.host() != Self.account.server.host() }
        #expect(Set(publicRequests.compactMap(\.url?.absoluteString)) == [
            "https://image.tmdb.org/t/p/w500/poster.jpg", "https://images.metahub.space/background/medium/tt1/img",
        ])
        #expect(publicRequests.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })
        // no picture is needed while the first ones load, and the subtitle comes after them in the same task
        try await wait { manager.needsArtwork(id, revision: 4) }
        #expect(!manager.needsArtwork(id, revision: 3))
        #expect(manager.needsArtwork(id, revision: 4))
    }

    @Test func aPictureThatDidNotArriveIsAskedForAgain() async throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        PictureServer.reset(["/jellyfin/poster": .status(503), "/jellyfin/logo": .status(404)])
        let manager = manager()
        let requests: [DownloadArtwork: URLRequest] = [.poster: Self.server("poster"), .backdrop: Self.server("backdrop"),
                                                       .logo: Self.server("logo")]
        try manager.enqueue(Self.plan(requests))
        let id = try #require(manager.records.first?.id)
        try await wait { manager.artworkURL(for: id, kind: .backdrop) != nil && manager.needsArtwork(id, revision: 3) }
        #expect(manager.artworkURL(for: id) == nil)
        let first = try #require(manager.artworkURL(for: id, kind: .backdrop))

        PictureServer.reset(["/jellyfin/logo": .status(404)])
        let plan = DownloadArtworkPlan(account: Self.account, requests: requests, title: nil, revision: 3)
        await manager.replaceArtwork(of: id, with: plan)
        #expect(manager.artworkURL(for: id) != nil)
        // a logo that does not exist is not worth another try
        #expect(!manager.needsArtwork(id, revision: 3))
        // a new address, so no cache draws the old picture
        #expect(manager.artworkURL(for: id, kind: .backdrop) != first)
        #expect(!FileManager.default.fileExists(atPath: first.path))

        let reopened = self.manager()
        #expect(reopened.artworkURL(for: id) == manager.artworkURL(for: id))
        #expect(!reopened.needsArtwork(id, revision: 3))
    }

    @Test func anotherSourceReplacesAllPicturesOrNone() async throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        PictureServer.reset([:])
        let manager = manager()
        try manager.enqueue(Self.plan([.poster: Self.server("poster"), .logo: Self.server("logo")]))
        let id = try #require(manager.records.first?.id)
        try await wait { !manager.needsArtwork(id, revision: 3) && manager.records.first?.artworkRevision == 3 }
        let poster = try #require(manager.artworkURL(for: id))

        var title = CatalogTitle(id: "tt1", kind: .movie, name: "Pictures")
        title.poster = URL(string: "https://image.tmdb.org/t/p/w500/new.jpg")
        let requests: [DownloadArtwork: URLRequest] = [
            .poster: URLRequest(url: URL(string: "https://image.tmdb.org/t/p/w500/new.jpg")!),
            .backdrop: URLRequest(url: URL(string: "https://image.tmdb.org/t/p/w1280/new.jpg")!),
        ]
        PictureServer.reset(["/t/p/w1280/new.jpg": .status(500)])
        await manager.replaceArtwork(of: id, with: .init(account: Self.account, requests: requests, title: title, revision: 4))
        #expect(manager.artworkURL(for: id) == poster)
        #expect(manager.records.first?.artworkTitle == nil)
        #expect(manager.needsArtwork(id, revision: 4))

        PictureServer.reset([:])
        await manager.replaceArtwork(of: id, with: .init(account: Self.account, requests: requests, title: title, revision: 4))
        #expect(manager.artworkURL(for: id) != poster)
        #expect(manager.artworkURL(for: id, kind: .backdrop) != nil)
        // the old source's logo does not stay under the new source's poster
        #expect(manager.artworkURL(for: id, kind: .logo) == nil)
        #expect(manager.records.first?.artworkTitle == title)
        #expect(!manager.needsArtwork(id, revision: 4))
    }

    @Test func aRedirectKeepsTheServersHeadersOnTheServerOnly() throws {
        let request = Self.server("poster")
        #expect(ArtworkRedirects.next(request, server: Self.account.server, width: 480) == request)

        var elsewhere = request
        elsewhere.url = URL(string: "https://image.tmdb.org/t/p/original/logo.svg")
        let clean = try #require(ArtworkRedirects.next(elsewhere, server: Self.account.server, width: 640))
        #expect(clean.url == elsewhere.url)
        #expect(clean.allHTTPHeaderFields?.isEmpty != false)

        for refused in ["http://image.tmdb.org/t/p/w500/poster.jpg", "https://user:pass@example.test/poster.jpg"] {
            elsewhere.url = URL(string: refused)
            #expect(ArtworkRedirects.next(elsewhere, server: Self.account.server, width: 480) == nil)
        }
    }
}

/// Answers every request with a small picture or a media file, except the
/// paths that have an answer of their own.
private final class PictureServer: URLProtocol, @unchecked Sendable {
    enum Answer { case redirect(String), status(Int) }

    private static let lock = NSLock()
    private nonisolated(unsafe) static var answers: [String: Answer] = [:]
    private nonisolated(unsafe) static var seen: [URLRequest] = []

    static func reset(_ next: [String: Answer]) {
        lock.withLock { (answers, seen) = (next, []) }
    }

    static func requests() -> [URLRequest] { lock.withLock { seen } }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url else { return }
        let answer = Self.lock.withLock {
            Self.seen.append(request)
            return Self.answers[url.path()]
        }
        switch answer {
        case .redirect(let address):
            let response = HTTPURLResponse(url: url, statusCode: 302, httpVersion: "HTTP/1.1", headerFields: ["Location": address])!
            // foundation carries the first request's headers over
            var next = request
            next.url = URL(string: address)
            client?.urlProtocol(self, wasRedirectedTo: next, redirectResponse: response)
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocolDidFinishLoading(self)
        case .status(let status): reply(Data("no".utf8), status: status, type: "text/plain", to: url)
        case nil where url.path().hasSuffix("/Download"): reply(Data(repeating: 0x42, count: 64), type: "video/x-matroska", to: url)
        case nil: reply(Data([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00]), type: "image/png", to: url)
        }
    }

    private func reply(_ body: Data, status: Int = 200, type: String, to url: URL) {
        let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1",
                                       headerFields: ["Content-Type": type, "Content-Length": "\(body.count)"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }
}
