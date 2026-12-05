// Preview A/B harness. CI copies this file into a release checkout's
// AetherEngine bridge tests, so the same scenarios run on every release.
// It is BridgeTests.previewLatency with its event recorder.
import AppKit
import Foundation
import Testing
@testable import NavigatorAetherBridge

@Suite(.serialized)
@MainActor
struct PreviewABTests {
    @MainActor
    final class Events {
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

    /// Real hover patterns against a remote-like origin. The same scenarios run
    /// on the libmpv path in player.rs. Rows go to the step summary; with
    /// NAVIGATOR_PREVIEW_STRICT=1 every final hover must show a picture quickly.
    @Test func previewAB() async throws {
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
        // Watch, pause, then hunt. A person watches for a while, pauses, and
        // then looks for a scene: near the playhead first, then farther away.
        // CI runners cannot play this 4K HEVC title in real time, so playback
        // never buffers ahead while it plays there; paused, the cache fills. A reload gives fresh caches, so only frames fetched
        // while watching are cached. "Useful" is the first picture within 20
        // seconds of the pointer, which the seek bar shows at once.
        let watchLoads = events.messages.count
        try send("load", ["url": url.absoluteString, "startPosition": 60.0])
        try await events.waitFor({
            events.messages[watchLoads...].contains { ["ready", "error"].contains($0["type"] as? String ?? "") }
        }, seconds: 60)
        let watchStart = events.messages.count
        let watchSeconds = 90
        try await Task.sleep(for: .seconds(20))
        try send("pause")
        try await Task.sleep(for: .seconds(watchSeconds - 20))
        func frameAt(_ index: Int) -> Double? {
            let message = events.messages[index]
            guard ["thumbnail", "thumbnail-frame"].contains(message["type"] as? String ?? ""), message["src"] is String else { return nil }
            return message["position"] as? Double
        }
        func stalls() -> Int {
            var count = 0
            var was = false
            for message in events.messages[watchStart...] where message["type"] as? String == "state" {
                let now = (message["state"] as? [String: Any])?["buffering"] as? Bool ?? false
                if now && !was { count += 1 }
                was = now
            }
            return count
        }
        let gridFrames = (watchStart..<events.messages.count).compactMap(frameAt).count
        let ahead = (events.state["buffered"] as? Double ?? 0) - (events.state["position"] as? Double ?? 0)
        try row("watched-grid", ["frames": gridFrames, "stalls": stalls(), "seconds": watchSeconds, "aheadAtEnd": ahead])
        var usefulAll: [Double] = []
        var exactAll: [Double] = []
        var instantCount = 0
        for target in [70.0, 100, 50, 130, 20, 190, 160, 5, 250, 110, 300, 40] {
            let before = events.messages.count
            func near(_ index: Int) -> Bool { frameAt(index).map { abs($0 - target) <= 20 } ?? false }
            let instant = (watchStart..<before).contains(where: near)
            request += 1
            let id = request
            let asked = ProcessInfo.processInfo.systemUptime
            try send("thumbnail", ["request": id, "position": target])
            try await events.waitFor({ reply(id) != nil }, seconds: 6)
            let exact = ((events.thumbnailArrivals[id] ?? ProcessInfo.processInfo.systemUptime) - asked) * 1000
            let image = (reply(id)?["src"] as? String) != nil
            let useful = instant ? 0 : (before..<events.messages.count).first(where: near).map { (events.arrivals[$0] - asked) * 1000 } ?? 6000
            if instant { instantCount += 1 }
            usefulAll.append(useful)
            exactAll.append(image ? exact : 6000)
            try row("watched-hover", ["target": target, "instant": instant, "usefulMs": useful, "exactMs": image ? exact : 6000, "image": image])
            // The person looks at the picture before moving on.
            try await Task.sleep(for: .milliseconds(400))
        }
        try row("watched-summary", ["instantShare": Double(instantCount) / 12, "usefulMedianMs": usefulAll.sorted()[6],
                                    "exactMedianMs": exactAll.sorted()[6], "gridFrames": gridFrames, "stalls": stalls()])
        // Slow local scrub: a person looks for one shot in a scene, moving one
        // keyframe every 300 ms through 50 seconds. Each frame on the way counts.
        let localStart = events.messages.count
        for step in 0..<10 {
            request += 1
            try send("thumbnail", ["request": request, "position": 272 + Double(step) * 5])
            try await Task.sleep(for: .milliseconds(300))
        }
        let localLast = request
        let localStopped = ProcessInfo.processInfo.systemUptime
        let localKeys = Set((localStart..<events.messages.count).compactMap(frameAt).filter { (270.0..<320).contains($0) })
        try await events.waitFor({ reply(localLast) != nil }, seconds: 6)
        let localSettle = max(0, ((events.thumbnailArrivals[localLast] ?? ProcessInfo.processInfo.systemUptime) - localStopped) * 1000)
        try row("local-scrub", ["keyframesShownWhileMoving": localKeys.count, "settleMs": localSettle, "image": (reply(localLast)?["src"] as? String) != nil])
        let median = later.sorted()[later.count / 2]
        try row("summary", ["firstMs": first.ms, "laterMedianMs": median,
                            "jumpFirstMedianMs": jumpFirsts.sorted()[jumpFirsts.count / 2],
                            "jumpSettleMedianMs": jumpSettles.sorted()[jumpSettles.count / 2], "failures": failures])
        try send("stop")
        if strict { #expect(failures.isEmpty, "\(failures)") }
    }
}
