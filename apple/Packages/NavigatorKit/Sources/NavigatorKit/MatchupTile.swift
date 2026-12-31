import Foundation

// parity: search.live-games
/// The colors of a game's art: each side in the color of its team, lit from
/// its outer corner and darker beside the other side, with the team's crest.
// a crest is loaded from the web, as a channel's logo is. none is in the app or in its source: they belong to the teams, and both
// app stores name them as a reason to refuse an app. so a side without one shows its short code.
public struct MatchupTile: Hashable, Sendable {
    public struct Half: Hashable, Sendable {
        /// What a scoreboard calls the team: "LAL".
        public let code: String
        public let ground: LogoTile.RGB
        /// The same color with light on it.
        public let glow: LogoTile.RGB
        /// The same color in the shadow of the other side.
        public let shade: LogoTile.RGB
        /// The color of the code.
        public let ink: LogoTile.RGB
        /// Where the picture of its crest is, or of its flag.
        public let icon: URL?
        /// A flag is a full picture with corners, and not a sign on a clear ground.
        public let isFlag: Bool
    }

    public let leading: Half
    public let trailing: Half

    /// Nil unless both sides are teams that the app knows.
    public init?(_ game: LiveGame) {
        guard game.sides.count == 2, let one = game.sides[0].team, let other = game.sides[1].team else { return nil }
        self.init(one, other)
    }

    init?(_ one: SportsTeam, _ other: SportsTeam) {
        let first = one.colors.map(LogoTile.RGB.init), second = other.colors.map(LogoTile.RGB.init)
        guard first.count > 1, second.count > 1 else { return nil }
        // red against red is one tile, so a side plays in its second color, as teams do on the field. the guest changes first.
        var best: (one: Half, other: Half, distance: Double)?
        for (a, b) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
            let kit = Self.half(one, first[a]), against = Self.half(other, second[b])
            let distance = LogoColor.distance(kit.ground, against.ground)
            if distance > best?.distance ?? -1 { best = (kit, against, distance) }
            if distance > 0.14 { break }
        }
        guard let pair = best else { return nil }
        (leading, trailing) = (pair.one, pair.other)
    }

    private static func half(_ team: SportsTeam, _ color: LogoTile.RGB) -> Half {
        // the channel tiles' own rule, so a yellow team has black letters here as a yellow logo has there.
        let tile = LogoTile.tile(for: color)
        // moved in lightness only. white light turns a red pink, and the colors have to stay as strong as the team's own.
        func moved(_ by: Double) -> LogoTile.RGB {
            var color = LogoColor(tile.ground)
            color.lightness = min(0.97, max(0, color.lightness + by))
            return color.rgb
        }
        let isLight = LogoColor(tile.ground).lightness > 0.7
        return Half(code: team.code, ground: tile.ground, glow: moved(isLight ? 0.06 : 0.1), shade: moved(isLight ? -0.13 : -0.11), ink: tile.ink,
                    icon: team.icon, isFlag: team.league == "INT")
    }
}

/// What a crest looks like at its edge, read once from its picture.
public struct MatchupCrest: Sendable {
    /// The part of the picture that is drawn on, in shares of its width and height.
    public let left, top, width, height: Double
    /// The colors where the crest ends, each with its share.
    let rim: [(color: LogoTile.RGB, share: Double)]

    /// `pixels` are red, green, blue and alpha, with the colors multiplied by
    /// the alpha, row by row. Nil for a picture with nothing on it.
    public init?(pixels: [UInt8], width: Int, height: Int) {
        guard width > 2, height > 2, pixels.count >= width * height * 4 else { return nil }
        func alpha(_ x: Int, _ y: Int) -> UInt8 { x < 0 || y < 0 || x >= width || y >= height ? 0 : pixels[(y * width + x) * 4 + 3] }
        var (minX, minY, maxX, maxY) = (width, height, -1, -1)
        var tally: [Int: (red: Int, green: Int, blue: Int, count: Int)] = [:], total = 0
        // two pixels in: the last one is half clear, and its color is not the crest's own.
        let reach = max(1, width / 100)
        for y in 0..<height {
            for x in 0..<width where alpha(x, y) > 40 {
                (minX, minY, maxX, maxY) = (min(minX, x), min(minY, y), max(maxX, x), max(maxY, y))
                guard alpha(x, y) > 240, alpha(x - reach - 1, y) < 40 || alpha(x + reach + 1, y) < 40 || alpha(x, y - reach - 1) < 40 || alpha(x, y + reach + 1) < 40
                else { continue }
                let at = (y * width + x) * 4, (red, green, blue) = (Int(pixels[at]), Int(pixels[at + 1]), Int(pixels[at + 2]))
                let key = (red >> 5) << 6 | (green >> 5) << 3 | blue >> 5, sum = tally[key] ?? (0, 0, 0, 0)
                tally[key] = (sum.red + red, sum.green + green, sum.blue + blue, sum.count + 1)
                total += 1
            }
        }
        guard maxX >= minX, maxY >= minY else { return nil }
        left = Double(minX) / Double(width)
        top = Double(minY) / Double(height)
        self.width = Double(maxX - minX + 1) / Double(width)
        self.height = Double(maxY - minY + 1) / Double(height)
        rim = tally.values.map { sum in
            (LogoTile.RGB(UInt8(sum.red / sum.count), UInt8(sum.green / sum.count), UInt8(sum.blue / sum.count)), Double(sum.count) / Double(total))
        }
    }

    /// Whether the crest needs a line around it on that color.
    // a red crest on its team's red is only holes. with a thin white line it reads, and the ground keeps the team's color.
    public func needsLine(on ground: LogoTile.RGB) -> Bool {
        rim.reduce(0) { $0 + (LogoColor.distance($1.color, ground) < 0.2 ? $1.share : 0) } > 0.3
    }
}

extension LogoColor {
    /// How far apart two colors look.
    static func distance(_ one: LogoTile.RGB, _ other: LogoTile.RGB) -> Double {
        let (a, b) = (LogoColor(one), LogoColor(other)), turn = (a.hue - b.hue) * .pi / 180
        let light = a.lightness - b.lightness
        return (light * light + max(0, a.chroma * a.chroma + b.chroma * b.chroma - 2 * a.chroma * b.chroma * cos(turn))).squareRoot()
    }
}

extension LogoTile.RGB {
    init(_ hex: UInt32) { self.init(UInt8(hex >> 16 & 0xFF), UInt8(hex >> 8 & 0xFF), UInt8(hex & 0xFF)) }
}
