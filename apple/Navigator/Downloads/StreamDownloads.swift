#if os(iOS)
import NavigatorKit
import SwiftUI

/// The facts that tell one original file from another: name, format,
/// file name and size, in the batch download sheet.
struct DownloadSourceDetails: View {
    let source: JellyfinMediaSource
    var state: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            Text(source.versionTitle ?? source.name ?? source.resolution ?? source.container?.uppercased() ?? "Original file")
                .foregroundStyle(Palette.foreground)
                .navigatorFont(.bodyMedium)
            if let details = source.technicalLine, !details.isEmpty {
                Text(details)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
            if let filename = source.filename, !filename.isEmpty, filename != source.name {
                Text(filename)
                    .navigatorFont(.footnote)
                    .foregroundStyle(Palette.mutedForeground)
            }
            Text(source.sizeLabel ?? "Size unknown")
                .navigatorFont(.footnote)
                .monospacedDigit()
                .foregroundStyle(Palette.mutedForeground)
            if let state {
                Text(state)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.foreground)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

#endif
