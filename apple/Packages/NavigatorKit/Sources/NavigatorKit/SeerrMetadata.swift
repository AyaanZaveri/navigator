import Foundation
import Synchronization

/// TMDB's titles, text and artwork through a connected Seerr server. Seerr
/// reads TMDB with its own access and answers with the same data under
/// camelCase names, so `TMDBClient` asks here when there is no TMDB token and
/// reads the answer as if TMDB had sent it. From `lib/server/seerr/metadata.ts`.
struct SeerrMetadata: Sendable {
    let session: SeerrSession
    let client: SeerrClient

    /// What to ask Seerr for one TMDB path, and how to turn its answer into TMDB's.
    struct Route: Sendable {
        let path: String
        var query: [String: String] = [:]
        var shape: @Sendable (ProviderJSON) -> ProviderJSON = { $0 }
    }

    func json(_ path: String, _ query: [String: String], timeout: TimeInterval) async throws -> ProviderJSON {
        // seerr has no image lists and no charts, so those fail here without a request
        guard let route = Self.route(path, query) else { throw CatalogError.unavailable }
        guard !Self.isResting(session.server) else { throw CatalogError.unavailable }
        do {
            let body = try await client.read(session, path: route.path, query: route.query, timeout: timeout)
            return route.shape(Self.tmdb(body))
        } catch CatalogError.unavailable {
            Self.resting.withLock { $0[session.server] = .now + .seconds(30) }
            throw CatalogError.unavailable
        }
    }

    /// Servers that did not answer, and until when to leave them alone. One
    /// title makes several requests, and a home server that is asleep would
    /// hold each of them for the whole timeout.
    private static let resting = Mutex<[String: ContinuousClock.Instant]>([:])

    private static func isResting(_ server: String) -> Bool {
        resting.withLock { $0[server].map { $0 > .now } ?? false }
    }

    /// The routes hold only parameters in Seerr's API file, because Seerr answers 400 to any other.
    static func route(_ path: String, _ query: [String: String]) -> Route? {
        let language = query["language"].map { ["language": $0] } ?? [:]
        let parts = path.split(separator: "/").map(String.init)
        switch (parts.first, parts.count) {
        case ("find", 2):
            return Route(path: "search", query: ["query": "imdb:\(parts[1])"]) { page in
                ProviderJSON(object: ["movie_results": page.rows("results", type: "movie"), "tv_results": page.rows("results", type: "tv")])
            }
        case ("search", 2):
            // "imdb:" and similar prefixes are lookups in seerr, not words to search for
            let words = (query["query"] ?? "").replacing(/\b(imdb|tmdb|tvdb|year):/.ignoresCase()) { "\($0.output.1) " }
            return Route(path: "search", query: language.merging(["query": words, "page": query["page"] ?? "1"]) { $1 }) { page in
                parts[1] == "multi" ? page : page.replacing(["results": page.rows("results", type: parts[1])])
            }
        case ("trending", 3):
            return Route(path: "discover/trending", query: language) { page in
                page.replacing(["results": page.rows("results", type: parts[1])])
            }
        case ("movie", 2), ("tv", 2), ("movie", 3), ("tv", 3):
            guard Int(parts[1]) != nil else { return nil }
            let details = "\(parts[0])/\(parts[1])"
            switch parts.count == 3 ? parts[2] : nil {
            case nil: return Route(path: details, query: language)
            case "recommendations": return Route(path: path, query: language)
            // seerr keeps the full cast in the title's details
            case "aggregate_credits": return Route(path: details, query: language) { title in
                title["credits"]?.replacing(["id": title["id"]]) ?? title
            }
            default: return nil
            }
        case ("tv", 4) where parts[2] == "season", ("collection", 2):
            return Route(path: path, query: language)
        default:
            return nil
        }
    }

    /// Seerr's names for fields that are more than TMDB's in camelCase.
    private static let renamed = ["collection": "belongs_to_collection", "releases": "release_dates"]
    /// Seerr's own additions, which are large and never read as metadata.
    private static let dropped: Set<String> = ["mediaInfo", "relatedVideos", "watchProviders", "keywords"]

    static func tmdb(_ value: ProviderJSON) -> ProviderJSON {
        if let object = value.object {
            var fields: [String: ProviderJSON] = [:]
            for (key, field) in object where !dropped.contains(key) {
                let name = renamed[key] ?? key.replacing(/[A-Z]/) { "_\($0.output.lowercased())" }
                // tmdb sends the file path alone, and seerr sends a full address for an episode's still
                fields[name] = name == "still_path" ? filePath(field) : tmdb(field)
            }
            return ProviderJSON(object: fields)
        }
        if let array = value.array { return ProviderJSON(array: array.map(tmdb)) }
        return value
    }

    private static func filePath(_ value: ProviderJSON) -> ProviderJSON {
        guard let text = value.text, let name = text.split(separator: "/").last else { return value }
        return ProviderJSON(string: "/\(name)")
    }
}

private extension ProviderJSON {
    init(object: [String: ProviderJSON]? = nil, array: [ProviderJSON]? = nil, string: String? = nil) {
        self.init(object: object, array: array, string: string, number: nil, boolean: nil, isNull: false)
    }

    func replacing(_ fields: [String: ProviderJSON?]) -> ProviderJSON {
        ProviderJSON(object: (object ?? [:]).merging(fields.compactMapValues { $0 }) { $1 })
    }

    func rows(_ key: String, type: String) -> ProviderJSON {
        ProviderJSON(array: (self[key]?.rows ?? []).filter { $0["media_type"]?.text == type })
    }
}
