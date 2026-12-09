import Foundation

/// Layout numbers for the stream (version) page. Ports of
/// `mobile/lib/stream-screen.ts`, `stream-tablet-layout.ts` and
/// `stream-page-motion.ts`, from the window size, never the device.
public enum StreamLayout {
    /// The single-column page: a centered column at most 760 points wide.
    public struct Column: Equatable, Sendable {
        public let gutter: Double
        public let contentWidth: Double
        /// Leading and trailing padding that centers the column in the safe width.
        public let sidePadding: Double
        public let artworkHeight: Double
        public let toolbar: ArtworkToolbar
    }

    public static func column(safeWidth: Double, height: Double, topInset: Double, hasArtwork: Bool, fontScale: Double = 1, tablet: Bool) -> Column {
        let width = max(1, safeWidth)
        let gutter: Double = width >= 720 ? 32 : 16
        let contentWidth = min(760, max(1, width - gutter * 2))
        let toolbar = ArtworkToolbar(topInset: topInset, fontScale: fontScale, gutter: gutter, tablet: tablet)
        let artworkHeight = hasArtwork
            ? max(toolbar.height + (height < 500 ? 80 : 120), min(320, width * 0.62, height * 0.45))
            : toolbar.height + 96
        return Column(gutter: gutter, contentWidth: contentWidth, sidePadding: (width - contentWidth) / 2,
                      artworkHeight: artworkHeight, toolbar: toolbar)
    }

    /// The movie wordmark slot, which fits the shorter stream header.
    public static func movieWordmark(contentWidth: Double, roomy: Bool, windowHeight: Double, aspect: Double?, bounds: WordmarkBounds?) -> CGSize {
        let optical = Wordmark.opticalAspect(aspect: aspect, bounds: bounds)
        let wide = (optical ?? 0) >= 3
        let maxWidth = max(1, min(contentWidth * (wide ? 0.92 : 0.88), roomy ? (wide ? 400 : 360) : (wide ? 380 : 300)))
        let maxHeight: Double = windowHeight < 500 ? 64 : roomy ? (wide ? 112 : 100) : (wide ? 96 : 84)
        guard let optical else { return CGSize(width: maxWidth, height: maxHeight) }
        let height = min(maxHeight, maxWidth / optical)
        return CGSize(width: height * optical, height: height)
    }

    /// The iPad split: a fixed identity column and the results column.
    public struct TabletColumns: Equatable, Sendable {
        public let leftWidth: Double
        public let rightWidth: Double
        public let gap: Double
        public let inset: Double
    }

    /// Two columns on a roomy, tall window (an iPad, not a phone turned
    /// sideways); nil for the single column.
    public static func tabletColumns(safeWidth: Double, availableHeight: Double, fontScale: Double = 1, tablet: Bool) -> TabletColumns? {
        let scale = max(1, fontScale)
        guard tablet, availableHeight >= 280 * scale, safeWidth >= 720 * scale else { return nil }
        let gap: Double = safeWidth >= 1200 ? 64 : safeWidth >= 1000 ? 56 : safeWidth >= 834 ? 40 : 24
        let available = safeWidth - 64 - gap
        let left = min(400, available - 380, max(236, (available * 0.4).rounded()))
        let right = min(760, available - left)
        return TabletColumns(leftWidth: left, rightWidth: right, gap: gap, inset: (safeWidth - left - right - gap) / 2)
    }

    /// Synopsis lines that fit under the iPad identity. Movies keep at most six.
    public static func tabletSynopsisLines(availableHeight: Double, titleHeight: Double, fontScale: Double, movie: Bool, showsFallbackLabel: Bool) -> Int {
        let scale = max(1, fontScale)
        let spacing = 16 + (showsFallbackLabel ? 16 + 20 * scale : 0)
        let lines = max(0, Int(((availableHeight - titleHeight - spacing) / (23 * scale)).rounded(.down)))
        return movie ? min(6, lines) : lines
    }

    /// Show results and Clear side by side when both labels fit.
    public static func filterActions(contentWidth: Double, fontScale: Double) -> (inline: Bool, clearWidth: Double) {
        let scale = max(1, fontScale)
        return (fontScale <= 1.2 && contentWidth >= 340 * scale, (88 * scale).rounded(.up))
    }

    /// The page's depth while it opens (progress 0 to 1) or closes.
    public static func pageMotion(progress: Double, reduceMotion: Bool) -> (scale: Double, opacity: Double, radius: Double) {
        let p = max(0, min(1, progress))
        return (reduceMotion ? 1 : 1 - 0.06 * (1 - p), p, reduceMotion ? 0 : 24 * (1 - p))
    }

    public static func pageDuration(closing: Bool) -> Double { closing ? 0.2 : 0.26 }
}

/// Stream format artwork keys, as `stream-format-logo.tsx` names them.
public enum StreamFormat {
    /// The artwork for a badge or filter option, if there is one: an asset
    /// suffix such as "dolby-vision", or "dd" and "dd+" for the drawn
    /// Dolby Digital mark.
    public static func logoKey(_ format: String) -> String? {
        let normalized = format.lowercased().split(whereSeparator: \.isWhitespace).joined(separator: "-")
        let aliases = ["blu-ray": "bluray", "dolby-atmos": "atmos", "hdr10+": "hdr10plus", "dts:x": "dts-x"]
        let key = aliases[normalized] ?? normalized
        let logos: Set<String> = ["bluray", "dvd", "dolby-vision", "hdr10plus", "atmos", "truehd", "dts-x", "imax", "av1", "dd", "dd+"]
        return logos.contains(key) ? key : nil
    }

    /// Point size of each logo at the default text size (compact badges use 80%).
    public static func logoSize(_ key: String) -> CGSize? {
        switch key {
        case "bluray": CGSize(width: 37, height: 20)
        case "dvd": CGSize(width: 36, height: 16)
        case "dolby-vision", "atmos": CGSize(width: 52, height: 52 * 138 / 372.0)
        case "hdr10plus": CGSize(width: 63, height: 14)
        case "truehd": CGSize(width: 74, height: 18)
        case "dts-x": CGSize(width: 49, height: 16)
        case "imax": CGSize(width: 68, height: 68 * 95 / 500.0)
        case "av1": CGSize(width: 32, height: 18)
        default: nil
        }
    }
}

/// The stream page's drag to dismiss (`mobile/lib/stream-dismiss-motion.ts`).
/// Only an inward pan from a side edge, or any pan on the iPad identity
/// column, picks the page up; the list keeps ordinary scrolls.
public enum StreamDismiss {
    public struct Zone: OptionSet, Sendable {
        public let rawValue: Int
        public init(rawValue: Int) { self.rawValue = rawValue }
        public static let leading = Zone(rawValue: 2)
        public static let trailing = Zone(rawValue: 4)
        public static let identity = Zone(rawValue: 8)
    }

    public enum Intent: Equatable, Sendable { case wait, activate, fail }

    public static let releaseDuration = 0.38

    public static func zone(x: Double, width: Double, identityTrailing: Double) -> Zone {
        let edge = min(88, max(48, width * 0.075))
        var zone: Zone = []
        if x <= edge { zone.insert(.leading) }
        if x >= width - edge { zone.insert(.trailing) }
        if identityTrailing > 0, x <= identityTrailing { zone.insert(.identity) }
        return zone
    }

    public static func intent(zone: Zone, dx: Double, dy: Double) -> Intent {
        let distance = hypot(dx, dy)
        if zone.isEmpty { return .fail }
        if distance < 10 { return .wait }
        let horizontal = abs(dx) >= abs(dy) * 0.9
        if zone.contains(.identity) || (horizontal && ((zone.contains(.leading) && dx > 8) || (zone.contains(.trailing) && dx < -8))) {
            return .activate
        }
        return distance >= 14 ? .fail : .wait
    }

    /// The page's scale and corner radius while it follows the finger.
    public static func motion(x: Double, y: Double, width: Double, height: Double, reduceMotion: Bool) -> (scale: Double, radius: Double) {
        let progress = min(1, hypot(x, y) / max(1, min(width, height) * 0.65))
        return (reduceMotion ? 1 : 1 - 0.23 * progress, reduceMotion ? 0 : min(26, 26 * progress))
    }

    public static func shouldDismiss(x: Double, y: Double, vx: Double, vy: Double, width: Double, height: Double) -> Bool {
        let distance = hypot(x, y)
        let threshold = min(180, max(86, min(width, height) * 0.22))
        // Velocity counts only along the drag, so a reversal cancels.
        let velocity = distance > 0 ? (x * vx + y * vy) / distance : 0
        return distance >= threshold || (distance >= 28 && distance + max(0, velocity) * 0.13 >= threshold)
    }

    /// A rubber band that keeps a strip of the page in view on a long drag.
    public static func offset(x: Double, y: Double, width: Double, height: Double) -> CGSize {
        let distance = hypot(x, y)
        guard distance > 0 else { return .zero }
        let ux = x / distance, uy = y / distance
        let limit = min(width * 0.68 / max(0.001, abs(ux)), height * 0.68 / max(0.001, abs(uy)))
        let soft = limit * 0.78
        guard distance > soft else { return CGSize(width: x, height: y) }
        let room = max(1, limit - soft)
        let travel = soft + room * (1 - exp(-(distance - soft) / room))
        return CGSize(width: ux * travel, height: uy * travel)
    }

    /// Where a released page goes: just past the window at 68%.
    public static func exit(x: Double, y: Double, width: Double, height: Double, scale: Double = 0.68) -> CGSize {
        let distance = hypot(x, y)
        let ux = distance > 0 ? x / distance : 0
        let uy = distance > 0 ? y / distance : 1
        let travel = min((width * (1 + scale) / 2 + 8) / max(0.001, abs(ux)), (height * (1 + scale) / 2 + 8) / max(0.001, abs(uy)))
        return CGSize(width: ux * travel, height: uy * travel)
    }
}
