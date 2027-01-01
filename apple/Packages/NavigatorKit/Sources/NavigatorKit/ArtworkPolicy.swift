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
    /// Year, runtime and scores stay on the title page. The title page
    /// repeats the line under its logo without the rating, which its fact
    /// chips already show.
    public static func metadata(for item: MediaItem, rating: Bool = true) -> [String] {
        var seen = Set<String>()
        let genres = item.genres
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
            .prefix(2)
        var parts = [item.kind == .series ? "TV show" : "Movie"]
        parts += genres
        if rating, let certification = item.officialRating?.trimmingCharacters(in: .whitespacesAndNewlines), !certification.isEmpty {
            parts.append(certification)
        }
        return parts
    }
}

/// Server image widths. Requests round up to a tier so one card asks for the
/// same URL at every layout, which keeps caches warm across resizes.
public enum ArtworkSize {
    public static let tiers = [240, 360, 480, 720, 960, 1280, 1920, 2560, 3840]

    /// The smallest tier at least `pixels` wide, or the largest tier.
    public static func tier(forPixels pixels: Double) -> Int {
        guard pixels.isFinite, pixels > 0 else { return tiers[0] }
        return tiers.first { Double($0) >= pixels } ?? tiers[tiers.count - 1]
    }
}

/// Provider artwork sizes from the mobile app's `lib/artwork-quality.ts`
/// (`displayArtworkUrl`, `artworkCandidates`, `heroArtworkCandidates`).
/// Metahub serves different pictures at different sizes for some titles, so
/// asking for the same size as mobile also shows the same image.
public enum ArtworkURL {
    public enum Usage: Sendable {
        /// Full-bleed backdrops: the original size.
        case full
        /// 16:9 cards: TMDB w1280, Metahub medium backdrops.
        case episode
        /// 2:3 posters, sized by the card's pixel width.
        case poster
    }

    /// The provider size for this display, never smaller than the incoming
    /// URL. Other hosts pass through unchanged.
    public static func display(_ url: URL, usage: Usage, pixelWidth: Double = 500) -> URL {
        let posterSize = pixelWidth > 780 ? "original" : pixelWidth > 500 ? "w780" : "w500"
        let wanted = switch usage {
        case .full: "original"
        case .episode: "w1280"
        case .poster: posterSize
        }
        func upgrade(_ current: String) -> String {
            if current == "original" || wanted == "original" { return "original" }
            return (Int(current.dropFirst()) ?? 0) >= (Int(wanted.dropFirst()) ?? 0) ? current : wanted
        }
        let text = url.absoluteString
        let lower = text.lowercased()
        var parts = text.components(separatedBy: "/")
        if lower.hasPrefix("https://image.tmdb.org/t/p/") {
            // https: "" image.tmdb.org t p <size> ...
            guard parts.count > 5, isSize(parts[5]) else { return url }
            parts[5] = upgrade(parts[5])
        } else if lower.hasPrefix("https://episodes.metahub.space/") {
            guard let last = parts.last, let dot = last.lastIndex(of: ".") else { return url }
            let size = String(last[..<dot])
            guard isSize(size) else { return url }
            parts[parts.count - 1] = upgrade(size) + last[dot...]
        } else if lower.hasPrefix("https://images.metahub.space/") {
            // https: "" images.metahub.space <kind> <size> <id> img
            guard parts.count > 4, ["poster", "background"].contains(parts[3]) else { return url }
            let sizes = ["small", "medium", "large", "original"]
            guard let current = sizes.firstIndex(of: parts[4]) else { return url }
            // Metahub medium backdrops are already large; poster tiers are smaller.
            let desired = wanted == "original" ? "original" : parts[3] == "background" ? "medium" : wanted == "w500" ? "medium" : "large"
            parts[4] = sizes[max(current, sizes.firstIndex(of: desired) ?? 0)]
        } else {
            return url
        }
        return URL(string: parts.joined(separator: "/")) ?? url
    }

    /// Each URL at its display size, then as given, without repeats. Full
    /// backdrops also try the card size before the original URL.
    public static func candidates(_ urls: [URL?], usage: Usage, pixelWidth: Double = 500) -> [URL] {
        var result: [URL] = []
        for url in urls.compactMap({ $0 }) {
            var options = [display(url, usage: usage, pixelWidth: pixelWidth)]
            if usage == .full { options.append(display(url, usage: .episode)) }
            options.append(url)
            for option in options where !result.contains(option) { result.append(option) }
        }
        return result
    }

    /// The widest picture a title page draws first.
    static let previewWidth = 1280

    /// A lighter copy of a full-size backdrop, or nil when its host has none.
    /// TMDB's originals are 1 to 2.5 MB and the 1280 pixel copy about 200 KB.
    /// A title page draws this one first and the original over it, and a
    /// card on screen loads only this one ahead of time. Metahub's medium
    /// and original backdrops are the same file, so it has no lighter copy.
    public static func preview(_ url: URL) -> URL? {
        let text = url.absoluteString
        let original = "https://image.tmdb.org/t/p/original/"
        if text.hasPrefix(original) {
            return URL(string: "https://image.tmdb.org/t/p/w\(previewWidth)/" + text.dropFirst(original.count))
        }
        guard url.path().contains("/Images/"), var components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let index = components.queryItems?.firstIndex(where: { $0.name == "maxWidth" }),
              let width = components.queryItems?[index].value.flatMap(Int.init), width > previewWidth else { return nil }
        components.queryItems?[index].value = String(previewWidth)
        return components.url
    }

    /// A logo sized for a poster card: TMDB's 500 pixel copy instead of
    /// the original, which is often thousands of pixels wide. Cards keep
    /// many logos decoded in memory, so each must stay small.
    public static func cardLogo(_ url: URL) -> URL {
        let text = url.absoluteString
        let prefixes = ["original", "w\(logoWidth)"].map { "https://image.tmdb.org/t/p/\($0)/" }
        guard let prefix = prefixes.first(where: text.hasPrefix) else { return url }
        return URL(string: "https://image.tmdb.org/t/p/w500/" + text.dropFirst(prefix.count)) ?? url
    }

    /// The copy of a TMDB original that a download keeps: the smallest size at
    /// least `width` wide. A server that redirects its images ignores the width
    /// it was asked for, and an original can be several megabytes.
    static func saved(_ url: URL, width: Int) -> URL {
        let text = url.absoluteString
        let original = "https://image.tmdb.org/t/p/original/"
        // tmdb keeps an svg logo only as the original
        guard text.hasPrefix(original), url.pathExtension.lowercased() != "svg",
              let size = [500, 780, 1280].first(where: { $0 >= width }) else { return url }
        return URL(string: "https://image.tmdb.org/t/p/w\(size)/" + text.dropFirst(original.count)) ?? url
    }

    /// The widest logo a page loads. The largest slot, on an iPad, is about
    /// 1000 pixels wide.
    static let logoWidth = 1280

    /// Keep ordinary artwork out of this list. A cached image can appear
    /// before the first candidate loads, even when it is last in the list.
    public static func textlessHeader(_ title: CatalogTitle?, card: CardArtwork? = nil) -> [URL] {
        if let scene = title?.textlessBackdrop ?? card?.textlessBackdrop {
            return candidates([scene], usage: .full)
        }
        return candidates([title?.textlessPoster ?? card?.textlessPoster], usage: .poster, pixelWidth: 900)
    }

    /// Only the title page checks untagged backdrops for text before display.
    public static func titleCandidates(_ title: CatalogTitle) -> [URL] {
        let clean = textlessHeader(title)
        return clean.isEmpty ? candidates([title.backdrop], usage: .full) : clean
    }

    /// A short studio credit can be the only readable part of a stylized
    /// title. Ignore tiny details and single characters in the scene.
    public static func hasProminentText(width: Double, height: Double, text: String) -> Bool {
        (height >= 0.025 || width >= 0.15) && text.filter { $0.isLetter || $0.isNumber }.count >= 2
    }

    /// The Home hero's backdrop order on iOS: the title's backdrop, the public
    /// Metahub backdrop, then a large poster rather than an empty hero.
    public static func hero(_ title: CatalogTitle) -> [URL] {
        let backdrops = candidates([title.backdrop, metahubArtwork("background", id: title.id)], usage: .full)
        let posters = candidates([title.poster, metahubArtwork("poster", size: "small", id: title.id)], usage: .poster, pixelWidth: 780)
        return backdrops + posters.filter { !backdrops.contains($0) }
    }

    private static func isSize(_ value: String) -> Bool {
        value == "original" || (value.first == "w" && Int(value.dropFirst()) != nil)
    }
}
