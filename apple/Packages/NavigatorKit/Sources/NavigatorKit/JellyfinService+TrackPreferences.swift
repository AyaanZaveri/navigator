import Foundation
import JellyfinAPI
import Synchronization

/// Serialize read-modify-write operations so two settings rows cannot
/// overwrite each other's changes on the server.
actor UserConfigurationWriter {
    private var pending: Task<Void, Error>?

    func update(_ operation: @escaping @Sendable () async throws -> Void) async throws {
        let previous = pending
        let task = Task {
            _ = try? await previous?.value
            try await operation()
        }
        pending = task
        try await task.value
    }
}

/// The account's track preferences, read once and shared by the page that
/// reads them early and the player that needs them.
final class TrackPreferenceMemory: Sendable {
    typealias Load = Task<TrackPreferences?, Never>

    private struct State {
        var number = 0
        var entry: (number: Int, created: Date, load: Load)?
    }

    private let state = Mutex(State())

    /// The read in flight or done in the last five minutes, or a new one.
    func load(now: Date = .now, fetch: @escaping @Sendable () async throws -> TrackPreferences) -> Load {
        state.withLock { state in
            if let entry = state.entry, PlaybackPrefetchPolicy.isFresh(created: entry.created, now: now) { return entry.load }
            state.number += 1
            let number = state.number
            let load = Load { [self] in
                let value = try? await fetch()
                // a failed read must not stand in for a new one.
                if value == nil { drop(number) }
                return value
            }
            state.entry = (number, now, load)
            return load
        }
    }

    /// The preferences may have changed, so the next `load` asks the server.
    func clear() { state.withLock { $0.entry = nil } }

    private func drop(_ number: Int) {
        state.withLock { if $0.entry?.number == number { $0.entry = nil } }
    }
}

public enum TrackPreferenceChange: Sendable {
    case audioLanguage(String?)
    case subtitleLanguage(String?)
    case subtitleMode(SubtitleMode)
    case remember(Bool)

    public func applying(to preferences: TrackPreferences) -> TrackPreferences {
        var value = preferences
        switch self {
        case .audioLanguage(let language):
            value.audioLanguage = language
            value.playDefaultAudio = language == nil
        case .subtitleLanguage(let language): value.subtitleLanguage = language
        case .subtitleMode(let mode): value.subtitleMode = mode
        case .remember(let enabled):
            value.rememberAudio = enabled
            value.rememberSubtitles = enabled
        }
        return value
    }
}

extension JellyfinService {
    /// The preferences on the server now, for the settings page.
    public func trackPreferences() async throws -> TrackPreferences {
        // another app may have changed them, so an earlier read is dropped too.
        trackPreferenceMemory.clear()
        return try await fetchTrackPreferences()
    }

    // parity: player.prefetch
    /// Starts reading the preferences, or joins a read from the last five
    /// minutes. A title page calls this early, so Play does not wait for it.
    @discardableResult
    public func sharedTrackPreferences() -> Task<TrackPreferences?, Never> {
        trackPreferenceMemory.load { [self] in try await fetchTrackPreferences() }
    }

    /// The preferences for a playback that is ready to start. Nil means use
    /// the copy in `store`: the server failed, or it took longer than `limit`.
    /// A late answer still goes to `store`, for the next playback.
    @MainActor
    public func playbackTrackPreferences(store: TrackPreferenceStore,
                                         within limit: Duration = PlaybackPrefetchPolicy.trackPreferenceLimit) async -> TrackPreferences? {
        let load = sharedTrackPreferences()
        // nothing saved yet: starting without the server's answer would pick the wrong language.
        guard store.hasSavedPreferences else { return await load.value }
        if let answer = await TaskDeadline.value(of: load, within: limit) { return answer }
        Task {
            // asks again rather than reading `load`: settings may have changed them since.
            if let late = await sharedTrackPreferences().value { store.cache(late) }
        }
        return nil
    }

    private func fetchTrackPreferences() async throws -> TrackPreferences {
        let user = try await client.send(Paths.getCurrentUser).value
        guard let configuration = user.configuration else { throw URLError(.cannotParseResponse) }
        return Self.trackPreferences(configuration)
    }

    static func trackPreferences(_ configuration: UserConfiguration) -> TrackPreferences {
        TrackPreferences(
            audioLanguage: configuration.audioLanguagePreference,
            playDefaultAudio: configuration.isPlayDefaultAudioTrack ?? true,
            subtitleLanguage: configuration.subtitleLanguagePreference,
            subtitleMode: configuration.subtitleMode.flatMap { SubtitleMode(rawValue: $0.rawValue) } ?? .default,
            rememberAudio: configuration.isRememberAudioSelections ?? true,
            rememberSubtitles: configuration.isRememberSubtitleSelections ?? true
        )
    }

    public func setTrackPreference(_ change: TrackPreferenceChange) async throws {
        try await updateUserConfiguration { configuration in
            // change only the field(s) represented by the edited row.
            switch change {
            case .audioLanguage(let language):
                configuration.audioLanguagePreference = TrackLanguage.serverCode(language) ?? ""
                configuration.isPlayDefaultAudioTrack = language == nil
            case .subtitleLanguage(let language):
                configuration.subtitleLanguagePreference = TrackLanguage.serverCode(language) ?? ""
            case .subtitleMode(let mode):
                configuration.subtitleMode = SubtitlePlaybackMode(rawValue: mode.rawValue)
            case .remember(let enabled):
                configuration.isRememberAudioSelections = enabled
                configuration.isRememberSubtitleSelections = enabled
            }
        }
    }

    func updateUserConfiguration(_ change: @escaping @Sendable (inout UserConfiguration) -> Void) async throws {
        // a read that overlaps the write may hold the old values.
        defer { trackPreferenceMemory.clear() }
        try await userConfigurationWriter.update { [self] in
            let user = try await client.send(Paths.getCurrentUser).value
            guard var configuration = user.configuration else { throw URLError(.cannotParseResponse) }
            change(&configuration)
            try await client.send(Paths.updateUserConfiguration(userID: session.userID, configuration))
        }
    }
}
