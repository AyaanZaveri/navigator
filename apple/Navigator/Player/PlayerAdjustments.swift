import NavigatorKit
import NavigatorPlayer
import SwiftUI
#if os(iOS)
import AVFAudio
import MediaPlayer
import UIKit
#endif

/// What a vertical swipe on the video changes: brightness on the leading
/// half, volume on the trailing half, as in most mobile players.
enum PlayerAdjustKind: Equatable {
    case brightness
    case volume
}

#if os(iOS)
// parity: player.brightness-volume
/// Screen brightness and media volume from vertical swipes on the video.
///
/// Brightness is the screen's own, so it goes back to the value from before
/// the first swipe when the player closes or the app leaves the foreground.
/// The player keeps the level the viewer chose and puts it back when the
/// app or a player comes back within two hours, so the next swipe starts
/// where the last one ended. Volume is the system media volume and stays, like the
/// hardware buttons. It is set through a hidden `MPVolumeView`, which also
/// keeps the system volume HUD away while the player draws its own. An
/// output with a volume of its own ignores the system's, as some Bluetooth
/// speakers and car systems do; there the player plays quieter instead
/// (`SwipeVolume`).
@MainActor
@Observable
final class PlayerAdjustments {
    /// The value being changed, while a swipe runs and a moment after.
    private(set) var kind: PlayerAdjustKind?
    /// 0 to 1.
    private(set) var level: Double = 0

    @ObservationIgnored private var startLevel = 0.0
    @ObservationIgnored private var originalBrightness: Double?
    @ObservationIgnored private var hideTask: Task<Void, Never>?
    @ObservationIgnored private var endStop = HapticEndStop()
    /// The last volume this player set, and when. The system reports a new
    /// volume a moment after the slider changes it, so a swipe that starts
    /// right after another one reads this instead.
    @ObservationIgnored private var lastVolume: (value: Double, at: TimeInterval)?
    /// The last brightness this player set, and when, for the same reason.
    @ObservationIgnored private var lastBrightness: (value: Double, at: TimeInterval)?
    // the view, not its slider: the system hides and lays out the slider
    // again when the audio output changes, so it is looked up for each change.
    @ObservationIgnored weak var volumeView: MPVolumeView?
    /// Whose own volume a swipe changes when the output keeps one.
    @ObservationIgnored private weak var engine: (any PlayerEngine)?
    @ObservationIgnored private var volume = SwipeVolume()
    /// The player took over because the system's slider was off, not because
    /// the output ignored it.
    @ObservationIgnored private var sliderWasOff = false
    /// The level the running swipe last asked for.
    @ObservationIgnored private var wantedVolume = 0.0
    @ObservationIgnored private var settleTask: Task<Void, Never>?
    @ObservationIgnored private var routeObserver: (any NSObjectProtocol)?

    /// The brightness the viewer chose in a player. Every player shares it,
    /// so a new episode keeps it too.
    private static var chosenBrightness: Double?
    /// The system brightness the player last gave back. If the screen no
    /// longer shows it, the viewer changed it outside the player (Control
    /// Center, Settings), and that choice wins over the player's.
    private static var restoredBrightness: Double?
    /// When the player gave it back.
    private static var restoredAt: Date?

    /// A full sweep takes three quarters of the video's height, so the whole
    /// range fits in one swipe that starts near either edge.
    static let travelFraction = 0.75
    /// The level shows this long after the finger lifts.
    static let lingerSeconds = 0.6
    /// How long the value this player set wins over the system's reading.
    static let settleSeconds = 1.0
    /// How long a chosen brightness waits for the next player. The app can
    /// stay in memory for days, and last night's dim screen is too dark at noon.
    static let keepBrightnessSeconds = 2.0 * 60 * 60

    /// The engine on screen. The next episode's engine starts at full
    /// volume, so it takes over the level the last one had.
    func attach(_ engine: any PlayerEngine) {
        guard self.engine !== engine else { return }
        self.engine = engine
        if volume.usesPlayer { engine.setVolume(volume.gain) }
        guard routeObserver == nil else { return }
        routeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main
        ) { [weak self] note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt)
                .flatMap(AVAudioSession.RouteChangeReason.init(rawValue:))
            // a category change is the same output, often from the app's own session setup.
            guard reason != .categoryChange else { return }
            MainActor.assumeIsolated { self?.outputChanged() }
        }
    }

    isolated deinit {
        if let routeObserver { NotificationCenter.default.removeObserver(routeObserver) }
    }

    private func outputChanged() {
        settleTask?.cancel()
        settleTask = nil
        lastVolume = nil
        sliderWasOff = false
        if volume.usesPlayer { engine?.setVolume(1) }
        volume.outputChanged()
    }

    func begin(_ kind: PlayerAdjustKind) {
        hideTask?.cancel()
        // the slider is off for a moment while an output connects; it is back, so use it.
        if kind == .volume, sliderWasOff, volumeView.flatMap(Self.slider(in:))?.isEnabled == true { outputChanged() }
        self.kind = kind
        startLevel = current(kind)
        level = startLevel
        endStop = HapticEndStop()
    }

    /// `fraction` is the travel since the swipe began, as a share of the
    /// video's height; up is positive. Returns true when the level has just
    /// hit 0 or 1, so the player can mark the stop with a haptic.
    @discardableResult
    func update(fraction: Double) -> Bool {
        guard let kind else { return false }
        let next = min(1, max(0, startLevel + fraction / Self.travelFraction))
        // checked before the no-change guard: pushing on from a level that is
        // already at the end still says so once.
        let stopped = endStop.reached(next)
        guard next != level else { return stopped }
        level = apply(kind, next)
        return stopped
    }

    func end() {
        hideTask?.cancel()
        hideTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(Self.lingerSeconds))
            guard !Task.isCancelled else { return }
            self?.kind = nil
        }
    }

    /// Gives the screen back the brightness it had before the first swipe.
    func restoreBrightness() {
        // with no screen to set, keep the value: dropping it would leave the device dim.
        guard let originalBrightness, let screen = Self.screen else { return }
        screen.brightness = originalBrightness
        Self.restoredBrightness = originalBrightness
        Self.restoredAt = .now
        self.originalBrightness = nil
        lastBrightness = nil
    }

    /// Puts back the brightness the viewer chose, when the player opens or
    /// the app returns to the foreground with the player open.
    func reapplyChosenBrightness() {
        guard let chosen = Self.chosenBrightness, let screen = Self.screen else { return }
        if originalBrightness == nil, let restored = Self.restoredBrightness, let restoredAt = Self.restoredAt {
            // a wall clock on purpose: it runs on while the device sleeps.
            let away = Date.now.timeIntervalSince(restoredAt)
            if abs(Double(screen.brightness) - restored) > 0.05 || away > Self.keepBrightnessSeconds {
                Self.chosenBrightness = nil
                return
            }
        }
        if originalBrightness == nil { originalBrightness = Double(screen.brightness) }
        screen.brightness = chosen
    }

    private func current(_ kind: PlayerAdjustKind) -> Double {
        switch kind {
        case .brightness:
            if let lastBrightness, ProcessInfo.processInfo.systemUptime - lastBrightness.at < Self.settleSeconds {
                return lastBrightness.value
            }
            // the screen's own value, not the chosen one: auto-brightness moves on after a swipe. a bar
            // that still stood at full on a screen the system had dimmed ignored every swipe up.
            return Double(Self.screen?.brightness ?? 0.5)
        case .volume:
            if let lastVolume, ProcessInfo.processInfo.systemUptime - lastVolume.at < Self.settleSeconds {
                return lastVolume.value
            }
            return volume.heard(system: Self.systemVolume)
        }
    }

    /// Applies `value` and returns the level to show.
    private func apply(_ kind: PlayerAdjustKind, _ value: Double) -> Double {
        switch kind {
        case .brightness:
            guard let screen = Self.screen else { return value }
            if originalBrightness == nil { originalBrightness = Double(screen.brightness) }
            screen.brightness = value
            Self.chosenBrightness = value
            lastBrightness = (value, ProcessInfo.processInfo.systemUptime)
            return value
        case .volume:
            return applyVolume(value)
        }
    }

    private func applyVolume(_ value: Double) -> Double {
        let system = Self.systemVolume
        let slider = volumeView.flatMap(Self.slider(in:))
        // the system turns its slider off when the output has no volume to set.
        if !volume.usesPlayer, slider?.isEnabled != true {
            volume.useThePlayer(wanted: value, system: system)
            sliderWasOff = true
        }
        wantedVolume = value
        guard let target = volume.ask(value, system: system), let slider else {
            lastVolume = nil
            engine?.setVolume(volume.gain)
            return volume.heard(system: system)
        }
        slider.value = Float(target)
        // setting the value alone only moves the slider on current iOS;
        // the value-changed action is what changes the system volume.
        slider.sendActions(for: .valueChanged)
        lastVolume = (target, ProcessInfo.processInfo.systemUptime)
        checkOutputFollows(before: system)
        return value
    }

    /// The slider reports no error when the output ignores it, so read the
    /// system volume back a moment later.
    private func checkOutputFollows(before: Double) {
        guard settleTask == nil else { return }
        settleTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(SwipeVolume.settleSeconds / 2))
            // a level asked for just now has not had its time yet, so judge by this one.
            guard !Task.isCancelled, let asked = self?.wantedVolume else { return }
            try? await Task.sleep(for: .seconds(SwipeVolume.settleSeconds / 2))
            guard !Task.isCancelled, let self else { return }
            settleTask = nil
            let system = Self.systemVolume
            // the higher of the two: a finger that went down and back up proves nothing.
            guard volume.settle(wanted: max(asked, wantedVolume), before: before, system: system) else { return }
            _ = volume.ask(wantedVolume, system: system)
            lastVolume = nil
            engine?.setVolume(volume.gain)
        }
    }

    /// The session's reading is the system volume itself; the slider can
    /// hold a stale value while it is off screen.
    private static var systemVolume: Double { Double(AVAudioSession.sharedInstance().outputVolume) }

    /// The slider can sit deeper than the first level (iPadOS nests it), so
    /// search the whole tree.
    private static func slider(in view: UIView) -> UISlider? {
        for subview in view.subviews {
            if let slider = subview as? UISlider { return slider }
            if let slider = slider(in: subview) { return slider }
        }
        return nil
    }

    private static var screen: UIScreen? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        // an inactive scene (Control Center half open, a Slide Over app in
        // front) still owns the screen.
        return (scenes.first { $0.activationState == .foregroundActive }
            ?? scenes.first { $0.activationState == .foregroundInactive })?
            .screen
    }
}

/// An `MPVolumeView` kept on screen but invisible. Its slider is the only
/// public way to set the system volume, and while one is on screen iOS does
/// not draw its own volume HUD.
struct PlayerVolumeHost: UIViewRepresentable {
    let adjustments: PlayerAdjustments
    let engine: (any PlayerEngine)?

    func makeUIView(context: Context) -> MPVolumeView {
        let view = MPVolumeView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        // fully transparent views count as hidden, and then the system HUD comes back.
        view.alpha = 0.01
        view.isUserInteractionEnabled = false
        view.accessibilityElementsHidden = true
        adjustments.volumeView = view
        return view
    }

    func updateUIView(_ view: MPVolumeView, context: Context) {
        if let engine { adjustments.attach(engine) }
    }
}

/// The level shown in the status pill while a swipe changes it.
struct PlayerAdjustLevel: View {
    let kind: PlayerAdjustKind
    let level: Double

    var body: some View {
        HStack(spacing: 10) {
            PlayerIconView(icon: icon, size: 15)
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.28))
                Capsule().fill(.white)
                    .frame(width: max(4, Self.barWidth * level))
                    .opacity(level > 0 ? 1 : 0)
            }
            .frame(width: Self.barWidth, height: 4)
        }
        .padding(.vertical, 4)
    }

    static let barWidth = 96.0

    private var icon: PlayerIcon {
        switch kind {
        case .brightness: .brightness
        case .volume: level <= 0 ? .volumeMuted : level < 0.5 ? .volumeLow : .volume
        }
    }
}
#endif
