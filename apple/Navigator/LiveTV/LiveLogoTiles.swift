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

    let darkTint: LogoTile.RGB?
    let lightTint: LogoTile.RGB?

    init(tile: LogoTile, image: UIImage, url: URL? = nil) {
        self.tile = tile
        self.image = image
        self.url = url
        darkTint = tile.guideTint(dark: true)
        lightTint = tile.guideTint(dark: false)
    }

    var cost: Int { (image.cgImage?.bytesPerRow ?? 0) * (image.cgImage?.height ?? 0) }
}

// parity: browse.live-tv
/// Finds the best logo for each channel (`ChannelLogoSource.logos`), measures
/// it once and keeps the finished tile, in memory and on disk
/// (`LiveLogoFiles`). A tile on screen never changes to another logo: what a
/// later look finds is for the next launch.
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
    /// The last of the old tiles in line for a new look.
    private var renewal: Task<Void, Never>?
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
        if let (saved, isDue) = await LiveLogoFiles.read(key as String) {
            hold(saved, key)
            if isDue { renew(channel, source: source, service: service) }
            return saved
        }
        guard let found = await look(for: channel, source: source, service: service) else { return nil }
        hold(found, key)
        return found
    }

    private func hold(_ tile: LiveLogoTile, _ key: NSString) { cache.setObject(Box(tile), forKey: key, cost: tile.cost) }

    /// Looks again for the logo of a tile that is old, for the next launch.
    private func renew(_ channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?) {
        // one at a time: a month after the first launch, every tile is old.
        renewal = Task(priority: .utility) { [previous = renewal] in
            await previous?.value
            _ = await look(for: channel, source: source, service: service)
        }
    }

    /// Finds the logo and saves its tile.
    private func look(for channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?) async -> LiveLogoTile? {
        let key = Self.key(channel, source) as String
        let own = channel.logos.compactMap { serverURL($0, service: service) }
        // an address that did not answer may have had a better logo.
        var isSure = true
        var listing: EPGListing?
        if source == .iptvEPG {
            // the list of a country comes from the network once a week, and the site can be down.
            let asked = Task { try? Result<EPGListing?, any Error>.success(await EPGDirectory.shared.listing(of: channel.identity)) }
            if case .success(let known)?? = await Self.answer(asked, within: Self.listWait) { listing = known } else { isSure = false }
        }
        let match = source == .server ? nil : await Self.match(channel)
        var found: LiveLogoTile?
        for url in source.logos(server: own, match: match, listing: listing) {
            found = await tile(at: url)
            if found != nil { break }
            isSure = false
        }
        guard let found else { return nil }

        let others = own.filter { $0 != found.url }
        guard found.tile.isWhite, !others.isEmpty else {
            await LiveLogoFiles.write(found, key, isSure: isSure)
            return found
        }
        // white artwork takes the color of the server's picture. a host can need ten
        // seconds for that, and an empty tile says nothing, so a late one is for the next launch.
        let colored = Task { [isSure] in
            let (tile, answered) = await color(found, like: others)
            await LiveLogoFiles.write(tile, key, isSure: isSure && answered)
            return tile
        }
        return await Self.answer(colored, within: Self.colorWait) ?? found
    }

    private static let listWait: Duration = .seconds(3)
    private static let colorWait: Duration = .seconds(1)

    /// The value of a task, or nil when it takes longer than `time`. The task goes on.
    private static func answer<Value: Sendable>(_ task: Task<Value, Never>, within time: Duration) async -> Value? {
        let (answers, answer) = AsyncStream<Value?>.makeStream()
        let wait = Task {
            guard (try? await Task.sleep(for: time)) != nil else { return }
            answer.yield(nil)
        }
        Task { answer.yield(await task.value) }
        defer { wait.cancel() }
        var iterator = answers.makeAsyncIterator()
        return await iterator.next() ?? nil
    }

    private func tile(at url: URL) async -> LiveLogoTile? {
        guard let image = await ImagePipeline.shared.image(for: url), var tile = await Self.make(image) else { return nil }
        tile.url = url
        return tile
    }

    /// White artwork on the color of the first picture that has one.
    private func color(_ white: LiveLogoTile, like pictures: [URL]) async -> (tile: LiveLogoTile, answered: Bool) {
        var answered = true
        for url in pictures {
            guard let picture = await tile(at: url) else { answered = false; continue }
            if let tile = white.tile.recolored(like: picture.tile) { return (LiveLogoTile(tile: tile, image: white.image, url: white.url), true) }
        }
        return (white, answered)
    }

    /// A picture for the loading screen and the lock screen, which draw a logo without its tile.
    func artworkURL(_ channel: LiveChannel, service: JellyfinService?) -> URL? {
        // black lettering is lost there, so such a logo stays with the server's version.
        if let known = cached(channel, source: source), !known.tile.isLostOnDark, let url = known.url { return url }
        return channel.logo.flatMap { serverURL($0, service: service) }
    }

    static func key(_ channel: LiveChannel, _ source: ChannelLogoSource) -> NSString {
        "\(source.rawValue) \(channel.id) \(channel.logo?.tag ?? "")" as NSString
    }

    /// One size everywhere: large enough to see whether the file itself is sharp.
    private func serverURL(_ logo: ImageRef, service: JellyfinService?) -> URL? {
        if let known = addresses[logo.tag] { return known }
        let url = service?.imageURL(logo, maxWidth: ArtworkSize.tier(forPixels: 720))
        addresses[logo.tag] = url
        return url
    }

    @concurrent
    private nonisolated static func match(_ channel: LiveChannel) async -> ChannelLogoCatalog.Match? {
        ChannelLogoCatalog.shared.match(channel)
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

    /// Change the number when a rule in `LogoTile`, `LiveLogoTiles`, `ChannelIdentity` or `ChannelLogoCatalog` changes.
    private static let name = "channel-tiles-10"
    /// A channel can change its logo, so the app looks again after a month.
    private static let life: TimeInterval = 30 * 24 * 60 * 60
    /// The same for a tile that a better logo may replace.
    private static let shortLife: TimeInterval = 24 * 60 * 60
    private static let limit = 4000

    /// In the caches folder, which ios empties when space is short. Tiles that
    /// nobody saw for two months go once per launch.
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
        for (index, tile) in dated.enumerated() where index >= limit || tile.1.timeIntervalSinceNow < -life * 2 { try? files.removeItem(at: tile.0) }
        return folder
    }()

    // hashed, because a key holds the server's image tag, which can be a whole address.
    private static func file(_ key: String) -> URL? {
        folder?.appending(path: SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined())
    }

    /// A saved tile, and whether to look for its logo again.
    @concurrent
    static func read(_ key: String) async -> (tile: LiveLogoTile, isDue: Bool)? {
        guard let file = file(key), let data = try? Data(contentsOf: file),
              let saved = try? PropertyListDecoder().decode(Saved.self, from: data),
              let image = UIImage(data: saved.picture) else { return nil }
        let made = (try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
        return (LiveLogoTile(tile: saved.tile, image: await image.byPreparingForDisplay() ?? image, url: saved.url), made.timeIntervalSinceNow < -life)
    }

    @concurrent
    static func write(_ tile: LiveLogoTile, _ key: String, isSure: Bool) async {
        guard var file = file(key), let picture = tile.image.pngData() else { return }
        let encoder = PropertyListEncoder()
        encoder.outputFormat = .binary
        guard (try? encoder.encode(Saved(tile: tile.tile, url: tile.url, picture: picture)).write(to: file, options: .atomic)) != nil, !isSure else { return }
        // an earlier date, so its month ends a day from now.
        var values = URLResourceValues()
        values.contentModificationDate = .now.addingTimeInterval(shortLife - life)
        try? file.setResourceValues(values)
    }
}
#endif
