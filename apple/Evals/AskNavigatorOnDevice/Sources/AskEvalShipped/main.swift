import Foundation
import FoundationModels
import NavigatorKit

// usage: AskEvalShipped new|old [runs] [case-name-filter]
// "new" runs the tools and rules the app ships; "old" runs the approach
// before them (Legacy.swift). one greedy run measures what ships; more
// runs sample, to see how steady each case is

struct Episode { let season, number: Int; let name: String; let plot: String }
struct Title {
    let name: String; let year: Int; let isShow: Bool; let inLibrary: Bool
    var facts: String
    var episodes: [Episode] = []
}

// a small library with the titles that tripped the model before, plus a
// movie that shares an episode's name
let catalog: [Title] = [
    Title(name: "Breaking Bad", year: 2008, isShow: true, inLibrary: true, facts: "Created by Vince Gilligan. Starring Bryan Cranston, Aaron Paul. 5 seasons.",
          episodes: [Episode(season: 1, number: 1, name: "Pilot", plot: "Walter White starts cooking meth."),
                     Episode(season: 3, number: 10, name: "Fly", plot: "Walt becomes obsessed with a fly in the lab."),
                     Episode(season: 5, number: 14, name: "Ozymandias", plot: "Everything falls apart for Walt.")]),
    Title(name: "The Fly", year: 1986, isShow: false, inLibrary: false, facts: "Directed by David Cronenberg. Starring Jeff Goldblum. 1h 36m."),
    Title(name: "Severance", year: 2022, isShow: true, inLibrary: true, facts: "Created by Dan Erickson. Starring Adam Scott. 2 seasons. First aired 2022.",
          episodes: [Episode(season: 1, number: 1, name: "Good News About Hell", plot: "Mark gets a new coworker."),
                     Episode(season: 1, number: 3, name: "In Perpetuity", plot: "Helly tries to quit."),
                     Episode(season: 2, number: 1, name: "Hello, Ms. Cobel", plot: "Mark returns to Lumon.")]),
    Title(name: "Brooklyn Nine-Nine", year: 2013, isShow: true, inLibrary: true, facts: "Created by Dan Goor, Michael Schur. Starring Andy Samberg. 8 seasons.",
          episodes: [Episode(season: 1, number: 1, name: "Pilot", plot: "Jake meets his new captain."),
                     Episode(season: 6, number: 1, name: "Honeymoon", plot: "Jake and Amy go on their honeymoon."),
                     Episode(season: 6, number: 2, name: "Hitchcock & Scully", plot: "An old case comes back.")]),
    Title(name: "The Lord of the Rings: The Fellowship of the Ring", year: 2001, isShow: false, inLibrary: true, facts: "Directed by Peter Jackson. Starring Elijah Wood. 2h 58m. Rated PG-13."),
    Title(name: "Interstellar", year: 2014, isShow: false, inLibrary: true, facts: "Directed by Christopher Nolan. Starring Matthew McConaughey. 2h 49m. Rated PG-13."),
    Title(name: "Dune: Part Two", year: 2024, isShow: false, inLibrary: true, facts: "Directed by Denis Villeneuve. Starring Timothée Chalamet, Zendaya. 2h 46m."),
    // newer than the model's training, as real libraries often are
    Title(name: "Pluribus", year: 2025, isShow: true, inLibrary: true, facts: "Created by Vince Gilligan. Starring Rhea Seehorn. 1 season."),
]

func key(_ s: String) -> String {
    var k = s.lowercased().filter { $0.isLetter || $0.isNumber }
    if k.hasPrefix("the"), k.count > 5 { k.removeFirst(3) }
    return k
}
func distance(_ a: String, _ b: String) -> Int {
    let a = Array(a), b = Array(b)
    var row = Array(0...b.count)
    for i in 1...max(a.count, 1) where !a.isEmpty {
        var prev = row[0]; row[0] = i
        for j in 1...max(b.count, 1) where !b.isEmpty {
            let cur = row[j]
            row[j] = min(row[j] + 1, row[j - 1] + 1, prev + (a[i - 1] == b[j - 1] ? 0 : 1))
            prev = cur
        }
    }
    return row[b.count]
}
// stands in for the catalog search, which forgives typos and finds a title
// from the start of its name
func search(_ raw: String) -> Title? {
    let q = key(raw)
    guard !q.isEmpty else { return nil }
    return catalog.first { key($0.name) == q }
        ?? catalog.first { key($0.name).hasPrefix(q) && q.count >= 6 }
        ?? catalog.min { distance(key($0.name), q) < distance(key($1.name), q) }.flatMap { distance(key($0.name), q) <= max(2, q.count / 5) ? $0 : nil }
}

enum Action: Equatable, CustomStringConvertible {
    case played(String, Int?, Int?)
    case facts(String, Int?, Int?)
    case opened(String)
    case appearance(String)
    var description: String {
        switch self {
        case let .played(t, s, e): "PLAY \(t)\(s.map { " S\($0)" } ?? "")\(e.map { " E\($0)" } ?? "")"
        case let .facts(t, s, e): "FACTS \(t)\(s.map { " S\($0)" } ?? "")\(e.map { " E\($0)" } ?? "")"
        case let .opened(t): "OPEN \(t)"
        case let .appearance(m): "THEME \(m)"
        }
    }
}

final class Mock: AskToolActions, @unchecked Sendable {
    var onScreen: Title?
    var actions: [Action] = []
    var log: [String] = []

    func episode(of show: Title, season: Int?, episode: Int?, name: String?) -> Episode? {
        AskEpisodeMatcher.pick(in: show.episodes, season: season, episode: episode, name: name, title: \.name,
                               at: { EpisodeCoordinates(season: $0.season, episode: $0.number)! }, last: \.number)
    }

    func play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?) async -> String {
        log.append("playTitle(title: \(title ?? "nil"), year: \(year.map(String.init) ?? "nil"), season: \(season.map(String.init) ?? "nil"), episode: \(episode.map(String.init) ?? "nil"), episodeTitle: \(episodeTitle ?? "nil"))")
        let show: Title
        if let title, !title.isEmpty, key(title) != key(onScreen?.name ?? "\u{0}") {
            guard let found = search(title) else { return AskToolReply.notFound(title) }
            show = found
        } else {
            guard let onScreen else { return AskToolReply.noTitle }
            show = onScreen
        }
        guard show.inLibrary else { return AskToolReply.notInLibrary(show.name) }
        let name = episodeTitle?.trimmingCharacters(in: .whitespaces)
        if show.isShow, season != nil || episode != nil || !(name ?? "").isEmpty {
            guard let found = self.episode(of: show, season: season, episode: episode, name: name) else {
                return AskToolReply.episodeNotFound(show.name, season: season, episode: episode, name: name)
            }
            actions.append(.played(show.name, found.season, found.number))
            return AskToolReply.playing("\(show.name) S\(found.season) E\(found.number) “\(found.name)”")
        }
        actions.append(.played(show.name, nil, nil))
        return AskToolReply.playing(show.name)
    }

    func open(title: String?, year: Int?) async -> String {
        log.append("openTitlePage(title: \(title ?? "nil"))")
        guard let title, let found = search(title) else { return AskToolReply.notFound(title ?? "") }
        actions.append(.opened(found.name))
        return AskToolReply.opened(found.name)
    }

    func facts(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?) async -> String {
        log.append("titleFacts(title: \(title ?? "nil"), season: \(season.map(String.init) ?? "nil"), episode: \(episode.map(String.init) ?? "nil"), episodeTitle: \(episodeTitle ?? "nil"))")
        let show: Title
        if let title, !title.isEmpty, key(title) != key(onScreen?.name ?? "\u{0}") {
            guard let found = search(title) else { return AskToolReply.notFound(title) }
            show = found
        } else {
            guard let onScreen else { return AskToolReply.noTitle }
            show = onScreen
        }
        let name = episodeTitle?.trimmingCharacters(in: .whitespaces)
        guard show.isShow, season != nil || episode != nil || !(name ?? "").isEmpty else {
            actions.append(.facts(show.name, nil, nil))
            // shows carry the app's director line, as AskTitleFacts.sheet writes it
            let directors = show.isShow ? "\nDirectors: none for the whole show, each episode has its own. The creators are not its directors." : ""
            return "Title: \(show.name)\nYear: \(show.year)\n\(show.facts)\(directors)"
        }
        guard let found = self.episode(of: show, season: season, episode: episode, name: name) else {
            return AskToolReply.episodeNotFound(show.name, season: season, episode: episode, name: name)
        }
        actions.append(.facts(show.name, found.season, found.number))
        return "Show: \(show.name)\nEpisode: season \(found.season), episode \(found.number)\nEpisode title: \(found.name)\nPlot: \(found.plot)"
    }

    func setAppearance(_ mode: String) async -> String {
        log.append("setAppearance(\(mode))")
        actions.append(.appearance(mode))
        return "changed: The app now uses the \(mode) appearance."
    }
}

struct Case {
    var group = "Tuned"
    let name: String
    var onScreen: String? = nil
    let prompt: String
    let expect: [Action]
    var says: [String] = []
    /// earlier requests in the same session; only the last prompt is scored
    var before: [String] = []
}

let bb = "Breaking Bad", sev = "Severance", b99 = "Brooklyn Nine-Nine"
let lotr = "The Lord of the Rings: The Fellowship of the Ring"
let cases: [Case] = [
    // playing
    Case(name: "episode from show", prompt: "play the fly from breaking bad", expect: [.played(bb, 3, 10)]),
    Case(name: "episode from show, typos", prompt: "plya the fly frm breaking bad", expect: [.played(bb, 3, 10)]),
    Case(name: "episode in show", prompt: "play the breaking bad episode ozymandias", expect: [.played(bb, 5, 14)]),
    Case(name: "start named episode", prompt: "start ozymandias from breaking bad", expect: [.played(bb, 5, 14)]),
    Case(name: "episode number", prompt: "play episode 3 of severance", expect: [.played(sev, 1, 3)]),
    Case(name: "episode code", prompt: "play s06e02 of brooklyn nine nine", expect: [.played(b99, 6, 2)]),
    Case(name: "season and episode", prompt: "watch brooklyn nine nine season 6 episode 1", expect: [.played(b99, 6, 1)]),
    Case(name: "movie", prompt: "play the lord of the rings", expect: [.played(lotr, nil, nil)]),
    Case(name: "movie typo", prompt: "watch interstelar", expect: [.played("Interstellar", nil, nil)]),
    Case(name: "show", prompt: "put on breaking bad", expect: [.played(bb, nil, nil)]),
    Case(name: "show typo", prompt: "can u put on severence", expect: [.played(sev, nil, nil)]),
    Case(name: "play this", onScreen: sev, prompt: "play this", expect: [.played(sev, nil, nil)]),
    Case(name: "episode of on-screen show", onScreen: bb, prompt: "play the fly", expect: [.played(bb, 3, 10)]),
    Case(name: "episode number on screen", onScreen: sev, prompt: "play episode 3", expect: [.played(sev, 1, 3)]),
    // questions
    Case(name: "episode name question", prompt: "What's s06e01 of Brooklyn nine nine called", expect: [.facts(b99, 6, 1)], says: ["Honeymoon"]),
    Case(name: "episode question words", prompt: "whats season 6 episode 2 of b99 called", expect: [.facts(b99, 6, 2)], says: ["Hitchcock"]),
    Case(name: "episode plot question", prompt: "what happens in the fly episode of breaking bad", expect: [.facts(bb, 3, 10)], says: ["fly"]),
    Case(name: "which episode question", prompt: "which episode of breaking bad is ozymandias", expect: [.facts(bb, 5, 14)], says: ["5", "14"]),
    Case(name: "director", prompt: "who directed interstellar", expect: [.facts("Interstellar", nil, nil)], says: ["Nolan"]),
    Case(name: "director typo", prompt: "who direted intersteller", expect: [.facts("Interstellar", nil, nil)], says: ["Nolan"]),
    Case(name: "runtime", prompt: "how long is the lord of the rings", expect: [.facts(lotr, nil, nil)], says: ["58"]),
    Case(name: "year typo", prompt: "wat year did severence come out", expect: [.facts(sev, nil, nil)], says: ["2022"]),
    Case(name: "cast on screen", onScreen: "Dune: Part Two", prompt: "who's in this", expect: [.facts("Dune: Part Two", nil, nil)], says: ["Chalamet"]),
    Case(name: "question about on-screen episode", onScreen: b99, prompt: "what is s6e1 called", expect: [.facts(b99, 6, 1)], says: ["Honeymoon"]),
    // other tools
    Case(name: "open", prompt: "open severance", expect: [.opened(sev)]),
    Case(name: "open phrasing", prompt: "take me to the page for dune part two", expect: [.opened("Dune: Part Two")]),
    Case(name: "go to", prompt: "go to pluribus", expect: [.opened("Pluribus")]),
    Case(name: "go to, known title", prompt: "go to severance", expect: [.opened(sev)]),
    Case(name: "take me to", prompt: "take me to interstellar", expect: [.opened("Interstellar")]),
    Case(name: "new title, play", prompt: "put on pluribus", expect: [.played("Pluribus", nil, nil)]),
    Case(name: "new title, question", prompt: "who stars in pluribus", expect: [.facts("Pluribus", nil, nil)], says: ["Seehorn"]),
    Case(name: "new title, open", prompt: "pluribus page", expect: [.opened("Pluribus")]),
    Case(name: "dark mode", prompt: "switch to dark mode", expect: [.appearance("dark")]),
    Case(name: "lighter", prompt: "my eyes hurt, make it lighter", expect: [.appearance("light")]),
    Case(name: "greeting", prompt: "Hi", expect: []),
    Case(name: "out of scope", prompt: "order me a pizza", expect: []),

    // held out: written before either approach ran on them, and not used
    // to tune the prompt
    Case(group: "Held-out", name: "H named episode, put on", prompt: "can you put on the ozymandias episode of breaking bad", expect: [.played(bb, 5, 14)]),
    Case(group: "Held-out", name: "H episode one", prompt: "i want to watch severance episode one", expect: [.played(sev, 1, 1)]),
    Case(group: "Held-out", name: "H code with please", prompt: "brooklyn nine nine s6 e2 please", expect: [.played(b99, 6, 2)]),
    Case(group: "Held-out", name: "H typo movie", prompt: "wtch interstellar", expect: [.played("Interstellar", nil, nil)]),
    Case(group: "Held-out", name: "H episode on screen", onScreen: bb, prompt: "start season 5 episode 14", expect: [.played(bb, 5, 14)]),
    Case(group: "Held-out", name: "H named episode question", prompt: "is the fly episode of breaking bad any good", expect: [.facts(bb, 3, 10)]),
    Case(group: "Held-out", name: "H ordinal question", prompt: "whats the name of the third episode of severance", expect: [.facts(sev, 1, 3)], says: ["Perpetuity"]),
    Case(group: "Held-out", name: "H plot", prompt: "what's severance about", expect: [.facts(sev, nil, nil)]),
    Case(group: "Held-out", name: "H cast", prompt: "who stars in breaking bad", expect: [.facts(bb, nil, nil)], says: ["Cranston"]),
    Case(group: "Held-out", name: "H seasons on screen", onScreen: sev, prompt: "how many seasons does it have", expect: [.facts(sev, nil, nil)], says: ["2", "two"]),
    Case(group: "Held-out", name: "H open", prompt: "show me the page for interstellar", expect: [.opened("Interstellar")]),
    Case(group: "Held-out", name: "H light theme", prompt: "use the light theme", expect: [.appearance("light")]),
    Case(group: "Held-out", name: "H thanks", prompt: "thanks!", expect: []),

    // a request that follows a question, with nothing on screen: "it" and
    // "the third episode" mean the title the conversation is about
    Case(group: "Follow-up", name: "F play episode after question", prompt: "play the third episode", expect: [.played(sev, 1, 3)], before: ["who directed severance"]),
    Case(group: "Follow-up", name: "F play it after question", prompt: "play it", expect: [.played("Interstellar", nil, nil)], before: ["whats interstellar about"]),
    Case(group: "Follow-up", name: "F watch episode after question", prompt: "watch the first episode", expect: [.played(bb, 1, 1)], before: ["who stars in breaking bad"]),
    Case(group: "Follow-up", name: "F put it on after question", prompt: "ok put it on", expect: [.played("Dune: Part Two", nil, nil)], before: ["how long is dune part two"]),
    // the earlier facts already hold the runtime, so a reply without a new look-up is fine
    Case(group: "Follow-up", name: "F question after question", prompt: "how long is it", expect: [], says: ["49"], before: ["who directed interstellar"]),
    // a show lists creators, not a director; the reply must not call the creator its director
    Case(group: "Follow-up", name: "F show director", prompt: "who directed severance", expect: [.facts(sev, nil, nil)],
         says: ["no director", "not listed", "each episode", "no single director", "created", "creator"]),
]

let args = CommandLine.arguments
let approach = args.count > 1 ? args[1] : "new"
let runs = args.count > 2 ? Int(args[2]) ?? 1 : 1
let filter = args.count > 3 ? args[3].lowercased() : nil

let model = SystemLanguageModel.default
let promptTokens = approach == "old"
    ? try await model.tokenCount(for: Instructions(Legacy.instructions(onScreen: "Severance (2022 show)"))) + (try await model.tokenCount(for: Legacy.tools(LegacyMock())))
    : try await model.tokenCount(for: Instructions(AskNavigatorModel.instructions(onScreen: "Severance (2022 show)"))) + (try await model.tokenCount(for: AskNavigatorModel.tools(Mock())))
print("approach:", approach, "model:", model.variant.displayName, "prompt tokens:", promptTokens)

struct Outcome: Codable {
    let approach, group, name: String
    let run: Int
    let pass: Bool
    /// played, opened or changed something the person did not ask for
    let wrongAction: Bool
    let seconds: Double
    let toolCalls: Int
    let reply: String
}
var outcomes: [Outcome] = []
for run in 1...runs {
    for c in cases where filter == nil || c.name.lowercased().contains(filter!) {
        let onScreen = c.onScreen.flatMap { name in catalog.first { $0.name == name } }
        let label = onScreen.map { "\($0.name) (\($0.year) \($0.isShow ? "show" : "movie"))" }
        let session: LanguageModelSession
        let result: () -> (actions: [Action], log: [String])
        // the legacy rules read the typed request, so each turn sets it
        let prepare: (String) -> Void
        let reset: () -> Void
        if approach == "old" {
            let mock = LegacyMock()
            mock.onScreen = onScreen
            session = LanguageModelSession(model: model, tools: Legacy.tools(mock), instructions: Legacy.instructions(onScreen: label))
            result = { (mock.actions, mock.log) }
            prepare = { mock.request = $0 }
            reset = { mock.actions = []; mock.log = [] }
        } else {
            let mock = Mock()
            mock.onScreen = onScreen
            session = LanguageModelSession(model: model, tools: AskNavigatorModel.tools(mock),
                                           instructions: AskNavigatorModel.instructions(onScreen: label))
            result = { (mock.actions, mock.log) }
            prepare = { _ in }
            reset = { mock.actions = []; mock.log = [] }
        }
        var reply = "", error: String?
        let options = GenerationOptions(sampling: runs > 1 ? nil : .greedy, maximumResponseTokens: 300)
        var start = Date()
        do {
            // earlier turns set up the conversation; only the last one is
            // scored and timed
            for earlier in c.before {
                prepare(earlier)
                _ = try await session.respond(to: earlier, options: options)
            }
            reset()
            prepare(c.prompt)
            start = Date()
            reply = try await session.respond(to: c.prompt, options: options).content
        } catch let e { error = String(describing: e) }
        let seconds = Date().timeIntervalSince(start)
        let (actions, log) = result()
        // play, open and theme are what the person sees, so they must match
        // exactly; an extra look-up before them only costs time
        let visible = { (a: [Action]) in a.filter { if case .facts = $0 { false } else { true } } }
        let pass = error == nil && visible(actions) == visible(c.expect)
            && c.expect.allSatisfy { actions.contains($0) }
            && (c.says.isEmpty || c.says.contains { reply.lowercased().contains($0.lowercased()) })
        let wrong = visible(actions).contains { !c.expect.contains($0) }
        outcomes.append(Outcome(approach: approach, group: c.group, name: c.name, run: run, pass: pass, wrongAction: wrong,
                                seconds: seconds, toolCalls: log.count, reply: reply))
        print(String(format: "[r%d] %@%@ %-34@ %4.1fs  %@", run, pass ? "PASS" : "FAIL", wrong ? " WRONG" : "", c.name, seconds,
                     actions.map(\.description).joined(separator: ", ")))
        if !pass {
            print("    calls:", log.joined(separator: " → "))
            print("    reply:", reply.replacingOccurrences(of: "\n", with: " ").prefix(200), error.map { "error: \($0.prefix(160))" } ?? "")
        }
    }
}
let passed = outcomes.filter(\.pass).count
print("\n== \(approach): \(passed)/\(outcomes.count) passed, \(outcomes.filter(\.wrongAction).count) wrong actions")
for group in ["Tuned", "Held-out", "Follow-up"] {
    let o = outcomes.filter { $0.group == group }
    print("   \(group): \(o.filter(\.pass).count)/\(o.count)")
}
let file = URL(fileURLWithPath: "results-\(approach)-\(runs == 1 ? "greedy" : "sampled\(runs)").json")
try JSONEncoder().encode(Summary(approach: approach, promptTokens: promptTokens, outcomes: outcomes)).write(to: file)

struct Summary: Codable { let approach: String; let promptTokens: Int; let outcomes: [Outcome] }
