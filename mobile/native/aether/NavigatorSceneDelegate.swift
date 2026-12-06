import React
import UIKit

// React Native publishes window dimensions from RCTDeviceInfo, which observes the
// frame of the key window it finds at startup. Under the scene lifecycle that
// lookup runs while the scene is still unattached, so no window is observed and
// rotation reaches it only through UIDeviceOrientationDidChangeNotification,
// which fires before UIKit resizes the window. JS then keeps the old width and
// height and every layout based on useWindowDimensions is cropped. This window
// reports each settled size change through the trait notification that
// RCTDeviceInfo already uses to re-read and dispatch the window dimensions.
final class NavigatorWindow: UIWindow {
  private var reportedSize = CGSize.zero

  override func layoutSubviews() {
    super.layoutSubviews()
    let size = bounds.size
    guard size != reportedSize, size.width > 0, size.height > 0 else { return }
    let initial = reportedSize == .zero
    reportedSize = size
    if initial { return }
    // The value of RCTUserInterfaceStyleDidChangeNotification. The Xcode 27
    // SDK imports that constant as Notification.Name and older SDKs import it
    // as String, so the raw value compiles with both.
    NotificationCenter.default.post(
      name: Notification.Name("RCTUserInterfaceStyleDidChangeNotification"),
      object: self,
      userInfo: [RCTUserInterfaceStyleDidChangeNotificationTraitCollectionKey: traitCollection]
    )
  }
}

// The iOS 27 SDK requires scenes. Expo SDK 56 still generates an app-delegate window.
@objc(NavigatorSceneDelegate)
final class NavigatorSceneDelegate: UIResponder, UIWindowSceneDelegate {
  var window: UIWindow?

  private var appDelegate: AppDelegate? {
    UIApplication.shared.delegate as? AppDelegate
  }

  func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options: UIScene.ConnectionOptions) {
    guard let windowScene = scene as? UIWindowScene,
          let appDelegate, let factory = appDelegate.reactNativeFactory else { return }

    let window = NavigatorWindow(windowScene: windowScene)
    self.window = window
    appDelegate.window = window

    let activity = options.userActivities.first { $0.activityType == NSUserActivityTypeBrowsingWeb }
    var launchOptions: [UIApplication.LaunchOptionsKey: Any] = [:]
    if let context = options.urlContexts.first {
      launchOptions[.url] = context.url
    }
    if let activity {
      launchOptions[.userActivityDictionary] = [
        "UIApplicationLaunchOptionsUserActivityTypeKey": activity.activityType,
        "UIApplicationLaunchOptionsUserActivityKey": activity,
      ]
    }
    factory.startReactNative(
      withModuleName: "main",
      in: window,
      launchOptions: launchOptions.isEmpty ? nil : launchOptions
    )

    // The development client receives its Metro URL through the Expo app delegate.
    self.scene(scene, openURLContexts: options.urlContexts)
    if let activity {
      self.scene(scene, continue: activity)
    }
  }

  func scene(_ scene: UIScene, openURLContexts contexts: Set<UIOpenURLContext>) {
    for context in contexts {
      var options: [UIApplication.OpenURLOptionsKey: Any] = [.openInPlace: context.options.openInPlace]
      options[.sourceApplication] = context.options.sourceApplication
      options[.annotation] = context.options.annotation
      _ = appDelegate?.application(.shared, open: context.url, options: options)
    }
  }

  func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
    _ = appDelegate?.application(.shared, continue: userActivity, restorationHandler: { _ in })
  }

  func sceneDidBecomeActive(_ scene: UIScene) {
    appDelegate?.applicationDidBecomeActive(.shared)
  }

  func sceneWillResignActive(_ scene: UIScene) {
    appDelegate?.applicationWillResignActive(.shared)
  }

  func sceneWillEnterForeground(_ scene: UIScene) {
    appDelegate?.applicationWillEnterForeground(.shared)
  }

  func sceneDidEnterBackground(_ scene: UIScene) {
    appDelegate?.applicationDidEnterBackground(.shared)
  }

  func sceneDidDisconnect(_ scene: UIScene) {
    if appDelegate?.window === window {
      appDelegate?.window = nil
    }
    window = nil
  }
}
