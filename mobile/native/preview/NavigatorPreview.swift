internal import ExpoModulesCore
import Foundation
import UIKit

/// Seek bar previews read straight from the origin, as on the desktop app.
/// KeyframePreviewer.swift is a copy of the desktop file
/// (desktop/macos/aether/Sources/NavigatorAetherBridge/KeyframePreviewer.swift);
/// a unit test keeps the two the same. The JavaScript contract is in
/// lib/native-preview.ts.
final class NavigatorPreview: Module {
  func definition() -> ModuleDefinition {
    Name("NavigatorPreview")

    AsyncFunction("open") { (url: String, headers: [String: String], playhead: Double) async -> Int? in
      await PreviewSessions.shared.open(url: url, headers: headers, playhead: playhead)
    }

    AsyncFunction("frame") { (id: Int, seconds: Double) async -> NavigatorPreviewStill? in
      guard let session = await PreviewSessions.shared.session(id) else { return nil }
      return await session.frame(at: seconds).map(NavigatorPreviewStill.init)
    }

    AsyncFunction("nearest") { (id: Int, seconds: Double, within: Double) async -> NavigatorPreviewStill? in
      guard let session = await PreviewSessions.shared.session(id) else { return nil }
      return await session.nearest(to: seconds, within: within).map(NavigatorPreviewStill.init)
    }

    AsyncFunction("release") { (id: Int) async in
      await PreviewSessions.shared.session(id)?.release()
    }

    AsyncFunction("playback") { (id: Int, position: Double, ahead: Double, stalled: Bool) async in
      await PreviewSessions.shared.session(id)?.playback(position: position, ahead: ahead, stalled: stalled)
    }

    AsyncFunction("count") { (id: Int) async -> Int in
      await PreviewSessions.shared.session(id)?.count ?? 0
    }

    AsyncFunction("close") { (id: Int) async in
      await PreviewSessions.shared.close(id)
    }

    // Chapter images skip black frames, as on web. Takes any image ref,
    // including Expo Video and Aether thumbnails.
    AsyncFunction("dark") { (image: SharedRef<UIImage>) -> Bool in
      previewImageIsDark(image.ref)
    }

    Class(NavigatorPreviewStill.self) {
      Property("width", \.ref.size.width)
      Property("height", \.ref.size.height)
      Property("start", \.start)
      Property("end", \.end)
    }
  }
}

/// The web chapter check: 98% of a 32 by 18 sample has no channel at 20 or above.
private func previewImageIsDark(_ image: UIImage) -> Bool {
  guard let cgImage = image.cgImage, let space = CGColorSpace(name: CGColorSpace.sRGB) else { return false }
  let width = 32
  let height = 18
  var pixels = [UInt8](repeating: 0, count: width * height * 4)
  let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
    guard let context = CGContext(
      data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8,
      bytesPerRow: width * 4, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
    ) else { return false }
    context.interpolationQuality = .medium
    context.draw(cgImage, in: CGRect(x: 0, y: 0, width: width, height: height))
    return true
  }
  guard drawn else { return false }
  var dark = 0
  for index in stride(from: 0, to: pixels.count, by: 4)
  where max(pixels[index], pixels[index + 1], pixels[index + 2]) < 20 {
    dark += 1
  }
  return Double(dark) >= Double(width * height) * 0.98
}

private final class NavigatorPreviewStill: SharedRef<UIImage>, @unchecked Sendable {
  let start: Double
  let end: Double
  private let bytes: Int

  init(_ still: StillResult) {
    start = still.range?.lowerBound ?? still.position
    end = still.range?.upperBound ?? still.position
    bytes = still.jpeg.count
    // UIImage decodes the JPEG when it draws, so a still costs little until shown.
    super.init(UIImage(data: still.jpeg) ?? UIImage())
  }

  override var nativeRefType: String { "image" }

  override func getAdditionalMemoryPressure() -> Int { bytes }
}

@MainActor
private final class PreviewSessions {
  static let shared = PreviewSessions()
  private var sessions: [Int: PreviewSession] = [:]
  private var nextID = 1

  func open(url: String, headers: [String: String], playhead: Double) async -> Int? {
    guard let source = URL(string: url), let scheme = source.scheme?.lowercased(),
          scheme == "http" || scheme == "https" else { return nil }
    let session = PreviewSession(url: source, headers: headers, playhead: playhead)
    guard await session.open() else {
      await session.close()
      return nil
    }
    let id = nextID
    nextID += 1
    sessions[id] = session
    return id
  }

  func session(_ id: Int) -> PreviewSession? { sessions[id] }

  func close(_ id: Int) async {
    guard let session = sessions.removeValue(forKey: id) else { return }
    await session.close()
  }
}

/// One title's previews. The previewer actor fetches and decodes; this class
/// keeps the still cache and answers each `frame` call exactly once.
@MainActor
private final class PreviewSession {
  private var previewer: KeyframePreviewer!
  private var cache = StillCache(maxEntries: 512, maxBytes: 32 * 1024 * 1024)
  private var pending: [Int: (seconds: Double, answer: CheckedContinuation<StillResult?, Never>)] = [:]
  private var nextRequest = 1
  private var closed = false

  init(url: URL, headers: [String: String], playhead: Double) {
    previewer = KeyframePreviewer(
      url: url,
      headers: headers,
      maxWidth: 448,
      playhead: playhead,
      onResult: { [weak self] still, request, _ in
        Task { @MainActor [weak self] in self?.received(still, request: request) }
      },
      onMiss: { [weak self] request, _ in
        Task { @MainActor [weak self] in self?.answer(request, with: nil) }
      }
    )
  }

  var count: Int { cache.count }

  /// Reads the container index. Then decodes one keyframe at the playhead, so
  /// the first scrub finds an open connection and a running decoder.
  func open() async -> Bool {
    guard await previewer.prepare(decodeWarmFrame: false) else { return false }
    let previewer = previewer!
    Task { _ = await previewer.prepare(decodeWarmFrame: true) }
    return true
  }

  func frame(at seconds: Double) async -> StillResult? {
    guard !closed, seconds.isFinite, seconds >= 0 else { return nil }
    if let hit = cache.get(at: seconds) {
      answerAll(with: nil)
      let previewer = previewer!
      Task { await previewer.noteCachedHit(at: seconds) }
      return hit
    }
    // Only the newest target waits for its own picture.
    answerAll(with: nil)
    let request = nextRequest
    nextRequest += 1
    let previewer = previewer!
    return await withCheckedContinuation { continuation in
      pending[request] = (seconds, continuation)
      Task { @MainActor [weak self] in
        let handled = await previewer.request(id: request, seconds: seconds)
        if !handled { self?.answer(request, with: nil) }
      }
    }
  }

  func nearest(to seconds: Double, within: Double) -> StillResult? {
    closed ? nil : cache.nearest(to: seconds, within: within)
  }

  func release() async {
    answerAll(with: nil)
    await previewer.cancelWanted()
  }

  func playback(position: Double, ahead: Double, stalled: Bool) async {
    guard !closed else { return }
    await previewer.playback(position: position, ahead: ahead, stalled: stalled)
  }

  func close() async {
    closed = true
    answerAll(with: nil)
    cache.clear()
    await previewer.shutdown()
  }

  private func received(_ still: StillResult, request: Int?) {
    guard !closed else { return }
    cache.insert(still)
    if let request, pending[request] != nil {
      answer(request, with: still)
      return
    }
    // A read that finished for a keyframe the finger now rests on.
    if let range = still.range {
      for (id, entry) in pending where range.contains(entry.seconds) {
        answer(id, with: still)
      }
    }
  }

  private func answer(_ request: Int, with still: StillResult?) {
    pending.removeValue(forKey: request)?.answer.resume(returning: still)
  }

  private func answerAll(with still: StillResult?) {
    let waiting = pending
    pending.removeAll()
    for entry in waiting.values { entry.answer.resume(returning: still) }
  }
}
