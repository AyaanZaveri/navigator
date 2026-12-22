import Foundation
@testable import NavigatorKit
import Testing

/// Seerr stands in for TMDB. The bodies are cut down from a real Seerr 3 server.
struct SeerrMetadataTests {
    private static let dune = """
    {"id":438631,"adult":false,"title":"Dune","releaseDate":"2021-09-15","overview":"Paul Atreides","imdbId":"tt1160419","runtime":155,
    "posterPath":"/poster.jpg","backdropPath":"/backdrop.jpg","voteAverage":7.8,"voteCount":16396,"genres":[{"id":878,"name":"Science Fiction"}],
    "releases":{"results":[{"iso_3166_1":"US","release_dates":[{"certification":"PG-13","type":3}]}]},
    "credits":{"cast":[{"id":1190668,"name":"Timothée Chalamet","character":"Paul Atreides","profilePath":"/face.jpg"}],
    "crew":[{"id":137427,"name":"Denis Villeneuve","job":"Director","profilePath":null}]},
    "collection":{"id":726871,"name":"Dune Collection"},"externalIds":{"imdbId":"tt1160419"},"mediaInfo":{"status":5,"title":"Not metadata"}}
    """
    private static let partTwo = """
    {"id":693134,"title":"Dune: Part Two","releaseDate":"2024-02-27","imdbId":"tt15239678","externalIds":{"imdbId":"tt15239678"},"genres":[]}
    """
    private static let show = """
    {"id":1399,"name":"Game of Thrones","firstAirDate":"2011-04-17","episodeRunTime":[],"externalIds":{"imdbId":"tt0944947"},
    "createdBy":[{"id":9813,"name":"David Benioff","profile_path":"/benioff.jpg"}],"networks":[{"id":49,"name":"HBO","logoPath":"/hbo.png"}],
    "contentRatings":{"results":[{"iso_3166_1":"US","rating":"TV-MA"}]},
    "credits":{"cast":[{"id":22970,"name":"Peter Dinklage","character":"Tyrion Lannister","profilePath":"/dinklage.jpg"}],"crew":[]}}
    """
    private static let search = """
    {"page":1,"totalPages":1,"totalResults":3,"results":[
    {"id":438631,"mediaType":"movie","title":"Dune","releaseDate":"2021-09-15","posterPath":"/poster.jpg","genreIds":[878]},
    {"id":1399,"mediaType":"tv","name":"Game of Thrones","firstAirDate":"2011-04-17","posterPath":"/show.jpg"},
    {"id":5,"mediaType":"person","name":"Someone"}]}
    """

    private static func answer(_ request: URLRequest) -> (Int, [String: String], String) {
        switch request.url?.path {
        case "/api/v1/search": (200, [:], search)
        case "/api/v1/movie/438631": (200, [:], dune)
        case "/api/v1/movie/693134": (200, [:], partTwo)
        case "/api/v1/movie/438631/recommendations": (200, [:], #"{"results":[{"id":693134,"mediaType":"movie","title":"Dune: Part Two","releaseDate":"2024-02-27"}]}"#)
        case "/api/v1/collection/726871": (200, [:], #"{"id":726871,"name":"Dune Collection","parts":[{"id":693134,"mediaType":"movie","title":"Dune: Part Two","releaseDate":"2024-02-27","backdropPath":"/two.jpg"},{"id":438631,"mediaType":"movie","title":"Dune"}]}"#)
        case "/api/v1/discover/trending": (200, [:], search)
        case "/api/v1/tv/1399": (200, [:], show)
        case "/api/v1/tv/1399/season/1": (200, [:], #"{"seasonNumber":1,"episodes":[{"id":63056,"seasonNumber":1,"episodeNumber":1,"name":"Winter Is Coming","voteAverage":8.2,"voteCount":562,"stillPath":"https://image.tmdb.org/t/p/original//still.jpg"}]}"#)
        default: (404, [:], #"{"message":"Not found"}"#)
        }
    }

    private func client(_ stub: SeerrStub, provider: MetadataProvider = .jellyfin) -> MetadataClient {
        let session = SeerrSession(server: "http://\(stub.host)", method: .key, secret: "key", userId: 1, userName: "admin", permissions: 2)
        return MetadataClient(preferences: .init(provider: provider), session: stub.session,
                              seerr: session, seerrClient: SeerrClient(session: stub.session))
    }

    @Test func aMovieReadsItsTextArtworkAndCreditsFromSeerr() async throws {
        let stub = SeerrStub(Self.answer)
        let title = try await client(stub).title(kind: .movie, imdbID: "tt1160419")
        #expect(title.name == "Dune")
        #expect(title.tmdbID == 438631)
        #expect(title.year == 2021)
        #expect(title.runtimeLabel == "155 min")
        #expect(title.certification == "PG-13")
        #expect(title.genres == ["Science Fiction"])
        #expect(title.poster?.absoluteString == "https://image.tmdb.org/t/p/w500/poster.jpg")
        #expect(title.backdrop?.absoluteString == "https://image.tmdb.org/t/p/w1280/backdrop.jpg")
        #expect(title.people?.map(\.name) == ["Timothée Chalamet", "Denis Villeneuve"])
        #expect(title.people?.first?.publicImage?.absoluteString == "https://image.tmdb.org/t/p/w185/face.jpg")
        // the lookup is encoded, because seerr answers 400 to a bare colon
        let lookup = try #require(stub.requests.first { $0.url?.host() == stub.host })
        #expect(lookup.url?.query(percentEncoded: true) == "query=imdb%3Att1160419")
        #expect(lookup.value(forHTTPHeaderField: "X-Api-Key") == "key")
    }

    @Test func aShowReadsItsNetworksCreatorsAndCast() async throws {
        let stub = SeerrStub(Self.answer)
        let metadata = client(stub)
        let title = try await metadata.title(kind: .series, imdbID: "tt0944947")
        #expect(title.certification == "TV-MA")
        #expect(title.networks?.first?.logo?.absoluteString == "https://image.tmdb.org/t/p/w300/hbo.png")
        #expect(title.people?.contains { $0.name == "David Benioff" && $0.credit == "Creator" } == true)
        #expect(try await metadata.seriesCast(tmdbID: 1399).map(\.role) == ["Tyrion Lannister"])
        #expect(try await metadata.seasonFacts(tmdbID: 1399, season: 1)[1]?.rating == 8.2)
    }

    @Test func searchSplitsSeerrsMixedResultsByKind() async throws {
        let stub = SeerrStub(Self.answer)
        let metadata = client(stub)
        #expect(try await metadata.search(kind: .movie, query: "imdb:dune & co").map(\.id) == ["tt1160419"])
        #expect(try await metadata.search(kind: .series, query: "thrones").map(\.id) == ["tt0944947"])
        // a typed prefix is a word to search for, not one of seerr's lookups
        #expect(stub.requests.first?.url?.query(percentEncoded: true) == "language=en-US&page=1&query=imdb%20dune%20%26%20co")
    }

    @Test func relatedTitlesTheCollectionAndTrendingComeFromSeerr() async throws {
        let stub = SeerrStub(Self.answer)
        let metadata = client(stub)
        var dune = CatalogTitle(id: "tt1160419", kind: .movie, name: "Dune")
        dune.tmdbID = 438631
        #expect(try await metadata.related(to: dune).map(\.id) == ["tt15239678"])
        let collection = try #require(try await metadata.movieCollection(for: dune))
        #expect(collection.name == "Dune Collection")
        #expect(collection.parts.map(\.title.name) == ["Dune: Part Two"])
        #expect(try await metadata.searchDiscovery()?.items.map(\.title.id) == ["tt1160419"])
        // seerr has no image lists, so nothing asks for them
        #expect(!stub.requests.contains { $0.url?.path.hasSuffix("/images") == true })
    }

    @Test func cinemetaAnswersWhenSeerrDoesNotOrWasNotChosen() async throws {
        let cinemeta = SeerrStub(host: "v3-cinemeta.strem.io") { request in
            request.url?.path.contains("/meta/") == true
                ? (200, ["Content-Type": "application/json"], #"{"meta":{"id":"tt1160419","type":"movie","name":"Dune from Cinemeta"}}"#)
                : (200, ["Content-Type": "application/json"], #"{"metas":[{"id":"tt1160419","type":"movie","name":"Dune from Cinemeta"}]}"#)
        }
        defer { withExtendedLifetime(cinemeta) {} }
        let expired = SeerrStub { _ in (403, [:], #"{"message":"You do not have permission"}"#) }
        let metadata = client(expired)
        #expect(try await metadata.search(kind: .movie, query: "dune").map(\.name) == ["Dune from Cinemeta"])
        #expect(try await metadata.title(kind: .movie, imdbID: "tt1160419").name == "Dune from Cinemeta")

        let working = SeerrStub(Self.answer)
        #expect(try await client(working, provider: .cinemeta).title(kind: .movie, imdbID: "tt1160419").name == "Dune from Cinemeta")
        #expect(working.requests.isEmpty)
    }

    @Test func aServerThatDoesNotAnswerIsLeftAloneForAWhile() async throws {
        let back = SeerrStub(Self.answer)
        let server = SeerrSession(server: "http://\(back.host)", method: .key, secret: "key", userId: 1, userName: "admin", permissions: 2)
        let offline = URLSessionConfiguration.ephemeral
        offline.protocolClasses = [OfflineProtocol.self]
        let metadata = SeerrMetadata(session: server, client: SeerrClient(session: URLSession(configuration: offline)))
        await #expect(throws: CatalogError.unavailable) { try await metadata.json("movie/438631", [:], timeout: 1) }
        // it answers again, but the next titles do not wait to find out
        let recovered = SeerrMetadata(session: server, client: SeerrClient(session: back.session))
        await #expect(throws: CatalogError.unavailable) { try await recovered.json("movie/438631", [:], timeout: 1) }
        #expect(back.requests.isEmpty)
    }

    @Test func seerrIsNotAskedForWhatItDoesNotHave() {
        #expect(SeerrMetadata.route("movie/1/images", [:]) == nil)
        #expect(SeerrMetadata.route("discover/movie", [:]) == nil)
        #expect(SeerrMetadata.route("movie/top_rated", [:]) == nil)
        #expect(SeerrMetadata.route("authentication", [:]) == nil)
        // seerr answers 400 to a parameter it does not list
        #expect(SeerrMetadata.route("movie/1", ["language": "en-US", "append_to_response": "images"])?.query == ["language": "en-US"])
        #expect(SeerrMetadata.route("trending/movie/week", ["include_adult": "false"])?.query == [:])
    }

    @Test func anEpisodeStillKeepsOnlyItsFilePath() throws {
        let data = Data(#"{"stillPath":"https://image.tmdb.org/t/p/original//still.jpg","posterPath":"/poster.jpg","iso_3166_1":"US"}"#.utf8)
        let row = SeerrMetadata.tmdb(try .decode(data))
        #expect(row["still_path"]?.text == "/still.jpg")
        #expect(row["poster_path"]?.text == "/poster.jpg")
        #expect(row["iso_3166_1"]?.text == "US")
    }
}

private final class OfflineProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() { client?.urlProtocol(self, didFailWithError: URLError(.timedOut)) }
    override func stopLoading() {}
}
