import Foundation

/// The episode selection for a bulk download. Filtering is independent of
/// file resolution: each selected episode still needs an authorized plan.
public enum EpisodeDownloadScope: Hashable, Sendable {
    case season(Int)
    case unwatched
    case all

    public var seasonNumber: Int? {
        if case .season(let number) = self { return number }
        return nil
    }

    public func select(from episodes: [SeriesEpisode], excluding existingItemIDs: Set<String> = []) -> [SeriesEpisode] {
        var seen = existingItemIDs
        return episodes.sorted { $0.coordinates < $1.coordinates }.filter { episode in
            guard episode.isPlayable else { return false }
            if let seasonNumber, episode.coordinates.season != seasonNumber { return false }
            if self == .unwatched, episode.userData.isPlayed { return false }
            return seen.insert(episode.id).inserted
        }
    }
}
