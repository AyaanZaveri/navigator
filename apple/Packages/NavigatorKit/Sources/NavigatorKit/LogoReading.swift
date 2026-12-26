import Foundation

/// What the rules need to know about one pixel, as bits. A clear pixel is zero.
enum LogoBit {
    /// A color or something dark. It turns into ink when a logo is redrawn.
    static let mark: UInt8 = 1
    /// White or light gray.
    static let light: UInt8 = 2
    static let color: UInt8 = 4
    /// Lost on the dark tile.
    static let faint: UInt8 = 8
    /// Lost on paper.
    static let pale: UInt8 = 16
    /// Black or gray to the eye: the navy lettering of many brands is too.
    static let dull: UInt8 = 32
    /// A light spot inside the mark that took the tile's color.
    static let hole: UInt8 = 64
}

/// What the rules need to know about one color. These run on every pixel, so
/// they are whole numbers of red, green and blue. OKLCH gives the same tiles
/// here and takes half as long again, and it calls dark navy lettering a color.
private struct Reading {
    var bits: UInt8 = 0
    var isDark = false, isDim = false
    /// How much light it gives off, from 0 to 255.
    var light = 0
    // chroma, not saturation: pale pink and pure red are equally saturated.
    var chroma = 0

    init() {}

    init(_ red: Int, _ green: Int, _ blue: Int, linear: UnsafeBufferPointer<Double>) {
        let high = max(red, green, blue), low = min(red, green, blue), sum = high + low
        chroma = high - low
        // the chroma over what that lightness leaves room for. near black and near white have no color to the eye.
        let hasColor = chroma * 4 > 255 - abs(sum - 255) && sum > 61 && sum < 485
        let luminance = 0.2126 * linear[red] + 0.7152 * linear[green] + 0.0722 * linear[blue]
        light = Int(luminance * 255 + 0.5)
        // how light a color is, by the contrast of white on it.
        let contrast = 1.05 / (luminance + 0.05)
        isDark = contrast > 4.8
        isDim = contrast > 1.6
        bits = hasColor || contrast > 3.95 ? LogoBit.mark : LogoBit.light
        if hasColor { bits |= LogoBit.color }
        // under 2:1 on the dark tile. gray has no color to save it, so it is lost sooner.
        if contrast > (chroma < 32 ? 4.8 : 7.6) { bits |= LogoBit.faint }
        if contrast < 2.2 { bits |= LogoBit.pale }
        if chroma < 64 { bits |= LogoBit.dull }
    }
}

/// The counts behind every rule.
struct LogoTally {
    var bits: [UInt8]
    var opaque = 0, colored = 0, dark = 0, dim = 0
    /// How far the hues are apart, from 0 to 1.
    var spread = 0.0
    /// The logo's main color: the one that covers the most, and vivid colors count for more.
    var accent: LogoTile.RGB?
    /// How much of the color is near the hue of the accent. Orange and gold are near, blue and green are not.
    var likeAccent = 0
    /// The one color to know the logo by: the accent when it covers half of the
    /// color, or else the family of hues that covers the most. Nil for a rainbow.
    var main: LogoTile.RGB?
    /// Where the logo is inside its canvas. Nil when there is nothing.
    var ink: WordmarkBounds?
    /// How many pixels give off how much light, from 0 to 255.
    private var lights = [Int](repeating: 0, count: 256)

    private static let nearHue = 45.0
    /// A red and navy crest has 59% in one family, and a peacock at most 30%.
    private static let mainShare = 0.4
    /// How much the hues of a logo with a main color agree at least, on a side of the color circle or on a
    /// line through it. Blue beside orange is on one line, and the feathers of a peacock point every way.
    private static let oneSide = 0.3, oneLine = 0.6

    /// Colors that share the upper half of each channel: how much they cover, and the sum of their pixels.
    private struct Group {
        var weight = 0, count = 0, red = 0, green = 0, blue = 0
        var color: LogoTile.RGB { LogoTile.RGB(UInt8(red / count), UInt8(green / count), UInt8(blue / count)) }
    }

    init(_ canvas: LogoCanvas) {
        let width = canvas.width, height = canvas.height
        bits = [UInt8](repeating: 0, count: width * height)
        var groups = [Group](repeating: Group(), count: 4096)
        // columns has the change from one column to the next.
        var rows = [Int](repeating: 0, count: height), columns = [Int](repeating: 0, count: width + 1)
        canvas.pixels.withUnsafeBytes { bytes in
            let pixels = bytes.bindMemory(to: UInt32.self)
            LogoColor.linear.withUnsafeBufferPointer { linear in
                bits.withUnsafeMutableBufferPointer { bits in
                    // a logo is mostly runs of one color, so a color is read once per run.
                    var last: UInt32 = 0, reading = Reading(), red = 0, green = 0, blue = 0
                    for y in 0..<height {
                        let row = y * width, end = row + width
                        var index = row, wasInk = false
                        while index < end {
                            let start = index, word = pixels[index]
                            repeat { index += 1 } while index < end && pixels[index] == word
                            let isInk = UInt32(littleEndian: word) >> 31 != 0
                            if isInk != wasInk { columns[start - row] += isInk ? 1 : -1 }
                            wasInk = isInk
                            guard isInk else { continue }
                            if word != last {
                                last = word
                                let color = UInt32(littleEndian: word)
                                (red, green, blue) = (Int(color & 0xFF), Int(color >> 8 & 0xFF), Int(color >> 16 & 0xFF))
                                reading = Reading(red, green, blue, linear: linear)
                            }
                            let run = index - start
                            for index in start..<index { bits[index] = reading.bits }
                            rows[y] += run
                            opaque += run
                            if reading.isDark { dark += run }
                            if reading.isDim { dim += run }
                            lights[reading.light] += run
                            guard reading.bits & LogoBit.color != 0 else { continue }
                            colored += run
                            // by rgb chroma: the most that oklch has is twice as much for blue as for
                            // cyan, so a deep shade would win over the gold or the cyan of a logo.
                            let group = (red >> 4) << 8 | (green >> 4) << 4 | blue >> 4, vivid = reading.chroma * reading.chroma
                            groups[group].weight += run * vivid * vivid
                            groups[group].count += run
                            groups[group].red += run * red
                            groups[group].green += run * green
                            groups[group].blue += run * blue
                        }
                        if wasInk { columns[width] -= 1 }
                    }
                }
            }
        }
        for x in 1..<max(1, width) { columns[x] += columns[x - 1] }
        ink = LogoCanvas.bounds(rows, columns.dropLast())
        readHues(groups)
    }

    /// How well the logo reads on a tile, from 0 to 1. A pixel counts in full from this contrast up.
    func reads(on tile: LogoTile.RGB, _ contrast: Double) -> Double {
        let ground = 1.05 / LogoColor.whiteContrast(tile)
        let sum = lights.enumerated().reduce(0.0) { sum, part in
            let light = Double(part.offset) / 255 + 0.05
            return sum + Double(part.element) * min(1, (max(light, ground) / min(light, ground) - 1) / (contrast - 1))
        }
        return sum / Double(max(1, opaque))
    }

    private mutating func readHues(_ groups: [Group]) {
        var main = Group(), hues: [(hue: Double, count: Int)] = [], x = 0.0, y = 0.0, lineX = 0.0, lineY = 0.0
        for group in groups where group.count > 0 {
            if group.weight > main.weight { main = group }
            let hue = LogoColor(group.color).hue
            hues.append((hue, group.count))
            // hues are angles and add up as directions: 359 and 1 are both red.
            x += cos(hue * .pi / 180) * Double(group.count)
            y += sin(hue * .pi / 180) * Double(group.count)
            // twice the angle puts opposite hues in one place.
            lineX += cos(hue * .pi / 90) * Double(group.count)
            lineY += sin(hue * .pi / 90) * Double(group.count)
        }
        guard main.count > 0 else { return }
        accent = main.color
        let hue = LogoColor(main.color).hue
        for other in hues where LogoColor.turn(other.hue, hue) <= Self.nearHue { likeAccent += other.count }
        spread = 1 - hypot(x, y) / Double(colored)
        guard hypot(x, y) >= Double(colored) * Self.oneSide || hypot(lineX, lineY) >= Double(colored) * Self.oneLine else { return }
        if likeAccent * 2 >= colored { return self.main = accent }
        // 10 degrees in a part, and a family is five parts wide.
        var parts = [Int](repeating: 0, count: 36)
        for other in hues { parts[Int(other.hue / 10) % 36] += other.count }
        let sums = parts.indices.map { first in (0..<5).reduce(0) { $0 + parts[(first + $1) % 36] } }
        guard let most = sums.max(), let first = sums.firstIndex(of: most), Double(most) >= Double(colored) * Self.mainShare else { return }
        var best = Group()
        for group in groups where group.weight > best.weight {
            if (Int(LogoColor(group.color).hue / 10) - first + 36) % 36 < 5 { best = group }
        }
        self.main = best.color
    }
}

/// Stretches of pixels in one row that touch the ones above them, and so
/// form one shape: a letter, a sign, the hole of an O.
struct LogoShapes {
    var spans: [(start: Int, end: Int, shape: Int)] = []
    var count = 0

    /// The shapes of all pixels with one of the bits in `mask`. With `corners`, shapes that meet at a corner are one.
    init(_ bits: UnsafeBufferPointer<UInt8>, width: Int, mask: UInt8, corners: Bool) {
        spans.reserveCapacity(2048)
        // a shape that met another one has it as its root.
        var root: [Int] = []
        func find(_ shape: Int) -> Int {
            var shape = shape
            while root[shape] != shape { shape = root[shape] }
            return shape
        }
        let reach = corners ? 1 : 0
        var above = 0, first = 0
        for row in stride(from: 0, to: bits.count, by: width) {
            (above, first) = (first, spans.count)
            var index = row, next = above
            while index < row + width {
                guard bits[index] & mask != 0 else { index += 1; continue }
                let start = index
                while index < row + width, bits[index] & mask != 0 { index += 1 }
                while next < first, spans[next].end + width + reach <= start { next += 1 }
                var shape = -1, other = next
                while other < first, spans[other].start + width < index + reach {
                    let found = find(spans[other].shape)
                    if shape < 0 { shape = found } else if shape != found { root[max(shape, found)] = min(shape, found); shape = min(shape, found) }
                    other += 1
                }
                if shape < 0 {
                    shape = root.count
                    root.append(shape)
                }
                spans.append((start, index, shape))
            }
        }
        count = root.count
        for index in spans.indices { spans[index].shape = find(spans[index].shape) }
    }
}

/// The separate parts of a logo on clear space: letters, signs, crests.
struct LogoParts {
    struct Part {
        /// Its pixels, how many of them are lost on each tile, are light or have no color, and its rows.
        var area = 0, faint = 0, pale = 0, light = 0, dull = 0, rows = 0
        /// The sum of its colors.
        var red = 0, green = 0, blue = 0
        /// The box around it.
        var top = Int.max, bottom = 0, left = Int.max, right = 0

        var isFaint: Bool { Double(faint) >= Double(area) * 0.35 }
        var isPale: Bool { Double(pale) >= Double(area) * 0.6 }
        var isDull: Bool { Double(dull) >= Double(area) * 0.94 }
        /// Black or gray with no color in it. A dark crest full of light detail is a drawing, and its negative is wrong.
        var isDarkLettering: Bool { isFaint && isDull && Double(light) <= Double(area) * 0.3 }
        var isPaleLettering: Bool { isPale && isDull }
        /// Its color on average.
        var color: LogoTile.RGB { LogoTile.RGB(UInt8(red / area), UInt8(green / area), UInt8(blue / area)) }
    }

    /// The contrast of small lettering, which is what WCAG asks of text.
    private static let wordContrast = 4.5
    /// With less than this part of the contrast it needs, a word is lost.
    private static let lostBelow = 0.75
    /// Lettering from this height on is large, as a part of the tile's height. In the guide it is 17 points.
    private static let largeAbove = 0.28
    /// A solid shape from this height on is a dot or a box, and not the dot of an i.
    private static let shapeAbove = 0.1

    let width: Int
    var all: [Part]
    private let spans: [(start: Int, end: Int, shape: Int)]
    /// The height of the tile in pixels of the canvas.
    private let tileHeight: Double

    init(_ canvas: LogoCanvas, _ tally: LogoTally) {
        let width = canvas.width, ink = tally.ink ?? .full
        self.width = width
        // the ink fills the inner box of a tile, and the guide's tiles are 3:2.
        tileHeight = max(ink.width * Double(width) / (LogoTile.boxWidth * 1.5), ink.height * Double(canvas.height) / LogoTile.boxHeight)
        (all, spans) = tally.bits.withUnsafeBufferPointer { bits in canvas.pixels.withUnsafeBufferPointer { pixels in
            let shapes = LogoShapes(bits, width: width, mask: 0xFF, corners: true)
            var all = [Part](repeating: Part(), count: shapes.count)
            for (start, end, shape) in shapes.spans {
                var faint = 0, pale = 0, light = 0, dull = 0, red = 0, green = 0, blue = 0
                for index in start..<end {
                    let here = Int(bits[index])
                    red += Int(pixels[index * 4])
                    green += Int(pixels[index * 4 + 1])
                    blue += Int(pixels[index * 4 + 2])
                    light += here >> 1 & 1
                    faint += here >> 3 & 1
                    pale += here >> 4 & 1
                    dull += here >> 5 & 1
                }
                all[shape].area += end - start
                all[shape].faint += faint
                all[shape].pale += pale
                all[shape].light += light
                all[shape].dull += dull
                all[shape].rows += 1
                all[shape].red += red
                all[shape].green += green
                all[shape].blue += blue
                all[shape].top = min(all[shape].top, start / width)
                all[shape].bottom = max(all[shape].bottom, start / width)
                all[shape].left = min(all[shape].left, start % width)
                all[shape].right = max(all[shape].right, (end - 1) % width)
            }
            return (all, shapes.spans)
        } }
    }

    /// The contrast that a part needs on a tile. A word in the tile's own hue has only its lightness to
    /// stand out. Another hue, large lettering, and a dot or a box are easy to see.
    private func contrast(of part: Part, on tile: LogoColor) -> Double {
        let color = LogoColor(part.color), height = Double(part.bottom - part.top + 1), width = Double(part.right - part.left + 1)
        let isOther = color.chroma >= 0.04 && (tile.chroma < 0.015 || LogoColor.turn(color.hue, tile.hue) > 45)
        let isShape = height >= tileHeight * Self.shapeAbove && Double(part.area) >= height * width * 0.68 && max(height, width) < min(height, width) * 2
        return isOther || isShape || height >= tileHeight * Self.largeAbove ? LogoTile.contrast : Self.wordContrast
    }

    /// How many pixels are in parts that are hard to read on a dark tile.
    func lost(on tile: LogoTile.RGB) -> Int {
        let ground = LogoColor(tile), against = LogoColor.whiteContrast(tile)
        // black lettering turns white, so it is not lost.
        return all.reduce(0) { sum, part in
            guard part.area > 0, !part.isDarkLettering else { return sum }
            return against / LogoColor.whiteContrast(part.color) < contrast(of: part, on: ground) * Self.lostBelow ? sum + part.area : sum
        }
    }

    /// Makes the parts that are too dim for a dark tile lighter, until they read. Only the lightness
    /// changes, since the hue is the brand's.
    func lift(_ canvas: inout LogoCanvas, on tile: LogoTile.RGB) {
        let ground = LogoColor(tile), against = LogoColor.whiteContrast(tile)
        // one step for a whole part, so its shading stays.
        let steps = all.map { part -> [Int]? in
            guard part.area > 0, !part.isDarkLettering else { return nil }
            // white lettering inside of a box has to read too.
            let limit = max(against / contrast(of: part, on: ground), part.light * 50 > part.area ? LogoTile.contrast : 1)
            guard LogoColor.whiteContrast(part.color) > limit else { return nil }
            let lighter = LogoColor(part.color).moved(toWhiteContrast: limit).rgb
            return [Int(lighter.red) - Int(part.color.red), Int(lighter.green) - Int(part.color.green), Int(lighter.blue) - Int(part.color.blue)]
        }
        canvas.pixels.withUnsafeMutableBufferPointer { pixels in
            for (start, end, shape) in spans {
                guard let step = steps[shape] else { continue }
                // the soft edge lies outside of the span, and so can the next letter.
                let row = start / width * width
                for index in max(row, start - 2)..<min(row + width, end + 2) where start..<end ~= index || pixels[index * 4 + 3] < 128 {
                    for channel in 0..<3 { pixels[index * 4 + channel] = UInt8(min(255, max(0, Int(pixels[index * 4 + channel]) + step[channel]))) }
                }
            }
        }
    }

    /// Swaps dark and light in the lettering, so its holes stay holes. White turns into `white`.
    func swap(_ canvas: inout LogoCanvas, white: LogoTile.RGB, where isLettering: (Part) -> Bool) {
        let swaps = all.map(isLettering), room = 255 - Int(white.red)
        canvas.pixels.withUnsafeMutableBufferPointer { pixels in
            for (start, end, shape) in spans where swaps[shape] {
                // the soft edge lies outside of the span.
                let row = start / width * width
                for index in max(row, start - 2)..<min(row + width, end + 2) {
                    let gray = (Int(pixels[index * 4]) + Int(pixels[index * 4 + 1]) + Int(pixels[index * 4 + 2])) / 3
                    for channel in index * 4..<index * 4 + 3 { pixels[channel] = UInt8(255 - gray * room / 255) }
                }
            }
        }
    }
}
