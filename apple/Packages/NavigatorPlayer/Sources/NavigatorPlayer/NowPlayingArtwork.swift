#if canImport(UIKit)
import MediaPlayer
import UIKit

/// Lock screen artwork, decoded before MediaPlayer asks for it: MediaPlayer
/// calls the artwork handler off the main thread.
enum NowPlayingArtwork {
    static func load(_ url: URL) async -> MPMediaItemArtwork? {
        guard let (data, response) = try? await URLSession.shared.data(from: url),
              (response as? HTTPURLResponse)?.statusCode ?? 200 < 400,
              let image = UIImage(data: data),
              let prepared = await image.byPreparingForDisplay()
        else { return nil }
        return MPMediaItemArtwork(boundsSize: prepared.size) { @Sendable _ in prepared }
    }
}
#endif
