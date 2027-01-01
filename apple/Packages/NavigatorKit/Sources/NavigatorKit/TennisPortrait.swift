import Foundation

// parity: search.tennis-portraits
/// The source ID is private to the roster. Image requests use the file hash.
public struct TennisPortrait: Sendable, Hashable {
    static let base = "https://raw.githubusercontent.com/AyaanZaveri/navigator/athlete-portraits"
    static let maxBytes = 3 * 1024 * 1024
    public let url: URL
    private let yaw: Double

    public func mirrored(leading: Bool) -> Bool { leading ? yaw < -0.2 : yaw > 0.2 }

    static func index(_ data: Data) -> [String: TennisPortrait]? {
        guard data.count <= maxBytes, data.last == 10, let text = String(data: data, encoding: .utf8) else { return nil }
        let lines = text.dropLast().split(separator: "\n", maxSplits: 30_001, omittingEmptySubsequences: false)
        guard lines.first == "# navigator-portraits-v1", lines.count <= 30_001 else { return nil }
        var result: [String: TennisPortrait] = [:]
        for line in lines.dropFirst() {
            let fields = line.split(separator: "\t", maxSplits: 3, omittingEmptySubsequences: false)
            guard fields.count == 3, fields[0].wholeMatch(of: /Q[1-9][0-9]{0,11}/) != nil,
                  fields[1].wholeMatch(of: /[0-9a-f]{64}/) != nil,
                  let yaw = Double(fields[2]), abs(yaw) <= 1.57, result[String(fields[0])] == nil,
                  let url = URL(string: "\(base)/portraits/\(fields[1]).webp") else { return nil }
            result[String(fields[0])] = TennisPortrait(url: url, yaw: yaw)
        }
        return result
    }
}
