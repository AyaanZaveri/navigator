import AetherEngine
import AVFoundation
import Combine
internal import ExpoModulesCore
import UIKit

final class NavigatorAether: Module {
  func definition() -> ModuleDefinition {
    Name("NavigatorAether")

    View(NavigatorAetherView.self) {
      Events("onStatus", "onChapters", "onSeekLanded")

      Prop("source") { (view, source: String) in
        MainActor.assumeIsolated { view.source = URL(string: source) }
      }

      Prop("headers") { (view, headers: [String: String]) in
        MainActor.assumeIsolated { view.headers = headers }
      }

      Prop("loop") { (view, loop: Bool) in
        MainActor.assumeIsolated { view.loop = loop }
      }

      OnViewDidUpdateProps { view in
        MainActor.assumeIsolated { view.updateSource() }
      }

      AsyncFunction("setPlaying") { (view, playing: Bool) in
        MainActor.assumeIsolated { view.setPlaying(playing) }
      }.runOnQueue(.main)

      AsyncFunction("seek") { (view: NavigatorAetherView, time: Double) async in
        await view.seek(to: time)
      }

      AsyncFunction("selectAudioTrack") { (view, id: Int) in
        MainActor.assumeIsolated { view.selectAudioTrack(id) }
      }.runOnQueue(.main)

      AsyncFunction("selectSubtitleTrack") { (view, id: Int) in
        MainActor.assumeIsolated { view.selectSubtitleTrack(id) }
      }.runOnQueue(.main)

      AsyncFunction("thumbnail") { (view: NavigatorAetherView, time: Double) async -> NavigatorAetherThumbnail? in
        await view.thumbnail(at: time)
      }
    }

    Class(NavigatorAetherThumbnail.self) {
      Property("width", \.ref.size.width)
      Property("height", \.ref.size.height)
    }
  }
}

private final class NavigatorAetherThumbnail: SharedRef<UIImage>, @unchecked Sendable {
  override var nativeRefType: String { "image" }

  override func getAdditionalMemoryPressure() -> Int {
    guard let image = ref.cgImage else { return 0 }
    return image.bytesPerRow * image.height
  }
}

@MainActor
private final class NavigatorAetherView: ExpoView {
  private struct Track: Equatable {
    let id: Int
    let name: String
    let language: String?
    let codec: String

    init(_ track: TrackInfo) {
      id = track.id
      name = track.name
      language = track.language
      codec = track.codec
    }

    var payload: [String: Any] {
      var result: [String: Any] = ["id": id, "name": name, "codec": codec]
      if let language { result["language"] = language }
      return result
    }
  }

  private struct Status: Equatable {
    var currentTime = 0.0
    var bufferedPosition = 0.0
    var duration = 0.0
    var firstFrame = false
    var playing = false
    var ended = false
    var failed = false
    var subtitleCount = 0
    var audioTracks: [Track] = []
    var subtitleTracks: [Track] = []
    var activeAudioTrackId = -1
    var activeSubtitleTrackId = -1
    var subtitleText = ""
    var isBuffering = false
    var canSeek = false
    var errorKind = ""
  }

  let onStatus = EventDispatcher()
  let onChapters = EventDispatcher()
  let onSeekLanded = EventDispatcher()

  var source: URL?
  var headers: [String: String] = [:]
  var loop = false

  private let surface = AetherPlayerView(frame: .zero)
  private let bitmapOverlay = UIView(frame: .zero)
  private var bitmapIDs: [String] = []
  private var bitmapPicture = CGRect.zero
  private var engine: AetherEngine?
  private var openedSource: URL?
  private var openedHeaders: [String: String] = [:]
  private var loadTask: Task<Void, Never>?
  private var extractor: FrameExtractor?
  private var timer: Timer?
  private var seekSubscription: AnyCancellable?
  private var wantsPlayback = true
  private var status = Status()
  private var lastChapters: [ChapterInfo] = []

  required init(appContext: AppContext? = nil) {
    super.init(appContext: appContext)
    clipsToBounds = true
    surface.autoresizingMask = [.flexibleWidth, .flexibleHeight]
    surface.frame = bounds
    addSubview(surface)
    bitmapOverlay.autoresizingMask = [.flexibleWidth, .flexibleHeight]
    bitmapOverlay.frame = bounds
    bitmapOverlay.backgroundColor = .clear
    bitmapOverlay.isUserInteractionEnabled = false
    addSubview(bitmapOverlay)
  }

  override func didMoveToWindow() {
    super.didMoveToWindow()
    if window == nil {
      close()
    } else {
      updateSource()
    }
  }

  func updateSource() {
    guard window != nil, source != openedSource || headers != openedHeaders else { return }
    close()
    guard let source else { return }
    openedSource = source
    openedHeaders = headers
    // A scene can be foreground-inactive during startup. Only a background
    // mount should begin paused; later AppState events own the pause intent.
    wantsPlayback = UIApplication.shared.applicationState != .background
    publishStatus()
    do {
      let engine = try AetherEngine()
      self.engine = engine
      engine.nativeAudioSessionActivationEnabled = true
      engine.deactivatesAudioSessionOnStop = true
      engine.maximumSubtitleOffsetSeconds = 0
      engine.bind(view: surface)
      seekSubscription = engine.seekEvents.sink { [weak self] event in
        guard case .landed = event.outcome else { return }
        self?.onSeekLanded(["requestedTime": event.target])
      }
      let timer = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in
        MainActor.assumeIsolated { self?.updateStatus() }
      }
      RunLoop.main.add(timer, forMode: .common)
      self.timer = timer
      load(engine, source: source)
    } catch {
      publishFailure(error)
    }
  }

  private func load(_ engine: AetherEngine, source: URL, restore: Bool = false) {
    guard loadTask == nil else { return }
    clearBitmap()
    var options = LoadOptions(httpHeaders: openedHeaders)
    options.autoplay = wantsPlayback
    if status.activeSubtitleTrackId >= 0 {
      // The lab loops its local fixtures. Retain its selected subtitle track.
      options.initialSubtitleTrackID = status.activeSubtitleTrackId
    }
    // AVFoundation's direct HLS route sends custom headers to every host in
    // the playlist. Keep authenticated HLS on Aether's origin-scoped path.
    options.nativeRemoteHLS = openedHeaders.isEmpty && !source.isFileURL && source.pathExtension.lowercased() == "m3u8"
    loadTask = Task { [weak self] in
      defer {
        if let self, self.engine === engine { self.loadTask = nil }
      }
      do {
        if restore {
          try await engine.reloadAtCurrentPosition()
        } else {
          try await engine.load(url: source, options: options)
        }
        guard let self, self.engine === engine, !Task.isCancelled else { return }
        if !self.wantsPlayback {
          engine.pause()
        } else if engine.state != .playing {
          engine.play()
        }
      } catch is CancellationError {
        // The native view was detached or given another source.
      } catch {
        guard let self, self.engine === engine else { return }
        self.publishFailure(error)
      }
    }
  }

  func setPlaying(_ playing: Bool) {
    wantsPlayback = playing
    guard let engine else { return }
    if !playing {
      engine.pause()
    } else if engine.state == .ended, let openedSource {
      load(engine, source: openedSource)
    } else if engine.needsForegroundVideoRestore, let openedSource {
      load(engine, source: openedSource, restore: true)
    } else {
      engine.play()
    }
  }

  func seek(to time: Double) async {
    guard let engine, engine.canSeek, time.isFinite else { return }
    await engine.seek(to: time, exact: true)
  }

  func selectAudioTrack(_ id: Int) {
    guard let engine, engine.audioTracks.contains(where: { $0.id == id }) else { return }
    engine.selectAudioTrack(index: id)
  }

  func selectSubtitleTrack(_ id: Int) {
    guard let engine else { return }
    if id == -1 {
      engine.clearSubtitle()
    } else {
      guard engine.subtitleTracks.contains(where: { $0.id == id }) else { return }
      engine.selectSubtitleTrack(index: id)
    }
    clearBitmap()
    updateStatus()
  }

  func thumbnail(at time: Double) async -> NavigatorAetherThumbnail? {
    guard let engine, let openedSource, time.isFinite, time >= 0 else { return nil }
    let size = CGSize(width: 320, height: 180)
    let image: CGImage?
    if openedSource.isFileURL {
      // A local file can be read independently, including chapters beyond the buffered range.
      if extractor == nil { extractor = engine.makeFrameExtractor() }
      image = await extractor?.snapshot(at: time, maxSize: size)
    } else {
      // Keep URL previews within the existing playback connection.
      image = await engine.scrubThumbnail(atSeconds: time, maxWidth: Int(size.width))
    }
    guard let image, self.engine === engine, !Task.isCancelled else { return nil }
    let scale = min(size.width / CGFloat(image.width), size.height / CGFloat(image.height))
    let thumbnail = UIImage(cgImage: image)
    if scale >= 1 { return NavigatorAetherThumbnail(thumbnail) }

    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    format.opaque = true
    let scaledSize = CGSize(width: max(1, floor(CGFloat(image.width) * scale)),
                            height: max(1, floor(CGFloat(image.height) * scale)))
    let scaled = UIGraphicsImageRenderer(size: scaledSize, format: format).image { _ in
      thumbnail.draw(in: CGRect(origin: .zero, size: scaledSize))
    }
    return NavigatorAetherThumbnail(scaled)
  }

  private func updateStatus() {
    guard let engine else { return }
    if loop, wantsPlayback, engine.state == .ended, let openedSource {
      load(engine, source: openedSource)
    }

    let failed: Bool
    if case .error = engine.state { failed = true } else { failed = status.failed }
    let errorKind = engine.errorInfo.map { String(describing: $0.kind) } ?? status.errorKind
    let currentTime = engine.currentTime.isFinite ? engine.currentTime : 0
    let duration = engine.duration.isFinite && engine.duration > 0 ? engine.duration : status.duration
    // Half-second steps, so a filling buffer does not publish every tick while paused.
    let buffered = engine.bufferedPosition.isFinite ? (max(0, engine.bufferedPosition) * 2).rounded(.down) / 2 : 0
    let latest = Status(
      currentTime: currentTime,
      bufferedPosition: buffered,
      duration: duration,
      firstFrame: status.firstFrame || engine.hasFirstFrameReadyForDisplay,
      playing: engine.state == .playing || (engine.state == .seeking && wantsPlayback),
      ended: engine.state == .ended && !loop,
      failed: failed,
      subtitleCount: engine.subtitleTracks.count,
      audioTracks: engine.audioTracks.map(Track.init),
      subtitleTracks: engine.subtitleTracks.map(Track.init),
      activeAudioTrackId: engine.activeAudioTrackIndex ?? -1,
      activeSubtitleTrackId: engine.activeSubtitleTrackIndex ?? -1,
      subtitleText: renderSubtitles(engine),
      isBuffering: engine.isBuffering,
      canSeek: engine.canSeek,
      errorKind: errorKind
    )
    if status != latest {
      if latest.failed && !status.failed {
        NSLog("NavigatorAether: playback failed (%@)", latest.errorKind)
      }
      status = latest
      publishStatus()
    }

    let chapters = Array(engine.mediaChapters.prefix(8))
    if chapters != lastChapters {
      // A fixture restart briefly clears engine metadata. Keep the current strip until
      // the same source publishes its chapters again.
      if loop && chapters.isEmpty && loadTask != nil { return }
      lastChapters = chapters
      onChapters(["chapters": chapters.map { ["title": $0.name, "time": $0.startSeconds] }])
    }
  }

  private func renderSubtitles(_ engine: AetherEngine) -> String {
    // Aether's bound view draws video, not host-overlay subtitles. Direct
    // HLS is the exception: AVPlayer draws the origin's native renditions.
    let time = engine.sourceTime
    let active = engine.videoRoute != .remoteBypass && engine.isSubtitleActive &&
      engine.sourceTimeFollowsPicture && time.isFinite
      ? engine.subtitleCues.filter { $0.startTime <= time && time < $0.endTime }
      : []
    let text = active.compactMap { cue -> String? in
      switch cue.body {
      case .text(let value): return value
      case .richText(let runs): return runs.map(\.text).joined()
      case .image: return nil
      }
    }.joined(separator: "\n")

    // Keep picture subtitles in their authored positions in the video, not
    // stretched over the letterboxed player surface. UIKit uses a top-left
    // origin, as does SubtitleImage.position.
    let images = active.compactMap { cue -> (String, SubtitleImage)? in
      guard case .image(let image) = cue.body else { return nil }
      return (String(describing: cue.id), image)
    }
    if images.isEmpty {
      if !bitmapIDs.isEmpty { clearBitmap() }
      return text
    }
    let ids = images.map { $0.0 }
    let bounds = bitmapOverlay.bounds
    var picture = bounds
    let size = engine.softwareDisplaySize ?? CGSize(
      width: CGFloat(engine.sourceVideoWidth) * CGFloat(engine.sourceVideoPixelAspectRatio),
      height: CGFloat(engine.sourceVideoHeight))
    if let videoRect = engine.nativePlayerLayer?.videoRect, !videoRect.isEmpty {
      picture = videoRect
    } else if size.width > 0, size.height > 0, engine.videoGravity != .resize {
      let sx = bounds.width / size.width, sy = bounds.height / size.height
      let scale = engine.videoGravity == .resizeAspectFill ? max(sx, sy) : min(sx, sy)
      picture = CGRect(x: (bounds.width - size.width * scale) / 2,
                       y: (bounds.height - size.height * scale) / 2,
                       width: size.width * scale, height: size.height * scale)
    }
    if ids != bitmapIDs || picture != bitmapPicture {
      clearBitmap()
      bitmapIDs = ids
      bitmapPicture = picture
      for (_, image) in images {
        let rect = image.position
        // Subtitle composition canvases may include the bars removed by a
        // cropped encode. Align the canvas width in coded video pixels, then
        // map its height into the displayed picture (including anamorphic video).
        var canvas = picture
        if image.canvasSize.width > 0, image.canvasSize.height > 0,
           engine.sourceVideoWidth > 0, engine.sourceVideoHeight > 0 {
          let codedHeight = image.canvasSize.height * CGFloat(engine.sourceVideoWidth) / image.canvasSize.width
          canvas.size.height = codedHeight / CGFloat(engine.sourceVideoHeight) * picture.height
          canvas.origin.y = picture.midY - canvas.height / 2
        }
        let view = UIImageView(image: UIImage(cgImage: image.cgImage))
        view.frame = CGRect(x: canvas.minX + rect.minX * canvas.width,
                            y: canvas.minY + rect.minY * canvas.height,
                            width: rect.width * canvas.width, height: rect.height * canvas.height)
        view.contentMode = .scaleToFill
        bitmapOverlay.addSubview(view)
      }
    }
    return text
  }

  private func clearBitmap() {
    bitmapIDs = []
    bitmapOverlay.subviews.forEach { $0.removeFromSuperview() }
  }

  private func publishFailure(_ error: Error) {
    // The localized error or source URL may contain stream credentials.
    status.errorKind = engine?.errorInfo.map { String(describing: $0.kind) } ?? String(describing: type(of: error))
    status.failed = true
    NSLog("NavigatorAether: playback failed (%@)", status.errorKind)
    publishStatus()
  }

  private func publishStatus() {
    onStatus([
      "currentTime": status.currentTime,
      "bufferedPosition": status.bufferedPosition,
      "duration": status.duration,
      "firstFrame": status.firstFrame,
      "isPlaying": status.playing,
      "ended": status.ended,
      "failed": status.failed,
      "subtitleCount": status.subtitleCount,
      "audioTracks": status.audioTracks.map(\.payload),
      "subtitleTracks": status.subtitleTracks.map(\.payload),
      "activeAudioTrackId": status.activeAudioTrackId,
      "activeSubtitleTrackId": status.activeSubtitleTrackId,
      "subtitleText": status.subtitleText,
      "isBuffering": status.isBuffering,
      "canSeek": status.canSeek,
      "errorKind": status.errorKind
    ])
  }

  private func close() {
    timer?.invalidate()
    timer = nil
    seekSubscription = nil
    loadTask?.cancel()
    loadTask = nil
    engine?.stop()
    engine = nil
    if let extractor {
      Task { await extractor.shutdown() }
      self.extractor = nil
    }
    openedSource = nil
    openedHeaders = [:]
    clearBitmap()
    status = Status()
    lastChapters = []
  }
}
