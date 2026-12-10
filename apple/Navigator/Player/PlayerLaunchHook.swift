import NavigatorKit
import SwiftUI

/// Debug builds only: opens the player for an item named in the launch
/// arguments once a session is signed in, so UI tests and Maestro can reach
/// titles that are not on Home.
///
///     -NavigatorPlayItemID <item id> [-NavigatorPlayMediaSourceID <source id>]
///
/// A show plays the episode its Play button would. Release builds ignore
/// the arguments.
struct PlayerLaunchHook: ViewModifier {
    @Environment(AppModel.self) private var model
    @Environment(PlaybackController.self) private var playback
    @State private var handled = false

    func body(content: Content) -> some View {
        #if DEBUG
        content.onChange(of: model.phase, initial: true) { _, phase in
            let defaults = UserDefaults.standard
            guard !handled, phase == .signedIn, let service = model.service,
                  let id = defaults.string(forKey: "NavigatorPlayItemID"), !id.isEmpty
            else { return }
            // Once per launch, and not tied to the view: Home loading
            // redraws the root, which would cancel a view task.
            handled = true
            let sourceID = defaults.string(forKey: "NavigatorPlayMediaSourceID")
            Task {
                guard let item = try? await service.loadItem(id: id),
                      let target = try? await service.playTarget(for: item)
                else { return }
                playback.play(target, mediaSourceID: sourceID)
            }
        }
        #else
        content
        #endif
    }
}
