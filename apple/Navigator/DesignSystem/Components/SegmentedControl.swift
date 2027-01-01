#if os(iOS)
import SwiftUI

/// One of a few short choices that are always in sight, such as Search's
/// result type. It has the account pill's shape: a 44-point glass track with
/// a 36-point thumb 4 points inside it. The thumb has the size and the
/// colors of a selected `FilterChip`, so a choice looks the same on every tab.
/// Beside a search field it takes the field's `height`.
///
/// A tap or a slide along the track moves the thumb. The labels never move.
/// With Liquid Glass on, the thumb is the system's (`GlassSegments`): held, it
/// lifts into the clear lens of the tab bar. Without it, the thumb is drawn
/// here and stays flat.
struct SegmentedControl<Value: Hashable, SelectionMenu: View>: View {
    struct Segment {
        let value: Value
        let label: String
        /// What VoiceOver reads.
        let spoken: String
        let identifier: String
        /// A marked segment opens its menu when the viewer selects it again.
        var hasMenu = false
    }

    let title: String
    let identifier: String
    let segments: [Segment]
    let selection: Value
    var height: CGFloat = ControlMetrics.railHeight
    let selectionMenu: SelectionMenu
    let select: (Value) -> Void

    private struct Touch: Equatable {
        var index: Int
        var slides: Bool
    }

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.layoutDirection) private var layoutDirection
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.usesLiquidGlass) private var usesLiquidGlass
    @Environment(HapticsService.self) private var haptics
    // a gesture state, so a touch the system takes away leaves nothing behind.
    @GestureState private var touch: Touch?
    @State private var width: CGFloat = 0
    /// The line height of a label.
    @ScaledMetric(relativeTo: .subheadline) private var line: CGFloat = 20

    private let inset: CGFloat = 4

    var body: some View {
        let selected = segments.firstIndex { $0.value == selection } ?? 0
        Group {
            if #available(iOS 26, *), usesLiquidGlass {
                // the system keeps 2 of the 4 points itself.
                GlassSegments(labels: segments.map(\.label), menu: segments.firstIndex { $0.hasMenu },
                              selected: selected, choose: choose).padding(inset - 2)
            } else {
                drawn(selected: selected)
            }
        }
        .frame(height: max(height, line + Spacing.s * 2))
        .glassSurface(in: Capsule(), fallback: .fill(Palette.muted))
        // four labels share a phone's width, so they stop where the tab bar's do.
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        // the labels are drawn twice, so voiceover gets its own.
        .accessibilityChildren { elements(selected: selected) }
        .overlay {
            // Only the active menu segment takes the initial touch. Drags from
            // every other segment stay with the track, including across this one.
            if segments.indices.contains(selected), segments[selected].hasMenu {
                HStack(spacing: 0) {
                    ForEach(segments.indices, id: \.self) { index in
                        Color.clear
                            .allowsHitTesting(false)
                            .overlay { if index == selected { selectionMenu } }
                    }
                }
                .padding(.horizontal, inset)
                .frame(minHeight: ControlMetrics.minHeight)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(title)
        .accessibilityIdentifier(identifier)
    }

    private func drawn(selected: Int) -> some View {
        let action = Palette.Action.colors(for: colorScheme)
        // the thumb follows a slide, and the choice is made when the finger lifts.
        let index = touch.flatMap { $0.slides ? $0.index : nil } ?? selected
        return ZStack {
            labels(Palette.foreground, selected: selected)
            thumb(index).foregroundStyle(action.fill)
            // a label turns only where the thumb covers it, so none goes gray on the way.
            labels(action.label, selected: selected)
                .mask { thumb(index) }
        }
        .animation(reduceMotion ? nil : Motion.segment, value: index)
        .padding(inset)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        // 48 points for the finger.
        .contentShape(Rectangle().inset(by: min(0, (height - ControlMetrics.minHeight) / 2)))
        .gesture(slide)
    }

    private func labels(_ ink: Color, selected: Int) -> some View {
        HStack(spacing: 0) {
            ForEach(segments.indices, id: \.self) { index in
                let isPressed = touch == Touch(index: index, slides: false) && index != selected
                HStack(spacing: Spacing.xxs) {
                    Text(segments[index].label)
                        .navigatorFont(TypeRole.control.face(.semibold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                    if segments[index].hasMenu { LucideIcon(.chevronDown, size: 14) }
                }
                .foregroundStyle(ink)
                .opacity(isPressed ? 0.7 : 1)
                .padding(.horizontal, Spacing.xs)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }

    private func elements(selected: Int) -> some View {
        HStack(spacing: 0) {
            ForEach(segments.indices, id: \.self) { index in
                let segment = segments[index]
                if index == selected && segment.hasMenu {
                    // The native menu button supplies the selected accessibility element.
                    Color.clear.accessibilityHidden(true)
                } else {
                    Rectangle()
                        .accessibilityLabel(segment.spoken)
                        .accessibilityAddTraits(index == selected ? [.isButton, .isSelected] : .isButton)
                        .accessibilityIdentifier(segment.identifier)
                        .accessibilityAction { choose(index) }
                }
            }
        }
    }

    private func thumb(_ index: Int) -> some View {
        let segment = max(0, width - inset * 2) / CGFloat(max(1, segments.count))
        return Capsule()
            .frame(width: segment)
            .padding(.leading, segment * CGFloat(index))
            .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var slide: some Gesture {
        DragGesture(minimumDistance: 0)
            .updating($touch) { value, touch, _ in
                touch = Touch(index: index(at: value.location.x), slides: touch?.slides == true || abs(value.translation.width) > 8)
            }
            .onEnded { value in
                // a finger that left the row up or down changed its mind.
                guard abs(value.translation.height) < 60 else { return }
                let end = index(at: value.location.x)
                choose(end)
            }
    }

    private func index(at x: CGFloat) -> Int {
        let segment = max(1, width - inset * 2) / CGFloat(max(1, segments.count))
        let index = min(max(Int((x - inset) / segment), 0), segments.count - 1)
        return layoutDirection == .rightToLeft ? segments.count - 1 - index : index
    }

    private func choose(_ index: Int) {
        guard segments.indices.contains(index), segments[index].value != selection else { return }
        haptics.play(.selection)
        select(segments[index].value)
    }
}

/// The system's segments in the app's font and colors. Only they have the
/// tab bar's lens: a SwiftUI glass shape blurs the labels under it.
@available(iOS 26, *)
private struct GlassSegments: UIViewRepresentable {
    let labels: [String]
    let menu: Int?
    let selected: Int
    let choose: (Int) -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> SegmentsControl {
        let control = SegmentsControl()
        // VoiceOver uses the named elements in the SwiftUI track above.
        control.accessibilityElementsHidden = true
        control.addTarget(context.coordinator, action: #selector(Coordinator.changed(_:)), for: .valueChanged)
        return control
    }

    func updateUIView(_ control: SegmentsControl, context: Context) {
        let environment = context.environment
        let action = Palette.Action.colors(for: environment.colorScheme)
        context.coordinator.choose = choose
        control.semanticContentAttribute = environment.layoutDirection == .rightToLeft ? .forceRightToLeft : .forceLeftToRight
        control.look = .init(
            ink: UIColor(Palette.foreground),
            selectedInk: UIColor(action.label),
            fill: UIColor(action.fill),
            size: UIContentSizeCategory(environment.dynamicTypeSize)
        )
        control.menuIndex = menu
        control.show(labels, selected: selected, animated: !environment.accessibilityReduceMotion)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: SegmentsControl, context: Context) -> CGSize? {
        proposal.replacingUnspecifiedDimensions(by: uiView.intrinsicContentSize)
    }

    @MainActor
    final class Coordinator: NSObject {
        var choose: (Int) -> Void = { _ in }

        @objc func changed(_ control: UISegmentedControl) { choose(control.selectedSegmentIndex) }
    }
}

@available(iOS 26, *)
private final class SegmentsControl: UISegmentedControl {
    struct Look: Equatable {
        var ink: UIColor
        /// The label's color on the thumb's fill.
        var selectedInk: UIColor
        var fill: UIColor
        var size: UIContentSizeCategory
    }

    var look: Look? {
        didSet { if look != oldValue { paint() } }
    }

    var menuIndex: Int?
    private let chevron = CAShapeLayer()
    private var labels: [String] = []
    private var paintedSize: CGSize = .zero
    private var landing: Task<Void, Never>?
    /// The thumb is clear glass, held or on its way.
    private var isLifted = false {
        didSet { if isLifted != oldValue { paint() } }
    }

    func show(_ labels: [String], selected: Int, animated: Bool) {
        if labels != self.labels {
            self.labels = labels
            removeAllSegments()
            for (index, label) in labels.enumerated() { insertSegment(withTitle: label, at: index, animated: false) }
            selectedSegmentIndex = selected
            paint()
        } else if selected != selectedSegmentIndex {
            guard animated, window != nil else {
                selectedSegmentIndex = selected
                paint()
                return
            }
            // turned on from somewhere else, such as show all for live tv.
            UIView.animate(withDuration: 0.3) {
                self.selectedSegmentIndex = selected
                self.paint()
                self.layoutIfNeeded()
            }
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        // the system's own gray track would show as a second ring inside the glass one.
        for case let track as UIImageView in subviews { track.isHidden = true }
        if bounds.size != paintedSize { paint() }
    }

    // 48 points for the finger.
    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        bounds.insetBy(dx: 0, dy: min(0, (bounds.height - ControlMetrics.minHeight) / 2)).contains(point)
    }

    // a finger on the thumb lifts it into clear glass. there the label needs the track's ink, or it is black on dark.
    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        super.touchesBegan(touches, with: event)
        landing?.cancel()
        guard let x = touches.first?.location(in: self).x, numberOfSegments > 0, bounds.width > 0 else { return }
        let index = Int(x / bounds.width * CGFloat(numberOfSegments))
        let isMirrored = effectiveUserInterfaceLayoutDirection == .rightToLeft
        if (isMirrored ? numberOfSegments - 1 - index : index) == selectedSegmentIndex {
            isLifted = true
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        let before = selectedSegmentIndex
        let wasHeld = isLifted
        super.touchesEnded(touches, with: event)
        // a tap sends the thumb across as glass, so its label waits for it. a held one is already there.
        if selectedSegmentIndex != before {
            if UIAccessibility.isReduceMotionEnabled { paint() } else { isLifted = true }
        }
        land(after: wasHeld ? 0.05 : 0.2)
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        super.touchesCancelled(touches, with: event)
        land(after: 0.05)
    }

    private func land(after seconds: Double) {
        landing?.cancel()
        landing = Task { [weak self] in
            try? await Task.sleep(for: .seconds(seconds))
            if !Task.isCancelled { self?.isLifted = false }
        }
    }

    private func paint() {
        guard let look else { return }
        paintedSize = bounds.size
        let role = TypeRole.control.face(.semibold)
        let font = UIFontMetrics(forTextStyle: role.textStyle.uiTextStyle)
            .scaledFont(for: role.uiFont(scaled: false), compatibleWith: UITraitCollection(preferredContentSizeCategory: look.size))
        // large text gives way a little before a label is cut.
        let room = bounds.width / CGFloat(max(1, labels.count)) - Spacing.xs * 2
        let mark: CGFloat = 14 + Spacing.xxs
        let widest = labels.enumerated().map { index, label in
            (label as NSString).size(withAttributes: [.font: font]).width + (index == menuIndex ? mark : 0)
        }.max() ?? 0
        let fitted = room > 0 && widest > room ? font.withSize(font.pointSize * max(0.75, room / widest)) : font
        selectedSegmentTintColor = look.fill
        setTitleTextAttributes([.font: fitted, .foregroundColor: look.ink], for: .normal)
        setTitleTextAttributes([.font: fitted, .foregroundColor: isLifted ? look.ink : look.selectedInk], for: .selected)
        // Keep the system thumb and its drag gesture. The trailing mark takes
        // the same space as in the SwiftUI label, including in right-to-left layouts.
        guard let menuIndex, labels.indices.contains(menuIndex) else {
            chevron.removeFromSuperlayer()
            return
        }
        let rtl = effectiveUserInterfaceLayoutDirection == .rightToLeft
        let sign: CGFloat = rtl ? -1 : 1
        setContentOffset(CGSize(width: -sign * mark / 2, height: 0), forSegmentAt: menuIndex)
        let column = rtl ? labels.count - 1 - menuIndex : menuIndex
        let center = (CGFloat(column) + 0.5) * bounds.width / CGFloat(labels.count)
        let text = (labels[menuIndex] as NSString).size(withAttributes: [.font: fitted]).width
        let x = center + sign * (text + Spacing.xxs) / 2
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        chevron.path = LucideShape(icon: .chevronDown).path(in: CGRect(x: x - 7, y: bounds.midY - 7, width: 14, height: 14)).cgPath
        chevron.zPosition = 1
        chevron.lineWidth = 14 * 2 / 24
        chevron.lineCap = .round
        chevron.lineJoin = .round
        chevron.fillColor = nil
        chevron.strokeColor = (selectedSegmentIndex == menuIndex && !isLifted ? look.selectedInk : look.ink).cgColor
        if chevron.superlayer == nil { layer.addSublayer(chevron) }
        CATransaction.commit()
    }
}
#endif
