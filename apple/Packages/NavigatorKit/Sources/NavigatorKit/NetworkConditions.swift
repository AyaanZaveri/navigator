import Foundation
import Network

/// Low Data Mode and cellular, from the system's network path.
public final class NetworkConditions: @unchecked Sendable {
    public static let shared = NetworkConditions()

    private let monitor = NWPathMonitor()
    private let lock = NSLock()
    private var constrained = false
    private var expensive = false
    private var connected = true

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            self.lock.withLock {
                self.constrained = path.isConstrained
                self.expensive = path.isExpensive
                self.connected = path.status == .satisfied
            }
        }
        monitor.start(queue: DispatchQueue(label: "navigator.prefetch.network", qos: .utility))
    }

    /// Low Data Mode is on.
    public var isConstrained: Bool { lock.withLock { constrained } }
    /// Some network is there. It may still not reach the server.
    public var isConnected: Bool { lock.withLock { connected } }
    /// Cellular or a personal hotspot.
    public var isExpensive: Bool { lock.withLock { expensive } }
}
