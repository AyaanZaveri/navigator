import Compression
import Foundation

// it began as the source of the logos only, and the saved choice keeps its key.
// parity: settings.channel-logos
/// Where channel names, logos and guide data come from.
public enum ChannelLogoSource: String, CaseIterable, Sendable {
    /// iptv-epg.org first, then public collections for a logo, and then the server.
    // iptv-epg was a choice of its own before, and who saved it gets this one, which is the same.
    case automatic
    /// Only what the server has.
    case server

    private static let networks: Set<String> = [
        "us/abc", "us/abc-west", "us/cbs", "us/cbs-west", "us/fox", "us/fox-west", "us/nbc", "us/nbc-west",
    ]

    /// Keep existing tiles except when a station could have supplied a network's logo
    /// or another copy supplies a new picture for the tile's color.
    public func tileKey(_ channel: LiveChannel) -> String {
        // tiles from before this used iptv-epg are made again, and those of the old choice stay.
        let source = self == .server ? rawValue : Self.networks.contains(channel.identity) ? "iptv-epg-network" : "iptv-epg"
        let key = "\(source) \(channel.id) \(channel.logo?.tag ?? "")"
        guard !channel.copies.isEmpty else { return key }
        var result = key
        for logo in channel.logos.dropFirst() { result += "\0" + logo.tag }
        return result
    }

    /// Every address that can have a channel's logo, the best first.
    /// `server` is what the server has for it.
    public func logos(server: [URL], match: ChannelLogoCatalog.Match?, listing: EPGListing?, identity: String) -> [URL] {
        guard self != .server else { return server }
        let listing = listing.flatMap { Self.isOnlyStation($0, of: identity) ? nil : $0 }
        // the last ones are a guess: a machine picked the logo, or many channels share it.
        let sure = [listing?.isCurated == true ? listing?.logo : nil, match?.isSeries == false ? match?.url : nil]
        let rest = [listing?.isCurated == false ? listing?.logo : nil, match?.isSeries == true ? match?.url : nil]
        return sure.compactMap { $0 } + server + rest.compactMap { $0 }
    }

    /// A network can share a schedule with a station such as WABC without carrying its logo.
    static func isOnlyStation(_ listing: EPGListing, of identity: String) -> Bool {
        networks.contains(identity) && listing.id.contains(/_[KW][A-Z]{2,3}\.us$/)
    }
}

/// A channel in one of IPTV-EPG's guides.
public struct EPGListing: Hashable, Sendable {
    /// The guide it is in, such as "ca".
    public let country: String
    /// Its name in that guide's schedule, such as "MP31.ca".
    public let id: String
    public let name: String
    public let logo: URL?

    // the site adds thousands of channels by machine, with ids in small letters
    // only, and picks a logo by a loose match: "maplepulse31(mp31).ca" had the
    // one of a channel called pulse.
    /// People made this entry, so its name and its logo are right.
    public var isCurated: Bool { id.contains(where: \.isUppercase) }
}

// portal hop's guide source. its guide files are large, 370 MB for the US, but
// each one starts with its channel list, so a phone can stop after about 1 MB.
/// The channels of iptv-epg.org, one country at a time: names and logos.
/// `EPGSchedules` has what is on them.
public actor EPGDirectory {
    public static let shared = EPGDirectory()

    /// The countries that have a guide file.
    static let countries: Set<String> = Set("""
        ae al am ar at au ba be bg bo br bs by ca ch cl cn co cr cw cy cz de dk do ec ee eg en es fi fr ge gh gr gt hk hn hr hu id ie il in is it \
        jm jp ke kr kz lb lt lu lv ma md me mk mt mx my ng ni nl no nz pa pe ph pk pl pr pt py qa ro rs ru sa se sg si sk sv th tn tr tt tw tz ua \
        ug uk us uy uz ve vn za zw
        """.split(separator: " ").map(String.init))

    private static let lifetime: TimeInterval = 7 * 24 * 3600
    private static let retryAfter: TimeInterval = 600
    /// Far more than the longest list. Ends the download if the file changes its order.
    private static let maxListBytes = 24_000_000

    /// One country's channels, by `ChannelIdentity.key`.
    typealias Guide = [String: EPGListing]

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
        let code = country == "lam" ? "mx" : country
        return countries.contains(code) ? code : nil
    }

    /// Where a guide file is. The one of the UK has moved before.
    static func addresses(_ country: String) -> [URL] {
        (country == "uk" ? ["uk", "gb"] : [country]).compactMap { URL(string: "https://iptv-epg.org/files/epg-\($0).xml.gz") }
    }

    /// One channel by its identity, or nil when its country's list does not
    /// have it. Waits for a list that must come from the network, and throws
    /// when it does not come.
    public func listing(of identity: String) async throws -> EPGListing? {
        guard let (country, name) = Self.split(identity), let code = Self.file(for: country) else { return nil }
        guard let guide = await list(code) else { throw URLError(.resourceUnavailable) }
        return guide[code + name]
    }

    /// The channels whose logo is not here, so another source can have the best one. Waits for the lists. A channel
    /// of a list that does not come is left out, since nobody knows.
    public func withoutLogo(_ identities: Set<String>) async -> Set<String> {
        var found: Set<String> = []
        for (country, names) in Dictionary(grouping: identities, by: { Self.split($0).flatMap { Self.file(for: $0.country) } }) {
            guard let country else { found.formUnion(names); continue }
            guard let guide = await list(country) else { continue }
            found.formUnion(names.filter { identity in
                guard let name = Self.split(identity)?.name, let listing = guide[country + name], listing.isCurated, listing.logo != nil else { return true }
                return ChannelLogoSource.isOnlyStation(listing, of: identity)
            })
        }
        return found
    }

    /// The channels the lists know, by identity. Does not wait for a list
    /// that must come from the network: `changes()` says when it is in.
    /// Without `loads` it only reads what is on the device.
    func listings(for identities: [String], loads: Bool = true) async -> [String: EPGListing] {
        var found: [String: EPGListing] = [:]
        for (country, names) in Dictionary(grouping: identities.compactMap(Self.split), by: { $0.country }) {
            guard let code = Self.file(for: country) else { continue }
            if ready[code] == nil { await prepare(code, loads: loads) }
            guard let guide = ready[code] else { continue }
            for (_, name) in names { found[country + name] = guide[code + name] }
        }
        return found
    }

    /// "ca/mp31" is "/mp31" of Canada.
    private static func split(_ identity: String) -> (country: String, name: Substring)? {
        identity.firstIndex(of: "/").map { (String(identity[..<$0]), identity[$0...]) }
    }

    /// Every channel of one country's schedule that a listing can name.
    func scheduleIDs(in code: String) -> Set<String> { Set((ready[code] ?? [:]).values.map(\.id)) }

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
    private func prepare(_ code: String, loads: Bool) async {
        let file = file(code)
        if lists[code] == nil, let saved = await Task.detached(priority: .userInitiated, operation: { Self.read(file, code) }).value, ready[code] == nil {
            ready[code] = saved
        }
        if loads, lists[code] == nil { Task { await list(code) } }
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
        guard let xml = await download(country) else { return read(file, country) }
        let list = guide(in: xml, country: country)
        guard !list.isEmpty else { return read(file, country) }
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let rows = list.map { "\($0.key)\t\($0.value.id)\t\($0.value.name)\t\($0.value.logo?.absoluteString ?? "")\n" }
        try? Data(rows.joined().utf8).write(to: file, options: .atomic)
        return list
    }

    private static func read(_ file: URL, _ country: String) -> Guide? {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return nil }
        var guide: Guide = [:]
        for line in text.split(separator: "\n") {
            let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            // a file from an older version has other rows.
            if fields.count == 4, fields[0].contains("/") { guide[fields[0]] = EPGListing(country: country, id: fields[1], name: fields[2], logo: URL(string: fields[3])) }
        }
        return guide.isEmpty ? nil : guide
    }

    private static func download(_ country: String) async -> Data? {
        for address in addresses(country) { if let found = try? await head(address) { return found } }
        return nil
    }

    /// Reads the file until its first program, then drops the rest.
    private static func head(_ url: URL) async throws -> Data {
        // its own connection: the rest of a file cut short holds up the next download on a shared one.
        let setup = URLSessionConfiguration.ephemeral
        setup.allowsConstrainedNetworkAccess = false
        let session = URLSession(configuration: setup)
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
        guard let end = xml.range(of: Data("</channel>".utf8), options: .backwards)?.upperBound else { return [:] }
        let parser = XMLParser(data: xml[..<end] + Data("</tv>".utf8))
        parser.delegate = reader
        parser.parse()
        return listings(reader.found, country: country)
    }

    /// Channels by identity. The names start with their country: "CA - MP 31".
    /// The others, such as "DKO - VORN+ 058", are some provider's event feeds,
    /// and their numbers mean nothing to another provider.
    static func listings(_ found: [(id: String, name: String, logo: URL?)], country: String) -> Guide {
        // what people made speaks for the channel, and then an entry without "4K" in
        // its name, since a feed with it has a schedule of its own.
        var ranks: [[(String, EPGListing)]] = [[], [], [], []]
        for (id, name, logo) in found where !id.isEmpty {
            var name = name.trimmingCharacters(in: .whitespacesAndNewlines).replacing("\t", with: " ")
            if let tag = name.prefixMatch(of: #/([A-Z]{2,9}) - /#) {
                guard ChannelName.country(String(tag.1)) == country else { continue }
                name = String(name[tag.range.upperBound...])
            }
            var keys: [String] = []
            // "ABC East WABC" is the network and its station in New York.
            if country == "us", let sign = name.firstMatch(of: /^([A-Za-z]+)( East| West)? ([KW][A-Z]{2,3})\b(?!\.)/), !["KIDS", "WEST", "WILD"].contains(sign.3) {
                keys.append(ChannelIdentity.stationKey(String(sign.3), network: String(sign.1)))
                if let coast = sign.2 { name = String(sign.1 + coast) }
            }
            if let key = ChannelIdentity.key(name, in: country) { keys.append(key) }
            let listing = EPGListing(country: country, id: id, name: cased(name, like: id), logo: logo)
            let isPlain = ChannelIdentity(name).quality == ChannelQuality()
            for key in keys where !key.hasPrefix("us/=") || country == "us" { ranks[(listing.isCurated ? 0 : 2) + (isPlain ? 0 : 1)].append((key, listing)) }
        }
        return Dictionary(ranks.joined(), uniquingKeysWith: { first, _ in first })
    }

    /// "KITE CHANNEL" with the ID "KiteChannel.ca" is Kite Channel.
    static func cased(_ name: String, like id: String) -> String {
        guard name == name.uppercased(), name.contains(where: \.isLetter), id != id.lowercased() else { return name }
        var letters = id.prefix { $0 != "." }.filter { $0.isLetter || $0.isNumber }[...]
        var cased = ""
        for character in name {
            guard character.isLetter || character.isNumber else { cased.append(character); continue }
            guard let next = letters.popFirst(), next.uppercased() == character.uppercased() else { return name }
            cased.append(next)
        }
        return letters.isEmpty ? cased : name
    }

    private final class ChannelReader: NSObject, XMLParserDelegate {
        var found: [(id: String, name: String, logo: URL?)] = []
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
