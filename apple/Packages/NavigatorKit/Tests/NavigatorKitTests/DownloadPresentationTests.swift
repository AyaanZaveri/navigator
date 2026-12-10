import Foundation
import JellyfinAPI
@testable import NavigatorKit
import Testing

struct DownloadPresentationTests {
    @Test func addonNamesBecomeOneCleanLine() {
        // An AIOStreams-style name: line breaks, emoji and a provider tag.
        let summary = MediaVersionSummary(
            title: "HD\n· 204 MB\n🔊 AAC 2.0\n🏷️ [TB] Meteor",
            technical: "720p HEVC AAC 2.0"
        )
        #expect(summary.resolution == "720p")
        #expect(summary.parts() == ["720p", "HEVC", "AAC"])
        #expect(summary.parts(badgeLimit: 0) == ["720p"])
        #expect(!summary.parts(badgeLimit: 9).joined().contains("Meteor"))
    }

    @Test func remuxKeepsItsSourceAndRange() {
        let summary = MediaVersionSummary(title: "4K DV / HDR\nBluRay Remux 69 GB\nTrueHD Atmos", technical: nil)
        #expect(summary.parts() == ["2160p", "Remux", "Dolby Vision", "Dolby Atmos"])
    }

    @Test func cachedSummaryMatchesParsedSummary() {
        let title = "1080p WEB-DL\nAAC 2.0"
        #expect(MediaVersionSummary.cached(title: title, technical: nil) == MediaVersionSummary(title: title, technical: nil))
        #expect(MediaVersionSummary.cached(title: title, technical: nil) == MediaVersionSummary(title: title, technical: nil))
    }

    @Test func episodesSaveTheirOwnStill() {
        let seriesPoster = ImageRef(itemID: "series", kind: .primary, tag: "series-tag")
        let episode = MediaItem(id: "episode", kind: .episode, name: "Pilot", poster: seriesPoster)
        let withStill = BaseItemDto(id: "episode", imageTags: ["Primary": "still-tag"], type: .episode)
        #expect(JellyfinService.downloadArtwork(for: episode, detail: withStill)
            == ImageRef(itemID: "episode", kind: .primary, tag: "still-tag"))

        let withoutStill = BaseItemDto(id: "episode", type: .episode)
        #expect(JellyfinService.downloadArtwork(for: episode, detail: withoutStill) == seriesPoster)

        let moviePoster = ImageRef(itemID: "movie", kind: .primary, tag: "poster-tag")
        let movie = MediaItem(id: "movie", kind: .movie, name: "Film", poster: moviePoster)
        let movieDetail = BaseItemDto(id: "movie", imageTags: ["Primary": "other-tag"], type: .movie)
        #expect(JellyfinService.downloadArtwork(for: movie, detail: movieDetail) == moviePoster)
    }
}
