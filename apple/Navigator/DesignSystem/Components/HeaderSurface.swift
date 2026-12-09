import SwiftUI

/// The fill behind a floating page header (title and stream pages). It is
/// solid behind the status bar and the controls, then fades out over
/// `fade` points, so content scrolls softly under the header instead of
/// meeting a hard edge. This is the iOS 26 soft scroll edge, drawn here
/// because the header fades in with the scroll position.
///
/// The solid part takes taps once it is mostly shown, so taps meant for
/// the header do not reach the buttons scrolled under it. The fade never
/// takes taps, so the content under it stays usable.
struct HeaderSurface: View {
    let color: Color
    /// How far the surface has faded in, from 0 to 1.
    let progress: Double
    let fade: CGFloat

    var body: some View {
        VStack(spacing: 0) {
            color
                .contentShape(Rectangle())
                .allowsHitTesting(progress > 0.5)
            // Eased stops, so the fade has no visible start or end line.
            LinearGradient(stops: [
                .init(color: color, location: 0),
                .init(color: color.opacity(0.86), location: 0.3),
                .init(color: color.opacity(0.48), location: 0.6),
                .init(color: color.opacity(0.14), location: 0.85),
                .init(color: color.opacity(0), location: 1),
            ], startPoint: .top, endPoint: .bottom)
                .frame(height: fade)
                .allowsHitTesting(false)
        }
        .opacity(progress)
        .accessibilityHidden(true)
    }
}
