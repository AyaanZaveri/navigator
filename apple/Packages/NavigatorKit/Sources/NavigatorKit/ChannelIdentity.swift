import Foundation

// parity: browse.live-versions
/// Which channel a provider's name means, so that copies of one channel
/// find each other: "CA: CP 24" and "CA | Cable Pulse 24 (CP24) [HD]" are
/// both CP24 of Canada.
///
/// A wrong match hides a channel, and a missed one only leaves two rows, so
/// every word that is not surely a note about the picture counts.
public struct ChannelIdentity: Hashable, Sendable {
    /// The same for every copy. Nil for a feed that carries one event, since
    /// two providers number those as they like.
    public let key: String?
    /// The name without the country, the picture size and the provider's marks.
    public let title: String
    public let quality: ChannelQuality

    public init(_ name: String, group: String? = nil, region: String? = Locale.current.region?.identifier) {
        var parser = Parser(name, group: group, region: region)
        key = parser.key()
        title = parser.title()
        quality = parser.quality
    }

    /// What one country's guide calls a channel, for a name whose country is known.
    static func key(_ name: String, in country: String) -> String? {
        var parser = Parser(name, group: nil, region: nil)
        parser.country = country
        return parser.key()
    }

    /// The key of a local station. One sign can carry two networks, such as ABC and FOX.
    static func stationKey(_ sign: String, network: String) -> String {
        "us/=\(sign.lowercased())-\(network.prefix { $0.isLetter }.lowercased())"
    }

    private struct Parser {
        var country: String?
        private(set) var quality = ChannelQuality()
        private let original: String
        private let region: String?
        /// The name's own words, without notes.
        private var words: [String] = []
        /// What sets the feed apart from the channel it is named after: "NBA" in "NBA: ESPN (GAMES ONLY)".
        private var extras: [String] = []
        private var isWest = false
        private var initials: String?
        private var station: (sign: String, sub: String, network: String)?
        private var stationTitle: String?
        private var isEvent = false

        init(_ name: String, group: String?, region: String?) {
            original = name.trimmingCharacters(in: .whitespaces)
            self.region = region?.lowercased()
            let text = ChannelName.plain(name)
            isEvent = Self.namesEvent(text)
            var parts: [String] = []
            for part in text.split(separator: "|") {
                let part = part.trimmingCharacters(in: .whitespaces)
                // "UK: EDEN | VIP" and "4K| RELAX" have a part that is only a note.
                if !part.isEmpty, !takesNote(part) { parts.append(part) }
            }
            guard var body = parts.last else { return }

            let groupCountry = group.flatMap(Self.groupCode)
            if parts.count > 1 {
                let tag = parts[0]
                if let known = Self.country(tag) {
                    // "TF| CUATRO" is in "ES| TELEFONICA".
                    country = groupCountry ?? known
                } else if let inside = ChannelName.countryInside(tag) {
                    country = inside
                    for word in tag.split(separator: "-") { quality.read(String(word)) }
                    // "SP-US" and "ES-C" say no more than the country does. "MX-VIX" is a service.
                    let rest = tag.split { !$0.isLetter }.filter { ChannelName.country(String($0)) == nil && $0.count > 2 }
                    if !rest.isEmpty { extras.append(tag) }
                } else if let groupCountry {
                    country = groupCountry
                } else {
                    extras.append(tag)
                }
                if parts.count > 2, Self.stationSign(body) == nil { extras += parts[1..<parts.count - 1] }
            }
            if let colon = body.firstIndex(of: ":") {
                let head = String(body[..<colon]).trimmingCharacters(in: .whitespaces)
                let rest = body[body.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                if rest.isEmpty {
                    isEvent = true
                } else if let known = Self.country(head) {
                    country = groupCountry ?? known
                    body = rest
                } else if takesNote(head) {
                    body = rest
                } else {
                    extras.append(head)
                    body = rest
                }
            }
            readStation(body, parts: parts)
            read(body)
            if country == nil { country = group.flatMap(Self.country(ofGroup:)) }
        }

        // MARK: Answers

        mutating func key() -> String? {
            guard !isEvent else { return nil }
            if let station { return ChannelIdentity.stationKey(station.sign + station.sub, network: station.network) }
            var base = initials ?? ChannelLogoCatalog.key(for: words.joined(separator: " "))
            if base.hasPrefix("the"), base.count > 5 { base.removeFirst(3) }
            // providers spell bein sports in many ways.
            for spelling in ["beensports", "beensport", "beinsport"] where base.hasPrefix(spelling) && !base.hasPrefix("beinsports") {
                base = "beinsports" + base.dropFirst(spelling.count)
            }
            // "A&E Network" is A&E, but "MTV" is not M.
            for ending in ["channel", "network", "tv"] where base.hasSuffix(ending) && base.count >= ending.count + 3 {
                base.removeLast(ending.count)
                break
            }
            // "006" is a feed of something the name does not say.
            guard base.count > 1, base.contains(where: \.isLetter) else { return nil }
            base = Self.usual(base, in: country)
            let extra = extras.map { ChannelLogoCatalog.key(for: $0) }.filter { !$0.isEmpty }.map { "+" + $0 }.joined()
            return "\(country ?? home(base))/\(base)\(isWest ? "-west" : "")\(extra)"
        }

        /// One name for the channels that lists write in two ways, or that changed their name.
        private static func usual(_ base: String, in country: String?) -> String {
            var base = base
            if country == "ca" { base = canadian(base) }
            return country.flatMap { sameIn[$0]?[base] } ?? same[base] ?? base
        }

        /// "CITY TV TORONTO" is City Toronto, and "CTV Regina Saskatchewan" is CTV Regina.
        private static func canadian(_ base: String) -> String {
            var base = base
            for (long, short) in [("iciradiocanadatele", "icitele"), ("citynews247", "citynews"), ("citytv", "city"), ("ctvtwo", "ctv2")]
            where base.hasPrefix(long) && base.count > long.count {
                base = short + base.dropFirst(long.count)
            }
            guard let network = ["ctv2", "ctv", "cbc", "global"].first(where: base.hasPrefix) else { return base }
            for ending in ["saskatchewan", "ontario", "alberta", "manitoba", "quebec", "newbrunswick", "princeedwardisland", "northwestterritories", "news"]
            where base.hasSuffix(ending) && base.count > network.count + ending.count {
                return String(base.dropLast(ending.count))
            }
            return base
        }

        // the left side is the key of a name, without "the", "channel", "network" and "tv" at its ends.
        private static let same: [String: String] = [
            "fs1": "foxsports1", "fs2": "foxsports2", "natgeo": "nationalgeographic", "nationalgeo": "nationalgeographic",
            "natgeowild": "nationalgeographicwild", "americanheroes": "americanhero", "ahc": "americanhero", "nick": "nickelodeon",
            "nickjunior": "nickjr", "disneyjunior": "disneyjr", "crimeinvestigation": "crimeandinvestigation",
            "crimeplusinvestigation": "crimeandinvestigation", "h2": "history2", "history2h2": "history2", "msnbc": "msnow",
            "turnerclassic": "tcm", "turnerclassicmovies": "tcm", "espnnews": "espnews",
        ]
        private static let sameIn: [String: [String: String]] = [
            "us": [
                "cbssn": "cbssports", "byubrighamyounguniversity": "byu", "cheddarnews": "cheddar", "betjams": "betjamz", "nbcuniverso": "universo",
                "oneamericanewsnetworkoan": "oneamericanews", "oan": "oneamericanews", "homeshopping": "hsn", "homeshoppingnetwork2": "hsn2",
                "lifetimemovies": "lifetimemovie", "lmn": "lifetimemovie", "justicecentral": "justice", "paramountpluswithshowtime": "showtime",
                "showtimefamilyzone": "showtimefamily", "moviechannelextra": "moviechannelxtra", "outsidetelevision": "outside", "viceland": "vice",
                "hallmarkmoviesandmysteries": "hallmarkmystery", "fxmovies": "fxm", "pbsnetworkeastern": "pbs", "pbsnetworkpacific": "pbs-west",
            ],
            "ca": [
                "sportsnetone": "sportsnet1", "bnn": "bnnbloomberg", "muchmusic": "much", "tcmcanada": "tcm", "tvontario": "tvo", "h2canada": "history2",
                "todaysshoppingchoice": "shopping", "weathernetworkcanada": "weather", "discoverycanada": "discovery", "globalbc": "globalvancouver",
                "globalvancouverbc": "globalvancouver", "icitelegrandmontreal": "icitelemontreal", "icitelequebeccity": "icitelequebec",
            ],
            "uk": [
                "bbc1": "bbcone", "bbc2": "bbctwo", "bbc3": "bbcthree", "bbc4": "bbcfour", "bbcfourcbeebies": "bbcfour", "bbc4cbeebies": "bbcfour",
                "bbcthreecbbc": "bbcthree", "bbc3cbbc": "bbcthree", "itv1london": "itv1", "itvlondon": "itv1", "itvwales": "itv1wales",
                "itvgranada": "itv1granada", "dave": "uanddave", "alibi": "uandalibi", "drama": "uanddrama", "eden": "uandeden", "gold": "uandgold",
                "yesterday": "uandyesterday", "skysyfy": "syfy", "rte1": "rteone", "rtetwo": "rte2", "rtejunior": "rtejr", "virgin1": "virginmediaone",
                "virgin2": "virginmediatwo", "virgin3": "virginmediathree",
            ],
        ]

        func title() -> String {
            if let stationTitle { return stationTitle }
            guard !isEvent, extras.isEmpty, !words.isEmpty else { return original }
            if let initials { return initials.uppercased() }
            return words.joined(separator: " ") + (isWest ? " West" : "")
        }

        // most lists without country tags are north american, and a list from
        // elsewhere tags none of its channels. so "ESPN" is the one of the us,
        // but only canada has a "TSN 1".
        /// The country of a name that does not say its own.
        private func home(_ base: String) -> String {
            let found = ChannelLogoCatalog.shared.lookup(base)
            if found["us"] != nil { return "us" }
            if let region = region.map({ $0 == "gb" ? "uk" : $0 }), found[region] != nil { return region }
            return found.count == 1 ? found.keys.first! : "us"
        }

        // MARK: Reading

        private static func namesEvent(_ text: String) -> Bool {
            let lower = text.lowercased()
            if lower.contains("no event") || lower.contains("ppv") { return true }
            // a date, such as 2026-12-31.
            var digits = 0, dashes = 0
            for byte in lower.utf8 {
                switch byte {
                case 0x30...0x39: digits += 1
                case 0x2D where digits == 4 && dashes == 0 || digits == 6 && dashes == 1: dashes += 1
                default: (digits, dashes) = (0, 0)
                }
                if digits == 8, dashes == 2 { return true }
            }
            return false
        }

        /// Reads a part that is only about the picture. False when it says something else.
        private mutating func takesNote(_ text: String) -> Bool {
            let found = text.split { $0 == " " || $0 == "/" || $0 == "-" }.map(String.init)
            guard !found.isEmpty, found.allSatisfy({ ChannelQuality.isNote($0) }) else { return false }
            for word in found { quality.read(word) }
            return true
        }

        private mutating func read(_ body: String) {
            var bare = "", note: String?
            var notes: [String] = []
            for character in body {
                switch character {
                case "(", "[": note = note ?? ""
                case ")", "]":
                    if let found = note { notes.append(found) }
                    note = nil
                    bare.append(" ")
                default: if note != nil { note?.append(character) } else { bare.append(character) }
                }
            }
            for word in bare.split(whereSeparator: \.isWhitespace) {
                let word = String(word)
                // the show is named after the word.
                if ChannelQuality.isNote(word), words.last?.lowercased() != "wwe" { quality.read(word) } else { words.append(word) }
            }
            // "ESPN -" once its note is gone.
            while let last = words.last, ChannelLogoCatalog.key(for: last).isEmpty { words.removeLast() }
            let isAmerican = [nil, "us", "ca"].contains(country)
            // "Sportsnet East" and "Bally Sports West" are channels of their own.
            let hasCoasts = isAmerican && !words.contains { word in ["sport", "tsn"].contains { word.lowercased().hasPrefix($0) } }
            if hasCoasts, words.count > 1, let last = words.last?.lowercased(), Self.coasts.contains(last),
               !["middle", "far", "south", "north", "wild"].contains(words[words.count - 2].lowercased()) {
                isWest = last != "east"
                words.removeLast()
            }
            let whole = ChannelLogoCatalog.key(for: words.joined(separator: " "))
            let short = words.flatMap { $0.split { !($0.isLetter || $0.isNumber) } }
                .map { $0.first?.isNumber == true ? String($0) : String($0.prefix(1)) }.joined().lowercased()
            for note in notes {
                let key = ChannelLogoCatalog.key(for: note)
                let noteWords = note.split { $0 == " " || $0 == "/" }.map(String.init)
                // "Ipswich Town (2)" is one more feed of the same game.
                if key.isEmpty || key == whole || (key.count == 1 && key.first?.isNumber == true && !words.isEmpty) { continue }
                if key == station?.sign { continue }
                // one list marks its canadian channels with their owner: "CA: (GLB) ABC SPARK".
                if country == "ca", Self.owners.contains(key) { continue }
                if key.count > 2, key == short { initials = key; continue }
                if noteWords.allSatisfy({ ChannelQuality.isNote($0) || (hasCoasts && Self.coasts.contains($0.lowercased())) }) {
                    for word in noteWords {
                        if Self.coasts.contains(word.lowercased()) { isWest = word.lowercased() != "east" } else { quality.read(word) }
                    }
                } else if let known = Self.country(note), country == nil || country == known || country == "lam" {
                    country = known
                } else {
                    extras.append(note)
                }
            }
        }

        private static let owners: Set<String> = ["ig", "glb", "city", "ph", "sh"]
        private static let coasts: Set<String> = ["east", "west", "pacific"]

        /// "AK | FAIRBANKS | ABC - KATN" and "ABC (KATN) Fairbanks AK" are one station.
        private mutating func readStation(_ body: String, parts: [String]) {
            guard let found = Self.stationSign(body) else { return }
            station = (found.sign.lowercased(), found.sub.lowercased(), body)
            country = "us"
            extras = []
            if body[found.range].hasPrefix("(") {
                stationTitle = Self.withoutNotes(body)
            } else {
                let network = body.prefix { $0 != "-" }.replacing(found.sign, with: "").trimmingCharacters(in: .whitespaces)
                let city = parts.count > 2 ? parts[1].split(separator: " ").map { $0.count > 2 ? $0.capitalized : String($0) }.joined(separator: " ") : nil
                stationTitle = ([Self.withoutNotes(network), "(\(found.sign)\(found.sub.isEmpty ? "" : found.sub == "plus" ? "+" : "-" + found.sub))"] + [city].compactMap { $0 })
                    .joined(separator: " ")
            }
        }

        private static func withoutNotes(_ text: String) -> String {
            text.split(separator: " ").filter { !ChannelQuality.isNote(String($0)) }.joined(separator: " ")
        }

        private static let networks: Set<String> = [
            "abc", "cbs", "nbc", "fox", "cw", "pbs", "ion", "mynetworktv", "mytv", "independent", "ind", "telemundo", "univision", "unimas",
        ]

        private static func stationSign(_ body: String) -> (sign: String, sub: String, range: Range<String.Index>)? {
            // a sign alone is not enough: "KIDS" and "WWE" look like one.
            let first = body.prefix { $0.isLetter }.lowercased()
            guard networks.contains(first) || first.hasPrefix("my"), let match = body.firstMatch(of: /(?:- *|\(|^[A-Za-z]+ )([KW][A-Z]{2,3})(?:-?([A-Z]{0,2}\d)\b|(\+)|\b)\)?/),
                  !["WEST", "KIDS", "WILD"].contains(match.1) else { return nil }
            return (String(match.1), String(match.2 ?? match.3.map { _ in "plus" } ?? ""), match.range)
        }

        // MARK: Countries

        /// Only a real country's letters. "TY" and "TF" are some provider's own marks.
        private static func country(_ tag: String) -> String? {
            guard let code = ChannelName.country(tag) else { return nil }
            return code.count == 3 || code == "uk" || LiveGroupIcon.isCountry(code) ? code : nil
        }

        /// The code a group's name starts with: "ES| TELEFONICA".
        private static func groupCode(_ group: String) -> String? {
            guard let bar = group.firstIndex(of: "|") else { return nil }
            return country(String(group[..<bar]))
        }

        private static func country(ofGroup group: String) -> String? {
            guard case let .flag(code) = LiveGroupIcon(.named(group)) else { return nil }
            return code.hasPrefix("gb") ? "uk" : code
        }
    }
}

/// What a channel's name says about its picture.
public struct ChannelQuality: Hashable, Sendable {
    public enum Size: Int, Comparable, Sendable {
        case standard, high, full, ultra
        public static func < (one: Size, other: Size) -> Bool { one.rawValue < other.rawValue }
    }

    /// Nil when the name does not say, which is usually HD.
    public private(set) var size: Size?

    public var label: String? {
        switch size {
        case .standard: "SD"
        case .high: "HD"
        case .full: "Full HD"
        case .ultra: "4K"
        case nil: nil
        }
    }

    // a phone shows no more than full hd, and a 4k feed is the first to stall.
    // so 4k is a choice, not the start.
    /// The order to try the copies of one channel in.
    var rank: Int {
        switch size {
        case .full: 3
        case .high, nil: 2
        case .ultra: 1
        case .standard: 0
        }
    }

    private static let sizes: [String: Size] = [
        "sd": .standard, "lq": .standard, "hd": .high, "720p": .high, "fhd": .full, "1080p": .full, "1920p": .full,
        "uhd": .ultra, "4k": .ultra, "8k": .ultra, "2160p": .ultra, "3840p": .ultra,
    ]
    private static let others: Set<String> = ["hevc", "h264", "h265", "h.264", "h.265", "raw", "vip", "50fps", "60fps", "30fps"]

    private static func plain(_ word: String) -> String { word.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "*,")) }

    /// "HD", "FHD*" and "UHD/4K" are only about the picture.
    static func isNote(_ word: String) -> Bool {
        let parts = plain(word).split(separator: "/")
        return !parts.isEmpty && parts.allSatisfy { sizes[String($0)] != nil || others.contains(String($0)) }
    }

    mutating func read(_ word: String) {
        for part in Self.plain(word).split(separator: "/") {
            // "TVN HD 4K" is the better of the two.
            if let found = Self.sizes[String(part)] { size = max(size ?? found, found) }
        }
    }
}
