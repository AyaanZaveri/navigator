#if os(iOS)
import AVFoundation
import AVKit
import NavigatorPlayer
import SwiftUI

/// Whether AirPlay receivers are nearby and whether one plays now. The
/// button shows only when there is somewhere to send the video, as the
/// system players do.
@MainActor
@Observable
final class PlayerAirPlayRoutes {
    /// A receiver other than this device is on the network.
    private(set) var available = false
    /// Sound (and, on the native route, the picture) goes to a receiver.
    private(set) var active = false

    @ObservationIgnored private let detector = AVRouteDetector()
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private weak var engine: (any PlayerEngine)?

    init() {
        // detection costs battery, so it runs only while the player is open
        detector.isRouteDetectionEnabled = true
        available = detector.multipleRoutesDetected
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: .AVRouteDetectorMultipleRoutesDetectedDidChange, object: detector, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh() }
        })
        observers.append(center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh() }
        })
        refresh()
    }

    func attach(_ engine: (any PlayerEngine)?) {
        self.engine = engine
        engine?.setAirPlayReceiverShowsVideo(active)
    }

    func stop() {
        detector.isRouteDetectionEnabled = false
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
    }

    private func refresh() {
        available = detector.multipleRoutesDetected
        let airPlay = AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .airPlay }
        guard airPlay != active else { return }
        active = airPlay
        // ios reports every airplay output alike, so assume a tv: the picker
        // lists video receivers first, and a wrong guess for a homepod only
        // drops a dolby vision enhancement layer the device was showing anyway
        engine?.setAirPlayReceiverShowsVideo(airPlay)
    }
}

// parity: player.airplay
/// Compact AirPlay button slot for use inside the grouped top-bar `[PiP | AirPlay]` pill.
struct PlayerAirPlaySlot: View {
    let routes: PlayerAirPlayRoutes
    let width: CGFloat
    let height: CGFloat
    let iconSize: CGFloat
    let visible: Bool
    let onInteract: () -> Void

    @State private var picker = RoutePickerHandle()

    var body: some View {
        Button {
            guard visible else { return }
            PlayerHaptics.selection()
            onInteract()
            picker.present()
        } label: {
            Image(systemName: "airplayvideo")
                .font(.system(size: iconSize - 2, weight: .semibold))
                .foregroundStyle(routes.active ? Color.accentColor : Color.white)
                .opacity(visible ? 1 : 0)
                .animation(PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
                .frame(width: width, height: height)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .frame(minWidth: width, minHeight: max(44, height))
        .contentShape(Rectangle())
        .background(
            RoutePickerView(handle: picker)
                .frame(width: height, height: height)
                .opacity(0.011)
                .allowsHitTesting(false)
        )
        .allowsHitTesting(visible)
        .accessibilityLabel(routes.active ? "AirPlay, playing to another device" : "AirPlay")
        .accessibilityHidden(!visible)
        .accessibilityIdentifier("player-airplay")
    }
}

/// Holds the system picker so the glass button can open it.
@MainActor
final class RoutePickerHandle {
    weak var view: AVRoutePickerView?

    func present() {
        // the picker's only public trigger is its own button
        let button = view?.subviews.lazy.compactMap { $0 as? UIButton }.first
        button?.sendActions(for: .touchUpInside)
    }
}

private struct RoutePickerView: UIViewRepresentable {
    let handle: RoutePickerHandle

    func makeUIView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.prioritizesVideoDevices = true
        view.tintColor = .clear
        view.activeTintColor = .clear
        view.isAccessibilityElement = false
        view.accessibilityElementsHidden = true
        handle.view = view
        return view
    }

    func updateUIView(_ view: AVRoutePickerView, context: Context) {
        handle.view = view
    }
}
#endif
