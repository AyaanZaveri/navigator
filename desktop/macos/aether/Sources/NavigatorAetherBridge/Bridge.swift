import AppKit
import AVFoundation
import AetherEngine
import Foundation

public typealias EventCallback = @convention(c) (UnsafeMutableRawPointer?, UnsafePointer<UInt8>?, Int) -> Void

/// The native shell calls these entry points exclusively on the AppKit thread.
/// The loaded library stays resident for the process lifetime.
@MainActor
final class PlaybackBridge {
    private let engine: AetherEngine
    private let container: NSView
    private let view: AetherPlayerView
    private let bitmapOverlay: NSView
    private let callback: EventCallback
    private let context: UnsafeMutableRawPointer?
    private var session: String?
    private var loadTask: Task<Void, Never>?
    private var seekTask: Task<Void, Never>?
    /// Keyframe stills for the seek bar. Indexed MKV/MP4 H.264/HEVC streams use
    /// parallel HTTP keep-alive reads and VideoToolbox hardware decode; other
    /// streams fall back to AetherEngine's resident cache and FrameExtractor.
    private var source: (url: URL, headers: [String: String])?
    private var stillCache = StillCache()
    private var keyframePreviewer: KeyframePreviewer?
    private var stills: FrameExtractor?
    private var stillWanted: (request: Int, at: Double)?
    private var stillWorker: Task<Void, Never>?
    private var stillWarm: Task<Void, Never>?
    private var timer: Timer?
    private var generation = UUID()
    private var loaded = false
    private var ready = false
    private var desiredPaused = false
    private var volume: Double = 1
    private var muted = false
    private var rate: Double = 1
    private var subtitleDelay: Double = 0
    private var subtitleText = ""
    private var bitmapIDs: [String] = []
    private var bitmapBounds = CGRect.zero
    private var lastTracks: Data?
    private var lastChapters: Data?
    private var lastState: Data?
    private var lastStateAt = Date.distantPast
    private var lastClock: Double = 0

    init(parent: NSView, callback: EventCallback, context: UnsafeMutableRawPointer?) throws {
        engine = try AetherEngine()
        container = NSView(frame: parent.bounds)
        view = AetherPlayerView(frame: container.bounds)
        bitmapOverlay = NSView(frame: container.bounds)
        self.callback = callback
        self.context = context
        container.autoresizingMask = [.width, .height]
        container.wantsLayer = true
        container.layer?.backgroundColor = NSColor.black.cgColor
        view.autoresizingMask = [.width, .height]
        bitmapOverlay.autoresizingMask = [.width, .height]
        bitmapOverlay.wantsLayer = true
        bitmapOverlay.layer?.masksToBounds = true
        container.addSubview(view)
        container.addSubview(bitmapOverlay)
        // Rust inserts this before WebKit, as a sibling of the mpv view.
        parent.addSubview(container)
        container.isHidden = true
        engine.bind(view: view)
        engine.maximumSubtitleOffsetSeconds = 30
    }

    func close() {
        stop()
        engine.unbind(view: view)
        container.removeFromSuperview()
    }

    func stop() {
        generation = UUID()
        loadTask?.cancel()
        seekTask?.cancel()
        stillWorker?.cancel()
        stillWorker = nil
        stillWarm?.cancel()
        stillWarm = nil
        stillWanted = nil
        source = nil
        stillCache.clear()
        if let previewer = keyframePreviewer {
            keyframePreviewer = nil
            Task { await previewer.shutdown() }
        }
        if let extractor = stills {
            stills = nil
            Task { await extractor.shutdown() }
        }
        timer?.invalidate()
        timer = nil
        session = nil
        loaded = false
        ready = false
        engine.stop()
        container.isHidden = true
        clearBitmap()
    }

    func command(_ data: Data) {
        guard let message = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = message["type"] as? String else { return }
        if type == "load" {
            guard let name = message["session"] as? String,
                  let raw = message["url"] as? String,
                  let url = URL(string: raw), ["http", "https"].contains(url.scheme ?? ""),
                  url.host != nil else { return }
            begin(name: name, url: url, message: message)
            return
        }
        if type == "prewarm" {
            prewarm(message)
            return
        }
        guard let session, message["session"] as? String == session else { return }
        switch type {
        case "stop": stop()
        case "play":
            desiredPaused = false
            if loaded { engine.play() }
        case "pause":
            desiredPaused = true
            if loaded { engine.pause() }
        case "volume":
            if let value = message["volume"] as? Double {
                volume = max(0, min(1, value))
                applyVolume()
            }
        case "muted":
            muted = message["muted"] as? Bool ?? false
            applyVolume()
        case "rate":
            if let value = message["rate"] as? Double {
                rate = min(Double(engine.maxSupportedRate), max(0.25, value))
                if loaded { engine.setRate(Float(rate)) }
            }
        case "seek":
            guard let position = message["position"] as? Double else { return }
            seekTask?.cancel()
            let token = generation
            seekTask = Task { [weak self] in
                guard let self, self.generation == token, !Task.isCancelled else { return }
                await self.engine.seek(to: position, exact: true)
            }
        case "track":
            let id = (message["id"] as? String).flatMap(Int.init)
            if message["kind"] as? String == "audio" {
                if let id { engine.selectAudioTrack(index: id) }
            } else {
                clearBitmap()
                if let id { engine.selectSubtitleTrack(index: id) }
                else { engine.clearSubtitle() }
            }
        case "subtitle-delay":
            subtitleDelay = message["seconds"] as? Double ?? 0
            engine.setSoftwareSubtitleDelay(subtitleDelay)
            renderSubtitles()
        case "audio-delay":
            engine.setAudioDelay(message["seconds"] as? Double ?? 0)
        case "video-fit":
            switch message["mode"] as? String {
            case "crop": engine.videoGravity = .resizeAspectFill
            case "stretch": engine.videoGravity = .resize
            default: engine.videoGravity = .resizeAspect
            }
            clearBitmap()
        case "thumbnail":
            guard let at = message["position"] as? Double, at.isFinite, at >= 0,
                  let request = message["request"] as? Int else {
                // The pointer left the bar. A decode in flight finishes as a cached frame.
                stillWanted = nil
                if let previewer = keyframePreviewer {
                    Task { await previewer.cancelWanted() }
                }
                Task { await engine.releaseScrubPreviewDecoders() }
                return
            }
            handleThumbnail(request: request, at: at)
        case "preview-warm":
            // The controls appeared, so a hover may follow. Reopen a closed decoder now.
            warmStills(decode: false)
        default: break
        }
        if type != "stop" { tick(force: true) }
    }

    /// Fetches the opening bytes of a source the player may load next, such as
    /// the next episode or the title on screen, plus Matroska cues or a trailing
    /// MP4 index when a cold open would read them. AetherEngine keys them by the
    /// exact URL, and the first load of that URL adopts them. It needs no
    /// session, so it runs while another title plays, and it never queues behind
    /// the playing session for the origin.
    private func prewarm(_ message: [String: Any]) {
        guard let raw = message["url"] as? String, let url = URL(string: raw),
              ["http", "https"].contains(url.scheme ?? ""), url.host != nil else { return }
        if AetherEngine.isPrewarmed(url: url) {
            send(["type": "prewarm", "url": raw, "warm": true])
            return
        }
        let headers = message["headers"] as? [String: String] ?? [:]
        let bytes = (message["bytes"] as? Int).map { min(max($0, 2 << 20), 32 << 20) }
        Task { [weak self] in
            let report = await Task.detached(priority: .utility) {
                await AetherEngine.prewarm(url: url, httpHeaders: headers, byteBudget: bytes)
            }.value
            self?.send(["type": "prewarm", "url": raw, "warm": report.isWarm,
                        "retainedBytes": report.retainedBytes, "declined": report.declined.map { $0 as Any } ?? NSNull()])
        }
    }

    private func begin(name: String, url: URL, message: [String: Any]) {
        stop()
        session = name
        desiredPaused = false
        lastTracks = nil
        lastChapters = nil
        lastState = nil
        subtitleText = ""
        subtitleDelay = 0
        lastClock = 0
        rate = 1
        lastStateAt = .distantPast
        engine.setSoftwareSubtitleDelay(0)
        container.isHidden = false
        emit("loading")
        emit("subtitle", ["text": ""])
        emit("chapters", ["chapters": []])
        let token = generation
        source = (url, message["headers"] as? [String: String] ?? [:])
        var options = LoadOptions(
            httpHeaders: message["headers"] as? [String: String] ?? [:],
            preferredAudioLanguages: (message["audioLanguage"] as? String).map { [$0] } ?? []
        )
        options.sessionCacheHardLimitBytes = 512 * 1024 * 1024
        options.sessionCacheFreeReserveBytes = 512 * 1024 * 1024
        options.autoplay = false
        options.skipsContainerAttachments = true
        let initialPosition = message["startPosition"] as? Double ?? 0
        lastClock = initialPosition
        loadTask = Task { [weak self] in
            guard let self else { return }
            do {
                _ = try await self.engine.load(url: url, startPosition: initialPosition > 0 ? initialPosition : nil, options: options)
                guard self.generation == token, !Task.isCancelled else { return }
                self.loaded = true
                self.applyVolume()
                self.engine.setRate(Float(self.rate))
                self.publishMetadata()
                self.tick(force: true, allowReady: false)
                self.emit("loaded")
                if !self.desiredPaused { self.engine.play() }
                self.tick(force: true)
            } catch is CancellationError {
                // A newer load or stop superseded this operation.
            } catch {
                guard self.generation == token, !Task.isCancelled else { return }
                self.failure()
            }
        }
        timer = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        if let timer { RunLoop.main.add(timer, forMode: .common) }
    }

    private func ensureKeyframePreviewer() -> KeyframePreviewer? {
        if let keyframePreviewer { return keyframePreviewer }
        guard let source else { return nil }
        let token = generation
        let previewer = KeyframePreviewer(
            url: source.url,
            headers: source.headers,
            maxWidth: 448,
            playhead: lastClock,
            onResult: { [weak self] still, matchedRequest, cacheOnly in
                Task { @MainActor [weak self] in
                    guard let self, self.generation == token else { return }
                    self.stillCache.insert(still)
                    if let matchedRequest {
                        if self.stillWanted?.request == matchedRequest {
                            self.stillWanted = nil
                        }
                        self.emitStillResult(request: matchedRequest, still)
                    } else if let pending = self.stillWanted,
                              let range = still.range, range.contains(pending.at) {
                        self.stillWanted = nil
                        self.emitStillResult(request: pending.request, still)
                    } else if !cacheOnly {
                        self.emitStillResult(request: nil, still)
                    }
                }
            },
            onMiss: { [weak self] request, _ in
                Task { @MainActor [weak self] in
                    guard let self, self.generation == token else { return }
                    if self.stillWanted?.request == request {
                        self.runFallbackStills()
                    }
                }
            }
        )
        keyframePreviewer = previewer
        return previewer
    }

    /// Fallback extractor for streams without an indexed H.264/HEVC keyframe
    /// table (HLS, fragmented MP4, VP9, unindexed MKV).
    private func stillExtractor() -> FrameExtractor? {
        if let stills { return stills }
        guard let source else { return nil }
        let made = FrameExtractor(url: source.url, httpHeaders: source.headers)
        stills = made
        return made
    }

    private func warmStills(decode: Bool) {
        guard ready, stillWarm == nil, !engine.scrubPreviewDrawsInView else { return }
        let token = generation
        let target = engine.duration.isFinite && engine.duration > 0 ? engine.duration / 2 : nil
        let previewer = ensureKeyframePreviewer()
        stillWarm = Task { [weak self] in
            await self?.yieldToPlayback()
            guard let self, self.generation == token else { return }
            if let previewer, await previewer.prepare(decodeWarmFrame: decode) {
                if self.generation == token { self.stillWarm = nil }
                return
            }
            guard self.generation == token, let extractor = self.stillExtractor() else { return }
            await extractor.prewarm()
            if decode, let target, self.generation == token, self.stillWorker == nil,
               let image = await extractor.thumbnail(at: target, maxWidth: 448), self.generation == token,
               let still = await Self.encodeStillOffMain(image: image, position: target, range: nil),
               self.generation == token {
                self.stillCache.insert(still, fallbackSeconds: target)
                self.emitStillResult(request: nil, still)
            }
            if self.generation == token { self.stillWarm = nil }
        }
    }

    private func handleThumbnail(request: Int, at seconds: Double) {
        let started = ProcessInfo.processInfo.systemUptime
        if let previewer = keyframePreviewer {
            Task { await previewer.noteHover() }
        }
        if let cached = stillCache.get(at: seconds) {
            stillWanted = nil
            if let previewer = keyframePreviewer {
                Task { await previewer.noteCachedHit(at: seconds) }
            }
            trace("cache-hit at=\(Int(seconds))", since: started)
            emitStillResult(request: request, cached)
            return
        }
        stillWanted = (request, seconds)
        let token = generation
        // Prefer zero-network resident media when already buffered in AetherEngine.
        if engine.residentRanges.contains(where: { $0.contains(seconds) }) {
            Task { [weak self] in
                guard let self, self.generation == token else { return }
                let resident = await self.engine.scrubPreviewFrame(
                    atSeconds: seconds, refined: false, maxWidth: 448, isCancelled: { false }
                )
                guard self.generation == token else { return }
                if let frame = resident,
                   let encoded = await Self.encodeStillOffMain(
                       image: frame.image, position: frame.actualSeconds, range: frame.validRange
                   ), self.generation == token {
                    self.stillCache.insert(encoded, fallbackSeconds: seconds)
                    if frame.validRange?.contains(seconds) != false {
                        if self.stillWanted?.request == request {
                            self.stillWanted = nil
                            self.emitStillResult(request: request, encoded)
                        } else {
                            self.emitStillResult(request: nil, encoded)
                        }
                        return
                    }
                    self.emitStillResult(request: nil, encoded)
                }
                guard self.stillWanted?.request == request else { return }
                self.dispatchIndexedOrFallback(request: request, seconds: seconds)
            }
            return
        }
        dispatchIndexedOrFallback(request: request, seconds: seconds)
    }

    private func dispatchIndexedOrFallback(request: Int, seconds: Double) {
        if loaded, !engine.scrubPreviewDrawsInView, let previewer = ensureKeyframePreviewer() {
            let token = generation
            Task { [weak self] in
                let handled = await previewer.request(id: request, seconds: seconds)
                guard !handled else { return }
                await MainActor.run { [weak self] in
                    guard let self, self.generation == token, self.stillWanted?.request == request else { return }
                    self.runFallbackStills()
                }
            }
            return
        }
        runFallbackStills()
    }

    /// Fallback worker for resident segments and unindexed containers.
    /// Newest hover wins, and completed work is cached and shown while moving.
    private func runFallbackStills() {
        guard stillWorker == nil else { return }
        let token = generation
        stillWorker = Task { [weak self] in
            while true {
                guard let self, self.generation == token else { return }
                guard let want = self.stillWanted else { self.stillWorker = nil; return }
                if let cached = self.stillCache.get(at: want.at) {
                    if self.stillWanted?.request == want.request {
                        self.stillWanted = nil
                        self.emitStillResult(request: want.request, cached)
                    }
                    continue
                }
                let still = await self.fallbackStill(at: want.at)
                guard self.generation == token else { return }
                if let still {
                    self.stillCache.insert(still, fallbackSeconds: want.at)
                }
                if self.stillWanted?.request == want.request {
                    self.stillWanted = nil
                    self.emitStillResult(request: want.request, still)
                } else if let still {
                    self.emitStillResult(request: nil, still)
                }
            }
        }
    }

    private static let trace = ProcessInfo.processInfo.environment["NAVIGATOR_PREVIEW_TRACE"] == "1"
    private func trace(_ text: @autoclosure () -> String, since start: Double) {
        guard Self.trace else { return }
        let ms = Int((ProcessInfo.processInfo.systemUptime - start) * 1000)
        FileHandle.standardError.write(Data("PREVIEW_TRACE \(text()) \(ms)ms\n".utf8))
    }

    private nonisolated static func encodeStillOffMain(
        image: CGImage,
        position: Double,
        range: Range<Double>?
    ) async -> StillResult? {
        await Task.detached(priority: .userInitiated) {
            guard let jpeg = StillImageEncoder.jpeg(from: image, quality: 0.72) else { return nil }
            // Align position to range.lowerBound when an interval is known so
            // frontend range caching accepts the interval.
            let pos = range?.lowerBound ?? position
            return StillResult(position: pos, range: range, jpeg: jpeg)
        }.value
    }

    private func fallbackStill(at seconds: Double) async -> StillResult? {
        let started = ProcessInfo.processInfo.systemUptime
        defer { trace("fallback total at=\(Int(seconds))", since: started) }
        // Resident media first: exact segment times, no second connection.
        let resident = await engine.scrubPreviewFrame(atSeconds: seconds, refined: false, maxWidth: 448, isCancelled: { false })
        trace("resident at=\(Int(seconds)) hit=\(resident != nil) range=\(String(describing: resident?.validRange))", since: started)
        if let frame = resident {
            let range: Range<Double>? = frame.validRange
            if let encoded = await Self.encodeStillOffMain(image: frame.image, position: frame.actualSeconds, range: range) {
                if range?.contains(seconds) != false { return encoded }
                // A still-ladder rung from another segment. Cache and show it while the target decodes.
                stillCache.insert(encoded)
                emitStillResult(request: nil, encoded)
            }
        }
        // Dolby Vision without a base layer needs the compositor. Report time only.
        guard loaded, !engine.scrubPreviewDrawsInView, let extractor = stillExtractor() else { return nil }
        let yielded = ProcessInfo.processInfo.systemUptime
        await yieldToPlayback()
        trace("yield at=\(Int(seconds)) phase=\(String(describing: engine.playbackPhase))", since: yielded)
        let duration = engine.duration
        let read = duration.isFinite && duration > 60 ? min(seconds, duration - 12) : seconds
        guard let image = await extractor.thumbnail(at: read, maxWidth: 448) else { return nil }
        return await Self.encodeStillOffMain(image: image, position: seconds, range: nil)
    }

    /// Briefly defer source reads while playback starts or refills after a seek.
    private func yieldToPlayback() async {
        for _ in 0..<10 {
            switch engine.playbackPhase {
            case .loading, .rebuffering, .stalled: try? await Task.sleep(for: .milliseconds(100))
            default: return
            }
        }
    }

    private func emitStillResult(request: Int?, _ still: StillResult?) {
        var result: [String: Any] = ["position": NSNull(), "src": NSNull()]
        if let request { result["request"] = request }
        if let still {
            result["position"] = still.position
            result["src"] = still.dataURL
            if let range = still.range { result["range"] = ["start": range.lowerBound, "end": range.upperBound] }
        } else if request == nil {
            return
        }
        emit(request == nil ? "thumbnail-frame" : "thumbnail", result)
    }

    private func applyVolume() { engine.volume = Float(muted ? 0 : volume) }

    private func publishMetadata() {
        func track(_ track: TrackInfo, type: String, selected: Int?) -> [String: Any] {
            ["id": track.id, "type": type, "title": track.name, "lang": track.language as Any,
             "codec": track.codec, "selected": track.id == selected, "forced": track.isForced]
        }
        var tracks = engine.audioTracks.map { track($0, type: "audio", selected: engine.activeAudioTrackIndex) }
        tracks += engine.subtitleTracks.map { track($0, type: "sub", selected: engine.activeSubtitleTrackIndex) }
        if let codec = engine.sourceVideoCodecName {
            tracks.append(["id": 0, "type": "video", "codec": codec, "selected": true])
        }
        let payload = ["tracks": tracks]
        if let bytes = encoded(payload), bytes != lastTracks {
            lastTracks = bytes
            emit("tracks", payload)
        }
        let chapters = engine.mediaChapters.map { ["time": $0.startSeconds, "title": $0.name] as [String: Any] }
        let chapterPayload = ["chapters": chapters]
        if let bytes = encoded(chapterPayload), bytes != lastChapters {
            lastChapters = bytes
            emit("chapters", chapterPayload)
        }
    }

    private func tick(force: Bool = false, allowReady: Bool = true) {
        guard session != nil else { return }
        if case .error = engine.state { failure(); return }
        if case .ended = engine.state {
            emit("ended")
            timer?.invalidate()
            timer = nil
            clearBitmap()
            return
        }
        guard loaded else { return }
        renderSubtitles()
        let now = Date()
        if force || now.timeIntervalSince(lastStateAt) >= 0.24 {
            lastStateAt = now
            publishMetadata()
            if engine.currentTime.isFinite && engine.currentTime >= 0 { lastClock = engine.currentTime }
            let phase = engine.playbackPhase
            let buffering: Bool
            switch phase {
            case .loading, .rebuffering, .stalled: buffering = true
            default: buffering = false
            }
            var state: [String: Any] = [
                "position": lastClock, "duration": finite(engine.duration),
                "paused": desiredPaused, "volume": volume, "muted": muted, "rate": rate,
                "audioDelay": engine.audioDelaySeconds, "buffering": buffering, "seeking": engine.isSeeking, "buffered": finite(engine.bufferedPosition),
                "bufferedRanges": engine.residentRanges.map { ["start": finite($0.lowerBound), "end": finite($0.upperBound)] },
                "width": engine.sourceVideoWidth, "height": engine.sourceVideoHeight,
                "engine": "aether", "engineVersion": AetherEngine.version,
                "route": String(describing: engine.videoRoute), "hdr": colorLabel(engine.videoFormat),
                "sourceHdr": colorLabel(engine.sourceVideoFormat)
            ]
            if let decoder = engine.activeVideoDecoder { state["videoDecoder"] = decoder }
            if let decoder = engine.activeAudioDecoder { state["audioDecoder"] = decoder }
            if let count = engine.diagnostics.liveTelemetry?.droppedFrameCount { state["droppedFrames"] = count }
            if let fps = engine.diagnostics.liveTelemetry?.observedFps, fps.isFinite { state["observedFps"] = fps }
            if let bytes = encoded(state), bytes != lastState {
                lastState = bytes
                emit("state", ["state": state])
            }
            // The preview grid fetches only while playback has room.
            if let previewer = keyframePreviewer {
                let (position, ahead) = (lastClock, engine.bufferedPosition - engine.currentTime)
                Task { await previewer.playback(position: position, ahead: ahead, stalled: buffering) }
            }
        }
        if allowReady, !ready, engine.hasFirstFrameReadyForDisplay, !engine.isBuffering, engine.playbackPhase != .loading {
            ready = true
            emit("ready")
            // Open the still decoder and decode one keyframe now, so the first
            // hover does not pay for the connection, probe and decoder start.
            warmStills(decode: true)
        }
    }

    private func failure() {
        guard session != nil else { return }
        var fields: [String: Any] = ["message": "AetherEngine could not play this stream.", "position": lastClock]
        // Never classify a failure by localized error text or expose a signed
        // URL in the diagnostics. The engine supplies a stable error kind.
        if let info = engine.errorInfo { fields["errorKind"] = String(describing: info.kind) }
        emit("error", fields)
        stop()
    }

    private func renderSubtitles() {
        let time = engine.sourceTime - subtitleDelay
        let active = engine.sourceTimeFollowsPicture ? engine.subtitleCues.filter { $0.startTime <= time && time < $0.endTime } : []
        let text = active.compactMap { cue -> String? in
            switch cue.body {
            case .text(let value): return value
            case .richText(let runs): return runs.map(\.text).joined()
            case .image: return nil
            }
        }.joined(separator: "\n")
        if text != subtitleText {
            subtitleText = text
            emit("subtitle", ["text": text])
        }
        let ids = active.compactMap { cue -> String? in
            if case .image = cue.body { return String(describing: cue.id) }
            return nil
        }
        if ids == bitmapIDs, bitmapBounds == bitmapOverlay.bounds { return }
        clearBitmap()
        bitmapIDs = ids
        bitmapBounds = bitmapOverlay.bounds
        for cue in active {
            guard case .image(let image) = cue.body else { continue }
            let bounds = bitmapOverlay.bounds
            let size = engine.softwareDisplaySize ?? CGSize(
                width: CGFloat(engine.sourceVideoWidth) * CGFloat(engine.sourceVideoPixelAspectRatio),
                height: CGFloat(engine.sourceVideoHeight))
            var picture = bounds
            if let videoRect = engine.nativePlayerLayer?.videoRect, !videoRect.isEmpty {
                picture = videoRect
            } else if size.width > 0, size.height > 0, engine.videoGravity != .resize {
                let sx = bounds.width / size.width, sy = bounds.height / size.height
                let scale = engine.videoGravity == .resizeAspectFill ? max(sx, sy) : min(sx, sy)
                picture = CGRect(x: (bounds.width - size.width * scale) / 2,
                                 y: (bounds.height - size.height * scale) / 2,
                                 width: size.width * scale, height: size.height * scale)
            }
            // SubtitleImage.position is a normalized top-left rect, not pixels.
            let rect = image.position
            let layer = CALayer()
            layer.contents = image.cgImage
            layer.contentsGravity = .resize
            layer.frame = CGRect(x: picture.minX + rect.minX * picture.width,
                                 y: picture.minY + (1 - rect.maxY) * picture.height,
                                 width: rect.width * picture.width, height: rect.height * picture.height)
            bitmapOverlay.layer?.addSublayer(layer)
        }
    }

    private func clearBitmap() {
        bitmapIDs = []
        bitmapOverlay.layer?.sublayers = nil
    }

    private func emit(_ type: String, _ fields: [String: Any] = [:]) {
        guard let session else { return }
        var message = fields
        message["type"] = type
        message["session"] = session
        send(message)
    }

    /// Sends one event. Events without a session (a prewarm result) are for
    /// diagnostics; the shell forwards only the active session's events.
    private func send(_ message: [String: Any]) {
        guard let data = encoded(message) else { return }
        data.withUnsafeBytes { callback(context, $0.bindMemory(to: UInt8.self).baseAddress, data.count) }
    }

    private func encoded(_ value: [String: Any]) -> Data? {
        try? JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
    }

    private func colorLabel(_ value: VideoFormat) -> String {
        switch value {
        case .sdr: "SDR"
        case .hdr10: "HDR10"
        case .hdr10Plus: "HDR10+"
        case .dolbyVision: "Dolby Vision"
        case .hlg: "HLG"
        @unknown default: String(describing: value)
        }
    }

    private func finite(_ value: Double) -> Double { value.isFinite ? max(0, value) : 0 }
}

// The C ABI is synchronous and only called from Tao's AppKit event thread.
// Isolation belongs on the entry point itself; C callers cannot hop actors.
// Public visibility retains the exported C symbols in optimized dylibs.
@MainActor
@_cdecl("navigator_aether_create")
public func create(_ parent: UnsafeMutableRawPointer?, _ callback: EventCallback, _ context: UnsafeMutableRawPointer?) -> UnsafeMutableRawPointer? {
    precondition(Thread.isMainThread)
    guard let parent else { return nil }
    let view = Unmanaged<NSView>.fromOpaque(parent).takeUnretainedValue()
    guard let bridge = try? PlaybackBridge(parent: view, callback: callback, context: context) else { return nil }
    return Unmanaged.passRetained(bridge).toOpaque()
}

@MainActor
@_cdecl("navigator_aether_command")
public func command(_ handle: UnsafeMutableRawPointer?, _ bytes: UnsafePointer<UInt8>?, _ count: Int) {
    precondition(Thread.isMainThread)
    guard let handle, let bytes, count > 0, count <= 131072 else { return }
    Unmanaged<PlaybackBridge>.fromOpaque(handle).takeUnretainedValue().command(Data(bytes: bytes, count: count))
}

@MainActor
@_cdecl("navigator_aether_destroy")
public func destroy(_ handle: UnsafeMutableRawPointer?) {
    precondition(Thread.isMainThread)
    guard let handle else { return }
    Unmanaged<PlaybackBridge>.fromOpaque(handle).takeRetainedValue().close()
}
