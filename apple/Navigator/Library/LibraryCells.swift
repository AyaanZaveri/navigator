import NavigatorKit
import SwiftUI

/// One grid cell. Light on purpose: no menus, sheets or environment reads
/// beyond the zoom namespace, so ten thousand of them scroll at full frame
/// rate. A cell with no item yet draws the loading skeleton in the same
/// frame, so nothing moves when its page lands.
///
/// Equatable, so a page landing redraws only the cells whose item changed.
struct LibraryCell: View, Equatable {
    let item: LibraryGridItem?
    let layout: LibraryGridLayout
    let imageURL: URL?
    let maxPixel: CGFloat
    let open: (LibraryGridItem) -> Void

    nonisolated static func == (lhs: LibraryCell, rhs: LibraryCell) -> Bool {
        lhs.item == rhs.item && lhs.layout == rhs.layout && lhs.imageURL == rhs.imageURL
    }

    @Environment(\.zoomNamespace) private var zoomNamespace
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Group {
            if let item {
                Button { open(item) } label: { content(item) }
                    .cardButton(pressScale: !MediaZoom.isEnabled(namespace: zoomNamespace, reduceMotion: reduceMotion))
                    .accessibilityLabel(Self.spoken(item))
                    .accessibilityHint("Open title details")
                    .accessibilityIdentifier("library-item-\(item.id)")
            } else {
                skeleton
                    .accessibilityHidden(true)
            }
        }
        .frame(width: layout.cellWidth, height: layout.cellHeight, alignment: .topLeading)
    }

    static func zoomID(_ item: LibraryGridItem) -> String { "library-\(item.id)" }

    @ViewBuilder
    private func content(_ item: LibraryGridItem) -> some View {
        switch layout.kind {
        case .posters, .landscape:
            VStack(alignment: .leading, spacing: 0) {
                artwork(item)
                caption(item)
                    .padding(.top, LibraryGridLayout.captionGap)
            }
            .contentShape(Rectangle())
        case .list:
            HStack(spacing: Spacing.m) {
                artwork(item)
                VStack(alignment: .leading, spacing: Spacing.xxs) {
                    Text(item.name)
                        .navigatorFont(.cardTitle)
                        .foregroundStyle(Palette.foreground)
                        .lineLimit(2)
                    LibraryStatusLine(item: item, detail: item.listDetail)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
        }
    }

    private func artwork(_ item: LibraryGridItem) -> some View {
        LibraryArtwork(url: imageURL, maxPixel: maxPixel, identity: item.id)
            .frame(width: layout.art.width, height: layout.art.height)
            // nothing on the art: posters keep their corners clear, and the
            // watched state lives in the caption, as on episode cards.
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .zoomSource(Self.zoomID(item), cornerRadius: radius)
    }

    private var radius: CGFloat { layout.kind == .list ? Radius.medium : Radius.large }

    private func caption(_ item: LibraryGridItem) -> some View {
        VStack(alignment: .leading, spacing: Spacing.xxs) {
            Text(item.name)
                .navigatorFont(.cardTitle)
                .foregroundStyle(Palette.foreground)
                .lineLimit(layout.kind == .posters ? 2 : 1)
                // the lines stay reserved, so a one-line title keeps the row's height.
                .frame(height: layout.titleLine * (layout.kind == .posters ? 2 : 1), alignment: .topLeading)
            LibraryStatusLine(item: item, detail: item.year.map(String.init) ?? "")
                .frame(height: layout.detailLine, alignment: .leading)
        }
        .frame(width: layout.cellWidth, alignment: .leading)
    }

    /// The loading cell: the art and bars where the text will be.
    private var skeleton: some View {
        let bars = VStack(alignment: .leading, spacing: Spacing.xxs) {
            bar(width: layout.kind == .list ? 160 : layout.cellWidth * 0.8, height: 12, line: layout.titleLine)
            bar(width: layout.kind == .list ? 72 : layout.cellWidth * 0.45, height: 10, line: layout.detailLine)
        }
        return Group {
            if layout.kind == .list {
                HStack(spacing: Spacing.m) {
                    RoundedRectangle(cornerRadius: radius, style: .continuous)
                        .fill(Palette.skeleton)
                        .frame(width: layout.art.width, height: layout.art.height)
                    bars
                    Spacer(minLength: 0)
                }
                .frame(maxHeight: .infinity)
            } else {
                VStack(alignment: .leading, spacing: 0) {
                    RoundedRectangle(cornerRadius: radius, style: .continuous)
                        .fill(Palette.skeleton)
                        .frame(width: layout.art.width, height: layout.art.height)
                    bars.padding(.top, LibraryGridLayout.captionGap)
                }
            }
        }
    }

    private func bar(width: CGFloat, height: CGFloat, line: CGFloat) -> some View {
        RoundedRectangle(cornerRadius: height / 2)
            .fill(Palette.skeleton)
            .frame(width: width, height: height)
            .frame(height: line)
    }

    /// "The Matrix, 1999, watched", or "…, 40 percent watched".
    static func spoken(_ item: LibraryGridItem) -> String {
        var parts = [item.name]
        if let year = item.year { parts.append(String(year)) }
        if item.kind == .series { parts.append("TV show") }
        if item.isPlayed {
            parts.append("Watched")
        } else if let progress = item.progress {
            parts.append("\(Int((progress * 100).rounded())) percent watched")
            if let left = item.timeLeft { parts.append(left.spoken) }
        }
        return parts.joined(separator: ", ")
    }
}

/// A cell's art from the grid loader. It draws a cached image on its first
/// frame, fades a cold one in, and shows the film icon when the title has
/// no art or it fails to load.
private struct LibraryArtwork: View {
    let url: URL?
    let maxPixel: CGFloat
    let identity: String

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var image: UIImage?
    @State private var failed = false

    init(url: URL?, maxPixel: CGFloat, identity: String) {
        self.url = url
        self.maxPixel = maxPixel
        self.identity = identity
        // a recycled cell draws a cached image at once, with no fade.
        _image = State(initialValue: url.flatMap { LibraryImageLoader.shared.cached($0) })
    }

    var body: some View {
        Palette.muted
            .overlay {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .transition(.opacity)
                } else if url == nil || failed {
                    LucideIcon(.film, size: 24)
                        .foregroundStyle(Palette.mutedForeground)
                }
            }
            .clipped()
            .task(id: url) { await load() }
    }

    private func load() async {
        guard let url else { image = nil; return }
        if let cached = LibraryImageLoader.shared.cached(url) {
            image = cached
            return
        }
        image = nil
        failed = false
        let loaded = await LibraryImageLoader.shared.image(for: url, maxPixel: maxPixel)
        guard !Task.isCancelled else { return }
        if let loaded {
            withAnimation(reduceMotion ? nil : Motion.easeOut(0.2)) { image = loaded }
        } else {
            failed = true
        }
    }
}

/// The line under a title: the progress capsule and time left while a
/// title is started, a check before `detail` once it is watched, or just
/// `detail`. The same capsule, type and spacing as the episode facts line,
/// in the page's own colors, since it sits on the page and not on art.
private struct LibraryStatusLine: View {
    let item: LibraryGridItem
    let detail: String

    var body: some View {
        HStack(spacing: 0) {
            if let progress = item.progress {
                ProgressCapsule(progress: progress, track: Palette.mutedForeground.opacity(0.3), fill: Palette.mutedForeground)
                    .padding(.trailing, ProgressCapsule.gap)
                Text(item.timeLeft?.label ?? detail)
            } else if item.isPlayed {
                // the title page's watched teal, at the text's cap height, with
                // a 1.5 point stroke to match the 13 point medium text.
                LucideIcon(.check, size: 12, strokeWidth: 3)
                    .foregroundStyle(Palette.primary)
                    .padding(.trailing, Spacing.xs)
                Text(detail)
            } else {
                Text(detail)
            }
        }
        .navigatorFont(.facts)
        .monospacedDigit()
        .foregroundStyle(Palette.mutedForeground)
        .lineLimit(1)
        // the cell's label already says watched or how far in.
        .accessibilityHidden(true)
    }
}
