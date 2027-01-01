import Foundation
@testable import NavigatorKit
import Testing

/// Expected values follow `displayArtworkUrl` and `heroArtworkCandidates` in
/// `mobile/lib/artwork-quality.ts`.
struct ArtworkURLTests {
    private func url(_ text: String) -> URL { URL(string: text)! }

    @Test func phonePostersAskMetahubForMediumAndWideCardsForLarge() {
        let small = url("https://images.metahub.space/poster/small/tt34691287/img")
        #expect(ArtworkURL.display(small, usage: .poster, pixelWidth: 366).absoluteString == "https://images.metahub.space/poster/medium/tt34691287/img")
        #expect(ArtworkURL.display(small, usage: .poster, pixelWidth: 600).absoluteString == "https://images.metahub.space/poster/large/tt34691287/img")
        #expect(ArtworkURL.display(small, usage: .poster, pixelWidth: 900).absoluteString == "https://images.metahub.space/poster/original/tt34691287/img")
    }

    @Test func backdropsAndLogosKeepTheirMetahubSizeExceptFullBleed() {
        let background = url("https://images.metahub.space/background/medium/tt1/img")
        #expect(ArtworkURL.display(background, usage: .episode) == background)
        #expect(ArtworkURL.display(background, usage: .full).absoluteString == "https://images.metahub.space/background/original/tt1/img")
        let logo = url("https://images.metahub.space/logo/medium/tt1/img")
        #expect(ArtworkURL.display(logo, usage: .full) == logo)
    }

    @Test func tmdbAndEpisodeSizesOnlyGrow() {
        #expect(ArtworkURL.display(url("https://image.tmdb.org/t/p/w300/a.jpg"), usage: .episode).absoluteString == "https://image.tmdb.org/t/p/w1280/a.jpg")
        #expect(ArtworkURL.display(url("https://image.tmdb.org/t/p/original/a.jpg"), usage: .poster).absoluteString == "https://image.tmdb.org/t/p/original/a.jpg")
        #expect(ArtworkURL.display(url("https://episodes.metahub.space/tt1/1/2/w780.jpg"), usage: .episode).absoluteString == "https://episodes.metahub.space/tt1/1/2/w1280.jpg")
        let other = url("https://example.com/poster/small/x.jpg")
        #expect(ArtworkURL.display(other, usage: .full) == other)
    }

    @Test func heroTriesOriginalThenMediumBackdropThenALargePoster() {
        var title = CatalogTitle(id: "tt16995302", kind: .movie, name: "The Man with the Bag")
        title.backdrop = url("https://images.metahub.space/background/medium/tt16995302/img")
        title.poster = url("https://images.metahub.space/poster/small/tt16995302/img")
        #expect(ArtworkURL.hero(title).map(\.absoluteString) == [
            "https://images.metahub.space/background/original/tt16995302/img",
            "https://images.metahub.space/background/medium/tt16995302/img",
            "https://images.metahub.space/poster/large/tt16995302/img",
            "https://images.metahub.space/poster/small/tt16995302/img",
        ])
    }

    @Test func titleHeadersKeepOnlyLanguageFreeArtwork() {
        var title = CatalogTitle(id: "tt22084616", kind: .movie, name: "Movie")
        title.backdrop = url("https://images.metahub.space/background/medium/tt22084616/img")
        title.poster = url("https://images.metahub.space/poster/small/tt22084616/img")
        #expect(ArtworkURL.textlessHeader(title).isEmpty)
        #expect(ArtworkURL.titleCandidates(title).allSatisfy { $0.path().contains("/background/") })
        title.backdrop = nil
        #expect(ArtworkURL.titleCandidates(title).isEmpty)
        title.textlessPoster = url("https://image.tmdb.org/t/p/w500/clean.jpg")
        #expect(ArtworkURL.textlessHeader(title).first?.lastPathComponent == "clean.jpg")
        let card = CardArtwork(textlessBackdrop: url("https://image.tmdb.org/t/p/w1280/scene.jpg"))
        #expect(ArtworkURL.textlessHeader(title, card: card).map(\.lastPathComponent) == ["scene.jpg", "scene.jpg"])
        title.textlessBackdrop = url("https://image.tmdb.org/t/p/w1280/other.jpg")
        #expect(ArtworkURL.textlessHeader(title, card: card).first?.lastPathComponent == "other.jpg")
    }

    @Test func backdropTextIncludesStudioCreditsButIgnoresNoise() {
        #expect(ArtworkURL.hasProminentText(width: 0.089, height: 0.027, text: "Studios"))
        #expect(ArtworkURL.hasProminentText(width: 0.18, height: 0.021, text: "A new day"))
        #expect(!ArtworkURL.hasProminentText(width: 0.08, height: 0.01, text: "Street"))
        #expect(!ArtworkURL.hasProminentText(width: 0.3, height: 0.1, text: "*r"))
    }

    @Test func aPreviewIsTheSmallerCopyOfAFullSizeBackdrop() {
        #expect(ArtworkURL.preview(url("https://image.tmdb.org/t/p/original/a.jpg"))?.absoluteString == "https://image.tmdb.org/t/p/w1280/a.jpg")
        // already small, so there is nothing quicker to draw first.
        #expect(ArtworkURL.preview(url("https://image.tmdb.org/t/p/w780/a.jpg")) == nil)
        // Metahub serves one file for every backdrop size.
        #expect(ArtworkURL.preview(url("https://images.metahub.space/background/original/tt1/img")) == nil)
        let server = ArtworkURL.preview(url("https://library.example.test/Items/a/Images/Backdrop?tag=t&maxWidth=2752"))
        #expect(server.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false) }?.queryItems?.first { $0.name == "maxWidth" }?.value == "1280")
        #expect(ArtworkURL.preview(url("https://library.example.test/Items/a/Images/Backdrop?tag=t&maxWidth=1000")) == nil)
    }
}
