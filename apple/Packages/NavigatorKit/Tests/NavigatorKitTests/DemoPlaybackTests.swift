import Foundation
@testable import NavigatorKit
import Testing

/// Opens a playback session on Jellyfin's public demo server and reports a
/// short play. Opt in with `NAVIGATOR_LIVE_DEMO=1 swift test`. Reports write
/// to the shared demo account, which resets daily.
@Suite(.enabled(if: ProcessInfo.processInfo.environment["NAVIGATOR_LIVE_DEMO"] == "1"))
struct DemoPlaybackTests {
    let info = JellyfinService.ClientInfo(name: "Navigator", version: "0.1.0", deviceName: "swift test")

    @Test func aetherSessionDirectPlaysAndReports() async throws {
        let session = try await JellyfinService.signIn(address: "demo.jellyfin.org/stable", username: "demo", password: "", deviceID: "navigator-swift-test", clientInfo: info)
        let service = JellyfinService(session: session, clientInfo: info)
        let movie = try #require(try await service.loadHome().recentMovies.first)

        let playback = try await service.playbackSession(for: movie, client: .aether)
        #expect(playback.method == .directPlay)
        #expect(playback.url.path().hasSuffix("/Videos/\(movie.id)/stream"))
        #expect(playback.httpHeaders["Authorization"]?.contains("Token=") == true)
        #expect(playback.versions.count >= 1)
        print("aether:", playback.url.absoluteString, playback.technicalLine ?? "-", "versions:", playback.versions.map { $0.title ?? "-" })

        let request = URLRequest(url: playback.url)
        var probe = request
        probe.httpMethod = "HEAD"
        for (field, value) in playback.httpHeaders { probe.setValue(value, forHTTPHeaderField: field) }
        let (_, response) = try await URLSession.shared.data(for: probe)
        #expect((response as? HTTPURLResponse)?.statusCode == 200)

        try await service.reportPlayback(.start, session: playback, positionSeconds: 30, isPaused: false)
        try await service.reportPlayback(.progress, session: playback, positionSeconds: 45, isPaused: true)
        try await service.reportPlayback(.stop, session: playback, positionSeconds: 60, isPaused: true)

        let avPlayer = try await service.playbackSession(for: movie, client: .avPlayer)
        print("avplayer:", avPlayer.method.rawValue, avPlayer.url.path())
    }
}
