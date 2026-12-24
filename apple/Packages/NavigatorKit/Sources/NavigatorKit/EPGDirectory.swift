import Compression
import Foundation

// it began as the source of the logos only, and the saved choice keeps its key.
/// Where channel names, logos and guide data come from.
public enum ChannelLogoSource: String, CaseIterable, Sendable {
    /// The server's logos and guide, with sharper logos for those that are small or missing.
    case automatic
    /// iptv-epg.org first, then as `automatic`.
    case iptvEPG = "iptv-epg"
    /// Only what the server has.
    case server
}

/// A channel in one of IPTV-EPG's guides.
public struct EPGListing: Hashable, Sendable {
    /// The guide it is in, such as "ca".
    public let country: String
    /// Its name in that guide's schedule, such as "CP24.ca".
    public let id: String
    public let name: String
}

// portal hop's guide source. its guide files are large, 60 MB for the US, but
// each one starts with its channel list, so a phone can stop after about 1 MB.
/// The channels of iptv-epg.org, one country at a time: names and logos.
/// `EPGSchedules` has what is on them.
public actor EPGDirectory {
    public static let shared = EPGDirectory()

    /// The countries that have a guide file.
    static let countries: Set<String> = Set("""
        al ar am au at bs by be bo ba br bg ca cl co cr hr cw cz dk do eg sv fi fr ge de gh gr gt hn hk hu is in id il it jm lb lt lu \
        mk my mt mx me nl nz ni ng no py pe ph pl pt ro ru rs sg si za kr es se ch tw th tt tr ug ua ae gb us uy ve zw
        """.split(separator: " ").map(String.init))

    private static let lifetime: TimeInterval = 7 * 24 * 3600
    private static let retryAfter: TimeInterval = 600
    /// Far more than the longest list. Ends the download if the file changes its order.
    private static let maxListBytes = 12_000_000

    /// One country's list.
    struct Guide: Sendable, Equatable {
        /// By the letters and digits of the name.
        var logos: [String: URL] = [:]
        /// By `ChannelIdentity.key`.
        var listings: [String: EPGListing] = [:]
    }

    private var lists: [String: Task<Guide?, Never>] = [:]
    /// The lists that are in, for a caller that cannot wait.
    private var ready: [String: Guide] = [:]
    private var failed: [String: Date] = [:]
    private var listeners: [UUID: AsyncStream<Void>.Continuation] = [:]
    private let folder: URL

    init(folder: URL = .cachesDirectory.appending(path: "EPGChannels")) {
        self.folder = folder
    }

    /// The guide file for a country as `ChannelIdentity` writes it.
    static func file(for country: String) -> String? {
        // most channels for all of Latin America are in the list of Mexico.
        let code = country == "uk" ? "gb" : country == "lam" ? "mx" : country
        return countries.contains(code) ? code : nil
    }

    public func logo(for name: String, region: String? = Locale.current.region?.identifier) async -> URL? {
        let parsed = ChannelName(name)
        let wanted = [parsed.country, parsed.country == nil ? region?.lowercased() : nil, "us"].compactMap { $0 }
        var tried: Set<String> = []
        for country in wanted.compactMap(Self.file) where tried.insert(country).inserted {
            // a channel from abroad is often not the US one of the same name.
            let isAbroad = country == "us" && parsed.country != nil && parsed.country != "us"
            if isAbroad, !parsed.isCountryGuessed { break }
            guard let list = await list(country)?.logos else { continue }
            for key in parsed.keys where !isAbroad || parsed.travels(key) { if let url = list[key] { return url } }
        }
        return nil
    }

    /// The channels the lists know, by identity. Does not wait for a list
    /// that must come from the network: `changes()` says when it is in.
    func listings(for identities: [String]) async -> [String: EPGListing] {
        var found: [String: EPGListing] = [:]
        for (country, names) in Dictionary(grouping: identities, by: { $0.prefix { $0 != "/" } }) {
            guard let code = Self.file(for: String(country)) else { continue }
            if ready[code] == nil { await prepare(code) }
            guard let guide = ready[code] else { continue }
            let own = code == "gb" ? "uk" : code
            for name in names { found[name] = guide.listings[own + name.dropFirst(country.count)] }
        }
        return found
    }

    /// Every channel of one country's schedule that a listing can name.
    func scheduleIDs(in code: String) -> Set<String> { Set((ready[code]?.listings ?? [:]).values.map(\.id)) }

    /// Says when a list arrives.
    func changes() -> AsyncStream<Void> {
        let id = UUID()
        return AsyncStream { continuation in
            listeners[id] = continuation
            continuation.onTermination = { [weak self] _ in Task { await self?.forget(id) } }
        }
    }

    private func forget(_ id: UUID) { listeners[id] = nil }

    /// Uses the saved list at once, also an old one, and leaves a download for later.
    private func prepare(_ code: String) async {
        let file = file(code)
        if lists[code] == nil, let saved = await Task.detached(priority: .userInitiated, operation: { Self.read(file, code) }).value, ready[code] == nil {
            ready[code] = saved
        }
        if lists[code] == nil { Task { await list(code) } }
    }

    private func file(_ code: String) -> URL { folder.appending(path: "\(code).tsv") }

    @discardableResult
    private func list(_ country: String) async -> Guide? {
        if let known = lists[country] { return await known.value }
        if let last = failed[country], Date.now.timeIntervalSince(last) < Self.retryAfter { return nil }
        let file = file(country)
        // one download for all the rows that ask at once.
        let task = Task.detached(priority: .utility) { await Self.load(country, file: file) }
        lists[country] = task
        let found = await task.value
        guard let found else {
            (lists[country], failed[country]) = (nil, .now)
            return nil
        }
        if ready[country] != found {
            ready[country] = found
            for listener in listeners.values { listener.yield() }
        }
        return found
    }

    private static func load(_ country: String, file: URL) async -> Guide? {
        let saved = try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        if let saved, Date.now.timeIntervalSince(saved) < lifetime, let list = read(file, country) { return list }
        guard let xml = try? await download(country) else { return read(file, country) }
        let list = guide(in: xml, country: country)
        guard !list.logos.isEmpty else { return read(file, country) }
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let rows = list.logos.map { "L\t\($0.key)\t\($0.value.absoluteString)\n" } + list.listings.map { "C\t\($0.key)\t\($0.value.id)\t\($0.value.name)\n" }
        try? Data(rows.joined().utf8).write(to: file, options: .atomic)
        return list
    }

    private static func read(_ file: URL, _ country: String) -> Guide? {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return nil }
        var guide = Guide()
        for line in text.split(separator: "\n") {
            let fields = line.split(separator: "\t").map(String.init)
            if fields.count == 3, fields[0] == "L" { guide.logos[fields[1]] = URL(string: fields[2]) }
            if fields.count == 4, fields[0] == "C" { guide.listings[fields[1]] = EPGListing(country: country, id: fields[2], name: fields[3]) }
        }
        return guide.logos.isEmpty ? nil : guide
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

    static func guide(in xml: Data, country: String) -> Guide {
        let reader = ChannelReader()
        // the list is cut inside a program, so close it by hand.
        guard let end = xml.range(of: Data("</channel>".utf8), options: .backwards)?.upperBound else { return Guide() }
        let parser = XMLParser(data: xml[..<end] + Data("</tv>".utf8))
        parser.delegate = reader
        parser.parse()
        return Guide(logos: logos(reader.found.compactMap { row in row.icon.map { (row.name, $0) } }),
                     listings: listings(reader.found.map { ($0.id, $0.name) }, country: country))
    }

    /// Channels by identity. The names start with their country: "CA - CP 24".
    /// The others, such as "DKO - ESPN+ 058", are some provider's event feeds,
    /// and their numbers mean nothing to another provider.
    static func listings(_ found: [(id: String, name: String)], country: String) -> [String: EPGListing] {
        let own = country == "gb" ? "uk" : country
        var listings: [String: EPGListing] = [:]
        var tagged: [(String, EPGListing)] = []
        for (id, name) in found where !id.isEmpty {
            var name = name.trimmingCharacters(in: .whitespacesAndNewlines).replacing("\t", with: " ")
            if let tag = name.prefixMatch(of: #/([A-Z]{2,9}) - /#) {
                guard ChannelName.country(String(tag.1)) == own else { continue }
                name = String(name[tag.range.upperBound...])
            }
            var keys: [String] = []
            // "ABC East WABC" is the network and its station in New York.
            if let sign = name.firstMatch(of: /^([A-Za-z]+)( East| West)? ([KW][A-Z]{2,3})\b(?!\.)/), !["KIDS", "WEST", "WILD"].contains(sign.3) {
                keys.append(ChannelIdentity.stationKey(String(sign.3), network: String(sign.1)))
                if let coast = sign.2 { name = String(sign.1 + coast) }
            }
            let parsed = ChannelIdentity(name)
            if let key = ChannelIdentity.key(name, in: own) { keys.append(key) }
            let listing = EPGListing(country: country, id: id, name: cased(name, like: id))
            for key in keys where !key.hasPrefix("us/=") || own == "us" {
                // a feed with "4K" in its name has a schedule of its own, so the plain one speaks for the channel.
                if parsed.quality == ChannelQuality() { listings[key] = listings[key] ?? listing } else { tagged.append((key, listing)) }
            }
        }
        for (key, listing) in tagged where listings[key] == nil { listings[key] = listing }
        return listings
    }

    /// "GOLF CHANNEL" with the ID "GolfChannel.ca" is Golf Channel.
    static func cased(_ name: String, like id: String) -> String {
        guard name == name.uppercased(), name.contains(where: \.isLetter) else { return name }
        var letters = id.prefix { $0 != "." }.filter { $0.isLetter || $0.isNumber }[...]
        var cased = ""
        for character in name {
            guard character.isLetter || character.isNumber else { cased.append(character); continue }
            guard let next = letters.popFirst(), next.uppercased() == character.uppercased() else { return name }
            cased.append(next)
        }
        return letters.isEmpty ? cased : name
    }

    /// Logos by channel key. A plain name wins over the same name with a tag.
    static func logos(_ found: [(String, URL)]) -> [String: URL] {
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
        for (name, icon) in found {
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
        var found: [(id: String, name: String, icon: URL?)] = []
        private var id = "", name = "", icon: URL?, isName = false

        func parser(_ parser: XMLParser, didStartElement element: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
            switch element {
            case "channel": (id, name, icon) = (attributes["id"] ?? "", "", nil)
            case "display-name": isName = name.isEmpty
            case "icon": icon = attributes["src"].flatMap { $0.hasPrefix("https://") ? URL(string: $0) : nil }
            default: break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters text: String) { if isName { name += text } }

        func parser(_ parser: XMLParser, didEndElement element: String, namespaceURI: String?, qualifiedName: String?) {
            if element == "display-name" { isName = false }
            if element == "channel", !name.isEmpty { found.append((id, name, icon)) }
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

    static func bodyStart(_ bytes: Data) -> Int? {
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
