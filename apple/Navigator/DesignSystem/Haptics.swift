import NavigatorKit
import SwiftUI
#if os(iOS)
import UIKit
#endif

/// Plays haptics for committed actions, and only while the Haptic feedback
/// setting is on. Read it from the environment:
///
///     @Environment(HapticsService.self) private var haptics
///     Button { haptics.play(.selection); ... }
///
/// The feedback kinds and their iOS generators live in NavigatorKit
/// (`HapticFeedback`). tvOS has no haptics; every call is a no-op there.
@MainActor
@Observable
final class HapticsService {
    @ObservationIgnored private let settings: AppSettings
    #if os(iOS)
    @ObservationIgnored private let selection = UISelectionFeedbackGenerator()
    @ObservationIgnored private let light = UIImpactFeedbackGenerator(style: .light)
    @ObservationIgnored private let soft = UIImpactFeedbackGenerator(style: .soft)
    @ObservationIgnored private let rigid = UIImpactFeedbackGenerator(style: .rigid)
    @ObservationIgnored private let notification = UINotificationFeedbackGenerator()
    #endif

    init(settings: AppSettings) {
        self.settings = settings
    }

    func play(_ feedback: HapticFeedback) {
        #if os(iOS)
        switch feedback.effect(enabled: settings.hapticsEnabled) {
        case .selection: selection.selectionChanged()
        case .lightImpact: light.impactOccurred()
        case .softImpact: soft.impactOccurred()
        case .rigidImpact: rigid.impactOccurred()
        case .success: notification.notificationOccurred(.success)
        // the picker wheel's tick: the system's own detent, made to repeat
        // many times a second without blurring into a buzz, as reply
        // pieces can. an impact at low intensity reads as a dull bump
        // instead, and can fade out on older taptic engines
        case .tick: selection.selectionChanged()
        case nil: break
        }
        #endif
    }

    /// Wakes the generator ahead of a gesture that will likely fire, such as
    /// a finger landing on the hero rail.
    func prepare(_ feedback: HapticFeedback) {
        #if os(iOS)
        switch feedback.effect(enabled: settings.hapticsEnabled) {
        case .selection, .tick: selection.prepare()
        case .lightImpact: light.prepare()
        case .softImpact: soft.prepare()
        case .rigidImpact: rigid.prepare()
        case .success: notification.prepare()
        case nil: break
        }
        #endif
    }
}

extension View {
    /// Plays `feedback` whenever `trigger` changes, for state-driven moments
    /// such as a carousel settling on another page.
    func haptic<T: Equatable>(_ feedback: HapticFeedback, trigger: T) -> some View {
        modifier(HapticTrigger(feedback: feedback, trigger: trigger))
    }
}

private struct HapticTrigger<T: Equatable>: ViewModifier {
    @Environment(HapticsService.self) private var haptics
    let feedback: HapticFeedback
    let trigger: T

    func body(content: Content) -> some View {
        content.onChange(of: trigger) { haptics.play(feedback) }
    }
}
