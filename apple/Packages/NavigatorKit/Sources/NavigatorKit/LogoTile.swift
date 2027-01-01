import Foundation

// the logo pass from portal hop, whose /tiles page explains the first rules and
// shows the logos behind each number. channel logos come from hosts that agree
// on nothing: white ink, black ink, finished rectangles, wide margins. on one
// neutral tile half of them are hard to read.
//
// this file decides. LogoReading counts what is in a logo, LogoRedraw turns one
// into a single color, LogoBanner works on logos that fill their canvas, and
// LogoColor changes colors.
/// How a channel's logo sits on its tile: the tile's color, the logo redrawn
/// where that color comes from the logo, and where its ink is.
public struct LogoTile: Codable, Equatable, Sendable {
    public struct RGB: Codable, Equatable, Hashable, Sendable {
        public var red: UInt8
        public var green: UInt8
        public var blue: UInt8

        fileprivate var supportsWhiteMark: Bool { chroma > 40 && LogoColor.whiteContrast(self) >= LogoTile.contrast }

        public init(_ red: UInt8, _ green: UInt8, _ blue: UInt8) {
            (self.red, self.green, self.blue) = (red, green, blue)
        }
    }

    /// A white mark can get its color from a version that only appears in another group.
    // kept between launches, or a channel is gray in search until the guide has shown it.
    public struct SharedColors: Codable, Equatable, Sendable {
        /// By the channel and not by the file: the channel has one color, and the sources have different files of its logo.
        private var colors: [String: RGB] = [:]

        public init() {}

        /// Keep the first readable color of this channel. Never share the provider's image or stream.
        public mutating func resolve(_ tile: LogoTile, channel: LiveChannel, source: ChannelLogoSource) -> LogoTile {
            guard tile.isWhite, source != .server, !channel.identity.hasPrefix("id:") else { return tile }
            let key = channel.identity
            if let known = colors[key] {
                var result = tile
                result.color = known
                return result
            }
            if let color = tile.color, color.supportsWhiteMark {
                colors[key] = color
            }
            return tile
        }

        /// Adds the colors of an earlier launch. A color of this one stays, since it is on screen.
        public mutating func add(_ saved: SharedColors) {
            for (key, color) in saved.colors.sorted(by: { $0.key < $1.key }) {
                // before, a key was the source, the channel and the address of the logo.
                let parts = key.split(separator: "\n"), channel = parts.count == 3 ? String(parts[1]) : key
                if colors[channel] == nil { colors[channel] = color }
            }
        }
    }

    /// Which rule decided.
    public enum Route: String, Codable, Sendable {
        /// Its own colors on a dark tile.
        case plain
        /// The logo fills its canvas, and the tile continues its edge color.
        case border
        /// A finished picture, drawn from edge to edge.
        case picture
        /// Its own colors on a light tile, because the dark one would hide them.
        case paper
        /// Dark ink with no color, turned white.
        case whitened
        /// One color: the tile takes it, and the mark turns white, or black on a bright tile.
        case redrawn
    }

    public var route: Route
    /// The tile's color, or nil for the neutral tile.
    public var color: RGB?
    /// The redrawn logo, premultiplied RGBA8, `width` by `height`. Nil to draw the original.
    public var pixels: [UInt8]?
    /// The size of the drawn logo in pixels. It differs from the measured size
    /// only for a picture, which grows to the shape of a tile.
    public var width: Int
    public var height: Int
    /// Where the ink is inside the canvas.
    public var ink: WordmarkBounds
    /// White artwork with no color of its own, which reads on any dark enough tile.
    public var isWhite = false
    /// A finished rectangle that stays a small card on the tile. Only a card
    /// gets round corners: they would bite into lettering.
    public var isCard = false
    /// The file itself has dark ink, so it needs this tile: without one, a dark page hides a part of it.
    public var isLostOnDark = false
    /// The logo's main color, for a tile that does not show it: a white, gray
    /// or dark tile, or a picture that covers its tile. Nil for black, white and rainbows.
    var accent: RGB?

    /// The background of the channel's programs, and a stronger one for the part that
    /// has aired. Both keep the logo's hue and leave enough contrast for the small text.
    public func guideTint(dark: Bool, aired: Bool = false) -> RGB? {
        guard let source = accent ?? color else { return nil }
        let brand = LogoColor(source)
        guard brand.chroma >= Self.grayBelow else { return nil }
        // white or black on top would wash the hue out, so the aired part is a richer shade of it.
        let (lightness, chroma) = dark ? (aired ? (0.36, 0.085) : (0.285, 0.055)) : (aired ? (0.9, 0.08) : (0.94, 0.045))
        // the aired part goes on from the tile, so beside a darker tile the whole row is darker.
        let tile = color.map { LogoColor($0).lightness } ?? 1, share = dark ? min(1, max(0.3, tile) / 0.36) : 1
        return LogoColor(lightness: lightness * share, chroma: chroma * share, hue: Self.tileHue(brand)).rgb
    }

    /// The logo's own color for a progress bar on the tile: CNN's red on white. Nil when the tile is that
    /// color already or the bar would be hard to see, and then the bar is only light or dark.
    public var barColor: RGB? {
        guard !isPicture, let accent, LogoColor.contrast(accent, color ?? Self.base) >= Self.contrast else { return nil }
        return accent
    }

    /// A picture from edge to edge, so what is drawn on it needs a shade.
    public var isPicture: Bool { route == .picture }

    /// The tile is light, so what is drawn on it is dark.
    public var isLight: Bool { color.map(MatchupCrest.isLight) ?? false }

    /// The canvas's width over its height.
    public var aspect: Double { Double(width) / Double(height) }

    /// The tile in the brand color of another version of the logo, for white
    /// artwork that has none. Nil when white is hard to read on it, or when it
    /// is as gray as the neutral tile.
    public func recolored(like other: LogoTile) -> LogoTile? {
        // a picture can have any color, and paper has none.
        let brand: RGB? = switch other.route {
        case .border, .redrawn: other.accent ?? other.color
        case .plain: other.isCard ? other.accent : nil
        case .picture, .paper, .whitened: nil
        }
        guard isWhite, let color = brand, color.supportsWhiteMark else { return nil }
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
    static let white = RGB(0xFF, 0xFF, 0xFF)
    /// The mark on a tile that is too bright for white.
    static let black = RGB(0x16, 0x16, 0x16)
    /// The part of a tile the ink fills. The sides get more air than the top,
    /// or a wide wordmark towers over a square mark.
    public static let boxWidth = 0.72, boxHeight = 0.66

    /// Under this chroma a tile is gray. Even a deliberately tinted dark tile can have very little.
    private static let grayBelow = 0.015
    private static let opaqueBelow = 0.12
    private static let manyHuesAbove = 0.25
    /// The tile's color must be the color of the logo, not of one small part of it.
    private static let accentShareBelow = 0.88
    private static let colorfulAbove = 0.04
    /// The WCAG floor for a graphic. By APCA it is at least 61 on every hue, and 45 is enough for one.
    static let contrast = 3.0
    /// The lightness of the tiles for a logo in its own colors, the lightest first.
    private static let grounds = [0.37, 0.34, 0.31, 0.28]
    /// Their chroma for each step of lightness. With one share of it, a darker tile looks as rich.
    private static let groundRichness = 0.284
    /// How much harder to read than on the darkest one the logo may be, and how much of it may be in words that are lost.
    private static let readingLoss = 0.05, lostWords = 0.03
    private static let borderShare = 0.6
    private static let darkInkShare = 0.35
    private static let hiddenShare = 0.1
    private static let looseLightShare = 0.4
    private static let mergedShare = 0.04, lostShare = 0.006
    private static let seamShare = 0.2
    /// Blurred logos start at 0.88, and the most that glows and shines on sharp ones have is 0.17.
    private static let blurredAbove = 0.5
    /// The hues that turn to olive and mustard in the dark: gold, yellow and lime.
    private static let olive = 65.0..<131.0
    /// Yellow, and the hue of gold for a dark tile of it.
    private static let yellow = 88.0..<118.0

    // MARK: Routes

    /// Measures a premultiplied RGBA8 logo. Nil for an empty buffer, and for a logo with nothing to see.
    public static func make(rgba source: [UInt8], width: Int, height: Int) -> LogoTile? {
        guard width > 0, height > 0, source.count >= width * height * 4 else { return nil }
        var canvas = LogoCanvas(premultiplied: source, width: width, height: height)
        guard Double(canvas.clear) / Double(canvas.count) < opaqueBelow else {
            canvas.dropShadow()
            return withAccent(compose(canvas, isCut: false), canvas)
        }
        let border = canvas.border().flatMap { $0.share >= borderShare ? $0.color : nil }
        guard let border, border.isPaper else { return withAccent(filled(canvas, border: border), canvas) }
        // black or one color on a white sheet is a logo without its transparency.
        canvas.cutPaper()
        return withAccent(compose(canvas, isCut: true) ?? canvas.ink().map { drawn(.paper, paper, canvas, $0) }, canvas)
    }

    /// A white or gray tile says nothing about the channel, so the guide needs the logo's own color.
    private static func withAccent(_ tile: LogoTile?, _ canvas: LogoCanvas) -> LogoTile? {
        guard var tile, tile.accent == nil, tile.color.map({ LogoColor($0).chroma < grayBelow }) ?? true else { return tile }
        tile.accent = mainColor(LogoTally(canvas))
        return tile
    }

    /// A logo that fills its canvas.
    private static func filled(_ source: LogoCanvas, border: RGB?) -> LogoTile? {
        var canvas = source
        let flat = canvas.flatten(border: border)
        // what is left of its own background would show as a box on the tile.
        if flat.map({ canvas.seam(on: $0) >= seamShare }) ?? true, let picture = source.picture(border: border) {
            return drawn(.picture, nil, picture, .full)
        }
        guard let color = flat ?? border else {
            let tally = LogoTally(source), brand = bannerColor(tally)
            var tile = original(.plain, brand.map { ground(for: $0, tally) }, source, source.ink() ?? .full)
            tile.accent = brand
            tile.isCard = true
            return tile
        }
        guard max(color.red, color.green, color.blue) < 0x20 else {
            return canvas.ink(filled: true).map { drawn(.border, color, canvas, $0) }
        }
        // Move the black edge and its glow together so the edge meets the tile.
        let tally = LogoTally(canvas), brand = bannerColor(tally), background = brand.map { ground(for: $0, tally) } ?? base
        canvas.lift(from: color, to: background)
        guard var tile = canvas.ink(filled: true).map({ drawn(.border, background, canvas, $0) }) else { return nil }
        tile.accent = brand
        return tile
    }

    /// A filled card or a banner on black can still have one strong brand color.
    private static func bannerColor(_ tally: LogoTally) -> RGB? {
        guard let accent = tally.accent, Double(tally.colored) >= Double(tally.opaque) * colorfulAbove,
              Double(tally.likeAccent) >= Double(tally.colored) * accentShareBelow else { return nil }
        return accent
    }

    /// A logo on clear space. An `isCut` logo had a white sheet behind it, and
    /// nil means that it needs that sheet.
    private static func compose(_ source: LogoCanvas, isCut: Bool) -> LogoTile? {
        var tally = LogoTally(source)
        guard let bounds = tally.ink else { return nil }
        let opaque = Double(tally.opaque), hasColor = Double(tally.colored) >= opaque * colorfulAbove
        // several colors on a white sheet were chosen for white.
        func natural() -> LogoTile? { isCut && hasColor ? nil : own(source, tally, bounds, isCut: isCut) }

        // a yellow logo with a pink corner is not one color, though its average says so.
        if tally.colored >= 20, tally.spread > manyHuesAbove || Double(tally.likeAccent) < Double(tally.colored) * accentShareBelow { return natural() }
        // a blur in one flat color is a smudge.
        if hasColor, Double(source.faded()) >= opaque * blurredAbove { return natural() }
        var ground = base, mark = white
        if hasColor, let accent = tally.accent {
            (ground, mark) = tile(for: accent)
        } else if Double(tally.dark) < opaque * darkInkShare {
            guard var result = natural() else { return nil }
            // no dark or gray parts either: those would sink into a colored tile.
            result.isWhite = result.route == .plain && Double(tally.dark) < opaque * 0.05 && Double(tally.dim) < opaque * 0.1
            return result
        }

        var canvas = source
        let holes = canvas.fillHoles(&tally.bits, ground: ground, mark: mark)
        // white lettering already reads on the dark tile, and one small colored
        // sign beside it is not the channel's color. and parts that touch must
        // not become one.
        if Double(holes.loose) >= opaque * looseLightShare || Double(holes.merged) >= Double(holes.ends) * mergedShare
            || Double(holes.lost) >= opaque * lostShare * (hasColor ? 1 : 5) { return natural() }
        canvas.paintMark(mark, tally.bits, withLight: mark == black)

        var result = drawn(hasColor ? .redrawn : .whitened, hasColor ? ground : nil, canvas, bounds)
        result.isLostOnDark = !hasColor && !isCut
        // painted holes have the neutral tile's color, so only a logo without them can move.
        result.isWhite = !hasColor && holes.painted == 0
        return result
    }

    /// A logo in its own colors, on the tile that hides less of it. Nil when a cut logo needs its white sheet.
    private static func own(_ source: LogoCanvas, _ tally: LogoTally, _ bounds: WordmarkBounds, isCut: Bool) -> LogoTile? {
        let parts = LogoParts(source, tally)
        var hiddenOnDark = 0, hiddenOnPaper = 0, total = 0, hasDarkLettering = false, hasPaleLettering = false
        for part in parts.all where part.rows > 0 {
            total += part.rows
            if part.isPale {
                // white lettering can turn black on paper, but its owner drew it for a dark page.
                hiddenOnPaper += part.rows
                if part.isPaleLettering { hasPaleLettering = true }
            }
            if part.isFaint { if part.isDarkLettering { hasDarkLettering = true } else { hiddenOnDark += part.rows } }
        }
        var canvas = source
        if Double(hiddenOnDark) > Double(total) * hiddenShare, hiddenOnPaper < hiddenOnDark {
            guard !isCut else { return nil }
            if hasPaleLettering { parts.swap(&canvas, white: black) { $0.isPaleLettering } }
            var tile = hasPaleLettering ? drawn(.paper, paper, canvas, bounds) : original(.paper, paper, source, bounds)
            tile.isLostOnDark = true
            return tile
        }
        let tint = mainColor(tally).map { ground(for: $0, tally, parts) }, isDim = parts.lost(on: tint ?? base) > 0
        guard isDim || hasDarkLettering || isCut else { return original(.plain, tint, source, bounds) }
        // black lettering turns white beside a colored sign, as brands do it themselves on black.
        if hasDarkLettering { parts.swap(&canvas, white: base) { $0.isDarkLettering } }
        if isDim { parts.lift(&canvas, on: tint ?? base) }
        var tile = drawn(.plain, tint, canvas, bounds)
        tile.isLostOnDark = hasDarkLettering && !isCut
        return tile
    }

    /// The color for the tile or the guide. A rainbow has none, and a small colored dot is not the brand.
    private static func mainColor(_ tally: LogoTally) -> RGB? {
        Double(tally.colored) >= Double(tally.opaque) * colorfulAbove ? tally.main : nil
    }

    private static func original(_ route: Route, _ color: RGB?, _ canvas: LogoCanvas, _ ink: WordmarkBounds) -> LogoTile {
        LogoTile(route: route, color: color, pixels: nil, width: canvas.width, height: canvas.height, ink: ink)
    }

    private static func drawn(_ route: Route, _ color: RGB?, _ canvas: LogoCanvas, _ ink: WordmarkBounds) -> LogoTile {
        LogoTile(route: route, color: color, pixels: canvas.premultiplied(), width: canvas.width, height: canvas.height, ink: ink)
    }

    // MARK: Tile colors

    /// The tile and the ink for a logo of one color. White reads on most, after
    /// a little darkening. Yellow and gold would turn to olive and mustard, so
    /// they stay as they are and carry black, as their owners draw them.
    static func tile(for accent: RGB) -> (ground: RGB, ink: RGB) {
        let against = LogoColor.whiteContrast(accent), color = LogoColor(accent)
        // the shade of a gold gradient is olive on its own, so it goes back up to gold.
        if olive.contains(color.hue), against < 4 { return (against < contrast ? accent : color.moved(toWhiteContrast: 2.4).rgb, black) }
        if against >= contrast { return (accent, white) }
        return against < 1.8 ? (accent, black) : (color.moved(toWhiteContrast: contrast).rgb, white)
    }

    /// The tile for a logo that keeps its own colors: its hue, as light and as rich as the logo still reads on.
    private static func ground(for brand: RGB, _ tally: LogoTally, _ parts: LogoParts? = nil) -> RGB {
        let brand = LogoColor(brand)
        // no richer than the logo itself, or a dusty beige would sit on orange.
        let shades = grounds.map { LogoColor(lightness: $0, chroma: min($0 * groundRichness, brand.chroma * 0.8), hue: tileHue(brand)).rgb }
        let darkest = shades[shades.count - 1], least = tally.reads(on: darkest, contrast) - readingLoss
        return shades.first {
            // a small word counts for little beside a large sign, so the parts are read one by one too.
            tally.reads(on: $0, contrast) >= least && Double(parts?.lost(on: $0) ?? 0) <= Double(tally.opaque) * lostWords
        } ?? darkest
    }

    /// A dark or a pale yellow is olive to the eye, and nobody's logo is. Gold is the yellow of the dark.
    private static func tileHue(_ brand: LogoColor) -> Double { yellow.contains(brand.hue) ? yellow.lowerBound : brand.hue }

    // MARK: Placement

    /// Where to draw the whole canvas so its ink fills `width` by `height`,
    /// the inner box of a tile (`boxWidth`, `boxHeight`). The logo's own margin
    /// hangs outside and is cut off. A picture covers the whole tile.
    public func placement(width: Double, height: Double) -> (x: Double, y: Double, width: Double, height: Double) {
        if route == .picture {
            let drawn = max(width / Self.boxWidth, height / Self.boxHeight * aspect), tall = drawn / aspect
            return ((width - drawn) / 2, (height - tall) / 2, drawn, tall)
        }
        // a long name is low, so it may be a little wider.
        let shape = aspect * ink.width / ink.height, wide = width * (1 + (isCard ? 0.2 : 0.1) * min(1, max(0, (shape - 3) / 3)))
        // a tiny mark in a large canvas grows, but not until it is soft.
        let drawn = min(wide / ink.width, height / ink.height * aspect, min(width, height * aspect) * (route == .border ? 2.6 : 1.8))
        let tall = drawn / aspect
        return (width / 2 - drawn * (ink.left + ink.width / 2), height / 2 - tall * (ink.top + ink.height / 2), drawn, tall)
    }
}
