import Foundation

// Seerr (Jellyseerr, Overseerr) request rules, from lib/seerr.ts and
// lib/server/seerr/api.ts. The status codes and the state mapping must stay
// the same as the web app's.

/// Seerr's media availability codes. Overseerr used 6 for deleted; Seerr
/// moved that to 7 and uses 6 for blocklisted.
public enum SeerrMediaStatus {
    public static let unknown = 1
    public static let pending = 2
    public static let processing = 3
    public static let partial = 4
    public static let available = 5
    public static let blocklisted = 6
    public static let deleted = 7
}

/// Seerr's request codes.
public enum SeerrRequestStatus {
    public static let pending = 1
    public static let approved = 2
    public static let declined = 3
    public static let failed = 4
    public static let completed = 5
}

/// The permission bits that decide whether the Request pill shows.
public enum SeerrPermission {
    public static let admin = 2
    public static let request = 32
    public static let requestMovie = 262_144
    public static let requestTV = 524_288
}

public enum SeerrMediaType: String, Sendable {
    case movie
    case tv
}

/// What the title page shows, from most to least done.
public enum SeerrState: String, Sendable, Equatable {
    /// Everything is on the server.
    case available
    /// Some seasons are on the server, more can be requested.
    case partial
    /// Files are on their way right now.
    case downloading
    /// Approved or monitored, with nothing downloading yet.
    case processing
    /// Waiting for an admin to approve.
    case pending
    /// An admin declined the last request.
    case declined
    /// The download service rejected it.
    case failed
    /// An admin blocked this title.
    case blocked
    /// Nobody asked yet.
    case requestable
}

/// One request on a title, as far as the state rules read it.
public struct SeerrRequestInfo: Sendable, Equatable {
    public var id: Int
    public var status: Int?
    public var is4K: Bool
    /// The season numbers a show request covers. Nil when the request lists none.
    public var seasons: [Int]?

    public init(id: Int = 0, status: Int?, is4K: Bool = false, seasons: [Int]? = nil) {
        self.id = id
        self.status = status
        self.is4K = is4K
        self.seasons = seasons
    }
}

/// One entry of Seerr's live download list, which it reads from Radarr and
/// Sonarr every minute.
public struct SeerrDownload: Sendable, Equatable {
    public var status: String?
    /// The season of the episode on its way. Nil for a movie.
    public var season: Int?
    /// The file's bytes, and how many are still to come.
    public var size: Double?
    public var sizeLeft: Double?
    public var estimatedCompletion: Date?

    public init(status: String?, season: Int? = nil, size: Double? = nil, sizeLeft: Double? = nil, estimatedCompletion: Date? = nil) {
        self.status = status
        self.season = season
        self.size = size
        self.sizeLeft = sizeLeft
        self.estimatedCompletion = estimatedCompletion
    }
}

/// How far the downloads of a title or season are.
public struct SeerrProgress: Sendable, Equatable {
    /// 0 to 99. The last step is the import, after which the title reads as available.
    public var percent: Int
    /// Whole minutes until the last file is done, when the download client knows.
    public var minutesLeft: Int?

    public init(percent: Int, minutesLeft: Int? = nil) {
        self.percent = percent
        self.minutesLeft = minutesLeft
    }
}

public struct SeerrSeason: Sendable, Equatable, Identifiable {
    public var seasonNumber: Int
    public var name: String
    public var episodeCount: Int
    /// Never `blocked`. `partial` means some episodes are on the server.
    public var state: SeerrState
    /// The season's poster, or the show's when the season has none.
    public var poster: URL?
    public var progress: SeerrProgress?

    public var id: Int { seasonNumber }

    public init(seasonNumber: Int, name: String, episodeCount: Int, state: SeerrState, poster: URL? = nil, progress: SeerrProgress? = nil) {
        self.seasonNumber = seasonNumber
        self.name = name
        self.episodeCount = episodeCount
        self.state = state
        self.poster = poster
        self.progress = progress
    }

    /// Whether a new request can include this season.
    public var isOpen: Bool { state == .requestable || state == .declined || state == .failed }
}

/// Availability and request state of one title on the connected server.
public struct SeerrTitleStatus: Sendable, Equatable {
    public var state: SeerrState
    /// False when this Seerr user may not request this kind of title.
    public var canRequest: Bool
    /// Regular seasons only, for shows. Specials stay out, like Seerr's own season picker.
    public var seasons: [SeerrSeason]?
    /// Opens the title in Seerr's own web app.
    public var url: String
    public var progress: SeerrProgress?
    /// TMDB's poster, for a title whose own source has none.
    public var poster: URL?

    public init(state: SeerrState, canRequest: Bool, seasons: [SeerrSeason]? = nil, url: String, progress: SeerrProgress? = nil, poster: URL? = nil) {
        self.state = state
        self.canRequest = canRequest
        self.seasons = seasons
        self.url = url
        self.progress = progress
        self.poster = poster
    }

    /// The seasons a new request can still include.
    public var openSeasons: [SeerrSeason] { seasons?.filter(\.isOpen) ?? [] }

    /// The state the Request pill shows. A show follows its seasons: with
    /// some left to ask for it reads `partial` even when another season is
    /// requested, and otherwise as far as its furthest request got.
    public func displayState(for type: SeerrMediaType) -> SeerrState {
        guard type == .tv, let seasons, !seasons.isEmpty, state != .available, state != .blocked else { return state }
        let inFlight: [SeerrState] = [.downloading, .processing, .pending]
        guard openSeasons.isEmpty else { return inFlight.contains(state) ? .partial : state }
        let states = Set(seasons.map(\.state))
        if let furthest = inFlight.first(where: { $0 == state || states.contains($0) }) { return furthest }
        // some episodes are missing, but seerr has nothing left to request
        return state == .partial ? .available : state
    }

    /// Whether the pill can send a request.
    public func isRequestable(for type: SeerrMediaType) -> Bool {
        canRequest && seerrStateRequestable(displayState(for: type)) && (type == .movie || !openSeasons.isEmpty)
    }
}

/// A saved Seerr connection. The cookie or key in `secret` goes in the
/// Keychain with the rest.
public struct SeerrSession: Codable, Sendable, Equatable {
    public enum Method: String, Codable, Sendable {
        case account
        case key
    }

    public var server: String
    public var method: Method
    /// The `connect.sid` value for an account, or the API key.
    public var secret: String
    public var userId: Int
    public var userName: String
    public var permissions: Int

    public init(server: String, method: Method, secret: String, userId: Int, userName: String, permissions: Int) {
        self.server = server
        self.method = method
        self.secret = secret
        self.userId = userId
        self.userName = userName
        self.permissions = permissions
    }
}

/// A failed Seerr call, with the sentence to show.
public struct SeerrError: LocalizedError, Equatable, Sendable {
    public var message: String
    /// The HTTP status, or 0 when none came back.
    public var status: Int
    /// Seerr no longer accepts the saved sign-in.
    public var isExpired: Bool

    public init(_ message: String, status: Int = 0, isExpired: Bool = false) {
        self.message = message
        self.status = status
        self.isExpired = isExpired
    }

    public var errorDescription: String? { message }
}

// MARK: State rules

/// The state a non-4K request list reports, newest request first.
private func requestState(_ requests: [SeerrRequestInfo], season: Int?) -> SeerrState? {
    // 4K requests are Seerr's separate 4K library, which Navigator does not ask for
    let relevant = requests.filter { request in
        guard !request.is4K else { return false }
        guard let season, let seasons = request.seasons else { return true }
        return seasons.contains(season)
    }
    for request in relevant {
        if request.status == SeerrRequestStatus.pending { return .pending }
        if request.status == SeerrRequestStatus.approved { return .processing }
    }
    return switch relevant.first?.status {
    case SeerrRequestStatus.declined: .declined
    case SeerrRequestStatus.failed: .failed
    default: nil
    }
}

/// True when a file is on its way. The list also holds paused, queued and
/// failed downloads, so a list that isn't empty is not enough. "completed" is
/// a finished file on its way into the library.
public func seerrDownloading(_ downloads: [SeerrDownload], season: Int? = nil) -> Bool {
    downloads.contains { download in
        (download.status == "downloading" || download.status == "completed") && (season == nil || download.season == season)
    }
}

/// The share of the queued bytes that arrived, over every file of the title or
/// season. Nil when nothing is on its way or no size is known. Files that wait
/// their turn count too, so a season does not run from 0 to 100 once per episode.
public func seerrProgress(_ downloads: [SeerrDownload], season: Int? = nil, now: Date = .now) -> SeerrProgress? {
    guard seerrDownloading(downloads, season: season) else { return nil }
    var size = 0.0
    var left = 0.0
    var done: Date?
    for download in downloads where season == nil || download.season == season {
        guard ["downloading", "completed", "queued", "paused"].contains(download.status),
              let bytes = download.size, let remaining = download.sizeLeft, bytes > 0 else { continue }
        size += bytes
        left += min(bytes, max(0, remaining))
        if let end = download.estimatedCompletion { done = max(done ?? end, end) }
    }
    guard size > 0 else { return nil }
    let minutes = done.map { ($0.timeIntervalSince(now) / 60).rounded(.up) } ?? 0
    // a stalled client can report an end years away, which is no estimate
    return SeerrProgress(percent: min(99, Int((size - left) * 100 / size)),
                         minutesLeft: minutes > 0 && minutes < 1_000_000 ? Int(minutes) : nil)
}

/// Maps Seerr's media status, request list (newest first) and live downloads
/// onto one state. Requests win over unknown so a fresh request shows as
/// pending before Seerr updates the media row. Processing only means Radarr
/// or Sonarr has the title, such as a season that airs next year, so it never
/// reads as downloading. `season` reads one season of a show.
public func seerrState(_ status: Int?, requests: [SeerrRequestInfo] = [], season: Int? = nil,
                       downloads: [SeerrDownload] = []) -> SeerrState {
    if status == SeerrMediaStatus.available { return .available }
    if status == SeerrMediaStatus.blocklisted { return .blocked }
    if status == SeerrMediaStatus.partial, season == nil { return .partial }
    // a download wins over the media row: seerr's jellyfin scan resets a monitored season to unknown
    // until its next sonarr scan, even while that season downloads
    if seerrDownloading(downloads, season: season) { return .downloading }
    let fromRequests = requestState(requests, season: season)
    switch status {
    case SeerrMediaStatus.processing: return fromRequests == .pending ? .pending : .processing
    case SeerrMediaStatus.pending: return fromRequests ?? .pending
    // seerr takes no new request for a season that is partly on the server, so it isn't offered
    case SeerrMediaStatus.partial: return fromRequests == .pending || fromRequests == .processing ? fromRequests ?? .partial : .partial
    default: return fromRequests ?? .requestable
    }
}

public func seerrCanRequest(permissions: Int, type: SeerrMediaType) -> Bool {
    func has(_ bit: Int) -> Bool { permissions & bit == bit }
    return has(SeerrPermission.admin) || has(SeerrPermission.request)
        || has(type == .movie ? SeerrPermission.requestMovie : SeerrPermission.requestTV)
}

/// True when the Request pill can send a new request for this state.
public func seerrStateRequestable(_ state: SeerrState) -> Bool {
    state == .requestable || state == .partial || state == .declined || state == .failed
}

// MARK: Server address

/// Accepts `192.168.1.20:5055`, `https://requests.example.com/` and the
/// same with `/api/v1`. A bare host gets http, as Seerr serves on the home
/// network. Keeps a reverse-proxy path and drops the query and a trailing slash.
public func normalizeSeerrServer(_ input: String) throws -> String {
    let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty, trimmed.count <= 2048 else { throw SeerrError("Enter your Seerr server address.") }
    let hasScheme = trimmed.range(of: #"^[a-z][a-z\d+.-]*://"#, options: [.regularExpression, .caseInsensitive]) != nil
    guard var components = URLComponents(string: hasScheme ? trimmed : "http://\(trimmed)"),
          let scheme = components.scheme?.lowercased(), scheme == "http" || scheme == "https",
          let host = components.host, !host.isEmpty else {
        throw SeerrError("Enter a valid server address, such as 192.168.1.20:5055.")
    }
    components.scheme = scheme
    components.query = nil
    components.fragment = nil
    components.user = nil
    components.password = nil
    var path = components.path
    if let api = path.range(of: #"/api/v1(/.*)?$"#, options: [.regularExpression, .caseInsensitive]) {
        path.removeSubrange(api)
    }
    while path.hasSuffix("/") { path.removeLast() }
    components.path = path
    guard let text = components.string else { throw SeerrError("Enter a valid server address, such as 192.168.1.20:5055.") }
    return text
}
