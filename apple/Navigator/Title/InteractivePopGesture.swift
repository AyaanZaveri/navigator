#if os(iOS)
import SwiftUI
import UIKit

/// Keeps the edge swipe back on a page that hides the navigation bar, as the
/// title page does. UIKit's own delegate refuses the swipe once the bar is
/// hidden. `isEnabled` turns it off while something on the page, such as
/// the stream page, owns the edge pan.
struct InteractivePopGesture: UIViewControllerRepresentable {
    var isEnabled: Bool

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> Host {
        Host(coordinator: context.coordinator)
    }

    func updateUIViewController(_ host: Host, context: Context) {
        context.coordinator.isEnabled = isEnabled
        host.attach()
    }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var isEnabled = true
        weak var navigation: UINavigationController?

        func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
            guard let navigation else { return false }
            return isEnabled && navigation.viewControllers.count > 1 && navigation.transitionCoordinator == nil
        }
    }

    /// Takes over the pop gesture's delegate while the page is on screen and
    /// hands the original back when it leaves.
    final class Host: UIViewController {
        private let coordinator: Coordinator
        private weak var original: UIGestureRecognizerDelegate?

        init(coordinator: Coordinator) {
            self.coordinator = coordinator
            super.init(nibName: nil, bundle: nil)
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }

        override func loadView() {
            view = UIView()
            view.isUserInteractionEnabled = false
        }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            attach()
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            guard let pop = navigationController?.interactivePopGestureRecognizer, pop.delegate === coordinator else { return }
            pop.delegate = original
        }

        func attach() {
            guard let navigation = navigationController, let pop = navigation.interactivePopGestureRecognizer else { return }
            coordinator.navigation = navigation
            if pop.delegate !== coordinator {
                original = pop.delegate
                pop.delegate = coordinator
            }
            pop.isEnabled = true
        }
    }
}
#endif
