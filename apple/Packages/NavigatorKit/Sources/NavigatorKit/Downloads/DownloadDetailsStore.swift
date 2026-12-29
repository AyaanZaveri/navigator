import CryptoKit
import Foundation

/// The facts of a downloaded title as its page last loaded them: ratings,
/// synopsis, credits, cast and seasons. The downloaded title page draws the
/// same facts as the title page, also with no connection.
public struct DownloadDetails: Codable, Hashable, Sendable {
    /// The movie's item ID or the show's series ID.
    public let id: String
    /// The metadata source the facts came from (`MetadataClient.titleRevision`).
    public let titleRevision: Int
    public let details: TitleDetails
    public let seasons: [SeriesSeason]
    /// TMDB's episode ratings and runtimes, by season and episode.
    public let seasonFacts: [Int: [Int: EpisodeMetadata]]

    public init(id: String, titleRevision: Int, details: TitleDetails, seasons: [SeriesSeason] = [],
                seasonFacts: [Int: [Int: EpisodeMetadata]] = [:]) {
        self.id = id
        self.titleRevision = titleRevision
        self.details = details
        self.seasons = seasons
        self.seasonFacts = seasonFacts
    }
}

/// Keeps `DownloadDetails` for as long as the title has files. The title
/// page's own cache (`StartupCache`) forgets a page after a week, but a
/// download must read the same after a month with no server.
public actor DownloadDetailsStore {
    public static let shared = DownloadDetailsStore()

    private let root: URL

    public init(directory: URL? = nil) {
        // beside the downloads folder, not in caches, which ios empties when space is low
        root = directory ?? URL.applicationSupportDirectory.appending(path: "Navigator/DownloadDetails", directoryHint: .isDirectory)
    }

    public func details(id: String, account: DownloadAccount) -> DownloadDetails? {
        guard let data = try? Data(contentsOf: file(id, account: account)),
              let saved = try? JSONDecoder().decode(DownloadDetails.self, from: data), saved.id == id else { return nil }
        return saved
    }

    public func has(id: String, account: DownloadAccount) -> Bool {
        FileManager.default.fileExists(atPath: file(id, account: account).path)
    }

    /// Replaces the title's facts. Season facts load one season at a time, so
    /// the seasons that `details` does not have stay from the last save.
    public func save(_ details: DownloadDetails, account: DownloadAccount) throws {
        var facts = details.seasonFacts
        if let previous = self.details(id: details.id, account: account), previous.titleRevision == details.titleRevision {
            facts.merge(previous.seasonFacts) { new, _ in new }
        }
        let merged = DownloadDetails(id: details.id, titleRevision: details.titleRevision, details: details.details,
                                     seasons: details.seasons, seasonFacts: facts)
        try prepare()
        try JSONEncoder().encode(merged).write(to: file(details.id, account: account),
                                               options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// Drops the facts of titles that have no files left. Another account's
    /// downloads are not visible here, so its facts stay.
    public func prune(keeping ids: Set<String>, account: DownloadAccount) {
        let kept = Set(ids.map { file($0, account: account).lastPathComponent })
        let owner = Self.prefix(account)
        let files = (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
        for file in files where file.lastPathComponent.hasPrefix(owner) && !kept.contains(file.lastPathComponent) {
            try? FileManager.default.removeItem(at: file)
        }
    }

    private func prepare() throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        #if os(iOS) || os(macOS)
        // the files it describes are not in a backup either
        var url = root
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try url.setResourceValues(values)
        #endif
    }

    private func file(_ id: String, account: DownloadAccount) -> URL {
        root.appending(path: "\(Self.prefix(account))\(Self.hash(id)).json")
    }

    private static func prefix(_ account: DownloadAccount) -> String {
        "\(hash("\(account.server.absoluteString)|\(account.userID)"))-"
    }

    private static func hash(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
    }
}
