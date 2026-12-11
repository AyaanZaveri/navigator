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

/// What a person's own words say, read by code. The small model drops an
/// episode code such as "s06e01" and calls playTitle for a question, so
/// these checks run on the request itself.
public enum AskRequest {
    /// The season and episode a request names: "s06e01", "S6 E1", "6x01",
    /// "season 6 episode 1" or "episode 1 of season 6".
    public static func episode(in text: String) -> EpisodeCoordinates? {
        let text = text.lowercased()
        let patterns: [Regex<(Substring, Substring, Substring)>] = [
            /\bs(\d{1,2})\s*[ .\-]?\s*e(\d{1,3})\b/,
            /\b(\d{1,2})x(\d{1,3})\b/,
            /\bseason\s*(\d{1,2})\W+(?:episode|ep\.?|e)\s*(\d{1,3})\b/,
        ]
        for pattern in patterns {
            if let match = text.firstMatch(of: pattern), let season = Int(match.1), let episode = Int(match.2) {
                return EpisodeCoordinates(season: season, episode: episode)
            }
        }
        // the episode first, then its season
        if let match = text.firstMatch(of: /\b(?:episode|ep\.?)\s*(\d{1,3})\s+(?:of|in|from)\s+season\s*(\d{1,2})\b/),
           let episode = Int(match.1), let season = Int(match.2) {
            return EpisodeCoordinates(season: season, episode: episode)
        }
        return nil
    }

    /// An episode named inside a show: "play the fly from breaking bad"
    /// gives ("the fly", "breaking bad"). The model reads "the fly" as a
    /// title and plays the 1986 film, so the app tries this reading first.
    /// It is only a guess: "the lord of the rings" splits too, so the
    /// caller keeps it only when the show really has that episode.
    public static func episodeAndShow(in text: String) -> (episode: String, show: String)? {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let match = text.wholeMatch(of: /(?i)(?:please\s+)?(?:can you\s+)?(?:play|watch|put on|start|resume|rewatch)\s+(?:the\s+episode\s+)?(.+?)\s+(?:from|of|in|on)\s+(.+?)[\s?.!]*/) else { return nil }
        let episode = String(match.1).trimmingCharacters(in: CharacterSet(charactersIn: "\"'“”‘’ "))
        let show = String(match.2)
        // numbers are the episode code's job: "episode 3 of severance"
        guard !episode.isEmpty, !show.isEmpty, episode.firstMatch(of: /\d/) == nil,
              episode.lowercased().firstMatch(of: /\b(?:episode|season|first|second|third|last|next|latest)\b/) == nil else { return nil }
        return (episode, show)
    }

    /// The show a play request ends with: "play episode 3 of severance"
    /// gives "severance". The last "of", "from" or "in" decides.
    public static func trailingShow(in text: String) -> String? {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let match = text.wholeMatch(of: /(?i)(?:.*\b)?(?:play|watch|put on|start|resume|rewatch)\b.*\s(?:of|from|in)\s+(.+?)[\s?.!]*/) else { return nil }
        let show = String(match.1).trimmingCharacters(in: CharacterSet(charactersIn: "\"'“”‘’ "))
        return show.isEmpty ? nil : show
    }

    /// True when the request asks to start something, not only to know
    /// about it. "Who plays Jake" asks a question; "play it" does not.
    public static func asksToPlay(_ text: String) -> Bool {
        text.lowercased().contains(/\b(?:play|watch|start|put on|resume|continue|rewatch|stream|queue up)\b/)
    }
}

/// What a title request resolved to.
public enum AskTitleMatcher {
    /// Picks the title a request means from search results in the search
    /// engine's order. It always picks one, as the web does: a question
    /// back would stop "play severance" for a choice nobody asked for.
    ///
    /// - An exact name match wins over the engine's first result, so "Dune"
    ///   is never "Dune: Part Two".
    /// - Among several exact matches, a real release (artwork and a year)
    ///   beats a stub, a library title beats one the server lacks (with
    ///   `preferLibrary`), and a higher rating beats a lower one: "Severance"
    ///   is the 2022 show, not the 2006 film.
    /// - With no exact match, the engine's first result wins. Search engines
    ///   already rank typos ("intersteller") to the right title.
    public static func match(_ query: AskTitleQuery, in results: [CatalogEntry], preferLibrary: Bool = false) -> CatalogEntry? {
        let tied = contenders(query, in: results, preferLibrary: preferLibrary)
        // a stable pick: equal ratings keep the engine's order
        return tied.enumerated().max { lhs, rhs in
            let (l, r) = (lhs.element.title.imdbRating ?? 0, rhs.element.title.imdbRating ?? 0)
            return l == r ? lhs.offset > rhs.offset : l < r
        }?.element
    }

    /// The titles `match` decides between by rating, in the engine's order.
    /// Search results carry no rating, so with more than one the caller
    /// loads their details first.
    public static func contenders(_ query: AskTitleQuery, in results: [CatalogEntry], preferLibrary: Bool = false) -> [CatalogEntry] {
        var pool = results
        if let year = query.year {
            let exactYear = results.filter { $0.title.year == year }
            // providers disagree by a year for late december releases
            pool = exactYear.isEmpty ? results.filter { abs(($0.title.year ?? .min / 2) - year) <= 1 } : exactYear
        }
        guard let first = pool.first else { return [] }

        let key = normalized(query.name)
        let exact = unique(pool.filter { normalized($0.title.name) == key }) { $0.id }
        guard !exact.isEmpty else { return [first] }

        // obscure shorts and stubs share famous names
        let real = exact.filter { $0.title.year != nil && ($0.title.poster != nil || $0.title.backdrop != nil) }
        var candidates = real.isEmpty ? exact : real
        if preferLibrary {
            // titles the server has are the ones that can play
            let owned = candidates.filter { $0.libraryItemID != nil }
            if !owned.isEmpty { candidates = owned }
        }
        return candidates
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

    /// One episode's facts from the provider: its name, air date, length
    /// and plot.
    public static func episodeSheet(show: CatalogTitle, episode: CatalogEpisode) -> String {
        episodeSheet(show: show.name, at: episode.coordinates, name: episode.name,
                     aired: episode.releaseDate.map { String($0.prefix(10)) }, length: episode.runtimeLabel,
                     rating: episode.imdbRating, plot: episode.overview)
    }

    /// One episode's facts from the library, as the person's own files
    /// name it. A two-part file covers its whole range.
    public static func episodeSheet(show: String, episode: SeriesEpisode) -> String {
        let minutes = episode.durationSeconds > 0 ? Int((episode.durationSeconds / 60).rounded()) : episode.item.runtimeMinutes
        return episodeSheet(show: show, at: episode.coordinates, name: episode.item.name,
                            aired: episode.releaseDate.map { $0.formatted(.iso8601.year().month().day()) },
                            length: minutes.map { "\($0) min" }, rating: nil, plot: episode.item.overview)
    }

    private static func episodeSheet(show: String, at: EpisodeCoordinates, name: String, aired: String?,
                                     length: String?, rating: Double?, plot: String?) -> String {
        var lines = ["Show: \(show)", "Episode: season \(at.season), episode \(at.episode)", "Episode title: \(name)"]
        if let aired, !aired.isEmpty { lines.append("First aired: \(aired)") }
        if let runtime = TitleFormat.runtime(length) { lines.append("Length: \(runtime.text)") }
        if let rating { lines.append("IMDb rating: \(String(format: "%.1f", rating))/10") }
        if let plot = plot?.trimmingCharacters(in: .whitespacesAndNewlines), !plot.isEmpty {
            lines.append("Plot: \(plot.count > 360 ? String(plot.prefix(360)) + "…" : plot)")
        }
        return lines.joined(separator: "\n")
    }

    /// How a choice reads in a list: "Dune (2021 movie)".
    public static func choiceLabel(_ title: CatalogTitle) -> String {
        let kind = title.kind == .movie ? "movie" : "show"
        return title.year.map { "\(title.name) (\($0) \(kind))" } ?? "\(title.name) (\(kind))"
    }
}
