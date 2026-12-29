import Foundation
@testable import NavigatorKit
import Testing

/// The facts a downloaded title keeps beside its files.
struct DownloadDetailsStoreTests {
    private let anna = DownloadAccount(server: URL(string: "https://library.example.test")!, userID: "anna")
    private let ben = DownloadAccount(server: URL(string: "https://library.example.test")!, userID: "ben")

    private func details(_ id: String, overview: String = "A film.", revision: Int = 1,
                         seasonFacts: [Int: [Int: EpisodeMetadata]] = [:]) -> DownloadDetails {
        var title = CatalogTitle(id: "tt1", kind: .movie, name: "Film")
        title.overview = overview
        return DownloadDetails(id: id, titleRevision: revision,
                               details: TitleDetails(catalog: title, item: MediaItem(id: id, kind: .movie, name: "Film")),
                               seasonFacts: seasonFacts)
    }

    private func withStore(_ body: (DownloadDetailsStore, URL) async throws -> Void) async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        try await body(DownloadDetailsStore(directory: directory), directory)
    }

    @Test func factsOpenAgainInANewLaunch() async throws {
        try await withStore { store, directory in
            #expect(await store.details(id: "one", account: anna) == nil)
            #expect(await !store.has(id: "one", account: anna))
            try await store.save(details("one"), account: anna)

            let reopened = DownloadDetailsStore(directory: directory)
            #expect(await reopened.has(id: "one", account: anna))
            #expect(await reopened.details(id: "one", account: anna)?.details.overview == "A film.")
            #expect(await reopened.details(id: "one", account: ben) == nil)
        }
    }

    @Test func aNewSaveReplacesTheFactsButKeepsOtherSeasons() async throws {
        try await withStore { store, _ in
            let first = EpisodeMetadata(runtimeMinutes: 40, rating: 8), second = EpisodeMetadata(runtimeMinutes: 50, rating: 9)
            try await store.save(details("one", seasonFacts: [1: [1: first]]), account: anna)
            try await store.save(details("one", overview: "Better.", seasonFacts: [2: [1: second]]), account: anna)
            let saved = try #require(await store.details(id: "one", account: anna))
            #expect(saved.details.overview == "Better.")
            #expect(saved.seasonFacts == [1: [1: first], 2: [1: second]])

            // another metadata source starts over
            try await store.save(details("one", revision: 2), account: anna)
            #expect(await store.details(id: "one", account: anna)?.seasonFacts == [:])
        }
    }

    @Test func aTitleWithNoFilesLosesItsFactsAndAnotherAccountKeepsIts() async throws {
        try await withStore { store, _ in
            try await store.save(details("one"), account: anna)
            try await store.save(details("two"), account: anna)
            try await store.save(details("one"), account: ben)
            try await store.savePhoto(Data([1]), person: "p", id: "one", account: anna)
            try await store.savePhoto(Data([2]), person: "p", id: "two", account: anna)
            #expect(await store.photos(of: ["p", "q"], id: "one", account: anna).keys.sorted() == ["p"])

            await store.prune(keeping: ["two"], account: anna)
            #expect(await store.photos(of: ["p"], id: "one", account: anna).isEmpty)
            let kept = try #require(await store.photos(of: ["p"], id: "two", account: anna)["p"])
            #expect(try Data(contentsOf: kept) == Data([2]))
            #expect(await !store.has(id: "one", account: anna))
            #expect(await store.has(id: "two", account: anna))
            #expect(await store.has(id: "one", account: ben))
        }
    }
}
