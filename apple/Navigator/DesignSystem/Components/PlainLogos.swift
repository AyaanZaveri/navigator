import Foundation
import NavigatorKit

/// The title a logo belongs to, so light mode can look for a plain version.
struct PlainLogoTitle: Hashable, Sendable {
    let kind: CatalogKind
    let imdbID: String
    var tmdbID: Int?

    init?(kind: CatalogKind, imdbID: String?, tmdbID: Int? = nil) {
        guard let imdbID, imdbID.hasPrefix("tt") else { return nil }
        self.kind = kind
        self.imdbID = imdbID
        self.tmdbID = tmdbID
    }

    var key: String { "\(kind.rawValue):\(imdbID)" }
}

/// Finds a one-color version of a title's logo on TMDB, for light mode.
///
/// A colored logo (gold, red, a gradient) loses its highlights on the white
/// wash, and each one would need its own fix. Most titles also have an all
/// white or all black logo on TMDB. Light mode draws that one instead, in
/// near-black ink, so every logo in the carousel reads the same way.
///
/// - One TMDB request lists a title's logos, best voted first.
/// - Up to `checkLimit` small thumbnails are measured, in that order. The
///   first plain one wins.
/// - The answer, found or not, is kept per title in memory and on the device,
///   so each title is looked up once. A failed request is not kept.
/// - Without a TMDB token, nothing is looked up.
@MainActor
final class PlainLogos {
    static let shared = PlainLogos()

    /// Thumbnails measured per title. The plain logo is usually in the top
    /// few votes, and each check is one small PNG.
    static let checkLimit = 6
    private static let storeKey = "plain-logos.v1"
    private static let storeLimit = 600

    /// A stored answer: a TMDB file path, or "" for "this title has none".
    private var answers: [String: String]
    private var inFlight: [String: Task<URL?, Never>] = [:]
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        answers = defaults.dictionary(forKey: Self.storeKey) as? [String: String] ?? [:]
    }

    /// The plain logo already found for a title, without a request.
    func cached(_ title: PlainLogoTitle) -> URL? {
        answers[title.key].flatMap(Self.displayURL)
    }

    /// True when the title was looked up before, found or not.
    func isKnown(_ title: PlainLogoTitle) -> Bool {
        answers[title.key] != nil
    }

    /// The title's plain logo, or nil when it has none or TMDB is not set up.
    func url(for title: PlainLogoTitle, token: String?) async -> URL? {
        if let answer = answers[title.key] { return Self.displayURL(answer) }
        guard let token else { return nil }
        if let task = inFlight[title.key] { return await task.value }
        let task = Task { await self.find(title, token: token) }
        inFlight[title.key] = task
        let url = await task.value
        inFlight[title.key] = nil
        return url
    }

    /// Finds the plain logos of titles about to show, in order, so each one
    /// draws on its first view instead of swapping in. Only colored logos are
    /// looked up.
    func prefetch(_ titles: [(title: PlainLogoTitle, logo: URL?)], token: String?) async {
        guard token != nil else { return }
        for (title, logo) in titles {
            guard !Task.isCancelled else { return }
            guard let logo, !isKnown(title) || cached(title) != nil else { continue }
            let analysis = await ImagePipeline.shared.wordmark(for: logo)
            guard case .tone = Wordmark.treatment(analysis, light: true),
                  let url = await url(for: title, token: token) else { continue }
            // Downloads, decodes and measures it.
            _ = await ImagePipeline.shared.wordmark(for: url)
        }
    }

    private func find(_ title: PlainLogoTitle, token: String) async -> URL? {
        let client = TMDBClient(token: token)
        guard let paths = try? await client.logoPaths(kind: title.kind, imdbID: title.imdbID, tmdbID: title.tmdbID) else { return nil }
        var checked = 0
        for path in paths where checked < Self.checkLimit {
            guard let thumbnail = TMDBClient.imageURL(path: path, size: "w185") else { continue }
            checked += 1
            guard let analysis = await ImagePipeline.shared.wordmark(for: thumbnail) else { continue }
            if Wordmark.isPlain(analysis) {
                remember(path, for: title)
                return Self.displayURL(path)
            }
        }
        remember("", for: title)
        return nil
    }

    private func remember(_ answer: String, for title: PlainLogoTitle) {
        if answers.count >= Self.storeLimit { answers.removeAll() }
        answers[title.key] = answer
        defaults.set(answers, forKey: Self.storeKey)
    }

    private static func displayURL(_ path: String) -> URL? {
        path.isEmpty ? nil : TMDBClient.imageURL(path: path, size: "w500")
    }
}
