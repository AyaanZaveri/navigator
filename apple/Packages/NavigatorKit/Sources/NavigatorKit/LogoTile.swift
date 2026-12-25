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

        public init(_ red: UInt8, _ green: UInt8, _ blue: UInt8) {
            (self.red, self.green, self.blue) = (red, green, blue)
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
    /// The logo's main color, for a tile that does not show it: a white or gray
    /// tile, or a picture that covers its tile. Nil for black, white and rainbows.
    var accent: RGB?

    /// The current program's background. Keep the logo hue and leave enough
    /// contrast for the detail text, including under the 8% aired overlay.
    public func guideTint(dark: Bool) -> RGB? {
        guard let source = accent ?? color else { return nil }
        let brand = LogoColor(source)
        guard brand.chroma >= Self.grayBelow else { return nil }
        return LogoColor(lightness: dark ? 0.285 : 0.94, chroma: dark ? 0.055 : 0.045, hue: brand.hue).rgb
    }

    /// The canvas's width over its height.
    public var aspect: Double { Double(width) / Double(height) }

    /// The tile in a color the logo does not have, such as the one behind an
    /// older version of it. Nil when white is hard to read on it, or when it
    /// is as gray as the neutral tile.
    public func recolored(_ color: RGB) -> LogoTile? {
        guard isWhite, color.chroma > 40, LogoColor.whiteContrast(color) >= Self.contrast else { return nil }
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
    private static let contrast = 3.0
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
        guard var tile, tile.color.map({ LogoColor($0).chroma < grayBelow }) ?? true else { return tile }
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
        guard var color = flat ?? border else {
            var tile = original(.plain, bannerColor(source), source, source.ink() ?? .full)
            tile.isCard = true
            return tile
        }
        if max(color.red, color.green, color.blue) < 0x20 {
            // Move the black edge and its glow together so the edge meets the tile.
            let background = bannerColor(canvas) ?? base
            canvas.lift(from: color, to: background)
            color = background
        }
        return canvas.ink(filled: true).map { drawn(.border, color, canvas, $0) }
    }

    /// A filled card or a banner on black can still have one strong brand color.
    /// Keep the artwork intact, including small numbers and gradients.
    private static func bannerColor(_ canvas: LogoCanvas) -> RGB? {
        let tally = LogoTally(canvas)
        guard let accent = tally.accent, Double(tally.colored) >= Double(tally.opaque) * colorfulAbove,
              Double(tally.likeAccent) >= Double(tally.colored) * accentShareBelow else { return nil }
        return tinted(accent)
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
        let parts = LogoParts(tally.bits, width: source.width)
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
        let tint = mainColor(tally).map(tinted)
        guard hasDarkLettering || isCut else { return original(.plain, tint, source, bounds) }
        // black lettering turns white beside a colored sign, as brands do it themselves on black.
        if hasDarkLettering { parts.swap(&canvas, white: base) { $0.isDarkLettering } }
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

    /// The neutral tile with a little of the logo's color, and no lighter or
    /// darker. Every hue gives the same share of what it has at that lightness.
    static func tinted(_ color: RGB) -> RGB {
        let color = LogoColor(color)
        var tint = LogoColor(lightness: LogoColor(base).lightness, chroma: 0, hue: color.hue)
        tint.chroma = tint.mostChroma * min(0.4, color.richness * 0.5)
        return tint.rgb
    }

    /// A static background behind the original mark. Filled pictures and
    /// banners already have an edge color that must meet the tile exactly.
    public struct Background: Equatable, Sendable {
        public enum Style: Sendable { case diagonal, corner, glow }
        public let style: Style
        public let colors: [RGB]
    }

    public var background: Background? {
        guard let color, route == .redrawn || (route == .plain && !isWhite) else { return nil }
        let brand = LogoColor(color), richness = brand.richness
        func shade(_ change: Double, _ strength: Double = 1) -> RGB {
            var stop = LogoColor(lightness: min(1, max(0, brand.lightness + change)), chroma: 0, hue: brand.hue)
            stop.chroma = stop.mostChroma * min(1, richness * strength)
            return stop.rgb
        }
        if route == .redrawn {
            // Move away from the ink, so neither end sacrifices contrast.
            let whiteInk = LogoColor.whiteContrast(color) >= Self.contrast
            let end = shade(whiteInk ? -0.085 : 0.055)
            return Background(style: .diagonal, colors: whiteInk ? [color, color, end] : [end, color, color])
        }
        if isCard && aspect >= 3 {
            // A soft band the height of the wordmark. Sample a Gaussian once
            // instead of blurring an image on each frame of a scroll.
            let colors = (-4...4).map { row in
                let weight = exp(-Double(row * row) / 7)
                return shade(0.07 + 0.09 * weight, 1.5 + 0.5 * weight)
            }
            return Background(style: .glow, colors: colors)
        }
        // Leave the middle dark for colored lettering and small channel numbers.
        return Background(style: .corner, colors: [shade(0.115, 1.9), color])
    }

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
