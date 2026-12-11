import Foundation
import FoundationModels

// v2: coarse intent tools. the model only extracts what the user said;
// swift code resolves titles, detects ambiguity and formats numbers.

final class ScreenContext: @unchecked Sendable {
    static let shared = ScreenContext()
    var viewedId: String?
    var playingId: String?
}

func formatRuntime(_ m: Int) -> String {
    let h = m / 60, r = m % 60
    return h == 0 ? "\(r)m" : (r == 0 ? "\(h)h" : "\(h)h \(r)m")
}

enum Resolution { case found(Title), choose([Title]), missing }

func resolve(_ rawName: String?, year rawYear: Int?) -> Resolution {
    Recorder.shared.record("~args", ["title": rawName, "year": rawYear.map(String.init)])
    // a trailing year in the title is a year filter, as a metadata search would read it
    var name = rawName, year = rawYear
    if let n = name, !Catalog.titles.contains(where: { Catalog.normalized($0.name) == Catalog.normalized(n) }),
       let m = n.firstMatch(of: /^(.*?)\s*\(?((?:19|20)\d\d)\)?$/), !m.output.1.isEmpty {
        name = String(m.output.1); year = year ?? Int(m.output.2)
    }
    guard let name, !name.isEmpty else {
        if let id = ScreenContext.shared.viewedId ?? ScreenContext.shared.playingId, let t = Catalog.title(id) { return .found(t) }
        return .missing
    }
    var hits = Catalog.titles.filter { Catalog.matches(name, $0.name) && (year == nil || $0.year == year) }
    // prefer exact names, so "blade runner" does not collide with "blade runner 2049"
    let exact = hits.filter { Catalog.normalized($0.name) == Catalog.normalized(name) }
    if !exact.isEmpty { hits = exact }
    if hits.count == 1 { return .found(hits[0]) }
    if hits.isEmpty { return .missing }
    return .choose(hits)
}

func choiceReply(_ ts: [Title]) -> String {
    json(["status": "needsChoice", "instruction": "Do nothing yet. Ask the user which one they mean, listing each year.",
          "options": ts.map { ["title": $0.name, "year": $0.year, "about": $0.overview] }])
}

struct PlayTitle: Tool {
    let name = "playTitle"
    let description = "Play a movie or show, or a specific episode. Use when the user says play, watch or start."
    @Generable struct Arguments {
        @Guide(description: "Title as the user said it. Leave empty for the title on screen.") var title: String?
        @Guide(description: "Release year, only if the user gave one") var year: Int?
        var season: Int?
        var episode: Int?
        @Guide(description: "Episode name, only if the user named one") var episodeTitle: String?
    }
    func call(arguments a: Arguments) async throws -> String {
        switch resolve(a.title, year: a.year) {
        case .missing: return json(["status": "notFound"])
        case .choose(let ts): return choiceReply(ts)
        case .found(let t):
            var season = a.season, episode = a.episode
            if let q = a.episodeTitle, t.type == "series" {
                guard let e = Catalog.episodes.first(where: { $0.seriesId == t.id && Catalog.matches(q, $0.title) }) else { return json(["status": "episodeNotFound"]) }
                season = e.season; episode = e.number
            }
            if t.type == "series", season != nil, episode == nil { episode = 1 }
            if t.type == "series", episode != nil, season == nil { season = 1 }
            Recorder.shared.record("playMedia", ["id": t.id, "season": season.map(String.init), "episode": episode.map(String.init)])
            return json(["status": "playing", "title": t.name, "season": season ?? 0, "episode": episode ?? 0])
        }
    }
}

struct OpenTitlePage: Tool {
    let name = "openTitlePage"
    let description = "Open a title's details page without playing. Use only when the user says open, go to or show the page."
    @Generable struct Arguments {
        var title: String
        var year: Int?
    }
    func call(arguments a: Arguments) async throws -> String {
        switch resolve(a.title, year: a.year) {
        case .missing: return json(["status": "notFound"])
        case .choose(let ts): return choiceReply(ts)
        case .found(let t):
            Recorder.shared.record("openTitle", ["id": t.id])
            return json(["status": "opened", "title": t.name])
        }
    }
}

struct TitleFacts: Tool {
    let name = "titleFacts"
    let description = "Get director, cast, runtime, year, rating and plot of a title."
    @Generable struct Arguments {
        @Guide(description: "Title as the user said it. Leave empty for the title on screen.") var title: String?
        var year: Int?
    }
    func call(arguments a: Arguments) async throws -> String {
        switch resolve(a.title, year: a.year) {
        case .missing: return json(["status": "notFound"])
        case .choose(let ts): return choiceReply(ts)
        case .found(let t):
            Recorder.shared.record("getMediaDetails", ["id": t.id])
            return json(["title": t.name, "type": t.type, "year": t.year, "runtime": t.runtime.map(formatRuntime) ?? "",
                         "directors": t.directors, "cast": t.cast, "rating": t.rating, "overview": t.overview])
        }
    }
}

struct PersonCredits: Tool {
    let name = "personCredits"
    let description = "Show a person's movies and shows as cards, newest first. The cards are shown for you, so do not list them again."
    @Generable struct Arguments {
        var personName: String
        @Guide(.anyOf(["acting", "directing"])) var role: String
    }
    func call(arguments a: Arguments) async throws -> String {
        guard let p = Catalog.people.first(where: { Catalog.matches(a.personName, $0.name) }) else { return json(["status": "notFound"]) }
        let ids = a.role == "directing" ? p.directed : p.acted
        let credits = ids.compactMap(Catalog.title).sorted { $0.year > $1.year }
        Recorder.shared.record("getFilmography", ["personId": p.id, "role": a.role])
        Recorder.shared.record("presentResults", ["ids": credits.map(\.id).joined(separator: "|")])
        return json(["status": "shownAsCards", "person": p.name, "credits": credits.map { ["title": $0.name, "year": $0.year] }])
    }
}

struct OpenPersonPage: Tool {
    let name = "openPersonPage"
    let description = "Open an actor's or director's profile page."
    @Generable struct Arguments { var personName: String }
    func call(arguments a: Arguments) async throws -> String {
        guard let p = Catalog.people.first(where: { Catalog.matches(a.personName, $0.name) }) else { return json(["status": "notFound"]) }
        Recorder.shared.record("openPerson", ["personId": p.id])
        return json(["status": "opened", "person": p.name])
    }
}

struct SeekToSceneV2: Tool {
    let name = "seekToScene"
    let description = "Jump to the moment that matches a described scene."
    @Generable struct Arguments {
        @Guide(description: "The movie or show the user named, such as Inception. Leave empty only when the user means the video playing now.") var title: String?
        @Guide(description: "The scene the user described") var sceneDescription: String
    }
    func call(arguments a: Arguments) async throws -> String {
        // naming the title that is already playing still means "seek in this video"
        var query = (a.title?.isEmpty ?? true) ? nil : a.title
        if let q = query, let id = ScreenContext.shared.playingId, let t = Catalog.title(id), Catalog.matches(q, t.name) { query = nil }
        Recorder.shared.record("seekToScene", ["mediaQuery": query, "sceneDescription": a.sceneDescription])
        return json(["status": "playingFrom", "time": "41:12"])
    }
}

let toolsV2: [any Tool] = [PlayTitle(), OpenTitlePage(), TitleFacts(), PersonCredits(), OpenPersonPage(), SeekToSceneV2(), ExplainScene(), SetTheme()]

let instructionsV2 = """
You are Navigator, the assistant inside a streaming app. Complete the request with one tool when possible, then reply in one short sentence.
- Pass titles and names exactly as the user said them. Swift code finds the right item.
- "this", "it" or "this show" means the title on screen: leave the title empty.
- Ask which one only when a tool returns needsChoice. Then do nothing else and list the years.
- Answer facts only from tool results.
- Describe only what the tools report as done.
"""
