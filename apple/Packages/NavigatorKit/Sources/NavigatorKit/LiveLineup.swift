import Foundation
import Observation

/// The channels the live player can change to, and what is on each of them
/// now. The guide hands the list over once, so its programs go out of date
/// while the viewer watches; `refresh` brings them up to now.
@MainActor
@Observable
public final class LiveLineup {
    /// Channels asked for in one request.
    static let batch = LiveGuideStore.scheduleBatch
    /// How long a channel with no schedule is left alone.
    // many channels never have one, and would be asked for each minute.
    static let rest: TimeInterval = 10 * 60

    public let channels: [LiveChannel]
    private var programs: [String: LiveProgram]
    /// When the server last had nothing for a channel.
    @ObservationIgnored private var empty: [String: Date] = [:]
    @ObservationIgnored private let source: (any LiveTVSource)?

    public init(channels: [LiveChannel], source: (any LiveTVSource)?) {
        self.channels = channels
        self.source = source
        programs = Dictionary(channels.compactMap { channel in channel.current.map { (channel.id, $0) } }, uniquingKeysWith: { first, _ in first })
    }

    public func program(on channelID: String, at date: Date) -> LiveProgram? {
        programs[channelID].flatMap { $0.isAiring(at: date) ? $0 : nil }
    }

    /// The channel some places away from another one, or nil past the ends.
    public func neighbor(of channelID: String, step: Int) -> LiveChannel? {
        guard let index = channels.firstIndex(where: { $0.id == channelID }), channels.indices.contains(index + step) else { return nil }
        return channels[index + step]
    }

    /// Asks what is on the channels whose program is unknown or has ended,
    /// the ones nearest to `channelID` first, since the list opens there.
    public func refresh(around channelID: String, now: Date = .now) async {
        guard let source else { return }
        let middle = channels.firstIndex { $0.id == channelID } ?? 0
        let missing = channels.indices
            .sorted { abs($0 - middle) < abs($1 - middle) }
            .map { channels[$0].id }
            .filter { id in program(on: id, at: now) == nil && empty[id].map { now.timeIntervalSince($0) >= Self.rest } ?? true }
        for start in stride(from: 0, to: missing.count, by: Self.batch) {
            let ids = Array(missing[start..<min(missing.count, start + Self.batch)])
            // a failure is not an answer, so the next refresh asks again.
            guard let found = try? await source.livePrograms(channelIDs: ids, from: now, to: now), !Task.isCancelled else { return }
            var next = programs
            for id in ids {
                let airing = found.first { $0.channelID == id && $0.isAiring(at: now) }
                next[id] = airing
                empty[id] = airing == nil ? now : nil
            }
            programs = next
        }
    }
}
