import NavigatorKit
import SwiftUI

/// Text size, color and outline for text subtitles, with a live preview.
/// The same choices as the web player's subtitle appearance settings
/// (`components/subtitle-settings.tsx`), saved on this device.
struct SubtitleAppearanceSection: View {
    @Environment(AppSettings.self) private var settings
    @Environment(HapticsService.self) private var haptics

    var body: some View {
        @Bindable var settings = settings
        Section {
            SubtitlePreview(size: settings.subtitleSize, color: settings.subtitleColor, outline: settings.subtitleOutline)
                // the preview fills the row, like a frame of video
                .listRowInsets(EdgeInsets())

            Picker("Text size", selection: $settings.subtitleSize) {
                ForEach(SubtitleSize.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("settings-subtitle-size")

            Picker("Text color", selection: $settings.subtitleColor) {
                ForEach(SubtitleColor.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("settings-subtitle-color")

            Picker("Outline", selection: $settings.subtitleOutline) {
                ForEach(SubtitleOutline.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("settings-subtitle-outline")

            Button("Reset to defaults") {
                haptics.play(.selection)
                settings.resetSubtitleAppearance()
            }
            .disabled(settings.subtitleAppearanceIsDefault)
            .accessibilityIdentifier("settings-subtitle-reset")
        } header: {
            ListHeader("Subtitle appearance")
        } footer: {
            ListFooter("Applies to text subtitles. Picture subtitles, such as those on Blu-ray discs, keep their own look.")
        }
        .groupedRows()
        .onChange(of: settings.subtitleSize) { haptics.play(.selection) }
        .onChange(of: settings.subtitleColor) { haptics.play(.selection) }
        .onChange(of: settings.subtitleOutline) { haptics.play(.selection) }
    }
}

/// Two lines over a dark frame, drawn by the player's own subtitle view so
/// the preview is exactly what plays.
private struct SubtitlePreview: View {
    let size: SubtitleSize
    let color: SubtitleColor
    let outline: SubtitleOutline

    var body: some View {
        ZStack(alignment: .bottom) {
            // a dim dusk scene rather than flat black, so the outline and shadow read as they do over video
            LinearGradient(
                colors: [Color(red: 0.32, green: 0.38, blue: 0.48), Color(red: 0.16, green: 0.15, blue: 0.2), Color(red: 0.06, green: 0.06, blue: 0.08)],
                startPoint: .top,
                endPoint: .bottom
            )
            PlayerSubtitleText(text: "Every story\nstarts somewhere.", fontSize: 20, size: size, color: color, outline: outline)
                .padding(.horizontal, 16)
                .padding(.bottom, 14)
                .animation(.easeOut(duration: 0.15), value: size)
        }
        .frame(height: 150)
        .clipped()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Subtitle preview: \(size.title), \(color.title), \(outline.title.lowercased()) outline")
        .accessibilityIdentifier("settings-subtitle-preview")
    }
}
