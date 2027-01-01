import Foundation

// parity: search.live-games
/// The colors of a game's art: each side in the color of its team, with its
/// second color along the edge where the two meet, and the team's crest.
// a crest is loaded from the web, as a channel's logo is. none is in the app or in its source: they belong to the teams, and both
// app stores name them as a reason to refuse an app. so a side without one shows its short code.
public struct MatchupTile: Hashable, Sendable {
    public struct Half: Hashable, Sendable {
        /// What a scoreboard calls the team: "LAL".
        public let code: String
        public let ground: LogoTile.RGB
        /// The team's other color.
        public let trim: LogoTile.RGB
        /// The color of the code.
        public let ink: LogoTile.RGB
        /// Where the picture of its crest is, or of its flag.
        public let icon: URL?
        /// A flag is a full picture with corners, and not a sign on a clear ground.
        public let isFlag: Bool
        public fileprivate(set) var portrait: TennisPortrait?
    }

    public private(set) var leading: Half
    public private(set) var trailing: Half

    /// Dark player colors in the same diagonal order as the tile, before any images load.
    public var playerTints: [LogoTile.RGB] {
        [leading.ground, leading.trim, trailing.trim, trailing.ground].map { source in
            var color = LogoColor(source)
            color.lightness = min(color.lightness, 0.285)
            color.chroma = min(color.chroma, 0.075)
            return color.rgb
        }
    }

    public init?(_ game: LiveGame) {
        self.init(game, players: TennisUpdates.bundled)
    }

    // parity: search.tennis-flags
    /// Only the drawing uses the countries. Player names and game identity stay intact.
    init?(_ game: LiveGame, players: @autoclosure () -> TennisRoster?) {
        guard game.sides.count == 2 else { return nil }
        let first = game.sides[0], second = game.sides[1]
        if let one = first.team, let other = second.team {
            self.init(one, other)
            return
        }
        let sport = game.matchup.athleteSport
        guard first.team == nil, second.team == nil, game.matchup.tennisSingles || sport != nil,
              let roster = players(),
              let pair = roster.pair(first.name, second.name, tour: sport ?? game.matchup.tennisTour) else { return nil }
        let left = roster.portraits[pair.0.id], right = roster.portraits[pair.1.id]
        let photos = left != nil && right != nil && left?.url != right?.url
        func side(_ player: TennisRoster.Player, _ name: String) -> SportsTeam? {
            if let country = SportsTeams.shared.country(code: player.country) { return country }
            // A fighter may have a licensed photo without a confirmed country for sport.
            guard sport != nil, photos else { return nil }
            let initials = name.split(separator: " ").prefix(2).compactMap(\.first)
            return SportsTeam(id: player.id, league: "ATHLETE", code: String(initials).uppercased(),
                              name: name, short: name, colors: [0x374151, 0x64748B], sport: nil)
        }
        guard let one = side(pair.0, first.name), let other = side(pair.1, second.name),
              var tile = MatchupTile(one, other) else { return nil }
        if photos {
            tile.leading.portrait = left
            tile.trailing.portrait = right
        }
        self = tile
    }

    init?(_ one: SportsTeam, _ other: SportsTeam) {
        let first = one.colors.map(LogoTile.RGB.init), second = other.colors.map(LogoTile.RGB.init)
        guard first.count > 1, second.count > 1 else { return nil }
        // red against red is one tile, so a side plays in its second color, as teams do on the field. the guest changes first.
        var best: (one: Half, other: Half, distance: Double)?
        for (a, b) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
            let kit = Self.half(one, first[a], trim: first[1 - a]), against = Self.half(other, second[b], trim: second[1 - b])
            let distance = LogoColor.distance(kit.ground, against.ground)
            if distance > best?.distance ?? -1 { best = (kit, against, distance) }
            if distance > 0.14 { break }
        }
        guard let pair = best else { return nil }
        (leading, trailing) = (pair.one, pair.other)
    }

    private static func half(_ team: SportsTeam, _ color: LogoTile.RGB, trim: LogoTile.RGB) -> Half {
        // the channel tiles' own rule, so a yellow team has black letters here as a yellow logo has there.
        let tile = LogoTile.tile(for: color)
        var ground = LogoColor(tile.ground), second = LogoColor(trim)
        // a mid blue is too bright for a white crest, and a navy too dark to be a color. what has black letters stays: a darker gold is brown.
        if tile.ink == LogoTile.white { ground.lightness = min(0.57, max(0.34, ground.lightness)) }
        // silver, or a gray second color is a white streak that takes the edge of a white crest.
        second.lightness = min(second.chroma < 0.03 ? 0.74 : 0.88, max(0.37, second.lightness))
        return Half(code: team.code, ground: ground.rgb, trim: second.rgb, ink: tile.ink, icon: team.icon, isFlag: team.league == "INT")
    }
}

/// The two teams' colors as they flow around each other, small and without
/// its grain, to be drawn larger.
// a formula and not a picture, so it is there before anything is loaded, for every pair of teams and in both apps.
public struct MatchupGround: Sendable {
    public enum Shape: Hashable, Sendable {
        /// 16:9, for a row and beside a title.
        case tile
        /// The top of a sheet. It is clear at the bottom, and half clear behind the sheet's title.
        case sheet
    }

    public let width: Int
    public let height: Int
    /// Red, green, blue and alpha, with the colors multiplied by the alpha, row by row.
    public private(set) var pixels: [UInt8]

    /// `isDark` is what is around it. Beside white, the same colors look far heavier, so they have less shadow there.
    public init(_ tile: MatchupTile, _ shape: Shape, isDark: Bool) {
        width = 160
        height = shape == .tile ? 90 : 110
        pixels = [UInt8](repeating: 255, count: width * height * 4)
        let sides = [tile.leading, tile.trailing].map { Colors($0, isDark: isDark) }
        for y in 0..<height {
            let down = (Double(y) + 0.5) / Double(height)
            // a sheet is taller, so its colors keep the slope that they have in a row.
            let v = shape == .tile ? down : (down - 0.475) * 1.42 + 0.5
            let alpha = Self.alpha(down, shape, isDark)
            for x in 0..<width {
                let u = (Double(x) + 0.5) / Double(width)
                let edge = 0.055 + 0.095 * abs(v - 0.5), side = u - 0.5 + 0.48 * (v - 0.5) + 0.04 * sin(7 * v - 0.5)
                let share = Self.step(-edge, edge, side)
                // the second side is the first one turned around, so the pair looks the same from both ends.
                let color = share <= 0 ? sides[0].at(u, v) : share >= 1 ? sides[1].at(1 - u, 1 - v) : mix(sides[0].at(u, v), sides[1].at(1 - u, 1 - v), share)
                let at = (y * width + x) * 4, all = color * alpha
                (pixels[at], pixels[at + 1], pixels[at + 2], pixels[at + 3]) = (UInt8(all.x.rounded()), UInt8(all.y.rounded()), UInt8(all.z.rounded()), UInt8((alpha * 255).rounded()))
            }
        }
    }

    /// The color at a place, in shares of the width and the height, without the sheet behind it.
    public func color(_ u: Double, _ v: Double) -> LogoTile.RGB {
        let x = min(width - 1, max(0, Int(u * Double(width)))), y = min(height - 1, max(0, Int(v * Double(height)))), at = (y * width + x) * 4
        let alpha = max(1, Double(pixels[at + 3]))
        func whole(_ part: UInt8) -> UInt8 { UInt8(min(255, (Double(part) * 255 / alpha).rounded())) }
        return LogoTile.RGB(whole(pixels[at]), whole(pixels[at + 1]), whole(pixels[at + 2]))
    }

    /// How much lighter or darker a grain is, from -1 to 1. Small steps are the most common.
    // a soft change over a whole sheet has visible steps without it.
    public static func grain(_ x: Int, _ y: Int) -> Double {
        var mixed = UInt32(truncatingIfNeeded: x) &* 374_761_393 &+ UInt32(truncatingIfNeeded: y) &* 668_265_263
        mixed = (mixed ^ (mixed >> 13)) &* 1_274_126_177
        mixed ^= mixed >> 16
        return Double((mixed & 0xFFFF) + (mixed >> 16)) / 65535 - 1
    }

    /// One side's colors: dark at the outer end, then the team's color, light, and the second color at its rim.
    private struct Colors {
        let ground, glow, shade, trim: SIMD3<Double>

        init(_ half: MatchupTile.Half, isDark: Bool) {
            let base = isDark ? LogoColor(half.ground) : Self.calm(LogoColor(half.ground)), isLight = base.lightness > 0.7
            // moved in lightness only. white light turns a red pink, and the colors have to stay the team's own.
            func toned(_ change: Double, _ chroma: Double = 1) -> SIMD3<Double> {
                var color = base
                color.lightness = min(0.97, max(0, color.lightness + change))
                color.chroma *= chroma
                return Self.vector(color.rgb)
            }
            (ground, glow) = (toned(0), toned(isLight ? 0.05 : 0.09))
            shade = !isDark ? toned(-0.04) : isLight ? toned(-0.1) : toned(-0.15, 0.77)
            trim = Self.vector(isDark ? half.trim : Self.calm(LogoColor(half.trim)).rgb)
        }

        /// The color for a white page: no color is dark, and none is so strong that it shouts.
        private static func calm(_ color: LogoColor) -> LogoColor {
            var color = color
            if color.lightness < 0.7 { color.lightness = 0.53 + max(0, color.lightness - 0.34) * 0.4 }
            // a navy that is only made lighter is gray, so it gets more of its blue. black stays gray.
            if color.chroma > 0.04 { color.chroma = 0.13 + (color.chroma - 0.13) * 0.75 }
            return color
        }

        func at(_ u: Double, _ v: Double) -> SIMD3<Double> {
            let bend = v - 0.81 + 0.39 * u * u + 0.09 * sin(5 * u - 1.2)
            let wash = mix(shade, ground, MatchupGround.step(0.45, 0.83, v + 0.8 * u))
            return mix(mix(wash, glow, MatchupGround.step(-0.37, -0.03, bend)), trim, MatchupGround.step(-0.11, 0.085, bend))
        }

        private static func vector(_ rgb: LogoTile.RGB) -> SIMD3<Double> { SIMD3(Double(rgb.red), Double(rgb.green), Double(rgb.blue)) }
    }

    /// How much of the color there is over the sheet.
    private static func alpha(_ down: Double, _ shape: Shape, _ isDark: Bool) -> Double {
        guard shape == .sheet else { return 1 }
        // the sheet's title is black in light mode. the veil ends above the crests, or it takes the edge of a white one.
        let title = (isDark ? 0.55 : 0.72) * step(0.35, 0, down)
        return (1 - max(step(0.615, 0.91, down), title)) * (1 - step(0.7, 0.9, down))
    }

    /// 0 at one end, 1 at the other, and slow at both.
    static func step(_ from: Double, _ to: Double, _ value: Double) -> Double {
        let share = min(1, max(0, (value - from) / (to - from)))
        return share * share * (3 - 2 * share)
    }
}

private func mix(_ one: SIMD3<Double>, _ other: SIMD3<Double>, _ share: Double) -> SIMD3<Double> { one + (other - one) * share }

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
        // a red number on blue is far from it in color, but as dark, so the eye still does not find its edge.
        rim.reduce(0) { $0 + (LogoColor.distance($1.color, ground, hue: 0.5) < 0.27 ? $1.share : 0) } > 0.3
    }

    /// Whether the line is black there, and not white.
    public static func isLight(_ ground: LogoTile.RGB) -> Bool { LogoColor(ground).lightness > 0.68 }
}

extension LogoColor {
    /// How far apart two colors look. `hue` is how much the color itself counts beside how light it is.
    static func distance(_ one: LogoTile.RGB, _ other: LogoTile.RGB, hue: Double = 1) -> Double {
        let (a, b) = (LogoColor(one), LogoColor(other)), turn = (a.hue - b.hue) * .pi / 180
        let light = a.lightness - b.lightness
        return (light * light + hue * max(0, a.chroma * a.chroma + b.chroma * b.chroma - 2 * a.chroma * b.chroma * cos(turn))).squareRoot()
    }
}

extension LogoTile.RGB {
    init(_ hex: UInt32) { self.init(UInt8(hex >> 16 & 0xFF), UInt8(hex >> 8 & 0xFF), UInt8(hex & 0xFF)) }
}
