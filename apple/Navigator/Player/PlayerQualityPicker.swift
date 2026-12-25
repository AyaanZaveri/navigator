import NavigatorKit
import SwiftUI

// parity: player.quality-picker
/// Keep the quality choice in the existing tracks drawer instead of
/// adding another chrome button.
struct PlayerQualityPicker: View {
    let quality: StreamingQuality
    let onSelect: (StreamingQuality) -> Void

    @Environment(\.playerDrawerSizes) private var sizes

    var body: some View {
        HStack(spacing: sizes.rowSpacing) {
            Text("Streaming quality")
                .playerFont(.drawerRow(sizes.rowFont))
                .foregroundStyle(.white.opacity(0.92))
                .accessibilityHidden(true)
            Spacer(minLength: 0)
            Picker("Streaming quality", selection: Binding(
                get: { quality },
                set: { value in
                    guard value != quality else { return }
                    PlayerHaptics.selection()
                    onSelect(value)
                }
            )) {
                ForEach(StreamingQuality.allCases, id: \.self) { quality in
                    Text(quality.title).tag(quality)
                }
            }
            .pickerStyle(.menu)
            .labelsHidden()
            // the system menu sets its own type; this is its one step up.
            .controlSize(sizes.roomy ? .large : .regular)
            // the player drawer is always dark, even when the app uses light appearance.
            .environment(\.colorScheme, .dark)
            .foregroundStyle(.white)
            .tint(.white)
            .accessibilityIdentifier("player-quality")
        }
        .padding(.horizontal, sizes.rowPadding)
        .frame(minHeight: sizes.rowHeight)
    }
}
