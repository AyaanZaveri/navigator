import NavigatorPlayerCore
import Testing

struct AutoChaptersTests {
    @Test func preservesFixedBoundariesAndLabels() {
        let plan = AutoChapters(original: [.init(0, "Intro"), .init(15.25, "Chapter 02"), .init(80, "A Visit"),
                                            .init(100, ""), .init(150, "03")],
                                cues: [.init(start: 30, end: 32, text: "We haven't. Build a bookcase"),
                                       .init(start: 80, end: 85, text: "Private"),
                                       .init(start: 130, end: 135, text: "The doctor's diagnosis")],
                                skips: [.init(start: 150, end: 180, text: "Credits")], duration: 180, episode: true)
        #expect(plan.openings.map(\.time) == [15.25, 100])
        #expect(plan.openings.first?.dialogue == "We haven't. Build a bookcase")
        #expect(plan.resolve([15.25: ["Shelves", "We Haven't", "1. \"The Bookcase\""], 100: ["The Diagnosis"], 80: ["Another Visit"]]) ==
            [.init(15.25, "The Bookcase"), .init(150, "Credits")])
        // only the credits matched, so there is nothing worth caching yet.
        #expect(plan.resolve([100: ["The Diagnosis"]]).isEmpty)
        #expect(!AutoChapters.generic("Chapter 2: The Visit"))
        #expect(AutoChapters.english("en-US"))
        #expect(!AutoChapters.english("fr"))
    }

    @Test func usesSubtitleBreaksAndKeepsSkipEdges() {
        let cues = (0..<240).map { i in PlayerTextCue(start: Double(i * 5), end: Double(i * 5 + 4), text: "Visit Room \(i)") }
        let plan = AutoChapters(original: [], cues: cues, skips: [
            .init(start: 45.5, end: 69.5, text: "Intro"), .init(start: 1120, end: 1150, text: "Credits")
        ], duration: 1200, episode: true)
        let menu = plan.resolve([0: ["Room Visit"], 69.5: ["Invented Location"]])
        #expect(menu.filter { !$0.title.hasPrefix("Scene ") }.map(\.time) == [0, 45.5, 69.5, 1120, 1150])
        #expect(plan.openings.count >= 5)
        #expect(plan.openings.allSatisfy { $0.time == 69.5 || $0.time.truncatingRemainder(dividingBy: 5) == 0 })
        #expect(plan.resolve([:]).isEmpty)
    }

    @Test func treatsALoneCreditsMarkAsNoChapters() {
        #expect(AutoChapters.markers([], duration: 100) == [])
        #expect(AutoChapters.markers([.init(90, "Credits")], duration: 100) == [.init(start: 90, end: 100, text: "Credits")])
        #expect(AutoChapters.markers([.init(5, "Recap"), .init(20, "Intro")], duration: 100) == [.init(start: 5, end: 20, text: "Recap")])
        #expect(AutoChapters.markers([.init(0, "Chapter 1"), .init(90, "Credits")], duration: 100) == nil)
    }

    @Test func repairsMisreadLettersAndKeepsAJumpInALongGap() throws {
        let cues = (0..<240).map { i in PlayerTextCue(start: Double(i * 15), end: Double(i * 15 + 4), text: "CaroI toId aII of Room \(i)") }
        let plan = AutoChapters(original: [], cues: cues, skips: [.init(start: 1.4, end: 30, text: "Intro")], duration: 3600, episode: true)
        #expect(plan.openings.allSatisfy { $0.dialogue.hasPrefix("Carol told all of Room") })
        let last = try #require(plan.openings.last)
        let menu = plan.resolve([last.time: ["Carol told... all"]])
        #expect(menu.first == .init(0, "Intro"))
        #expect(menu.last == .init(last.time, "Carol Told All"))
        #expect(menu.contains { $0.title.hasPrefix("Scene ") })
        #expect(zip(menu, menu.dropFirst()).allSatisfy { $1.time - $0.time <= 720 })
    }

    @Test func rejectsHalfPhrasesAndSpoilers() throws {
        let cues = (0..<20).map { PlayerTextCue(start: Double($0 * 10), end: Double($0 * 10 + 4), text: "Gunpowder and gasoline for \($0) men who died") }
        let plan = AutoChapters(original: [.init(0, "1")], cues: cues, skips: [], duration: 200, episode: true)
        // the excerpt ends on a whole word.
        #expect(cues[0].text.split(separator: " ").contains { plan.openings[0].dialogue.hasSuffix(" " + $0) })
        #expect(plan.resolve([0: ["Gunpowder and gasoline for", "Men Who Died", "Gunpowder \"And Gasoline", "Gunpowder And Gasoline"]]) == [.init(0, "Gunpowder And Gasoline")])
    }
}
