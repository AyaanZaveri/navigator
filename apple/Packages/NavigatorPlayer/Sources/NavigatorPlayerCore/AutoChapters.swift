import Foundation

/// The device model can name openings. It never controls playback times.
public struct AutoChapters: Sendable {
    public struct Mark: Codable, Equatable, Sendable {
        public let time: Double
        public let title: String
        public init(_ time: Double, _ title: String) { self.time = time; self.title = title }
    }
    public struct Opening: Sendable {
        public let time: Double
        public let dialogue: String
    }
    public let openings: [Opening]
    private let original: [Mark]
    private let fixed: [Mark]
    private var resumes: [Mark] = []
    private let duration: Double

    /// Jellyfin titles unnamed and timecoded chapters "Chapter {n}" in the server's
    /// language, and discs use "Scene" or a bare number. Match the whole label so
    /// "Chapter 2: The Party" and years survive.
    public static func generic(_ title: String) -> Bool {
        let text = plain(title)
        return text.isEmpty || text.range(of: placeholder, options: [.regularExpression, .caseInsensitive]) != nil
    }

    /// A list of words never covers every language or ripping tool. When most of the
    /// menu is one text that only counts up, the count is all it says. Numbers past
    /// the menu's length ("Apollo 11") and units people look for ("Day 2") are names.
    public static func placeholders(_ titles: [String]) -> [Bool] {
        var groups: [String: [(index: Int, count: Int)]] = [:]
        for (index, title) in titles.enumerated() {
            let label = plain(title).lowercased()
            var text = label, count = 0
            if let end = label.lastIndex(where: isDigit) {
                let head = label[...end]
                let start = head.lastIndex { !isDigit($0) }.map(head.index(after:)) ?? head.startIndex
                if let number = Int(label[start...end]), label[start...end].count <= 3 {
                    count = number
                    text = label[..<start] + "#" + label[label.index(after: end)...]
                }
            }
            groups[text, default: []].append((index, count))
        }
        var counted: Set<Int> = []
        for (text, marks) in groups where marks.count >= 3 && marks.count * 2 >= titles.count
            && text.range(of: countedUnit, options: [.regularExpression, .caseInsensitive]) == nil {
            let rises = zip(marks, marks.dropFirst()).allSatisfy { $0.count < $1.count } && marks[marks.count - 1].count <= titles.count
            if rises || marks.allSatisfy({ $0.count == 0 }) { counted.formUnion(marks.map(\.index)) }
        }
        return titles.enumerated().map { counted.contains($0.offset) || generic($0.element) }
    }

    // full-width digits, colons and spaces become plain ones.
    private static func plain(_ title: String) -> String {
        title.precomposedStringWithCompatibilityMapping.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func isDigit(_ character: Character) -> Bool { ("0"..."9").contains(character) }

    private static let chapterWord = [
        #"chapter|ch\.?|chap\.?|chapitre|kapitel|kap\.?|cap[ií]tulo|cap\.?|cap[ií]tol|capitolul|capitolo|hoofdstuk|kapittel|kappale|luku"#,
        #"kapitola|rozdzia[lł]|poglavl?je|fejezet|b[oö]l[uü]m|chương|phân cảnh|bab|bagian|глава|розділ|κεφάλαιο|פרק|الفصل|فصل|अध्याय|บทที่|チャプター|챕터|章[节節]"#,
        #"scene|sc[eè]ne|szene|escena|cena|scena|sc[eé]na|kohtaus|jelenet|sahne|cảnh|сцена|σκηνή|סצנה|दृश्य|シーン|장면|[场場]景"#,
    ].joined(separator: "|")
    private static let placeholder = #"^(?:(?:\#(chapterWord))(?:[\s._:#-]*\p{Nd}+(?:\s*(?:/|of)\s*\p{Nd}+)?|[\s._:#-]+[ivxl]+)"#
        + #"|\p{Nd}+[\s._:#-]*(?:\#(chapterWord))|第\s*[\p{Nd}一二三四五六七八九十百]+\s*[章幕场場]|제?\s*\p{Nd}+\s*장"#
        + #"|#?\d{1,3}|\d{1,2}:\d{2}:\d{2}(?:[.,:]\d+)?)[.)]?$"#
    private static let countedUnit = #"(?:^|[\s.])(?:day|night|week|month|year|hour|round|game|match|race|act|episode|lesson|jour|tag|d[ií]a|giorno|runde|folge|[eé]pisode|episodio|acte|akt|acto|atto)(?:$|[\s._:#-])"#

    /// Streaming rips often mark only the intro or credits. Returns those marks as
    /// ranges, or nil when the file has real chapters. Empty means no chapters.
    public static func markers(_ chapters: [Mark], duration: Double) -> [PlayerTextCue]? {
        guard chapters.count <= 3 else { return nil }
        var found: [PlayerTextCue] = []
        for (i, mark) in chapters.enumerated() {
            let next = i + 1 < chapters.count ? chapters[i + 1].time : nil
            switch mark.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "credits", "end credits", "closing credits", "outro":
                found.append(PlayerTextCue(start: mark.time, end: next ?? duration, text: "Credits"))
            case let name where ["intro", "opening credits", "recap"].contains(name):
                // without a next mark the end is unknown, so leave it to the skip data.
                if let next, next - mark.time <= 240 {
                    found.append(PlayerTextCue(start: mark.time, end: next, text: name == "recap" ? "Recap" : "Intro"))
                }
            default: return nil
            }
        }
        return found
    }

    public static func english(_ language: String?) -> Bool {
        guard let code = language?.lowercased().split(whereSeparator: { $0 == "-" || $0 == "_" }).first else { return false }
        return ["en", "eng", "english"].contains(String(code))
    }

    public init(original: [Mark], cues: [PlayerTextCue], skips: [PlayerTextCue], duration: Double, episode: Bool) {
        self.original = original
        self.duration = duration
        guard duration.isFinite, duration > 0, duration <= 86400 else { fixed = []; openings = []; return }
        let lines = cues.filter { $0.start >= 0 && $0.start < duration && $0.end > $0.start && !$0.text.isEmpty }
            .sorted { $0.start < $1.start }
        // an intro that starts a moment in would leave a chapter a second long.
        var anchors = skips.filter { $0.start >= 0 && $0.start < $0.end && $0.end <= duration }
            .map { PlayerTextCue(start: original.isEmpty && $0.start < 8 ? 0 : $0.start, end: $0.end, text: $0.text) }
        if !anchors.contains(where: { $0.text == "Credits" }),
           let end = lines.first(where: { $0.start >= duration * 0.75 && $0.text.range(of: #"^\s*[\[(](end|closing) credits( roll| music)?[\])]"#, options: [.regularExpression, .caseInsensitive]) != nil }) {
            anchors.append(.init(start: end.start, end: duration, text: "Credits"))
        }
        var labels: [Mark] = []
        var times: [Double]
        if original.isEmpty {
            guard lines.count >= 8 else { fixed = []; openings = []; return }
            var cuts: Set<Double> = [0]
            for skip in anchors {
                cuts.insert(skip.start)
                labels.append(Mark(skip.start, skip.text))
                if skip.end < duration - 8 || lines.contains(where: { $0.start >= skip.end }) {
                    cuts.insert(skip.end)
                    resumes.append(Mark(skip.end, "After the " + skip.text))
                }
            }
            let start = anchors.first { $0.text == "Intro" }?.end ?? 0
            let end = anchors.first { $0.text == "Credits" }?.start ?? duration
            let length = max(0, end - start)
            let count = min(episode ? 7 : 37, max(2, Int((length / (episode ? 185 : 220)).rounded())))
            let spacing = length / Double(count)
            if spacing > 0 {
                for i in 1..<count {
                    let center = start + Double(i) * spacing
                    var best = -Double.infinity, next = 0.0
                    for j in lines.indices.dropFirst() {
                        let t = lines[j].start
                        let distance = abs(t - center) / spacing
                        guard distance <= 0.45, t <= end - spacing * 0.45,
                              !cuts.contains(where: { abs($0 - t) < spacing * 0.48 }),
                              !anchors.contains(where: { $0.start <= t && t < $0.end }) else { continue }
                        let last = lines[j - 1]
                        let pause = max(0, t - last.end)
                        let continuation = last.text.last.map { ",-–".contains($0) } == true || lines[j].text.first?.isLowercase == true
                        let score = log1p(pause) - 2 * distance - (continuation ? 1.8 : 0)
                        if score > best { best = score; next = t }
                    }
                    if best.isFinite { cuts.insert(next) }
                }
            }
            times = cuts.sorted()
        } else {
            times = original.map(\.time)
        }

        // Some OCR tracks repeatedly substitute uppercase I for lowercase L.
        let ocr = lines.lazy.filter { $0.text.range(of: "[a-z]I[a-z]", options: .regularExpression) != nil }.prefix(3).count == 3
        let unnamed = Self.placeholders(original.map(\.title))
        var choices: [Opening] = []
        for (i, time) in times.enumerated() {
            let limit = i + 1 < times.count ? times[i + 1] : duration
            guard time >= 0, time < limit, limit <= duration else { continue }
            if !original.isEmpty {
                guard unnamed[i] else { continue }
                if let skip = anchors.first(where: { abs($0.start - time) <= 3 && abs($0.end - limit) <= 8 && $0.start < limit && $0.end > time }) {
                    labels.append(Mark(time, skip.text))
                    continue
                }
            } else if labels.contains(where: { $0.time == time }) { continue }
            let excerpt = lines.lazy.filter { $0.start >= time && $0.start < min(limit, time + 60) }
                .prefix(10).map(\.text).joined(separator: " ")
            var dialogue = excerpt.split(whereSeparator: \.isWhitespace).joined(separator: " ")
            // half a word at the cut would end up in a name.
            if dialogue.count > 320 { dialogue = dialogue.prefix(320).split(separator: " ").dropLast().joined(separator: " ") }
            if ocr { dialogue = Self.repaired(dialogue) }
            if !dialogue.isEmpty { choices.append(Opening(time: time, dialogue: dialogue)) }
        }
        fixed = labels
        openings = choices
    }

    /// Only cache additions, never the original titles, artwork URLs or subtitle text.
    /// Each opening takes its first suggestion that the dialogue supports. No
    /// marks when no name passed, so an empty answer is never cached.
    public func resolve(_ names: [Double: [String]]) -> [Mark] {
        var used = Set(original.map { $0.title.lowercased() })
        var result = fixed
        for scene in openings {
            guard let title = names[scene.time]?.lazy.map(Self.clean).first(where: {
                Self.supported($0, by: scene.dialogue) && !used.contains($0.lowercased())
            }) else { continue }
            used.insert(title.lowercased())
            result.append(Mark(scene.time, title))
        }
        guard openings.isEmpty || result.count > fixed.count else { return [] }
        if original.isEmpty {
            for mark in resumes where !result.contains(where: { $0.time == mark.time }) { result.append(mark) }
            if !result.contains(where: { $0.time == 0 }) { result.append(Mark(0, "Opening Scene")) }
            guard result.count > 1 else { return [] }
            // keep an unnamed jump when losing it leaves over twelve minutes to scrub.
            for scene in openings where !result.contains(where: { $0.time == scene.time }) {
                let before = result.filter { $0.time < scene.time }
                let next = result.filter { $0.time > scene.time }.map(\.time).min() ?? duration
                if next - (before.map(\.time).max() ?? 0) > 720 { result.append(Mark(scene.time, "Scene \(before.count + 1)")) }
            }
        }
        return result.sorted { $0.time < $1.time }
    }

    private static let common: Set<String> = ["the", "and", "you", "with", "this", "that", "for", "from", "his", "her", "are", "have", "what", "they", "your", "there", "just", "hey", "hello", "sorry", "amazing", "how", "look", "really", "yeah", "back", "welcome", "nothing", "shut", "hell", "god", "think", "trying", "doing", "happened", "good", "morning", "havent", "dont", "didnt", "doesnt", "cant", "wont", "isnt", "wasnt", "arent", "couldnt", "wouldnt", "thats", "its", "youre", "theyre", "were", "whats", "ive", "ill", "youll", "lets", "not", "was", "did", "has", "had", "know"]
    private static let spoilers: Set<String> = ["dead", "death", "died", "dies", "killed", "killer", "murder", "betrayal", "revealed", "diagnosis", "cancer", "suicide", "funeral", "escape", "victory", "credits", "crush", "betrays", "confession", "reveals", "murdered", "shit", "fuck", "fucking", "bitch", "kill", "kills", "goddamn", "damn", "jesus", "christ", "hitler"]

    /// Undoes capital I for lowercase L, as in "aII" and "Iike". Leaves "Ian" and "Iowa" alone.
    private static func repaired(_ text: String) -> String {
        text.replacingOccurrences(of: #"(?<=[a-z]|[a-z]I)I|\bI(?=[eiu]|a(?!n\b)|o(?!wa))"#, with: "l", options: .regularExpression)
    }

    /// Keeps "haven't" whole, so half of it cannot pass as a detail.
    private static func words(_ text: String) -> [String] {
        text.lowercased().filter { $0 != "'" && $0 != "’" }.split(whereSeparator: { !$0.isLetter && !$0.isNumber }).map(String.init)
    }

    /// Small models number, quote and punctuate their answers.
    private static func clean(_ answer: String) -> String {
        let text = answer.replacingOccurrences(of: #"^\s*(?:\d+[.)]|[-*•])\s+"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\.{2,}|…"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: " \t\"“”‘'*.,;:-–…"))
        return text.split(separator: " ").map { $0.prefix(1).uppercased() + $0.dropFirst() }.joined(separator: " ")
    }

    private static func supported(_ title: String, by dialogue: String) -> Bool {
        let words = Self.words(title)
        guard (2...7).contains(words.count), title.count <= 60, title.count(where: { $0 == "\"" }) != 1, !generic(title), !title.contains("\n"), !title.contains("["),
              !["the", "of", "and", "into", "on", "to", "at", "having", "a", "an", "my", "your", "his", "their", "our", "is", "gonna", "with", "for", "from", "than", "because", "if", "when", "as", "or", "but", "letting"].contains(words.last ?? ""),
              Set(words).isDisjoint(with: spoilers) else { return false }
        let evidence = Set(Self.words(dialogue))
        let details = words.filter { $0.count >= 3 && !common.contains($0) }
        return !details.isEmpty && details.allSatisfy(evidence.contains)
    }
}
