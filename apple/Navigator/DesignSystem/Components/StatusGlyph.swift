import NavigatorKit
import SwiftUI

/// The icon of a control whose work takes a moment: a plus or a check, a
/// turning arc while it waits, a clock once it is on its way, and a ring that
/// fills. They are all built on one circle, so the circle stays from state to
/// state and only what differs draws in or out, as SF Symbols' Magic Replace
/// does for related symbols. The plus retracts, the arc closes into the
/// clock's face, and the face unwinds into the progress. Swapping whole icons
/// by scale and blur read as a pop.
///
/// It is drawn on the Lucide grid at the same stroke, so it matches the icons
/// beside it. Reduce Motion fades the parts instead of drawing them.
struct StatusGlyph: View {
    enum Phase: Equatable {
        /// Nothing yet.
        case blank
        case plus
        case check
        case waiting
        case clock
        /// The circle with a slash: not allowed.
        case blocked
        case progress(Double)
        /// Any other icon. It shares no lines with the rest, so it cross-fades.
        case icon(Lucide)
    }

    let phase: Phase
    var size: CGFloat = ControlMetrics.iconSize
    var strokeWidth: CGFloat = ControlMetrics.actionIconStroke

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var arc: Double {
        switch phase {
        case .blank, .plus, .check, .icon: 0
        case .waiting: 0.25
        case .clock, .blocked: 1
        case let .progress(fraction): min(1, max(0, fraction))
        }
    }

    private var isProgress: Bool { if case .progress = phase { true } else { false } }

    var body: some View {
        ZStack {
            Circle()
                .inset(by: size / 12)
                .stroke(lineWidth: line)
                .opacity(isProgress ? 0.2 : 0)
                .animation(spring(0.4), value: isProgress)
            TurningArc(length: arc, turns: phase == .waiting, line: line, animation: spring(0.5))
                .padding(size / 12)
            part([CGPoint(x: 5, y: 12), CGPoint(x: 19, y: 12)], shown: phase == .plus, fromCenter: true)
            part([CGPoint(x: 12, y: 5), CGPoint(x: 12, y: 19)], shown: phase == .plus, fromCenter: true)
            part([CGPoint(x: 12, y: 6), CGPoint(x: 12, y: 12), CGPoint(x: 16, y: 14)], shown: phase == .clock)
            // half a unit lower than lucide's check, which is not centered on its grid. it shows in a round button
            part([CGPoint(x: 4, y: 12.5), CGPoint(x: 9, y: 17.5), CGPoint(x: 20, y: 6.5)], shown: phase == .check)
            part([CGPoint(x: 9, y: 15), CGPoint(x: 15, y: 9)], shown: phase == .blocked)
            if case let .icon(icon) = phase {
                LucideIcon(icon, size: size, strokeWidth: strokeWidth)
                    .transition(.opacity)
            }
        }
        .frame(width: size, height: size)
        // the parts travel with the glyph when the control around it moves
        .geometryGroup()
        .accessibilityHidden(true)
    }

    private var line: CGFloat { strokeWidth * size / 24 }

    /// Lines arrive a little slower than they leave, so the eye follows what is new.
    private func part(_ points: [CGPoint], shown: Bool, fromCenter: Bool = false) -> some View {
        DrawnLine(points: points, drawn: shown ? 1 : 0, fromCenter: fromCenter, fades: reduceMotion, line: line)
            .animation(spring(shown ? 0.5 : 0.28), value: shown)
    }

    private func spring(_ duration: Double) -> Animation {
        reduceMotion ? Motion.easeOut(0.2) : .spring(duration: duration, bounce: 0)
    }
}

/// A line on the 24-unit icon grid that draws itself from its start, or from
/// its middle both ways.
private struct DrawnLine: View, Animatable {
    let points: [CGPoint]
    var drawn: Double
    let fromCenter: Bool
    let fades: Bool
    let line: CGFloat

    var animatableData: Double {
        get { drawn }
        set { drawn = newValue }
    }

    var body: some View {
        let length = fades ? 1 : min(1, max(0, drawn))
        GridLine(points: points)
            .trim(from: fromCenter ? 0.5 - length / 2 : 0, to: fromCenter ? 0.5 + length / 2 : length)
            .stroke(style: StrokeStyle(lineWidth: line, lineCap: .round, lineJoin: .round))
            // the round cap of an almost empty line is a dot that lingers, so the last third fades too
            .opacity(fades ? drawn : min(1, max(0, drawn) * 3))
    }
}

private struct GridLine: Shape {
    let points: [CGPoint]

    func path(in rect: CGRect) -> Path {
        let scale = min(rect.width, rect.height) / 24
        var path = Path()
        path.addLines(points.map { CGPoint(x: rect.minX + $0.x * scale, y: rect.minY + $0.y * scale) })
        return path
    }
}

/// Part of the circle, from the top. While it `turns` it goes around once a
/// second; when that ends it runs on to the top and settles there, so a clock
/// or a progress ring starts where people expect it. It is a loading
/// indicator, so it keeps turning under Reduce Motion, as the system's does.
private struct TurningArc: View {
    let length: Double
    let turns: Bool
    let line: CGFloat
    let animation: Animation

    @State private var start = Date.now
    /// Where the arc was when it stopped turning, and when.
    @State private var stop: (angle: Double, at: Date)?
    @State private var settled = true

    var body: some View {
        TimelineView(.animation(paused: !turns && settled)) { context in
            Circle()
                .trim(from: 0, to: length)
                .stroke(style: StrokeStyle(lineWidth: line, lineCap: .round))
                .opacity(length > 0 ? 1 : 0)
                .animation(animation, value: length)
                .rotationEffect(.degrees(angle(at: context.date) - 90))
                // the clock alone turns it. a spring from the button around it made the first turn jump
                .transaction { $0.animation = nil }
        }
        .onChange(of: turns, initial: true) { _, turning in
            if turning {
                start = .now
                stop = nil
                settled = false
            } else if !settled {
                stop = (Date.now.timeIntervalSince(start) * 360, .now)
            }
        }
        .task(id: turns) {
            guard !turns, !settled else { return }
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { settled = true }
        }
    }

    private func angle(at date: Date) -> Double {
        if let stop {
            let top = (stop.angle / 360).rounded(.up) * 360
            return settled ? top : top - (top - stop.angle) * exp(-7 * max(0, date.timeIntervalSince(stop.at)))
        }
        return turns ? max(0, date.timeIntervalSince(start)) * 360 : 0
    }
}
