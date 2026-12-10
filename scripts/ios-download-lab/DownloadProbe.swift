// A foreground Foundation transport probe for macOS. Not the app's download manager.
import Foundation

struct ProbeFailure: Error, CustomStringConvertible {
    let description: String
    init(_ description: String) { self.description = description }
}

struct Part: Sendable {
    let index: Int
    let start: Int64
    let end: Int64
    var size: Int64 { end - start + 1 }
    var range: String { "bytes=\(start)-\(end)" }
    func contentRange(total: Int64) -> String { "bytes \(start)-\(end)/\(total)" }
}

func size(of url: URL) throws -> Int64 {
    Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? -1)
}

func request(for url: URL) -> URLRequest {
    var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
    request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
    return request
}

func validate(_ response: URLResponse, file: URL, expectedSize: Int64,
              part: Part? = nil, validator: String? = nil) throws {
    guard let http = response as? HTTPURLResponse else { throw ProbeFailure("Non-HTTP response") }
    if let part {
        guard http.statusCode == 206,
              http.value(forHTTPHeaderField: "Content-Range") == part.contentRange(total: expectedSize),
              http.value(forHTTPHeaderField: "ETag") == validator
        else { throw ProbeFailure("Range response or validator mismatch (HTTP \(http.statusCode))") }
    } else {
        guard http.statusCode == 200 else { throw ProbeFailure("Unexpected HTTP \(http.statusCode)") }
        if let validator, http.value(forHTTPHeaderField: "ETag") != validator {
            throw ProbeFailure("Validator mismatch")
        }
    }
    guard try size(of: file) == (part?.size ?? expectedSize) else {
        throw ProbeFailure("File size mismatch")
    }
}

func single(_ session: URLSession, url: URL, output: URL, total: Int64, validator: String?) async throws {
    let (temp, response) = try await session.download(for: request(for: url))
    defer { try? FileManager.default.removeItem(at: temp) }
    try validate(response, file: temp, expectedSize: total, validator: validator)
    try FileManager.default.moveItem(at: temp, to: output)
}

func split(_ session: URLSession, url: URL, output: URL, total: Int64,
           count: Int, validator: String) async throws {
    guard !validator.hasPrefix("W/") else { throw ProbeFailure("Strong ETag required") }
    let folder = output.deletingLastPathComponent().appendingPathComponent(UUID().uuidString, isDirectory: true)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: folder) }
    let parts = (0..<count).map { index in
        Part(index: index, start: total * Int64(index) / Int64(count),
             end: total * Int64(index + 1) / Int64(count) - 1)
    }
    try await withThrowingTaskGroup(of: Void.self) { group in
        for part in parts {
            group.addTask {
                var rangeRequest = request(for: url)
                rangeRequest.setValue(part.range, forHTTPHeaderField: "Range")
                rangeRequest.setValue(validator, forHTTPHeaderField: "If-Range")
                let (temp, response) = try await session.download(for: rangeRequest)
                defer { try? FileManager.default.removeItem(at: temp) }
                try validate(response, file: temp, expectedSize: total, part: part, validator: validator)
                try FileManager.default.moveItem(at: temp, to: folder.appendingPathComponent(String(part.index)))
            }
        }
        try await group.waitForAll()
    }

    // Merge in order using bounded memory. This incurs a second pass over the bytes.
    let assembled = folder.appendingPathComponent("assembled")
    guard FileManager.default.createFile(atPath: assembled.path, contents: nil) else {
        throw ProbeFailure("Cannot create assembled file")
    }
    let writer = try FileHandle(forWritingTo: assembled)
    defer { try? writer.close() }
    for part in parts {
        let reader = try FileHandle(forReadingFrom: folder.appendingPathComponent(String(part.index)))
        defer { try? reader.close() }
        while let bytes = try reader.read(upToCount: 1 << 20), !bytes.isEmpty {
            try writer.write(contentsOf: bytes)
        }
    }
    try writer.close()
    guard try size(of: assembled) == total else { throw ProbeFailure("Assembly size mismatch") }
    try FileManager.default.moveItem(at: assembled, to: output)
}

func pausedDownload(_ session: URLSession, url: URL, output: URL,
                    total: Int64, validator: String?) async throws -> Int {
    // Completion handlers are fine for this foreground CLI, not for a background app session.
    let task = session.downloadTask(with: request(for: url)) { _, _, _ in }
    task.resume()
    let deadline = ContinuousClock.now + .seconds(10)
    while task.countOfBytesReceived < 2 * 1024 * 1024 {
        guard ContinuousClock.now < deadline, task.state != .completed else {
            task.cancel()
            throw ProbeFailure("Transfer did not reach pause threshold")
        }
        try await Task.sleep(for: .milliseconds(25))
    }
    let resumeData: Data? = await withCheckedContinuation { continuation in
        task.cancel(byProducingResumeData: { continuation.resume(returning: $0) })
    }
    guard let resumeData else {
        try await single(session, url: url, output: output, total: total, validator: validator)
        return 0
    }
    do {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            session.downloadTask(withResumeData: resumeData) { temp, response, error in
                do {
                    if let error { throw error }
                    guard let temp, let response else { throw ProbeFailure("Missing resume file or response") }
                    // Foundation may expose the resumed response as 200 or 206.
                    // Verify full file size and validator, not just the last response length.
                    guard let http = response as? HTTPURLResponse, [200, 206].contains(http.statusCode),
                          try size(of: temp) == total,
                          validator == nil || http.value(forHTTPHeaderField: "ETag") == validator
                    else { throw ProbeFailure("Invalid resumed file") }
                    // The temporary URL may be deleted when this callback returns.
                    try FileManager.default.moveItem(at: temp, to: output)
                    continuation.resume()
                } catch {
                    continuation.resume(throwing: error)
                }
            }.resume()
        }
    } catch {
        // A saved opaque blob is an optimization, not a promise to resume.
        FileHandle.standardError.write(Data("Resume failed; restarting: \(error)\n".utf8))
        try await single(session, url: url, output: output, total: total, validator: validator)
    }
    return resumeData.count
}

@main
struct DownloadProbe {
    static func main() async {
        do {
            try await run()
        } catch {
            FileHandle.standardError.write(Data("\(error)\n".utf8))
            exit(1)
        }
    }

    static func run() async throws {
        let args = CommandLine.arguments
        guard args.count == 6, let url = URL(string: args[2]), let total = Int64(args[4]), total > 0 else {
            throw ProbeFailure("Usage: DownloadProbe single|split2|split4|pause URL OUTPUT SIZE ETAG_OR_DASH")
        }
        let output = URL(fileURLWithPath: args[3])
        let validator = args[5] == "-" ? nil : args[5]
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpMaximumConnectionsPerHost = 4
        configuration.urlCache = nil
        configuration.timeoutIntervalForResource = 60
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let start = ProcessInfo.processInfo.systemUptime
        var resumeBytes: Int? = nil
        switch args[1] {
        case "single":
            try await single(session, url: url, output: output, total: total, validator: validator)
        case "split2", "split4":
            guard let validator else { throw ProbeFailure("Validator required") }
            try await split(session, url: url, output: output, total: total,
                            count: args[1] == "split2" ? 2 : 4, validator: validator)
        case "pause":
            resumeBytes = try await pausedDownload(session, url: url, output: output, total: total, validator: validator)
        default:
            throw ProbeFailure("Unknown strategy")
        }
        let seconds = ProcessInfo.processInfo.systemUptime - start
        print(String(format: "%.6f", seconds), resumeBytes.map(String.init) ?? "-")
    }
}
