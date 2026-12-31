import Foundation

// parity: browse.live-versions
/// Which channel a provider's name means, so that copies of one channel
/// find each other: "CA: MP 31" and "CA | Maple Pulse 31 (MP31) [HD]" are
/// both MP31 of Canada.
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
    /// The words of the name itself, without any note.
    let words: [String]

    public init(_ name: String, group: String? = nil, region: String? = Locale.current.region?.identifier) {
        var parser = Parser(name, group: group, region: region)
        key = parser.key()
        title = parser.title()
        quality = parser.quality
        words = parser.words
    }

    /// What one country's guide calls a channel, for a name whose country is known.
    static func key(_ name: String, in country: String) -> String? {
        var parser = Parser(name, group: nil, region: nil)
        parser.country = country
        return parser.key()
    }

    /// Every way a list can write the name behind a key, the usual one first:
    /// "us/foxsports1" is also "fs1". Nil for a feed that carries one event.
    static func names(of key: String) -> (country: String, names: [String])? {
        guard !key.hasPrefix("id:"), let slash = key.firstIndex(of: "/") else { return nil }
        let country = String(key[..<slash])
        var name = key[key.index(after: slash)...].prefix { $0 != "+" }
        if name.first == "=" {
            // a station's own logo, and then the one of its network.
            let parts = name.dropFirst().split(separator: "-").map(String.init)
            return (country, parts.count == 2 ? [parts[0], parts[1] + parts[0], parts[1]] : parts)
        }
        if name.hasSuffix("-west") { name.removeLast(5) }
        // "ITV2 +1" is ITV2, an hour later.
        return (country, others(of: String(name), in: country) + (name.hasSuffix("plus1") ? others(of: String(name.dropLast(5)), in: country) : []))
    }

    private static func others(of base: String, in country: String) -> [String] {
        [base] + (Parser.others[country]?[base] ?? [])
            // one country can have another use for a name that the rest share.
            + (Parser.others[""]?[base] ?? []).filter { Parser.sameIn[country]?[$0] == nil }
            + (Parser.starts[country] ?? []).filter { base.hasPrefix($0.new) }.map { $0.old + base.dropFirst($0.new.count) }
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
        private let hasGroup: Bool
        /// The name's own words, without notes.
        private(set) var words: [String] = []
        /// What sets the feed apart from the channel it is named after: "NBA" in "NBA: VORN (MATCH FEED)".
        private var extras: [String] = []
        private var isWest = false
        private var initials: String?
        private var station: (sign: String, sub: String, network: String)?
        private var stationTitle: String?
        private var isEvent = false

        init(_ name: String, group: String?, region: String?) {
            original = name.trimmingCharacters(in: .whitespaces)
            self.region = region.map { $0 == "GB" ? "uk" : $0.lowercased() }
            hasGroup = group != nil
            let text = ChannelName.plain(name)
            isEvent = Self.namesEvent(text)
            var parts: [String] = []
            for part in text.split(separator: "|") {
                let part = part.trimmingCharacters(in: .whitespaces)
                // "UK: KELP | VIP" and "4K| MELLOW" have a part that is only a note.
                if !part.isEmpty, !takesNote(part) { parts.append(part) }
            }
            guard var body = parts.last else { return }

            let groupCountry = group.flatMap(Self.groupCode)
            if parts.count > 1 {
                let tag = parts[0]
                if Self.states.contains(tag), group.flatMap(Self.country(ofGroup:)) == "us" {
                    // "LA | LAKEVIEW | ABC 3 KQTZ" is not from Laos.
                    country = "us"
                } else if let known = Self.country(tag) {
                    // "TF| KELPO" is in "ES| VERANO".
                    country = groupCountry ?? known
                } else {
                    if !takesCountry(inside: tag), groupCountry == nil { extras.append(tag) }
                    country = groupCountry ?? country
                }
                if parts.count > 2, Self.stationSign(body) == nil { extras += parts[1..<parts.count - 1] }
            }
            if let colon = body.firstIndex(of: ":") {
                let head = String(body[..<colon]).trimmingCharacters(in: .whitespaces)
                let rest = body[body.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                if rest.isEmpty {
                    isEvent = true
                } else if head == "LA", group?.localizedCaseInsensitiveContains("latin") == true {
                    (country, body) = ("lam", rest)
                } else if let known = Self.country(head) {
                    country = groupCountry ?? known
                    body = rest
                } else {
                    // "US-S: OVAL SPORTS 1" is in one list, "US: OVAL SPORTS 1" in the next.
                    if !takesNote(head), !takesCountry(inside: head) { extras.append(head) }
                    // "OVAL PL: OVAL SPORTS 4" in "UK| SPORTS UHD" is not from Poland.
                    country = groupCountry ?? country
                    body = rest
                }
            } else if parts.count == 1, let space = body.firstIndex(of: " "), let known = Self.country(String(body[..<space])),
                      body[..<space].allSatisfy(\.isUppercase) {
                let rest = body[space...].drop { $0 == " " }
                // "GR MIX" is in the group "GREEK", and "FR (STV) KELP" is clear on its own. "IT CROWD" is neither.
                // "CW (KQZW) Harbor City" is a station, and not from Curaçao.
                if Self.stationSign(body) == nil, rest.hasPrefix("(") || group.flatMap(Self.country(ofGroup:)) == known {
                    country = known
                    body = String(rest)
                }
            }
            readStation(body, parts: parts)
            read(body)
            if country == nil { country = group.flatMap(Self.country(ofGroup:)) }
        }

        /// Reads a longer tag that has its country inside: "US-S", "4K-UK" or "MX-QIX".
        private mutating func takesCountry(inside tag: String) -> Bool {
            guard let inside = ChannelName.countryInside(tag) else { return false }
            country = inside
            for word in tag.split(separator: "-") { quality.read(String(word)) }
            // "SP-US" and "ES-C" say no more than the country does. "MX-QIX" is a service.
            let rest = tag.split { !$0.isLetter }.filter { ChannelName.country(String($0)) == nil && $0.count > 2 && !Self.packages.contains($0.lowercased()) }
            if !rest.isEmpty { extras.append(tag) }
            return true
        }

        /// What a provider sells beside its own copies of the same channels.
        private static let packages: Set<String> = ["nowtv", "bbci"]
        private static let states: Set<String> = Set("""
            AL AK AZ AR CA CO CT DE FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY
            """.split(separator: " ").map(String.init))

        // MARK: Answers

        mutating func key() -> String? {
            guard !isEvent else { return nil }
            if let station { return ChannelIdentity.stationKey(station.sign + station.sub, network: station.network) }
            let whole = initials ?? ChannelLogoCatalog.key(for: words.joined(separator: " "))
            // the country first: "CBSSN" is CBS Sports Network where that is on.
            var place = country ?? home([whole, Self.core(whole)])
            var base = Self.base(whole, in: place)
            // most lists put ireland's channels with the ones of the uk.
            if place == "uk", let irish = Self.irish(base) { (place, base) = ("ie", irish) }
            // "006" is a feed of something the name does not say.
            guard base.count > 1, base.contains(where: \.isLetter) else { return nil }
            let extra = extras.map { ChannelLogoCatalog.key(for: $0) }
                // "Chicago Sports Network [CHSN]" says its name twice.
                .filter { !$0.isEmpty && Self.base($0, in: place) != base }.map { "+" + $0 }.joined()
            return "\(place)/\(base)\(isWest ? "-west" : "")\(extra)"
        }

        /// The part of a name that every list writes.
        private static func base(_ name: String, in country: String) -> String {
            var name = name
            // "CA | PINE TV Canada" says where it is twice.
            if let own = ["ca": "canada", "uk": "uk", "us": "usa"][country], name.hasSuffix(own), name.count >= own.count + 2, name != "radiocanada" {
                name.removeLast(own.count)
            }
            return usual(core(name), in: country)
        }

        /// The name without "the" at its start and "channel", "network" or "tv" at its end.
        private static func core(_ name: String) -> String {
            var name = name
            if name.hasPrefix("the"), name.count > 5 { name.removeFirst(3) }
            // providers spell bein sports in many ways.
            for spelling in ["beensports", "beensport", "beinsport"] where name.hasPrefix(spelling) && !name.hasPrefix("beinsports") {
                name = "beinsports" + name.dropFirst(spelling.count)
            }
            // "A&E Network" is A&E, but "MTV" is not M.
            for ending in ["channel", "network", "tv"] where name.hasSuffix(ending) && name.count >= ending.count + 3 {
                name.removeLast(ending.count)
                break
            }
            return name
        }

        /// One name for the channels that lists write in two ways, or that changed their name.
        private static func usual(_ base: String, in country: String) -> String {
            var base = base
            for (old, new) in starts[country] ?? [] where base.hasPrefix(old) && base.count > old.count {
                base = new + base.dropFirst(old.count)
            }
            if country == "ca" { base = canadian(base) }
            return sameIn[country]?[base] ?? same[base] ?? base
        }

        /// The names under each key of `usual`. The empty country has the ones for all.
        static let others: [String: [String: [String]]] = sameIn.merging(["": same]) { own, _ in own }.mapValues { names in
            Dictionary(grouping: names.keys.sorted()) { names[$0]! }
        }

        /// Two ways to start a name: "CITY TV MAPLE BAY" is City Toronto, and "NBCSN Harbor City" is NBC Sports Harbor City.
        static let starts: [String: [(old: String, new: String)]] = [
            "ca": [("iciradiocanadatele", "icitele"), ("citynews247", "citynews"), ("citytv", "city"), ("ctvtwo", "ctv2"),
                   ("hollywoodsuite19", "hollywoodsuite")],
            "us": [("nbcsn", "nbcsports")],
        ]

        /// "CTV Regina Saskatchewan" is CTV Regina.
        private static func canadian(_ base: String) -> String {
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
            "turnerclassic": "tcm", "turnerclassicmovies": "tcm", "espnnews": "espnews", "skycinemapremier": "skycinemapremiere",
            "beinsportsesp": "beinsportsespanol", "beinsportsenespanol": "beinsportsespanol", "beinsportsnespanol": "beinsportsespanol",
            "msnbcmsnow": "msnow",
        ]
        static let sameIn: [String: [String: String]] = [
            "us": [
                "cbssn": "cbssports", "byubrighamyounguniversity": "byu", "cheddarnews": "cheddar", "betjams": "betjamz", "nbcuniverso": "universo",
                "oneamericanewsnetworkoan": "oneamericanews", "oan": "oneamericanews", "homeshopping": "hsn", "homeshoppingnetwork2": "hsn2",
                "lifetimemovies": "lifetimemovie", "lmn": "lifetimemovie", "justicecentral": "justice", "paramountpluswithshowtime": "showtime",
                "showtimefamilyzone": "showtimefamily", "moviechannelextra": "moviechannelxtra", "outsidetelevision": "outside", "viceland": "vice",
                "hallmarkmoviesandmysteries": "hallmarkmystery", "fxmovies": "fxm", "fxmovie": "fxm", "fmc": "familymovieclassics", "up": "uptv",
                "pbsnetworkeastern": "pbs", "pbsnetworkpacific": "pbs-west", "oneamericannews": "oneamericanews", "cnbcnews": "cnbc",
                "foxnewslivenow": "livenowfromfox", "livenowfox": "livenowfromfox", "aljazeera": "aljazeeraenglish", "aljazeeranews": "aljazeeraenglish",
                "tmc": "movie", "tmcthemovie": "movie", "tmcthemoviechannelextra": "moviechannelxtra", "showtimebet": "shoxbet",
                "msgsn1": "msgsn", "msgsportsnet": "msgsn", "msgsportsnet2": "msgsn2", "sportsnetny": "sny", "sportsnetnysny": "sny",
                "sportsnetnewyork": "sny", "chsn": "chicagosports", "t2": "tennischannel2", "nbcsportsphilly": "nbcsportsphiladelphia",
                "nbcsportsphillyplus": "nbcsportsphiladelphiaplus", "willowcricket": "willow", "willowcricketxtra": "willowxtra",
            ],
            "ca": [
                "sportsnetone": "sportsnet1", "bnn": "bnnbloomberg", "muchmusic": "much", "tvontario": "tvo", "tvasports1": "tvasports",
                "todaysshoppingchoice": "shopping", "globalbc": "globalvancouver", "aljazeera": "aljazeeraenglish",
                "globalvancouverbc": "globalvancouver", "icitelegrandmontreal": "icitelemontreal", "icitelequebeccity": "icitelequebec",
            ],
            "uk": [
                "bbc1": "bbcone", "bbc2": "bbctwo", "bbc3": "bbcthree", "bbc4": "bbcfour", "bbcfourcbeebies": "bbcfour", "bbc4cbeebies": "bbcfour",
                "bbcthreecbbc": "bbcthree", "bbc3cbbc": "bbcthree", "itv1london": "itv1", "itvlondon": "itv1", "itvwales": "itv1wales",
                "itvgranada": "itv1granada", "dave": "uanddave", "alibi": "uandalibi", "drama": "uanddrama", "eden": "uandeden", "gold": "uandgold",
                "yesterday": "uandyesterday", "skysyfy": "syfy",
                "aljazeera": "aljazeeraenglish", "skysportspl": "skysportspremierleague", "skysportsmainevents": "skysportsmainevent",
                "premiersport1": "premiersports1", "premiersport2": "premiersports2",
            ],
            "ie": [
                "rte1": "rteone", "rtetwo": "rte2", "rtejunior": "rtejr", "rtenewsnow": "rtenews", "virgin1": "virginmediaone",
                "virgin2": "virginmediatwo", "virgin3": "virginmediathree", "virginone": "virginmediaone", "virgintwo": "virginmediatwo",
                "virginthree": "virginmediathree",
            ],
            "es": ["tvg": "galicia", "tvg2": "galicia2", "tvgalicia": "galicia"],
            "de": ["rtl2": "rtlzwei", "rtlii": "rtlzwei"],
            "pe": ["america": "americatelevision"],
        ]

        private static func irish(_ base: String) -> String? {
            let name = sameIn["ie"]?[base] ?? base
            return name == "tg4" || name == "rtenews" || sameIn["ie"]!.values.contains(name) ? name : nil
        }

        func title() -> String {
            if let stationTitle { return stationTitle }
            guard !isEvent, extras.isEmpty, !words.isEmpty else { return original }
            if let initials { return initials.uppercased() }
            return words.joined(separator: " ") + (isWest ? " West" : "")
        }

        // most lists without country tags are north american, and a list from
        // elsewhere tags none of its channels. so "ESPN" is the one of the us,
        // but only canada has a "TSN".
        /// The country of a name that does not say its own. The whole name
        /// counts too: "Disney" alone is a channel of Russia.
        private func home(_ names: [String]) -> String {
            let found = (names + names.compactMap { Self.same[$0] }).map(ChannelLogoCatalog.shared.lookup)
            // a tuner has no groups, and its channels are the ones of where it stands.
            let isLocal = !hasGroup && region != nil && region != "ca"
            for country in isLocal ? [region, "us"] : ["us", region] {
                if let country, found.contains(where: { $0[country] != nil }) { return country }
            }
            // "Alice" the series is not Alice of Italy, but "TSN" is a channel. canada's is
            // the likely one, and not malta's.
            guard ChannelName.isRare(words) else { return "us" }
            let near = [region, "us"].compactMap { $0 }.flatMap(ChannelLogoCatalog.near)
            return near.first { country in found.contains { $0[country] != nil } } ?? found.first { $0.count == 1 }?.keys.first ?? "us"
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
            // "VORN -" once its note is gone.
            while let last = words.last, ChannelLogoCatalog.key(for: last).isEmpty { words.removeLast() }
            let isAmerican = [nil, "us", "ca", "lam", "mx", "car", "es"].contains(country)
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
                if key.isEmpty || key == whole || key == station?.sign { continue }
                // "Leeds United (2)" is one more feed of the same game, and "(S)" is a provider's mark.
                if key.count == 1, !words.isEmpty {
                    // west where there are coasts, and Wales in "QUV One (W)".
                    if key == "w" { if hasCoasts { isWest = true } else { extras.append(note) } }
                    continue
                }
                // one list marks its canadian channels with their owner: "CA: (GLB) PINE SPARK".
                if Self.marks[country ?? ""]?.contains(key) == true { continue }
                if key.count > 2, key == short { initials = key; continue }
                // "Sportsnet (East)" is the channel Sportsnet East.
                if !hasCoasts, isAmerican, Self.coasts.contains(key) { words.append(note.trimmingCharacters(in: .whitespaces)); continue }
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

        private static let marks: [String: Set<String>] = ["ca": ["ig", "glb", "city", "ph", "sh"], "fr": ["stv"]]
        private static let coasts: Set<String> = ["east", "west", "pacific"]

        /// "AK | NORTHPORT | ABC - KQZN" and "ABC (KQZN) Northport AK" are one station.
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
            // "ABC - KQZN", "ABC (KQZN)", "ABC KQZN" and "ABC 3 KQZN".
            guard networks.contains(first) || first.hasPrefix("my"),
                  let match = body.firstMatch(of: /(?:- *(?:\d+ +)?|\(|^[A-Za-z]+ ?\d* +)([KW][A-Z]{2,3})(?:-?([A-Z]{0,2}\d)\b|(\+)|\b)\)?/),
                  !["WEST", "KIDS", "WILD", "WWE", "KAYO"].contains(match.1) else { return nil }
            return (String(match.1), String(match.2 ?? match.3.map { _ in "plus" } ?? ""), match.range)
        }

        // MARK: Countries

        /// Only a real country's letters. "TY" and "TF" are some provider's own marks.
        private static func country(_ tag: String) -> String? {
            guard let code = ChannelName.country(tag) else { return nil }
            return code.count == 3 || code == "uk" || LiveGroupIcon.isCountry(code) ? code : nil
        }

        /// The code a group's name starts with: "ES| VERANO".
        private static func groupCode(_ group: String) -> String? {
            guard let bar = group.firstIndex(of: "|") else { return nil }
            // one provider's "IR| IRELAND UHD" is not Iran.
            let code = country(String(group[..<bar]))
            return code == "ir" && group.localizedCaseInsensitiveContains("ireland") ? "ie" : code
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

    init(size: Size? = nil) { self.size = size }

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
            // "VORN HD 4K" is the better of the two.
            if let found = Self.sizes[String(part)] { size = max(size ?? found, found) }
        }
    }
}
