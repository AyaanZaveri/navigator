#if os(iOS)
import CryptoKit
import Foundation
import NavigatorKit
import NavigatorPlayer

// parity: player.auto-chapters
enum PlayerAutoChapters {
    typealias Mark = AutoChapters.Mark

    @MainActor
    static func load(session: PlaybackSession, account: String, original: [PlayerChapter],
                     duration: Double, title: String, episode: Bool, segments: [SkipSegment]) async -> [Mark] {
        let existing = original.map { Mark($0.time, $0.title) }
        let markers = AutoChapters.markers(existing, duration: duration)
        let unnamed = AutoChapters.placeholders(original.map(\.title))
        guard #available(iOS 26, *), duration.isFinite, duration > 0, duration <= 86400,
              markers != nil || unnamed.contains(true) else { return [] }
        // the file's own marks match this cut, so they win over looked-up timings.
        let skips = (markers ?? []) + segments.filter { [.intro, .recap, .credits].contains($0.kind) }
            .map { PlayerTextCue(start: $0.start, end: $0.end, text: $0.kind.rawValue.capitalized) }
            .filter { skip in markers?.contains { $0.text == skip.text } != true }
        let times = zip(original, unnamed).map { "\($0.time):\($1)" }.joined(separator: ",")
        let edges = skips.map { "\($0.text) \($0.start)-\($0.end)" }.joined(separator: ",")
        let identity = [account, session.itemID, session.mediaSourceID, String(duration), times, edges].joined(separator: "|")
        let key = "navigator.chapters.v2." + SHA256.hash(data: Data(identity.utf8)).map { String(format: "%02x", $0) }.joined()
        if let data = UserDefaults.standard.data(forKey: key),
           let marks = try? JSONDecoder().decode([Mark].self, from: data) { return marks }
        guard AskAvailability.current == .available else { return [] }

        let tracks = session.streams.filter { $0.kind == .subtitle && !$0.isForced && AutoChapters.english($0.language) }
            .sorted { !$0.isHearingImpaired && $1.isHearingImpaired }
        for track in tracks.prefix(3) {
            guard !Task.isCancelled else { return [] }
            guard let url = session.secondarySubtitleURLs[track.index],
                  let cues = await PlayerSecondarySubtitle.fetchCues(from: url), cues.count >= 8 else { continue }
            let plan = await plan(markers == nil ? existing : [], cues, skips, duration, episode)
            let context = "\(title.prefix(200)) · \(Int(duration))s · \(edges)"
            let marks = await ChapterNamer.name(plan, context: context)
            guard !Task.isCancelled, let marks, !marks.isEmpty else { return [] }
            if let data = try? JSONEncoder().encode(marks) { UserDefaults.standard.set(data, forKey: key) }
            return marks
        }
        return []
    }

    @concurrent private static func plan(_ original: [Mark], _ cues: [PlayerTextCue], _ skips: [PlayerTextCue],
                                         _ duration: Double, _ episode: Bool) async -> AutoChapters {
        AutoChapters(original: original, cues: cues, skips: skips, duration: duration, episode: episode)
    }
}
#endif
