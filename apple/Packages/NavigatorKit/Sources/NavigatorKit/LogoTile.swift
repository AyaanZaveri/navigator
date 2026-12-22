import Foundation

// the logo pass from portal hop, whose /tiles page explains every rule and
// shows the logos behind each number. channel logos come from hosts that agree
// on nothing: white ink, black ink, finished rectangles, wide margins. on one
// neutral tile half of them are hard to read.
/// How a channel's logo sits on its tile: the tile's color, the logo redrawn
/// in white where that color comes from the logo, and where its ink is.
public struct LogoTile: Codable, Equatable, Sendable {
    public struct RGB: Codable, Equatable, Hashable, Sendable {
        public var red: UInt8
        public var green: UInt8
        public var blue: UInt8

        public init(_ red: UInt8, _ green: UInt8, _ blue: UInt8) {
            (self.red, self.green, self.blue) = (red, green, blue)
        }
    }

    /// Which rule decided.
    public enum Route: String, Codable, Sendable {
        /// Drawn as it is on the neutral tile.
        case plain
        /// The logo fills its canvas, and the tile continues its edge color.
        case border
        /// Many colors beside dark lettering, on a light tile.
        case paper
        /// Dark ink with no color, turned white.
        case whitened
        /// One color: the tile takes it and the mark turns white.
        case redrawn
    }

    public var route: Route
    /// The tile's color, or nil for the neutral tile.
    public var color: RGB?
    /// The redrawn logo, premultiplied RGBA8 in the measured size, or nil to draw the original.
    public var pixels: [UInt8]?
    /// The canvas's width over its height.
    public var aspect: Double
    /// Where the ink is inside the canvas.
    public var ink: WordmarkBounds
    /// White artwork with no color of its own, which reads on any dark enough tile.
    public var isWhite = false

    /// The tile in a color the logo does not have, such as the one behind an
    /// older version of it. Nil when white is hard to read on it, or when it
    /// is as gray as the neutral tile.
    public func recolored(_ color: RGB) -> LogoTile? {
        let chroma = Int(max(color.red, color.green, color.blue)) - Int(min(color.red, color.green, color.blue))
        guard isWhite, chroma > 40, Self.whiteContrast(color) >= Self.contrast else { return nil }
        var tile = self
        tile.color = color
        return tile
    }

    /// The longest edge to measure. The largest tile is under 400 pixels wide.
    public static let maxEdge = 384
    /// The neutral tile. One color in light and dark mode: what is left for
    /// it is almost all white artwork, which needs a dark tile.
    public static let base = RGB(0x26, 0x26, 0x26)
    static let paper = RGB(0xFA, 0xFA, 0xFA)

    private static let opaqueBelow = 0.12
    private static let manyHuesAbove = 0.25
    /// The tile's color must be the color of the logo, not of one small part of it.
    private static let accentShareBelow = 0.8
    private static let colorfulAbove = 0.04
    private static let enclosedAbove = 0.55
    private static let evenAbove = 0.6
    private static let contrast = 3.0
    private static let borderShare = 0.6
    /// A shine is a tint of its background. A row end farther off is lettering that touches the edge.
    private static let shineReach = 200
    private static let tolerance = 28
    private static let wordmarkShare = 0.15
    private static let wordmarkDark = 0.4
    private static let darkInkShare = 0.35
    private static let darkInk = 0.45
    /// Ink this far from white is under 1.7:1 on the neutral tile.
    private static let faintAbove = 9.0
    private static let faintShare = 0.35
    private static let looseLightShare = 0.4
    private static let shineShare = 0.02
    private static let engravedShare = 0.03

    private enum Kind { static let clear: UInt8 = 0, mark: UInt8 = 1, light: UInt8 = 2 }
    private enum Ink { static let clear: UInt8 = 0, light: UInt8 = 1, dark: UInt8 = 2, color: UInt8 = 3 }

    /// What the rules need to know about one color.
    private struct Reading {
        var kind = Kind.clear, ink = Ink.clear
        var isDark = false, isFaint = false, isDim = false
        var hueX = 0.0, hueY = 0.0
        var hue = 0, chroma = 0

        init() {}

        init(_ rgb: RGB) {
            let (hue, saturation, lightness) = hsl(rgb)
            let hasColor = saturation > 0.25 && lightness > 0.12 && lightness < 0.95
            kind = hasColor || lightness < 0.5 ? Kind.mark : Kind.light
            isDark = lightness < darkInk
            isDim = lightness < 0.8
            ink = hasColor ? Ink.color : isDark ? Ink.dark : Ink.light
            isFaint = whiteContrast(rgb) > faintAbove
            guard hasColor else { return }
            hueX = cos(hue * .pi / 180)
            hueY = sin(hue * .pi / 180)
            self.hue = Int(hue / 10) % 36
            // chroma, not saturation: pale pink and pure red are equally saturated.
            chroma = Int(max(rgb.red, rgb.green, rgb.blue)) - Int(min(rgb.red, rgb.green, rgb.blue))
        }
    }

    /// Measures a premultiplied RGBA8 logo. Nil for an empty buffer.
    public static func make(rgba source: [UInt8], width: Int, height: Int) -> LogoTile? {
        let count = width * height
        guard width > 0, height > 0, source.count >= count * 4 else { return nil }

        // premultiplied edges read darker than the file stores them, which moves every lightness test.
        var pixels = source
        pixels.withUnsafeMutableBufferPointer { pixels in
            var at = 0
            while at < count * 4 {
                let alpha = Int(pixels[at + 3])
                if alpha > 0, alpha < 255 {
                    pixels[at] = UInt8(min(255, (Int(pixels[at]) * 255 + alpha / 2) / alpha))
                    pixels[at + 1] = UInt8(min(255, (Int(pixels[at + 1]) * 255 + alpha / 2) / alpha))
                    pixels[at + 2] = UInt8(min(255, (Int(pixels[at + 2]) * 255 + alpha / 2) / alpha))
                }
                at += 4
            }
        }

        var kind = [UInt8](repeating: Kind.clear, count: count), inks = [UInt8](repeating: Ink.clear, count: count)
        var opaque = 0, colored = 0, gray = 0, darkGray = 0, dark = 0, faint = 0, dim = 0
        // hues are angles and add up as directions: 359 and 1 are both red.
        var hueX = 0.0, hueY = 0.0
        var hues = [Int](repeating: 0, count: 36)
        var bestChroma = 0
        var accent: RGB?
        pixels.withUnsafeBufferPointer { pixels in
            kind.withUnsafeMutableBufferPointer { kind in
                inks.withUnsafeMutableBufferPointer { inks in
                    // a logo is mostly runs of one color, so a color is read once per run.
                    var last = -1
                    var reading = Reading()
                    var index = 0
                    while index < count {
                        let at = index * 4
                        if pixels[at + 3] >= 128 {
                            let packed = Int(pixels[at]) << 16 | Int(pixels[at + 1]) << 8 | Int(pixels[at + 2])
                            if packed != last {
                                last = packed
                                reading = Reading(RGB(pixels[at], pixels[at + 1], pixels[at + 2]))
                                if reading.chroma > bestChroma {
                                    (bestChroma, accent) = (reading.chroma, RGB(pixels[at], pixels[at + 1], pixels[at + 2]))
                                }
                            }
                            opaque += 1
                            kind[index] = reading.kind
                            inks[index] = reading.ink
                            if reading.isDark { dark += 1 }
                            if reading.isDim { dim += 1 }
                            if reading.isFaint { faint += 1 }
                            if reading.ink == Ink.color {
                                colored += 1
                                hueX += reading.hueX
                                hueY += reading.hueY
                                hues[reading.hue] += 1
                            } else {
                                gray += 1
                                if reading.isDark { darkGray += 1 }
                            }
                        }
                        index += 1
                    }
                }
            }
        }

        let aspect = Double(width) / Double(height)
        func tile(_ route: Route, _ color: RGB? = nil) -> LogoTile {
            LogoTile(route: route, color: color, pixels: nil, aspect: aspect,
                     ink: ink(pixels, width: width, height: height, filled: route == .border))
        }

        if 1 - Double(opaque) / Double(count) < opaqueBelow {
            let edge = border(pixels, width: width, height: height)
            let border = edge.flatMap { $0.share >= borderShare ? $0.color : nil }
            guard let color = flatten(&pixels, width: width, height: height, border: border) else {
                return border.map { tile(.border, $0) } ?? tile(.plain)
            }
            var result = tile(.border, color)
            result.pixels = pixels
            return result
        }

        let spread = colored < 20 ? 0 : 1 - hypot(hueX / Double(colored), hueY / Double(colored))
        // the hues within 30 degrees of the accent. a yellow logo with a pink
        // corner is not one color, though its average says so.
        let accentHue = accent.map { Int(hsl($0).0 / 10) % 36 } ?? 0
        let likeAccent = (-3...3).reduce(0) { $0 + hues[(accentHue + $1 + 36) % 36] }
        if spread > manyHuesAbove || colored >= 20 && Double(likeAccent) / Double(colored) < accentShareBelow {
            let hasLettering = Double(gray) / Double(opaque) >= wordmarkShare
            let isDark = gray > 0 && Double(darkGray) / Double(gray) >= wordmarkDark
            // dark blue lettering is as lost on a dark tile as black is.
            let isFaint = Double(faint) / Double(opaque) >= faintShare
            return hasLettering && isDark || isFaint ? tile(.paper, paper) : tile(.plain)
        }

        let color: RGB
        let hasColor = opaque > 0 && Double(colored) / Double(opaque) >= colorfulAbove
        if hasColor, let accent {
            color = darkened(accent)
        } else {
            guard opaque > 0, Double(dark) / Double(opaque) >= darkInkShare else {
                var result = tile(.plain)
                // no dark or gray parts either: those would sink into a colored tile.
                result.isWhite = opaque > 0 && Double(dark) / Double(opaque) < 0.05 && Double(dim) / Double(opaque) < 0.1
                return result
            }
            color = base
        }
        if hasColor, darkGray > 0, Double(engraved(inks, width: width, height: height)) / Double(opaque) >= engravedShare {
            // dark lettering on a colored box: in one color, both turn into a blank block.
            return Double(faint) / Double(opaque) >= faintShare ? tile(.paper, paper) : tile(.plain)
        }
        let light = fillHoles(&pixels, kind, width: width, height: height, color: color)
        // the logo keeps its own colors in two cases, so start from the file again.
        if Double(light.shine) / Double(opaque) >= shineShare {
            // a glossy mark turns to a blob in one color.
            return tile(.paper, paper)
        }
        if Double(light.loose) / Double(opaque) >= looseLightShare {
            // white lettering already reads on the dark tile, and one small
            // colored sign beside it is not the channel's color.
            return tile(.plain)
        }
        // white ink, and premultiplied again for drawing. where the ink is does not depend on its color.
        var result = tile(hasColor ? .redrawn : .whitened, hasColor ? color : nil)
        // painted holes have the neutral tile's color, so only a logo without them can move.
        result.isWhite = !hasColor && light.painted == 0
        pixels.withUnsafeMutableBufferPointer { pixels in
            kind.withUnsafeBufferPointer { kind in
                var index = 0
                while index < count {
                    let at = index * 4, alpha = Int(pixels[at + 3])
                    if kind[index] == Kind.mark {
                        let white = UInt8(alpha)
                        (pixels[at], pixels[at + 1], pixels[at + 2]) = (white, white, white)
                    } else if alpha < 255 {
                        pixels[at] = UInt8((Int(pixels[at]) * alpha + 127) / 255)
                        pixels[at + 1] = UInt8((Int(pixels[at + 1]) * alpha + 127) / 255)
                        pixels[at + 2] = UInt8((Int(pixels[at + 2]) * alpha + 127) / 255)
                    }
                    index += 1
                }
            }
        }
        result.pixels = pixels
        return result
    }

    /// Where to draw the whole canvas so its ink fills `width` by `height`.
    /// The logo's own margin hangs outside and is cut off.
    public func placement(width: Double, height: Double) -> (x: Double, y: Double, width: Double, height: Double) {
        let fitted = min(width, height * aspect)
        // a tiny mark in a large canvas grows, but not until it is soft.
        let drawn = min(width / ink.width, height / ink.height * aspect, fitted * (route == .border ? 2.6 : 1.8))
        let tall = drawn / aspect
        return (width / 2 - drawn * (ink.left + ink.width / 2), height / 2 - tall * (ink.top + ink.height / 2), drawn, tall)
    }

    // MARK: Rules

    /// How many dark gray pixels sit on color: each run of them that has color at both ends.
    private static func engraved(_ inks: [UInt8], width: Int, height: Int) -> Int {
        inks.withUnsafeBufferPointer { inks in
            var total = 0, index = 0
            for _ in 0..<height {
                var last = Ink.clear, run = 0
                for _ in 0..<width {
                    let here = inks[index]
                    index += 1
                    if here == Ink.dark { run += 1; continue }
                    if run > 0, last == Ink.color, here == Ink.color { total += run }
                    (last, run) = (here, 0)
                }
            }
            return total
        }
    }

    /// Paints the light regions inside the mark with the tile's color, so
    /// the hole of an O stays a hole when the mark turns white. Returns how
    /// many light pixels are a painted shine, how many stand free, and how many were painted.
    private static func fillHoles(_ pixels: inout [UInt8], _ kind: [UInt8], width: Int, height: Int, color: RGB) -> (shine: Int, loose: Int, painted: Int) {
        var shine = 0, loose = 0, painted = 0
        var seen = [Bool](repeating: false, count: kind.count)
        var region: [Int] = []
        for start in 0..<kind.count where kind[start] == Kind.light && !seen[start] {
            region.removeAll(keepingCapacity: true)
            region.append(start)
            seen[start] = true
            var head = 0, onMark = 0, onRest = 0
            // the values inside, away from the soft edge.
            var inside: [UInt8] = []
            while head < region.count {
                let index = region[head]
                head += 1
                let x = index % width, y = index / width
                var edge = false
                // four neighbors: a diagonal gap would join a hole to the outside.
                func visit(_ isInside: Bool, _ next: Int) {
                    guard isInside else { onRest += 1; edge = true; return }
                    if kind[next] == Kind.light {
                        if !seen[next] { seen[next] = true; region.append(next) }
                    } else {
                        edge = true
                        if kind[next] == Kind.mark { onMark += 1 } else { onRest += 1 }
                    }
                }
                visit(x > 0, index - 1)
                visit(x < width - 1, index + 1)
                visit(y > 0, index - width)
                visit(y < height - 1, index + width)
                if !edge { inside.append(min(pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2])) }
            }
            guard onMark + onRest > 0, Double(onMark) / Double(onMark + onRest) >= enclosedAbove else {
                loose += region.count
                continue
            }
            // a hole is one flat color. a painted shine fades, and cutting it
            // out would take a bite from a glossy logo.
            if inside.count > 40 {
                let middle = Int(inside.sorted()[inside.count / 2])
                let even = inside.count { abs(Int($0) - middle) < tolerance }
                if Double(even) / Double(inside.count) < evenAbove {
                    shine += region.count
                    continue
                }
            }
            painted += region.count
            for index in region {
                (pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2]) = (color.red, color.green, color.blue)
            }
        }
        return (shine, loose, painted)
    }

    /// Takes the shine out of a banner. When a row starts and ends in one
    /// color, that color is the row's background, so the whole row can move
    /// to the tile's color. Nil, and no change, when the rows are not like
    /// that: a photo or a texture.
    private static func flatten(_ pixels: inout [UInt8], width: Int, height: Int, border: RGB?) -> RGB? {
        let margin = margin(width, height)
        guard width > margin * 2, height > margin * 2 else { return nil }
        func at(_ x: Int, _ y: Int) -> RGB {
            let index = (y * width + x) * 4
            return RGB(pixels[index], pixels[index + 1], pixels[index + 2])
        }
        let rows = margin..<(height - margin)
        let left = rows.map { at(margin, $0) }, right = rows.map { at(width - 1 - margin, $0) }
        // a shine often ends in a curve, so a row's background can be the
        // color a few rows up or down.
        let reach = max(2, rows.count / 7)
        func near(_ row: Int) -> StrideTo<Int> { stride(from: max(0, row - reach), to: min(left.count, row + reach + 1), by: 1) }
        // light can fall from one side, so the two ends may differ, but each
        // must run smoothly from row to row. a photo or a texture does not.
        func jumps(_ ends: [RGB]) -> Int { zip(ends, ends.dropFirst()).count { distance($0, $1) >= tolerance } }
        let matching = left.indices.count { row in near(row).contains { distance(left[row], right[$0]) < tolerance * 3 } }
        guard Double(matching) >= Double(rows.count) * 0.9, max(jumps(left), jumps(right)) <= 3 else { return nil }
        let color = border ?? left.sorted { whiteContrast($0) < whiteContrast($1) }[left.count / 2]
        guard (left + right).allSatisfy({ distance($0, color) < shineReach }) else { return nil }
        for y in rows {
            // the few different backgrounds this row can have, by their two ends.
            var backgrounds: [(RGB, RGB)] = []
            for row in near(y - margin) where !backgrounds.contains(where: { distance($0.0, left[row]) < 6 && distance($0.1, right[row]) < 6 }) {
                backgrounds.append((left[row], right[row]))
            }
            for x in 0..<width {
                let pixel = at(x, y)
                let across = Double(x) / Double(width)
                func blend(_ a: UInt8, _ b: UInt8) -> UInt8 { UInt8(Double(a) + (Double(b) - Double(a)) * across) }
                var nearest = color, off = Int.max
                for (start, end) in backgrounds {
                    let here = RGB(blend(start.red, end.red), blend(start.green, end.green), blend(start.blue, end.blue))
                    let away = distance(here, pixel)
                    if away < off { (nearest, off) = (here, away) }
                }
                let index = (y * width + x) * 4
                if off <= 14 {
                    (pixels[index], pixels[index + 1], pixels[index + 2]) = (color.red, color.green, color.blue)
                    continue
                }
                // the mark is painted over the shine, so the farther a pixel
                // is from the background, the more of it stays.
                let share = 1 - min(1, Double(off - 14) / 80)
                func moved(_ value: UInt8, _ from: UInt8, _ to: UInt8) -> UInt8 {
                    UInt8(min(255, max(0, (Double(value) - Double(Int(from) - Int(to)) * share).rounded())))
                }
                pixels[index] = moved(pixel.red, nearest.red, color.red)
                pixels[index + 1] = moved(pixel.green, nearest.green, color.green)
                pixels[index + 2] = moved(pixel.blue, nearest.blue, color.blue)
            }
        }
        // the drawn frame around a banner is not part of its mark.
        for y in 0..<height {
            for x in 0..<width where x < margin || y < margin || x >= width - margin || y >= height - margin {
                let index = (y * width + x) * 4
                (pixels[index], pixels[index + 1], pixels[index + 2], pixels[index + 3]) = (color.red, color.green, color.blue, 255)
            }
        }
        return color
    }

    /// The outer pixels of a filled logo often hold a drawn frame or a rounded corner.
    private static func margin(_ width: Int, _ height: Int) -> Int { max(2, Int(Double(min(width, height)) * 0.06)) }

    /// The color most of the outer two pixels share. Grouped and not
    /// averaged, so lettering that touches the edge is outvoted.
    private static func border(_ pixels: [UInt8], width: Int, height: Int) -> (color: RGB, share: Double)? {
        var ring: [RGB] = []
        func add(_ x: Int, _ y: Int) {
            guard x >= 0, x < width, y >= 0, y < height, pixels[(y * width + x) * 4 + 3] > 200 else { return }
            let index = (y * width + x) * 4
            ring.append(RGB(pixels[index], pixels[index + 1], pixels[index + 2]))
        }
        for x in 0..<width { for y in [0, 1, height - 2, height - 1] { add(x, y) } }
        for y in 0..<height { for x in [0, 1, width - 2, width - 1] { add(x, y) } }
        let groups = Dictionary(grouping: ring) { RGB($0.red / 24, $0.green / 24, $0.blue / 24) }
        guard let largest = groups.values.max(by: { $0.count < $1.count }) else { return nil }
        func mean(_ channel: KeyPath<RGB, UInt8>) -> UInt8 {
            UInt8(largest.reduce(0) { $0 + Int($1[keyPath: channel]) } / largest.count)
        }
        let color = RGB(mean(\.red), mean(\.green), mean(\.blue))
        let near = ring.count { distance($0, color) < tolerance }
        return (color, Double(near) / Double(ring.count))
    }

    /// Where the mark is. A filled logo has no clear space to ignore, so
    /// each row is compared with its own two ends: many banners have a shine
    /// from edge to edge, and it is background, not mark.
    private static func ink(_ pixels: [UInt8], width: Int, height: Int, filled: Bool) -> WordmarkBounds {
        func at(_ x: Int, _ y: Int) -> RGB {
            let index = (y * width + x) * 4
            return RGB(pixels[index], pixels[index + 1], pixels[index + 2])
        }
        let margin = filled ? margin(width, height) : 0
        guard width > margin * 2, height > margin * 2 else { return .full }
        var rows = [Int](repeating: 0, count: height), columns = [Int](repeating: 0, count: width)
        pixels.withUnsafeBufferPointer { pixels in
            columns.withUnsafeMutableBufferPointer { columns in
                for y in margin..<(height - margin) {
                    let ends = (at(margin, y), at(width - 1 - margin, y))
                    var inked = 0, x = margin, index = (y * width + margin) * 4
                    while x < width - margin {
                        if pixels[index + 3] >= 128 {
                            let here = RGB(pixels[index], pixels[index + 1], pixels[index + 2])
                            if !filled || min(distance(here, ends.0), distance(here, ends.1)) >= tolerance {
                                inked += 1
                                columns[x] += 1
                            }
                        }
                        x += 1
                        index += 4
                    }
                    rows[y] = inked
                }
            }
        }
        // two pixels, so one speck does not shrink the logo.
        guard let top = rows.firstIndex(where: { $0 > 1 }), let bottom = rows.lastIndex(where: { $0 > 1 }),
              let left = columns.firstIndex(where: { $0 > 1 }), let right = columns.lastIndex(where: { $0 > 1 }) else { return .full }
        return WordmarkBounds(left: Double(left) / Double(width), top: Double(top) / Double(height),
                              width: Double(right - left + 1) / Double(width), height: Double(bottom - top + 1) / Double(height))
    }

    // MARK: Color

    private static func distance(_ a: RGB, _ b: RGB) -> Int {
        max(abs(Int(a.red) - Int(b.red)), abs(Int(a.green) - Int(b.green)), abs(Int(a.blue) - Int(b.blue)))
    }

    /// How much light each of the 256 channel values gives off.
    private static let linear: [Double] = (0...255).map {
        let c = Double($0) / 255
        return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
    }

    static func whiteContrast(_ color: RGB) -> Double {
        1.05 / (0.2126 * linear[Int(color.red)] + 0.7152 * linear[Int(color.green)] + 0.0722 * linear[Int(color.blue)] + 0.05)
    }

    /// The lightest form of a color that white still reads on, at 3:1. By
    /// contrast and not lightness, because yellow gives off far more light than red.
    static func darkened(_ color: RGB) -> RGB {
        guard whiteContrast(color) < contrast else { return color }
        let (hue, saturation, lightness) = hsl(color)
        var low = 0.0, high = lightness
        for _ in 0..<20 {
            let middle = (low + high) / 2
            if whiteContrast(rgb(hue, saturation, middle)) >= contrast { low = middle } else { high = middle }
        }
        return rgb(hue, saturation, low)
    }

    private static func hsl(_ color: RGB) -> (Double, Double, Double) {
        let r = Double(color.red) / 255, g = Double(color.green) / 255, b = Double(color.blue) / 255
        let high = max(r, g, b), low = min(r, g, b)
        let delta = high - low, lightness = (high + low) / 2
        guard delta > 0 else { return (0, 0, lightness) }
        var hue = high == r ? ((g - b) / delta).truncatingRemainder(dividingBy: 6) : high == g ? (b - r) / delta + 2 : (r - g) / delta + 4
        hue *= 60
        if hue < 0 { hue += 360 }
        return (hue, delta / (1 - abs(2 * lightness - 1)), lightness)
    }

    private static func rgb(_ hue: Double, _ saturation: Double, _ lightness: Double) -> RGB {
        let c = (1 - abs(2 * lightness - 1)) * saturation
        let m = lightness - c / 2
        let x = c * (1 - abs((hue / 60).truncatingRemainder(dividingBy: 2) - 1))
        let (r, g, b): (Double, Double, Double) = switch Int(hue / 60) % 6 {
        case 0: (c, x, 0)
        case 1: (x, c, 0)
        case 2: (0, c, x)
        case 3: (0, x, c)
        case 4: (x, 0, c)
        default: (c, 0, x)
        }
        func byte(_ value: Double) -> UInt8 { UInt8(min(255, max(0, ((value + m) * 255).rounded()))) }
        return RGB(byte(r), byte(g), byte(b))
    }
}
