/// Where a volume swipe in the player goes: to the system volume, or to the
/// player's own when the audio output does not follow the system volume.
///
/// Most outputs follow it. Some Bluetooth speakers, car systems and TVs keep
/// a volume of their own, and the system then drops the change without an
/// error, so the bar moved and the sound did not. The player can still play
/// quieter by itself, so the swipe turns that down instead.
public struct SwipeVolume: Sendable, Equatable {
    /// How long the system gets to follow a change before its silence counts as a no.
    public static let settleSeconds = 0.6
    /// A gap this small can be one step of a coarse output, which is no refusal.
    static let tolerance = 0.1
    /// A smaller change than this is noise, not the system following.
    static let moved = 0.005

    /// The player's own volume, 0 to 1. Always 1 while the output follows the system.
    public private(set) var gain = 1.0
    /// Whether the output keeps its own volume, so only the player's can change.
    public private(set) var usesPlayer = false

    public init() {}

    /// What the viewer hears, 0 to 1, for a system volume of `system`.
    public func heard(system: Double) -> Double { system * gain }

    /// Takes the volume the swipe asks for. Returns the system volume to set,
    /// or nil when only `gain` changes.
    public mutating func ask(_ wanted: Double, system: Double) -> Double? {
        guard usesPlayer else { return wanted }
        // the player can only play quieter than the output, never louder.
        gain = system > 0 ? min(1, max(0, wanted / system)) : 1
        return nil
    }

    /// Checks a change once the system had time to follow it. `before` is the
    /// system volume when it was asked, `system` is now. Returns true when the
    /// output did not follow, and the player's own volume takes over.
    public mutating func settle(wanted: Double, before: Double, system: Double) -> Bool {
        guard !usesPlayer, abs(system - before) < Self.moved else { return false }
        // a refused raise is a safety limit, and the player cannot add sound to pass it.
        guard system - wanted > Self.tolerance else { return false }
        useThePlayer(wanted: wanted, system: system)
        return true
    }

    /// The output says itself that it has no volume to set.
    public mutating func useThePlayer(wanted: Double, system: Double) {
        usesPlayer = true
        _ = ask(wanted, system: system)
    }

    /// Another output starts fresh: this one's volume means nothing there.
    public mutating func outputChanged() { self = SwipeVolume() }
}
