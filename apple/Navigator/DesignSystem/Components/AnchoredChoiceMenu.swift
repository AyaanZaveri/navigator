#if os(iOS)
import SwiftUI
import UIKit

/// A native single-choice menu below its label. The button owns the original
/// touch so a press can slide straight into a choice without lifting first.
struct AnchoredChoiceMenu<Value: Hashable & Sendable>: UIViewRepresentable {
    struct Choice: Equatable, Sendable {
        let value: Value
        let label: String
        let identifier: String
    }

    let choices: [Choice]
    let selected: Value
    let identifier: String
    let accessibilityLabel: String
    var hint: String?
    var isSelected = false
    var usesButtonPreview = false
    let select: (Value) -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> AnchoredMenuButton {
        let button = AnchoredMenuButton(type: .custom)
        button.showsMenuAsPrimaryAction = true
        button.preferredMenuElementOrder = .fixed
        button.isAccessibilityElement = true
        return button
    }

    func updateUIView(_ button: AnchoredMenuButton, context: Context) {
        let coordinator = context.coordinator
        coordinator.select = select
        button.usesButtonPreview = usesButtonPreview
        button.accessibilityIdentifier = identifier
        button.accessibilityLabel = accessibilityLabel
        button.accessibilityHint = hint
        button.accessibilityTraits = isSelected ? [.button, .selected] : .button
        button.overrideUserInterfaceStyle = context.environment.colorScheme == .dark ? .dark : .light
        // Replacing the menu while it is open restarts its presentation.
        guard choices != coordinator.choices || selected != coordinator.selected else { return }
        coordinator.choices = choices
        coordinator.selected = selected
        let actions = choices.map { choice in
            UIAction(title: choice.label, identifier: UIAction.Identifier(choice.identifier),
                     state: choice.value == selected ? .on : .off) { _ in
                coordinator.select?(choice.value)
            }
        }
        button.menu = UIMenu(options: .singleSelection, children: actions)
    }

    @MainActor
    final class Coordinator {
        var choices: [Choice] = []
        var selected: Value?
        var select: ((Value) -> Void)?
    }
}

/// Attach the menu below the control. Season headings grow from a small
/// anchor so the text stays visible. Segments use the native button preview.
final class AnchoredMenuButton: UIButton {
    var usesButtonPreview = false
    private let anchor = UIView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))

    override init(frame: CGRect) {
        super.init(frame: frame)
        anchor.isUserInteractionEnabled = false
        anchor.backgroundColor = .clear
        addSubview(anchor)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        anchor.center = CGPoint(x: bounds.midX, y: bounds.maxY - 0.5)
    }

    override func menuAttachmentPoint(for configuration: UIContextMenuConfiguration) -> CGPoint {
        CGPoint(x: bounds.midX, y: bounds.maxY)
    }

    override func contextMenuInteraction(_ interaction: UIContextMenuInteraction,
                                         previewForHighlightingMenuWithConfiguration configuration: UIContextMenuConfiguration) -> UITargetedPreview? {
        if usesButtonPreview {
            return super.contextMenuInteraction(interaction, previewForHighlightingMenuWithConfiguration: configuration)
        }
        return anchorPreview()
    }

    override func contextMenuInteraction(_ interaction: UIContextMenuInteraction,
                                         previewForDismissingMenuWithConfiguration configuration: UIContextMenuConfiguration) -> UITargetedPreview? {
        if usesButtonPreview {
            return super.contextMenuInteraction(interaction, previewForDismissingMenuWithConfiguration: configuration)
        }
        return anchorPreview()
    }

    private func anchorPreview() -> UITargetedPreview? {
        guard window != nil else { return nil }
        let parameters = UIPreviewParameters()
        parameters.backgroundColor = .clear
        parameters.visiblePath = UIBezierPath(rect: anchor.bounds)
        return UITargetedPreview(view: anchor, parameters: parameters)
    }
}
#endif
