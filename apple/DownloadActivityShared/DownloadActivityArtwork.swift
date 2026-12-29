#if os(iOS)
import CoreGraphics
import Foundation
import ImageIO

/// The Live Activity's pictures as files that the app writes and the
/// extension reads. The state holds only the name.
///
/// The state itself has room for about 2 KB of pictures, which looks blurred.
/// The folder needs an App Group. A sideloaded build has none, so the state
/// keeps its small pictures too, and the card falls back to them.
enum DownloadActivityArtwork {
    private static let extensionSuffix = ".downloadactivity"

    /// Nil in a build that is signed without the App Group.
    private static var folder: URL? {
        guard var id = Bundle.main.bundleIdentifier else { return nil }
        // the group carries the app's own id, so two builds on one phone stay apart
        if id.hasSuffix(extensionSuffix) { id.removeLast(extensionSuffix.count) }
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.\(id)")?
            .appending(path: "Library/Caches/DownloadActivity", directoryHint: .isDirectory)
    }

    static func save(_ image: Data) -> String? {
        guard let folder else { return nil }
        let name = UUID().uuidString.prefix(8) + ".heic"
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            // the lock screen reads it while the phone is locked
            try image.write(to: folder.appending(path: name),
                            options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        } catch {
            return nil
        }
        removeOld(in: folder)
        return String(name)
    }

    static func image(named name: String) -> CGImage? {
        guard let url = folder?.appending(path: name),
              let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return CGImageSourceCreateImageAtIndex(source, 0, nil)
    }

    /// Keeps the newest few. iOS can still draw the card from the last one
    /// for a moment after the state names a new one.
    private static func removeOld(in folder: URL) {
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        let dated = files.map { url in
            (url, (try? url.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast)
        }
        for (url, _) in dated.sorted(by: { $0.1 > $1.1 }).dropFirst(3) { try? FileManager.default.removeItem(at: url) }
    }
}
#endif
