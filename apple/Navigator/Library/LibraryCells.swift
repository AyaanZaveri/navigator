#if os(iOS)
// the library tab is iphone and ipad only; apple tv browses from home and search.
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
                    .accessibilityHint(item.isBoxSet ? "Open collection" : "Open title details")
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
                    let detail = item.isBoxSet ? "" : item.listDetail
                    if !detail.isEmpty {
                        Text(detail)
                            .navigatorFont(.cardSubtitle)
                            .foregroundStyle(Palette.mutedForeground)
                            .lineLimit(1)
                    }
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
            // nothing on the art or in the caption: started titles live in
            // continue watching, and watched state is on the title page and
            // in the watched filter. the cell's label still says it.
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .zoomSource(Self.zoomID(item), cornerRadius: radius)
    }

    private var radius: CGFloat { layout.kind == .list ? Radius.medium : Radius.large }

    /// The title, then the year right under its last line. The caption
    /// keeps a fixed height so every row is the same, with the spare room
    /// below the year rather than between the two.
    private func caption(_ item: LibraryGridItem) -> some View {
        VStack(alignment: .leading, spacing: Spacing.xxs) {
            Text(item.name)
                .navigatorFont(.cardTitle)
                .foregroundStyle(Palette.foreground)
                .lineLimit(layout.kind == .posters ? 2 : 1)
                // its own height: the slot is sized from the scaled line height,
                // and a squeezed proposal would cut a two-line title to one.
                .fixedSize(horizontal: false, vertical: true)
            // a collection has no year line: its row keeps no room for one.
            if !item.isBoxSet, let year = item.year {
                Text(String(year))
                    .navigatorFont(.cardSubtitle)
                    .foregroundStyle(Palette.mutedForeground)
                    .lineLimit(1)
            }
        }
        .frame(width: layout.cellWidth,
               height: layout.titleLine * (layout.kind == .posters ? 2 : 1) + layout.detailBlock,
               alignment: .topLeading)
    }

    /// The loading cell: the art and bars where the text will be.
    private var skeleton: some View {
        let bars = VStack(alignment: .leading, spacing: Spacing.xxs) {
            bar(width: layout.kind == .list ? 160 : layout.cellWidth * 0.8, height: 12, line: layout.titleLine)
            if layout.detailLine > 0 {
                bar(width: layout.kind == .list ? 72 : layout.cellWidth * 0.45, height: 10, line: layout.detailLine)
            }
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

    /// "The Matrix, 1999, Watched", or "…, In progress, 33 minutes left".
    /// A collection says only its name and what it is: it has no watched
    /// state of its own.
    static func spoken(_ item: LibraryGridItem) -> String {
        if item.isBoxSet { return "\(item.name), Collection" }
        var parts = [item.name]
        if let year = item.year { parts.append(String(year)) }
        if item.kind == .series { parts.append("TV show") }
        // nothing on screen shows these, so the label carries them.
        if item.isPlayed {
            parts.append("Watched")
        } else if let progress = item.progress {
            parts.append("In progress")
            parts.append(item.timeLeft?.spoken ?? "\(Int((progress * 100).rounded())) percent watched")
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
#endif
