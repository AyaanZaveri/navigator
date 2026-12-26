#if canImport(UIKit)
import AVFoundation
import CoreImage

/// The picture a stream stopped on, for the wait until the next one shows.
public struct PlayerStill: Identifiable, @unchecked Sendable {
    public var id: ObjectIdentifier { ObjectIdentifier(image) }
    public let image: CGImage
    /// Width over height as the viewer saw it: some channels do not have square pixels.
    public let aspect: CGFloat
}

/// Reads the frame an `AVPlayer` shows. A player layer cannot be drawn into
/// an image, and it turns black as soon as its item goes.
@MainActor
enum PlayerStillReader {
    /// A paused item gives its frame in about 20 ms. The next stream waits
    /// for this, so a slow one is not worth it.
    static let limit: Duration = .milliseconds(150)

    static func read(_ player: AVPlayer) async -> PlayerStill? {
        guard let item = player.currentItem, item.presentationSize.width > 0, item.presentationSize.height > 0 else { return nil }
        let aspect = item.presentationSize.width / item.presentationSize.height
        let output = AVPlayerItemVideoOutput(pixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
        ])
        item.add(output)
        defer { item.remove(output) }
        let deadline = ContinuousClock.now + limit
        repeat {
            if let buffer = output.copyPixelBuffer(forItemTime: item.currentTime(), itemTimeForDisplay: nil) {
                let frame = Frame(buffer: buffer)
                guard let image = await Task.detached(priority: .userInitiated, operation: { frame.image() }).value else { return nil }
                return PlayerStill(image: image, aspect: aspect)
            }
            try? await Task.sleep(for: .milliseconds(8))
        } while ContinuousClock.now < deadline && !Task.isCancelled && player.currentItem === item
        return nil
    }

    private struct Frame: @unchecked Sendable {
        let buffer: CVPixelBuffer

        private static let context = CIContext(options: [.cacheIntermediates: false])

        /// Small, since it shows dimmed and only for a moment: a 4K frame would hold 33 MB.
        func image() -> CGImage? {
            let full = CIImage(cvPixelBuffer: buffer)
            let scale = min(1, 1280 / full.extent.width)
            let small = full.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
            return Self.context.createCGImage(small, from: small.extent.integral)
        }
    }
}
#endif
