@_exported import NavigatorPlayerCore
import CoreGraphics
import Foundation
import NavigatorKit
import Observation

#if canImport(UIKit)
import AVKit
import UIKit
#endif

/// Where playback is. `failed` carries a short kind for logs, never a URL.
public enum PlayerStatus: Equatable, Sendable {
    case idle
    case loading
    case playing
    case paused
    case ended
    case failed(String)

    public var isFailed: Bool {
        if case .failed = self { return true }
        return false
    }
}

/// An audio or subtitle track as the engine reports it.
public struct PlayerTrack: Identifiable, Hashable, Sendable {
    public var id: Int
    public var name: String?
    public var language: String?
    public var codec: String?
    public var isDefault: Bool
    public var isForced: Bool
    // parity: player.subtitle-external
    public var isExternal: Bool
    public var serverStreamIndex: Int?

    public init(id: Int, name: String?, language: String?, codec: String?, isDefault: Bool = false, isForced: Bool = false, isExternal: Bool = false, serverStreamIndex: Int? = nil) {
        self.id = id
        self.name = name
        self.language = language
        self.codec = codec
        self.isDefault = isDefault
        self.isForced = isForced
        self.isExternal = isExternal
        self.serverStreamIndex = serverStreamIndex
    }

    /// Captions a broadcaster hides in the picture (CEA-608 and CEA-708).
    public var isCaptions: Bool { codec == "eia_608" || codec == "eia_708" }

    public var selectionOption: TrackOption {
        TrackOption(id: id, language: language, codec: codec, title: name,
                    isDefault: isDefault, isForced: isForced, isExternal: isExternal, serverIndex: serverStreamIndex)
    }

    /// The label, detail and flag the drawer shows.
    public func display(index: Int) -> PlayerTrackDisplay {
        PlayerTrackLanguage.display(name: name, language: language, codec: codec, index: index)
    }
}

/// A picture subtitle the host draws over the video.
public struct PlayerSubtitleBitmap: Identifiable, @unchecked Sendable {
    public var id: String
    public var image: CGImage
    /// Normalized to the canvas, top-left origin.
    public var position: CGRect
    public var canvasSize: CGSize

    public init(id: String, image: CGImage, position: CGRect, canvasSize: CGSize) {
        self.id = id
        self.image = image
        self.position = position
        self.canvasSize = canvasSize
    }
}

/// What the system shows in Control Center and on the lock screen.
public struct PlayerNowPlaying: Sendable {
    public var title: String
    public var subtitle: String?
    public var artwork: URL?

    public init(title: String, subtitle: String? = nil, artwork: URL? = nil) {
        self.title = title
        self.subtitle = subtitle
        self.artwork = artwork
    }
}

/// Everything an engine needs to open one stream.
public struct PlayerLoadRequest: Sendable {
    public var url: URL
    public var headers: [String: String]
    public var startSeconds: Double
    public var externalSubtitles: [ExternalSubtitle]
    public var nowPlaying: PlayerNowPlaying
    public var autoplay: Bool
    /// A TV channel: it has no length, and the player can go back only as
    /// far as it has watched.
    public var isLive: Bool

    public init(url: URL, headers: [String: String] = [:], startSeconds: Double = 0, externalSubtitles: [ExternalSubtitle] = [], nowPlaying: PlayerNowPlaying, autoplay: Bool = true, isLive: Bool = false) {
        self.url = url
        self.headers = headers
        self.startSeconds = startSeconds
        self.externalSubtitles = externalSubtitles
        self.nowPlaying = nowPlaying
        self.autoplay = autoplay
        self.isLive = isLive
    }

    public init(session: PlaybackSession, nowPlaying: PlayerNowPlaying, autoplay: Bool = true) {
        self.init(
            url: session.url,
            headers: session.httpHeaders,
            startSeconds: session.startSeconds,
            externalSubtitles: session.externalSubtitles,
            nowPlaying: nowPlaying,
            autoplay: autoplay
        )
    }
}

/// The small surface the player UI drives. AetherEngine is the main
/// implementation; AVPlayer is the fallback. Implementations are
/// `@Observable`, so views re-render only for the values they read.
@MainActor
public protocol PlayerEngine: AnyObject, Observable {
    /// The device profile to ask the server for.
    var client: PlaybackClient { get }
    var status: PlayerStatus { get }
    /// The playback clock in seconds, about 10 Hz.
    var position: Double { get }
    var duration: Double { get }
    /// The end of the buffered range, in seconds.
    var buffered: Double { get }
    var hasFirstFrame: Bool { get }
    var isBuffering: Bool { get }
    var canSeek: Bool { get }
    var rate: Double { get }
    /// The highest speed this session supports.
    var maxRate: Double { get }
    var audioTracks: [PlayerTrack] { get }
    var subtitleTracks: [PlayerTrack] { get }
    var selectedAudioTrackID: Int? { get }
    var selectedSubtitleTrackID: Int? { get }
    /// Text subtitles due now, which the host draws in its own style.
    var subtitleText: String { get }
    /// Picture subtitles due now.
    var subtitleBitmaps: [PlayerSubtitleBitmap] { get }
    /// Chapters from the container.
    var chapters: [PlayerChapter] { get }
    /// Fit, fill or stretch the picture.
    var videoFit: PlayerVideoFit { get set }

    func load(_ request: PlayerLoadRequest) async throws
    func play()
    func pause()
    func seek(to seconds: Double) async
    func setRate(_ rate: Double)
    func selectAudioTrack(_ id: Int)
    /// Nil turns subtitles off.
    func selectSubtitleTrack(_ id: Int?)

    /// The viewer's subtitle timing in seconds, positive for later. See
    /// `PlayerSyncMath`. Reset to 0 by every new load.
    var subtitleDelay: Double { get }
    /// Whether the selected subtitle track can be retimed. Subtitles the
    /// system draws itself cannot.
    var supportsSubtitleDelay: Bool { get }
    func setSubtitleDelay(_ seconds: Double)
    /// The viewer's audio delay in seconds, positive for later.
    var audioDelay: Double { get }
    var supportsAudioDelay: Bool { get }
    func setAudioDelay(_ seconds: Double)
    /// The player's own volume, 0 to 1, under the system volume. It is for
    /// outputs that keep a volume of their own; see `SwipeVolume`.
    func setVolume(_ volume: Double)

    /// A preview frame for the scrub bar and chapter list, or nil for time only.
    func thumbnail(at seconds: Double, maxWidth: Int) async -> CGImage?
    /// Opens what the next `thumbnail(at:maxWidth:)` reads from, at the start
    /// of a scrub, so the first preview does not wait for a cold open.
    func prewarmThumbnails()
    func stop()

    /// The picture's size and rate, once the stream has said.
    var videoFacts: PlayerVideoFacts? { get }
    /// How far behind the broadcast playback is, in whole seconds. 0 at the
    /// live edge and for everything that is not live.
    var secondsBehindLive: Double { get }
    /// The times a live stream can seek to, or nil when it cannot go back.
    var liveRange: ClosedRange<Double>? { get }
    /// Goes up each time a live stream broke and only a new load can bring it back.
    var liveResets: Int { get }
    /// Back to what is on air now.
    func seekToLive() async

    #if canImport(UIKit)
    /// The view that shows the picture. Created once per engine.
    func makeVideoView() -> UIView
    /// Where the picture sits inside `bounds`, for placing picture subtitles.
    func pictureRect(in bounds: CGRect) -> CGRect
    /// The picture on screen, or nil when it cannot be read in time. Pause
    /// first: a paused picture reads at once.
    func lastPicture() async -> PlayerStill?
    /// The coded video size, for placing picture subtitles.
    var codedVideoSize: CGSize { get }
    /// A Picture in Picture controller for the current route, or nil.
    func makePictureInPictureController() -> AVPictureInPictureController?
    /// Tell the engine Picture in Picture started or stopped.
    func setPictureInPictureActive(_ active: Bool)
    /// A token that changes whenever a new PiP controller is needed.
    var pictureInPictureSourceID: Int { get }
    /// Tell the engine whether the AirPlay receiver the viewer picked
    /// shows video (a TV), as far as the host can tell.
    func setAirPlayReceiverShowsVideo(_ shows: Bool)
    #endif
}

public extension PlayerEngine {
    var isPlaying: Bool { status == .playing }
    var ended: Bool { status == .ended }
    var failed: Bool { status.isFailed }
    /// Speeds this session can play, from the shared list.
    var supportedSpeeds: [Double] { PlayerTimelineMath.speeds.filter { $0 <= maxRate + 0.001 } }

    // avplayer, the fallback, plays a live stream at its edge only.
    var secondsBehindLive: Double { 0 }
    var videoFacts: PlayerVideoFacts? { nil }
    var liveRange: ClosedRange<Double>? { nil }
    var liveResets: Int { 0 }
    func seekToLive() async {}

    #if canImport(UIKit)
    // avplayer hands the receiver the stream itself, so only aether needs to know
    func setAirPlayReceiverShowsVideo(_ shows: Bool) {}
    #endif
}

/// What the picture on screen is.
public struct PlayerVideoFacts: Equatable, Sendable {
    public var width: Int
    public var height: Int
    public var frameRate: Double?

    public init(width: Int, height: Int, frameRate: Double? = nil) {
        self.width = width
        self.height = height
        self.frameRate = frameRate
    }

    /// Such as "1080p · 60 fps". 4K goes by width, since a wide film has fewer lines.
    public var label: String {
        let size = width >= 3840 || height >= 2160 ? "4K" : "\(height)p"
        guard let frameRate, frameRate >= 1 else { return size }
        return "\(size) · \(Int(frameRate.rounded())) fps"
    }
}
