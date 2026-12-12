#if os(iOS)
import NavigatorKit
import SwiftUI

/// Render the Navigator mark once per size as a template for the tab bar.
/// The bar applies its own tint.
enum AskNavigatorTabIcon {
    @MainActor static let image = render(inset: 0)

    /// The iPad top bar scales and crops images. Inset the mark so both
    /// tips stay visible.
    @MainActor static let regularImage = render(inset: 2)

    @MainActor static func image(regularWidth: Bool) -> UIImage {
        regularWidth ? regularImage : image
    }

    @MainActor private static func render(inset: CGFloat) -> UIImage {
        let icon = NavigatorMark(size: 24 - inset * 2)
            .frame(width: 24, height: 24)
        let renderer = ImageRenderer(content: icon)
        renderer.scale = 3
        return (renderer.uiImage ?? UIImage()).withRenderingMode(.alwaysTemplate)
    }

    /// Show Ask Navigator in a separate glass circle at the trailing edge.
    /// iOS 27 gives that circle to a prominent tab. iOS 26 gave it to search.
    static var role: TabRole? { role(regularWidth: false) }

    /// The role for a window's width. The iPad top bar draws a prominent
    /// tab as one more text tab, so a regular width uses search there.
    static func role(regularWidth: Bool) -> TabRole? {
        // A search tab keeps the mark apart from the text tabs on iPad.
        if regularWidth { return .search }
        if #available(iOS 27, *) { return .prominent }
        return .search
    }
}

/// The titles on screen that Ask Navigator can talk about, newest first.
/// Each title page reports itself while it is visible, so Navigator knows
/// "play this" means the page under it.
@MainActor @Observable
final class AskContextTracker {
    private struct Entry {
        let id: UUID
        var context: AskContext
    }

    private var entries: [Entry] = []

    var current: AskContext { entries.last?.context ?? .none }

    func report(_ context: AskContext, for id: UUID) {
        if let index = entries.firstIndex(where: { $0.id == id }) {
            entries[index].context = context
        } else {
            entries.append(Entry(id: id, context: context))
        }
    }

    func remove(_ id: UUID) {
        entries.removeAll { $0.id == id }
    }
}

extension View {
    /// Tells Ask Navigator which title this screen shows.
    func askContext(_ context: AskContext) -> some View {
        modifier(AskContextReporter(context: context))
    }

    /// Presents Ask Navigator over the whole shell, with `context` as the
    /// title it talks about.
    func askNavigatorCover(isPresented: Binding<Bool>, context: AskContext) -> some View {
        modifier(AskNavigatorCover(presented: isPresented, context: context))
    }
}

private struct AskContextReporter: ViewModifier {
    let context: AskContext

    @Environment(AskContextTracker.self) private var tracker: AskContextTracker?
    @State private var id = UUID()
    @State private var visible = false

    func body(content: Content) -> some View {
        content
            .onAppear {
                visible = true
                tracker?.report(context, for: id)
            }
            // details load after the page opens; a hidden page must not
            // put itself back on top
            .onChange(of: context) { _, context in
                if visible { tracker?.report(context, for: id) }
            }
            .onDisappear {
                visible = false
                tracker?.remove(id)
            }
    }
}

private struct AskNavigatorCover: ViewModifier {
    @Binding var presented: Bool
    let context: AskContext

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(AppRouter.self) private var router
    @State private var destination: AskDestination?

    func body(content: Content) -> some View {
        content
            // a cover over everything, so the composer floats above the
            // tab bar and the keyboard; it fades itself in and out instead
            // of the system slide
            .fullScreenCover(isPresented: $presented, onDismiss: go) {
                AskNavigatorOverlay(actions: AskNavigatorActions(app: app, settings: settings, context: context)) { place in
                    destination = place
                    var transaction = Transaction()
                    transaction.disablesAnimations = true
                    withTransaction(transaction) { presented = false }
                }
                .presentationBackground(.clear)
            }
    }

    // the player is a full-screen cover on the root view; it can only
    // open once this cover has finished closing
    private func go() {
        guard let destination else { return }
        self.destination = nil
        switch destination {
        case let .route(route, artwork):
            router.open(route, artwork: artwork)
        }
    }
}
#endif
