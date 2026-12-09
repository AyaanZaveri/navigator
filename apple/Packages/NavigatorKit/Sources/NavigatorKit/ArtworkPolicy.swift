import Foundation

/// When to try failed artwork again, from the mobile app's
/// `lib/artwork-retry.ts`.
public enum ArtworkRetry {
    /// Delay before retry `attempt` (0 or 1) once every source has failed, or
    /// nil when the budget is spent. A small spread keyed by `identity` keeps
    /// exhausted cards from all retrying at once.
    public static func delay(attempt: Int, identity: String) -> Duration? {
        let base: [Int] = [2000, 6000]
        guard base.indices.contains(attempt) else { return nil }
        var hash: UInt32 = 0
        for unit in identity.utf16 {
            hash = hash &* 31 &+ UInt32(unit)
        }
        return .milliseconds(base[attempt] + Int(hash % 1000))
    }
}

/// Hero copy rules from the mobile app's `lib/hero-presentation.ts`.
public enum HeroPresentation {
    /// One quiet line: the media type, up to two genres and the age rating.
    /// Year, runtime and scores stay on the title page.
    public static func metadata(for item: MediaItem) -> [String] {
        var seen = Set<String>()
        let genres = item.genres
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
            .prefix(2)
        var parts = [item.kind == .series ? "TV show" : "Movie"]
        parts += genres
        if let rating = item.officialRating?.trimmingCharacters(in: .whitespacesAndNewlines), !rating.isEmpty {
            parts.append(rating)
        }
        return parts
    }
}
