import NavigatorKit
import NavigatorPlayer
import SwiftUI

/// The pill timeline: a 7-point track that grows to 11 while held, the
/// buffered range, faint skip segment ranges, a square-ended progress fill,
/// chapter notches, and a frame preview above the finger. Ported from
/// `mobile/components/playback/player-timeline.tsx`.
struct PlayerTimelineView: View {
    let model: PlayerModel
    let engine: any PlayerEngine
    let visible: Bool
    let windowHeight: CGFloat

    static let hitHeight: CGFloat = 44
    static let restTrack: CGFloat = 7
    static let activeTrack: CGFloat = 11
    static let previewBottom: CGFloat = 88

    @State private var width: CGFloat = 0
    @State private var holding = false
    @State private var fraction: Double = 0
    @State private var segment = 0
    @State private var lastSecond = -1
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let duration = max(0, engine.duration)
        let time = model.effectiveTime
        let playback = duration > 0 ? min(1, max(0, time / duration)) : 0
        let buffered = duration > 0 ? min(1, max(0, engine.buffered / duration)) : 0
        let shown = holding ? fraction : playback
        let marks = PlayerTimelineMath.chapterMarks(model.chapters, duration: duration)
        let ranges = Self.segmentRanges(model.timelineSegments, duration: duration)
        let trackHeight = holding ? Self.activeTrack : Self.restTrack

        ZStack(alignment: .leading) {
            Capsule()
                .fill(Color.white.opacity(0.26))
                .overlay(alignment: .leading) {
                    Rectangle().fill(Color.white.opacity(0.22)).frame(width: width * buffered)
                }
                .overlay(alignment: .leading) {
                    // Intros, credits and the rest, under the fill.
                    ForEach(ranges, id: \.lowerBound) { range in
                        Rectangle()
                            .fill(Color.white.opacity(0.2))
                            .frame(width: max(2, (range.upperBound - range.lowerBound) * width))
                            .offset(x: range.lowerBound * width)
                    }
                }
                .overlay(alignment: .leading) {
                    // The fill slides inside the clipped track and ends square.
                    Rectangle().fill(Color.white).frame(width: width).offset(x: (shown - 1) * width)
                }
                .overlay(alignment: .leading) {
                    ForEach(Array(marks.enumerated()), id: \.offset) { _, mark in
                        Rectangle().fill(Color.black.opacity(0.55)).frame(width: 2).offset(x: mark * width - 1)
                    }
                }
                .clipShape(Capsule())
                .frame(height: trackHeight)
                .opacity(width > 0 ? 1 : 0)
        }
        .frame(maxWidth: .infinity, minHeight: Self.hitHeight, maxHeight: Self.hitHeight)
        .contentShape(Rectangle())
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        #if os(iOS)
        .gesture(scrubGesture(duration: duration, marks: marks), including: interactive(duration) ? .all : .subviews)
        .overlay(alignment: .bottomLeading) { preview }
        #endif
        .accessibilityElement()
        .accessibilityLabel("Playback timeline")
        .accessibilityValue("\(PlayerClockFormat.spoken(time)) of \(PlayerClockFormat.spoken(duration))")
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: model.seek(by: PlayerTimelineMath.seekStep)
            case .decrement: model.seek(by: -PlayerTimelineMath.seekStep)
            @unknown default: break
            }
        }
        .accessibilityHidden(!visible)
        .accessibilityIdentifier("player-timeline")
        #if os(tvOS)
        .focusable(visible)
        .onMoveCommand { direction in
            switch direction {
            case .left: model.seek(by: -PlayerTimelineMath.seekStep)
            case .right: model.seek(by: PlayerTimelineMath.seekStep)
            default: break
            }
            model.showChrome()
        }
        #endif
    }

    /// Segment ranges as fractions of the runtime.
    static func segmentRanges(_ segments: [SkipSegment], duration: Double) -> [ClosedRange<Double>] {
        guard duration > 0 else { return [] }
        return segments.compactMap { segment in
            let start = min(1, max(0, segment.start / duration))
            let end = min(1, max(0, segment.end / duration))
            return end > start ? start...end : nil
        }
    }

    private func interactive(_ duration: Double) -> Bool {
        engine.canSeek && duration > 0 && visible
    }

    #if os(iOS)
    private func scrubGesture(duration: Double, marks: [Double]) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                guard width > 0 else { return }
                let next = min(1, max(0, value.location.x / width))
                if !holding {
                    withAnimation(reduceMotion ? nil : PlayerStyle.ease(0.11)) { holding = true }
                    fraction = next
                    segment = PlayerTimelineMath.chapterSegment(fraction: next, marks: marks)
                    lastSecond = Int(next * duration)
                    PlayerHaptics.railPress()
                    model.beginScrub(at: PlayerTimelineMath.seekTarget(duration: duration, fraction: next) ?? 0,
                                     trackWidth: width, windowHeight: windowHeight, displayScale: displayScale)
                    return
                }
                fraction = next
                let nextSegment = PlayerTimelineMath.chapterSegment(fraction: next, marks: marks)
                if nextSegment != segment {
                    segment = nextSegment
                    PlayerHaptics.railDot()
                }
                let second = Int(next * duration)
                let updateClock = second != lastSecond
                if updateClock { lastSecond = second }
                model.scrub(to: PlayerTimelineMath.seekTarget(duration: duration, fraction: next) ?? 0, updateClock: updateClock)
            }
            .onEnded { value in
                let end = width > 0 ? min(1, max(0, value.location.x / width)) : fraction
                fraction = end
                withAnimation(reduceMotion ? nil : PlayerStyle.ease(0.15)) { holding = false }
                lastSecond = -1
                model.endScrub(commit: PlayerTimelineMath.seekTarget(duration: duration, fraction: end))
            }
    }

    @ViewBuilder private var preview: some View {
        if holding, width > 0 {
            let image = model.scrubPreviews.image
            let size = PlayerTimelineMath.scrubPreviewSize(
                trackWidth: width,
                windowHeight: windowHeight,
                frameWidth: image.map { Double($0.width) } ?? 16,
                frameHeight: image.map { Double($0.height) } ?? 9
            )
            let left = PlayerTimelineMath.scrubTooltipOffset(fraction: fraction, trackWidth: width, tooltipWidth: size.width)
            let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
            ZStack {
                shape.fill(Color(white: 180 / 255).opacity(0.24))
                if let image {
                    Image(decorative: image, scale: 1)
                        .resizable()
                        .aspectRatio(contentMode: .fit)
                        .accessibilityIdentifier("player-scrub-thumbnail")
                }
            }
            .frame(width: size.width, height: size.height)
            .clipShape(shape)
            .overlay(shape.strokeBorder(Color.white.opacity(0.28), lineWidth: 1 / displayScale))
            .offset(x: left, y: -Self.previewBottom)
            .allowsHitTesting(false)
            .accessibilityIdentifier("player-scrub-preview")
        }
    }

    @Environment(\.displayScale) private var displayScale
    #endif
}

/// The elapsed clock, which follows the scrub position while scrubbing.
struct PlayerElapsedTime: View {
    let model: PlayerModel
    let duration: Double
    var width: CGFloat?

    var body: some View {
        Text(PlayerClockFormat.clock(model.displayTime, duration: duration))
            .playerFont(.time)
            .foregroundStyle(PlayerStyle.timeColor)
            .lineLimit(1)
            .frame(width: width, alignment: .leading)
            .accessibilityLabel("Elapsed \(PlayerClockFormat.spoken(model.displayTime))")
            .accessibilityIdentifier("player-elapsed")
    }
}

/// Remaining time, or the total when tapped.
struct PlayerTrailingTime: View {
    let model: PlayerModel
    let duration: Double
    var width: CGFloat?

    var body: some View {
        let label = duration > 0
            ? model.showTotalDuration ? PlayerClockFormat.playbackTime(duration) : PlayerClockFormat.remaining(model.displayTime, duration: duration)
            : "--:--"
        Button {
            model.toggleTimeDisplay()
        } label: {
            Text(label)
                .playerFont(.time)
                .foregroundStyle(PlayerStyle.timeColor)
                .lineLimit(1)
                .frame(minHeight: 28)
                .frame(width: width, alignment: .trailing)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(model.showTotalDuration ? "Total duration \(label)" : "Time remaining \(label)")
        .accessibilityHint("Switches between remaining time and total duration")
        .accessibilityIdentifier("player-remaining")
    }
}
