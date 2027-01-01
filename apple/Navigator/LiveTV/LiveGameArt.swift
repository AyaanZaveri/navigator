#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: search.live-games
/// The picture of a row: a game's own art, or the channel's logo.
struct LiveRowPicture: View {
    let channel: LiveChannel
    let size: CGSize
    var cornerRadius: CGFloat = Radius.large
    var hasEdge = true
    /// How much of what is on has aired, as a bar on the picture.
    var progress: Double?
    /// Search names the channel beside the tile and can identify individual sports.
    var searchIcon: Lucide?
    var competition: SportsLeague.Logo?
    @State private var displayedLogo: URL?

    var body: some View {
        if let tile = channel.game.flatMap(TennisArtwork.shared.tile) {
            LiveGameArt(tile: tile, size: size, cornerRadius: cornerRadius, hasEdge: hasEdge, progress: progress)
        } else if let searchIcon, searchIcon != .tv {
            let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
            shape.fill(LiveChannelLogo.emptyColor)
                .frame(width: size.width, height: size.height)
                .overlay {
                    ZStack {
                        if let competition {
                            let mark = competition.size(tallest: size.height * 0.62)
                            let image = ArtworkImage(sources: [competition.url], contentMode: .fit, placeholder: .clear, symbol: false,
                                                     onDisplay: { displayedLogo = $0 })
                            Group {
                                if competition.monochrome { Color.white.mask(image) } else { image }
                            }
                            .frame(width: mark.side, height: mark.side)
                        }
                        if competition == nil || displayedLogo != competition?.url {
                            LucideIcon(searchIcon, size: size.height * 0.5).foregroundStyle(.white)
                        }
                    }
                    .offset(y: progress == nil ? 0 : -LiveTileBar.lift)
                }
                .overlay(alignment: .bottom) {
                    if let progress { LiveTileBar(progress: progress, width: size.width) }
                }
                .overlay { if hasEdge { shape.strokeBorder(LiveChannelLogo.edge, lineWidth: 1) } }
                .accessibilityHidden(true)
        } else {
            LiveChannelLogo(channel: channel, size: size, cornerRadius: cornerRadius, hasEdge: hasEdge, progress: progress, fallbackIcon: searchIcon)
        }
    }
}

/// The progress bar on a row's picture, with the shape of `ProgressCapsule`.
struct LiveTileBar: View {
    let progress: Double
    /// The picture's width.
    let width: CGFloat
    /// A channel's tile, for a bar in the logo's color. A game has two sides, so its bar takes neither's.
    var tile: LogoTile?
    /// For a picture that can have any color under the bar.
    var hasShade = false

    static let side: CGFloat = 8, bottom: CGFloat = 6
    /// What the bar takes from the bottom of the picture.
    static let room = bottom + ProgressCapsule.defaultHeight
    /// How much higher the logo or the crests are, so they are in the middle of the room over the bar.
    static let lift = room / 2

    /// How high they can be, so a tall one is as far from the bar as from the top edge.
    static func tallest(_ height: CGFloat) -> CGFloat { (height - room) * 0.7 }

    var body: some View {
        let brand = tile?.barColor.map { Color($0) }, isLight = tile?.isLight == true
        ProgressCapsule(progress: progress,
                        track: isLight ? brand?.opacity(0.2) ?? Palette.Resume.trackOnLight : Palette.Resume.track,
                        fill: brand ?? (isLight ? Palette.Resume.fillOnLight : Palette.Resume.fill),
                        width: width - 2 * Self.side)
            .padding(.bottom, Self.bottom)
            .frame(maxHeight: .infinity, alignment: .bottom)
            .background { if hasShade { ArtworkScrim(quality: .poster).frame(width: width) } }
    }
}

extension LiveChannel {
    /// Where a game is: "7 channels", or the one channel that has it. Nil without a game.
    var gamePlace: String? {
        game.map { $0.isOnSeveral ? "\($0.channels.count) channels" : feedName }
    }
}

/// Two teams' crests on their colors, which flow around each other (`LiveGameDrawing`).
struct LiveGameArt: View {
    let tile: MatchupTile
    var shape = MatchupGround.Shape.tile
    let size: CGSize
    var cornerRadius: CGFloat = Radius.large
    var hasEdge = true
    /// Only for a tile.
    var progress: Double?

    @Environment(\.displayScale) private var scale
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var loaded: (key: LiveGameArtStore.Key, art: LiveGameArtStore.Art)?

    // a tile is a picture of its own, as a poster is, so it is the same in light mode. only the sheet's art is a part of the page behind it.
    private var key: LiveGameArtStore.Key { .init(ground: .init(tile: tile, shape: shape, isDark: shape == .tile || scheme == .dark), size: size, scale: scale, hasBar: progress != nil) }

    var body: some View {
        let edge = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        // a row that is used again for another game must not show the last one.
        let art = loaded?.key == key ? loaded?.art : LiveGameArtStore.shared.cached(key)
        Group {
            if shape == .tile {
                ZStack {
                    ground
                    if let art { whole(art) }
                }
            } else {
                // a sheet's colors are half clear, so the two pictures would add up. each gives way to the other, and the sum stays the same.
                ZStack {
                    ZStack { if art == nil { ground.transition(.opacity) } }
                    ZStack { if let art { whole(art) } }.blendMode(.plusLighter)
                }
                .compositingGroup()
            }
        }
        // a scoreboard has the first side on the left in every language.
        .environment(\.layoutDirection, .leftToRight)
        .frame(width: size.width, height: size.height)
        .overlay(alignment: .bottom) {
            if let progress {
                // the poster cards' shade, since a team's gold or white can be under the bar.
                LiveTileBar(progress: progress, width: size.width, hasShade: true)
            }
        }
        .clipShape(edge)
        .overlay { if hasEdge { edge.strokeBorder(LiveChannelLogo.edge, lineWidth: 1) } }
        .task(id: key) { await load(key) }
        .accessibilityHidden(true)
    }

    // the colors need nothing from the web, so they are there with the row's text.
    @ViewBuilder private var ground: some View {
        if let image = LiveGameArtStore.shared.ground(key.ground) { Image(uiImage: image).resizable().interpolation(.high) }
    }

    private func whole(_ art: LiveGameArtStore.Art) -> some View {
        ZStack {
            Image(uiImage: art.image).resizable()
            if art.missing[0] { code(tile.leading, side: 0) }
            if art.missing[1] { code(tile.trailing, side: 1) }
        }
        .transition(.opacity)
    }

    private func load(_ key: LiveGameArtStore.Key) async {
        guard LiveGameArtStore.shared.cached(key)?.isWhole != true else { return }
        // A slow photo host must not hold back two ready country flags.
        let preview = key.ground.tile.leading.portrait == nil ? nil : Task {
            try await Task.sleep(for: .milliseconds(180))
            var flags = key
            flags.flagsOnly = true
            guard let art = await LiveGameArtStore.shared.art(for: flags), !Task.isCancelled,
                  loaded?.key != key else { return }
            loaded = (key, art)
        }
        defer { preview?.cancel() }
        // the codes stand in after the first try, as a channel's name does for its logo.
        for wait in [Duration.seconds(4), .seconds(15), .zero] {
            guard let art = await LiveGameArtStore.shared.art(for: key), !Task.isCancelled else { return }
            withAnimation(reduceMotion ? nil : Motion.revealTile) { loaded = (key, art) }
            guard !art.isWhole, wait > .zero, (try? await Task.sleep(for: wait)) != nil else { return }
        }
    }

    // the size of the letters comes from the tile, as in a logo: the row's text says the names and grows with the viewer's text size.
    private func code(_ half: MatchupTile.Half, side: Int) -> some View {
        let spot = LiveGameDrawing.spot(side, shape, size, hasBar: progress != nil)
        return Text(half.code)
            .font(.custom(NavigatorFace.bold.rawValue, fixedSize: spot.tall * 0.5))
            .foregroundStyle(Color(half.ink))
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            // white letters can reach into the yellow between the two sides.
            .shadow(color: half.ink.red < 128 ? .clear : .black.opacity(0.3), radius: spot.tall * 0.05, y: spot.tall * 0.02)
            .frame(width: spot.tall * 1.12)
            .position(spot.center)
    }
}

/// Draws the art of each game once for each size and keeps it in memory. The
/// crests are in the disk cache with every other picture from the web.
@MainActor
final class LiveGameArtStore {
    static let shared = LiveGameArtStore()

    /// The colors without the crests. They are the same at every size.
    struct Ground: Hashable {
        let tile: MatchupTile
        let shape: MatchupGround.Shape
        let isDark: Bool
    }

    struct Key: Hashable {
        let ground: Ground
        let size: CGSize
        let scale: CGFloat
        /// The art gets softer under a progress bar.
        let hasBar: Bool
        var flagsOnly = false
    }

    final class Art: Sendable {
        let image: UIImage
        /// The sides without a crest.
        let missing: [Bool]
        let waitingForPhotos: Bool
        var isWhole: Bool { !missing.contains(true) && !waitingForPhotos }

        init(image: UIImage, missing: [Bool], waitingForPhotos: Bool) {
            self.waitingForPhotos = waitingForPhotos
            self.image = image
            self.missing = missing
        }
    }

    private final class Box<Key: Hashable>: NSObject {
        let key: Key
        init(_ key: Key) { self.key = key }
        override var hash: Int { key.hashValue }
        override func isEqual(_ object: Any?) -> Bool { (object as? Box)?.key == key }
    }

    private let cache = NSCache<Box<Key>, Art>()
    private let grounds = NSCache<Box<Ground>, UIImage>()
    private var inFlight: [Key: Task<Art?, Never>] = [:]

    private init() {
        cache.totalCostLimit = 24 << 20
        grounds.countLimit = 60
    }

    func cached(_ key: Key) -> Art? { cache.object(forKey: Box(key)) }

    // it is small and only a formula, so it is made at once, in the row's first frame.
    func ground(_ ground: Ground) -> UIImage? {
        if let image = grounds.object(forKey: Box(ground)) { return image }
        guard let image = LiveGameDrawing.ground(ground.tile, ground.shape, isDark: ground.isDark).map({ UIImage(cgImage: $0) }) else { return nil }
        grounds.setObject(image, forKey: Box(ground))
        return image
    }

    /// Rows that ask for the same art share the work.
    func art(for key: Key) async -> Art? {
        if let art = cached(key), art.isWhole { return art }
        if let task = inFlight[key] { return await task.value }
        let task = Task { await make(key) }
        inFlight[key] = task
        let art = await task.value
        inFlight[key] = nil
        // without a crest it is not kept, so the next look asks the web again.
        if let art, art.isWhole, let image = art.image.cgImage { cache.setObject(art, forKey: Box(key), cost: image.bytesPerRow * image.height) }
        return art
    }

    private func make(_ key: Key) async -> Art? {
        async let leading = Self.picture(key.ground.tile.leading.icon)
        async let trailing = Self.picture(key.ground.tile.trailing.icon)
        let tile = key.ground.tile
        async let left = Self.picture(key.flagsOnly ? nil : tile.leading.portrait?.url)
        async let right = Self.picture(key.flagsOnly ? nil : tile.trailing.portrait?.url)
        return await Self.draw(key, pictures: [leading, trailing], photos: [left, right])
    }

    // the decoded file does not stay: only the finished art is on screen.
    private static func picture(_ url: URL?) async -> CGImage? {
        guard let url, !ImagePipeline.shared.isMissing(url) else { return nil }
        return await ImagePipeline.shared.load(url, keeps: false)?.image.cgImage
    }

    @concurrent
    private nonisolated static func draw(_ key: Key, pictures: [CGImage?], photos: [CGImage?]) async -> Art? {
        let crests = pictures.map { $0.flatMap(LiveGameDrawing.Crest.init) }, ground = key.ground
        let portraits = photos.compactMap { $0 }.filter(LiveGameDrawing.isPortrait)
        let halves = [ground.tile.leading, ground.tile.trailing]
        let ready = portraits.count == 2 && halves.indices.allSatisfy { !halves[$0].isFlag || crests[$0] != nil }
        return LiveGameDrawing.image(ground.tile, ground.shape, isDark: ground.isDark, crests: crests,
                                     portraits: ready ? portraits : nil, size: key.size, scale: key.scale, hasBar: key.hasBar).map {
            Art(image: UIImage(cgImage: $0, scale: key.scale, orientation: .up), missing: crests.map { !ready && $0 == nil },
                waitingForPhotos: !key.flagsOnly && ground.tile.leading.portrait != nil && !ready)
        }
    }
}
#endif
