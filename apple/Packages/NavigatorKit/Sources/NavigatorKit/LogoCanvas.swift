import Foundation

/// A logo in straight RGBA8, not premultiplied: premultiplied edges read
/// darker than the file stores them, which moves every lightness test.
struct LogoCanvas {
    var pixels: [UInt8]
    let width: Int, height: Int
    /// The pixels that are neither clear nor solid.
    var soft: [Int] = []
    /// How many pixels are more clear than solid.
    var clear = 0

    var count: Int { width * height }

    /// A solid canvas.
    init(width: Int, height: Int) {
        (pixels, self.width, self.height) = ([UInt8](repeating: 255, count: width * height * 4), width, height)
    }

    init(premultiplied source: [UInt8], width: Int, height: Int) {
        (pixels, self.width, self.height) = (source, width, height)
        pixels.withUnsafeMutableBufferPointer { pixels in
            for index in 0..<width * height {
                let at = index * 4, alpha = Int(pixels[at + 3])
                if alpha == 255 { continue }
                if alpha < 128 { clear += 1 }
                if alpha == 0 { continue }
                soft.append(index)
                for channel in at..<at + 3 { pixels[channel] = UInt8(min(255, (Int(pixels[channel]) * 255 + alpha / 2) / alpha)) }
            }
        }
    }

    func color(_ index: Int) -> LogoTile.RGB { LogoTile.RGB(pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2]) }
    func alpha(_ index: Int) -> Int { Int(pixels[index * 4 + 3]) }

    func premultiplied() -> [UInt8] {
        var drawn = pixels
        drawn.withUnsafeMutableBufferPointer { drawn in
            // every pixel: a rule can paint a clear one, and a color with no alpha adds light to the tile.
            for index in 0..<count where drawn[index * 4 + 3] < 255 {
                let alpha = Int(drawn[index * 4 + 3])
                for channel in index * 4..<index * 4 + 3 { drawn[channel] = UInt8((Int(drawn[channel]) * alpha + 127) / 255) }
            }
        }
        return drawn
    }

    /// The outer pixels of a filled logo often hold a drawn frame or a rounded corner.
    var margin: Int { max(2, Int(Double(min(width, height)) * 0.06)) }

    /// Where the mark is. A filled logo has no clear space to ignore, so
    /// each row is compared with its own two ends: many banners have a shine
    /// from edge to edge, and it is background, not mark. Nil when there is none.
    func ink(filled: Bool = false) -> WordmarkBounds? {
        let margin = filled ? self.margin : 0
        guard width > margin * 2, height > margin * 2 else { return .full }
        var rows = [Int](repeating: 0, count: height), columns = [Int](repeating: 0, count: width)
        pixels.withUnsafeBufferPointer { pixels in
            columns.withUnsafeMutableBufferPointer { columns in
                for y in margin..<height - margin {
                    let start = color(y * width + margin), end = color(y * width + width - 1 - margin)
                    var inked = 0
                    for x in margin..<width - margin {
                        let at = (y * width + x) * 4
                        guard pixels[at + 3] >= 128 else { continue }
                        if filled {
                            let here = LogoTile.RGB(pixels[at], pixels[at + 1], pixels[at + 2])
                            if min(here.distance(to: start), here.distance(to: end)) < Self.tolerance { continue }
                        }
                        inked += 1
                        columns[x] += 1
                    }
                    rows[y] = inked
                }
            }
        }
        return Self.bounds(rows, columns[...])
    }

    /// The rows and columns that hold ink, by how many pixels of it they have. Two pixels, so one speck does not shrink the logo.
    static func bounds(_ rows: [Int], _ columns: ArraySlice<Int>) -> WordmarkBounds? {
        guard let top = rows.firstIndex(where: { $0 > 1 }), let bottom = rows.lastIndex(where: { $0 > 1 }),
              let left = columns.firstIndex(where: { $0 > 1 }), let right = columns.lastIndex(where: { $0 > 1 }) else { return nil }
        return WordmarkBounds(left: Double(left) / Double(columns.count), top: Double(top) / Double(rows.count),
                              width: Double(right - left + 1) / Double(columns.count), height: Double(bottom - top + 1) / Double(rows.count))
    }

    /// How far two pixels of one flat color can be apart.
    static let tolerance = 28
}

extension LogoTile.RGB {
    /// How far a color is from gray on the screen. For a tile's color, see `LogoColor`.
    var chroma: Int { Int(max(red, green, blue)) - Int(min(red, green, blue)) }

    var isPaper: Bool { min(red, green, blue) >= 232 && chroma <= 14 }

    func distance(to other: LogoTile.RGB) -> Int {
        max(abs(Int(red) - Int(other.red)), abs(Int(green) - Int(other.green)), abs(Int(blue) - Int(other.blue)))
    }
}
