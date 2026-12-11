import Foundation

struct Title: Sendable {
    let id: String
    let name: String
    let type: String // movie | series
    let year: Int
    let runtime: Int? // minutes
    let directors: [String]
    let cast: [String]
    let rating: String
    let overview: String
}

struct Person: Sendable {
    let id: String
    let name: String
    let knownFor: String
    let directed: [String]
    let acted: [String]
}

struct Episode: Sendable {
    let seriesId: String
    let season: Int
    let number: Int
    let title: String
}

enum Catalog {
    static let titles: [Title] = [
        .init(id: "movie:27205", name: "Inception", type: "movie", year: 2010, runtime: 148, directors: ["Christopher Nolan"], cast: ["Leonardo DiCaprio", "Joseph Gordon-Levitt", "Elliot Page", "Cillian Murphy"], rating: "PG-13", overview: "A thief who steals secrets through dream-sharing is asked to plant an idea."),
        .init(id: "movie:157336", name: "Interstellar", type: "movie", year: 2014, runtime: 169, directors: ["Christopher Nolan"], cast: ["Matthew McConaughey", "Anne Hathaway", "Jessica Chastain", "Timothée Chalamet"], rating: "PG-13", overview: "Explorers travel through a wormhole to find a new home for humanity."),
        .init(id: "movie:872585", name: "Oppenheimer", type: "movie", year: 2023, runtime: 180, directors: ["Christopher Nolan"], cast: ["Cillian Murphy", "Emily Blunt", "Matt Damon", "Robert Downey Jr."], rating: "R", overview: "The story of J. Robert Oppenheimer and the atomic bomb."),
        .init(id: "movie:155", name: "The Dark Knight", type: "movie", year: 2008, runtime: 152, directors: ["Christopher Nolan"], cast: ["Christian Bale", "Heath Ledger", "Aaron Eckhart", "Cillian Murphy"], rating: "PG-13", overview: "Batman faces the Joker in Gotham City."),
        .init(id: "movie:438631", name: "Dune", type: "movie", year: 2021, runtime: 155, directors: ["Denis Villeneuve"], cast: ["Timothée Chalamet", "Rebecca Ferguson", "Oscar Isaac", "Zendaya"], rating: "PG-13", overview: "Paul Atreides travels to the desert planet Arrakis."),
        .init(id: "movie:841", name: "Dune", type: "movie", year: 1984, runtime: 137, directors: ["David Lynch"], cast: ["Kyle MacLachlan", "Sean Young", "Sting"], rating: "PG-13", overview: "David Lynch's adaptation of Frank Herbert's novel."),
        .init(id: "movie:693134", name: "Dune: Part Two", type: "movie", year: 2024, runtime: 166, directors: ["Denis Villeneuve"], cast: ["Timothée Chalamet", "Zendaya", "Rebecca Ferguson", "Austin Butler"], rating: "PG-13", overview: "Paul unites with the Fremen to seek revenge."),
        .init(id: "movie:329865", name: "Arrival", type: "movie", year: 2016, runtime: 116, directors: ["Denis Villeneuve"], cast: ["Amy Adams", "Jeremy Renner", "Forest Whitaker"], rating: "PG-13", overview: "A linguist works to communicate with alien visitors."),
        .init(id: "movie:335984", name: "Blade Runner 2049", type: "movie", year: 2017, runtime: 164, directors: ["Denis Villeneuve"], cast: ["Ryan Gosling", "Harrison Ford", "Ana de Armas"], rating: "R", overview: "A young blade runner discovers a long-buried secret."),
        .init(id: "movie:78", name: "Blade Runner", type: "movie", year: 1982, runtime: 117, directors: ["Ridley Scott"], cast: ["Harrison Ford", "Rutger Hauer", "Sean Young"], rating: "R", overview: "A blade runner hunts rogue replicants in Los Angeles."),
        .init(id: "movie:414906", name: "The Batman", type: "movie", year: 2022, runtime: 176, directors: ["Matt Reeves"], cast: ["Robert Pattinson", "Zoë Kravitz", "Paul Dano"], rating: "PG-13", overview: "Batman uncovers corruption in Gotham while chasing the Riddler."),
        .init(id: "movie:268", name: "Batman", type: "movie", year: 1989, runtime: 126, directors: ["Tim Burton"], cast: ["Michael Keaton", "Jack Nicholson", "Kim Basinger"], rating: "PG-13", overview: "Batman fights the Joker in Tim Burton's take."),
        .init(id: "movie:496243", name: "Parasite", type: "movie", year: 2019, runtime: 133, directors: ["Bong Joon-ho"], cast: ["Song Kang-ho", "Lee Sun-kyun", "Cho Yeo-jeong"], rating: "R", overview: "A poor family schemes to work for a wealthy household."),
        .init(id: "movie:1084", name: "Sicario", type: "movie", year: 2015, runtime: 121, directors: ["Denis Villeneuve"], cast: ["Emily Blunt", "Benicio del Toro", "Josh Brolin"], rating: "R", overview: "An FBI agent joins a task force against a cartel."),
        .init(id: "series:1396", name: "Breaking Bad", type: "series", year: 2008, runtime: 47, directors: ["Vince Gilligan"], cast: ["Bryan Cranston", "Aaron Paul", "Anna Gunn"], rating: "TV-MA", overview: "A chemistry teacher turns to making meth."),
        .init(id: "series:95396", name: "Severance", type: "series", year: 2022, runtime: 50, directors: ["Dan Erickson"], cast: ["Adam Scott", "Britt Lower", "Patricia Arquette"], rating: "TV-MA", overview: "Office workers have their work and home memories surgically split."),
        .init(id: "series:2316", name: "The Office", type: "series", year: 2005, runtime: 22, directors: ["Greg Daniels"], cast: ["Steve Carell", "John Krasinski", "Jenna Fischer", "Rainn Wilson"], rating: "TV-14", overview: "US mockumentary about a paper company office."),
        .init(id: "series:2996", name: "The Office", type: "series", year: 2001, runtime: 30, directors: ["Ricky Gervais"], cast: ["Ricky Gervais", "Martin Freeman", "Mackenzie Crook"], rating: "TV-14", overview: "UK mockumentary about a Slough paper merchant."),
        .init(id: "series:136315", name: "The Bear", type: "series", year: 2022, runtime: 30, directors: ["Christopher Storer"], cast: ["Jeremy Allen White", "Ayo Edebiri", "Ebon Moss-Bachrach"], rating: "TV-MA", overview: "A fine-dining chef runs his family's sandwich shop."),
    ]

    static let people: [Person] = [
        .init(id: "person:525", name: "Christopher Nolan", knownFor: "Directing", directed: ["movie:155", "movie:27205", "movie:157336", "movie:872585"], acted: []),
        .init(id: "person:137427", name: "Denis Villeneuve", knownFor: "Directing", directed: ["movie:1084", "movie:329865", "movie:335984", "movie:438631", "movie:693134"], acted: []),
        .init(id: "person:2037", name: "Cillian Murphy", knownFor: "Acting", directed: [], acted: ["movie:155", "movie:27205", "movie:872585"]),
        .init(id: "person:505710", name: "Zendaya", knownFor: "Acting", directed: [], acted: ["movie:438631", "movie:693134"]),
        .init(id: "person:1190668", name: "Timothée Chalamet", knownFor: "Acting", directed: [], acted: ["movie:157336", "movie:438631", "movie:693134"]),
        .init(id: "person:3", name: "Harrison Ford", knownFor: "Acting", directed: [], acted: ["movie:78", "movie:335984"]),
    ]

    static let episodes: [Episode] = {
        var all: [Episode] = []
        let named: [(String, Int, Int, String)] = [
            ("series:1396", 1, 1, "Pilot"), ("series:1396", 3, 10, "Fly"), ("series:1396", 5, 14, "Ozymandias"), ("series:1396", 5, 16, "Felina"),
            ("series:95396", 1, 1, "Good News About Hell"), ("series:95396", 1, 9, "The We We Are"),
            ("series:2316", 1, 1, "Pilot"), ("series:2316", 2, 1, "The Dundies"), ("series:2316", 4, 13, "Dinner Party"), ("series:2316", 5, 14, "Stress Relief"),
            ("series:2996", 1, 1, "Downsize"),
            ("series:136315", 1, 1, "System"), ("series:136315", 2, 6, "Fishes"), ("series:136315", 2, 7, "Forks"),
        ]
        for (s, se, n, t) in named { all.append(.init(seriesId: s, season: se, number: n, title: t)) }
        return all
    }()

    static func title(_ id: String) -> Title? { titles.first { $0.id == id } }

    static func normalized(_ s: String) -> String {
        s.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .components(separatedBy: CharacterSet.alphanumerics.inverted).joined(separator: " ")
            .split(separator: " ").joined(separator: " ")
    }

    // loose match so the search tool tolerates small typos, like a real metadata search
    static func matches(_ query: String, _ name: String) -> Bool {
        let q = normalized(query), n = normalized(name)
        if n.contains(q) || q.contains(n) { return true }
        return editDistance(q, n) <= max(2, n.count / 5)
    }

    static func editDistance(_ a: String, _ b: String) -> Int {
        let a = Array(a), b = Array(b)
        if a.isEmpty { return b.count }
        if b.isEmpty { return a.count }
        var prev = Array(0...b.count)
        for i in 1...a.count {
            var cur = [i] + Array(repeating: 0, count: b.count)
            for j in 1...b.count {
                cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1))
            }
            prev = cur
        }
        return prev[b.count]
    }
}
