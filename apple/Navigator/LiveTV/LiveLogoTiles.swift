#if os(iOS)
import CryptoKit
import NavigatorKit
import UIKit

/// A channel's logo, measured and ready to draw.
struct LiveLogoTile: Sendable {
    let tile: LogoTile
    /// The redrawn logo, or the file's own.
    let image: UIImage
    /// Where the logo came from.
    var url: URL?

    let background: LogoTile.Background?
    let darkTint: LogoTile.RGB?
    let lightTint: LogoTile.RGB?

    init(tile: LogoTile, image: UIImage, url: URL? = nil) {
        self.tile = tile
        self.image = image
        self.url = url
        background = tile.background
        darkTint = tile.guideTint(dark: true)
        lightTint = tile.guideTint(dark: false)
    }

    var cost: Int { (image.cgImage?.bytesPerRow ?? 0) * (image.cgImage?.height ?? 0) }
}

// parity: browse.live-tv
/// Finds the best logo for each channel, measures it once and keeps the
/// finished tile, in memory and on disk (`LiveLogoFiles`). The server's own logo wins while it is sharp enough,
/// because an owner may have chosen it. A small or missing one gives way to
/// `ChannelLogoCatalog`. Settings can put IPTV-EPG first, or keep to the
/// server.
@MainActor
final class LiveLogoTiles {
    static let shared = LiveLogoTiles()

    private final class Box {
        let value: LiveLogoTile
        init(_ value: LiveLogoTile) { self.value = value }
    }

    private let cache = NSCache<NSString, Box>()
    private var inFlight: [NSString: Task<LiveLogoTile?, Never>] = [:]
    /// The channels a scroll reaches next, nearest first.
    private var upcoming: [(LiveChannel, ChannelLogoSource, JellyfinService?)] = []
    private var workers = 0
    private static let workerLimit = 10
    private var source = ChannelLogoSource.automatic
    /// One address for each logo file. A channel and its SD copy have the same
    /// file, and a server gives it another address for each.
    private var addresses: [String: URL] = [:]

    // by size and not count: a tile is about 200 kB, so this keeps some 300.
    private init() { cache.totalCostLimit = 64 << 20 }

    func cached(_ channel: LiveChannel, source: ChannelLogoSource) -> LiveLogoTile? {
        cache.object(forKey: Self.key(channel, source))?.value
    }

    /// Loads logos before their rows are on screen. A new call replaces what
    /// still waits, so a fling does not work through every row it passed.
    func prepare(_ channels: [LiveChannel], source: ChannelLogoSource, service: JellyfinService?) {
        upcoming = channels.compactMap { channel in
            guard cached(channel, source: source) == nil, inFlight[Self.key(channel, source)] == nil else { return nil }
            return (channel, source, service)
        }
        while workers < min(Self.workerLimit, upcoming.count) {
            workers += 1
            Task {
                while !upcoming.isEmpty {
                    let (channel, currentSource, currentService) = upcoming.removeFirst()
                    _ = await tile(for: channel, source: currentSource, service: currentService)
                }
                workers -= 1
            }
        }
    }

    /// The channel's logo. Callers for the same one share the work, and it
    /// goes on when a row leaves the screen: the row is often back soon.
    func tile(for channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?) async -> LiveLogoTile? {
        self.source = source
        let key = Self.key(channel, source)
        if let known = cache.object(forKey: key) { return known.value }
        if let task = inFlight[key] { return await task.value }
        let task = Task { await find(channel, source: source, service: service) }
        inFlight[key] = task
        let found = await task.value
        inFlight[key] = nil
        return found
    }

    private func find(_ channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?) async -> LiveLogoTile? {
        let key = Self.key(channel, source)
        if let saved = await LiveLogoFiles.read(key as String) {
            cache.setObject(Box(saved), forKey: key, cost: saved.cost)
            return saved
        }
        let server = serverURL(channel, service: service)
        // Automatic compares both sources. IPTV-EPG only needs the server for
        // a missing mark or a white mark that can borrow the banner's color.
        let automatic = source == .automatic ? Task { await Self.image(server) } : nil
        let guide = source == .iptvEPG ? await EPGLogoDirectory.shared.logo(for: channel.name) : nil
        var sharp = await publicTile(guide)
        var missed = guide != nil && sharp == nil
        var series: URL?
        if sharp == nil, source != .server, let match = await Self.match(channel.name), match.url != guide {
            if match.isSeries {
                series = match.url
            } else {
                sharp = await publicTile(match.url)
                if sharp == nil { missed = true }
            }
        }
        if let sharp, !sharp.tile.isWhite || server == nil {
            if let automatic {
                cache.setObject(Box(sharp), forKey: key, cost: sharp.cost)
                Task { await settle(sharp, server: server, file: automatic, key: key) }
            } else if !missed {
                keep(sharp, key)
            }
            return sharp
        }

        let file = automatic ?? Task { await Self.image(server) }
        let finished = Task {
            await finish(prefersPublic: source == .iptvEPG, series: series, sharp: sharp, server: server, file: file, key: key, missed: missed)
        }
        guard let sharp else { return await finished.value }
        // a host can take ten seconds or more, and an empty tile says nothing.
        // the tile with its color is for the next look.
        let (results, result) = AsyncStream<LiveLogoTile>.makeStream()
        Task { result.yield(await finished.value ?? sharp); result.finish() }
        Task {
            try? await Task.sleep(for: Self.colorWait)
            result.yield(sharp)
            result.finish()
        }
        var iterator = results.makeAsyncIterator()
        let shown = await iterator.next() ?? sharp
        if cache.object(forKey: key) == nil { cache.setObject(Box(shown), forKey: key, cost: shown.cost) }
        return shown
    }

    private static let colorWait: Duration = .milliseconds(200)

    private func publicTile(_ url: URL?) async -> LiveLogoTile? {
        guard let image = await Self.image(url), var tile = await Self.make(image) else { return nil }
        tile.url = url
        return tile
    }

    private func finish(prefersPublic: Bool, series: URL?, sharp: LiveLogoTile?, server: URL?, file: Task<UIImage?, Never>,
                        key: NSString, missed: Bool) async -> LiveLogoTile? {
        let own = await file.value
        var made = if let own { await Self.make(own) } else { LiveLogoTile?.none }
        made?.url = server
        if var sharp, made == nil || (own?.cgImage?.width ?? 0) < ChannelLogoCatalog.sharpWidth || prefersPublic {
            if made?.tile.route == .border, let color = made?.tile.color, let tile = sharp.tile.recolored(color) {
                sharp = LiveLogoTile(tile: tile, image: sharp.image, url: sharp.url)
            }
            made = sharp
        } else if made == nil, let series {
            made = await publicTile(series)
        }
        // Never save a fallback after a failed request. The next look can retry.
        if let made, !missed, own != nil || server == nil { keep(made, key) }
        return made
    }

    /// The server's own logo comes later than the one on screen. When it is
    /// sharp it is the owner's choice, and the next look shows it. A change
    /// under the viewer's eyes would only be a flash.
    private func settle(_ shown: LiveLogoTile, server: URL?, file: Task<UIImage?, Never>, key: NSString) async {
        guard let own = await file.value else {
            if server == nil { keep(shown, key) }
            return
        }
        guard (own.cgImage?.width ?? 0) >= ChannelLogoCatalog.sharpWidth, var made = await Self.make(own) else { return keep(shown, key) }
        made.url = server
        keep(made, key)
    }

    private func keep(_ tile: LiveLogoTile, _ key: NSString) {
        cache.setObject(Box(tile), forKey: key, cost: tile.cost)
        Task { await LiveLogoFiles.write(tile, key as String) }
    }

    /// A picture for the loading screen and the lock screen, which draw a logo without its tile.
    func artworkURL(_ channel: LiveChannel, service: JellyfinService?) -> URL? {
        // black lettering is lost there, so such a logo stays with the server's version.
        guard let known = cached(channel, source: source), !known.tile.isLostOnDark, let url = known.url else {
            return serverURL(channel, service: service)
        }
        return url
    }

    static func key(_ channel: LiveChannel, _ source: ChannelLogoSource) -> NSString {
        "\(source.rawValue) \(channel.id) \(channel.logo?.tag ?? "")" as NSString
    }

    private static func image(_ url: URL?) async -> UIImage? {
        guard let url else { return nil }
        return await ImagePipeline.shared.image(for: url)
    }

    /// One size everywhere: large enough to see whether the file itself is sharp.
    private func serverURL(_ channel: LiveChannel, service: JellyfinService?) -> URL? {
        guard let logo = channel.logo else { return nil }
        if let known = addresses[logo.tag] { return known }
        let url = service?.imageURL(logo, maxWidth: ArtworkSize.tier(forPixels: 720))
        addresses[logo.tag] = url
        return url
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
        // the small copy even when nothing changed, so a large file is not
        // kept in memory and scaled down again on every frame.
        var pixels = tile.pixels ?? rgba
        tile.pixels = nil
        // a picture grows to the shape of a tile, so its size is not the file's.
        let redrawn = pixels.withUnsafeMutableBytes { context($0.baseAddress, tile.width, tile.height)?.makeImage() }
        return redrawn.map { LiveLogoTile(tile: tile, image: UIImage(cgImage: $0)) }
    }

    private nonisolated static func context(_ data: UnsafeMutableRawPointer?, _ width: Int, _ height: Int) -> CGContext? {
        CGContext(data: data, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                  space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    }
}

/// Finished tiles on disk, about 15 kB each. Providers' hosts take a second
/// for a logo and do not let the image cache keep it, so without these every
/// launch would load every logo again.
private enum LiveLogoFiles {
    private struct Saved: Codable {
        let tile: LogoTile
        let url: URL?
        let picture: Data
    }

    /// Change the number when a rule in `LogoTile` or `LiveLogoTiles` changes.
    private static let name = "channel-tiles-5"
    /// A channel can change its logo, so a tile is made again after a month.
    private static let life: TimeInterval = 30 * 24 * 60 * 60
    private static let limit = 4000

    /// In the caches folder, which ios empties when space is short. Old tiles
    /// go once per launch.
    private static let folder: URL? = {
        let files = FileManager.default
        guard let caches = files.urls(for: .cachesDirectory, in: .userDomainMask).first else { return nil }
        for old in (try? files.contentsOfDirectory(atPath: caches.path)) ?? [] where old.hasPrefix("channel-tiles-") && old != name {
            try? files.removeItem(at: caches.appending(path: old))
        }
        let folder = caches.appending(path: name, directoryHint: .isDirectory)
        try? files.createDirectory(at: folder, withIntermediateDirectories: true)
        let tiles = (try? files.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        let dated = tiles.map { ($0, (try? $0.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast) }
            .sorted { $0.1 > $1.1 }
        for (index, tile) in dated.enumerated() where index >= limit || tile.1.timeIntervalSinceNow < -life { try? files.removeItem(at: tile.0) }
        return folder
    }()

    // hashed, because a key holds the server's image tag, which can be a whole address.
    private static func file(_ key: String) -> URL? {
        folder?.appending(path: SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined())
    }

    @concurrent
    static func read(_ key: String) async -> LiveLogoTile? {
        guard let file = file(key), let data = try? Data(contentsOf: file),
              let saved = try? PropertyListDecoder().decode(Saved.self, from: data),
              !saved.tile.needsPictureAccent, let image = UIImage(data: saved.picture) else { return nil }
        return LiveLogoTile(tile: saved.tile, image: await image.byPreparingForDisplay() ?? image, url: saved.url)
    }

    @concurrent
    static func write(_ tile: LiveLogoTile, _ key: String) async {
        guard let file = file(key), let picture = tile.image.pngData() else { return }
        let encoder = PropertyListEncoder()
        encoder.outputFormat = .binary
        try? encoder.encode(Saved(tile: tile.tile, url: tile.url, picture: picture)).write(to: file, options: .atomic)
    }
}
#endif
