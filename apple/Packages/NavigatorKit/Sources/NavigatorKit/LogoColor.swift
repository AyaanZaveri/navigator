import Foundation

// the tiles change brand colors, and a brand is a hue. hsl does not hold one: a
// dark hsl blue turns violet and a dark hsl red turns to wine, and one hsl
// lightness is bright in yellow and dark in blue. so a tile's color is made
// here, in oklch.
/// A color by how it looks: its lightness, its hue, and its chroma, which is how far it is from gray.
struct LogoColor: Equatable {
    /// From 0 to 1.
    var lightness: Double
    /// From 0 to about 0.32, the most that a screen has.
    var chroma: Double
    /// In degrees: red is near 29, yellow near 110, green near 142 and blue near 264.
    var hue: Double

    init(lightness: Double, chroma: Double, hue: Double) {
        (self.lightness, self.chroma, self.hue) = (lightness, chroma, hue)
    }

    init(_ color: LogoTile.RGB) {
        let red = Self.linear[Int(color.red)], green = Self.linear[Int(color.green)], blue = Self.linear[Int(color.blue)]
        let l = cbrt(0.4122214708 * red + 0.5363325363 * green + 0.0514459929 * blue)
        let m = cbrt(0.2119034982 * red + 0.6806995451 * green + 0.1073969566 * blue)
        let s = cbrt(0.0883024619 * red + 0.2817188376 * green + 0.6299787005 * blue)
        let a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        let b = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        lightness = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        chroma = hypot(a, b)
        let turn = atan2(b, a) * 180 / .pi
        hue = turn < 0 ? turn + 360 : turn
    }

    /// The color for the screen. Where a screen has less chroma, the chroma
    /// goes down until it fits: a channel that is cut off would move the hue.
    var rgb: LogoTile.RGB {
        let (red, green, blue) = light(chroma: fits(chroma) ? chroma : mostChroma)
        func byte(_ value: Double) -> UInt8 {
            let value = min(1, max(0, value))
            return UInt8((255 * (value <= 0.0031308 ? value * 12.92 : 1.055 * pow(value, 1 / 2.4) - 0.055)).rounded())
        }
        return LogoTile.RGB(byte(red), byte(green), byte(blue))
    }

    /// The most chroma that a screen has at this lightness and hue.
    var mostChroma: Double {
        var low = 0.0, high = 0.4
        for _ in 0..<16 {
            let middle = (low + high) / 2
            if fits(middle) { low = middle } else { high = middle }
        }
        return low
    }

    /// The share of the most chroma. Equal shares look equally rich, and equal
    /// chroma does not: a screen has twice as much for blue as for cyan.
    var richness: Double {
        let most = mostChroma
        return most > 0.001 ? min(1, chroma / most) : 0
    }

    /// The same color, lighter or darker, with this contrast to white. It keeps
    /// its chroma, or its richness when that is more: a pale pink that only gets darker is dusty.
    func moved(toWhiteContrast limit: Double) -> LogoColor {
        let richness = self.richness
        func at(_ lightness: Double) -> LogoColor {
            var color = LogoColor(lightness: lightness, chroma: chroma, hue: hue)
            color.chroma = max(chroma, richness * color.mostChroma)
            return color
        }
        var low = 0.0, high = 1.0
        for _ in 0..<16 {
            let middle = (low + high) / 2
            if Self.whiteContrast(at(middle).rgb) >= limit { low = middle } else { high = middle }
        }
        return at(low)
    }

    /// The red, green and blue light, outside of 0 to 1 where a screen has none.
    private func light(chroma: Double) -> (Double, Double, Double) {
        let a = chroma * cos(hue * .pi / 180), b = chroma * sin(hue * .pi / 180)
        let l = lightness + 0.3963377774 * a + 0.2158037573 * b
        let m = lightness - 0.1055613458 * a - 0.0638541728 * b
        let s = lightness - 0.0894841775 * a - 1.2914855480 * b
        let long = l * l * l, medium = m * m * m, short = s * s * s
        return (4.0767416621 * long - 3.3077115913 * medium + 0.2309699292 * short,
                -1.2684380046 * long + 2.6097574011 * medium - 0.3413193965 * short,
                -0.0041960863 * long - 0.7034186147 * medium + 1.7076147010 * short)
    }

    private func fits(_ chroma: Double) -> Bool {
        let (red, green, blue) = light(chroma: chroma)
        return min(red, green, blue) >= -0.0005 && max(red, green, blue) <= 1.0005
    }

    /// How far apart two hues are, from 0 to 180 degrees.
    static func turn(_ one: Double, _ two: Double) -> Double {
        let turn = abs(one - two)
        return min(turn, 360 - turn)
    }

    /// Whether two colors are more than two shades of one.
    static func differs(_ one: LogoTile.RGB, _ two: LogoTile.RGB) -> Bool {
        let one = LogoColor(one), two = LogoColor(two), isGray = one.chroma < 0.04
        guard isGray == (two.chroma < 0.04) else { return true }
        return !isGray && turn(one.hue, two.hue) > 20
    }

    /// How much light each of the 256 channel values gives off.
    static let linear: [Double] = (0...255).map {
        let c = Double($0) / 255
        return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
    }

    /// The contrast of two colors, as WCAG counts it.
    static func contrast(_ one: LogoTile.RGB, _ two: LogoTile.RGB) -> Double {
        let one = whiteContrast(one), two = whiteContrast(two)
        return max(one, two) / min(one, two)
    }

    /// The contrast of white on a color, as WCAG counts it.
    static func whiteContrast(_ color: LogoTile.RGB) -> Double {
        1.05 / (0.2126 * linear[Int(color.red)] + 0.7152 * linear[Int(color.green)] + 0.0722 * linear[Int(color.blue)] + 0.05)
    }
}
