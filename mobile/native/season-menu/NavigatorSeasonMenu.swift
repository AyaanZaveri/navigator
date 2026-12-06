internal import ExpoModulesCore
import UIKit

/// The season picker's system menu, attached below its label like the Apple
/// TV app. SwiftUI's `Menu` (Expo UI) exposes no placement, so iOS 26 grows
/// it out of the trigger and covers the label. A UIKit button controls both
/// the attachment point and the point the Liquid Glass menu grows from.
///
/// The React Native label stays a separate sibling; this view is a
/// transparent overlay with no React children, so Fabric's child indexes
/// never include the native button.
final class NavigatorSeasonMenu: Module {
  func definition() -> ModuleDefinition {
    Name("NavigatorSeasonMenu")

    View(NavigatorSeasonMenuView.self) {
      Events("onSelectSeason")

      Prop("values") { (view, values: [Int]) in
        MainActor.assumeIsolated { view.values = values }
      }

      Prop("labels") { (view, labels: [String]) in
        MainActor.assumeIsolated { view.labels = labels }
      }

      Prop("selected") { (view, selected: Int) in
        MainActor.assumeIsolated { view.selected = selected }
      }

      Prop("menuTitle") { (view, title: String) in
        MainActor.assumeIsolated { view.menuTitle = title }
      }

      Prop("menuAccessibilityLabel") { (view, label: String) in
        MainActor.assumeIsolated { view.menuAccessibilityLabel = label }
      }

      Prop("menuTestID") { (view, testID: String) in
        MainActor.assumeIsolated { view.menuTestID = testID }
      }

      Prop("appearance") { (view, appearance: String) in
        MainActor.assumeIsolated { view.appearance = appearance }
      }

      OnViewDidUpdateProps { view in
        MainActor.assumeIsolated { view.applyProps() }
      }
    }
  }
}

@MainActor
private final class NavigatorSeasonMenuView: ExpoView {
  private struct MenuState: Equatable {
    var values: [Int]
    var labels: [String]
    var selected: Int
    var title: String
  }

  let onSelectSeason = EventDispatcher()

  var values: [Int] = []
  var labels: [String] = []
  var selected = 0
  var menuTitle = ""
  var menuAccessibilityLabel = ""
  var menuTestID = ""
  var appearance = ""

  private let button = NavigatorSeasonMenuButton(type: .custom)
  private var appliedMenu: MenuState?

  required init(appContext: AppContext? = nil) {
    super.init(appContext: appContext)
    backgroundColor = .clear
    isAccessibilityElement = false
    button.showsMenuAsPrimaryAction = true
    button.preferredMenuElementOrder = .fixed
    button.isAccessibilityElement = true
    button.accessibilityTraits = .button
    addSubview(button)
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    button.frame = bounds
  }

  func applyProps() {
    button.accessibilityLabel = menuAccessibilityLabel
    button.accessibilityIdentifier = menuTestID.isEmpty ? nil : menuTestID
    switch appearance {
    case "dark": button.overrideUserInterfaceStyle = .dark
    case "light": button.overrideUserInterfaceStyle = .light
    default: button.overrideUserInterfaceStyle = .unspecified
    }

    // Rebuild only for a real change. Replacing the menu of an open
    // presentation restarts its content, so ordinary React re-renders must
    // not touch it.
    let state = MenuState(values: values, labels: labels, selected: selected, title: menuTitle)
    guard state != appliedMenu else { return }
    appliedMenu = state
    let count = min(values.count, labels.count)
    let actions = (0..<count).map { index -> UIAction in
      let value = values[index]
      return UIAction(title: labels[index], state: value == selected ? .on : .off) { [weak self] _ in
        self?.onSelectSeason(["value": value])
      }
    }
    button.menu = UIMenu(title: menuTitle, options: .singleSelection, children: actions)
  }
}

/// A button whose menu attaches to, and grows from, its bottom center.
@MainActor
private final class NavigatorSeasonMenuButton: UIButton {
  /// The menu's morph source. A 1pt point under the label keeps the label
  /// itself visible instead of turning it into the menu platter.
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
    anchorPreview()
  }

  override func contextMenuInteraction(_ interaction: UIContextMenuInteraction,
                                       previewForDismissingMenuWithConfiguration configuration: UIContextMenuConfiguration) -> UITargetedPreview? {
    anchorPreview()
  }

  private func anchorPreview() -> UITargetedPreview? {
    guard window != nil else { return nil }
    let parameters = UIPreviewParameters()
    parameters.backgroundColor = .clear
    parameters.visiblePath = UIBezierPath(rect: anchor.bounds)
    return UITargetedPreview(view: anchor, parameters: parameters)
  }
}
