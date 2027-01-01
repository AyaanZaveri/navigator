import Foundation

/// What stands beside a channel group in the list: a country's flag when
/// the group names one, else a Lucide icon for its subject.
///
/// Providers name groups as they like: "USA SPORTS", "CA MAPLE+ EVENTS",
/// "ESPAÑA", "FILIPINO", "24/7 | E-H". A country wins over a subject, since
/// the list sorts by country and a column of trophies says nothing.
public enum LiveGroupIcon: Hashable, Sendable {
    /// The flag's file code, such as "us" or "gb-sct".
    case flag(String)
    case symbol(Lucide)

    public init(_ group: LiveChannelGroup) {
        self = switch group {
        case .all: .symbol(.layoutGrid)
        case .favorites: .symbol(.star)
        case .category(.news): .symbol(.newspaper)
        case .category(.sports): .symbol(.trophy)
        case .category(.movies): .symbol(.clapperboard)
        case .category(.kids): .symbol(.toyBrick)
        case let .named(name): Self.named(name)
        }
    }

    /// Every flag the app must have a picture of.
    static var flags: Set<String> { Set(places.values).union(peoples.values).union(codes.values) }

    static func isCountry(_ code: String) -> Bool { codes[code] != nil }

    private static func named(_ name: String) -> LiveGroupIcon {
        let plain = name.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).lowercased()
        let words = plain.split { !$0.isLetter && !$0.isNumber }.map(String.init)
        // one provider's "IR| IRELAND UHD" is not Iran.
        if let first = words.first, let code = codes[first], !(first == "ir" && words.contains("ireland")) {
            // "GR | SPORTS" is a code, but "IT" or "NO" before a space can be a word.
            let rest = plain.trimmingCharacters(in: .whitespaces).dropFirst(first.count).drop { $0 == " " }
            if clearCodes.contains(first) || rest.first.map({ "|:/>-•".contains($0) }) == true { return .flag(code) }
        }
        // a place before a language: "English Canada" is Canada.
        if let code = find(places, in: words) ?? find(peoples, in: words) { return .flag(code) }
        for (icon, subjects) in subjects where words.contains(where: { word in subjects.contains { matches(word, $0) } }) { return .symbol(icon) }
        return .symbol(.tv)
    }

    /// The first word, or pair of words, that the table has.
    private static func find(_ table: [String: String], in words: [String]) -> String? {
        for (index, word) in words.enumerated() {
            if index + 1 < words.count, let code = table["\(word) \(words[index + 1])"] { return code }
            if let code = table[word] { return code }
        }
        return nil
    }

    /// "sport*" stands for every word that starts with it.
    private static func matches(_ word: String, _ subject: String) -> Bool {
        subject.hasSuffix("*") ? word.hasPrefix(subject.dropLast()) : word == subject
    }

    // MARK: Tables

    private static let subjects: [(Lucide, [String])] = [
        (.lock, ["adult*", "xxx"]),
        (.treePine, ["christmas", "navidad", "xmas"]),
        (.toyBrick, ["kid*", "children", "cartoon*", "infantil*", "junior"]),
        (.newspaper, ["news", "noticias"]),
        (.camera, ["documentar*", "documental*", "docu", "docs"]),
        (.music, ["music*", "radio"]),
        (.church, ["relig*", "church", "gospel", "christian", "catholic", "islam*", "quran", "hindu", "sikh"]),
        (.trophy, ["sport*", "deporte*", "flosports", "football", "soccer", "futbol", "cricket", "tennis", "basketball", "baseball", "hockey",
                   "rugby", "golf", "boxing", "wrestling", "racing", "darts", "pool", "liga", "league", "ufc", "mma", "wwe", "motogp", "formula*",
                   "f1", "nfl", "ncaa*", "mlb", "milb", "nba", "wnba", "nhl", "echl", "mls", "efl", "epl", "spfl", "big10", "sec", "acc", "mw",
                   "espn", "tsn", "dazn", "bein"]),
        (.clapperboard, ["movie*", "cinema", "film*", "pelicula*", "vod"]),
        (.ticket, ["ppv", "event*"]),
        (.radioTower, ["local*"]),
        (.ultraHd, ["4k", "8k", "uhd"]),
        (.crown, ["vip", "premium"]),
        (.drama, ["entertainment", "entretenimiento", "general", "lifestyle", "reality"]),
        // "24/7" is one show around the clock.
        (.`repeat`, ["24"]),
        (.globe, ["lat", "latin*", "caribbean", "africa*", "asia*", "europe*", "balkan*", "nordic", "international", "world"]),
    ]

    /// Codes that are no word in a group's name.
    private static let clearCodes: Set<String> = ["us", "usa", "uk", "gb", "ca", "au", "nz", "uae"]

    private static let codes: [String: String] = {
        var codes = Dictionary(uniqueKeysWithValues: Set(places.values).map { ($0, $0) })
        for (code, flag) in ["uk": "gb", "en": "gb", "eng": "gb", "usa": "us", "uae": "ae", "ger": "de", "ita": "it", "esp": "es", "por": "pt",
                             "fra": "fr", "ned": "nl", "gre": "gr", "rus": "ru", "ukr": "ua", "tur": "tr", "ind": "in", "mex": "mx", "bra": "br"] {
            codes[code] = flag
        }
        return codes
    }()

    private static let places = table("""
        ae emirates, dubai, abu dhabi
        af afghanistan
        al albania
        ar argentina
        at austria
        au australia
        ba bosnia
        bd bangladesh
        be belgium
        bg bulgaria
        bo bolivia
        br brazil, brasil
        by belarus
        ca canada
        ch switzerland
        cl chile
        cn china
        co colombia
        cr costa rica
        cu cuba
        cw curacao
        cy cyprus
        cz czech, czechia
        de germany, deutschland
        dk denmark
        do dominican republic, republica dominicana, dominicana
        dz algeria
        ec ecuador
        ee estonia
        eg egypt
        es spain, espana
        et ethiopia
        fi finland
        fr france
        gb uk, united kingdom, britain
        gb-eng england
        gb-sct scotland, scottish
        gb-wls wales
        gh ghana
        gr greece
        gt guatemala
        hk hong kong
        hn honduras
        hr croatia
        ht haiti
        hu hungary
        id indonesia
        ie ireland
        il israel
        in india
        iq iraq
        ir iran
        is iceland
        it italy, italia
        jm jamaica
        jo jordan
        jp japan
        ke kenya
        kr korea
        kw kuwait
        lb lebanon
        lk sri lanka
        lt lithuania
        lv latvia
        ly libya
        ma morocco
        me montenegro
        mk macedonia
        mt malta
        mx mexico
        my malaysia
        ng nigeria
        ni nicaragua
        nl netherlands, holland
        no norway
        np nepal
        nz new zealand
        om oman
        pa panama
        pe peru
        ph philippines
        pk pakistan
        pl poland, polska
        pr puerto rico
        ps palestine
        pt portugal
        py paraguay
        qa qatar
        ro romania
        rs serbia, ex yu, exyu
        ru russia
        sa saudi, arabia
        se sweden
        sg singapore
        si slovenia
        sk slovakia
        so somalia
        sv el salvador
        sy syria
        th thailand
        tn tunisia
        tr turkey, turkiye
        tt trinidad
        tw taiwan
        ua ukraine
        us usa, united states, america
        uy uruguay
        ve venezuela
        vn vietnam
        ye yemen
        za south africa
        """)

    /// Peoples and languages, which say less than a place does.
    private static let peoples = table("""
        af afghan, pashto, dari
        al albanian
        bd bengali, bangla
        br brazilian
        ca canadian
        cn chinese, mandarin, cantonese
        de german, deutsch, bundesliga
        dk danish
        es spanish, espanol, espanola, castellano, laliga
        fi finnish
        fr french, francais
        gb british, english
        gr greek
        hr croatian
        hu hungarian
        ie irish
        il hebrew, israeli
        in indian, hindi, punjabi, tamil, telugu, gujarati, malayalam, kannada, marathi, bollywood, desi
        ir persian, farsi, iranian
        it italian, calcio
        jp japanese
        kr korean
        nl dutch
        no norwegian
        np nepali
        ph filipino, tagalog, pinoy
        pk pakistani, urdu
        pl polish
        pt portuguese
        ro romanian
        rs serbian
        ru russian
        sa arabic, arab
        se swedish
        so somali
        th thai
        tr turkish
        ua ukrainian
        us american
        vn vietnamese
        """)

    private static func table(_ text: String) -> [String: String] {
        var table: [String: String] = [:]
        for line in text.split(separator: "\n") {
            guard let space = line.firstIndex(of: " ") else { continue }
            for name in line[line.index(after: space)...].split(separator: ",") {
                table[name.trimmingCharacters(in: .whitespaces)] = String(line[..<space])
            }
        }
        return table
    }
}
