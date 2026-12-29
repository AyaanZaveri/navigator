import Foundation
import Network

/// Why a file that is on its way does not move.
public enum DownloadWait: String, Codable, Sendable {
    /// No Wi-Fi. Cellular and a personal hotspot do not count.
    case wifi
    /// The Wi-Fi network has Low Data Mode on.
    case lowData
    /// The last try failed, and the next one has a start time.
    case retry
    /// iOS stopped the transfer, as when you force quit the app. No task is
    /// left, so it goes on only when something resumes it.
    case interrupted
}

/// Watches the network that downloads may use.
///
/// iOS never calls `taskIsWaitingForConnectivity` for a background session,
/// so without this a file with no Wi-Fi looks like one that downloads.
final class DownloadNetworkMonitor: Sendable {
    // the downloads never use cellular. without it in the path, a phone on
    // both still reports its wi-fi.
    private let monitor = NWPathMonitor(prohibitedInterfaceTypes: [.cellular])

    init(onChange: @escaping @MainActor (DownloadWait?) -> Void) {
        monitor.pathUpdateHandler = { path in
            let wait = Self.wait(isSatisfied: path.status == .satisfied, isExpensive: path.isExpensive,
                                 isConstrained: path.isConstrained)
            Task { @MainActor in onChange(wait) }
        }
        monitor.start(queue: DispatchQueue(label: "navigator.downloads.network", qos: .utility))
    }

    deinit { monitor.cancel() }

    /// The same rules as the session's configuration.
    static func wait(isSatisfied: Bool, isExpensive: Bool, isConstrained: Bool) -> DownloadWait? {
        guard isSatisfied, !isExpensive else { return .wifi }
        return isConstrained ? .lowData : nil
    }
}
