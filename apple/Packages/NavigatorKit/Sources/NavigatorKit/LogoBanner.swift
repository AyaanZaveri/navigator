import Foundation

// logos that fill their canvas: banners, finished pictures, and marks on a white sheet.
extension LogoCanvas {
    /// The shape of the guide's tile.
    private static let tileAspect = 1.5
    /// A shine is a tint of its background. A row end farther off is lettering that touches the edge.
    private static let shineReach = 200

    /// The color most of the outer two pixels share. Grouped and not
    /// averaged, so lettering that touches the edge is outvoted.
    func border() -> (color: LogoTile.RGB, share: Double)? {
        var ring: [LogoTile.RGB] = []
        func add(_ x: Int, _ y: Int) {
            guard x >= 0, x < width, y >= 0, y < height, alpha(y * width + x) > 200 else { return }
            ring.append(color(y * width + x))
        }
        for x in 0..<width { for y in [0, 1, height - 2, height - 1] { add(x, y) } }
        for y in 0..<height { for x in [0, 1, width - 2, width - 1] { add(x, y) } }
        func group(_ color: LogoTile.RGB) -> Int { (Int(color.red) / 24 * 11 + Int(color.green) / 24) * 11 + Int(color.blue) / 24 }
        var sizes = [Int](repeating: 0, count: 1331)
        for color in ring { sizes[group(color)] += 1 }
        guard !ring.isEmpty, let largest = sizes.max() else { return nil }
        let main = sizes.firstIndex(of: largest)
        var red = 0, green = 0, blue = 0
        for color in ring where group(color) == main { (red, green, blue) = (red + Int(color.red), green + Int(color.green), blue + Int(color.blue)) }
        let shared = LogoTile.RGB(UInt8(red / largest), UInt8(green / largest), UInt8(blue / largest))
        return (shared, Double(ring.count { $0.distance(to: shared) < Self.tolerance }) / Double(ring.count))
    }

    /// Makes the white around a logo clear, and leaves the white inside it.
    mutating func cutPaper() {
        let width = self.width, height = self.height, count = self.count
        var isCut = [Bool](repeating: false, count: count), soft: [Int] = []
        pixels.withUnsafeMutableBufferPointer { pixels in
            isCut.withUnsafeMutableBufferPointer { isCut in
                // how far a pixel is from white. a checkerboard drawn as a stand-in for clear space is light gray.
                func ink(_ index: Int) -> Int { 255 - Int(min(pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2])) }
                var open: [Int] = []
                func visit(_ index: Int) {
                    guard !isCut[index], pixels[index * 4 + 3] < 128 || ink(index) <= Self.tolerance else { return }
                    isCut[index] = true
                    open.append(index)
                }
                for x in 0..<width { visit(x); visit(count - width + x) }
                for y in 0..<height { visit(y * width); visit(y * width + width - 1) }
                while let index = open.popLast() {
                    let x = index % width
                    if x > 0 { visit(index - 1) }
                    if x < width - 1 { visit(index + 1) }
                    if index >= width { visit(index - width) }
                    if index < count - width { visit(index + width) }
                }
                // a pixel at the edge is part ink and part white. the strongest ink beside it says how much.
                var edges: [(index: Int, alpha: Int)] = []
                for y in 0..<height {
                    for x in 0..<width where !isCut[y * width + x] {
                        let index = y * width + x, near = max(0, x - 1)...min(width - 1, x + 1), rows = max(0, y - 1)...min(height - 1, y + 1)
                        guard rows.contains(where: { v in near.contains { isCut[v * width + $0] } }) else { continue }
                        var strongest = 72
                        for v in rows { for u in near where !isCut[v * width + u] { strongest = max(strongest, ink(v * width + u)) } }
                        edges.append((index, ink(index) * 255 / strongest))
                    }
                }
                for (index, alpha) in edges where alpha < 255 {
                    for channel in index * 4..<index * 4 + 3 {
                        pixels[channel] = UInt8(max(0, 255 - (255 - Int(pixels[channel])) * 255 / max(1, alpha)))
                    }
                    pixels[index * 4 + 3] = UInt8(alpha)
                    soft.append(index)
                }
                for index in 0..<count where isCut[index] { for channel in index * 4..<index * 4 + 4 { pixels[channel] = 0 } }
            }
        }
        self.soft = soft
    }

    /// Moves a near black background to `color`. White stays white, and what
    /// lies between moves by its share.
    mutating func lift(from black: LogoTile.RGB, to color: LogoTile.RGB) {
        func table(_ from: UInt8, _ to: UInt8) -> [UInt8] {
            let from = Int(from), to = Int(to)
            return (0...255).map { UInt8(to + max(0, $0 - from) * (255 - to) / (255 - from)) }
        }
        let red = table(black.red, color.red), green = table(black.green, color.green), blue = table(black.blue, color.blue)
        pixels.withUnsafeMutableBufferPointer { pixels in
            for at in stride(from: 0, to: pixels.count, by: 4) {
                pixels[at] = red[Int(pixels[at])]
                pixels[at + 1] = green[Int(pixels[at + 1])]
                pixels[at + 2] = blue[Int(pixels[at + 2])]
            }
        }
    }

    /// How much of a logo's edge does not have the tile's color.
    func seam(on tile: LogoTile.RGB) -> Double {
        let margin = self.margin, band = max(2, min(width, height) / 20)
        var total = 0, left = 0
        for y in margin..<height - margin {
            let isEdge = y < margin + band || y >= height - margin - band
            for x in margin..<width - margin where isEdge || x < margin + band || x >= width - margin - band {
                total += 1
                if color(y * width + x).distance(to: tile) > 6 { left += 1 }
            }
        }
        return Double(left) / Double(max(1, total))
    }

    /// A finished picture in the shape of a tile. What it lacks above and
    /// below, or at the sides, goes on from its own edges. Nil when it cannot.
    func picture(border: LogoTile.RGB?) -> LogoCanvas? {
        // round corners and a drawn frame would show inside the tile.
        let isRound = [0, width - 1, count - width, count - 1].contains { alpha($0) < 250 }
        let trim = isRound ? margin : max(1, min(width, height) / 50)
        let across = width - trim * 2, down = height - trim * 2
        guard across > 4, down > 4 else { return nil }
        let shape = Double(across) / Double(down)
        guard shape >= 0.8, shape <= 3.2, isCalm(trim: trim, border: border) else { return nil }
        // a mark that is not in the middle can be, on a tile of the border's color.
        if border != nil, let ink = self.ink(filled: true) {
            guard abs(ink.left + ink.width / 2 - 0.5) < 0.07, abs(ink.top + ink.height / 2 - 0.5) < 0.07 else { return nil }
        }
        // a little air on every side, or a name touches the edge of the tile.
        let wide = across * 28 / 25, high = down * 28 / 25
        var picture = LogoCanvas(width: max(wide, Int(Double(high) * Self.tileAspect)), height: max(high, Int(Double(wide) / Self.tileAspect)))
        let left = (picture.width - across) / 2, top = (picture.height - down) / 2, size = picture.width

        let behind = border ?? LogoTile.base, back = [Int(behind.red), Int(behind.green), Int(behind.blue)]
        pixels.withUnsafeBufferPointer { pixels in
            picture.pixels.withUnsafeMutableBufferPointer { drawn in
                for y in 0..<down {
                    let from = (trim + y) * width + trim, to = (top + y) * size + left
                    // what is left of a round corner takes the color beside it.
                    var first = 0, last = across - 1
                    while first < last, pixels[(from + first) * 4 + 3] < 250 { first += 1 }
                    while last > first, pixels[(from + last) * 4 + 3] < 250 { last -= 1 }
                    for x in 0..<across {
                        let source = (from + min(last, max(first, x))) * 4, alpha = Int(pixels[source + 3])
                        // clear spots inside a picture show what is around it.
                        for channel in 0..<3 {
                            drawn[(to + x) * 4 + channel] = UInt8((Int(pixels[source + channel]) * alpha + back[channel] * (255 - alpha)) / 255)
                        }
                    }
                }
            }
        }
        picture.extend(columns: left..<left + across, rows: top..<top + down)
        return picture
    }

    /// Continues the outer lines of a part of the canvas to the edges of the canvas.
    private mutating func extend(columns: Range<Int>, rows: Range<Int>) {
        let width = self.width, height = self.height
        pixels.withUnsafeMutableBufferPointer { pixels in
            func copy(_ from: Int, _ to: Int) { for channel in 0..<3 { pixels[to * 4 + channel] = pixels[from * 4 + channel] } }
            for y in rows {
                for x in 0..<columns.lowerBound { copy(y * width + columns.lowerBound, y * width + x) }
                for x in columns.upperBound..<width { copy(y * width + columns.upperBound - 1, y * width + x) }
            }
            for x in 0..<width {
                for y in 0..<rows.lowerBound { copy(rows.lowerBound * width + x, y * width + x) }
                for y in rows.upperBound..<height { copy((rows.upperBound - 1) * width + x, y * width + x) }
            }
        }
    }

    /// Whether each edge of a picture has a few colors at most, so that it can go on outside.
    private func isCalm(trim: Int, border: LogoTile.RGB?) -> Bool {
        let across = width - trim * 2, down = height - trim * 2, first = trim * width + trim
        var solid = 0, framed = 0
        for (from, step, count) in [(first, 1, across), (first + (down - 1) * width, 1, across), (first, width, down), (first + across - 1, width, down)] {
            // a step is a change that lasts.
            var steps = 0, began = 0, isNarrow = false, hasGap = false
            var even: LogoTile.RGB?, last: (at: Int, color: LogoTile.RGB)?
            for at in 0..<count where alpha(from + at * step) >= 250 {
                let color = self.color(from + at * step)
                solid += 1
                if let border, color.distance(to: border) >= 60 { framed += 1 }
                if let last {
                    if (at - last.at) * 20 > count { hasGap = true }
                    if color.distance(to: last.color) < 16 {
                        if let even, color.distance(to: even) >= 48 {
                            if steps > 0, (at - began) * 8 < count { isNarrow = true }
                            steps += 1
                            began = at
                        }
                        even = color
                    }
                }
                last = (at, color)
            }
            // corners can be round or slanted. a gap in an edge is a shape, and a narrow stretch is a part of the mark.
            guard steps <= 3, !isNarrow, !hasGap else { return false }
        }
        // a line in another color runs around the picture: that color is the tile's.
        return framed * 2 < solid
    }

    /// Takes the shine out of a banner. When a row starts and ends in one
    /// color, that color is the row's background, so the whole row can move
    /// to the tile's color. Nil, and no change, when the rows are not like
    /// that: a photo or a texture.
    mutating func flatten(border: LogoTile.RGB?) -> LogoTile.RGB? {
        typealias RGB = LogoTile.RGB
        let width = self.width, height = self.height, margin = self.margin
        guard width > margin * 2, height > margin * 2 else { return nil }
        let rows = margin..<height - margin
        let left = rows.map { self.color($0 * width + margin) }, right = rows.map { self.color($0 * width + width - 1 - margin) }
        // a shine often ends in a curve, so a row's background can be the
        // color a few rows up or down.
        let reach = max(2, rows.count / 7)
        func near(_ row: Int) -> Range<Int> { max(0, row - reach)..<min(left.count, row + reach + 1) }
        // light can fall from one side, so the two ends may differ, but each
        // must run smoothly from row to row. a photo or a texture does not.
        func jumps(_ ends: [RGB]) -> Int { zip(ends, ends.dropFirst()).count { $0.distance(to: $1) >= Self.tolerance } }
        let matching = left.indices.count { row in near(row).contains { left[row].distance(to: right[$0]) < Self.tolerance * 3 } }
        guard Double(matching) >= Double(rows.count) * 0.9, max(jumps(left), jumps(right)) <= 3 else { return nil }
        // two colors, one above the other, are a design. a shine is only paler.
        guard !zip(left, left.dropFirst(3)).contains(where: { $0.distance(to: $1) >= 90 && LogoColor.differs($0, $1) }) else { return nil }
        let color = border ?? left.sorted { LogoColor.whiteContrast($0) < LogoColor.whiteContrast($1) }[left.count / 2]
        guard (left + right).allSatisfy({ $0.distance(to: color) < Self.shineReach }) else { return nil }

        pixels.withUnsafeMutableBufferPointer { pixels in
            func paint(_ index: Int, _ color: RGB) { (pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2]) = (color.red, color.green, color.blue) }
            for y in rows {
                // the few different backgrounds this row can have, by their two ends.
                var backgrounds: [(RGB, RGB)] = []
                for row in near(y - margin) where !backgrounds.contains(where: { $0.0.distance(to: left[row]) < 6 && $0.1.distance(to: right[row]) < 6 }) {
                    backgrounds.append((left[row], right[row]))
                }
                // where light falls from no side, equal pixels move equally.
                let isEven = backgrounds.allSatisfy { $0.0 == $0.1 }
                var last: (from: RGB, to: RGB)?
                for x in 0..<width {
                    let index = y * width + x, pixel = RGB(pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2])
                    if isEven, let last, last.from == pixel { paint(index, last.to); continue }
                    let across = Double(x) / Double(width)
                    func blend(_ a: UInt8, _ b: UInt8) -> UInt8 { UInt8(Double(a) + (Double(b) - Double(a)) * across) }
                    var nearest = color, off = Int.max
                    for (start, end) in backgrounds {
                        let here = RGB(blend(start.red, end.red), blend(start.green, end.green), blend(start.blue, end.blue)), away = here.distance(to: pixel)
                        if away < off { (nearest, off) = (here, away) }
                    }
                    var moved = color
                    if off > 14 {
                        // the mark is painted over the shine, so the farther a pixel
                        // is from the background, the more of it stays.
                        let share = 1 - min(1, Double(off - 14) / 80)
                        func move(_ value: UInt8, _ from: UInt8, _ to: UInt8) -> UInt8 {
                            UInt8(min(255, max(0, (Double(value) - Double(Int(from) - Int(to)) * share).rounded())))
                        }
                        moved = RGB(move(pixel.red, nearest.red, color.red), move(pixel.green, nearest.green, color.green), move(pixel.blue, nearest.blue, color.blue))
                    }
                    paint(index, moved)
                    last = (pixel, moved)
                }
            }
            // the drawn frame around a banner is not part of its mark.
            for y in 0..<height {
                for x in 0..<width where x < margin || y < margin || x >= width - margin || y >= height - margin {
                    paint(y * width + x, color)
                    pixels[(y * width + x) * 4 + 3] = 255
                }
            }
        }
        return color
    }
}
