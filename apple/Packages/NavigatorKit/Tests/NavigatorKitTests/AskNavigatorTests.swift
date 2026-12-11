import Foundation
@testable import NavigatorKit
import Testing

struct AskNavigatorTests {
    private static let poster = URL(string: "https://example.com/p.jpg")!

    private static func entry(_ id: String, _ name: String, _ kind: CatalogKind = .movie, year: Int?,
                              art: Bool = true, library: String? = nil) -> CatalogEntry {
        var title = CatalogTitle(id: id, kind: kind, name: name)
        title.year = year
        title.poster = art ? poster : nil
        return CatalogEntry(title: title, libraryItemID: library)
    }

    private static let december2026 = Date(timeIntervalSince1970: 1_796_000_000)

    @Test func trailingReleaseYearBecomesTheYear() {
        #expect(AskTitleQuery.parse("The Batman 2022", now: Self.december2026) == AskTitleQuery(name: "The Batman", year: 2022))
        #expect(AskTitleQuery.parse("Dune (1984)", now: Self.december2026) == AskTitleQuery(name: "Dune", year: 1984))
        #expect(AskTitleQuery.parse("Blade Runner 2049", now: Self.december2026) == AskTitleQuery(name: "Blade Runner 2049"))
        // a year the model already passed wins over the name's number
        #expect(AskTitleQuery.parse("1917", year: 2019, now: Self.december2026) == AskTitleQuery(name: "1917", year: 2019))
        #expect(AskTitleQuery.parse("2012", now: Self.december2026) == AskTitleQuery(name: "2012"))
    }

    @Test func exactNameBeatsTheEnginesFirstResult() {
        let results = [Self.entry("tt15239678", "Dune: Part Two", year: 2024), Self.entry("tt1160419", "Dune", year: 2021)]
        #expect(AskTitleMatcher.match(.init(name: "dune"), in: results) == .found(results[1]))
    }

    @Test func sharedNamesAskWhichOne() {
        let results = [Self.entry("tt1160419", "Dune", year: 2021), Self.entry("tt0087182", "Dune", year: 1984),
                       Self.entry("tt0142032", "Dune", .series, year: 2000), Self.entry("tt0000001", "Dune", year: 2013, art: false)]
        guard case let .choose(options) = AskTitleMatcher.match(.init(name: "Dune"), in: results) else {
            Issue.record("expected a choice")
            return
        }
        // the stub with no art is not a real choice
        #expect(options.map(\.title.id) == ["tt1160419", "tt0087182", "tt0142032"])
        #expect(AskTitleMatcher.match(.init(name: "Dune", year: 1984), in: results) == .found(results[1]))
    }

    @Test func playPrefersTheOnlyCopyInTheLibrary() {
        let results = [Self.entry("tt0386676", "The Office", .series, year: 2005, library: "abc"),
                       Self.entry("tt0290978", "The Office", .series, year: 2001)]
        #expect(AskTitleMatcher.match(.init(name: "the office"), in: results, preferLibrary: true) == .found(results[0]))
        #expect(AskTitleMatcher.match(.init(name: "the office"), in: results) == .choose(results))
    }

    @Test func choicesListLibraryTitlesFirst() {
        let results = (2020...2024).map { Self.entry("tt\($0)", "Dracula", year: $0) } + [Self.entry("tt0021814", "Dracula", year: 1931, library: "lib")]
        guard case let .choose(options) = AskTitleMatcher.match(.init(name: "dracula"), in: results) else {
            Issue.record("expected a choice")
            return
        }
        #expect(options.first?.title.id == "tt0021814")
        #expect(options.count == AskTitleMatcher.choiceLimit)
    }

    @Test func typosFallBackToTheEnginesRanking() {
        let results = [Self.entry("tt0816692", "Interstellar", year: 2014), Self.entry("tt1", "Interstella 5555", year: 2003)]
        #expect(AskTitleMatcher.match(.init(name: "intersteller"), in: results) == .found(results[0]))
        #expect(AskTitleMatcher.match(.init(name: "anything"), in: []) == .missing)
    }

    @Test func yearsMayBeOneOffBetweenProviders() {
        let results = [Self.entry("tt1", "Nosferatu", year: 2025), Self.entry("tt2", "Nosferatu", year: 1922)]
        #expect(AskTitleMatcher.match(.init(name: "Nosferatu", year: 2024), in: results) == .found(results[0]))
    }

    @Test func namesCompareLikeSpeech() {
        #expect(AskTitleMatcher.normalized("The Office") == AskTitleMatcher.normalized("office"))
        #expect(AskTitleMatcher.normalized("Shōgun") == AskTitleMatcher.normalized("shogun"))
        #expect(AskTitleMatcher.normalized("Law & Order") == AskTitleMatcher.normalized("law and order"))
        #expect(AskTitleMatcher.normalized("The") == "the")
    }

    @Test func episodesMatchByNameContainsOrSpelling() {
        let episodes = ["Pilot", "Fly", "Ozymandias", "Felina"]
        #expect(AskEpisodeMatcher.match("ozymandias", in: episodes) { $0 } == "Ozymandias")
        #expect(AskEpisodeMatcher.match("ozymandius", in: episodes) { $0 } == "Ozymandias")
        #expect(AskEpisodeMatcher.match("the we we are", in: ["Good News About Hell", "The We We Are"]) { $0 } == "The We We Are")
        #expect(AskEpisodeMatcher.match("dinner", in: ["Dinner Party", "Stress Relief"]) { $0 } == "Dinner Party")
        #expect(AskEpisodeMatcher.match("finale", in: episodes) { $0 } == nil)
    }

    @Test func factSheetFormatsRuntimeAndCredits() {
        var title = CatalogTitle(id: "tt15398776", kind: .movie, name: "Oppenheimer")
        title.year = 2023
        title.runtimeLabel = "180 min"
        title.certification = "R"
        title.people = [TitlePerson(id: "1", name: "Christopher Nolan", credit: "Director"),
                        TitlePerson(id: "2", name: "Cillian Murphy", role: "J. Robert Oppenheimer", credit: "Actor")]
        let sheet = AskTitleFacts.sheet(title)
        #expect(sheet.contains("Runtime: 3h"))
        #expect(sheet.contains("Directors: Christopher Nolan"))
        #expect(sheet.contains("Cast: Cillian Murphy as J. Robert Oppenheimer"))
        #expect(AskTitleFacts.choiceLabel(title) == "Oppenheimer (2023 movie)")
    }
}
