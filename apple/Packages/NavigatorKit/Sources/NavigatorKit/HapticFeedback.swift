/// What a control asks for when it fires. Ported from the mobile app's
/// `interaction-policy.ts` so both apps tick at the same moments.
public enum HapticFeedback: Sendable, Equatable {
    case none
    /// A choice changed: a tab, a segment, a menu item, a card tap.
    case selection
    /// A primary action committed: View, Play.
    case impact
    /// The hero carousel settled on another title.
    case carousel
    /// A finger came down on the hero dot rail.
    case railPress
    /// A scrub across the dot rail reached another dot.
    case railDot
    /// A download the person is watching finished.
    case success
    /// A brightness or volume swipe reached the end of its range.
    case endStop
    /// A piece of an Ask Navigator reply or a result card animated in.
    case reveal

    /// The generator to fire on iOS, or nil when nothing should play.
    public func effect(enabled: Bool) -> HapticEffect? {
        guard enabled else { return nil }
        switch self {
        case .none: return nil
        case .selection, .carousel, .railDot: return .selection
        case .railPress: return .softImpact
        case .impact: return .lightImpact
        case .success: return .success
        case .endStop: return .rigidImpact
        case .reveal: return .tick
        }
    }
}

/// The iOS feedback generator behind each `HapticFeedback`.
public enum HapticEffect: Sendable, Equatable {
    case selection
    case lightImpact
    case softImpact
    case rigidImpact
    case success
    /// The lightest tick, for small events that can come several times a second.
    case tick
}

/// Lets a repeated haptic play only when the last one is at least `gap`
/// old. Pieces of a streamed reply can land faster than two ticks can be
/// told apart, so a reveal within the gap of the last tick stays quiet and
/// a fast stream reads as a steady tick, not a buzz.
public struct HapticThrottle: Sendable, Equatable {
    /// About the shortest gap at which two light ticks still read as two.
    public static let revealGap: Duration = .milliseconds(70)

    public let gap: Duration
    private var last: ContinuousClock.Instant?

    public init(gap: Duration = HapticThrottle.revealGap) {
        self.gap = gap
    }

    /// Records a reveal at `now` and returns true when its haptic should play.
    public mutating func allows(at now: ContinuousClock.Instant) -> Bool {
        if let last, now - last < gap { return false }
        last = now
        return true
    }
}

/// Decides when a value dragged across 0...1 has hit one of its ends, so a
/// haptic marks the stop once, the way system sliders do. Pushing on against
/// the end stays quiet; the stop re-arms after the value moves `release` away
/// from it, so jitter at the edge never buzzes twice.
public struct HapticEndStop: Sendable, Equatable {
    public static let release = 0.02

    private var resting = false

    public init() {}

    /// Feeds the next value and returns true when the haptic should play.
    public mutating func reached(_ value: Double) -> Bool {
        let atEnd = value <= 0 || value >= 1
        if atEnd {
            defer { resting = true }
            return !resting
        }
        if value > Self.release && value < 1 - Self.release { resting = false }
        return false
    }
}
