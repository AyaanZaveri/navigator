import NavigatorKit
import SwiftUI

// MARK: Actions

/// Play (or Resume), Shuffle for shows and the local Like (`detail-actions.tsx`).
struct TitleActions: View {
    let verb: String
    let detail: String?
    let isLoading: Bool
    let canPlay: Bool
    let showsShuffle: Bool
    let canShuffle: Bool
    let liked: Bool
    /// The signed-in library does not have this title.
    var missing = false
    let play: () -> Void
    let shuffle: () -> Void
    let like: () -> Void

    @Environment(HapticsService.self) private var haptics

    var body: some View {
        HStack(spacing: Spacing.s) {
            if missing {
                notInLibrary
            } else {
                playButton
            }

            if showsShuffle && !missing {
                Button {
                    haptics.play(.selection)
                    shuffle()
                } label: {
                    LucideIcon(.shuffle, size: ControlMetrics.iconSize)
                }
                .glassIconButton()
                .disabled(!canShuffle)
                .accessibilityLabel("Choose a random episode")
                .accessibilityIdentifier("title-shuffle")
            }

            Button {
                haptics.play(.selection)
                like()
            } label: {
                LucideIcon(.heart, size: ControlMetrics.iconSize, filled: liked)
                    .foregroundStyle(liked ? Palette.primary : Palette.foreground)
            }
            .glassIconButton()
            .accessibilityLabel(liked ? "Remove local like" : "Like this title")
            .accessibilityAddTraits(liked ? .isSelected : [])
            .accessibilityIdentifier("title-like")
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("title-actions")
    }

    private var playButton: some View {
        Button {
            haptics.play(.impact)
            play()
        } label: {
            PlayActionLabel(verb: verb, detail: detail, isLoading: isLoading)
                .frame(maxWidth: .infinity)
        }
        .pillButton(.action)
        .disabled(!canPlay || isLoading)
        .accessibilityLabel(detail.map { "\(verb) \($0)" } ?? verb)
        .accessibilityHint(canPlay ? "Find streams" : "No episode is available to select")
        .accessibilityIdentifier("title-play")
    }

    /// The same glass as Like, disabled: there is nothing to play.
    private var notInLibrary: some View {
        Button {} label: {
            HStack(spacing: Spacing.s) {
                LucideIcon(.serverOff, size: ControlMetrics.iconSize)
                Text("Not in your Jellyfin library")
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
        }
        .pillButton(.secondary)
        .disabled(true)
        .accessibilityHint("Add this title to your Jellyfin server to play it")
        .accessibilityIdentifier("detail-not-in-library")
    }
}

// MARK: Synopsis

/// A description clamped to three lines, like the App Store and the Apple
/// TV app (`synopsis.tsx`). When it is longer, the whole block toggles it
/// and a "More" label sits on a fade at the end of the third line.
struct Synopsis: View {
    let text: String
    var identifier = "title-overview"

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false
    @State private var fullHeight: CGFloat = 0
    @State private var clampedHeight: CGFloat = 0

    private var truncates: Bool { fullHeight > clampedHeight + 1 }

    var body: some View {
        Button {
            guard truncates || expanded else { return }
            withAnimation(reduceMotion ? nil : Motion.expand) { expanded.toggle() }
        } label: {
            Text(text)
                .navigatorFont(.synopsis)
                .foregroundStyle(Palette.foreground)
                .multilineTextAlignment(.leading)
                .lineLimit(expanded ? nil : 3)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { if !expanded { clampedHeight = $0 } }
                .background(alignment: .top) {
                    Text(text)
                        .navigatorFont(.synopsis)
                        .fixedSize(horizontal: false, vertical: true)
                        .hidden()
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { fullHeight = $0 }
                }
                .overlay(alignment: .bottomTrailing) {
                    if truncates && !expanded {
                        more.transition(.opacity.animation(.easeOut(duration: 0.1)))
                    }
                }
                .clipped()
                .contentShape(Rectangle())
        }
        .buttonStyle(SynopsisPressStyle())
        .disabled(!truncates && !expanded)
        .accessibilityLabel(text)
        .accessibilityHint(truncates || expanded ? (expanded ? "Shows less of the description" : "Shows the full description") : "")
        .accessibilityIdentifier(identifier)
    }

    private var more: some View {
        HStack(spacing: 0) {
            LinearGradient(colors: [Palette.background.opacity(0), Palette.background], startPoint: .leading, endPoint: .trailing)
                .frame(width: 48)
            Text("More")
                .navigatorFont(TypeRole.synopsis.face(.semibold))
                .foregroundStyle(Palette.foreground)
                .padding(.leading, Spacing.xs)
                .background(Palette.background)
        }
        .fixedSize()
        .accessibilityHidden(true)
    }
}

private struct SynopsisPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.opacity(configuration.isPressed ? 0.7 : 1)
    }
}

// MARK: Credits

/// Genres, Creator, Director and Writer beside a label column as wide as
/// the longest label. Each person shows a small portrait, or their initials
/// when the provider has no photo. The block fills the content column and reads from the
/// leading edge, even on phones where the facts above it are centered. At
/// large text sizes the values stack under their labels.
struct TitleCredits: View {
    let genres: [String]
    let creators: [TitlePerson]
    let directors: [TitlePerson]
    let writers: [TitlePerson]
    let width: CGFloat

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    private var labels: [String] {
        var labels: [String] = []
        if !genres.isEmpty { labels.append("Genres") }
        if !creators.isEmpty { labels.append(creators.count > 1 ? "Creators" : "Creator") }
        if !directors.isEmpty { labels.append("Director") }
        if !writers.isEmpty { labels.append("Writer") }
        return labels
    }

    /// The longest label at the current text size.
    private var labelWidth: CGFloat {
        let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(dynamicTypeSize))
        let font = UIFontMetrics(forTextStyle: .subheadline)
            .scaledFont(for: TypeRole.caption.uiFont(scaled: false), compatibleWith: traits)
        return labels.map { ceil(($0 as NSString).size(withAttributes: [.font: font]).width) }.max() ?? 0
    }

    var body: some View {
        let labelWidth = labelWidth
        let stacked = labelWidth + 8 > width * 0.3
        VStack(alignment: .leading, spacing: Spacing.m) {
            if !genres.isEmpty {
                row("Genres", labelWidth: labelWidth, stacked: stacked, labelTop: 2) {
                    FlowLayout(spacing: 6, alignment: .leading) {
                        ForEach(genres, id: \.self) { DetailChip(text: $0, material: false) }
                    }
                }
            }
            if !creators.isEmpty {
                row(creators.count > 1 ? "Creators" : "Creator", labelWidth: labelWidth, stacked: stacked) { value(creators) }
            }
            if !directors.isEmpty {
                row("Director", labelWidth: labelWidth, stacked: stacked) { value(directors) }
            }
            if !writers.isEmpty {
                row("Writer", labelWidth: labelWidth, stacked: stacked) { value(writers) }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityIdentifier("title-credits")
    }

    /// People as portrait and name pairs that wrap like the genre chips. The
    /// portrait is one text line tall, so it sits beside the name like an icon.
    private func value(_ people: [TitlePerson]) -> some View {
        FlowLayout(spacing: Spacing.m, lineSpacing: Spacing.s, alignment: .leading) {
            ForEach(people) { person in
                HStack(spacing: 6) {
                    PersonAvatar(person: person, size: 20, initialsSize: 8)
                    Text(person.name)
                        .navigatorFont(.caption)
                        .foregroundStyle(Palette.foreground)
                        .lineLimit(1)
                }
            }
        }
    }

    @ViewBuilder
    private func row<Value: View>(_ label: String, labelWidth: Double, stacked: Bool, labelTop: CGFloat = 0, @ViewBuilder value: () -> Value) -> some View {
        let title = Text(label).navigatorFont(.caption).foregroundStyle(Palette.mutedForeground)
        if stacked {
            VStack(alignment: .leading, spacing: Spacing.xs) { title; value() }
                .accessibilityElement(children: .combine)
        } else {
            HStack(alignment: .top, spacing: Spacing.s) {
                title.frame(width: labelWidth, alignment: .leading).padding(.top, labelTop)
                value()
            }
            .accessibilityElement(children: .combine)
        }
    }
}

// MARK: Cast

/// The cast rail: round portraits with initials underneath, the name and
/// the role, all cells the same height.
struct CastRail: View {
    let people: [TitlePerson]
    let metrics: LayoutMetrics

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let layout = CastRailLayout(fontScale: TypeRole.body.fontScale(at: dynamicTypeSize), roomy: metrics.isRoomy)
        VStack(alignment: .leading, spacing: Spacing.m) {
            Text("Cast")
                .navigatorFont(.railTitle)
                .foregroundStyle(Palette.foreground)
                .accessibilityAddTraits(.isHeader)
                .padding(.horizontal, metrics.gutter)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: layout.itemGap) {
                    ForEach(people) { CastCell(person: $0, layout: layout) }
                }
                .scrollTargetLayout()
            }
            .contentMargins(.horizontal, metrics.gutter, for: .scrollContent)
            .scrollIndicators(.hidden)
            .scrollTargetBehavior(.viewAligned)
            .frame(height: layout.height)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("title-cast")
    }
}

private struct CastCell: View {
    let person: TitlePerson
    let layout: CastRailLayout

    @State private var nameLines = 2

    var body: some View {
        VStack(spacing: layout.avatarGap) {
            avatar
            VStack(spacing: layout.textGap) {
                Text(person.name)
                    .navigatorFont(.castName)
                    .lineLimit(person.role == nil ? 3 : 2)
                    .onGeometryChange(for: Int.self) { proxy in
                        max(1, min(2, Int((proxy.size.height / layout.lineHeight).rounded())))
                    } action: { nameLines = $0 }
                if let role = person.role {
                    Text(role)
                        .navigatorFont(.castRole)
                        .foregroundStyle(Palette.mutedForeground)
                        .lineLimit(CastRailLayout.roleLineLimit(nameLines: nameLines))
                }
            }
            .multilineTextAlignment(.center)
            .foregroundStyle(Palette.foreground)
            .frame(width: layout.width, height: layout.copyHeight, alignment: .top)
        }
        .frame(width: layout.width, height: layout.height, alignment: .top)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([person.name, person.role].compactMap { $0 }.joined(separator: ", "))
    }

    private var avatar: some View {
        PersonAvatar(person: person, size: layout.avatarSize, initialsSize: 20)
    }
}

/// A round portrait over the person's initials, which show while the photo
/// loads and when the provider has none.
struct PersonAvatar: View {
    let person: TitlePerson
    let size: CGFloat
    let initialsSize: CGFloat

    @Environment(AppModel.self) private var model
    @Environment(\.displayScale) private var displayScale

    var body: some View {
        Circle()
            .fill(Palette.muted)
            .overlay {
                Text(initials)
                    .font(TypeRole.body.face(.medium).size(initialsSize).font)
                    .foregroundStyle(Palette.mutedForeground)
            }
            .overlay {
                if let url = imageURL {
                    ArtworkImage(url: url, placeholder: .clear, identity: person.id, symbol: false)
                }
            }
            .clipShape(Circle())
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }

    private var imageURL: URL? {
        if let image = person.image { return model.artworkURL(image, points: size, scale: displayScale) }
        return person.publicImage
    }

    private var initials: String {
        person.name.split(separator: " ").prefix(2).compactMap { $0.first.map(String.init) }.joined()
    }
}

extension TypeRole {
    /// How much Dynamic Type scales this role, 1 at the default size.
    func fontScale(at size: DynamicTypeSize) -> Double {
        let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(size))
        return UIFontMetrics(forTextStyle: textStyle.uiTextStyle).scaledValue(for: pointSize, compatibleWith: traits) / pointSize
    }
}

// MARK: Networks

/// Credited TV networks (not streaming availability), with the bundled
/// vector marks on small tiles (`network-credits.tsx`).
struct NetworkCredits: View {
    let networks: [TitleCompany]
    let metrics: LayoutMetrics

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            Text("Networks")
                .navigatorFont(.railTitle)
                .foregroundStyle(Palette.foreground)
                .accessibilityAddTraits(.isHeader)
                .padding(.horizontal, metrics.gutter)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: Spacing.l) {
                    ForEach(networks) { NetworkTile(network: $0) }
                }
            }
            .contentMargins(.horizontal, metrics.gutter, for: .scrollContent)
            .scrollIndicators(.hidden)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("title-networks")
    }
}

private struct NetworkTile: View {
    let network: TitleCompany
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        let surface = colorScheme == .dark ? Palette.card : Palette.secondary
        VStack(spacing: Spacing.s) {
            Group {
                if let logo = network.networkLogo, let drawing = logo.drawing {
                    let width = min(88, 34 * logo.aspect)
                    NetworkMark(drawing: drawing, ink: Palette.foreground, surface: surface)
                        .frame(width: width, height: width / logo.aspect)
                } else {
                    LucideIcon(.tv, size: 23).foregroundStyle(Palette.mutedForeground)
                }
            }
            .padding(.horizontal, Spacing.m)
            .padding(.vertical, Spacing.s)
            .frame(width: 112, height: 56)
            .background(surface, in: RoundedRectangle(cornerRadius: Radius.large, style: .continuous))
            Text(network.name)
                .navigatorFont(.chip)
                .foregroundStyle(Palette.mutedForeground)
                .multilineTextAlignment(.center)
                .frame(width: 112)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(network.name)
    }
}

/// Draws an SVG network mark with the theme's ink and the tile's surface.
struct NetworkMark: View {
    let drawing: SVGDrawing
    let ink: Color
    let surface: Color

    var body: some View {
        Canvas { context, size in
            let box = drawing.viewBox
            guard box.width > 0, box.height > 0 else { return }
            let scale = min(size.width / box.width, size.height / box.height)
            context.translateBy(x: (size.width - box.width * scale) / 2, y: (size.height - box.height * scale) / 2)
            context.scaleBy(x: scale, y: scale)
            context.translateBy(x: -box.minX, y: -box.minY)
            for shape in drawing.shapes {
                var layer = context
                if let clip = shape.clip { layer.clip(to: Path(clip)) }
                let path = Path(shape.path)
                if let fill = shape.fill {
                    layer.fill(path, with: .color(color(fill).opacity(shape.fillOpacity)), style: FillStyle(eoFill: shape.evenOdd))
                }
                if let stroke = shape.stroke {
                    layer.stroke(path, with: .color(color(stroke)), lineWidth: shape.strokeWidth)
                }
            }
        }
        .accessibilityHidden(true)
    }

    private func color(_ paint: SVGDrawing.Paint) -> Color {
        switch paint {
        case .ink: ink
        case .surface: surface
        case let .color(value): Color(svg: value) ?? ink
        }
    }
}

extension Color {
    /// `#rgb`, `#rrggbb`, `white` and `black`.
    init?(svg value: String) {
        let raw = value.trimmingCharacters(in: .whitespaces).lowercased()
        switch raw {
        case "white": self = .white; return
        case "black": self = .black; return
        default: break
        }
        guard raw.hasPrefix("#") else { return nil }
        var hex = String(raw.dropFirst())
        if hex.count == 3 { hex = hex.map { "\($0)\($0)" }.joined() }
        guard hex.count == 6, let number = UInt32(hex, radix: 16) else { return nil }
        self.init(hex: number)
    }
}

// MARK: Back

/// The round glass Back control on title and stream pages: a 21-point
/// chevron on a 40-point surface inside a 48-point target.
struct BackControl: View {
    var identifier = "title-back"
    var label = "Go back"
    let action: () -> Void

    @Environment(HapticsService.self) private var haptics

    var body: some View {
        Button {
            haptics.play(.selection)
            action()
        } label: {
            LucideIcon(.chevronLeft, size: 21)
        }
        .glassIconButton(compact: true)
        .accessibilityLabel(label)
        .accessibilityIdentifier(identifier)
    }
}
