import Foundation

// iptv providers often send logos under 300 pixels wide, or none. two public
// collections hold sharp ones, but they know channels by name only, so the
// match must be exact: a soft logo is better than another channel's logo.
/// Finds a sharp logo for a channel by its name.
///
/// The index is `Resources/ChannelLogos.tsv`, from
/// `scripts/channel-logos/build_index.py`. Pictures stay on their own hosts.
public struct ChannelLogoCatalog: Sendable {
    public struct Match: Equatable, Sendable {
        public let url: URL
        /// The logo of the service or league and not the channel itself:
        /// Peacock for "Peacock 12: Lakers at Nets". Better than no logo only.
        public let isSeries: Bool
    }

    public static let shared = ChannelLogoCatalog()

    // keep in step with build_index.py.
    private static let tvLogosRevision = "d32e347bb7c4c640dceec23957802ad9182f58a6"

    /// Sorted rows of key, country and address, searched in place: a
    /// dictionary of 22,000 names would cost far more time and memory.
    private let rows: Data

    private init() {
        rows = Bundle.module.url(forResource: "ChannelLogos", withExtension: "tsv")
            .flatMap { try? Data(contentsOf: $0, options: .alwaysMapped) } ?? Data()
    }

    /// The logo of a channel, by every name that lists give it. `region` is
    /// the viewer's own country, for a feed whose name does not say one.
    public func match(_ channel: LiveChannel, region: String? = Locale.current.region?.identifier) -> Match? {
        let known = ChannelIdentity.names(of: channel.identity)
        let words = known == nil ? [] : ChannelIdentity(channel.serverName, group: channel.group).words
        if let known, let url = address(known.names, in: known.country, as: words) { return Match(url: url, isSeries: false) }
        // one event's feed has no identity, but its name can say whose it is.
        let parsed = ChannelName(channel.serverName)
        if known == nil {
            for key in parsed.keys {
                if let url = address(key, country: parsed.country, region: region, abroad: parsed.travels(key)) { return Match(url: url, isSeries: false) }
            }
        }
        // "LAT" and "CARIB" are many countries.
        if ["lam", "car"].contains(known?.country ?? parsed.country), let url = parsed.rareKeys.lazy.compactMap(onlyAddress).first { return Match(url: url, isSeries: false) }
        for (key, country) in parsed.fallbacks {
            let url = country.map { lookup(key)[$0].flatMap(Self.url) } ?? address(key, country: nil, region: region, abroad: false) ?? onlyAddress(key)
            if let url { return Match(url: url, isSeries: false) }
        }
        for key in parsed.seriesKeys {
            if let url = address(key, country: parsed.country, region: region, abroad: true) { return Match(url: url, isSeries: true) }
        }
        return known.flatMap { family(words, in: $0.country) }.map { Match(url: $0, isSeries: true) }
    }

    /// The channel a longer name starts with: BBC One for "BBC One East".
    private func family(_ words: [String], in country: String) -> URL? {
        // a game is not from the channel of its first team.
        guard words.count > 1, !words.contains(where: { ["vs", "vs.", "v", "at", "@", "-"].contains($0.lowercased()) }) else { return nil }
        for count in (1..<words.count).reversed() {
            let name = Self.key(for: words[..<count].joined())
            // one word alone is a family only when it has local stations or numbers: "Premiere 2".
            guard count > 1 || Self.networks.contains(name) || (country == "ca" && ["city", "global"].contains(name)) || (name.count > 3 && !Self.isGeneric(name) && words[1...].allSatisfy { $0.allSatisfy(\.isNumber) }) else {
                return nil
            }
            for country in Self.near(country) { if let found = best(name, in: country) { return Self.url(found) } }
        }
        return nil
    }

    private static let networks: Set<String> = ["abc", "cbs", "nbc", "fox", "pbs", "cw", "metv", "telemundo", "univision", "unimas", "cbc", "ctv", "itv", "wwe"]

    private static let endings = ["channel", "network", "tv", ""]

    /// The best address for one of a channel's names: from its own country,
    /// from one that gets the same channels, or from abroad.
    private func address(_ names: [String], in country: String, as words: [String]) -> URL? {
        let written = Self.key(for: words.joined())
        for country in Self.near(country) {
            for name in names { if let found = best(name, in: country) { return Self.url(found) } }
            // "NBA TV Canada", when its own country writes it out.
            if let found = lookup(written)[country] { return Self.url(found) }
        }
        for name in names {
            for country in ["int", "us", "uk"] { if let found = best(name, in: country, abroad: written) { return Self.url(found) } }
        }
        // "Mediaset Italia" is one brand, wherever it is from. "Next TV" and "RTL II" are not.
        let long = words.map { Self.key(for: $0) }.filter { $0.count > 2 && $0 != "the" && !Self.endings.contains($0) }
        guard long.count > 1 || long.contains(where: { $0.count > 7 }), written.allSatisfy(\.isLetter),
              !["sky", "rtl"].contains(where: written.hasPrefix), Self.travels(written, as: written) else { return nil }
        let found = lookup(written).sorted { $0.key < $1.key }.map(\.value)
        return (found.first { $0.hasPrefix("t:") } ?? found.first).flatMap(Self.url)
    }

    /// One country's address for a name with any ending. `abroad` is the whole name of a channel from elsewhere.
    private func best(_ name: String, in country: String, abroad: String? = nil) -> String? {
        // the ending first: "CBS Sports" alone is a brand, and "NFL" is the league.
        let found = Self.endings.flatMap { ending in
            ["", "the"].compactMap { the -> String? in
                let key = the + name + ending
                if let abroad, !Self.travels(key, as: abroad, ending, isInternational: country == "int") { return nil }
                return lookup(key)[country]
            }
        }
        // this collection has one hand and one size, so its logos look alike.
        return found.first { $0.hasPrefix("t:") } ?? found.first
    }

    /// The country itself, and those that get the same channels.
    static func near(_ country: String) -> [String] {
        if ChannelName.latin.contains(country) { return [country, "lam"] }
        return [country] + (["uk": ["ie"], "ie": ["uk"], "us": ["ca"], "ca": ["us"], "at": ["de"], "ch": ["de"], "be": ["nl", "fr"]][country] ?? [])
    }

    /// Whether a channel of another country with this key is likely the same one.
    private static func travels(_ key: String, as written: String, _ ending: String = "", isInternational: Bool = false) -> Bool {
        // "Fe" of Mexico is not FETV, and "Anime TV" is not Anime Network.
        guard written.hasPrefix(key) || (key.count > 6 && !endings.contains { !$0.isEmpty && $0 != ending && written.hasSuffix($0) }) else { return false }
        // a brand such as MTV or Eurosport 1 looks the same abroad. "Canal 5" and "RTL 4" do not.
        return (isInternational || key.allSatisfy(\.isLetter) || key.filter(\.isLetter).count > 7) && !isGeneric(key)
    }

    private static func isGeneric(_ key: String) -> Bool { ["canal", "channel", "kanal", "television"].contains(where: key.hasPrefix) }

    private func address(_ key: String, country: String?, region: String?, abroad: Bool) -> URL? {
        // "24/7" and "100" are hardly channels without their country.
        guard key.count > 1, country != nil || !key.allSatisfy(\.isNumber) else { return nil }
        let found = lookup(key)
        guard !found.isEmpty else { return nil }
        var order: [String] = []
        if let country {
            order = [country]
            if ChannelName.latin.contains(country) { order.append("lam") }
            // a brand such as MTV or Eurosport 1 looks the same abroad. "Canal 5" and "RTL 4" do not.
            if abroad, key.allSatisfy(\.isLetter) || key.filter(\.isLetter).count > 7, !Self.isGeneric(key) {
                order += ["int", "us", "uk"]
            }
        } else {
            order = [region.map(Self.code), "us", "uk", "int"].compactMap { $0 }
        }
        return order.lazy.compactMap { found[$0] }.first.flatMap(Self.url)
    }

    // "Alice" the series is not Alice of Italy, but nobody else is "TSN 1".
    /// The address of a name that no country near the viewer has and only one other does.
    private func onlyAddress(_ key: String) -> URL? {
        let found = lookup(key)
        return found.count == 1 ? found.values.first.flatMap(Self.url) : nil
    }

    private static func code(_ region: String) -> String { region == "GB" ? "uk" : region.lowercased() }

    static func url(_ address: String) -> URL? {
        let rest = address.dropFirst(2)
        return switch address.prefix(2) {
        case "t:": URL(string: "https://cdn.jsdelivr.net/gh/tv-logo/tv-logos@\(tvLogosRevision)/countries/\(rest).png")
        case "i:": URL(string: "https://i.imgur.com/\(rest)")
        case "w:": URL(string: "https://upload.wikimedia.org/wikipedia/commons/\(rest)")
        default: nil
        }
    }

    /// Every address for one key, by country.
    func lookup(_ key: String) -> [String: String] {
        let wanted = Array(key.utf8) + [0x09]
        return rows.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) in
            func lineStart(_ index: Int) -> Int {
                var start = index
                while start > 0, bytes[start - 1] != 0x0A { start -= 1 }
                return start
            }
            var low = 0, high = bytes.count
            while low < high {
                let start = lineStart((low + high) / 2)
                if bytes[start...].prefix(wanted.count).lexicographicallyPrecedes(wanted) {
                    low = (bytes[start...].firstIndex(of: 0x0A) ?? bytes.count - 1) + 1
                } else {
                    high = start
                }
            }
            var found: [String: String] = [:]
            while low < bytes.count, bytes[low...].starts(with: wanted) {
                let end = bytes[low...].firstIndex(of: 0x0A) ?? bytes.count
                let fields = String(decoding: bytes[low..<end], as: UTF8.self).split(separator: "\t")
                if fields.count == 3 { found[String(fields[1])] = String(fields[2]) }
                low = end + 1
            }
            return found
        }
    }

    /// The name with only its letters and digits. The same steps as `key` in build_index.py.
    static func key(for name: String) -> String {
        let plain = name.replacingOccurrences(of: "℠", with: " ").decomposedStringWithCompatibilityMapping.lowercased()
        var key = ""
        for scalar in plain.unicodeScalars {
            switch scalar {
            case "a"..."z", "0"..."9": key.unicodeScalars.append(scalar)
            case "&": key += "and"
            case "+": key += "plus"
            default: break
            }
        }
        return key
    }
}

// parity: settings.channel-logos
/// What a provider's channel name says: "UK | Sky Cinema Comedy [UHD]" is
/// Sky Cinema Comedy, from the UK.
struct ChannelName {
    private(set) var country: String?
    /// The country comes from a part of a longer tag, so it can be wrong.
    private(set) var isCountryGuessed = false
    /// The names to look for, best first.
    private(set) var keys: [String] = []
    private(set) var seriesKeys: [String] = []
    /// The keys of the whole names, with nothing added or left out.
    private(set) var fullKeys: [String] = []
    /// Those of two words, a long word, or with a number or a plus. Few channels share such a name.
    private(set) var rareKeys: [String] = []
    /// Looser names for a 4K feed, tried after its own, some in one country only.
    private(set) var fallbacks: [(key: String, country: String?)] = []

    init(_ name: String) {
        let name = Self.plain(name)
        var parts = name.split(separator: "|").map { $0.trimmingCharacters(in: .whitespaces) }
        parts.removeAll { ChannelLogoCatalog.key(for: Self.withoutTags($0)).isEmpty }
        guard var body = parts.last else { return }
        if parts.count > 1 {
            country = Self.country(parts[0])
            if country == nil { (country, isCountryGuessed) = (Self.countryInside(parts[0]), true) }
        }

        // "NBA: ESPN" and "NFL 02: 8:15PM Patriots at Chiefs" both name the channel around the colon.
        var before: String?
        if let colon = body.firstIndex(of: ":") {
            let head = String(body[..<colon]), rest = body[body.index(after: colon)...].trimmingCharacters(in: .whitespaces)
            if let known = Self.country(head) {
                (country, isCountryGuessed) = (known, false)
                body = rest
            } else {
                before = head
                if !rest.isEmpty { body = rest }
            }
        }

        // Sky Sport uses the same numbers in Germany and New Zealand.
        // Only trust a known country note. Other short notes include "(SD)".
        if country == nil || isCountryGuessed, body.contains(/(?i)\(nz\)|\[nz\]/) {
            (country, isCountryGuessed) = ("nz", false)
        }

        // a local station: "AK | FAIRBANKS | ABC - KATN" or "ABC (KABC) Los Angeles CA".
        if let station = body.firstMatch(of: /(?:- *|\()([KW][A-Z]{2,3})\b/), station.1 != "WEST" {
            // the first part is a state here, and CA is not Canada.
            (country, isCountryGuessed) = ("us", false)
            keys.append(String(station.1).lowercased())
            add(String(body[..<station.range.lowerBound]))
        }
        add(body)
        addInitials(body)
        if country == nil, name.contains(/(?i)\b(?:4k|8k|uhd)\b/) { addFallbacks(body) }
        if let before { addSeries(before) }
        if parts.count > 1, Self.country(parts[0]) == nil {
            // "US (ESPN+ 12)" is a feed of ESPN+.
            if let feed = parts[0].firstMatch(of: /[\(\[]([^\)\]]*\d)[\)\]]/) { addSeries(String(feed.1)) }
            addSeries(parts[0])
        }
    }

    /// Whether a channel of another country with this key is likely the same one.
    func travels(_ key: String) -> Bool {
        // "Fe" of Mexico is not FETV.
        key.count > 6 || fullKeys.contains { $0.hasPrefix(key) }
    }

    private mutating func add(_ name: String) {
        let bare = Self.withoutTags(name), key = ChannelLogoCatalog.key(for: bare)
        guard key.count > 1 else { return }
        fullKeys.append(key)
        if Self.isRare(bare.split(separator: " ").map(String.init)) { rareKeys.append(key) }
        var found = [key]
        // Providers spell beIN SPORTS 1 as "Bee n Sport 1". Keep the exact feed number.
        if let feed = key.wholeMatch(of: /(?:beensports?|beinsport)([0-9]+)/) {
            found.append("beinsports\(feed.1)")
        }
        for ending in ["tv", "channel", "network"] {
            if key.hasSuffix(ending) {
                if key.count > ending.count + 2 { found.append(String(key.dropLast(ending.count))) }
            } else {
                found.append(key + ending)
            }
        }
        found.append(key.hasPrefix("the") ? String(key.dropFirst(3)) : "the" + key)
        keys += found.filter { !keys.contains($0) }
    }

    // most notes in brackets are a coast, a language or a date, and some of those
    // are channels too, so only the name's own initials count.
    /// "Cable Pulse 24 (CP24)" is CP24 to everybody else.
    private mutating func addInitials(_ name: String) {
        let words = Self.withoutTags(name).split { !$0.isASCII || !($0.isLetter || $0.isNumber) }
        let initials = words.map { $0.first?.isNumber == true ? String($0) : String($0.prefix(1)) }.joined().lowercased()
        guard initials.count > 2, !keys.contains(initials) else { return }
        for note in name.matches(of: /[\(\[]([^\)\]]*)[\)\]]/) where ChannelLogoCatalog.key(for: String(note.1)) == initials {
            keys.append(initials)
            return
        }
    }

    // providers put one "4K UHD" picture on a whole group of these, so their own
    // picture says nothing and a looser match beats it.
    /// "Sky Sports 1 4K" is Sky Sports, and "Now HK Sports 4K" is Now Sports 4K of Hong Kong.
    private mutating func addFallbacks(_ name: String) {
        let bare = Self.withoutTags(name), key = ChannelLogoCatalog.key(for: bare)
        guard key.count > 2, !Self.isPlainLive(key) else { return }
        fallbacks.append((key + "4k", nil))
        let words = bare.split(separator: " ").map(String.init)
        // in a name of capitals only, "IN" and "IT" are words.
        if words.count > 2, bare != bare.uppercased() {
            for (index, word) in words.enumerated() where word.count == 2 && word == word.uppercased() && EPGDirectory.countries.contains(word.lowercased()) {
                let rest = ChannelLogoCatalog.key(for: (words[..<index] + words[(index + 1)...]).joined(separator: " "))
                fallbacks += [(rest + "4k", word.lowercased()), (rest, word.lowercased())]
            }
        }
        // few names are 4K feeds, so a shorter one than in `rareKeys` is still rare.
        if key.count > 6 { fallbacks.append((key, nil)) }
        let brand = ChannelLogoCatalog.key(for: bare.replacing(/\s*\d+\s*$/, with: ""))
        if brand != key, brand.count > 2 { fallbacks.append((brand, nil)) }
    }

    /// "Peacock 12" is one of many numbered feeds of Peacock.
    private mutating func addSeries(_ name: String) {
        let key = ChannelLogoCatalog.key(for: Self.withoutTags(name).replacing(/\s*\d+\s*$/, with: ""))
        // "PRIME| BBC EARTH" is a provider's best copy.
        guard key.count > 2, key != "prime" else { return }
        // the network has no numbered feeds, and the service does.
        if key == "paramount" { seriesKeys.append("paramountplus") }
        seriesKeys += [key, key + "tv", key + "network"]
    }

    /// Two words, a long word, or a number or a plus: few channels share such a name.
    static func isRare(_ words: [String]) -> Bool {
        let words = words.filter { $0.lowercased() != "the" }, key = ChannelLogoCatalog.key(for: words.joined())
        let named = words.count { $0.contains(where: \.isLetter) }
        return named > 1 || (named == 1 && !isPlainLive(key) && (key.count > 7 || words.joined().contains { $0.isNumber || $0 == "+" }))
    }

    /// "4K Live 2" is any provider's feed, not Live 2 of Singapore.
    private static func isPlainLive(_ key: String) -> Bool { key.filter(\.isLetter) == "live" }

    /// The name in plain letters: providers write "RAW" and "HD" small and raised, as in "MTV ᴿᴬᵂ".
    static func plain(_ name: String) -> String {
        guard !name.utf8.allSatisfy({ $0 < 0x80 }) else { return name }
        return name.replacing(/[℠®™]/, with: " ").precomposedStringWithCompatibilityMapping
    }

    /// The name without the picture size, the coast and notes in brackets.
    static func withoutTags(_ name: String) -> String {
        name.replacing(/[\(\[][^\)\]]*[\)\]]/, with: " ")
            .replacing(/(?i)\b(?:hd|fhd|uhd|sd|4k|8k|hevc|h\.?26[45]|raw|vip|720p|1080p|2160p|50fps|60fps)\b/, with: " ")
            .replacing(/(?i)\s+(?:east|west)\s*$/, with: "")
    }

    static func country(_ tag: String) -> String? {
        let tag = tag.trimmingCharacters(in: .whitespaces).lowercased()
        if let known = tags[tag] { return known }
        return tag.count == 2 && tag.allSatisfy { $0.isASCII && $0.isLetter } ? tag : nil
    }

    /// The country in a longer tag: "DAZN CA", "MX-VIX" or "US-Music Choice".
    static func countryInside(_ tag: String) -> String? {
        let words = tag.split { !$0.isLetter }.map(String.init)
        guard words.count > 1 else { return nil }
        // small letters are words: "Die Welt in HD" is not from India.
        return [words[words.count - 1], words[0]].lazy.filter { $0 == $0.uppercased() }.compactMap { word in
            let code = word.lowercased()
            return tags[code] ?? (EPGDirectory.countries.contains(code) ? code : nil)
        }.first
    }

    static let latin: Set<String> = ["ar", "bo", "cl", "co", "cr", "cu", "do", "ec", "gt", "hn", "lam", "mx", "ni", "pa", "pe", "pr", "py", "sv", "uy", "ve"]

    /// The tags that are not a country's own two letters.
    private static let tags = [
        "usa": "us", "gb": "uk", "sp-uk": "uk", "can": "ca", "ca-fr": "ca", "aus": "au", "arg": "ar", "mex": "mx", "ecu": "ec",
        "nic": "ni", "r.do": "do", "lat": "lam", "latam": "lam", "car": "car", "cur": "car", "carib-amp": "car", "carib-hub": "car", "carib": "car", "caribbean": "car", "ire": "ie",
        "ger": "de", "ita": "it", "esp": "es", "fra": "fr", "por": "pt", "bra": "br", "ind": "in", "tur": "tr", "pol": "pl",
        "australia": "au", "canada": "ca", "mexico": "mx",
    ]
}
