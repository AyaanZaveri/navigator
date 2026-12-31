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

    var body: some View {
        // two sides without colors, such as two colleges, keep the logo of the channel that shows them.
        if let tile = channel.game.flatMap(MatchupTile.init) {
            LiveGameArt(tile: tile, size: size, cornerRadius: cornerRadius, hasEdge: hasEdge)
        } else {
            LiveChannelLogo(channel: channel, size: size, cornerRadius: cornerRadius, hasEdge: hasEdge)
        }
    }
}

extension LiveChannel {
    /// Where a game is: "7 channels", or the one channel that has it. Nil without a game.
    var gamePlace: String? {
        game.map { $0.isOnSeveral ? "\($0.channels.count) channels" : feedName }
    }
}

/// Two teams' crests on their colors, which meet on a slant (`LiveGameDrawing`).
struct LiveGameArt: View {
    let tile: MatchupTile
    let size: CGSize
    var cornerRadius: CGFloat = Radius.large
    var hasEdge = true

    @Environment(\.displayScale) private var scale
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var loaded: (key: LiveGameArtStore.Key, art: LiveGameArtStore.Art)?

    private var key: LiveGameArtStore.Key { .init(tile: tile, size: size, scale: scale) }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        // a row that is used again for another game must not show the last one.
        let art = loaded?.key == key ? loaded?.art : LiveGameArtStore.shared.cached(key)
        ZStack {
            // the colors need nothing from the web, so they are there with the row's text.
            Canvas { [tile] context, size in
                context.withCGContext { LiveGameDrawing.draw(tile, crests: [nil, nil], size: size, in: $0) }
            }
            if let image = art?.image {
                Image(uiImage: image).resizable().transition(.opacity)
            }
            if let art, art.missing.contains(true) {
                HStack(spacing: 0) {
                    code(tile.leading, shows: art.missing[0])
                    code(tile.trailing, shows: art.missing[1])
                }
                .transition(.opacity)
            }
        }
        // a scoreboard has the first side on the left in every language.
        .environment(\.layoutDirection, .leftToRight)
        .frame(width: size.width, height: size.height)
        .clipShape(shape)
        .overlay { if hasEdge { shape.strokeBorder(LiveChannelLogo.edge, lineWidth: 1) } }
        .task(id: key) { await load(key) }
        .accessibilityHidden(true)
    }

    private func load(_ key: LiveGameArtStore.Key) async {
        guard LiveGameArtStore.shared.cached(key)?.isWhole != true else { return }
        // the codes stand in after the first try, as a channel's name does for its logo.
        for wait in [Duration.seconds(4), .seconds(15), .zero] {
            let art = await LiveGameArtStore.shared.art(for: key)
            guard !Task.isCancelled else { return }
            withAnimation(reduceMotion ? nil : Motion.revealTile) { loaded = (key, art) }
            guard !art.isWhole, wait > .zero, (try? await Task.sleep(for: wait)) != nil else { return }
        }
    }

    // the size of the letters comes from the tile, as in a logo: the row's text says the names and grows with the viewer's text size.
    private func code(_ half: MatchupTile.Half, shows: Bool) -> some View {
        Text(shows ? half.code : "")
            .font(.custom(NavigatorFace.bold.rawValue, fixedSize: min(size.width * 0.17, size.height * 0.34)))
            .foregroundStyle(Color(half.ink))
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            .padding(.horizontal, size.width * 0.045)
            .frame(width: size.width / 2)
    }
}

/// Draws the art of each game once for each size and keeps it in memory. The
/// crests are in the disk cache with every other picture from the web.
@MainActor
final class LiveGameArtStore {
    static let shared = LiveGameArtStore()

    struct Key: Hashable {
        let tile: MatchupTile
        let size: CGSize
        let scale: CGFloat
    }

    final class Art: Sendable {
        /// Nil when neither crest is there.
        let image: UIImage?
        /// The sides without a crest.
        let missing: [Bool]
        var isWhole: Bool { !missing.contains(true) }

        init(image: UIImage?, missing: [Bool]) {
            self.image = image
            self.missing = missing
        }
    }

    private final class Box: NSObject {
        let key: Key
        init(_ key: Key) { self.key = key }
        override var hash: Int { key.hashValue }
        override func isEqual(_ object: Any?) -> Bool { (object as? Box)?.key == key }
    }

    private let cache = NSCache<Box, Art>()
    private var inFlight: [Key: Task<Art, Never>] = [:]

    private init() { cache.totalCostLimit = 24 << 20 }

    func cached(_ key: Key) -> Art? { cache.object(forKey: Box(key)) }

    /// Rows that ask for the same art share the work.
    func art(for key: Key) async -> Art {
        if let art = cached(key), art.isWhole { return art }
        if let task = inFlight[key] { return await task.value }
        let task = Task { await make(key) }
        inFlight[key] = task
        let art = await task.value
        inFlight[key] = nil
        // without a crest it is not kept, so the next look asks the web again.
        if art.isWhole, let image = art.image?.cgImage { cache.setObject(art, forKey: Box(key), cost: image.bytesPerRow * image.height) }
        return art
    }

    private func make(_ key: Key) async -> Art {
        async let leading = Self.picture(key.tile.leading.icon)
        async let trailing = Self.picture(key.tile.trailing.icon)
        return await Self.draw(key, pictures: [leading, trailing])
    }

    // the decoded file does not stay: only the finished art is on screen.
    private static func picture(_ url: URL?) async -> CGImage? {
        guard let url, !ImagePipeline.shared.isMissing(url) else { return nil }
        return await ImagePipeline.shared.load(url, keeps: false)?.image.cgImage
    }

    @concurrent
    private nonisolated static func draw(_ key: Key, pictures: [CGImage?]) async -> Art {
        let crests = pictures.map { $0.flatMap(LiveGameDrawing.Crest.init) }, missing = crests.map { $0 == nil }
        guard missing.contains(false), let image = LiveGameDrawing.image(key.tile, crests: crests, size: key.size, scale: key.scale) else { return Art(image: nil, missing: [true, true]) }
        return Art(image: UIImage(cgImage: image, scale: key.scale, orientation: .up), missing: missing)
    }
}
#endif
