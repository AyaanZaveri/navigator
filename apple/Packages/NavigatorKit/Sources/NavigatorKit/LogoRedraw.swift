import Foundation

/// What happens to a logo that turns into one color.
struct LogoHoles {
    /// How many light pixels stand free, and how many were painted.
    var loose = 0, painted = 0
    /// How many pixels of lettering melt into what is beside them.
    var lost = 0
    /// How many ends the stretches of the mark have, and how many steps between
    /// two colors are inside them. The ends stay, and the steps go.
    var ends = 0, merged = 0
}

// a logo in one color, white or black on a tile that has its color.
extension LogoCanvas {
    private static let enclosedAbove = 0.55
    private static let evenAbove = 0.6

    /// Takes away the soft shadow under a logo. A flat tile has none, and one turned white is a smear.
    mutating func dropShadow() {
        func isShade(_ index: Int) -> Bool {
            let color = self.color(index), alpha = self.alpha(index)
            return alpha > 0 && alpha < 230 && max(color.red, color.green, color.blue) < 0x50 && color.chroma < 0x20
        }
        let shade = soft.filter { index in
            let x = index % width
            guard index >= width, index < (height - 1) * width, x > 0, x < width - 1, isShade(index),
                  isShade(index - 1), isShade(index + 1), isShade(index - width), isShade(index + width) else { return false }
            // a shadow fades. a glass panel does not.
            return alpha(index - 1) != alpha(index + 1) || alpha(index - width) != alpha(index + width)
        }
        guard shade.count * 100 >= count else { return }
        for index in shade { for near in [index, index - 1, index + 1, index - width, index + width] { pixels[near * 4 + 3] = 0 } }
    }

    /// How many pixels fade into the page: a blur or a glow, not the thin soft edge that every letter has.
    func faded() -> Int {
        func isSoft(_ index: Int) -> Bool { (13..<243).contains(alpha(index)) }
        return soft.count { index in
            let x = index % width
            guard index >= width, index < (height - 1) * width, x > 0, x < width - 1, isSoft(index),
                  isSoft(index - 1), isSoft(index + 1), isSoft(index - width), isSoft(index + width) else { return false }
            // an even glass panel has a clean outline.
            return alpha(index - 1) != alpha(index + 1) || alpha(index - width) != alpha(index + width)
        }
    }

    /// Paints the light regions inside the mark with the tile's color, so
    /// the hole of an O stays a hole when the mark turns white.
    mutating func fillHoles(_ bits: inout [UInt8], ground: LogoTile.RGB, mark: LogoTile.RGB) -> LogoHoles {
        struct Region {
            var area = 0, onMark = 0, onRest = 0, bright = 0
            /// Where its counts are in `levels`, for a region that can be a shine.
            var slot = -1, inside = 0
            var isHole = false
        }
        let width = self.width, count = self.count
        var holes = LogoHoles()
        pixels.withUnsafeMutableBufferPointer { pixels in
            bits.withUnsafeMutableBufferPointer { bits in
                func level(_ index: Int) -> Int { Int(min(pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2])) }
                // four neighbors: a diagonal gap would join a hole to the outside.
                let shapes = LogoShapes(UnsafeBufferPointer(bits), width: width, mask: LogoBit.light, corners: false)
                var regions = [Region](repeating: Region(), count: shapes.count)
                for (start, end, shape) in shapes.spans {
                    var onMark = 0, onRest = 0
                    if start % width > 0, bits[start - 1] != 0 { onMark += 1 } else { onRest += 1 }
                    if end % width > 0, bits[end] != 0 { onMark += 1 } else { onRest += 1 }
                    if start < width { onRest += end - start } else {
                        for index in start - width..<end - width where bits[index] & LogoBit.light == 0 { if bits[index] != 0 { onMark += 1 } else { onRest += 1 } }
                    }
                    if end + width > count { onRest += end - start } else {
                        for index in start + width..<end + width where bits[index] & LogoBit.light == 0 { if bits[index] != 0 { onMark += 1 } else { onRest += 1 } }
                    }
                    regions[shape].area += end - start
                    regions[shape].onMark += onMark
                    regions[shape].onRest += onRest
                }
                var slots = 0
                for index in regions.indices where regions[index].area > 0 {
                    regions[index].isHole = Double(regions[index].onMark) >= Double(regions[index].onMark + regions[index].onRest) * Self.enclosedAbove
                    if regions[index].isHole, regions[index].area > 40 {
                        regions[index].slot = slots
                        slots += 1
                    }
                }
                // the values inside a region, away from the soft edge.
                var levels = [Int](repeating: 0, count: slots * 256)
                for (start, end, shape) in shapes.spans {
                    for index in start..<end where level(index) >= 0xCC { regions[shape].bright += 1 }
                    guard regions[shape].slot >= 0, end - start > 2, start >= width, end + width <= count else { continue }
                    for index in start + 1..<end - 1 where bits[index - width] & bits[index + width] & LogoBit.light != 0 {
                        levels[regions[shape].slot * 256 + level(index)] += 1
                        regions[shape].inside += 1
                    }
                }
                // a hole is one flat color. a painted shine fades, and cutting it
                // out would take a bite from a glossy logo.
                for index in regions.indices where regions[index].inside > 40 {
                    let first = regions[index].slot * 256, inside = regions[index].inside
                    var middle = 0, below = levels[first]
                    while below <= inside / 2 { middle += 1; below += levels[first + middle] }
                    let even = levels[first + max(0, middle - Self.tolerance + 1)...first + min(255, middle + Self.tolerance - 1)].reduce(0, +)
                    if Double(even) < Double(inside) * Self.evenAbove { regions[index].isHole = false }
                }
                for region in regions {
                    if region.isHole { holes.painted += region.area } else { holes.loose += region.area }
                }
                for (start, end, shape) in shapes.spans {
                    // gray lettering is hard to read on a colored tile, so it takes the color of the mark.
                    let isHole = regions[shape].isHole
                    guard isHole || regions[shape].bright * 10 < regions[shape].area else { continue }
                    let color = isHole ? ground : mark
                    for index in start..<end {
                        if isHole { bits[index] |= LogoBit.hole }
                        (pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2]) = (color.red, color.green, color.blue)
                    }
                }
                holes.melt(UnsafeBufferPointer(pixels), UnsafeBufferPointer(bits), width: width)
            }
        }
        return holes
    }

    /// Paints the mark in one color, and leaves the holes. A black mark takes the free light parts too.
    mutating func paintMark(_ mark: LogoTile.RGB, _ bits: [UInt8], withLight: Bool) {
        let turns = withLight ? LogoBit.mark | LogoBit.light : LogoBit.mark
        pixels.withUnsafeMutableBufferPointer { pixels in
            bits.withUnsafeBufferPointer { bits in
                func paint(_ index: Int) { (pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2]) = (mark.red, mark.green, mark.blue) }
                for index in 0..<bits.count where bits[index] & turns != 0 && bits[index] & LogoBit.hole == 0 { paint(index) }
                // the faint outer half of a soft edge is too clear to count, but it has the old color.
                for index in soft where bits[index] == 0 { paint(index) }
            }
        }
    }
}

extension LogoHoles {
    /// What a single color takes from the logo, read from the stretches of each row.
    fileprivate mutating func melt(_ pixels: UnsafeBufferPointer<UInt8>, _ bits: UnsafeBufferPointer<UInt8>, width: Int) {
        enum Kind { case clear, mark, loose, hole }
        let thin = max(4, width / 24)
        for row in stride(from: 0, to: bits.count, by: width) {
            let end = row + width
            var index = row
            // the two stretches before this one.
            var before = Kind.clear, last = Kind.clear, lastLength = 0
            while index <= end {
                let start = index
                var kind = Kind.clear
                if index == end {
                    index += 1
                } else if bits[index] == 0 {
                    while index < end, bits[index] == 0 { index += 1 }
                } else if bits[index] & LogoBit.mark != 0 {
                    kind = .mark
                    while index < end, bits[index] & LogoBit.mark != 0 { index += 1 }
                    countSteps(pixels, start..<index, thin: thin)
                } else {
                    kind = bits[index] & LogoBit.hole != 0 ? .hole : .loose
                    while index < end, bits[index] & LogoBit.light != 0 { index += 1 }
                }
                // light lettering that sticks out of the mark: a part of it melts into the mark, the rest into the tile.
                if before == .mark && last == .loose && kind == .mark || before == .clear && last == .hole && kind == .clear { lost += lastLength }
                (before, last, lastLength) = (last, kind, index - start)
            }
        }
    }

    /// The steps from one even color to another in one stretch of the mark.
    private mutating func countSteps(_ pixels: UnsafeBufferPointer<UInt8>, _ stretch: Range<Int>, thin: Int) {
        func color(_ index: Int) -> LogoTile.RGB { LogoTile.RGB(pixels[index * 4], pixels[index * 4 + 1], pixels[index * 4 + 2]) }
        ends += 2
        // the end of the last even color, and where it began.
        var even = -1, began = 0, isEven = false, last = color(stretch.lowerBound)
        var steps = 0, isFirst = true, isOther = false
        for index in stretch.dropFirst() {
            let here = color(index)
            defer { last = here }
            guard here == last || here.distance(to: last) < 16 else { isEven = false; continue }
            if !isEven {
                if even < 0 {
                    began = index
                } else if index - even <= 5, here.distance(to: color(even)) >= 64 {
                    isOther = LogoColor.differs(here, color(even))
                    // a thin line around the mark is an outline, and nobody misses it.
                    if isOther, !isFirst || even - began > thin { steps += 1 }
                    isFirst = false
                    began = index
                }
                isEven = true
            }
            even = index
        }
        if isOther, stretch.upperBound - began <= thin { steps -= 1 }
        merged += max(0, steps)
    }
}
