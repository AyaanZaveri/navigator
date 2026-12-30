import CryptoKit
import Foundation

/// A library title page as it last loaded: the details, a show's seasons,
/// the episodes of the seasons it showed, the resume episode, the related
/// titles and a movie's collection. The page draws it at once and then
/// refreshes it from the server.
public struct LibraryTitleSnapshot: Hashable, Codable, Sendable {
    public var details: TitleDetails
    public var seasons: [SeriesSeason]
    public var episodesBySeason: [Int: [SeriesEpisode]]
    public var resume: SeriesEpisode?
    // optional, so a page saved before these existed still opens.
    public var related: [MediaItem]?
    public var collection: MovieCollection?

    public init(details: TitleDetails, seasons: [SeriesSeason] = [], episodesBySeason: [Int: [SeriesEpisode]] = [:],
                resume: SeriesEpisode? = nil, related: [MediaItem]? = nil, collection: MovieCollection? = nil) {
        self.details = details
        self.seasons = seasons
        self.episodesBySeason = episodesBySeason
        self.resume = resume
        self.related = related
        self.collection = collection
    }
}

public actor StartupCache {
    public struct Scope: Hashable, Codable, Sendable {
        public let server: URL?
        public let userID: String?

        public static let publicDiscovery = Scope(server: nil, userID: nil)

        public init(session: StoredSession) {
            var server = URLComponents(url: session.server, resolvingAgainstBaseURL: false)
            server?.user = nil
            server?.password = nil
            server?.query = nil
            server?.fragment = nil
            self.init(server: server?.url, userID: session.userID)
        }

        private init(server: URL?, userID: String?) {
            self.server = server
            self.userID = userID
        }
    }

    public static let shared = StartupCache(directory: sharedDirectory)
    /// Where the app keeps the saved Home, titles and card art.
    // not caches: ios empties that folder while storage is low, and then each launch had no saved
    // home to draw and showed the skeleton until the server had answered.
    static let sharedDirectory: URL = {
        let directory = URL.applicationSupportDirectory.appending(path: "Navigator/Startup", directoryHint: .isDirectory)
        move(from: URL.cachesDirectory.appending(path: "Navigator/Startup", directoryHint: .isDirectory), to: directory)
        return directory
    }()
    public static let maxAge: TimeInterval = 7 * 24 * 60 * 60

    private enum CacheError: Error { case entryTooLarge }

    private let directory: URL
    private static let maxFileBytes = 1_600_000
    // titles get a larger file: they are the shared metadata every screen reads.
    static let maxTitlesFileBytes = 4_000_000
    static let maxTitles = 128
    /// The decoded titles file by revision, so a lookup does not read and
    /// decode the file again. Writes replace it.
    private var titleMemo: [Int: [TitleRecord]] = [:]
    private var titlesChanged: Set<Int> = []
    private var titleWrites: [Int: Task<Void, Never>] = [:]
    private static let writeDelay = Duration.seconds(1)
    /// Library title pages kept on disk, one file each, so a save writes one
    /// page and an opening page reads one.
    static let maxLibraryTitles = 200
    private var librarySaves = 0
    private static let maxTitleBytes = 96 * 1024
    private static let maxLibraryTitleBytes = 192 * 1024

    public init(directory: URL) { self.directory = directory }

    public func home(scope: Scope, titleRevision: Int = 0, now: Date = .now) -> LibraryHomeContent? {
        homeRecord(scope: scope, titleRevision: titleRevision, now: now)?.content
    }

    public func saveHome(_ content: LibraryHomeContent, scope: Scope, titleRevision: Int = 0, now: Date = .now) throws {
        let previous = homeRecord(scope: scope, titleRevision: titleRevision, now: now)
        try saveHomeRecord(.init(scope: scope, revision: titleRevision, updatedAt: now, content: content,
                                 hiddenEpisodeIDs: previous?.hiddenEpisodeIDs ?? []))
    }

    func homeRecord(scope: Scope, titleRevision: Int, now: Date = .now) -> HomeRecord? {
        guard let value: HomeRecord = read(file("home", scope: scope, revision: titleRevision)), value.scope == scope,
              value.revision == titleRevision, Self.valid(value.updatedAt, now: now) else { return nil }
        return value
    }

    func saveHomeRecord(_ record: HomeRecord) throws {
        let url = file("home", scope: record.scope, revision: record.revision)
        do {
            try write(record, to: url)
        } catch CacheError.entryTooLarge {
            var compact = record.content
            compact.index = nil
            // without the setting the rows were saved under, the next launch would not use them.
            try write(HomeRecord(scope: record.scope, revision: record.revision, updatedAt: record.updatedAt,
                                 content: compact, hiddenEpisodeIDs: record.hiddenEpisodeIDs, libraryOnly: record.libraryOnly), to: url)
        }
    }

    public func title(imdbID: String, kind: CatalogKind, titleRevision: Int = 0, now: Date = .now) -> CatalogTitle? {
        titles(revision: titleRevision, now: now).first { $0.title.id == imdbID && $0.title.kind == kind }?.title
    }

    public func saveTitle(_ title: CatalogTitle, titleRevision: Int = 0, now: Date = .now) throws {
        guard title.id.isIMDbID else { return }
        var records = titles(revision: titleRevision, now: now)
        let existing = records.first { $0.title.id == title.id && $0.title.kind == title.kind }
        records.removeAll { $0.title.id == title.id && $0.title.kind == title.kind }
        var merged = CatalogTitle.merge(existing?.title, title) ?? title
        if try JSONEncoder().encode(merged).count > Self.maxTitleBytes {
            merged.episodes = nil
            merged.seasons = nil
            merged.people = nil
            merged.castNames = nil
        }
        guard try JSONEncoder().encode(merged).count <= Self.maxTitleBytes else { return }
        records.insert(.init(updatedAt: now, title: merged), at: 0)
        records = Array(records.prefix(Self.maxTitles))
        titleMemo[titleRevision] = records
        titlesChanged.insert(titleRevision)
        scheduleTitlesWrite(revision: titleRevision)
    }

    /// Writes the titles file once for all the titles saved close together.
    /// It is up to 4 MB, and a screen of cards saves dozens of titles: a
    /// write for each one kept every lookup waiting behind it.
    private func scheduleTitlesWrite(revision: Int) {
        guard titleWrites[revision] == nil else { return }
        titleWrites[revision] = Task {
            repeat {
                try? await Task.sleep(for: Self.writeDelay)
                titlesChanged.remove(revision)
                if let records = titleMemo[revision], let url = file("titles", scope: .publicDiscovery, revision: revision) {
                    await Self.writeTitles(records, to: url)
                }
            } while titlesChanged.contains(revision)
            titleWrites[revision] = nil
        }
    }

    /// Off the actor, so a lookup never waits for the encoding.
    @concurrent
    private nonisolated static func writeTitles(_ records: [TitleRecord], to url: URL) async {
        var records = records
        let encoder = JSONEncoder()
        while let data = try? encoder.encode(records) {
            if data.count > maxTitlesFileBytes, records.count > 1 {
                // drop the oldest share that is over the limit, not one title at a time.
                records.removeLast(max(1, records.count * (data.count - maxTitlesFileBytes) / data.count))
                continue
            }
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
            return
        }
    }

    /// Writes what is still waiting, without the delay.
    func flush() async {
        for task in titleWrites.values {
            task.cancel()
            await task.value
        }
    }

    /// The library title page last saved for this account and metadata
    /// revision, by its Jellyfin item ID.
    public func libraryTitle(id: String, scope: Scope, titleRevision: Int = 0, now: Date = .now) -> LibraryTitleSnapshot? {
        guard let saved: LibraryTitleRecord = read(libraryTitleFile(id, scope: scope, revision: titleRevision)),
              saved.id == id, Self.valid(saved.updatedAt, now: now) else { return nil }
        return saved.snapshot
    }

    /// Saves a library title page. Keeps the most recent titles. A page too
    /// large to keep whole drops its episodes first.
    public func saveLibraryTitle(_ snapshot: LibraryTitleSnapshot, id: String, scope: Scope, titleRevision: Int = 0,
                                 now: Date = .now) throws {
        let encoder = JSONEncoder()
        var saved = snapshot
        if try encoder.encode(saved).count > Self.maxLibraryTitleBytes { saved.episodesBySeason = [:] }
        guard try encoder.encode(saved).count <= Self.maxLibraryTitleBytes else { return }
        try write(LibraryTitleRecord(id: id, updatedAt: now, snapshot: saved),
                  to: libraryTitleFile(id, scope: scope, revision: titleRevision))
        librarySaves += 1
        if librarySaves % 50 == 1 { pruneLibraryTitles() }
    }

    private func libraryTitleFile(_ id: String, scope: Scope, revision: Int) -> URL? {
        let name = SHA256.hash(data: Data(id.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
        return file("\(Self.libraryTitlePrefix)\(name)", scope: scope, revision: revision)
    }

    private static let libraryTitlePrefix = "library-title-"

    /// What a tab showed first the last time, so it opens with that and not
    /// with a skeleton while the server answers. `name` says which list.
    // one place for every such list, so a new tab gets the age limit, the size limit and the sign-out for free.
    public func screen<Value: Codable & Sendable>(_ name: String, as type: Value.Type = Value.self, scope: Scope, now: Date = .now) -> Value? {
        guard let saved: ScreenRecord<Value> = read(screenFile(name, scope: scope)), saved.name == name,
              Self.valid(saved.updatedAt, now: now) else { return nil }
        return saved.value
    }

    public func saveScreen<Value: Codable & Sendable>(_ value: Value, _ name: String, scope: Scope, now: Date = .now) throws {
        try write(ScreenRecord(name: name, updatedAt: now, value: value), to: screenFile(name, scope: scope))
    }

    public func removeScreen(_ name: String, scope: Scope) {
        guard let file = screenFile(name, scope: scope) else { return }
        try? FileManager.default.removeItem(at: file)
    }

    private func screenFile(_ name: String, scope: Scope) -> URL? {
        guard let hash = try? key(for: scope) else { return nil }
        // the account first, so a sign-out finds every list of it.
        let list = SHA256.hash(data: Data(name.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
        return directory.appending(path: "screen-\(hash)-\(list).json")
    }

    /// Deletes the oldest pages past the limit, the single file older versions
    /// kept every page in, and what is too old to use.
    // the system never clears this folder, so an account or source nobody uses any more must not stay in it.
    private func pruneLibraryTitles() {
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        let oldest = Date.now.addingTimeInterval(-Self.maxAge)
        var pages: [(URL, Date)] = []
        for file in files {
            let name = file.lastPathComponent
            let modified = (try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
            // card artwork stays usable for longer and drops its own old entries.
            if name.hasPrefix("library-titles-") || (name != CardArtworkCache.fileName && modified < oldest) {
                try? FileManager.default.removeItem(at: file)
            } else if name.hasPrefix(Self.libraryTitlePrefix) {
                pages.append((file, modified))
            }
        }
        for (file, _) in pages.sorted(by: { $0.1 > $1.1 }).dropFirst(Self.maxLibraryTitles) {
            try? FileManager.default.removeItem(at: file)
        }
    }

    /// Both folders are in the app's own container, so this is a rename. A
    /// failure only means one slower launch.
    static func move(from previous: URL, to directory: URL) {
        let files = FileManager.default
        guard !files.fileExists(atPath: directory.path(percentEncoded: false)) else { return }
        try? files.createDirectory(at: directory.deletingLastPathComponent(), withIntermediateDirectories: true)
        if (try? files.moveItem(at: previous, to: directory)) == nil {
            try? files.createDirectory(at: directory, withIntermediateDirectories: true)
        }
        // it loads again from the server, so it does not belong in a backup.
        var url = directory
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
    }

    /// Removes the saved Home and the other tabs' first screens.
    public func clearHome(scope: Scope) throws {
        let key = try key(for: scope)
        guard FileManager.default.fileExists(atPath: directory.path(percentEncoded: false)) else { return }
        for file in try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            where file.lastPathComponent.hasPrefix("home-\(key)-") || file.lastPathComponent.hasPrefix("screen-\(key)-") {
            try FileManager.default.removeItem(at: file)
        }
    }

    struct HomeRecord: Codable {
        let scope: Scope
        let revision: Int
        let updatedAt: Date
        let content: LibraryHomeContent
        let hiddenEpisodeIDs: [String]
        /// Whether the discovery rows hold only library titles. Records saved
        /// before this setting existed have none and were library only.
        var libraryOnly: Bool?
    }

    private struct TitleRecord: Codable {
        let updatedAt: Date
        let title: CatalogTitle
    }

    private struct LibraryTitleRecord: Codable {
        let id: String
        let updatedAt: Date
        let snapshot: LibraryTitleSnapshot
    }

    private struct ScreenRecord<Value: Codable>: Codable {
        let name: String
        let updatedAt: Date
        let value: Value
    }

    private func titles(revision: Int, now: Date) -> [TitleRecord] {
        let records: [TitleRecord]
        if let memo = titleMemo[revision] {
            records = memo
        } else {
            records = read(file("titles", scope: .publicDiscovery, revision: revision), limit: Self.maxTitlesFileBytes) ?? []
            titleMemo[revision] = records
        }
        return records.filter { Self.valid($0.updatedAt, now: now) && $0.title.id.isIMDbID }
    }

    private static func valid(_ saved: Date, now: Date) -> Bool {
        saved > now.addingTimeInterval(-maxAge) && saved <= now.addingTimeInterval(60)
    }

    private func key(for scope: Scope) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return SHA256.hash(data: try encoder.encode(scope)).map { String(format: "%02x", $0) }.joined()
    }

    private func file(_ name: String, scope: Scope, revision: Int) -> URL? {
        guard let hash = try? key(for: scope) else { return nil }
        return directory.appending(path: "\(name)-\(hash)-\(revision).json")
    }

    // the folder is in "Application Support": an encoded path turns that space into %20, and no file is found there.
    private func read<Value: Decodable>(_ url: URL?, limit: Int = StartupCache.maxFileBytes) -> Value? {
        guard let url, let attributes = try? FileManager.default.attributesOfItem(atPath: url.path(percentEncoded: false)),
              let length = attributes[.size] as? NSNumber, length.intValue <= limit,
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Value.self, from: data)
    }

    private func write<Value: Encodable>(_ value: Value, to url: URL?, limit: Int = StartupCache.maxFileBytes) throws {
        guard let url else { throw CocoaError(.fileWriteInvalidFileName) }
        let data = try JSONEncoder().encode(value)
        guard data.count <= limit else { throw CacheError.entryTooLarge }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try data.write(to: url, options: .atomic)
    }
}
