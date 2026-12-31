import Foundation
@testable import NavigatorKit
import Testing

struct StartupCacheTests {
    @Test func homeRoundTripExpiresAndDoesNotCrossAccountsOrProviderRevisions() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = StartupCache(directory: directory)
        let url = try #require(URL(string: "https://library.example.test/jellyfin"))
        func scope(_ user: String) -> StartupCache.Scope {
            StartupCache.Scope(session: StoredSession(server: url, serverName: nil, userID: user, userName: user,
                                                      accessToken: "secret-must-not-be-persisted", deviceID: "device"))
        }
        let time = Date(timeIntervalSince1970: 100_000)
        let title = CatalogTitle(id: "tt1", kind: .movie, name: "Title")
        let entry = CatalogEntry(title: title, libraryItemID: "library-id")
        let item = MediaItem(id: "library-id", kind: .movie, name: "Title", playbackPositionTicks: 1_000_000_000,
                             backdrop: ImageRef(itemID: "library-id", kind: .backdrop, tag: "art"))
        let resume = ContinueWatchingEntry(entry: entry, playableItem: item, coordinates: nil, state: .resume,
                                           positionSeconds: 100, durationSeconds: 600)
        let index = JellyfinLibraryIndex(movies: ["tt1": "library-id"], updatedAt: time)
        let content = LibraryHomeContent(featured: [entry], continueWatching: [resume], index: index)
        try await cache.saveHome(content, scope: scope("A"), titleRevision: 2, now: time)
        let reopened = StartupCache(directory: directory)
        #expect(await reopened.home(scope: scope("A"), titleRevision: 2, now: time) == content)
        #expect(await reopened.home(scope: scope("B"), titleRevision: 2, now: time) == nil)
        #expect(await reopened.home(scope: .publicDiscovery, titleRevision: 2, now: time) == nil)
        #expect(await reopened.home(scope: scope("A"), titleRevision: 1, now: time) == nil)
        #expect(await reopened.home(scope: scope("A"), titleRevision: 2, now: time + StartupCache.maxAge) == nil)
        #expect(await reopened.home(scope: scope("A"), titleRevision: 2, now: time - 61) == nil)
        let file = try #require(FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil).first)
        let saved = try String(contentsOf: file, encoding: .utf8)
        #expect(!saved.contains("secret-must-not-be-persisted"))
        try Data("broken JSON".utf8).write(to: file)
        #expect(await reopened.home(scope: scope("A"), titleRevision: 2, now: time) == nil)
        try await cache.clearHome(scope: scope("A"))
        #expect(!FileManager.default.fileExists(atPath: file.path()))
    }

    @Test func titleRoundTripMergesSummaryAndBoundsRetention() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = StartupCache(directory: directory)
        let time = Date(timeIntervalSince1970: 100_000)
        var summary = CatalogTitle(id: "tt0", kind: .movie, name: "Initial")
        summary.logo = metahubArtwork("logo", id: summary.id)
        try await cache.saveTitle(summary, titleRevision: 5, now: time)
        let detail = CatalogTitle(id: summary.id, kind: .movie, name: "Updated")
        try await cache.saveTitle(detail, titleRevision: 5, now: time + 1)
        let restored = await cache.title(imdbID: "tt0", kind: .movie, titleRevision: 5, now: time + 2)
        #expect(restored?.name == "Updated")
        #expect(restored?.logo == summary.logo)
        #expect(await cache.title(imdbID: "tt0", kind: .movie, titleRevision: 6, now: time + 2) == nil)
        // a fresh instance reads what the first one wrote, not only its memory copy.
        await cache.flush()
        let reopened = StartupCache(directory: directory)
        #expect(await reopened.title(imdbID: "tt0", kind: .movie, titleRevision: 5, now: time + 2)?.name == "Updated")
        for number in 1...StartupCache.maxTitles {
            try await cache.saveTitle(.init(id: "tt\(number)", kind: .movie, name: "Movie"), titleRevision: 5, now: time + 2)
        }
        #expect(await cache.title(imdbID: "tt0", kind: .movie, titleRevision: 5, now: time + 2) == nil)
        #expect(await cache.title(imdbID: "tt\(StartupCache.maxTitles)", kind: .movie, titleRevision: 5, now: time + 2) != nil)
    }

    @Test func libraryTitleRoundTripStaysInItsAccountAndRevision() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = StartupCache(directory: directory)
        let url = try #require(URL(string: "https://library.example.test/jellyfin"))
        func scope(_ user: String) -> StartupCache.Scope {
            StartupCache.Scope(session: StoredSession(server: url, serverName: nil, userID: user, userName: user,
                                                      accessToken: "secret-must-not-be-persisted", deviceID: "device"))
        }
        let time = Date(timeIntervalSince1970: 100_000)
        let item = MediaItem(id: "show-id", kind: .series, name: "Show")
        let details = TitleDetails(catalog: CatalogTitle(id: "tt1", kind: .series, name: "Show"), item: item)
        let snapshot = LibraryTitleSnapshot(details: details, related: [MediaItem(id: "other", kind: .series, name: "Other")],
                                            collection: MovieCollection(name: "Set", parts: []))
        try await cache.saveLibraryTitle(snapshot, id: "show-id", scope: scope("A"), titleRevision: 3, now: time)
        let reopened = StartupCache(directory: directory)
        #expect(await reopened.libraryTitle(id: "show-id", scope: scope("A"), titleRevision: 3, now: time) == snapshot)
        #expect(await reopened.libraryTitle(id: "other-id", scope: scope("A"), titleRevision: 3, now: time) == nil)
        #expect(await reopened.libraryTitle(id: "show-id", scope: scope("B"), titleRevision: 3, now: time) == nil)
        #expect(await reopened.libraryTitle(id: "show-id", scope: scope("A"), titleRevision: 2, now: time) == nil)
        #expect(await reopened.libraryTitle(id: "show-id", scope: scope("A"), titleRevision: 3,
                                            now: time + StartupCache.maxAge) == nil)
        let file = try #require(FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil).first)
        #expect(!(try String(contentsOf: file, encoding: .utf8)).contains("secret-must-not-be-persisted"))
    }

    @Test func titlesSavedCloseTogetherShareOneWrite() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = StartupCache(directory: directory)
        for number in 1...20 { try await cache.saveTitle(.init(id: "tt\(number)", kind: .movie, name: "Movie \(number)")) }
        // read at once from memory, with nothing on disk yet.
        #expect(await cache.title(imdbID: "tt7", kind: .movie)?.name == "Movie 7")
        #expect(!FileManager.default.fileExists(atPath: directory.path()))
        await cache.flush()
        let reopened = StartupCache(directory: directory)
        #expect(await reopened.title(imdbID: "tt1", kind: .movie)?.name == "Movie 1")
        #expect(await reopened.title(imdbID: "tt20", kind: .movie)?.name == "Movie 20")
    }

    @Test func eachLibraryPageHasItsOwnFile() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // the file older versions kept every page in.
        let old = directory.appending(path: "library-titles-abc-0.json")
        try Data("[]".utf8).write(to: old)
        let cache = StartupCache(directory: directory)
        let scope = StartupCache.Scope(session: StoredSession(server: try #require(URL(string: "https://library.example.test")), serverName: nil,
                                                              userID: "A", userName: "A", accessToken: "t", deviceID: "device"))
        for id in ["a", "b"] {
            let details = TitleDetails(catalog: CatalogTitle(id: "tt1", kind: .movie, name: id), item: MediaItem(id: id, kind: .movie, name: id))
            try await cache.saveLibraryTitle(LibraryTitleSnapshot(details: details), id: id, scope: scope)
        }
        #expect(await cache.libraryTitle(id: "a", scope: scope)?.details.item.name == "a")
        #expect(await cache.libraryTitle(id: "b", scope: scope)?.details.item.name == "b")
        #expect(try FileManager.default.contentsOfDirectory(atPath: directory.path()).count == 2)
    }

    @Test func theSavedHomeMovesOutOfTheCachesFolderOnce() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let old = root.appending(path: "Caches/Startup")
        // the space matters: the app's own folder has one, and a path that encodes it finds nothing.
        let kept = root.appending(path: "Application Support/Startup")
        let title = CatalogTitle(id: "tt1", kind: .movie, name: "Title")
        let saved = LibraryHomeContent(featured: [CatalogEntry(title: title, libraryItemID: "id")])
        try await StartupCache(directory: old).saveHome(saved, scope: .publicDiscovery)
        StartupCache.move(from: old, to: kept)
        #expect(await StartupCache(directory: kept).home(scope: .publicDiscovery) == saved)
        #expect(!FileManager.default.fileExists(atPath: old.path()))
        #expect(try kept.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
        // a folder left behind by an older version never replaces the newer files.
        try await StartupCache(directory: old).saveHome(LibraryHomeContent(), scope: .publicDiscovery)
        StartupCache.move(from: old, to: kept)
        #expect(await StartupCache(directory: kept).home(scope: .publicDiscovery) == saved)
        // signing out leaves nothing of it.
        try await StartupCache(directory: kept).clearHome(scope: .publicDiscovery)
        #expect(await StartupCache(directory: kept).home(scope: .publicDiscovery) == nil)
        #expect(try FileManager.default.contentsOfDirectory(at: kept, includingPropertiesForKeys: nil).isEmpty)
    }

    @Test func filesTooOldToUseAreDeleted() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let old = Date.now.addingTimeInterval(-StartupCache.maxAge - 60)
        for name in ["home-gone-0.json", "titles-gone-0.json", CardArtworkCache.fileName] {
            let file = directory.appending(path: name)
            try Data("[]".utf8).write(to: file)
            try FileManager.default.setAttributes([.modificationDate: old], ofItemAtPath: file.path())
        }
        try Data("[]".utf8).write(to: directory.appending(path: "home-recent-0.json"))
        let details = TitleDetails(catalog: CatalogTitle(id: "tt1", kind: .movie, name: "a"),
                                   item: MediaItem(id: "a", kind: .movie, name: "a"))
        try await StartupCache(directory: directory).saveLibraryTitle(.init(details: details), id: "a", scope: .publicDiscovery)
        let names = try FileManager.default.contentsOfDirectory(atPath: directory.path())
        #expect(names.count == 3)
        #expect(names.contains("home-recent-0.json"))
        // it keeps its entries for longer than the others and drops the old ones itself.
        #expect(names.contains(CardArtworkCache.fileName))
    }

    @Test func aHomeTooLargeToSaveWholeKeepsItsCatalogSetting() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = StartupCache(directory: directory)
        let movies = Dictionary(uniqueKeysWithValues: (0..<60_000).map { ("tt\($0)", "library-item-\($0)") })
        let title = CatalogTitle(id: "tt1", kind: .movie, name: "Title")
        let content = LibraryHomeContent(featured: [CatalogEntry(title: title, libraryItemID: "id")],
                                         index: JellyfinLibraryIndex(movies: movies, updatedAt: .now))
        try await cache.saveHomeRecord(.init(scope: .publicDiscovery, revision: 0, updatedAt: .now, content: content,
                                             hiddenEpisodeIDs: [], libraryOnly: false))
        let saved = try #require(await cache.homeRecord(scope: .publicDiscovery, titleRevision: 0))
        #expect(saved.content.featured == content.featured)
        #expect(saved.content.index == nil)
        #expect(saved.libraryOnly == false)
    }

    @Test func aCardsCopyDoesNotPassForAWholePage() {
        var title = CatalogTitle(id: "tt1", kind: .movie, name: "Movie")
        title.overview = "Overview"
        title.backdrop = URL(string: "https://image.tmdb.org/t/p/original/a.jpg")
        #expect(!title.fillsPage)
        title.castNames = ["Actor"]
        #expect(title.fillsPage)
        var show = CatalogTitle(id: "tt2", kind: .series, name: "Show")
        show.overview = "Overview"
        show.backdrop = title.backdrop
        show.castNames = ["Actor"]
        #expect(!show.fillsPage)
    }

    @Test func theLibraryOpensWithWhatItShowedTheLastTime() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = StartupCache(directory: directory)
        let url = try #require(URL(string: "https://library.example.test"))
        func scope(_ user: String) -> StartupCache.Scope {
            StartupCache.Scope(session: StoredSession(server: url, serverName: nil, userID: user, userName: user,
                                                      accessToken: "token", deviceID: "device"))
        }
        let account = scope("A")
        let other = scope("B")
        let views = [LibraryView(id: "lib", name: "Movies", kind: .movies)]
        let query = LibraryQuery(libraryID: "lib", filters: LibraryFilters(genres: ["Drama"], decades: [1990]))
        let page = LibraryPage(items: [
            LibraryGridItem(id: "a", kind: .movie, name: "The Movie", sortName: "movie", year: 1999, communityRating: 7.5,
                            imdbID: "tt1", image: ImageRef(itemID: "a", kind: .primary, tag: "tag"), progress: 0.5,
                            runTimeTicks: 60_000_000_000, positionTicks: 30_000_000_000),
            LibraryGridItem(id: "b", kind: .movie, name: "Box", isBoxSet: true, titleCount: 3)
        ], total: 500)
        try await cache.saveLibraryViews(views, scope: account)
        try await cache.saveLibraryPage(page, for: query, scope: account)
        #expect(await cache.libraryViews(scope: account) == views)
        #expect(await cache.libraryPage(query, scope: account) == page)
        // another sort is another list, and another account never sees it.
        var byDate = query
        byDate.sort = .dateAdded
        #expect(await cache.libraryPage(byDate, scope: account) == nil)
        #expect(await cache.libraryPage(query, scope: other) == nil)
        #expect(await cache.libraryPage(query, scope: account, now: .now.addingTimeInterval(StartupCache.maxAge + 60)) == nil)
        // signing out clears it with the saved home.
        try await cache.clearHome(scope: account)
        #expect(await cache.libraryViews(scope: account) == nil)
        #expect(await cache.libraryPage(query, scope: account) == nil)
    }

    @Test func theGuideOpensWithTheChannelsItHadTheLastTime() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = StartupCache(directory: directory)
        let program = LiveProgram(id: "p", channelID: "1", name: "News", episodeTitle: "Tonight", overview: "The day.",
                                  start: Date(timeIntervalSince1970: 1_800_000_000), end: Date(timeIntervalSince1970: 1_800_003_600))
        var renamed = LiveChannel(id: "1", name: "CA | Oval One [HD]", number: "4", logo: ImageRef(itemID: "1", kind: .primary, tag: "t"),
                                  isFavorite: true, current: program, group: "NEWS")
        let listed = renamed
        renamed.name = "Oval One"
        let quiet = LiveChannel(id: "2", name: "Quiet")
        try await cache.saveLiveChannels([renamed, quiet], in: .named("NEWS"), scope: .publicDiscovery)
        // the server's name comes back, since the viewer can choose another source of names.
        #expect(await cache.liveChannels(in: .named("NEWS"), scope: .publicDiscovery) == [listed, quiet])
        #expect(await cache.liveChannels(in: .all, scope: .publicDiscovery).isEmpty)
        try await cache.clearHome(scope: .publicDiscovery)
        #expect(await cache.liveChannels(in: .named("NEWS"), scope: .publicDiscovery).isEmpty)
    }
}
