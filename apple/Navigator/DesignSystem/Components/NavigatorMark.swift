import SwiftUI

/// Spindle S11 from assets/identity/navigator-mark.svg. The surrounding
/// control or message supplies the accessible name.
struct NavigatorMark: View {
    let size: CGFloat

    var body: some View {
        Image("navigator-mark")
            .resizable()
            .scaledToFit()
            .frame(width: size, height: size)
            .foregroundStyle(Palette.brand)
            .accessibilityHidden(true)
    }
}
