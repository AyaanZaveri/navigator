import Compression
import Foundation

// a country's whole file is 5 to 35 MB, and 370 MB for the US, and there is no
// way to ask for one channel. so it loads on Wi-Fi only, every other day, is
// read as it comes in, and only the next days of the channels a listing can
// name stay on the device.
/// What is on, from iptv-epg.org, one country at a time.
public actor EPGSchedules {
    public static let shared = EPGSchedules()

    private static let lifetime: TimeInterval = 2 * 24 * 3600
    private static let retryAfter: TimeInterval = 1800
    /// What is kept: a day more than the guide shows when the file is at its oldest.
    static let behind: TimeInterval = 3 * 3600
    static let ahead: TimeInterval = 75 * 3600
    // the channels people made come first in a file, with the site's own among
    // them. the longest run of its own before the last of the others was 40.
    /// A file is read whole up to this size, and then only while it still has channels that people made.
    static let wholeBytes = 40_000_000
    static let strangerLimit = 100

    /// By country.
    private var books: [String: LiveProgramBook] = [:]
    private var loads: [String: Task<Void, Never>] = [:]
    /// Not to ask again before this time.
    private var rests: [String: Date] = [:]
    private var listeners: [UUID: AsyncStream<Void>.Continuation] = [:]
    private let folder: URL
    private let directory: EPGDirectory

    init(folder: URL = .cachesDirectory.appending(path: "EPGSchedules"), directory: EPGDirectory = .shared) {
        self.folder = folder
        self.directory = directory
    }

    /// The programs of a channel between two times. Empty while its country's
    /// file is not here, which starts to load: `changes()` says when it is in.
    func programs(for listing: EPGListing, from: Date, to: Date) async -> [LiveProgram] {
        await prepare(listing.country)
        return books[listing.country]?.programs(on: listing.id, prefix: LiveProgram.listedPrefix).filter { $0.end > from && $0.start <= to } ?? []
    }

    /// The country's file is here and has programs for the channel.
    func has(_ listing: EPGListing) async -> Bool {
        await prepare(listing.country)
        return books[listing.country]?.places[listing.id] != nil
    }

    /// The program on a channel at one time.
    func airing(on listing: EPGListing, at date: Date) -> LiveProgram? {
        books[listing.country]?.airing(on: listing.id, at: date, prefix: LiveProgram.listedPrefix)
    }

    // MARK: Search

    /// The ones with programs on this device. Loads nothing from the network.
    func held(_ listings: [String: EPGListing]) -> [String: EPGListing] {
        for country in Set(listings.values.map(\.country)) where books[country] == nil && loads[country] == nil {
            books[country] = LiveProgramBook.open(folder.appending(path: country))
        }
        return listings.filter { books[$0.value.country]?.places[$0.value.id] != nil }
    }

    /// Gets the programs of a country ready for a search.
    func keep(_ country: String) async { await prepare(country) }

    /// The programs that fit a search, with their listing's ID as the key.
    func matches(_ query: LiveQuery, on listings: [EPGListing], now: Date, until: Date) async -> [LiveProgramBook.Match] {
        let books = books
        return await Self.matches(query, on: Dictionary(grouping: listings, by: \.country), in: books, now: now, until: until)
    }

    /// Off the actor: a guide on screen asks it for programs all the time.
    @concurrent
    private static func matches(_ query: LiveQuery, on listings: [String: [EPGListing]], in books: [String: LiveProgramBook], now: Date,
                                until: Date) async -> [LiveProgramBook.Match] {
        var found: [LiveProgramBook.Match] = []
        for (country, listings) in listings {
            found += await books[country]?.search(query, on: listings.map(\.id), prefix: LiveProgram.listedPrefix, now: now, until: until) ?? []
        }
        return found
    }

    // parity: search.leagues
    /// The games of a league, with their listing's ID as the key.
    func games(of league: SportsLeague?, on listings: [EPGListing], now: Date, until: Date, year: Int) async -> [LiveProgramBook.Game] {
        var found: [LiveProgramBook.Game] = []
        for (country, listings) in Dictionary(grouping: listings, by: \.country) {
            found += await books[country]?.games(of: league, on: listings.map(\.id), prefix: LiveProgram.listedPrefix, now: now, until: until, year: year) ?? []
        }
        return found
    }

    /// Says when a country's programs arrive.
    func changes() -> AsyncStream<Void> {
        let id = UUID()
        return AsyncStream { continuation in
            listeners[id] = continuation
            continuation.onTermination = { [weak self] _ in Task { await self?.forget(id) } }
        }
    }

    private func forget(_ id: UUID) { listeners[id] = nil }

    // MARK: Files

    private func prepare(_ country: String) async {
        if loads[country] != nil || rests[country].map({ $0 > .now }) ?? false { return }
        let base = folder.appending(path: country)
        var age: TimeInterval?
        if let saved = try? base.appendingPathExtension("tsv").resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate {
            age = Date.now.timeIntervalSince(saved)
            if books[country] == nil { books[country] = LiveProgramBook.open(base) }
        }
        if let age, age < Self.lifetime, books[country] != nil {
            rests[country] = .now.addingTimeInterval(Self.lifetime - age)
            return
        }
        loads[country] = Task { await self.load(country, to: base) }
    }

    private func load(_ country: String, to base: URL) async {
        defer { loads[country] = nil }
        let ids = await directory.scheduleIDs(in: country)
        var book: LiveProgramBook?
        if !ids.isEmpty {
            for address in EPGDirectory.addresses(country) where book == nil { book = try? await Self.download(address, ids: ids, to: base) }
        }
        guard let book, !book.places.isEmpty else {
            rests[country] = .now.addingTimeInterval(Self.retryAfter)
            return
        }
        books[country] = book
        rests[country] = .now.addingTimeInterval(Self.lifetime)
        for listener in listeners.values { listener.yield() }
    }

    /// Reads the programs to keep out of the file while it comes in.
    @concurrent
    private static func download(_ url: URL, ids: Set<String>, to base: URL) async throws -> LiveProgramBook {
        let setup = URLSessionConfiguration.ephemeral
        setup.allowsExpensiveNetworkAccess = false
        setup.allowsConstrainedNetworkAccess = false
        let session = URLSession(configuration: setup)
        // also ends a download that is cut short.
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(for: URLRequest(url: url, timeoutInterval: 60))
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        let reader = try GuideReader(ids: ids, window: Date.now.addingTimeInterval(-behind)...Date.now.addingTimeInterval(ahead))
        var piece = Data(capacity: 1 << 18)
        for try await byte in bytes {
            piece.append(byte)
            guard piece.count == 1 << 18 else { continue }
            try reader.add(piece)
            if reader.isDone { return try reader.save(to: base) }
            piece.removeAll(keepingCapacity: true)
        }
        try reader.add(piece)
        return try reader.save(to: base)
    }
}

/// Unpacks a guide file a piece at a time and keeps the programs of some channels.
final class GuideReader {
    private let scanner: ProgramScanner
    private var filter: OutputFilter?
    private var read = 0

    init(ids: Set<String>, window: ClosedRange<Date>) throws {
        scanner = ProgramScanner(ids: ids, window: window)
    }

    /// The rest of the file has nothing that is worth its size.
    var isDone: Bool { read > EPGSchedules.wholeBytes && scanner.strangers >= EPGSchedules.strangerLimit }

    func add(_ piece: Data) throws {
        guard !piece.isEmpty else { return }
        read += piece.count
        var start = 0
        if filter == nil {
            guard let body = GuideHead.bodyStart(piece) else { throw URLError(.cannotDecodeContentData) }
            start = body
            filter = try OutputFilter(.decompress, using: .zlib) { [scanner] in if let text = $0 { scanner.add(text) } }
        }
        try autoreleasepool { try filter?.write(piece.dropFirst(start)) }
    }

    func save(to base: URL) throws -> LiveProgramBook { try LiveProgramBook(data: scanner.kept, places: scanner.places).save(to: base) }
}

/// Finds the programs in a guide file that comes in pieces, and keeps those of
/// some channels between two times, one line each.
// XMLParser needs minutes for the half gigabyte of the US. this looks for the
// few tags it needs, and reads only the start tag of a program it drops.
final class ProgramScanner {
    private(set) var kept = Data()
    private(set) var places: [String: Range<Int>] = [:]
    /// The different channels of the site's own since the last one that people made.
    private(set) var strangers = 0
    private var last: [UInt8] = []
    private let ids: Set<String>
    private let window: ClosedRange<Date>
    private var rest: [UInt8] = []

    init(ids: Set<String>, window: ClosedRange<Date>) {
        self.ids = ids
        self.window = window
    }

    func add(_ piece: Data) {
        rest.append(contentsOf: piece)
        var used = 0
        rest.withUnsafeBytes { bytes in
            while let start = Self.find("<programme", in: bytes, from: used) {
                guard let end = Self.find("</programme>", in: bytes, from: start) else { used = start; return }
                read(UnsafeRawBufferPointer(rebasing: bytes[start..<end]))
                used = end + 12
            }
            // a tag can lie across two pieces.
            used = max(used, bytes.count - 10)
        }
        rest.removeFirst(used)
    }

    private func read(_ bytes: UnsafeRawBufferPointer) {
        guard let head = Self.find(">", in: bytes, from: 0) else { return }
        let tag = UnsafeRawBufferPointer(rebasing: bytes[..<head])
        if let id = Self.attribute(" channel=\"", in: tag), !id.elementsEqual(last) {
            last = Array(id)
            strangers = last.contains { (UInt8(ascii: "A")...UInt8(ascii: "Z")).contains($0) } ? 0 : strangers + 1
        }
        guard let start = Self.attribute(" start=\"", in: tag).flatMap(Self.time), let end = Self.attribute(" stop=\"", in: tag).flatMap(Self.time),
              end > start, end >= window.lowerBound.timeIntervalSince1970, start <= window.upperBound.timeIntervalSince1970,
              let id = Self.attribute(" channel=\"", in: tag).map(Self.text), ids.contains(id),
              let name = Self.element("title", in: bytes, from: head), !name.isEmpty else { return }
        // the file lists a channel's programs together. one that comes back later keeps its first run.
        let from = places[id]?.lowerBound ?? kept.count
        guard places[id].map({ $0.upperBound == kept.count }) ?? true else { return }
        kept.append(contentsOf: LiveProgramBook.line(start: Int(start), end: Int(end), name: name, episode: Self.element("sub-title", in: bytes, from: head) ?? "",
                                                     overview: Self.element("desc", in: bytes, from: head) ?? "").utf8)
        places[id] = from..<kept.count
    }

    private static func find(_ word: StaticString, in bytes: UnsafeRawBufferPointer, from: Int) -> Int? {
        guard let base = bytes.baseAddress, from < bytes.count,
              let found = memmem(base + from, bytes.count - from, word.utf8Start, word.utf8CodeUnitCount) else { return nil }
        return UnsafeRawPointer(found) - base
    }

    private static func attribute(_ name: StaticString, in tag: UnsafeRawBufferPointer) -> UnsafeRawBufferPointer? {
        guard let at = find(name, in: tag, from: 0) else { return nil }
        let from = at + name.utf8CodeUnitCount
        guard let end = find("\"", in: tag, from: from) else { return nil }
        return UnsafeRawBufferPointer(rebasing: tag[from..<end])
    }

    /// The text of the first element of a name, on one line.
    private static func element(_ name: String, in bytes: UnsafeRawBufferPointer, from: Int) -> String? {
        let bytes = UnsafeRawBufferPointer(rebasing: bytes[from...])
        guard let open = range(of: "<\(name)", in: bytes, from: 0), let start = find(">", in: bytes, from: open.upperBound),
              start == 0 || bytes[start - 1] != UInt8(ascii: "/"), let close = range(of: "</\(name)>", in: bytes, from: start) else { return nil }
        return text(UnsafeRawBufferPointer(rebasing: bytes[(start + 1)..<close.lowerBound]))
            .split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    private static func range(of word: String, in bytes: UnsafeRawBufferPointer, from: Int) -> Range<Int>? {
        guard let base = bytes.baseAddress, from < bytes.count else { return nil }
        let count = word.utf8.count
        guard let found = memmem(base + from, bytes.count - from, word, count) else { return nil }
        let at = UnsafeRawPointer(found) - base
        return at..<(at + count)
    }

    private static func text(_ bytes: UnsafeRawBufferPointer) -> String {
        let text = String(decoding: bytes, as: UTF8.self)
        guard text.contains("&") else { return text }
        // the ampersand goes last, so "&amp;lt;" stays as it was written.
        let plain = [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&apos;", "'")].reduce(text) { $0.replacing($1.0, with: $1.1) }
        return plain.replacing(/&#(x?)([0-9A-Fa-f]+);/) { match in
            UInt32(match.2, radix: match.1.isEmpty ? 10 : 16).flatMap(Unicode.Scalar.init).map { String(Character($0)) } ?? ""
        }.replacing("&amp;", with: "&")
    }

    /// "20261224180000 +0000" in seconds since 1970.
    // a date formatter takes longer than all the rest of the work.
    static func time(_ bytes: UnsafeRawBufferPointer) -> Double? {
        guard bytes.count >= 14 else { return nil }
        func number(_ from: Int, _ count: Int) -> Int? {
            var value = 0
            for byte in bytes[from..<(from + count)] {
                guard (48...57).contains(byte) else { return nil }
                value = value * 10 + Int(byte) - 48
            }
            return value
        }
        guard let year = number(0, 4), let month = number(4, 2), let day = number(6, 2), let hour = number(8, 2), let minute = number(10, 2),
              let second = number(12, 2), (1...12).contains(month) else { return nil }
        let days = LiveEventName.day(year, month, day)
        var seconds = days * 86400 + hour * 3600 + minute * 60 + second
        if bytes.count >= 20, let hours = number(16, 2), let minutes = number(18, 2) {
            seconds -= (bytes[15] == UInt8(ascii: "-") ? -1 : 1) * (hours * 3600 + minutes * 60)
        }
        return Double(seconds)
    }
}
