import AppKit
import Foundation
import Testing
@testable import NavigatorAetherBridge

@Suite(.serialized)
@MainActor
struct BridgeTests {
    @Test func bridgeLifecycle() throws {
        let parent = NSView(frame: NSRect(x: 0, y: 0, width: 320, height: 180))
        let callback: EventCallback = { _, _, _ in }
        let pointer = Unmanaged.passUnretained(parent).toOpaque()
        let handle = try #require(create(pointer, callback, nil))
        #expect(parent.subviews.count == 1)
        #expect(parent.subviews[0].isHidden)
        destroy(handle)
        #expect(parent.subviews.isEmpty)
    }

    @Test func previewGridStartsNearThePlayhead() {
        // A two-hour title with a keyframe every 5 seconds.
        let duration: UInt64 = 7_200_000
        let at = { (ms: UInt64) in Int(min(ms, duration - 1) / 5_000) }
        let order = KeyframePreviewer.gridOrder(durationMs: duration, playheadMs: 1_800_000, at: at)
        let seconds = order.map { $0 * 5 }
        #expect(Array(seconds.prefix(5)) == [1800, 1810, 1790, 1820, 1780])
        #expect(seconds.prefix(25).allSatisfy { abs($0 - 1800) <= 120 })
        #expect(seconds[25..<48].allSatisfy { $0 % 300 == 0 })
        #expect(Set(order).count == order.count)
        #expect(order.count <= 320)
        let sorted = seconds.sorted()
        #expect(zip(sorted, sorted.dropFirst()).allSatisfy { $1 - $0 <= 30 })
        #expect(Array(KeyframePreviewer.gridOrder(durationMs: duration, playheadMs: 0, at: at).prefix(3)) == [0, 2, 4])
    }

    @Test func stillCacheIntervalsAndBounds() {
        var cache = StillCache(maxEntries: 2, maxBytes: 10)
        let a = StillResult(position: 10.0, range: 10.0..<20.0, jpeg: Data([1, 2, 3, 4]))
        let b = StillResult(position: 20.0, range: 20.0..<30.0, jpeg: Data([5, 6, 7, 8]))
        cache.insert(a)
        cache.insert(b)
        // Intra-GOP hit promotes `a` to MRU.
        #expect(cache.get(at: 14.5)?.position == 10.0)
        #expect(cache.get(at: 20.0)?.position == 20.0)
        #expect(cache.get(at: 14.5)?.position == 10.0)
        // Inserting `c` evicts LRU `b`.
        let c = StillResult(position: 30.0, range: 30.0..<40.0, jpeg: Data([9, 10, 11, 12]))
        cache.insert(c)
        #expect(cache.get(at: 25.0) == nil)
        #expect(cache.get(at: 12.0)?.position == 10.0)
        #expect(cache.get(at: 35.0)?.position == 30.0)
        // Fallback stills without a range key on whole-second buckets.
        let unindexed = StillResult(position: 50.4, range: nil, jpeg: Data([1, 2]))
        cache.insert(unindexed, fallbackSeconds: 50.4)
        #expect(cache.get(at: 50.9)?.position == 50.4)
        #expect(cache.get(at: 51.0) == nil)
    }

    @MainActor
    private final class Events {
        var messages: [[String: Any]] = []
        /// Arrival time of each message, by its index in `messages`.
        var arrivals: [TimeInterval] = []
        var thumbnailArrivals: [Int: TimeInterval] = [:]
        let callback: EventCallback = { context, bytes, count in
            guard let context, let bytes else { return }
            let address = UInt(bitPattern: context)
            let data = Data(bytes: bytes, count: count)
            MainActor.assumeIsolated {
                guard let pointer = UnsafeMutableRawPointer(bitPattern: address),
                      let value = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
                let events = Unmanaged<Events>.fromOpaque(pointer).takeUnretainedValue()
                if value["type"] as? String == "thumbnail", let request = value["request"] as? Int {
                    events.thumbnailArrivals[request] = ProcessInfo.processInfo.systemUptime
                }
                events.messages.append(value)
                events.arrivals.append(ProcessInfo.processInfo.systemUptime)
            }
        }
        var state: [String: Any] { messages.last(where: { $0["type"] as? String == "state" })?["state"] as? [String: Any] ?? [:] }
        func waitFor(_ predicate: () -> Bool, seconds: Double = 30) async throws {
            let deadline = Date().addingTimeInterval(seconds)
            while !predicate(), Date() < deadline {
                try await Task.sleep(for: .milliseconds(100))
            }
            #expect(predicate(), "Timed out; last state: \(self.state)")
        }
        func has(_ type: String) -> Bool { messages.contains { $0["type"] as? String == type } }
    }

    @Test func remoteMediaLifecycle() async throws {
        // CI owns this deterministic HTTP range origin and media fixture.
        guard let url = ProcessInfo.processInfo.environment["NAVIGATOR_AETHER_FIXTURE"] else { return }
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 180), styleMask: [.titled], backing: .buffered, defer: false)
        let parent = try #require(window.contentView)
        let events = Events()
        let bridge = try PlaybackBridge(parent: parent, callback: events.callback, context: Unmanaged.passUnretained(events).toOpaque())
        defer { bridge.close(); window.orderOut(nil) }
        window.orderFront(nil)
        func send(_ type: String, _ fields: [String: Any] = [:]) throws {
            var value = fields
            value["type"] = type
            value["session"] = "fixture"
            bridge.command(try JSONSerialization.data(withJSONObject: value))
        }
        try send("load", ["url": url, "startPosition": 2, "audioLanguage": "eng"])
        try await events.waitFor({ events.has("loaded") || events.has("error") })
        try #require(!events.has("error"))
        try await events.waitFor({ (events.state["position"] as? Double ?? 0) > 2.1 })
        try await events.waitFor({ events.has("ready") })
        #expect(events.state["engine"] as? String == "aether")
        #expect(events.state["route"] as? String == "loopback")
        #expect(events.state["videoDecoder"] as? String != nil)
        #expect(events.state["width"] as? Int == 320)
        #expect(events.state["duration"] as? Double ?? 0 >= 10)

        let tracks = try #require(events.messages.last(where: { $0["type"] as? String == "tracks" })?["tracks"] as? [[String: Any]])
        let audio = tracks.filter { $0["type"] as? String == "audio" }
        let subtitles = tracks.filter { $0["type"] as? String == "sub" }
        #expect(audio.count == 2)
        #expect(subtitles.count == 1)
        let other = try #require(audio.first(where: { $0["selected"] as? Bool != true })?["id"] as? Int)
        try send("track", ["kind": "audio", "id": String(other)])
        try await events.waitFor({
            let latest = events.messages.last(where: { $0["type"] as? String == "tracks" })?["tracks"] as? [[String: Any]]
            return latest?.contains { $0["type"] as? String == "audio" && $0["id"] as? Int == other && $0["selected"] as? Bool == true } == true
        })
        let subtitle = try #require(subtitles.first?["id"] as? Int)
        try send("track", ["kind": "subtitle", "id": String(subtitle)])
        try send("pause")
        try await events.waitFor({ events.state["paused"] as? Bool == true })
        try send("seek", ["position": 6.0])
        try await events.waitFor({
            abs((events.state["position"] as? Double ?? 0) - 6) < 0.5 && events.state["seeking"] as? Bool == false
        })
        try await events.waitFor({
            events.messages.contains { $0["type"] as? String == "subtitle" && ($0["text"] as? String)?.contains("Navigator playback fixture") == true }
        }, seconds: 15)
        try send("volume", ["volume": 0.4])
        try send("muted", ["muted": true])
        try send("rate", ["rate": 1.5])
        #expect(events.state["muted"] as? Bool == true)
        #expect(events.state["rate"] as? Double == 1.5)
        // Aether's timestamped scrub API returns nil while the requested
        // segment is still being produced. Wait for actual resident media;
        // a nil reply is time-only, never a successful preview.
        try await events.waitFor({
            let ranges = events.state["bufferedRanges"] as? [[String: Double]] ?? []
            return ranges.contains { ($0["start"] ?? .infinity) <= 6 && ($0["end"] ?? 0) > 6 }
        })
        var preview: String?
        for request in 1...12 {
            try send("thumbnail", ["request": request, "position": 6.0])
            try await events.waitFor({
                events.messages.contains { $0["type"] as? String == "thumbnail" && $0["request"] as? Int == request }
            }, seconds: 3)
            let answer = events.messages.last(where: { $0["type"] as? String == "thumbnail" && $0["request"] as? Int == request })
            if let image = answer?["src"] as? String, image.hasPrefix("data:image/jpeg;base64,") {
                preview = image
                break
            }
            try await Task.sleep(for: .milliseconds(250))
        }
        #expect(preview != nil, "A retained segment must eventually produce a real JPEG preview")
        try send("play")
        try await events.waitFor({ (events.state["position"] as? Double ?? 0) > 6.2 })
        let beforeDelay = events.state["position"] as? Double ?? 6.2
        try send("audio-delay", ["seconds": 0.1])
        try await events.waitFor({ abs((events.state["audioDelay"] as? Double ?? 0) - 0.1) < 0.001 })
        try await events.waitFor({ (events.state["position"] as? Double ?? 0) > beforeDelay + 0.2 })
        try send("stop")
        #expect(parent.subviews.first?.isHidden == true)
        print("Aether playback fixture diagnostics: \(events.state)")
    }

    @Test func nativeHDRAndSoftwareRoutes() async throws {
        guard let source = ProcessInfo.processInfo.environment["NAVIGATOR_AETHER_FIXTURE"],
              let base = URL(string: source)?.deletingLastPathComponent() else { return }
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 180), styleMask: [.titled], backing: .buffered, defer: false)
        let parent = try #require(window.contentView)
        let events = Events()
        let bridge = try PlaybackBridge(parent: parent, callback: events.callback, context: Unmanaged.passUnretained(events).toOpaque())
        defer { bridge.close(); window.orderOut(nil) }
        window.orderFront(nil)

        for (file, route, sourceHDR) in [("fixture-hdr.mkv", "loopback", "HDR10"), ("fixture-vp9.mkv", "software", "SDR")] {
            events.messages.removeAll()
            let url = base.appendingPathComponent(file).absoluteString
            bridge.command(try JSONSerialization.data(withJSONObject: ["type": "load", "session": file, "url": url]))
            try await events.waitFor({ events.has("loaded") || events.has("error") })
            try #require(!events.has("error"))
            try await events.waitFor({ events.has("ready") && (events.state["position"] as? Double ?? 0) > 0.1 })
            #expect(events.state["route"] as? String == route)
            #expect(events.state["sourceHdr"] as? String == sourceHDR)
            #expect(events.state["videoDecoder"] as? String != nil)
            #expect(events.state["width"] as? Int == 320)
            print("Aether format fixture: \(file), diagnostics: \(events.state)")
            bridge.command(try JSONSerialization.data(withJSONObject: ["type": "stop", "session": file]))
        }
    }

    @Test func previewsOutsideRetainedMedia() async throws {
        guard let source = ProcessInfo.processInfo.environment["NAVIGATOR_AETHER_FIXTURE"],
              let base = URL(string: source)?.deletingLastPathComponent() else { return }
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 180), styleMask: [.titled], backing: .buffered, defer: false)
        let parent = try #require(window.contentView)
        let events = Events()
        let bridge = try PlaybackBridge(parent: parent, callback: events.callback, context: Unmanaged.passUnretained(events).toOpaque())
        defer { bridge.close(); window.orderOut(nil) }
        window.orderFront(nil)
        func send(_ type: String, _ fields: [String: Any] = [:]) throws {
            var value = fields
            value["type"] = type
            value["session"] = "long-fixture"
            bridge.command(try JSONSerialization.data(withJSONObject: value))
        }
        try send("load", ["url": base.appendingPathComponent("fixture-long.mkv").absoluteString, "startPosition": 2.0])
        try await events.waitFor({ events.has("ready") || events.has("error") })
        try #require(!events.has("error"))
        try await events.waitFor({ (events.state["position"] as? Double ?? 0) > 2.1 })
        try await events.waitFor({ (events.state["buffered"] as? Double ?? 0) > 15 })
        // Allow the session-coupled extractor to observe a healthy playback buffer.
        try await Task.sleep(for: .seconds(4))
        try send("pause")
        try await events.waitFor({ events.state["paused"] as? Bool == true })
        let clock = try #require(events.state["position"] as? Double)
        let chapters = try #require(events.messages.last(where: { $0["type"] as? String == "chapters" })?["chapters"] as? [[String: Any]])
        let chapter = try #require(chapters.first(where: { $0["title"] as? String == "Later chapter" })?["time"] as? Double)
        #expect(abs(chapter - 120) < 0.1)

        // Both the hover scrubber and the drawer ask for thumbnails through
        // this command. These positions are well past retained playback media.
        for (request, target) in [(1, 147.0), (2, chapter + 1)] {
            let ranges = events.state["bufferedRanges"] as? [[String: Double]] ?? []
            try #require(!ranges.contains { ($0["start"] ?? .infinity) <= target && ($0["end"] ?? 0) > target })
            let started = Date()
            try send("thumbnail", ["request": request, "position": target])
            try await events.waitFor({ events.messages.contains { $0["type"] as? String == "thumbnail" && $0["request"] as? Int == request } }, seconds: 6)
            let reply = try #require(events.messages.last(where: { $0["type"] as? String == "thumbnail" && $0["request"] as? Int == request }))
            let jpeg = try #require(reply["src"] as? String)
            let prefix = "data:image/jpeg;base64,"
            try #require(jpeg.hasPrefix(prefix))
            let bytes = try #require(Data(base64Encoded: String(jpeg.dropFirst(prefix.count))))
            let decoded = try #require(NSBitmapImageRep(data: bytes))
            #expect(decoded.pixelsWide > 0 && decoded.pixelsWide <= 448)
            let actualPos = try #require(reply["position"] as? Double)
            if let range = reply["range"] as? [String: Double],
               let start = range["start"], let end = range["end"] {
                #expect(abs(actualPos - start) < 0.001)
                #expect(start <= target && target < end)
            } else {
                #expect(abs(actualPos - target) < 0.1)
            }
            #expect(abs((events.state["position"] as? Double ?? -1) - clock) < 0.5)
            #expect(events.state["paused"] as? Bool == true)
            print("Aether distant preview: target=\(target), JPEG=\(bytes.count) bytes, elapsed=\(Date().timeIntervalSince(started))s")
        }
        try send("thumbnail", ["request": 3, "position": 155.0])
        try send("thumbnail", ["request": 4, "position": NSNull()])
        try await Task.sleep(for: .milliseconds(300))
        #expect(!events.messages.contains { $0["type"] as? String == "thumbnail" && $0["request"] as? Int == 3 })
        try send("stop")
    }

    /// Real hover patterns against a remote-like origin. The same scenarios run
    /// on the libmpv path in player.rs. Rows go to the step summary; with
    /// NAVIGATOR_PREVIEW_STRICT=1 every final hover must show a picture quickly.
    @Test func previewLatency() async throws {
        guard let source = ProcessInfo.processInfo.environment["NAVIGATOR_PREVIEW_LATENCY_FIXTURE"],
              let url = URL(string: source) else { return }
        let strict = ProcessInfo.processInfo.environment["NAVIGATOR_PREVIEW_STRICT"] == "1"
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 640, height: 360), styleMask: [.titled], backing: .buffered, defer: false)
        let parent = try #require(window.contentView)
        let events = Events()
        let bridge = try PlaybackBridge(parent: parent, callback: events.callback, context: Unmanaged.passUnretained(events).toOpaque())
        defer { bridge.close(); window.orderOut(nil) }
        window.orderFront(nil)
        func send(_ type: String, _ fields: [String: Any] = [:]) throws {
            var value = fields
            value["type"] = type
            value["session"] = "latency"
            bridge.command(try JSONSerialization.data(withJSONObject: value))
        }
        var request = 0
        func row(_ scenario: String, _ fields: [String: Any]) throws {
            var value = fields
            let profile = ProcessInfo.processInfo.environment["NAVIGATOR_PREVIEW_PROFILE"] ?? ""
            value["engine"] = profile.isEmpty ? "aether" : "aether/\(profile)"
            value["scenario"] = scenario
            let data = try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
            print("PREVIEW_LATENCY \(String(decoding: data, as: UTF8.self))")
        }
        func reply(_ id: Int) -> [String: Any]? {
            events.messages.last { $0["type"] as? String == "thumbnail" && $0["request"] as? Int == id }
        }
        /// Sends one hover and waits as the frontend does, for at most six seconds.
        func hover(_ position: Double) async throws -> (ms: Double, image: Bool) {
            request += 1
            let id = request
            let started = ProcessInfo.processInfo.systemUptime
            try send("thumbnail", ["request": id, "position": position])
            try await events.waitFor({ reply(id) != nil }, seconds: 6)
            let ms = ((events.thumbnailArrivals[id] ?? ProcessInfo.processInfo.systemUptime) - started) * 1000
            return (ms, (reply(id)?["src"] as? String)?.hasPrefix("data:image/jpeg;base64,") == true)
        }
        var failures: [String] = []
        func check(_ scenario: String, _ result: (ms: Double, image: Bool), under limit: Double) {
            if !result.image || result.ms > limit {
                failures.append("\(scenario): image=\(result.image) ms=\(Int(result.ms)) limit=\(Int(limit))")
            }
        }

        try send("load", ["url": url.absoluteString, "startPosition": 30.0])
        try await events.waitFor({ events.has("ready") || events.has("error") }, seconds: 60)
        try #require(!events.has("error"))
        try row("ready", ["route": events.state["route"] ?? NSNull(), "decoder": events.state["videoDecoder"] ?? NSNull()])
        // A person reaches the seek bar a moment after the picture appears.
        try await Task.sleep(for: .seconds(2))

        let first = try await hover(200)
        try row("first-hover", ["ms": first.ms, "image": first.image])
        check("first-hover", first, under: 1500)
        // Same 5-second keyframe interval as 200 s: must hit the native cache instantly.
        let intraGop = try await hover(204)
        try row("cached-intra-gop", ["ms": intraGop.ms, "image": intraGop.image])
        check("cached-intra-gop", intraGop, under: 50)
        var later: [Double] = []
        for target in [240.0, 90, 300, 150, 270, 120] {
            let result = try await hover(target)
            later.append(result.ms)
            try row("later-hover", ["ms": result.ms, "image": result.image, "target": target])
            check("later-hover \(target)", result, under: 1500)
        }

        // Jump: flick across one area, then scrub a far area at once. Reads
        // still in flight for the first area must not delay the second.
        // Five-second keyframes; every area here is new to this session.
        let jumpRounds: [(flick: [Double], scrub: [Double], area: Range<Double>)] = [
            ([155, 160, 165, 170, 175, 180, 185], [306, 308, 311, 313, 316, 318], 305..<320),
            ([205, 210, 215, 220, 225, 230, 235], [126, 128, 131, 133, 136, 138], 125..<140),
            ([245, 250, 255, 260, 265, 280, 285], [96, 98, 101, 103, 106, 108], 95..<110),
        ]
        var jumpFirsts: [Double] = []
        var jumpSettles: [Double] = []
        for (round, jump) in jumpRounds.enumerated() {
            for target in jump.flick {
                request += 1
                try send("thumbnail", ["request": request, "position": target])
                try await Task.sleep(for: .milliseconds(30))
            }
            let jumped = ProcessInfo.processInfo.systemUptime
            let jumpedAt = events.messages.count
            for target in jump.scrub {
                request += 1
                try send("thumbnail", ["request": request, "position": target])
                try await Task.sleep(for: .milliseconds(50))
            }
            let jumpLast = request
            let jumpStopped = ProcessInfo.processInfo.systemUptime
            try await events.waitFor({ reply(jumpLast) != nil }, seconds: 6)
            func newArea(_ index: Int) -> Bool {
                let message = events.messages[index]
                return ["thumbnail", "thumbnail-frame"].contains(message["type"] as? String ?? "")
                    && message["src"] is String && jump.area.contains(message["position"] as? Double ?? -1)
            }
            let jumpIndices = jumpedAt..<events.messages.count
            let firstNew = jumpIndices.first(where: newArea).map { (events.arrivals[$0] - jumped) * 1000 } ?? 6000
            let newDuringMotion = jumpIndices.filter { newArea($0) && events.arrivals[$0] <= jumpStopped }.count
            let jumpSettle = max(0, ((events.thumbnailArrivals[jumpLast] ?? ProcessInfo.processInfo.systemUptime) - jumpStopped) * 1000)
            let jumpImage = (reply(jumpLast)?["src"] as? String) != nil
            jumpFirsts.append(firstNew)
            jumpSettles.append(jumpSettle)
            try row("jump-scrub", ["round": round + 1, "firstMs": firstNew, "settleMs": jumpSettle, "image": jumpImage, "picturesInNewArea": newDuringMotion])
            check("jump-scrub \(round + 1) first picture", (firstNew, jumpImage), under: 1500)
            check("jump-scrub \(round + 1) settle", (jumpSettle, jumpImage), under: 1500)
            // A short pause before the next gesture, as a person makes.
            try await Task.sleep(for: .milliseconds(1500))
        }

        // Continuous motion: a request every 70 ms, as the pointer slides.
        let motionStart = events.messages.count
        for step in 0..<30 {
            request += 1
            try send("thumbnail", ["request": request, "position": 62.0 + Double(step) * 9.1])
            try await Task.sleep(for: .milliseconds(70))
        }
        let last = request
        let stopped = ProcessInfo.processInfo.systemUptime
        try await events.waitFor({ reply(last) != nil }, seconds: 6)
        let settle = ((events.thumbnailArrivals[last] ?? ProcessInfo.processInfo.systemUptime) - stopped) * 1000
        let shown = events.messages[motionStart...].filter {
            ["thumbnail", "thumbnail-frame"].contains($0["type"] as? String ?? "") && $0["src"] is String
        }.count
        let motionImage = (reply(last)?["src"] as? String) != nil
        try row("continuous-scrub", ["settleMs": settle, "image": motionImage, "picturesDuringMotion": shown])
        check("continuous-scrub", (settle, motionImage), under: 1500)
        if shown < 3 { failures.append("continuous-scrub: only \(shown) pictures during motion") }

        // Hover straight after a seek, while the new position buffers.
        try send("seek", ["position": 250.0])
        try await Task.sleep(for: .milliseconds(200))
        let afterSeek = try await hover(100)
        try row("after-seek", ["ms": afterSeek.ms, "image": afterSeek.image])
        check("after-seek", afterSeek, under: 2500)

        // Controls hide while watching. Then the pointer comes back.
        try await Task.sleep(for: .seconds(14))
        if ProcessInfo.processInfo.environment["NAVIGATOR_PREVIEW_WARM"] == "1" {
            try send("preview-warm")
            try await Task.sleep(for: .milliseconds(800))
        }
        let afterIdle = try await hover(180)
        try row("after-idle", ["ms": afterIdle.ms, "image": afterIdle.image])
        check("after-idle", afterIdle, under: 1500)
        let afterIdleUncached = try await hover(45)
        try row("after-idle-uncached", ["ms": afterIdleUncached.ms, "image": afterIdleUncached.image])
        check("after-idle-uncached", afterIdleUncached, under: 1500)

        // Fast scrub: one sweep across the title at the seek bar's 24 ms request
        // interval, each target more than three keyframes past the one before.
        // Fetches for passed targets must finish and show before the final
        // target does; a scrub that shows nothing until the pointer stops fails.
        // A reload gives fresh caches, so every picture here is a new fetch.
        let loads = events.messages.count
        try send("load", ["url": url.absoluteString, "startPosition": 30.0])
        try await events.waitFor({
            events.messages[loads...].contains { ["ready", "error"].contains($0["type"] as? String ?? "") }
        }, seconds: 60)
        try await Task.sleep(for: .seconds(2))
        func shownPosition(_ message: [String: Any]) -> Int? {
            guard ["thumbnail", "thumbnail-frame"].contains(message["type"] as? String ?? ""),
                  message["src"] is String, let at = message["position"] as? Double else { return nil }
            return Int((at * 1000).rounded())
        }
        let known = Set(events.messages[loads...].compactMap(shownPosition))
        let fastStart = events.messages.count
        for step in 0..<16 {
            request += 1
            try send("thumbnail", ["request": request, "position": 12 + Double(step) * 20])
            try await Task.sleep(for: .milliseconds(24))
        }
        let fastLast = request
        let fastStopped = ProcessInfo.processInfo.systemUptime
        try await events.waitFor({ reply(fastLast) != nil }, seconds: 6)
        let fastSettle = ((events.thumbnailArrivals[fastLast] ?? ProcessInfo.processInfo.systemUptime) - fastStopped) * 1000
        let fastImage = (reply(fastLast)?["src"] as? String) != nil
        let replyIndex = (fastStart..<events.messages.count).first {
            events.messages[$0]["type"] as? String == "thumbnail" && events.messages[$0]["request"] as? Int == fastLast
        } ?? events.messages.count
        let target = replyIndex < events.messages.count ? shownPosition(events.messages[replyIndex]) : nil
        let passed = Set((fastStart..<replyIndex).compactMap { shownPosition(events.messages[$0]) }
            .filter { !known.contains($0) && $0 != target })
        try row("fast-scrub", ["settleMs": fastSettle, "image": fastImage, "passedKeyframesShown": passed.count])
        check("fast-scrub", (fastSettle, fastImage), under: 1500)
        if passed.count < 6 { failures.append("fast-scrub: only \(passed.count) passed keyframes shown") }
        let median = later.sorted()[later.count / 2]
        try row("summary", ["firstMs": first.ms, "laterMedianMs": median,
                            "jumpFirstMedianMs": jumpFirsts.sorted()[jumpFirsts.count / 2],
                            "jumpSettleMedianMs": jumpSettles.sorted()[jumpSettles.count / 2], "failures": failures])
        try send("stop")
        if strict { #expect(failures.isEmpty, "\(failures)") }
    }

    @Test func thumbnailSpeedComparison() async throws {
        guard ProcessInfo.processInfo.environment["NAVIGATOR_THUMBNAIL_BENCHMARK"] == "1",
              let source = ProcessInfo.processInfo.environment["NAVIGATOR_AETHER_FIXTURE"],
              let base = URL(string: source)?.deletingLastPathComponent() else { return }
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 180), styleMask: [.titled], backing: .buffered, defer: false)
        let parent = try #require(window.contentView)
        let events = Events()
        let bridge = try PlaybackBridge(parent: parent, callback: events.callback, context: Unmanaged.passUnretained(events).toOpaque())
        defer { bridge.close(); window.orderOut(nil) }
        window.orderFront(nil)
        func send(_ type: String, _ fields: [String: Any] = [:]) throws {
            var value = fields
            value["type"] = type
            value["session"] = "benchmark"
            bridge.command(try JSONSerialization.data(withJSONObject: value))
        }
        try send("load", ["url": base.appendingPathComponent("fixture-long.mkv").absoluteString, "startPosition": 2.0])
        try await events.waitFor({ events.has("ready") || events.has("error") })
        try #require(!events.has("error"))
        try await events.waitFor({ (events.state["buffered"] as? Double ?? 0) > 15 })
        try await Task.sleep(for: .seconds(4))
        try send("pause")
        try await events.waitFor({ events.state["paused"] as? Bool == true })
        let clock = try #require(events.state["position"] as? Double)
        // Keep this sequence identical to the libmpv-path benchmark in player.rs.
        let targets: [(String, Double)] = [("first-distant", 147), ("distant", 121), ("resident", 8), ("resident", 12), ("resident", 16), ("resident", 20), ("distant", 83), ("distant", 103), ("distant", 129), ("distant", 155), ("distant", 167)]
        let samples = targets + targets.map { ("revisit", $0.1) }
        for (index, sample) in samples.enumerated() {
            let (group, target) = sample
            let request = index + 1
            let started = ProcessInfo.processInfo.systemUptime
            try send("thumbnail", ["request": request, "position": target])
            try await events.waitFor({ events.thumbnailArrivals[request] != nil }, seconds: 6)
            let arrival = try #require(events.thumbnailArrivals[request])
            let reply = try #require(events.messages.last(where: { $0["type"] as? String == "thumbnail" && $0["request"] as? Int == request }))
            let prefix = "data:image/jpeg;base64,"
            let decodeStart = ProcessInfo.processInfo.systemUptime
            let src = try #require(reply["src"] as? String)
            try #require(src.hasPrefix(prefix))
            let bytes = try #require(Data(base64Encoded: String(src.dropFirst(prefix.count))))
            let milliseconds = (arrival - started + ProcessInfo.processInfo.systemUptime - decodeStart) * 1000
            try #require(NSBitmapImageRep(data: bytes) != nil)
            let row: [String: Any] = ["engine": "aether", "group": group, "target": target, "ms": milliseconds, "bytes": bytes.count, "actual": reply["position"] ?? NSNull(), "path": reply["range"] == nil ? "extractor" : "retained-or-ladder"]
            let encoded = try JSONSerialization.data(withJSONObject: row, options: [.sortedKeys])
            print("THUMBNAIL_BENCHMARK \(String(decoding: encoded, as: UTF8.self))")
        }
        #expect(abs((events.state["position"] as? Double ?? -1) - clock) < 0.5)
        try send("stop")
    }

    /// Seconds buffered after the clock, read as `videoPreloadAllowed` reads the
    /// native handle: reported ranges replace the single buffered position.
    static func bufferedAhead(_ state: [String: Any]) -> Double {
        let position = state["position"] as? Double ?? 0
        var ranges = (state["bufferedRanges"] as? [[String: Double]])?.compactMap { range -> (Double, Double)? in
            guard let start = range["start"], let end = range["end"], end > max(0, start) else { return nil }
            return (max(0, start), end)
        } ?? [(0, max(position, state["buffered"] as? Double ?? 0))]
        ranges.sort { $0.0 < $1.0 }
        var merged: [(Double, Double)] = []
        for range in ranges {
            if let last = merged.last, last.1 >= range.0 { merged[merged.count - 1].1 = max(last.1, range.1) } else { merged.append(range) }
        }
        return merged.first { $0.0 <= position && $0.1 > position }.map { $0.1 - position } ?? 0
    }

    /// Time to the first picture from a slow origin, directly and through
    /// Navigator's real preload cache, plus the buffered-ahead seconds that the
    /// next-episode preload gate reads. CI sets the origin and the cache server.
    @Test func streamPreload() async throws {
        let environment = ProcessInfo.processInfo.environment
        guard let origin = environment["NAVIGATOR_STREAM_PRELOAD_ORIGIN"],
              let server = environment["NAVIGATOR_STREAM_PRELOAD_SERVER"] else { return }
        let profile = environment["NAVIGATOR_STREAM_PRELOAD_PROFILE"] ?? ""
        let rounds = Int(environment["NAVIGATOR_STREAM_PRELOAD_ROUNDS"] ?? "") ?? 3
        let bytes = Int(environment["NAVIGATOR_STREAM_PRELOAD_BYTES"] ?? "") ?? 8 * 1024 * 1024
        _ = NSApplication.shared
        var run = 0
        func row(_ scenario: String, _ fields: [String: Any]) throws {
            var value = fields
            value["engine"] = profile.isEmpty ? "aether" : "aether/\(profile)"
            value["scenario"] = scenario
            let data = try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
            print("STREAM_PRELOAD \(String(decoding: data, as: UTF8.self))")
        }
        func prepare(_ source: String) async throws -> (url: String?, ms: Double) {
            var components = try #require(URLComponents(string: server + "/prepare"))
            components.queryItems = [URLQueryItem(name: "url", value: source), URLQueryItem(name: "bytes", value: String(bytes))]
            let (data, _) = try await URLSession.shared.data(from: try #require(components.url))
            let reply = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            let ms = reply["ms"] as? Double ?? 0
            guard let token = reply["token"] as? String else { return (nil, ms) }
            return ("\(server)/preload?token=\(token)", ms)
        }
        /// Loads one URL in a fresh player, so no engine cache carries over.
        func play(_ url: String, start: Double, sampleSeconds: Int = 0, prewarm: Bool = false, warmDuring: String? = nil) async throws -> [String: Any] {
            let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 640, height: 360), styleMask: [.titled], backing: .buffered, defer: false)
            let parent = try #require(window.contentView)
            let events = Events()
            let bridge = try PlaybackBridge(parent: parent, callback: events.callback, context: Unmanaged.passUnretained(events).toOpaque())
            defer { bridge.close(); window.orderOut(nil) }
            window.orderFront(nil)
            let session = "preload-\(run)"
            // AetherEngine's own prewarm, as the app sends it before a load.
            var warm: [String: Any] = [:]
            if prewarm {
                let started = ProcessInfo.processInfo.systemUptime
                bridge.command(try JSONSerialization.data(withJSONObject: ["type": "prewarm", "url": url, "bytes": bytes] as [String: Any]))
                try await events.waitFor({ events.has("prewarm") }, seconds: 60)
                let reply = events.messages.last { $0["type"] as? String == "prewarm" } ?? [:]
                warm = ["prepared": reply["warm"] as? Bool ?? false, "prepareMs": (ProcessInfo.processInfo.systemUptime - started) * 1000,
                        "retainedBytes": reply["retainedBytes"] ?? NSNull(), "declined": reply["declined"] ?? NSNull()]
            }
            let began = ProcessInfo.processInfo.systemUptime
            bridge.command(try JSONSerialization.data(withJSONObject: ["type": "load", "session": session, "url": url, "startPosition": start] as [String: Any]))
            func first(_ match: ([String: Any]) -> Bool) -> Any {
                guard let index = events.messages.firstIndex(where: match) else { return NSNull() }
                return (events.arrivals[index] - began) * 1000
            }
            let moving: ([String: Any]) -> Bool = { message in
                message["type"] as? String == "state" && ((message["state"] as? [String: Any])?["position"] as? Double ?? 0) > start + 0.3
            }
            try await events.waitFor({ events.has("ready") || events.has("error") }, seconds: 60)
            try await events.waitFor({ events.has("error") || events.messages.contains(where: moving) }, seconds: 30)
            var result: [String: Any] = [
                "error": events.has("error"), "start": start,
                "loadedMs": first { $0["type"] as? String == "loaded" },
                "readyMs": first { $0["type"] as? String == "ready" },
                "playingMs": first(moving),
            ]
            result.merge(warm) { $1 }
            if sampleSeconds > 0 {
                var ahead: [Double] = []
                for second in 0..<sampleSeconds {
                    try await Task.sleep(for: .seconds(1))
                    ahead.append(Self.bufferedAhead(events.state))
                    // The next episode warms while this one plays, from the same origin.
                    if second == 4, let next = warmDuring {
                        bridge.command(try JSONSerialization.data(withJSONObject: ["type": "prewarm", "url": next, "bytes": bytes] as [String: Any]))
                    }
                }
                if warmDuring != nil {
                    let reply = events.messages.last { $0["type"] as? String == "prewarm" }
                    result["warmDuringPlayback"] = reply ?? NSNull()
                }
                result["ahead"] = ahead
                result["bufferedRanges"] = events.state["bufferedRanges"] ?? NSNull()
                result["buffered"] = events.state["buffered"] ?? NSNull()
                result["position"] = events.state["position"] ?? NSNull()
            }
            bridge.command(try JSONSerialization.data(withJSONObject: ["type": "stop", "session": session]))
            return result
        }
        for round in 1...rounds {
            for start in [0.0, 200.0] {
                let label = start > 0 ? "resume" : "start"
                run += 1
                var direct = try await play("\(origin)?run=\(run)", start: start)
                direct["round"] = round
                try row("direct-\(label)", direct)
                run += 1
                let prepared = try await prepare("\(origin)?run=\(run)")
                guard let url = prepared.url else {
                    try row("preload-\(label)", ["round": round, "prepared": false, "prepareMs": prepared.ms])
                    continue
                }
                var cached = try await play(url, start: start)
                cached["round"] = round
                cached["prepared"] = true
                cached["prepareMs"] = prepared.ms
                cached["bytes"] = bytes
                try row("preload-\(label)", cached)
                run += 1
                var warmed = try await play("\(origin)?run=\(run)", start: start, prewarm: true)
                warmed["round"] = round
                try row("prewarm-\(label)", warmed)
            }
        }
        // The next-episode preload starts only with 20 s buffered after the clock.
        run += 1
        let next = "\(origin)?run=\(run + 1)"
        try row("buffer-ahead", try await play("\(origin)?run=\(run)", start: 30, sampleSeconds: 25, warmDuring: next))
        // The prewarmed next episode, loaded after the current one stops.
        run += 1
        var following = try await play(next, start: 0)
        following["warmedDuringPlayback"] = true
        try row("next-after-prewarm", following)
    }
}
