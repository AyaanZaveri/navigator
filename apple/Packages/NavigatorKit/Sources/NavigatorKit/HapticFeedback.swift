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

    /// The generator to fire on iOS, or nil when nothing should play.
    public func effect(enabled: Bool) -> HapticEffect? {
        guard enabled else { return nil }
        switch self {
        case .none: return nil
        case .selection, .carousel, .railDot: return .selection
        case .railPress: return .softImpact
        case .impact: return .lightImpact
        case .success: return .success
        }
    }
}

/// The iOS feedback generator behind each `HapticFeedback`.
public enum HapticEffect: Sendable, Equatable {
    case selection
    case lightImpact
    case softImpact
    case success
}
