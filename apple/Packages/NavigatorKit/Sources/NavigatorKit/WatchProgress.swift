import Foundation

/// Where a movie or episode stopped, as the server will record it. Pages
/// draw it the moment the player closes, before the server's copy loads.
public struct WatchProgress: Hashable, Sendable {
    public let itemID: String
    public let positionSeconds: Double
    public let durationSeconds: Double
    /// Counts as watched, so nothing is left to resume.
    public let played: Bool

    // jellyfin drops a resume point under 5% unless its owner changes that, and some servers keep every one.
    private static let minimumRatio = 0.05

    public init(itemID: String, positionSeconds: Double, durationSeconds: Double, played: Bool) {
        self.itemID = itemID
        self.positionSeconds = positionSeconds
        self.durationSeconds = durationSeconds
        self.played = played
    }

    /// The progress after the player stopped at `position`, or nil when only
    /// the server knows what it keeps. `markedPlayed` says the player also
    /// marks the title played.
    public static func stopped(itemID: String, position: Double, duration: Double, ended: Bool = false,
                               markedPlayed: Bool = false) -> WatchProgress? {
        guard duration.isFinite, duration > 0, position.isFinite, position > 0 else { return nil }
        let played = ended || markedPlayed || SkipSegmentPlan.completesItem(position: position, duration: duration)
        guard played || position >= duration * minimumRatio else { return nil }
        return WatchProgress(itemID: itemID, positionSeconds: played ? 0 : position, durationSeconds: duration, played: played)
    }

    /// A show's episodes after this one stopped, and the episode to continue
    /// with: the stopped one, or the one after it when it was finished (nil
    /// when that one is not loaded or not out yet). Nil when none of the
    /// loaded episodes is the one that stopped.
    public func applied(to episodesBySeason: [Int: [SeriesEpisode]], seasons: [SeriesSeason],
                        now: Date = .now) -> (episodesBySeason: [Int: [SeriesEpisode]], next: SeriesEpisode?)? {
        guard let (season, episodes) = episodesBySeason.first(where: { $0.value.contains { $0.id == itemID } }),
              let index = episodes.firstIndex(where: { $0.id == itemID }) else { return nil }
        let stopped = episodes[index].applying(self)
        var updated = episodesBySeason
        updated[season]?[index] = stopped
        guard played else { return (updated, stopped) }
        var later = episodes.filter { $0.coordinates.episode > stopped.lastEpisodeNumber }
        if later.isEmpty, let following = JellyfinService.nextSeason(seasons, after: season) {
            later = episodesBySeason[following] ?? []
        }
        let next = later.min { $0.coordinates < $1.coordinates }
        guard let next, next.isPlayable, (next.releaseDate ?? .distantPast) <= now else { return (updated, nil) }
        return (updated, next)
    }
}

extension LibraryTitleSnapshot {
    /// The saved page after `progress`, or nil when it is about another title.
    public func applying(_ progress: WatchProgress) -> LibraryTitleSnapshot? {
        var snapshot = self
        if details.item.id == progress.itemID {
            snapshot.details.userData = details.userData.applying(progress)
            return snapshot
        }
        guard let change = progress.applied(to: episodesBySeason, seasons: seasons) else { return nil }
        snapshot.episodesBySeason = change.episodesBySeason
        // an episode out of order does not move the server's next up, so only the resume episode moves it here.
        if resume?.id == progress.itemID { snapshot.resume = change.next ?? resume }
        return snapshot
    }
}
