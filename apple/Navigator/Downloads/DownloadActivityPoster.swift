#if os(iOS)
import ImageIO
import UIKit
import UniformTypeIdentifiers

/// Encodes the downloads Live Activity's pictures side by side in one image:
/// one to three posters, or one poster and its backdrop.
enum DownloadActivityPoster {
    // the whole activity must stay under 4 KB as JSON, and base64 adds a third.
    // a card with several posters has a short title, which leaves them more room.
    nonisolated private static func byteLimit(_ count: Int) -> Int { count == 1 ? 2200 : 2500 }

    /// The poster for the island and the backdrop for the Lock Screen. In one
    /// image the poster costs only about 100 bytes more.
    @concurrent
    nonisolated static func encode(poster: UIImage, backdrop: UIImage) async -> Data? {
        for height: CGFloat in [132, 116, 100, 84] {
            let tiles = [DownloadActivityAttributes.posterAspect, DownloadActivityAttributes.backdropAspect]
                .map { CGSize(width: (height * $0).rounded(), height: height) }
            guard let strip = strip([poster, backdrop], tiles: tiles) else { return nil }
            if let data = fit(strip, limit: 2400) { return data }
        }
        return nil
    }

    @concurrent
    nonisolated static func encode(_ images: [UIImage]) async -> Data? {
        guard !images.isEmpty else { return nil }
        // a busy poster that does not fit drops detail before it drops quality.
        let widths: [CGFloat] = images.count == 1 ? [120, 100, 80] : [80, 64, 48]
        for width in widths {
            let tiles = images.map { _ in CGSize(width: width, height: width * 1.5) }
            guard let strip = strip(images, tiles: tiles) else { return nil }
            if let data = fit(strip, limit: byteLimit(images.count)) { return data }
        }
        return nil
    }

    nonisolated private static func fit(_ strip: CGImage, limit: Int) -> Data? {
        for quality in stride(from: 0.6, through: 0.2, by: -0.05) {
            if let data = heic(strip, quality: quality), data.count <= limit { return data }
        }
        return nil
    }

    nonisolated private static func strip(_ images: [UIImage], tiles: [CGSize]) -> CGImage? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        // an extended range context makes a 10-bit file, which is larger.
        format.preferredRange = .standard
        let size = CGSize(width: tiles.map(\.width).reduce(0, +), height: tiles.map(\.height).max() ?? 0)
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            var x: CGFloat = 0
            for (image, tile) in zip(images, tiles) {
                let frame = CGRect(origin: CGPoint(x: x, y: 0), size: tile)
                x += tile.width
                guard image.size.width > 0, image.size.height > 0 else { continue }
                let scale = max(tile.width / image.size.width, tile.height / image.size.height)
                let drawn = CGSize(width: image.size.width * scale, height: image.size.height * scale)
                context.cgContext.saveGState()
                context.cgContext.clip(to: frame)
                image.draw(in: CGRect(x: frame.midX - drawn.width / 2, y: frame.midY - drawn.height / 2,
                                      width: drawn.width, height: drawn.height))
                context.cgContext.restoreGState()
            }
        }.cgImage
    }

    nonisolated private static func heic(_ image: CGImage, quality: Double) -> Data? {
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data, UTType.heic.identifier as CFString, 1, nil)
        else { return nil }
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        return CGImageDestinationFinalize(destination) ? data as Data : nil
    }
}
#endif
