#if os(iOS)
import NavigatorKit
import UIKit

/// A channel's logo, measured and ready to draw.
struct LiveLogoTile: Sendable {
    let tile: LogoTile
    /// The redrawn logo, or the file's own.
    let image: UIImage
    /// Where the logo came from.
    var url: URL?
}

/// Finds the best logo for each channel, measures it once and keeps the
/// answer in memory. The server's own logo wins while it is sharp enough,
/// because an owner may have chosen it. A small or missing one gives way to
/// `ChannelLogoCatalog`. Settings can put IPTV-EPG first, or keep to the server. The files stay in the app's image cache on disk, and
/// measuring one takes about a millisecond, so nothing else needs saving.
@MainActor
final class LiveLogoTiles {
    static let shared = LiveLogoTiles()

    private final class Box {
        let value: LiveLogoTile
        init(_ value: LiveLogoTile) { self.value = value }
    }

    private let cache = NSCache<NSString, Box>()
    private var source = ChannelLogoSource.automatic

    private init() { cache.countLimit = 400 }

    func use(_ source: ChannelLogoSource) {
        guard source != self.source else { return }
        self.source = source
        cache.removeAllObjects()
    }

    func cached(_ channel: LiveChannel) -> LiveLogoTile? { cache.object(forKey: Self.key(channel))?.value }

    func tile(for channel: LiveChannel, service: JellyfinService?) async -> LiveLogoTile? {
        if let known = cached(channel) { return known }
        let source = source
        let server = Self.serverURL(channel, service: service)
        let own = if let server { await ImagePipeline.shared.image(for: server) } else { UIImage?.none }
        var made = if let own { await Self.make(own) } else { LiveLogoTile?.none }
        made?.url = server

        var better: [URL] = []
        if source == .iptvEPG, let found = await EPGLogoDirectory.shared.logo(for: channel.name) { better.append(found) }
        if source != .server, (own?.cgImage?.width ?? 0) < ChannelLogoCatalog.sharpWidth,
           let match = await Self.match(channel.name), made == nil || !match.isSeries {
            better.append(match.url)
        }
        // these hosts refuse a request now and then during a fast scroll, so try the next one.
        var missed = false
        for url in better {
            guard let image = await ImagePipeline.shared.image(for: url), var sharp = await Self.make(image) else {
                missed = true
                continue
            }
            // a white logo has no color to give the tile, but the banner it replaces often does.
            if made?.tile.route == .border, let color = made?.tile.color, let tile = sharp.tile.recolored(color) {
                sharp = LiveLogoTile(tile: tile, image: sharp.image)
            }
            sharp.url = url
            made = sharp
            break
        }
        // the choice can change while a logo loads.
        guard let made, !Task.isCancelled, source == self.source else { return nil }
        // a second choice is shown but not kept, so the next look can find the first.
        if !missed { cache.setObject(Box(made), forKey: Self.key(channel)) }
        return made
    }

    /// A picture for the loading screen and the lock screen, which draw a logo without its tile.
    func artworkURL(_ channel: LiveChannel, service: JellyfinService?) -> URL? {
        // black lettering is lost there, so such a logo stays with the server's version.
        guard let known = cached(channel), known.tile.route != .whitened, known.tile.route != .paper, let url = known.url else {
            return Self.serverURL(channel, service: service)
        }
        return url
    }

    private static func key(_ channel: LiveChannel) -> NSString { "\(channel.id) \(channel.logo?.tag ?? "")" as NSString }

    /// One size everywhere: large enough to see whether the file itself is sharp.
    private static func serverURL(_ channel: LiveChannel, service: JellyfinService?) -> URL? {
        channel.logo.flatMap { service?.imageURL($0, maxWidth: ArtworkSize.tier(forPixels: 720)) }
    }

    @concurrent
    private nonisolated static func match(_ name: String) async -> ChannelLogoCatalog.Match? {
        ChannelLogoCatalog.shared.match(name)
    }

    @concurrent
    private nonisolated static func make(_ image: UIImage) async -> LiveLogoTile? {
        guard let source = image.cgImage, source.width > 0, source.height > 0 else { return nil }
        let scale = min(1, Double(LogoTile.maxEdge) / Double(max(source.width, source.height)))
        let width = max(1, Int(Double(source.width) * scale)), height = max(1, Int(Double(source.height) * scale))
        var rgba = [UInt8](repeating: 0, count: width * height * 4)
        let drawn = rgba.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = context(buffer.baseAddress, width, height) else { return false }
            context.interpolationQuality = .high
            context.draw(source, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        guard drawn, var tile = LogoTile.make(rgba: rgba, width: width, height: height) else { return nil }
        guard var pixels = tile.pixels else { return LiveLogoTile(tile: tile, image: image) }
        tile.pixels = nil
        let redrawn = pixels.withUnsafeMutableBytes { context($0.baseAddress, width, height)?.makeImage() }
        return redrawn.map { LiveLogoTile(tile: tile, image: UIImage(cgImage: $0)) }
    }

    private nonisolated static func context(_ data: UnsafeMutableRawPointer?, _ width: Int, _ height: Int) -> CGContext? {
        CGContext(data: data, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                  space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    }
}
#endif
