#if os(iOS)
import NavigatorKit
import SwiftUI
import UIKit

/// Where one title's download stands. The ring, button labels and VoiceOver
/// all read this, so every surface names a state the same way.
enum DownloadPhase: Equatable {
    /// Not saved: the ring shows an arrow.
    case none
    /// Between the tap and the first byte, while the app checks permission
    /// and resolves the file.
    case preparing
    /// In line behind other files, or before its first byte.
    case queued
    /// Nothing can move until the reason goes away.
    case waiting(DownloadWait)
    /// The fraction is nil while the server has not reported a length.
    case transferring(Double?)
    case paused(Double?)
    case failed
    case ready

    init(_ record: DownloadRecord?, preparing: Bool = false) {
        guard let record else {
            self = preparing ? .preparing : .none
            return
        }
        let fraction = DownloadDisplay.fraction(record)
        switch record.state {
        case .queued: self = .queued
        // iOS stopped it and no task is left, so it stands still like a paused file
        case .waiting where record.wait == .interrupted: self = .paused(fraction)
        case .waiting: self = .waiting(record.wait ?? .wifi)
        case .transferring: self = .transferring(fraction)
        case .paused: self = .paused(fraction)
        case .failed: self = .failed
        case .ready: self = .ready
        }
    }

    /// The filled part of the ring. Nil means the length of the wait is
    /// unknown, so the ring spins instead.
    var fraction: Double? {
        switch self {
        case .none, .failed: 0
        case .preparing, .queued, .waiting: nil
        case let .transferring(fraction): fraction
        case let .paused(fraction): fraction ?? 0
        case .ready: 1
        }
    }

    /// Whole percent, rounded down and held at 99 until the file is ready,
    /// so the ring never reads 100 before the check appears.
    var percent: Int? {
        switch self {
        case let .transferring(fraction?), let .paused(fraction?):
            min(99, Int((fraction * 100).rounded(.down)))
        default: nil
        }
    }

    /// The short status, in sentence case.
    var label: String {
        switch self {
        case .none: "Download"
        case .preparing: "Starting"
        case .queued: "Queued"
        // "network" was wrong on cellular, where the phone has one
        case .waiting(.wifi), .waiting(.interrupted): "Waiting for Wi-Fi"
        case .waiting(.lowData): "Low Data Mode is on"
        case .waiting(.retry): "Trying again soon"
        case .transferring: "Downloading"
        case .paused: "Paused"
        case .failed: "Download failed"
        case .ready: "Downloaded"
        }
    }

    /// Shimmer marks a wait whose length is unknown. The ring takes over
    /// once there is real progress.
    var shimmers: Bool {
        switch self {
        case .preparing, .queued, .waiting, .transferring(nil): true
        default: false
        }
    }

    /// The status VoiceOver reads, with the percent when there is one.
    var spokenValue: String {
        percent.map { "\(label), \($0) percent" } ?? label
    }

    var isActive: Bool {
        switch self {
        case .preparing, .queued, .waiting, .transferring: true
        default: false
        }
    }
}

/// The one download control: a ring that fills with the transfer and holds
/// a glyph for each state (arrow, percent, stop, alert, check). The same
/// ring appears on the title button, episode cards, stream rows and in
/// Downloads.
///
/// Rings 32 points and larger show the percent inside; smaller rings stay
/// empty and the surrounding label carries the number. When a download
/// finishes while the ring is on screen, the ring closes and the check
/// swaps in, in the ring's own color: the check is the signal, so the ring
/// adds no accent color or glow beside the text it sits in. Reduce Motion
/// cross-fades the glyph without scale or blur and fills the arc without
/// easing.
///
/// The ring is decorative for VoiceOver: label the control that holds it and
/// use `DownloadPhase.spokenValue` for its value.
// parity: downloads.screen
struct DownloadRing: View {
    let phase: DownloadPhase
    var diameter: CGFloat = 36
    /// The arc and glyph color before the file is ready.
    var tint: Color = Palette.foreground
    /// The faint full circle behind the arc.
    var track: Color?
    /// The arc's width. By default 2.5 points on rings 32 points and
    /// larger, 2 points below that. A ring set in a line of text takes the
    /// text's stroke weight instead.
    var stroke: CGFloat?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var lineWidth: CGFloat { stroke ?? (diameter >= 32 ? 2.5 : 2) }
    private var showsNumber: Bool { diameter >= 32 }
    private var iconSize: CGFloat { (diameter * 0.5).rounded() }
    private var stopSide: CGFloat { (diameter * 0.32 * 2).rounded() / 2 }
    /// About 11 points in a 36-point ring: two digits fill half its width.
    private var numberSize: CGFloat { (diameter * 0.3).rounded() }

    /// Moves the digits so their middle, half the cap height above the
    /// baseline, sits on the ring's center instead of the line box's.
    private var numberOffset: CGFloat {
        guard let font = UIFont(name: NavigatorFace.semibold.rawValue, size: numberSize) else { return 0 }
        let boxCenter = (font.ascender + font.descender) / 2
        return boxCenter - font.capHeight / 2
    }

    /// A glyph has 80% of the ring's line, so the arrow and check read at the
    /// ring's weight instead of thinning out at small sizes.
    private var signStroke: StrokeStyle {
        StrokeStyle(lineWidth: lineWidth * 0.8, lineCap: .round, lineJoin: .round)
    }

    private var trackColor: Color {
        phase == .failed ? Palette.destructive : track ?? tint.opacity(0.18)
    }

    // the circles and the signs all fill one frame. ios moves each frame to whole pixels
    // by itself, so a smaller frame for a sign put the check beside the ring's middle
    var body: some View {
        ZStack {
            Circle()
                .inset(by: lineWidth / 2)
                .stroke(trackColor, lineWidth: lineWidth)
            if phase == .none || phase == .failed {
                // no arc once a download is cancelled, removed or failed. the arc fades out where
                // it stands; winding it back to zero read as the file un-downloading
            } else if let fraction = phase.fraction {
                Circle()
                    .inset(by: lineWidth / 2)
                    .trim(from: 0, to: fraction)
                    .stroke(tint, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    // Progress arrives every half second. A linear fill of
                    // the same length keeps the arc moving without steps.
                    // the last stretch takes the label's finish spring: the arc
                    // moves with its own animation, and a different one let it
                    // trail the circle as the label narrowed
                    .animation(reduceMotion ? nil : phase == .ready ? DownloadMotion.finish : .linear(duration: 0.5),
                               value: fraction)
                    .transition(.opacity)
            } else {
                RingSpinner(color: tint, lineWidth: lineWidth)
            }
            glyph
        }
        .frame(width: diameter, height: diameter)
        .accessibilityHidden(true)
    }

    // MARK: Glyph

    private enum Glyph: Hashable {
        case arrow, number, stop, alert, check, empty
    }

    private var glyphKind: Glyph {
        switch phase {
        case .none: .arrow
        case .transferring(_?): showsNumber ? .number : .empty
        case .paused: .stop
        case .failed: .alert
        case .ready: .check
        case .preparing, .queued, .waiting, .transferring(nil): .empty
        }
    }

    private var glyph: some View {
        ZStack {
            switch glyphKind {
            case .arrow:
                RingSign(kind: .icon(.arrowDown), size: iconSize)
                    .stroke(tint, style: signStroke)
                    .transition(swap)
            case .number:
                // The ring has a fixed size, so the number does too. It is
                // sized from the ring, without a text style's line height,
                // and its digits are centered by their cap height, not by
                // the line box.
                Text(phase.percent.map(String.init) ?? "")
                    .font(.custom(NavigatorFace.semibold.rawValue, fixedSize: numberSize))
                    .monospacedDigit()
                    .tracking(-0.2)
                    .foregroundStyle(tint)
                    .contentTransition(reduceMotion ? .identity : .numericText(countsDown: false))
                    .animation(reduceMotion ? nil : Motion.easeOut(0.2), value: phase.percent)
                    .lineLimit(1)
                    .fixedSize()
                    .offset(y: numberOffset)
                    .transition(swap)
            case .stop:
                // A paused download keeps the same arc as a running one.
                // The filled square, as on the system's download rings,
                // marks that it has stopped. A third of the ring reads at
                // every size, from a line of text to a toolbar button.
                RingSign(kind: .stop(radius: diameter * 0.06), size: stopSide)
                    .fill(tint)
                    .transition(swap)
            case .alert:
                // lucide's circle-alert, with the ring as its circle. a retry
                // arrow closed into a red swirl at 11 points, and it promised
                // an action: a tap here opens the title or a menu
                RingSign(kind: .alert(width: lineWidth), size: diameter * 0.5)
                    .fill(Palette.destructive)
                    .transition(swap)
            case .check:
                RingSign(kind: .icon(.check), size: iconSize)
                    .stroke(tint, style: signStroke)
                    .transition(swap)
            case .empty:
                Color.clear
            }
        }
        // A little overshoot, so a new glyph pops into place.
        .animation(reduceMotion ? Motion.easeOut(0.2) : .spring(duration: 0.4, bounce: 0.35), value: glyphKind)
    }

    /// The contextual icon swap: scale from 0.25, fade and unblur.
    private var swap: AnyTransition {
        reduceMotion ? .opacity : .modifier(active: GlyphSwap(hidden: true), identity: GlyphSwap(hidden: false))
    }
}

/// A sign `size` points high, in the middle of the ring's own frame.
private struct RingSign: Shape {
    enum Kind {
        case icon(Lucide)
        case stop(radius: CGFloat)
        case alert(width: CGFloat)
    }

    let kind: Kind
    let size: CGFloat

    func path(in rect: CGRect) -> Path {
        switch kind {
        case let .icon(icon):
            let scale = size / 24
            // lucide's check sits half a unit above the middle of its grid. lucide's own
            // circle-check centers it, so this does too
            let middle: CGFloat = icon == .check ? 11.5 : 12
            return Path(icon.path).applying(CGAffineTransform(translationX: rect.midX, y: rect.midY)
                .scaledBy(x: scale, y: scale).translatedBy(x: -12, y: -middle))
        case let .stop(radius):
            return Path(roundedRect: CGRect(x: rect.midX - size / 2, y: rect.midY - size / 2, width: size, height: size),
                        cornerRadius: radius, style: .continuous)
        case let .alert(width):
            // the gap needs a whole point, or the dot joins the bar in the 11-point ring on a poster
            let gap = max(1, width * 0.7)
            let x = rect.midX - width / 2
            var path = Path(roundedRect: CGRect(x: x, y: rect.midY - size / 2, width: width, height: size - gap - width),
                            cornerRadius: width / 2)
            path.addEllipse(in: CGRect(x: x, y: rect.midY + size / 2 - width, width: width, height: width))
            return path
        }
    }
}

/// A quarter arc that turns once a second while the wait has no length.
/// It is a loading indicator, so it keeps turning under Reduce Motion, as
/// the system spinner does.
private struct RingSpinner: View {
    let color: Color
    let lineWidth: CGFloat

    var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 60)) { context in
            let turn = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1)
            arc(angle: .degrees(turn * 360))
        }
    }

    private func arc(angle: Angle) -> some View {
        Circle()
            .inset(by: lineWidth / 2)
            .trim(from: 0, to: 0.25)
            .stroke(color, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
            .rotationEffect(angle - .degrees(90))
    }
}

// MARK: Removal

/// Marks the transaction that cancels or removes a download. Controls that
/// change their status in place, such as the Download pill, animate this
/// one change: the item is leaving, so it should not snap away.
private struct DownloadRemovalKey: TransactionKey {
    static let defaultValue = false
}

extension Transaction {
    var removesDownload: Bool {
        get { self[DownloadRemovalKey.self] }
        set { self[DownloadRemovalKey.self] = newValue }
    }
}

enum DownloadMotion {
    /// Cards leave on the shared removal spring.
    static let removal = Motion.removal
    /// The pill settling into "Downloaded": the same feel as a removal.
    static let finish = Motion.removal

    static func exit(reduceMotion: Bool) -> AnyTransition {
        Motion.exit(reduceMotion: reduceMotion)
    }

    /// Cancels or removes downloads in one animated transaction.
    @MainActor
    static func remove(_ ids: some Sequence<UUID>, from downloads: DownloadManager, reduceMotion: Bool,
                       haptics: HapticsService) {
        // played once here, so every cancel and remove path lands the same
        haptics.play(.remove)
        // a fade still shows what left under reduce motion; only the movement goes
        var transaction = Transaction(animation: reduceMotion ? Motion.easeOut(0.2) : removal)
        transaction.removesDownload = true
        withTransaction(transaction) {
            for id in ids { downloads.remove(id) }
        }
    }
}

/// The status text beside a ring: shimmer while the wait has no length,
/// plain text once the ring shows real progress.
struct DownloadStatusText: View {
    let phase: DownloadPhase
    var text: String?
    var role: TypeRole = .footnote
    var color: Color = Palette.mutedForeground

    var body: some View {
        let value = text ?? phase.label
        if phase.shimmers {
            ShimmerText(text: value, role: role, color: color)
        } else {
            Text(value)
                .navigatorFont(role)
                .monospacedDigit()
                .foregroundStyle(color)
        }
    }
}
#endif
