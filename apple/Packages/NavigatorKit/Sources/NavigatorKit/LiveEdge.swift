import Foundation

// the distance from live is no use by itself. a stream arrives in segments of
// up to ten seconds, so it rises and falls all the time, and a button that
// follows it blinks. what counts is what the viewer did: a jump back or a
// pause puts them behind, and only a return to live ends that.
/// Decides whether the viewer is behind the broadcast.
public struct LiveEdge: Equatable, Sendable {
    /// A pause shorter than this is not worth a way back.
    static let pause: TimeInterval = 5
    /// A stream that stalled this far past its usual distance is behind too.
    static let drift: TimeInterval = 12
    static let driftHold: TimeInterval = 4
    // a provider sends the last 20 seconds or so in one burst when a stream opens,
    // so playback starts that far from the newest byte though nobody went back.
    /// How long a stream plays before its usual distance is known.
    static let settle: TimeInterval = 10
    /// Landing this close to live counts as live. Nobody wants to stay two seconds behind.
    static let snap: TimeInterval = 3

    public private(set) var isBehind = false

    /// The farthest from live the stream sits when nobody touched it.
    private var usual: TimeInterval = 0
    private var distance: TimeInterval = 0
    private var paused: TimeInterval = 0
    private var drifting: TimeInterval = 0
    private var played: TimeInterval = 0
    private var lastTime: TimeInterval?

    public init() {}

    /// Call a few times a second with the system uptime.
    public mutating func update(distance: TimeInterval, playing: Bool, buffering: Bool, at time: TimeInterval) {
        let elapsed = min(1, max(0, time - (lastTime ?? time)))
        lastTime = time
        let before = self.distance
        self.distance = distance
        if isBehind {
            // live moves on and playback follows, so the distance never falls
            // at once unless the engine itself went back to live.
            if before - distance >= 8, distance <= usual { returnedToLive() }
            return
        }
        guard playing, !buffering else {
            if !playing { paused += elapsed }
            if paused >= Self.pause { isBehind = true }
            return
        }
        played += elapsed
        if played < Self.settle || distance < usual + Self.drift {
            usual = max(usual, distance)
            drifting = 0
        } else {
            drifting += elapsed
            if drifting >= Self.driftHold { isBehind = true }
        }
    }

    public mutating func jumpedBack() { isBehind = true }

    public mutating func returnedToLive() {
        isBehind = false
        paused = 0
        drifting = 0
    }

    /// Whether a jump forward reaches live, or lands too near it to matter.
    public func reachesLive(by seconds: TimeInterval) -> Bool {
        distance - seconds <= usual + Self.snap
    }
}
