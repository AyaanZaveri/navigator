import Foundation

// many channels have no guide data. an empty space where the program's bar
// goes looks broken, and a made-up program would be a lie, so the bar shows
// what is known for sure: how far back the viewer can go.
/// The part of a channel the viewer can go back over, for a bar when the guide has no program.
public struct LiveRewind: Equatable, Sendable {
    /// The broadcast time of the oldest picture, to the minute.
    public let start: Date
    /// Where the picture on screen is, from 0 (the oldest) to 1 (live).
    public let progress: Double

    /// `range` and `position` are on the player's clock, in seconds. Nil when
    /// the channel cannot go back. The distance from live rises and falls with
    /// each segment, so the bar is full until the viewer is behind.
    public init?(range: ClosedRange<Double>?, position: Double, secondsBehindLive: Double, isBehind: Bool, now: Date) {
        guard let range, range.lowerBound.isFinite, position.isFinite, secondsBehindLive.isFinite else { return nil }
        let watched = max(0, position - range.lowerBound)
        let behind = max(0, secondsBehindLive)
        let oldest = now.timeIntervalSinceReferenceDate - watched - behind
        start = Date(timeIntervalSinceReferenceDate: (oldest / 60).rounded(.down) * 60)
        // a thousandth is less than a pixel of the bar.
        progress = !isBehind || watched + behind <= 0 ? 1 : (watched / (watched + behind) * 1000).rounded() / 1000
    }
}
