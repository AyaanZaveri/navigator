import Compression
import Foundation

/// Where channel logos come from.
public enum ChannelLogoSource: String, CaseIterable, Sendable {
    /// The server's logos, with sharper ones for those that are small or missing.
    case automatic
    /// iptv-epg.org first, then as `automatic`.
    case iptvEPG = "iptv-epg"
    /// Only what the server has.
    case server
}

// portal hop's guide source. its guide files are large, 60 MB for the US, but
// each one starts with its channel list, so a phone can stop after about 1 MB.
/// The channel logos of iptv-epg.org, one country at a time.
public actor EPGLogoDirectory {
    public static let shared = EPGLogoDirectory()

    /// The countries that have a guide file.
    static let countries: Set<String> = Set("""
        al ar am au at bs by be bo ba br bg ca cl co cr hr cw cz dk do eg sv fi fr ge de gh gr gt hn hk hu is in id il it jm lb lt lu \
        mk my mt mx me nl nz ni ng no py pe ph pl pt ro ru rs sg si za kr es se ch tw th tt tr ug ua ae gb us uy ve zw
        """.split(separator: " ").map(String.init))

    private static let lifetime: TimeInterval = 7 * 24 * 3600
    private static let retryAfter: TimeInterval = 600
    /// Far more than the longest list. Ends the download if the file changes its order.
    private static let maxListBytes = 12_000_000

    private var lists: [String: Task<[String: URL]?, Never>] = [:]
    private var failed: [String: Date] = [:]
    private let folder: URL

    init(folder: URL = .cachesDirectory.appending(path: "EPGLogos")) {
        self.folder = folder
    }

    public func logo(for name: String, region: String? = Locale.current.region?.identifier) async -> URL? {
        let parsed = ChannelName(name)
        let wanted = [parsed.country, parsed.country == nil ? region?.lowercased() : nil, "us"].compactMap { $0 }
        var tried: Set<String> = []
        // most channels for all of Latin America are in the list of Mexico.
        for country in wanted.map({ $0 == "uk" ? "gb" : $0 == "lam" ? "mx" : $0 }) where Self.countries.contains(country) && tried.insert(country).inserted {
            // a channel from abroad is often not the US one of the same name.
            let isAbroad = country == "us" && parsed.country != nil && parsed.country != "us"
            if isAbroad, !parsed.isCountryGuessed { break }
            guard let list = await list(country) else { continue }
            for key in parsed.keys where !isAbroad || parsed.travels(key) { if let url = list[key] { return url } }
        }
        return nil
    }

    private func list(_ country: String) async -> [String: URL]? {
        if let known = lists[country] { return await known.value }
        if let last = failed[country], Date.now.timeIntervalSince(last) < Self.retryAfter { return nil }
        let file = folder.appending(path: "\(country).tsv")
        // one download for all the rows that ask at once.
        let task = Task.detached(priority: .utility) { await Self.load(country, file: file) }
        lists[country] = task
        let found = await task.value
        if found == nil { (lists[country], failed[country]) = (nil, .now) }
        return found
    }

    private static func load(_ country: String, file: URL) async -> [String: URL]? {
        let saved = try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        if let saved, Date.now.timeIntervalSince(saved) < lifetime, let list = read(file) { return list }
        guard let xml = try? await download(country) else { return read(file) }
        let list = channels(in: xml)
        guard !list.isEmpty else { return read(file) }
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? Data(list.map { "\($0.key)\t\($0.value.absoluteString)\n" }.joined().utf8).write(to: file, options: .atomic)
        return list
    }

    private static func read(_ file: URL) -> [String: URL]? {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return nil }
        let pairs = text.split(separator: "\n").compactMap { line -> (String, URL)? in
            let fields = line.split(separator: "\t")
            return fields.count == 2 ? URL(string: String(fields[1])).map { (String(fields[0]), $0) } : nil
        }
        return pairs.isEmpty ? nil : Dictionary(pairs, uniquingKeysWith: { first, _ in first })
    }

    /// Reads the file until its first program, then drops the rest.
    private static func download(_ country: String) async throws -> Data {
        guard let url = URL(string: "https://iptv-epg.org/files/epg-\(country).xml.gz") else { throw URLError(.badURL) }
        // its own connection: the rest of a file cut short holds up the next download on a shared one.
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(for: URLRequest(url: url, timeoutInterval: 20))
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        var list = GuideHead()
        var chunk = Data()
        for try await byte in bytes {
            chunk.append(byte)
            guard chunk.count >= 32_768 else { continue }
            try list.add(chunk)
            chunk.removeAll(keepingCapacity: true)
            if list.isComplete || list.xml.count > maxListBytes { return list.xml }
        }
        try list.add(chunk)
        return list.xml
    }

    /// Logos by channel key. A plain name wins over the same name with a tag.
    static func channels(in xml: Data) -> [String: URL] {
        let reader = ChannelReader()
        // the list is cut inside a program, so close it by hand.
        guard let end = xml.range(of: Data("</channel>".utf8), options: .backwards)?.upperBound else { return [:] }
        let parser = XMLParser(data: xml[..<end] + Data("</tv>".utf8))
        parser.delegate = reader
        parser.parse()
        var logos: [String: URL] = [:]
        // Compile once per guide. Only possible tags need the full Unicode
        // word-boundary rules. Keep the quick check in step with ChannelName.withoutTags.
        let prefix = try! NSRegularExpression(pattern: #"^[A-Z]{2,4}\s-\s"#)
        let note = try! NSRegularExpression(pattern: #"(?i)[(\[]|hd|sd|4k|8k|hevc|h\.?26[45]|raw|vip|720p|1080p|2160p|50fps|60fps|east|west"#)
        let callSign = try! NSRegularExpression(pattern: #"\s([KW][A-Z]{2,3})$"#)
        // Defer tagged names so a plain feed wins even when its HD copy comes first.
        var tagged: [(String, String, URL)] = []
        func add(_ key: String, _ bare: String, _ icon: URL) {
            guard logos[key] == nil else { return }
            logos[key] = icon
            // a station by its call sign: "ABC East WABC".
            if let match = callSign.firstMatch(in: bare, range: NSRange(bare.startIndex..., in: bare)),
               let range = Range(match.range(at: 1), in: bare) {
                let station = bare[range].lowercased()
                if logos[station] == nil { logos[station] = icon }
            }
        }
        for (name, icon) in reader.found {
            let plain = prefix.stringByReplacingMatches(in: name, range: NSRange(name.startIndex..., in: name), withTemplate: "")
            let bare: String
            if note.firstMatch(in: plain, range: NSRange(plain.startIndex..., in: plain)) != nil {
                if plain.contains(/(?i)\b(?:4k|8k|uhd)\b/) { continue }
                bare = ChannelName.withoutTags(plain)
            } else {
                bare = plain
            }
            let key = ChannelLogoCatalog.key(for: bare)
            guard key.count > 1 else { continue }
            if bare != plain, ChannelLogoCatalog.key(for: plain) != key {
                tagged.append((key, bare, icon))
            } else {
                add(key, bare, icon)
            }
        }
        for (key, bare, icon) in tagged { add(key, bare, icon) }
        return logos
    }

    private final class ChannelReader: NSObject, XMLParserDelegate {
        var found: [(String, URL)] = []
        private var name = "", icon: URL?, isName = false

        func parser(_ parser: XMLParser, didStartElement element: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
            switch element {
            case "channel": (name, icon) = ("", nil)
            case "display-name": isName = name.isEmpty
            case "icon": icon = attributes["src"].flatMap { $0.hasPrefix("https://") ? URL(string: $0) : nil }
            default: break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters text: String) { if isName { name += text } }

        func parser(_ parser: XMLParser, didEndElement element: String, namespaceURI: String?, qualifiedName: String?) {
            if element == "display-name" { isName = false }
            if element == "channel", let icon, !name.isEmpty { found.append((name, icon)) }
        }
    }
}

/// Unpacks a gzip file piece by piece, up to its first program. The first
/// piece must hold the whole gzip header, which is under a kilobyte.
struct GuideHead {
    private(set) var xml = Data()
    private(set) var isComplete = false
    private var unpacker: Unpacker?

    /// `OutputFilter` hands its output to a closure, so the output needs a place of its own.
    private final class Unpacker {
        var output = Data()
        var filter: OutputFilter?
    }

    mutating func add(_ data: Data) throws {
        guard !isComplete, !data.isEmpty else { return }
        var data = data
        if unpacker == nil {
            // the framework knows raw deflate only, so skip gzip's own header.
            guard let body = Self.bodyStart(data) else { throw URLError(.cannotDecodeContentData) }
            data = Data(data.dropFirst(body))
            let made = Unpacker()
            // weak: the filter calls this once more while both go away.
            made.filter = try OutputFilter(.decompress, using: .zlib) { [weak made] in if let piece = $0 { made?.output += piece } }
            unpacker = made
        }
        guard let unpacker else { return }
        try unpacker.filter?.write(data)
        // the word can lie across two pieces.
        let from = max(0, xml.count - 16)
        xml += unpacker.output
        unpacker.output.removeAll()
        isComplete = xml.range(of: Data("<programme".utf8), in: from..<xml.count) != nil
    }

    private static func bodyStart(_ bytes: Data) -> Int? {
        let bytes = [UInt8](bytes.prefix(4096))
        guard bytes.count > 10, bytes[0] == 0x1F, bytes[1] == 0x8B, bytes[2] == 8 else { return nil }
        let flags = bytes[3]
        var index = 10
        if flags & 4 != 0 {
            guard bytes.count > 12 else { return nil }
            index += 2 + Int(bytes[10]) + Int(bytes[11]) << 8
        }
        // a file name and a comment, each ended by a zero.
        for flag in [UInt8(8), 16] where flags & flag != 0 {
            guard index < bytes.count, let end = bytes[index...].firstIndex(of: 0) else { return nil }
            index = end + 1
        }
        if flags & 2 != 0 { index += 2 }
        return index < bytes.count ? index : nil
    }
}
