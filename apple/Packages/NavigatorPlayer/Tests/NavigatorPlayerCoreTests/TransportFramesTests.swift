import Foundation
import NavigatorPlayerCore
import Testing

struct TransportFramesTests {
    private func packet(_ id: Int, _ load: [UInt8], begins: Bool = true) -> [UInt8] {
        [0x47, UInt8(id >> 8) | (begins ? 0x40 : 0), UInt8(id & 0xFF), 0x10] + load + [UInt8](repeating: 0xFF, count: 184 - load.count)
    }

    private func picture(at stamp: Int64) -> [UInt8] {
        [0, 0, 1, 0xE0, 0, 0, 0x80, 0x80, 5, 0x21 | UInt8(stamp >> 30 & 7) << 1, UInt8(stamp >> 22 & 0xFF),
         UInt8(stamp >> 15 & 0x7F) << 1 | 1, UInt8(stamp >> 7 & 0xFF), UInt8(stamp & 0x7F) << 1 | 1]
    }

    /// Program 1 has its table at 0x100, sound at 0x101 and a picture at 0x102.
    private func stream(_ stamps: [Int64]) -> Data {
        let programs = packet(0, [0, 0, 0xB0, 13, 0, 1, 0xC1, 0, 0, 0, 1, 0xE1, 0x00, 1, 2, 3, 4])
        let table = packet(0x100, [0, 2, 0xB0, 23, 0, 1, 0xC1, 0, 0, 0xE1, 0x02, 0xF0, 0, 0x0F, 0xE1, 0x01, 0xF0, 0, 0x1B, 0xE1, 0x02, 0xF0, 0, 1, 2, 3, 4])
        return Data([1, 0x47, 2] + programs + table + stamps.flatMap { packet(0x102, picture(at: $0)) + packet(0x101, picture(at: $0 + 7)) + packet(0x102, [9], begins: false) })
    }

    @Test(arguments: [25, 50, 59.94, 29.97])
    func thePicturesOfASecondAreCounted(rate: Double) {
        // in milliseconds, as some providers write them, and with later pictures first.
        var stamps = (0..<180).map { Int64((Double($0) * 1000 / rate).rounded()) * 90 + 8_000_000_000 }
        for at in stride(from: 1, to: 178, by: 3) { stamps.swapAt(at, at + 1) }
        // the clock jumps once.
        for at in 90..<180 { stamps[at] += 900_000 }
        var frames = TransportFrames()
        let data = stream(stamps)
        // the pieces do not end where the packets do.
        for start in stride(from: 0, to: data.count, by: 1000) { frames.read(data[start..<min(start + 1000, data.count)]) }
        #expect(frames.isDone)
        // 29.97 and 30 are too near each other to tell apart in milliseconds.
        #expect(frames.rate.map { abs($0 - rate) < 0.1 } == true)
    }

    @Test func otherFilesHaveNoCount() {
        var frames = TransportFrames()
        frames.read(Data(repeating: 0x47, count: 5000))
        frames.read(Data("<html>".utf8))
        #expect(frames.rate == nil && !frames.isDone && frames.isEmpty)
    }
}
