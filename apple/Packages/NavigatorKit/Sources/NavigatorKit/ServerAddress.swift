import Foundation

public enum ServerAddress {
    /// The URLs to try for what the user typed, in order. A bare host tries
    /// HTTPS, then HTTP, then HTTP on Jellyfin's default port 8096, as the
    /// mobile app does. A typed scheme or port is used as given.
    public static func candidates(for input: String) -> [URL] {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        while text.hasSuffix("/") { text.removeLast() }
        guard !text.isEmpty else { return [] }

        if text.contains("://") {
            return URL(string: text).flatMap { $0.host() == nil ? nil : [$0] } ?? []
        }

        let hasPort = text.split(separator: "/", maxSplits: 1).first?.contains(":") ?? false
        var urls = ["https://\(text)", "http://\(text)"]
        if !hasPort {
            let parts = text.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false)
            let path = parts.count > 1 ? "/" + parts[1] : ""
            urls.append("http://\(parts[0]):8096\(path)")
        }
        return urls.compactMap { URL(string: $0) }.filter { $0.host() != nil }
    }
}
