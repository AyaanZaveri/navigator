#if os(iOS)
import SwiftUI
import UIKit

/// Hides the tab bar while a pushed page is on screen, as the stream page
/// needs: it is a focused task with its own Back control.
///
/// SwiftUI's `toolbarVisibility(.hidden, for: .tabBar)` only brings the bar
/// back after a pop ends, so it snaps in late. This drives the tab bar
/// controller instead. The bar hides as the push starts and comes back as
/// the pop starts, including a back swipe, swipe down or pinch. A cancelled
/// swipe hides it again. A full-screen cover over the page (the player)
/// leaves the bar alone.
struct TabBarHiddenWhileShown: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> Host { Host() }
    func updateUIViewController(_ host: Host, context: Context) {}

    final class Host: UIViewController {
        /// Kept from the push, since a popped page no longer has them.
        private weak var tabs: UITabBarController?
        private weak var navigation: UINavigationController?

        override func loadView() {
            view = UIView()
            view.isUserInteractionEnabled = false
        }

        override func viewWillAppear(_ animated: Bool) {
            super.viewWillAppear(animated)
            tabs = tabBarController
            navigation = navigationController
            setTabBarHidden(true, animated: animated)
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            // Only a pop shows the bar, not a cover presented over the page.
            // SwiftUI's zoom pop leaves `isMovingFromParent` false, but the
            // stack drops the page as the pop starts.
            guard let page, let navigation, !navigation.viewControllers.contains(page) else { return }
            setTabBarHidden(false, animated: animated)
            transitionCoordinator?.notifyWhenInteractionChanges { [weak self] context in
                if context.isCancelled { self?.setTabBarHidden(true, animated: true) }
            }
        }

        override func viewDidDisappear(_ animated: Bool) {
            super.viewDidDisappear(animated)
            // A safety net if a pop skipped the transition above.
            if page?.parent == nil { setTabBarHidden(false, animated: false) }
        }

        /// The controller the navigation stack pushed: this host's ancestor
        /// whose parent is the navigation controller.
        private var page: UIViewController? {
            var controller: UIViewController? = self
            while let current = controller, !(current.parent is UINavigationController) {
                controller = current.parent
            }
            return controller
        }

        private func setTabBarHidden(_ hidden: Bool, animated: Bool) {
            guard let tabs = tabs ?? tabBarController, tabs.isTabBarHidden != hidden else { return }
            tabs.setTabBarHidden(hidden, animated: animated)
        }
    }
}
#endif
