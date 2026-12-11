import Foundation

// Ask Navigator's deterministic half. The on-device model only pulls out
// what a person said (a title, a year, an episode). This code finds the
// title, decides when a name is ambiguous and formats facts, because the
// small model gets those wrong (see apple/Evals/AskNavigatorOnDevice).

/// A title as a person named it, with the year they gave, if any.
public struct AskTitleQuery: Hashable, Sendable {
    public var name: String
    public var year: Int?

    public init(name: String, year: Int? = nil) {
        self.name = name
        self.year = year
    }

    /// Reads a trailing year in the name as the year: "The Batman 2022" and
    /// "Dune (1984)". A number that cannot be a release year stays in the
    /// name, so "Blade Runner 2049" keeps its title.
    public static func parse(_ raw: String, year: Int? = nil, now: Date = .now) -> AskTitleQuery {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        // a year after next year is a title number, not a release year
        let latest = Calendar(identifier: .gregorian).component(.year, from: now) + 1
        guard year == nil,
              let match = name.wholeMatch(of: /(?s)(.+?)[\s,]*\(?((?:18|19|20)\d\d)\)?/),
              let found = Int(match.2), (1880...latest).contains(found) else {
            return AskTitleQuery(name: name, year: year)
        }
        return AskTitleQuery(name: String(match.1), year: found)
    }
}

/// What a title request resolved to.
public enum AskTitleMatch: Equatable, Sendable {
    /// One title.
    case found(CatalogEntry)
    /// Several real titles share the name. The person picks one.
    case choose([CatalogEntry])
    /// Nothing matched.
    case missing
}

public enum AskTitleMatcher {
    /// The most choices offered for an ambiguous name.
    public static let choiceLimit = 4

    /// Picks the title a request means from search results in the search
    /// engine's order.
    ///
    /// - An exact name match wins over the engine's first result, so "Dune"
    ///   is never "Dune: Part Two".
    /// - Several exact matches are ambiguous, unless only one is a real
    ///   release (artwork and a year) or, with `preferLibrary`, only one is
    ///   in the library.
    /// - With no exact match, the engine's first result wins. Search engines
    ///   already rank typos ("intersteller") to the right title.
    public static func match(_ query: AskTitleQuery, in results: [CatalogEntry], preferLibrary: Bool = false) -> AskTitleMatch {
        var pool = results
        if let year = query.year {
            let exactYear = results.filter { $0.title.year == year }
            // providers disagree by a year for late december releases
            pool = exactYear.isEmpty ? results.filter { abs(($0.title.year ?? .min / 2) - year) <= 1 } : exactYear
        }
        guard let first = pool.first else { return .missing }

        let key = normalized(query.name)
        var exact = pool.filter { normalized($0.title.name) == key }
        guard !exact.isEmpty else { return .found(first) }
        exact = unique(exact) { $0.id }
        if exact.count == 1 { return .found(exact[0]) }

        // obscure shorts and stubs share famous names; count only releases
        // with art and a year as real choices
        let real = exact.filter { $0.title.year != nil && ($0.title.poster != nil || $0.title.backdrop != nil) }
        let candidates = real.isEmpty ? exact : real
        if candidates.count == 1 { return .found(candidates[0]) }
        if preferLibrary {
            let owned = candidates.filter { $0.libraryItemID != nil }
            if owned.count == 1 { return .found(owned[0]) }
        }
        // titles the server has come first: they are the ones that can play
        let ordered = candidates.filter { $0.libraryItemID != nil } + candidates.filter { $0.libraryItemID == nil }
        return .choose(Array(ordered.prefix(choiceLimit)))
    }

    /// Compares names the way people say them: case, accents, punctuation,
    /// "&" and a leading "the" do not matter.
    public static func normalized(_ name: String) -> String {
        var text = name.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
        text = text.replacingOccurrences(of: "&", with: " and ")
        let words = text.split { !$0.isLetter && !$0.isNumber }
        let trimmed = words.first == "the" && words.count > 1 ? words.dropFirst() : words[...]
        return trimmed.joined(separator: " ")
    }
}

public enum AskEpisodeMatcher {
    /// The episode whose name matches `name`: an exact name first, then a
    /// name that contains the words, then a close spelling.
    public static func match<Episode>(_ name: String, in episodes: [Episode], title: (Episode) -> String) -> Episode? {
        let key = AskTitleMatcher.normalized(name)
        guard !key.isEmpty else { return nil }
        let names = episodes.map { AskTitleMatcher.normalized(title($0)) }
        if let index = names.firstIndex(of: key) { return episodes[index] }
        if let index = names.firstIndex(where: { $0.contains(key) || (!$0.isEmpty && key.contains($0)) }) { return episodes[index] }
        // one typo per five letters, as "ozymandius" for "ozymandias"
        let scored = names.enumerated().map { ($0.offset, editDistance($0.element, key)) }
        guard let best = scored.min(by: { $0.1 < $1.1 }), best.1 <= max(1, key.count / 5) else { return nil }
        return episodes[best.0]
    }

    static func editDistance(_ lhs: String, _ rhs: String) -> Int {
        let a = Array(lhs), b = Array(rhs)
        guard !a.isEmpty else { return b.count }
        guard !b.isEmpty else { return a.count }
        var previous = Array(0...b.count)
        for i in 1...a.count {
            var current = [i] + Array(repeating: 0, count: b.count)
            for j in 1...b.count {
                current[j] = Swift.min(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1))
            }
            previous = current
        }
        return previous[b.count]
    }
}

public enum AskTitleFacts {
    /// A short, plain fact sheet the model answers from. Runtimes are
    /// already in hours and minutes: the model miscounts minutes.
    public static func sheet(_ title: CatalogTitle) -> String {
        var lines = ["Title: \(title.name)", "Type: \(title.kind == .movie ? "movie" : "TV show")"]
        if let year = title.year { lines.append("Year: \(title.releaseInfo ?? String(year))") }
        if let runtime = TitleFormat.runtime(title.runtimeLabel) {
            lines.append("\(title.kind == .movie ? "Runtime" : "Episode length"): \(runtime.text)")
        }
        if let certification = title.certification { lines.append("Age rating: \(certification)") }
        if let rating = title.imdbRatingLabel { lines.append("IMDb rating: \(rating)/10") }
        if let genres = title.genres, !genres.isEmpty { lines.append("Genres: \(genres.prefix(4).joined(separator: ", "))") }
        let people = title.people ?? []
        for credit in ["Creator", "Director", "Writer"] {
            let names = people.filter { $0.credit == credit }.map(\.name)
            if !names.isEmpty { lines.append("\(credit)s: \(unique(names) { $0 }.prefix(3).joined(separator: ", "))") }
        }
        let cast = people.filter { $0.credit == "Actor" }.map { person in
            person.role.map { "\(person.name) as \($0)" } ?? person.name
        }
        let castNames = cast.isEmpty ? (title.castNames ?? []) : cast
        if !castNames.isEmpty { lines.append("Cast: \(castNames.prefix(6).joined(separator: ", "))") }
        if let seasons = title.seasons?.filter({ $0.number > 0 }), !seasons.isEmpty { lines.append("Seasons: \(seasons.count)") }
        if let overview = title.overview?.trimmingCharacters(in: .whitespacesAndNewlines), !overview.isEmpty {
            // the whole plot can crowd an 8k context over a few turns
            lines.append("Plot: \(overview.count > 360 ? String(overview.prefix(360)) + "…" : overview)")
        }
        return lines.joined(separator: "\n")
    }

    /// How a choice reads in a list: "Dune (2021 movie)".
    public static func choiceLabel(_ title: CatalogTitle) -> String {
        let kind = title.kind == .movie ? "movie" : "show"
        return title.year.map { "\(title.name) (\($0) \(kind))" } ?? "\(title.name) (\(kind))"
    }
}
