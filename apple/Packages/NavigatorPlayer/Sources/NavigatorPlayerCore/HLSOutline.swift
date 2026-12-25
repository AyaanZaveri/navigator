import Foundation

/// As much of an HLS playlist as it takes to learn a stream's picture: what
/// it says about its best version, or where a piece of video is.
public struct HLSOutline: Equatable, Sendable {
    public struct Variant: Equatable, Sendable {
        public var url: URL
        public var width = 0
        public var height = 0
        public var frameRate: Double?
    }

    /// The version with the largest picture. Nil in a playlist of plain segments.
    public private(set) var best: Variant?
    /// The newest segment. Nil when it does not stand on its own.
    public private(set) var segment: URL?

    public init?(_ text: String, at base: URL) {
        guard text.contains("#EXTM3U") else { return nil }
        var offer: [Substring: Substring]?
        var whole = true
        for line in text.split(whereSeparator: \.isNewline) {
            if line.hasPrefix("#EXT-X-STREAM-INF:") {
                offer = Self.attributes(line.dropFirst("#EXT-X-STREAM-INF:".count))
            } else if line.hasPrefix("#EXT-X-MAP") || (line.hasPrefix("#EXT-X-KEY") && !line.contains("METHOD=NONE")) {
                // a segment without its header or its key says nothing.
                whole = false
            } else if !line.hasPrefix("#"), let url = URL(string: line.trimmingCharacters(in: .whitespaces), relativeTo: base)?.absoluteURL {
                guard let known = offer else { segment = url; continue }
                offer = nil
                let size = known["RESOLUTION"]?.split(separator: "x").compactMap { Int($0) } ?? []
                let found = Variant(url: url, width: size.count == 2 ? size[0] : 0, height: size.count == 2 ? size[1] : 0,
                                    frameRate: known["FRAME-RATE"].flatMap { Double($0) })
                if best.map({ found.width * found.height > $0.width * $0.height }) ?? true { best = found }
            }
        }
        if !whole { segment = nil }
    }

    /// `KEY=value` pairs. A value in quotes can hold commas.
    private static func attributes(_ text: Substring) -> [Substring: Substring] {
        text.matches(of: /([A-Z0-9-]+)=("[^"]*"|[^,]*)/).reduce(into: [:]) { $0[$1.1] = $1.2 }
    }
}
