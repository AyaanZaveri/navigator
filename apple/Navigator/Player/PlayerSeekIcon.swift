import SwiftUI

/// Navigator's seek-backward / seek-forward 24x24 icon split into two layers:
/// only the circular arrow rotates around the arc center `(12, 13)`, while the
/// "10" remains stationary (matching Apple TV's skip animation).
struct PlayerSeekIcon: View {
    let isForward: Bool
    let size: CGFloat
    let arrowRotation: Double
    var color: Color = .white

    var body: some View {
        ZStack {
            // Rotating circular arrow layer anchored at the exact arc center (12, 13).
            Canvas { context, canvas in
                let s = min(canvas.width, canvas.height) / 24
                let style = StrokeStyle(lineWidth: 1.75 * s, lineCap: .round, lineJoin: .round)
                let center = CGPoint(x: 12 * s, y: 13 * s)
                let radius = 8.5 * s

                var arc = Path()
                var head = Path()

                if isForward {
                    arc.move(to: CGPoint(x: 14 * s, y: 4.5 * s))
                    arc.addLine(to: CGPoint(x: 12 * s, y: 4.5 * s))
                    arc.addArc(
                        center: center,
                        radius: radius,
                        startAngle: .degrees(-90),
                        endAngle: .degrees(-30),
                        clockwise: true
                    )
                    head.move(to: CGPoint(x: 11.5 * s, y: 2 * s))
                    head.addLine(to: CGPoint(x: 14 * s, y: 4.5 * s))
                    head.addLine(to: CGPoint(x: 11.5 * s, y: 7 * s))
                } else {
                    arc.move(to: CGPoint(x: 10 * s, y: 4.5 * s))
                    arc.addLine(to: CGPoint(x: 12 * s, y: 4.5 * s))
                    arc.addArc(
                        center: center,
                        radius: radius,
                        startAngle: .degrees(-90),
                        endAngle: .degrees(210),
                        clockwise: false
                    )
                    head.move(to: CGPoint(x: 12.5 * s, y: 2 * s))
                    head.addLine(to: CGPoint(x: 10 * s, y: 4.5 * s))
                    head.addLine(to: CGPoint(x: 12.5 * s, y: 7 * s))
                }

                context.stroke(arc, with: .color(color), style: style)
                context.stroke(head, with: .color(color), style: style)
            }
            .rotationEffect(.degrees(arrowRotation), anchor: UnitPoint(x: 0.5, y: 13.0 / 24.0))

            // Stationary "10" layer.
            Canvas { context, canvas in
                let s = min(canvas.width, canvas.height) / 24
                let style = StrokeStyle(lineWidth: 1.75 * s, lineCap: .round, lineJoin: .round)

                var one = Path()
                one.move(to: CGPoint(x: 7.75 * s, y: 11 * s))
                one.addLine(to: CGPoint(x: 9.25 * s, y: 9.5 * s))
                one.addLine(to: CGPoint(x: 9.25 * s, y: 16.5 * s))

                let zero = Path(
                    roundedRect: CGRect(x: 12.25 * s, y: 9.5 * s, width: 4.25 * s, height: 7 * s),
                    cornerRadius: 2.125 * s
                )

                context.stroke(one, with: .color(color), style: style)
                context.stroke(zero, with: .color(color), style: style)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
