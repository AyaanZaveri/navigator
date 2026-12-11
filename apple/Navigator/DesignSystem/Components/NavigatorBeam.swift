import SwiftUI

// The web's Ask Navigator beam (border-beam `md`, recolored by
// lib/navigator-beam.ts), drawn in SwiftUI. BorderBeamKit renders the same
// effect, but only in its four fixed palettes, and the web replaces those
// colors with the app's teal. So the layers are rebuilt here from the web
// package's CSS: an inner glow, a 1-point ring and a blurred bloom, each shown
// through a conic window that turns once every `duration` seconds.

extension View {
    /// Runs the web's teal border beam around `shape` while `active`. It
    /// fades in over 0.6 s and out over 0.5 s, as on the web, and stays off
    /// under Reduce Motion.
    func navigatorBeam(active: Bool, in shape: some InsettableShape, duration: Double = 4) -> some View {
        modifier(NavigatorBeamModifier(active: active, shape: shape, duration: duration))
    }
}

private struct NavigatorBeamModifier<S: InsettableShape>: ViewModifier {
    let active: Bool
    let shape: S
    let duration: Double

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.colorScheme) private var colorScheme
    @State private var opacity: Double = 0
    // keeps the layers on screen while they fade out
    @State private var mounted = false

    private var running: Bool { active && !reduceMotion }

    func body(content: Content) -> some View {
        content
            .overlay {
                if mounted {
                    TimelineView(.animation) { context in
                        // the web's linear `beam-spin`: one turn per duration
                        let turn = context.date.timeIntervalSinceReferenceDate
                            .truncatingRemainder(dividingBy: duration) / duration
                        BeamLayers(shape: shape, angle: turn * 360, dark: colorScheme == .dark)
                    }
                    .opacity(opacity)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                }
            }
            .onChange(of: running, initial: true) { _, on in
                // css `ease` timing, as the web's fade keyframes
                if on {
                    mounted = true
                    withAnimation(.timingCurve(0.25, 0.1, 0.25, 1, duration: 0.6)) { opacity = 1 }
                } else if mounted {
                    withAnimation(.timingCurve(0.25, 0.1, 0.25, 1, duration: 0.5)) {
                        opacity = 0
                    } completion: {
                        if !running { mounted = false }
                    }
                }
            }
    }
}

// the web's --color-1, --color-2 and --color-4. they are the same in both
// themes; --primary is Palette.primary
private enum BeamColor {
    static let color1 = Color(light: 0x54E9D2, dark: 0x54E9D2)
    static let color2 = Color(light: 0x31D2BE, dark: 0x31D2BE)
    static let color4 = Color(light: 0x1B9388, dark: 0x1B9388)
}

private struct BeamLayers<S: InsettableShape>: View {
    let shape: S
    /// The web's `--beam-angle`: degrees clockwise from the top.
    let angle: Double
    let dark: Bool

    var body: some View {
        ZStack {
            innerGlow
            ring
            bloom
        }
        .clipShape(shape)
        // one offscreen pass per frame for the three masked layers
        .drawingGroup()
    }

    // `::before`: a faint teal wash with an inner shadow, shown through a
    // wide window
    private var innerGlow: some View {
        ZStack {
            shape.fill(LinearGradient(
                colors: [Palette.primary.opacity(0.18), BeamColor.color2.opacity(0.1)],
                startPoint: .topLeading, endPoint: .bottomTrailing
            ))
            // inset 0 0 9px 1px: a band from just outside the edge, blurred
            // inward and clipped by the layer's shape
            shape.inset(by: -4)
                .strokeBorder(Palette.primary.opacity(0.2), lineWidth: 5)
                .blur(radius: 4.5)
        }
        .mask(window([(0, 0), (0.22, 0), (0.28, 0.12), (0.36, 0.4), (0.46, 1), (0.82, 1), (0.88, 0.4), (0.94, 0.12), (0.97, 0), (1, 0)]))
        .opacity(dark ? 0.42 : 0.26)
    }

    // `::after`: the 1-point teal ring, shown through a narrower window
    private var ring: some View {
        shape.strokeBorder(
            LinearGradient(colors: [BeamColor.color1, BeamColor.color4, BeamColor.color2], startPoint: .topLeading, endPoint: .bottomTrailing),
            lineWidth: 1
        )
        .mask(window([(0, 0), (0.3, 0), (0.36, 0.1), (0.44, 0.35), (0.52, 1), (0.8, 1), (0.86, 0.35), (0.92, 0.1), (0.95, 0), (1, 0)]))
        .opacity(dark ? 0.26 : 0.12)
    }

    // `[data-beam-bloom]`: a white (black in light mode) highlight at the
    // head of the beam, blurred 8 points
    private var bloom: some View {
        let tone: Color = dark ? .white : .black
        let peaks: [Double] = dark
            ? [0.03, 0.08, 0.2, 0.45, 0.85, 0.85, 0.45, 0.2, 0.08, 0.03]
            : [0.02, 0.08, 0.2, 0.4, 0.6, 0.6, 0.4, 0.2, 0.08, 0.02]
        let places: [Double] = [0.62, 0.65, 0.67, 0.69, 0.70, 0.705, 0.715, 0.73, 0.75, 0.78]
        var stops: [Gradient.Stop] = [.init(color: tone.opacity(0), location: 0.58)]
        stops += zip(peaks, places).map { .init(color: tone.opacity($0), location: $1) }
        stops.append(.init(color: tone.opacity(0), location: 0.82))
        return shape.strokeBorder(conic(stops), lineWidth: 1)
            .blur(radius: 8)
            .opacity(dark ? 0.24 : 0.34)
    }

    private func window(_ points: [(Double, Double)]) -> AngularGradient {
        conic(points.map { .init(color: .white.opacity($0.1), location: $0.0) })
    }

    // css conic gradients start at the top; SwiftUI's start at the trailing
    // edge, so turn back a quarter
    private func conic(_ stops: [Gradient.Stop]) -> AngularGradient {
        AngularGradient(
            stops: stops,
            center: .center,
            startAngle: .degrees(angle - 90),
            endAngle: .degrees(angle + 270)
        )
    }
}
