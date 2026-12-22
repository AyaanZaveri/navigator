import SwiftUI

/// Navigator's 24x24 seek arrow with any configured interval (`5`, `10`, `15`,
/// `30`, `45`, `60` seconds) centered inside the circular arc.
/// Uses Navigator's exact vector glyph for 10 seconds and `SunghyunSans-SemiBold`
/// centered on `(12, 13)` for all other intervals.
struct PlayerSeekIntervalIcon: View {
    let isForward: Bool
    let seconds: Int
    let size: CGFloat
    var color: Color = .white

    var body: some View {
        if seconds == 10 {
            PlayerIconView(icon: isForward ? .seekForward : .seekBack, size: size, color: color)
        } else {
            ZStack {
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

                // Optical center of the r=8.5 arc sits at y = 13/24 (+1/24 below midY).
                Text("\(seconds)")
                    .font(.custom(PlayerFont.Face.semibold.rawValue, fixedSize: (size * 0.40).rounded()))
                    .monospacedDigit()
                    .foregroundStyle(color)
                    .offset(y: size / 24)
            }
            .frame(width: size, height: size)
            .accessibilityHidden(true)
        }
    }
}
