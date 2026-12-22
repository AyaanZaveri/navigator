import SwiftUI

/// The app's one watch progress bar: a 36 by 4 point capsule that sits
/// before a short status, such as the episode facts, the Continue Watching
/// card's row and a library caption. The colors follow the text beside it.
struct ProgressCapsule: View {
    let progress: Double
    let track: Color
    let fill: Color

    static let width: CGFloat = 36
    static let height: CGFloat = 4
    /// The space between the capsule and the text after it.
    static let gap: CGFloat = 6

    var body: some View {
        Capsule()
            .fill(track)
            .frame(width: Self.width, height: Self.height)
            .overlay(alignment: .leading) {
                Capsule()
                    .fill(fill)
                    // even a moment in shows as a dot. less than that is a square sliver, not a capsule.
                    .frame(width: max(Self.height, Self.width * min(1, progress)), height: Self.height)
            }
            .accessibilityHidden(true)
    }
}
