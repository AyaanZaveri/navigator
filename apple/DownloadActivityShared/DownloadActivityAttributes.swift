#if os(iOS)
import ActivityKit
import Foundation

/// The downloads Live Activity: one card for every file on its way. The app
/// and the widget extension both compile this file.
///
/// iOS suspends the app soon after it leaves the screen, while the transfer
/// goes on in the system. No update can arrive then, so the state carries a
/// projection (`runsFrom`, `endsAt`) that the system can animate by itself,
/// and constants. Do not add a value that is wrong a minute later, such as a
/// percent or the bytes received.
struct DownloadActivityAttributes: ActivityAttributes {
    /// Opens Downloads. Only the activity sends it, so the app registers no scheme.
    static let link = URL(string: "navigator://downloads")!

    /// Width over height of each picture in the state's image. They share one height.
    static let posterAspect: CGFloat = 2 / 3
    static let backdropAspect: CGFloat = 1.14

    struct ContentState: Codable, Hashable {
        enum Phase: String, Codable {
            case downloading
            /// No network that the downloads may use.
            case waiting
            case paused
            case failed
            case finished
        }

        var phase: Phase
        /// While waiting: Wi-Fi is there, but it has Low Data Mode on.
        var isLowData: Bool?
        /// The movie or show, such as "Severance". "3 downloads" for files of several titles.
        var title: String
        /// "S2 E3" for one episode, "3 episodes" for one show. Nil for a movie or a mixed batch.
        var detail: String?
        /// Every file in this batch, with the finished ones.
        var fileCount: Int
        var finishedCount: Int
        /// The size of the whole batch. Nil when no length is known.
        var totalBytes: Int64?
        /// Progress when this state was sent, from 0 to 1.
        var fraction: Double
        /// When a transfer at today's speed would have started and will end.
        /// Set only while downloading at a known speed.
        var runsFrom: Date?
        var endsAt: Date?
        /// Tiny posters, side by side in one image of about 2 KB. One file
        /// header instead of three leaves more room for the pictures. The
        /// extension has no network, and the whole activity must stay under 4 KB.
        /// The card draws these only when it cannot read `artwork`.
        var posters: Data?
        /// The same pictures in full size: a file in `DownloadActivityArtwork`.
        /// Nil in a build that has no App Group.
        var artwork: String?
        /// How many posters the image holds, from 1 to 3. The first is in front.
        var posterCount = 1
        /// One title's image can also hold its backdrop, to the right of the
        /// poster. See `posterAspect` and `backdropAspect`.
        var hasBackdrop: Bool?

        /// Files of a batch that ended without them.
        var failedCount: Int { phase == .failed ? max(1, fileCount - finishedCount) : 0 }

        /// The range a `ProgressView(timerInterval:)` runs through.
        var projection: ClosedRange<Date>? {
            guard phase == .downloading, let runsFrom, let endsAt, runsFrom < endsAt else { return nil }
            return runsFrom...endsAt
        }
    }
}
#endif
