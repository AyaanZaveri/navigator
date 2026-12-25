import Foundation

/// How often a broken channel is opened again before the player gives up.
/// Without a limit, a channel that is off the air would load forever.
public struct LiveRecovery: Equatable, Sendable {
    // a provider that allows one connection refuses the next one until it has
    // noticed that the last one ended, and that can take over ten seconds.
    /// Tries in a row, each after a longer wait.
    public static let delays: [TimeInterval] = [0.5, 2, 5, 10, 15]
    // some providers end every connection after 40 seconds or so. that channel works.
    /// A channel that plays this long has recovered, and gets all its tries back.
    public static let healthyAfter: TimeInterval = 30

    private var tries = 0
    private var healthySince: TimeInterval?

    public init() {}

    /// Call while the channel plays, with the system uptime.
    public mutating func played(at time: TimeInterval) {
        guard let healthySince else {
            self.healthySince = time
            return
        }
        if time - healthySince >= Self.healthyAfter { tries = 0 }
    }

    /// The wait before the next try, or nil when there are none left.
    public mutating func next(at time: TimeInterval) -> TimeInterval? {
        healthySince = nil
        guard tries < Self.delays.count else { return nil }
        defer { tries += 1 }
        return Self.delays[tries]
    }
}
