import Foundation

/// Counts the pictures in an MPEG transport stream, which is what nearly
/// every live channel is.
// a stream's stated rate is a guess from its first few frames: the same
// channel said 25 one minute and 50 the next. its time stamps do not guess.
public struct TransportFrames: Sendable {
    private static let size = 188
    private static let clock = 90_000.0
    private static let videoTypes: Set<UInt8> = [0x01, 0x02, 0x10, 0x1B, 0x24, 0x33, 0x42, 0xEA]
    private static let standardRates = [24_000 / 1001.0, 24, 25, 30_000 / 1001.0, 30, 50, 60_000 / 1001.0, 60, 100, 120_000 / 1001.0, 120]

    private var rest: [UInt8] = []
    private var tableID: Int?
    private var videoID: Int?
    private var stamps: [Int64] = []

    public init() {}

    /// No picture so far.
    public var isEmpty: Bool { stamps.isEmpty }

    /// Enough pictures for a rate.
    public var isDone: Bool {
        guard stamps.count >= 48, let first = stamps.min(), let last = stamps.max() else { return false }
        return Double(last - first) / Self.clock >= 2
    }

    public mutating func read(_ data: Data) {
        rest.append(contentsOf: data)
        var at = 0
        while at + 2 * Self.size <= rest.count {
            // two in a row, so a stray byte of video does not pass for the start of a packet.
            guard rest[at] == 0x47, rest[at + Self.size] == 0x47 else { at += 1; continue }
            packet(rest[at..<(at + Self.size)])
            at += Self.size
        }
        rest.removeFirst(at)
    }

    private mutating func packet(_ bytes: ArraySlice<UInt8>) {
        let start = bytes.startIndex
        // only packets that begin something: a table, or a picture.
        guard bytes[start + 1] & 0x40 != 0 else { return }
        let id = Int(bytes[start + 1] & 0x1F) << 8 | Int(bytes[start + 2])
        let control = bytes[start + 3] >> 4 & 3
        guard control & 1 != 0 else { return }
        let skip = control & 2 != 0 ? 5 + Int(bytes[start + 4]) : 4
        guard skip < Self.size else { return }
        let load = Array(bytes[(start + skip)...])
        if id == 0 { programs(load) } else if id == tableID { streams(load) } else if id == videoID { picture(load) }
    }

    private static func table(_ load: [UInt8], id: UInt8) -> ArraySlice<UInt8>? {
        guard let pointer = load.first.map(Int.init), load.count > pointer + 4, load[pointer + 1] == id else { return nil }
        let end = pointer + 4 + (Int(load[pointer + 2] & 0x0F) << 8 | Int(load[pointer + 3])) - 4
        // a table that goes on in the next packet still names its first streams here.
        return load[(pointer + 1)..<max(pointer + 1, min(end, load.count))]
    }

    private mutating func programs(_ load: [UInt8]) {
        guard tableID == nil, let table = Self.table(load, id: 0) else { return }
        for at in stride(from: table.startIndex + 8, to: table.endIndex - 3, by: 4) where table[at] != 0 || table[at + 1] != 0 {
            tableID = Int(table[at + 2] & 0x1F) << 8 | Int(table[at + 3])
            return
        }
    }

    private mutating func streams(_ load: [UInt8]) {
        guard videoID == nil, let table = Self.table(load, id: 2), table.count > 12 else { return }
        var at = table.startIndex + 12 + (Int(table[table.startIndex + 10] & 0x0F) << 8 | Int(table[table.startIndex + 11]))
        while at + 4 < table.endIndex {
            if Self.videoTypes.contains(table[at]) {
                videoID = Int(table[at + 1] & 0x1F) << 8 | Int(table[at + 2])
                return
            }
            at += 5 + (Int(table[at + 3] & 0x0F) << 8 | Int(table[at + 4]))
        }
    }

    private mutating func picture(_ load: [UInt8]) {
        guard load.count > 13, load[0] == 0, load[1] == 0, load[2] == 1, load[7] & 0x80 != 0 else { return }
        let high = Int64(load[9] >> 1 & 7) << 30
        let middle = Int64(load[10]) << 22 | Int64(load[11] >> 1) << 15
        stamps.append(high | middle | Int64(load[12]) << 7 | Int64(load[13] >> 1))
    }

    /// Pictures each second, or nil when there are too few to say.
    public var rate: Double? {
        guard stamps.count >= 24 else { return nil }
        // pictures travel out of order.
        let sorted = stamps.sorted()
        let gaps = zip(sorted.dropFirst(), sorted).map { Double($0 - $1) }.filter { $0 > 0 }.sorted()
        guard !gaps.isEmpty else { return nil }
        // some providers round to milliseconds, so the middle gap alone is off; and a jump in the clock is no gap.
        let middle = gaps[gaps.count / 2]
        let usual = gaps.filter { abs($0 - middle) < middle * 0.3 }
        let rate = Self.clock * Double(usual.count) / usual.reduce(0, +)
        guard let near = Self.standardRates.min(by: { abs($0 - rate) < abs($1 - rate) }), abs(near - rate) < near * 0.02 else { return rate }
        return near
    }
}
