import NavigatorKit
import SwiftUI

// MARK: Metadata line

/// One fact in a metadata line, optionally led by a filled icon (the rating
/// star).
struct MetadataFact: Hashable, ExpressibleByStringLiteral {
    var text: String
    var icon: Lucide?

    init(_ text: String, icon: Lucide? = nil) {
        self.text = text
        self.icon = icon
    }

    init(stringLiteral value: String) {
        self.init(value)
    }
}

/// Facts joined by a bold middle dot that is one point larger than the text,
/// with three-per-em spaces around it (the Home hero and episode facts).
/// Plain facts wrap as one line of text; facts with icons wrap fact by fact,
/// as `mobile/components/ui/metadata-line.tsx` does. VoiceOver reads the
/// facts separated by commas.
struct MetadataLine: View {
    let facts: [MetadataFact]
    var role: TypeRole = .metadata
    var color: Color = Palette.OnArtwork.metadata
    var separatorColor: Color = Palette.OnArtwork.separator
    var alignment: TextAlignment = .center
    /// A soft dark shadow for facts drawn straight on artwork.
    var shadow = false

    init(parts: [String], role: TypeRole = .metadata, color: Color = Palette.OnArtwork.metadata, separatorColor: Color = Palette.OnArtwork.separator, alignment: TextAlignment = .center, shadow: Bool = false) {
        self.init(facts: parts.map { MetadataFact($0) }, role: role, color: color, separatorColor: separatorColor, alignment: alignment, shadow: shadow)
    }

    init(facts: [MetadataFact], role: TypeRole = .metadata, color: Color = Palette.OnArtwork.metadata, separatorColor: Color = Palette.OnArtwork.separator, alignment: TextAlignment = .center, shadow: Bool = false) {
        self.facts = facts
        self.role = role
        self.color = color
        self.separatorColor = separatorColor
        self.alignment = alignment
        self.shadow = shadow
    }

    var body: some View {
        if !facts.isEmpty {
            Group {
                if facts.contains(where: { $0.icon != nil }) {
                    FlowLayout(spacing: 0, lineSpacing: Spacing.xxs, alignment: alignment) {
                        ForEach(Array(facts.enumerated()), id: \.offset) { index, fact in
                            HStack(spacing: 0) {
                                if index > 0 { separator }
                                if let icon = fact.icon {
                                    LucideIcon(icon, size: role.pointSize - 1, filled: true)
                                        .padding(.trailing, Spacing.xs)
                                }
                                Text(fact.text).navigatorFont(role)
                            }
                        }
                    }
                } else {
                    line
                        .multilineTextAlignment(alignment)
                        .navigatorFont(role)
                }
            }
            .foregroundStyle(color)
            .monospacedDigit()
            .shadow(color: shadow ? .black.opacity(0.5) : .clear, radius: shadow ? 3 : 0)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(facts.map(spoken).joined(separator: ", "))
        }
    }

    private var separator: Text {
        Text("\u{2004}·\u{2004}")
            .font(role.face(.bold).size(role.size + 1).font)
            .foregroundStyle(separatorColor)
    }

    private var line: Text {
        var text = Text(facts[0].text)
        for fact in facts.dropFirst() {
            text = Text("\(text)\(separator)\(Text(fact.text))")
        }
        return text
    }

    private func spoken(_ fact: MetadataFact) -> String {
        fact.icon == .star ? "Rated \(fact.text)" : fact.text
    }
}

// MARK: Badges and chips

/// A small rounded label (`mobile/components/ui/badge.tsx`): fully rounded,
/// 8 points of side padding, 12-point medium text.
struct Badge: View {
    enum Variant {
        case primary
        case secondary
        case destructive
        case outline
    }

    let text: String
    var variant: Variant = .primary
    var icon: Lucide?

    @Environment(\.displayScale) private var displayScale

    var body: some View {
        HStack(spacing: Spacing.xs) {
            if let icon {
                LucideIcon(icon, size: 12)
            }
            Text(text)
        }
        .navigatorFont(.chip)
        .lineLimit(1)
        .foregroundStyle(foreground)
        .padding(.horizontal, Spacing.s)
        .padding(.vertical, Spacing.xxs)
        .background(background, in: Capsule())
        .overlay {
            if variant == .outline {
                Capsule().strokeBorder(Palette.border, lineWidth: 1 / displayScale)
            }
        }
        .fixedSize()
    }

    private var foreground: Color {
        switch variant {
        case .primary: Palette.primaryForeground
        case .secondary: Palette.secondaryForeground
        case .destructive: Palette.destructive
        case .outline: Palette.foreground
        }
    }

    private var background: Color {
        switch variant {
        case .primary: Palette.primary
        case .secondary: Palette.secondary
        case .destructive: Palette.destructive.opacity(0.2)
        case .outline: .clear
        }
    }
}

/// A fact chip on title pages (quality, audio, rating): at least 24 points
/// high, 12-point medium text, on glass with a secondary fallback. Genre
/// chips pass `material: false` for the quiet secondary fill.
struct DetailChip: View {
    let text: String
    var icon: Lucide?
    /// Fills the icon, as mobile does for the rating star.
    var filledIcon = false
    var material = true

    var body: some View {
        HStack(spacing: Spacing.xs) {
            if let icon {
                LucideIcon(icon, size: 12, filled: filledIcon)
            }
            Text(text)
        }
        .detailChip(material: material)
    }
}

extension View {
    /// The DetailChip surface around custom chip content, such as the IMDb
    /// wordmark or the Tomatometer. `leading` is the start padding.
    func detailChip(material: Bool = true, leading: CGFloat = Spacing.s) -> some View {
        navigatorFont(.chip)
            .lineLimit(1)
            .foregroundStyle(Palette.secondaryForeground)
            .padding(.leading, leading)
            .padding(.trailing, Spacing.s)
            .padding(.vertical, Spacing.xxs)
            .frame(minHeight: ControlMetrics.chipHeight)
            .modifier(DetailChipSurface(material: material))
            .fixedSize()
    }
}

private struct DetailChipSurface: ViewModifier {
    let material: Bool

    func body(content: Content) -> some View {
        if material {
            content.glassSurface(in: Capsule(), fallback: .fill(Palette.secondary))
        } else {
            content.background(Palette.secondary, in: Capsule())
        }
    }
}

// MARK: Shimmer

/// Loading text with a highlight that sweeps across the glyphs every 1.8
/// seconds. The readable text layer never changes; Reduce Motion or
/// `active: false` shows it still.
struct ShimmerText: View {
    let text: String
    var role: TypeRole = .body
    var color: Color = Palette.mutedForeground
    var highlight: Color = Palette.foreground
    var active = true

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Text(text)
            .navigatorFont(role)
            .foregroundStyle(color)
            .overlay {
                if active && !reduceMotion {
                    sweep
                        .mask { Text(text).navigatorFont(role) }
                        .accessibilityHidden(true)
                        .allowsHitTesting(false)
                }
            }
            .accessibilityAddTraits(.updatesFrequently)
    }

    private var sweep: some View {
        TimelineView(.animation) { context in
            GeometryReader { proxy in
                let period = 1.8
                let phase = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: period) / period
                let band = proxy.size.width * 0.5
                // Sweep from one band left of the text to its trailing edge
                // in the first 80% of the period, then rest.
                let progress = min(1, phase / 0.8)
                LinearGradient(colors: [color, highlight, color], startPoint: .leading, endPoint: .trailing)
                    .frame(width: band, height: proxy.size.height)
                    .offset(x: -band + progress * (proxy.size.width + band))
            }
        }
    }
}

// MARK: Section header

/// A rail heading: 20-point semibold on compact windows, 24 on roomy ones,
/// tight tracking, marked as a header for VoiceOver.
struct SectionHeader: View {
    let title: String
    let metrics: LayoutMetrics

    var body: some View {
        Text(title)
            .navigatorFont(metrics.sectionTitleRole)
            .foregroundStyle(Palette.foreground)
            .lineLimit(1)
            .accessibilityAddTraits(.isHeader)
    }
}

// MARK: Page dots

/// The hero page indicator: 6-point dots on a 24-point step that stretch to
/// a 16-point capsule when selected, on a glass pill. Tapping a dot or
/// scrubbing along the rail selects a page.
struct PageDots: View {
    let count: Int
    let index: Int
    let select: (Int) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static let step: CGFloat = 24
    private static let padding: CGFloat = 6

    var body: some View {
        HStack(spacing: 0) {
            ForEach(0..<count, id: \.self) { dot in
                Capsule()
                    .fill(dot == index ? Palette.OnArtwork.dotActive : Palette.OnArtwork.dotInactive)
                    .frame(width: dot == index ? 16 : 6, height: 6)
                    .frame(width: Self.step, height: ControlMetrics.railHeight)
            }
        }
        .padding(.horizontal, Self.padding)
        .background {
            Color.clear
                .glassSurface(in: Capsule(), interactive: true, fallback: .fill(Palette.secondary))
                .padding(.vertical, Self.padding)
        }
        .animation(reduceMotion ? nil : Motion.select, value: index)
        .contentShape(Rectangle())
        #if os(iOS)
        .gesture(scrub)
        #endif
        .accessibilityElement()
        .accessibilityLabel("Featured titles")
        .accessibilityValue("\(index + 1) of \(count)")
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: if index + 1 < count { select(index + 1) }
            case .decrement: if index > 0 { select(index - 1) }
            @unknown default: break
            }
        }
        .accessibilityIdentifier("hero-dots")
    }

    #if os(iOS)
    /// A tap selects the dot under the finger; a drag scrubs through them.
    /// The carousel plays its selection haptic for each new page.
    private var scrub: some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                let dot = dotIndex(at: value.location.x)
                if dot != index { select(dot) }
            }
    }
    #endif

    private func dotIndex(at x: CGFloat) -> Int {
        let raw = Int(((x - Self.padding) / Self.step).rounded(.down))
        return min(max(raw, 0), count - 1)
    }
}
