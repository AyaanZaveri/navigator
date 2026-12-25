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
    /// How long before a program ends the next one is asked for.
    // most programs end on the hour, all at once. asked for only then, every row would lose its program for a moment.
    static let lead: TimeInterval = 2 * 60
    /// How far ahead a request looks, so that a half hour needs only one.
    static let reach: TimeInterval = 30 * 60

    public let channels: [LiveChannel]
    private var programs: [String: [LiveProgram]]
    /// When the server last had nothing more for a channel.
    @ObservationIgnored private var empty: [String: Date] = [:]
    @ObservationIgnored private let source: (any LiveTVSource)?

    public init(channels: [LiveChannel], source: (any LiveTVSource)?) {
        self.channels = channels
        self.source = source
        programs = Dictionary(channels.compactMap { channel in channel.current.map { (channel.id, [$0]) } }, uniquingKeysWith: { first, _ in first })
    }

    public func program(on channelID: String, at date: Date) -> LiveProgram? {
        programs[channelID]?.first { $0.isAiring(at: date) }
    }

    /// The channel some places away from another one, or nil past the ends.
    public func neighbor(of channelID: String, step: Int) -> LiveChannel? {
        guard let index = channels.firstIndex(where: { $0.id == channelID }), channels.indices.contains(index + step) else { return nil }
        return channels[index + step]
    }

    /// Asks what is on the channels whose program is unknown or about to end,
    /// the ones nearest to `channelID` first, since the list opens there.
    public func refresh(around channelID: String, now: Date = .now) async {
        guard let source else { return }
        let middle = channels.firstIndex { $0.id == channelID } ?? 0
        let soon = now.addingTimeInterval(Self.lead)
        func isKnown(_ id: String) -> Bool { program(on: id, at: now) != nil && program(on: id, at: soon) != nil }
        let missing = channels.indices
            .sorted { abs($0 - middle) < abs($1 - middle) }
            .map { channels[$0] }
            .filter { [empty] channel in !isKnown(channel.id) && empty[channel.id].map { now.timeIntervalSince($0) >= Self.rest } ?? true }
        for start in stride(from: 0, to: missing.count, by: Self.batch) {
            let asked = Array(missing[start..<min(missing.count, start + Self.batch)])
            // a failure is not an answer, so the next refresh asks again.
            guard let found = try? await source.livePrograms(for: asked, from: now, to: now.addingTimeInterval(Self.reach)), !Task.isCancelled else { return }
            let byChannel = Dictionary(grouping: found, by: \.channelID)
            var next = programs
            let ids = asked.map(\.id)
            for id in ids {
                // the program on screen stays until it ends, even when the server no longer lists it.
                let current = program(on: id, at: now)
                let new = (byChannel[id] ?? []).sorted { $0.start < $1.start }
                next[id] = new.contains { $0.isAiring(at: now) } ? new : [current].compactMap { $0 } + new
            }
            programs = next
            for id in ids { empty[id] = isKnown(id) ? nil : now }
        }
    }
}
