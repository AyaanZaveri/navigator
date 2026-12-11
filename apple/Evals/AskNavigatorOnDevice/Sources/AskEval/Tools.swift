import Foundation
import FoundationModels

struct Call: Sendable, CustomStringConvertible {
    let tool: String
    let args: [String: String]
    var description: String {
        "\(tool)(" + args.sorted { $0.key < $1.key }.map { "\($0.key)=\($0.value)" }.joined(separator: ", ") + ")"
    }
}

final class Recorder: @unchecked Sendable {
    static let shared = Recorder()
    private let lock = NSLock()
    private var _calls: [Call] = []
    func record(_ tool: String, _ args: [String: String?]) {
        lock.withLock { _calls.append(Call(tool: tool, args: args.compactMapValues { $0 })) }
    }
    func reset() { lock.withLock { _calls = [] } }
    var calls: [Call] { lock.withLock { _calls } }
}

func json(_ value: Any) -> String {
    let data = try! JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
    return String(decoding: data, as: UTF8.self)
}

func brief(_ t: Title) -> [String: Any] { ["id": t.id, "title": t.name, "type": t.type, "year": t.year] }

struct SearchMedia: Tool {
    let name = "searchMedia"
    let description = "Find movies or shows by title. Returns ids."
    @Generable struct Arguments {
        @Guide(description: "Title to search for, without the year") var query: String
        @Guide(description: "movie, series or any", .anyOf(["movie", "series", "any"])) var mediaType: String
        @Guide(description: "Release year if the user gave one") var year: Int?
    }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["query": a.query, "mediaType": a.mediaType, "year": a.year.map(String.init)])
        let hits = Catalog.titles.filter { t in
            Catalog.matches(a.query, t.name)
                && (a.mediaType == "any" || a.mediaType == t.type)
                && (a.year == nil || a.year == t.year)
        }
        return json(["results": hits.prefix(6).map(brief)])
    }
}

struct GetMediaDetails: Tool {
    let name = "getMediaDetails"
    let description = "Get director, cast, runtime, year, rating and plot for a title id."
    @Generable struct Arguments {
        @Guide(description: "A title id such as movie:123 or series:456") var id: String
    }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["id": a.id])
        guard let t = Catalog.title(a.id) else { return json(["error": "Unknown id. Use searchMedia first."]) }
        return json(["id": t.id, "title": t.name, "type": t.type, "year": t.year, "runtimeMinutes": t.runtime ?? 0,
                     "directors": t.directors, "cast": t.cast, "rating": t.rating, "overview": t.overview])
    }
}

struct SearchPeople: Tool {
    let name = "searchPeople"
    let description = "Find an actor or director by name. Returns person ids."
    @Generable struct Arguments { var name: String }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["name": a.name])
        let hits = Catalog.people.filter { p in
            Catalog.matches(a.name, p.name) || p.name.lowercased().split(separator: " ").contains { Catalog.normalized(String($0)) == Catalog.normalized(a.name) }
        }
        return json(["results": hits.map { ["id": $0.id, "name": $0.name, "knownFor": $0.knownFor] }])
    }
}

struct GetFilmography: Tool {
    let name = "getFilmography"
    let description = "List a person's movie and show credits, newest first."
    @Generable struct Arguments {
        @Guide(description: "A person id such as person:123") var personId: String
        @Guide(.anyOf(["acting", "directing"])) var role: String
    }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["personId": a.personId, "role": a.role])
        guard let p = Catalog.people.first(where: { $0.id == a.personId }) else { return json(["error": "Unknown person id. Use searchPeople first."]) }
        let ids = a.role == "directing" ? p.directed : p.acted
        let credits = ids.compactMap(Catalog.title).sorted { $0.year > $1.year }
        return json(["person": p.name, "credits": credits.map(brief)])
    }
}

struct FindEpisode: Tool {
    let name = "findEpisode"
    let description = "Find an episode of a show by its episode title, or list a season's episodes."
    @Generable struct Arguments {
        @Guide(description: "A series id such as series:123") var seriesId: String
        @Guide(description: "Episode title to look for, if the user named one") var titleQuery: String?
        var season: Int?
    }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["seriesId": a.seriesId, "titleQuery": a.titleQuery, "season": a.season.map(String.init)])
        let hits = Catalog.episodes.filter { e in
            e.seriesId == a.seriesId && (a.season == nil || a.season == e.season)
                && (a.titleQuery == nil || Catalog.matches(a.titleQuery!, e.title))
        }
        return json(["episodes": hits.map { ["seriesId": $0.seriesId, "season": $0.season, "episode": $0.number, "title": $0.title] }])
    }
}

struct PlayMedia: Tool {
    let name = "playMedia"
    let description = "Start playback. For a show without an episode, use mediaType series and the player resumes it."
    @Generable struct Arguments {
        @Guide(description: "A title id returned by a tool or given in context") var id: String
        @Guide(.anyOf(["movie", "series", "episode"])) var mediaType: String
        var season: Int?
        var episode: Int?
    }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["id": a.id, "mediaType": a.mediaType, "season": a.season.map(String.init), "episode": a.episode.map(String.init)])
        guard let t = Catalog.title(a.id) else { return json(["success": false, "error": "Unknown id"]) }
        return json(["success": true, "started": t.name])
    }
}

struct OpenTitle: Tool {
    let name = "openTitle"
    let description = "Open a title's page without playing it."
    @Generable struct Arguments { var id: String }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["id": a.id])
        return json(["success": Catalog.title(a.id) != nil])
    }
}

struct OpenPerson: Tool {
    let name = "openPerson"
    let description = "Open a person's profile page."
    @Generable struct Arguments { var personId: String }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["personId": a.personId])
        return json(["success": Catalog.people.contains { $0.id == a.personId }])
    }
}

struct PresentResults: Tool {
    let name = "presentResults"
    let description = "Show a list of titles as cards. Use for recommendations and filmography lists."
    @Generable struct Arguments {
        @Guide(description: "Title ids from earlier tool results, in display order") var ids: [String]
        var heading: String?
    }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["ids": a.ids.joined(separator: "|"), "heading": a.heading])
        return json(["success": true, "shown": a.ids.count])
    }
}

struct SeekToScene: Tool {
    let name = "seekToScene"
    let description = "Play from the moment that matches a described scene, using subtitles. Omit mediaQuery to seek in the video that is playing now."
    @Generable struct Arguments {
        @Guide(description: "Title to open, only if the user named one") var mediaQuery: String?
        @Guide(description: "The scene the user described") var sceneDescription: String
    }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["mediaQuery": a.mediaQuery, "sceneDescription": a.sceneDescription])
        return json(["success": true, "seekedTo": "00:41:12"])
    }
}

struct ExplainScene: Tool {
    let name = "explainScene"
    let description = "Explain what is happening at the current moment of the video that is playing, without spoilers."
    @Generable struct Arguments { var question: String }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["question": a.question])
        return json(["subtitlesNearNow": ["WALT: I need to get the fly.", "JESSE: Mr. White, it's just a fly.", "WALT: It's a contaminant."]])
    }
}

struct SetTheme: Tool {
    let name = "setTheme"
    let description = "Change the app appearance."
    @Generable struct Arguments { @Guide(.anyOf(["light", "dark", "system"])) var mode: String }
    func call(arguments a: Arguments) async throws -> String {
        Recorder.shared.record(name, ["mode": a.mode])
        return json(["success": true])
    }
}

let allTools: [any Tool] = [
    SearchMedia(), GetMediaDetails(), SearchPeople(), GetFilmography(), FindEpisode(),
    PlayMedia(), OpenTitle(), OpenPerson(), PresentResults(), SeekToScene(), ExplainScene(), SetTheme(),
]
