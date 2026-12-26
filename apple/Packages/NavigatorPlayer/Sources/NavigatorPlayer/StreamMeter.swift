import AetherEngine
import Foundation
import NavigatorKit
import NavigatorPlayerCore

// parity: browse.live-versions
/// Reads the first seconds of a live stream to learn its picture, without playing it.
public enum StreamMeter {
    /// The picture of a stream, or nil when it does not say. Throws when no
    /// stream comes. The connection is closed when this returns.
    public static func measure(_ stream: LiveStream) async throws -> PlayerVideoFacts? {
        guard stream.isPlaylist else { return try await video(at: stream.url, of: stream) }
        var url = stream.url
        // a list of versions, then the list of one version's segments.
        for _ in 0..<2 {
            let (data, response) = try await URLSession.shared.data(for: request(url, of: stream))
            if let status = (response as? HTTPURLResponse)?.statusCode, !(200..<300).contains(status) { throw URLError(.badServerResponse) }
            // a relative address counts from where the playlist really came from.
            guard let outline = HLSOutline(String(decoding: data, as: UTF8.self), at: response.url ?? url) else { return nil }
            if let segment = outline.segment { return try await video(at: segment, of: stream) }
            guard let best = outline.best else { return nil }
            if best.height > 0, let rate = best.frameRate {
                return PlayerVideoFacts(width: best.width, height: best.height, frameRate: rate, isCounted: true)
            }
            url = best.url
        }
        return nil
    }

    private static func request(_ url: URL, of stream: LiveStream) -> URLRequest {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        // the headers can hold a sign-in, which is for the stream's own server only.
        if url.scheme == stream.url.scheme, url.host() == stream.url.host(), url.port == stream.url.port {
            for (name, value) in stream.headers { request.setValue(value, forHTTPHeaderField: name) }
        }
        return request
    }

    private static func video(at url: URL, of stream: LiveStream) async throws -> PlayerVideoFacts? {
        let sample = StreamSample()
        var request = request(url, of: stream)
        request.timeoutInterval = StreamSample.startPatience
        try await sample.read(request)
        let (data, rate) = sample.found
        guard !data.isEmpty else { throw URLError(.zeroByteResource) }
        // the engine reads the size from a file. one connection is all a provider has to give.
        let file = FileManager.default.temporaryDirectory.appending(path: "sample-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: file) }
        try data.write(to: file)
        // a stream the engine can't read did open.
        let probe = await Task.detached(priority: .utility) {
            try? AetherEngine.probe(url: file, limits: ProbeLimits(maxInputBytes: 64 << 20, timeBudget: 5))
        }.value
        guard let probe, probe.videoHeight > 0 else { return nil }
        return PlayerVideoFacts(width: Int(probe.videoWidth), height: Int(probe.videoHeight), frameRate: rate ?? probe.videoFrameRate, isCounted: rate != nil)
    }
}

/// The start of a stream: as much as it takes to count its pictures.
private final class StreamSample: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    /// Some seconds of a 4K channel. Most channels need 1 to 3 MB.
    private static let limit = 16 << 20
    /// A stream whose pictures can't be counted only has to show its header.
    private static let headerLimit = 4 << 20
    /// How long a stream may take to start. Some 4K channels need 10 seconds.
    static let startPatience: TimeInterval = 20
    /// Then how long it may take to show enough pictures.
    private static let patience: TimeInterval = 12

    // the session calls back on one queue, and `found` is read after its last call.
    private var data = Data()
    private var frames = TransportFrames()
    private var enough = false
    private var began: Date?
    private var continuation: CheckedContinuation<Void, any Error>?

    var found: (Data, Double?) { (data, frames.rate) }

    func read(_ request: URLRequest) async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForResource = Self.startPatience + Self.patience
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
        let task = session.dataTask(with: request)
        defer { session.invalidateAndCancel() }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                self.continuation = continuation
                task.resume()
            }
        } onCancel: {
            task.cancel()
        }
        try Task.checkCancellation()
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse) async -> URLSession.ResponseDisposition {
        // an error page is no video.
        (response as? HTTPURLResponse).map { (200..<300).contains($0.statusCode) } ?? true ? .allow : .cancel
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive chunk: Data) {
        guard !enough else { return }
        // a slow start takes nothing from the time to count.
        let began = began ?? .now
        self.began = began
        data.append(chunk)
        frames.read(chunk)
        enough = frames.isDone || Date.now.timeIntervalSince(began) > Self.patience || data.count >= (frames.isEmpty ? Self.headerLimit : Self.limit)
        if enough { dataTask.cancel() }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        // a slow stream runs out of time with enough to look at.
        if let error, !enough, data.isEmpty || (error as? URLError)?.code != .timedOut {
            continuation?.resume(throwing: error)
        } else {
            continuation?.resume()
        }
        continuation = nil
    }
}
