#if os(iOS)
import ImageIO
import UIKit
import UniformTypeIdentifiers

/// Encodes one to three posters for the downloads Live Activity, side by
/// side in one image.
enum DownloadActivityPoster {
    // the whole activity must stay under 4 KB as JSON, and base64 adds a third.
    // a card with several posters has a short title, which leaves them more room.
    nonisolated private static func byteLimit(_ count: Int) -> Int { count == 1 ? 2200 : 2500 }

    @concurrent
    nonisolated static func encode(_ images: [UIImage]) async -> Data? {
        guard !images.isEmpty else { return nil }
        // a busy poster that does not fit drops detail before it drops quality.
        let widths: [CGFloat] = images.count == 1 ? [120, 100, 80] : [80, 64, 48]
        for width in widths {
            guard let strip = strip(images, tile: CGSize(width: width, height: width * 1.5)) else { return nil }
            for quality in stride(from: 0.6, through: 0.2, by: -0.05) {
                if let data = heic(strip, quality: quality), data.count <= byteLimit(images.count) { return data }
            }
        }
        return nil
    }

    nonisolated private static func strip(_ images: [UIImage], tile: CGSize) -> CGImage? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        // an extended range context makes a 10-bit file, which is larger.
        format.preferredRange = .standard
        let size = CGSize(width: tile.width * CGFloat(images.count), height: tile.height)
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            for (index, image) in images.enumerated() where image.size.width > 0 && image.size.height > 0 {
                let frame = CGRect(origin: CGPoint(x: tile.width * CGFloat(index), y: 0), size: tile)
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
