import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

/// The downloads Live Activity: the artwork, two lines of text and one button.
/// The artwork is the progress. It starts gray and gains its color as the
/// file arrives.
///
/// The app is suspended while files arrive, so nothing here depends on an
/// update. The system moves the color and the time left by itself.
struct DownloadLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: DownloadActivityAttributes.self) { context in
            DownloadActivityCard(state: context.state, isStale: context.isStale)
                .widgetURL(DownloadActivityAttributes.link)
        } dynamicIsland: { context in
            let state = context.state
            let isStale = context.isStale
            return DynamicIsland {
                // beside the camera, as in the card's top row
                DynamicIslandExpandedRegion(.leading) {
                    DownloadActivityMark()
                        .padding(.leading, 8)
                        .frame(maxHeight: .infinity)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    DownloadActivitySize(state: state)
                        .padding(.trailing, 8)
                        .frame(maxHeight: .infinity)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack(spacing: 14) {
                        DownloadActivityReveal(state: state, isStale: isStale) {
                            DownloadActivityPosters(state: state, width: 52, radius: 8)
                        }
                        DownloadActivityText(state: state, isStale: isStale)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        DownloadActivityButton(state: state, isStale: isStale)
                    }
                    // the island's corners cut into the poster at the default margin
                    .padding(.horizontal, 8)
                    .padding(.top, 4)
                }
            } compactLeading: {
                DownloadActivityCompactLeading(state: state)
            } compactTrailing: {
                DownloadActivitySpindle(state: state, isStale: isStale)
                    // words, because voiceover would read the projection as an exact percent
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(state.status(isStale: isStale))
            } minimal: {
                DownloadActivitySpindle(state: state, isStale: isStale)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text("\(state.title), \(state.status(isStale: isStale))"))
            }
            .widgetURL(DownloadActivityAttributes.link)
        }
        .supplementalActivityFamilies([.small])
    }
}

// MARK: Presentations

private struct DownloadActivityCard: View {
    /// A fan's front poster is then as tall as the text beside it.
    private static let posterWidth: CGFloat = 62

    @Environment(\.activityFamily) private var family
    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        switch family {
        case .small: DownloadActivitySmallCard(state: state, isStale: isStale)
        default:
            let backdrop = state.backdrop
            HStack(spacing: 14) {
                if backdrop == nil {
                    DownloadActivityReveal(state: state, isStale: isStale) {
                        DownloadActivityPosters(state: state, width: Self.posterWidth, radius: 8)
                    }
                    // the front poster of a fan is 88% as tall as the fan. measured by it, the mark
                    // starts at its top and the button ends at its foot
                    .padding(.vertical, state.posterCount > 1 ? -Self.posterWidth * 1.5 * 0.06 : 0)
                }
                // a set gap, not a spacer: in a card of a set height the mark drifted far from
                // the title and read as a thing of its own
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        DownloadActivityMark()
                        Spacer()
                        DownloadActivitySize(state: state)
                    }
                    HStack(alignment: .bottom, spacing: 12) {
                        DownloadActivityText(state: state, isStale: isStale)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        DownloadActivityButton(state: state, isStale: isStale)
                    }
                }
                // starts where the backdrop has faded out
                .padding(.leading, backdrop == nil ? 0 : DownloadActivityBackdrop.width - 22)
            }
            .padding(16)
            .background(alignment: .leading) {
                if let backdrop {
                    DownloadActivityBackdrop(image: backdrop, state: state, isStale: isStale)
                }
            }
        }
    }
}

/// The backdrop runs off the card's leading edge and fades out before the
/// text, so no word sits on a face.
private struct DownloadActivityBackdrop: View {
    static let width: CGFloat = 148

    let image: CGImage
    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        GeometryReader { card in
            // the color stops before the last of the fade, where nobody could see it move
            DownloadActivityReveal(state: state, isStale: isStale, edge: .leading, travel: 0.86) {
                Image(decorative: image, scale: 1)
                    .resizable()
                    .scaledToFill()
                    .frame(width: Self.width, height: card.size.height)
                    .clipped()
            }
            .mask {
                LinearGradient(stops: [
                    .init(color: .black, location: 0.5),
                    .init(color: .black.opacity(0.75), location: 0.68),
                    .init(color: .black.opacity(0.25), location: 0.86),
                    .init(color: .clear, location: 1),
                ], startPoint: .leading, endPoint: .trailing)
            }
        }
        .accessibilityHidden(true)
    }
}

/// Apple Watch and CarPlay. No button: CarPlay turns it off, and the text
/// needs the width.
struct DownloadActivitySmallCard: View {
    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        HStack(spacing: 10) {
            DownloadActivityReveal(state: state, isStale: isStale) {
                DownloadActivityPosters(state: state, width: 34, limit: 1)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(state.title)
                    .font(DownloadActivityStyle.semibold(15, .headline))
                state.status(isStale: isStale)
                    .font(DownloadActivityStyle.medium(13, .footnote))
                    .foregroundStyle(.secondary)
            }
            .lineLimit(1)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(10)
    }
}

private struct DownloadActivityCompactLeading: View {
    let state: DownloadActivityAttributes.ContentState

    var body: some View {
        if state.posters == nil {
            Image("navigator-mark")
                .resizable()
                .scaledToFit()
                .frame(width: 20, height: 20)
                .accessibilityLabel(state.title)
        } else {
            // small enough for the pill's round end, which cuts the corners of a taller poster,
            // and for the 28-point circle that ios 27 gives each side in landscape
            DownloadActivityPosters(state: state, width: state.posterCount > 1 ? 14 : 13,
                                    radius: state.posterCount > 1 ? 2.5 : 3)
                .padding(.leading, state.posterCount > 1 ? 0 : 1)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(state.title)
        }
    }
}

// MARK: Text

/// Navigator's mark on its own. Apple asks for a logo without its container,
/// so this is not the app icon.
private struct DownloadActivityMark: View {
    var body: some View {
        Image("navigator-mark")
            .resizable()
            .scaledToFit()
            .frame(width: 22, height: 22)
            // the mark comes to a point, so on the text's edge it looked indented
            .padding(.leading, -1)
            .accessibilityLabel("Navigator")
    }
}

/// The size of the whole batch. It never changes, so it cannot go stale.
/// Small gray text looks thin beside the solid mark, so it is a step bolder
/// than the larger line below the title.
private struct DownloadActivitySize: View {
    let state: DownloadActivityAttributes.ContentState

    var body: some View {
        if let bytes = state.totalBytes, bytes > 0 {
            Text(bytes, format: .byteCount(style: .file))
                .font(DownloadActivityStyle.semibold(13, .footnote))
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
    }
}

private struct DownloadActivityText: View {
    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(state.title)
                .font(DownloadActivityStyle.semibold(19, .title3))
                .lineLimit(2)
            line
                .font(DownloadActivityStyle.medium(15, .subheadline))
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .minimumScaleFactor(0.85)
        // the text column is short, so the largest sizes would only add ellipses
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }

    private var line: Text {
        let status = state.status(isStale: isStale)
        return state.detail.map { Text("\($0) · \(status)") } ?? status
    }
}

private extension DownloadActivityAttributes.ContentState {
    func status(isStale: Bool) -> Text {
        switch phase {
        case .downloading:
            // the time ran out with no news from the app: all we know is that it is not done.
            // it may be slow, out of wi-fi, or stopped by a force quit, so claim none of them
            if isStale { return Text("Not finished yet") }
            guard let endsAt = projection?.upperBound else { return Text("Downloading") }
            // ios marks a state stale no sooner than 2 minutes after its update, so a countdown
            // this short could run out first
            guard endsAt.timeIntervalSinceNow > 90 else { return Text("About a minute left") }
            // the format rounds down, and it counts up again after its date. aiming 90 seconds
            // late keeps it at 1 minute or more until the state turns stale
            let left = Text(TimeDataSource<Date>.currentDate,
                            format: .offset(to: endsAt.addingTimeInterval(90), allowedFields: [.hour, .minute],
                                            maxFieldCount: 2, sign: .never))
            return Text("\(left) left")
        // the network can come back while the app is suspended, so an old wait may be over
        case .waiting:
            if isStale { return Text("Open Navigator to check") }
            return Text(isLowData == true ? "Low Data Mode is on" : "Waiting for Wi-Fi")
        case .paused: return Text("Paused")
        // one bad episode must not read as if the whole batch failed
        case .failed: return fileCount > 1 ? Text("\(failedCount) failed") : Text("Download failed")
        case .finished: return Text("Downloaded")
        }
    }

    /// The projection, stretched to outlast it without moving the fill's
    /// position now. iOS marks a state stale no sooner than 2 minutes after
    /// the update, and it must not close on a guess before that.
    var movingRange: ClosedRange<Date>? {
        guard let projection else { return nil }
        let now = Date.now
        let end = max(projection.upperBound.addingTimeInterval(35), now.addingTimeInterval(125))
        let length = projection.upperBound.timeIntervalSince(projection.lowerBound)
        let fraction = min(0.95, max(0, now.timeIntervalSince(projection.lowerBound) / length))
        let elapsed = end.timeIntervalSince(now) * fraction / (1 - fraction)
        return now.addingTimeInterval(-elapsed)...end
    }

    /// How far to fill when nothing moves.
    func stillFraction(isStale: Bool) -> Double {
        switch phase {
        case .finished: 1
        case .failed: 0
        // an old projection says nothing about the real progress, so the card claims none
        case .downloading: isStale ? 0 : min(1, max(0, fraction))
        case .waiting, .paused: min(1, max(0, fraction))
        }
    }

    /// How much color the artwork has when nothing moves. In a batch with a
    /// failure, the files that arrived keep theirs.
    func stillColor(isStale: Bool) -> Double {
        guard phase == .failed, fileCount > 0 else { return stillFraction(isStale: isStale) }
        return Double(finishedCount) / Double(fileCount)
    }

    /// All the pictures side by side: the sharp file when the card can read it.
    var strip: CGImage? {
        artwork.flatMap(DownloadActivityArtwork.image) ?? posters.flatMap(UIImage.init(data:))?.cgImage
    }

    var backdrop: CGImage? {
        guard hasBackdrop == true, let strip else { return nil }
        let start = (CGFloat(strip.height) * DownloadActivityAttributes.posterAspect).rounded()
        return strip.cropping(to: CGRect(x: start, y: 0, width: CGFloat(strip.width) - start, height: CGFloat(strip.height)))
    }

    var action: ToggleDownloadsIntent.Action? {
        switch phase {
        case .downloading, .waiting: .pause
        case .paused, .failed: .resume
        case .finished: nil
        }
    }

    var actionLabel: Text {
        switch phase {
        case .downloading, .waiting, .finished: Text("Pause download")
        case .paused: Text("Resume download")
        case .failed: Text(failedCount > 1 ? "Retry downloads" : "Retry download")
        }
    }
}

// MARK: Posters

/// The poster of one title, or up to three titles held like a hand of cards.
/// With no poster it takes no space, and the text starts at the margin.
private struct DownloadActivityPosters: View {
    let state: DownloadActivityAttributes.ContentState
    /// The width of one poster on its own.
    let width: CGFloat
    var radius: CGFloat = 6
    var limit = 3

    var body: some View {
        let tiles = tiles
        Group {
            switch tiles.count {
            case 0: EmptyView()
            case 1: card(tiles[0], width: width)
            case 2:
                ZStack {
                    side(tiles[1], degrees: 14).offset(x: width * 0.055, y: width * 0.03)
                    front(tiles[0]).offset(x: -width * 0.265)
                }
                .frame(width: width * 1.42, height: width * 1.5)
            default:
                ZStack {
                    side(tiles[2], degrees: 15).offset(x: width * 0.16, y: width * 0.03)
                    side(tiles[1], degrees: -15).offset(x: -width * 0.16, y: width * 0.03)
                    front(tiles[0])
                }
                .frame(width: width * 1.7, height: width * 1.5)
            }
        }
        // one layer, so the front card's cut stays inside the hand
        .compositingGroup()
        .accessibilityHidden(true)
    }

    private func front(_ image: CGImage) -> some View {
        let gap = max(1, width * 0.035)
        return card(image, width: width * 0.88)
            // cuts the gap out of the cards behind instead of painting it, so it is
            // right on the black island, on a light card and on glass
            .background {
                RoundedRectangle(cornerRadius: radius + gap, style: .continuous)
                    .padding(-gap)
                    .blendMode(.destinationOut)
            }
    }

    private func side(_ image: CGImage, degrees: Double) -> some View {
        card(image, width: width * 0.82).rotationEffect(.degrees(degrees), anchor: .bottom)
    }

    private func card(_ image: CGImage, width: CGFloat) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        return Image(decorative: image.fitted(width: width * 3), scale: 1)
            .resizable()
            .scaledToFill()
            .frame(width: width, height: width * 1.5)
            .clipShape(shape)
            // keeps a black poster apart from the island, and a white one from the card
            .overlay(shape.strokeBorder(.primary.opacity(0.1), lineWidth: 1))
    }

    private var tiles: [CGImage] {
        guard let strip = state.strip else { return [] }
        if state.hasBackdrop == true {
            let width = (CGFloat(strip.height) * DownloadActivityAttributes.posterAspect).rounded()
            return [strip.cropping(to: CGRect(x: 0, y: 0, width: width, height: CGFloat(strip.height)))].compactMap(\.self)
        }
        let count = max(1, state.posterCount)
        let tile = strip.width / count
        return (0..<min(count, limit)).compactMap {
            strip.cropping(to: CGRect(x: tile * $0, y: 0, width: tile, height: strip.height))
        }
    }
}

private extension CGImage {
    /// The small island draws a poster 14 points wide. A picture made for the
    /// Lock Screen would shimmer there, and iOS wants none larger than its place.
    func fitted(width target: CGFloat) -> CGImage {
        guard CGFloat(width) > target * 1.25 else { return self }
        let size = CGSize(width: target.rounded(), height: (target * CGFloat(height) / CGFloat(width)).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            context.cgContext.interpolationQuality = .high
            UIImage(cgImage: self).draw(in: CGRect(origin: .zero, size: size))
        }.cgImage ?? self
    }
}

// MARK: Progress

/// Artwork that gains its color as the file arrives, from the bottom up or
/// from the leading edge.
private struct DownloadActivityReveal<Artwork: View>: View {
    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool
    var edge = Alignment.bottom
    /// The part of the artwork that a whole download covers.
    var travel: CGFloat = 1
    @ViewBuilder let artwork: Artwork

    var body: some View {
        artwork
            .grayscale(1)
            // dim as well as gray, or a black and white picture would show no progress
            .opacity(0.38)
            .overlay {
                if state.phase == .finished {
                    artwork
                } else {
                    artwork.mask { GeometryReader { arrived(in: $0.size) } }
                }
            }
    }

    @ViewBuilder private func arrived(in size: CGSize) -> some View {
        let rises = edge == .bottom
        let length = (rises ? size.height : size.width) * travel
        let thickness = rises ? size.width : size.height
        if let range = state.movingRange, !isStale {
            DownloadActivityWipe(range: range, length: length, thickness: thickness, degrees: rises ? -90 : 0)
                .frame(width: rises ? size.width : length, height: rises ? length : size.height)
        } else {
            let still = length * state.stillColor(isStale: isStale)
            Rectangle()
                .frame(width: rises ? size.width : still, height: rises ? still : size.height)
                .frame(width: size.width, height: size.height, alignment: edge)
        }
    }
}

/// A flat edge that the system moves with no update: its timer bar, made very
/// thick and turned. Use it as a mask.
private struct DownloadActivityWipe: View {
    let range: ClosedRange<Date>
    let length: CGFloat
    let thickness: CGFloat
    let degrees: Double

    var body: some View {
        // masked with itself, as the ring is: that squares the opacity, so the bar's
        // own track almost goes
        bar.mask { bar }.rotationEffect(.degrees(degrees))
    }

    private var bar: some View {
        ProgressView(timerInterval: range, countsDown: false, label: { EmptyView() }, currentValueLabel: { EmptyView() })
            .progressViewStyle(.linear)
            .tint(.white)
            .frame(width: length)
            // the system's bar is 4 points thick. the extra hides its round ends
            .scaleEffect(x: 1, y: thickness * 1.4 / 4)
            .frame(width: length, height: thickness)
            // pictures do not mirror, so their fill must not either
            .environment(\.layoutDirection, .leftToRight)
    }
}

// MARK: Ring

/// The app's `DownloadRing`. While a file downloads, the arc is the system's
/// timer progress view, because nothing else moves with no update.
private struct DownloadActivityRing: View {
    enum Glyph {
        /// What a tap does.
        case action
        /// Only the states a bare ring cannot tell, as on the app's small rings.
        case state
    }

    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool
    var diameter: CGFloat = 36
    let glyph: Glyph
    /// A plain disc in place of the ring, beside artwork that already shows the progress.
    var isDisc = false

    /// The app's rings are 22 points with a 2-point line. Every ring here
    /// keeps that proportion, or a larger one looks thinner than the app's.
    private var line: CGFloat { diameter * 2 / 22 }
    /// The glyph has a disc to itself, so it is as bold as the title beside it.
    private var glyphLine: CGFloat { isDisc ? 2.8 : line * 0.8 }

    var body: some View {
        ZStack {
            if isDisc {
                Circle().fill(color.opacity(0.14))
            } else if let range = state.movingRange, !isStale {
                // the rest of the track's 18% comes from the system's own track, below
                Circle().strokeBorder(color.opacity(0.07), lineWidth: line)
                movingArc(range)
            } else {
                Circle().strokeBorder(color.opacity(kind == .alert ? 1 : 0.18), lineWidth: line)
                Circle()
                    .inset(by: line / 2)
                    .trim(from: 0, to: state.stillFraction(isStale: isStale))
                    .stroke(color, style: StrokeStyle(lineWidth: line, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
            icon
        }
        .frame(width: diameter, height: diameter)
    }

    private var color: Color {
        state.phase == .failed ? DownloadActivityStyle.destructive : .primary
    }

    private func movingArc(_ range: ClosedRange<Date>) -> some View {
        // the system draws a line 9% of the diameter wide and has no setting for it. this
        // puts the middle of that line on the middle of ours, and the mask cuts it to size
        let size = (diameter - line) / 0.91
        let ring = ProgressView(timerInterval: range, countsDown: false, label: { EmptyView() },
                                currentValueLabel: { EmptyView() })
            .progressViewStyle(.circular)
            .tint(color)
            .frame(width: size, height: size)
        return ring
            // the system's track is about twice as strong as the app's. masking the ring with
            // itself squares its opacity: the arc stays solid and the track almost goes
            .mask { ring }
            .mask { Circle().strokeBorder(lineWidth: line).frame(width: diameter, height: diameter) }
            .frame(width: diameter, height: diameter)
    }

    @ViewBuilder private var icon: some View {
        if state.phase == .paused, glyph == .state {
            // the app's paused ring holds a filled square
            RoundedRectangle(cornerRadius: diameter * 0.06, style: .continuous)
                .fill(color)
                .frame(width: diameter * 0.32, height: diameter * 0.32)
        } else if kind == .pause {
            // solid, as in the player. two outline bars looked like a different icon set
            let unit = diameter * (isDisc ? 0.44 : 0.4) / 24
            // the player's gap closes at this size, so it is a little wider here
            HStack(spacing: unit * 4) {
                ForEach(0..<2, id: \.self) { _ in
                    RoundedRectangle(cornerRadius: unit * 2, style: .continuous)
                        .fill(color)
                        .frame(width: unit * 6.5, height: unit * 20)
                }
            }
        } else if kind == .alert {
            // the app's failed ring, with the same proportions
            let height = diameter * 0.5
            let gap = max(1, line * 0.7)
            VStack(spacing: gap) {
                Capsule().frame(width: line, height: height - gap - line)
                Circle().frame(width: line, height: line)
            }
            .foregroundStyle(color)
        } else if let kind {
            // half the ring, at 80% of its line, as in the app. retry fills more of its grid than
            // the others, and a heavy line closes its arrowhead, so it is smaller and lighter
            let isRetry = kind == .retry
            let size = diameter * (isRetry ? 0.42 : 0.5)
            DownloadActivityGlyph(kind: kind)
                .stroke(color, style: StrokeStyle(lineWidth: glyphLine * (isRetry ? 0.72 : 1), lineCap: .round, lineJoin: .round))
                .frame(width: size, height: size)
        }
    }

    private var kind: DownloadActivityGlyph.Kind? {
        switch (state.phase, glyph) {
        case (.failed, .action): .retry
        case (.failed, .state): .alert
        case (.finished, _): .check
        case (.paused, .action): .arrow
        case (.downloading, .action), (.waiting, .action): .pause
        case (.downloading, .state), (.waiting, .state), (.paused, .state): nil
        }
    }
}

/// The mark as the progress, where there is no button: it fills from tail to
/// tip, so the small island names the app and shows how far it is. A download
/// that ended or waits shows the ring, which has a sign for each reason.
private struct DownloadActivitySpindle: View {
    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool
    var size: CGFloat = 22

    var body: some View {
        switch state.phase {
        // the tip is thin, so the mark looks full a little early. a full mark cannot mean done
        case .waiting, .paused, .failed, .finished:
            DownloadActivityRing(state: state, isStale: isStale, diameter: size, glyph: .state)
        case .downloading:
            ZStack {
                mark.opacity(0.28)
                if let range = state.movingRange, !isStale {
                    // the mark runs from corner to corner, so the edge travels its diagonal
                    mark.mask { DownloadActivityWipe(range: range, length: size * 1.24, thickness: size, degrees: -45) }
                }
            }
            .frame(width: size, height: size)
        }
    }

    private var mark: some View {
        Image("navigator-mark").resizable().scaledToFit().frame(width: size, height: size)
    }
}

/// Pause, resume or retry. Once finished there is nothing to press.
private struct DownloadActivityButton: View {
    let state: DownloadActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        if let action = state.action {
            Button(intent: ToggleDownloadsIntent(action)) {
                ring
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(state.actionLabel)
            }
            .buttonStyle(.plain)
        } else {
            ring
        }
    }

    // hidden: voiceover would read the projection as an exact percent
    private var ring: some View {
        // with no artwork the ring is the only progress
        DownloadActivityRing(state: state, isStale: isStale, diameter: 44, glyph: .action, isDisc: state.posters != nil)
            .accessibilityHidden(true)
    }
}

/// The ring's Lucide glyphs on their 24-unit grid. The app's `LucideIcon`
/// needs NavigatorKit, which the extension does not link.
private struct DownloadActivityGlyph: Shape {
    enum Kind { case arrow, pause, retry, alert, check }
    let kind: Kind

    func path(in rect: CGRect) -> Path {
        var path = Path()
        func line(_ points: (CGFloat, CGFloat)...) {
            path.addLines(points.map { CGPoint(x: $0.0, y: $0.1) })
        }
        switch kind {
        case .arrow:
            line((12, 5), (12, 19))
            line((19, 12), (12, 19), (5, 12))
        case .pause, .alert: break // drawn solid by the ring
        case .retry:
            line((3, 3), (3, 8), (8, 8))
            path.move(to: CGPoint(x: 3, y: 12))
            path.addArc(center: CGPoint(x: 12, y: 12), radius: 9, startAngle: .degrees(180), endAngle: .degrees(-135),
                        clockwise: true)
            path.addLine(to: CGPoint(x: 3, y: 8))
        case .check:
            line((20, 6), (9, 17), (4, 12))
        }
        let scale = min(rect.width, rect.height) / 24
        return path.applying(CGAffineTransform(translationX: rect.minX, y: rect.minY).scaledBy(x: scale, y: scale))
    }
}

// MARK: Tokens

/// The values this card takes from the app's design system: Sunghyun Sans
/// and the destructive red. Everything else is the system's primary and
/// secondary, so the card follows the Lock Screen.
private enum DownloadActivityStyle {
    static func semibold(_ size: CGFloat, _ style: Font.TextStyle) -> Font {
        .custom("SunghyunSans-SemiBold", size: size, relativeTo: style)
    }

    static func medium(_ size: CGFloat, _ style: Font.TextStyle) -> Font {
        .custom("SunghyunSans-Medium", size: size, relativeTo: style)
    }

    static let destructive = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 1, green: 100 / 255, blue: 103 / 255, alpha: 1)
            : UIColor(red: 223 / 255, green: 34 / 255, blue: 37 / 255, alpha: 1)
    })
}
