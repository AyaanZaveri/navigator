#if os(iOS)
import NavigatorKit
import SwiftUI

/// The ship button that opens Ask Navigator over the current screen. It
/// matches Back on title pages: a compact round glass button. It hides on
/// devices that cannot run Apple's on-device model.
struct AskNavigatorButton: View {
    let context: AskContext

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @State private var presented = false
    @State private var destination: AskDestination?

    var body: some View {
        if AskAvailability.current != .unsupported {
            Button {
                haptics.play(.selection)
                present(true)
            } label: {
                LucideIcon(.ship, size: 21)
            }
            .glassIconButton(compact: true)
            .accessibilityLabel("Ask Navigator")
            .accessibilityIdentifier("ask-navigator")
            .fullScreenCover(isPresented: $presented, onDismiss: go) {
                AskNavigatorOverlay(actions: AskNavigatorActions(app: app, settings: settings, context: context)) { place in
                    destination = place
                    present(false)
                }
                .presentationBackground(.clear)
            }
        }
    }

    // a cover over everything, so the composer floats above the tab bar
    // and the keyboard; it fades itself in and out instead of the
    // system slide
    private func present(_ shown: Bool) {
        var transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) { presented = shown }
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

/// Ask Navigator as on the web: a floating glass composer above the
/// keyboard, with the conversation in a glass panel over it. The screen it
/// opened from stays dimmed behind, and a tap there closes it.
struct AskNavigatorOverlay: View {
    let actions: AskNavigatorActions
    let close: (AskDestination?) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shown = false

    var body: some View {
        ZStack(alignment: .bottom) {
            Color.black.opacity(shown ? 0.3 : 0)
                .ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture { dismiss(nil) }
                .accessibilityHidden(true)
            Group {
                if #available(iOS 26, *), AskAvailability.current == .available {
                    AskNavigatorPanel(actions: actions) { dismiss($0) }
                } else {
                    AskUnavailableView(availability: AskAvailability.current)
                }
            }
            .padding(.horizontal, Spacing.m)
            .padding(.bottom, Spacing.s)
            .opacity(shown ? 1 : 0)
            // rises with the keyboard; a fade alone with reduce motion
            .offset(y: shown || reduceMotion ? 0 : 16)
        }
        // voiceover's two-finger scrub closes it, as the dim area does
        .accessibilityAction(.escape) { dismiss(nil) }
        .onAppear { withAnimation(Motion.easeOut(0.3)) { shown = true } }
    }

    private func dismiss(_ destination: AskDestination?) {
        withAnimation(Motion.easeOut(0.15)) { shown = false } completion: { close(destination) }
    }
}

/// Radius of the composer capsule and the panel above it. The panel's 12
/// point inset around 14-point result rows makes the corners concentric.
private let askRadius: CGFloat = 26

@available(iOS 26, *)
private struct AskNavigatorPanel: View {
    let actions: AskNavigatorActions
    let onDestination: (AskDestination) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var conversation: AskNavigatorConversation?
    @State private var draft = ""
    @State private var transcriptHeight: CGFloat = 0
    @FocusState private var composerFocused: Bool

    var body: some View {
        VStack(spacing: Spacing.s) {
            if let conversation {
                if !conversation.messages.isEmpty {
                    transcript(conversation)
                        .transition(.opacity)
                }
                composer(conversation)
            }
        }
        .animation(reduceMotion ? nil : Motion.reveal, value: conversation?.messages.isEmpty)
        .onAppear {
            guard conversation == nil else { return }
            let conversation = AskNavigatorConversation(actions: actions)
            conversation.prewarm()
            self.conversation = conversation
            composerFocused = true
        }
        .onChange(of: conversation?.destination) { _, destination in
            if let destination { onDestination(destination) }
        }
        .onChange(of: conversation?.isResponding) { was, now in
            // voiceover reads the finished reply, as a chat app would
            guard was == true, now == false, let reply = conversation?.messages.last,
                  reply.role == .navigator, !reply.text.isEmpty else { return }
            AccessibilityNotification.Announcement(reply.text).post()
        }
    }

    // MARK: Transcript

    private func transcript(_ conversation: AskNavigatorConversation) -> some View {
        let shape = RoundedRectangle(cornerRadius: askRadius, style: .continuous)
        return ScrollViewReader { reader in
            ScrollView {
                VStack(alignment: .leading, spacing: Spacing.l) {
                    ForEach(conversation.messages) { message in
                        AskMessageRow(message: message, working: conversation.isResponding && message.id == conversation.messages.last?.id,
                                      activity: conversation.activity) { entry in
                            conversation.open(entry)
                        }
                        .id(message.id)
                        .transition(.opacity)
                    }
                    Color.clear.frame(height: 1).id(Self.bottom)
                }
                .padding(Spacing.m)
                .frame(maxWidth: .infinity, alignment: .leading)
                .animation(reduceMotion ? nil : Motion.reveal, value: conversation.messages.count)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .defaultScrollAnchor(.bottom)
            // hugs a short answer and scrolls a long one: as tall as its
            // content, up to the room above the composer
            .onScrollGeometryChange(for: CGFloat.self) { $0.contentSize.height } action: { _, height in
                transcriptHeight = height
            }
            .frame(maxHeight: transcriptHeight)
            .onChange(of: conversation.messages.last?.text) {
                reader.scrollTo(Self.bottom, anchor: .bottom)
            }
            .onChange(of: conversation.messages.count) {
                withAnimation(reduceMotion ? nil : Motion.reveal) { reader.scrollTo(Self.bottom, anchor: .bottom) }
            }
        }
        .clipShape(shape)
        .glassSurface(in: shape)
    }

    private static let bottom = "ask-bottom"

    // MARK: Composer

    /// The web composer: the ship, the field and the send button in one
    /// glass capsule.
    private func composer(_ conversation: AskNavigatorConversation) -> some View {
        HStack(spacing: Spacing.s) {
            LucideIcon(.ship, size: 20)
                .foregroundStyle(Palette.mutedForeground)
                .accessibilityHidden(true)
            TextField("", text: $draft, prompt: navigatorPrompt(placeholder))
                .foregroundStyle(Palette.foreground)
                .focused($composerFocused)
                .submitLabel(.send)
                .onSubmit { send(draft, in: conversation) }
                .accessibilityLabel("Message Navigator")
                .accessibilityIdentifier("ask-composer")
            AskSendButton(responding: conversation.isResponding, enabled: !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                if conversation.isResponding {
                    conversation.stop()
                } else {
                    send(draft, in: conversation)
                }
            }
        }
        // 8 points around the 36-point send circle: concentric with the
        // 52-point capsule
        .glassField(leading: Spacing.m, trailing: 4)
    }

    // the web composer's wording, scoped to what runs on this device
    private var placeholder: String {
        if let name = actions.context.name { return "Ask about \(name)…" }
        return "Ask about a movie or show…"
    }

    private func send(_ text: String, in conversation: AskNavigatorConversation) {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !conversation.isResponding else { return }
        conversation.send(text)
        draft = ""
    }
}

/// Send, or Stop while Navigator answers: a filled circle inside the
/// composer, as on the web.
private struct AskSendButton: View {
    let responding: Bool
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        let active = responding || enabled
        Button(action: action) {
            ZStack {
                Circle()
                    .fill(active ? Palette.foreground : Palette.secondary)
                if responding {
                    RoundedRectangle(cornerRadius: 2.5, style: .continuous)
                        .fill(Palette.background)
                        .frame(width: 11, height: 11)
                } else {
                    LucideIcon(.arrowUp, size: 18, strokeWidth: 2.25)
                        .foregroundStyle(active ? Palette.background : Palette.mutedForeground)
                }
            }
            .frame(width: 36, height: 36)
            // a 44-point target inside the 52-point capsule
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
        }
        .cardButton()
        .disabled(!active)
        .accessibilityLabel(responding ? "Stop response" : "Send message")
        .accessibilityIdentifier("ask-send")
    }
}

// MARK: Pieces

private struct AskMessageRow: View {
    let message: AskMessage
    let working: Bool
    let activity: String?
    let open: (CatalogEntry) -> Void

    var body: some View {
        switch message.role {
        case .person:
            Text(message.text)
                .navigatorFont(.body)
                .foregroundStyle(Palette.secondaryForeground)
                .padding(.horizontal, Spacing.m)
                .padding(.vertical, Spacing.s)
                .background(Palette.secondary, in: RoundedRectangle(cornerRadius: Radius.plate, style: .continuous))
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.leading, Spacing.huge)
                .accessibilityLabel("You: \(message.text)")
        case .navigator:
            // as on the web: the titles the reply used, then its words
            VStack(alignment: .leading, spacing: Spacing.m) {
                ForEach(message.results) { entry in
                    AskResultRow(entry: entry) { open(entry) }
                }
                if message.text.isEmpty, working {
                    AskWorking(activity: activity)
                } else if !message.text.isEmpty {
                    Text(message.text)
                        .navigatorFont(.body)
                        .foregroundStyle(Palette.foreground)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// The status line while the model or a tool works.
private struct AskWorking: View {
    let activity: String?

    var body: some View {
        HStack(spacing: Spacing.s) {
            ProgressView()
                .controlSize(.small)
            Text(activity ?? "Thinking")
                .navigatorFont(.caption)
                .foregroundStyle(Palette.mutedForeground)
                .contentTransition(.opacity)
                .animation(Motion.select, value: activity)
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.updatesFrequently)
    }
}

/// A title the reply used, as the web's result card: a poster beside the
/// name, with type, year and rating under it. A tap opens its page.
private struct AskResultRow: View {
    let entry: CatalogEntry
    let action: () -> Void

    @Environment(\.displayScale) private var displayScale

    var body: some View {
        Button(action: action) {
            HStack(spacing: Spacing.m) {
                ArtworkImage(sources: ArtworkURL.candidates([entry.title.poster], usage: .poster, pixelWidth: 44 * displayScale))
                    .frame(width: 44, height: 66)
                    .clipShape(RoundedRectangle(cornerRadius: Radius.small, style: .continuous))
                VStack(alignment: .leading, spacing: Spacing.xxs) {
                    Text(entry.title.name)
                        .navigatorFont(.bodyMedium)
                        .foregroundStyle(Palette.foreground)
                        .lineLimit(2)
                    Text(subtitle)
                        .navigatorFont(.caption)
                        .foregroundStyle(Palette.mutedForeground)
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .cardButton()
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(entry.title.name), \(spoken)")
        .accessibilityHint("Opens the title page")
        .accessibilityIdentifier("ask-result")
    }

    private var kind: String { entry.title.kind == .movie ? "Movie" : "TV Series" }

    private var subtitle: String {
        let rating = TitleFormat.rating(entry.title.imdbRating).map { "IMDb \($0)" }
        let parts = [kind, entry.title.year.map(String.init), rating, entry.libraryItemID == nil ? "Not in library" : nil]
        return parts.compactMap { $0 }.joined(separator: " · ")
    }

    private var spoken: String {
        let rating = TitleFormat.rating(entry.title.imdbRating).map { "IMDb \($0) out of 10" }
        let parts = [kind, entry.title.year.map(String.init), rating, entry.libraryItemID == nil ? "Not in library" : nil]
        return parts.compactMap { $0 }.joined(separator: ", ")
    }
}

private struct AskUnavailableView: View {
    let availability: AskAvailability

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.s) {
            HStack(spacing: Spacing.s) {
                LucideIcon(.ship, size: 20)
                    .foregroundStyle(Palette.mutedForeground)
                    .accessibilityHidden(true)
                Text(title)
                    .navigatorFont(.headline)
                    .foregroundStyle(Palette.foreground)
            }
            Text(message)
                .navigatorFont(.caption)
                .foregroundStyle(Palette.mutedForeground)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(Spacing.l)
        .glassSurface(in: RoundedRectangle(cornerRadius: askRadius, style: .continuous))
    }

    private var title: String {
        availability == .preparing ? "Apple Intelligence is getting ready" : "Turn on Apple Intelligence"
    }

    private var message: String {
        availability == .preparing
            ? "Ask Navigator runs on Apple’s on-device model, which is still downloading. Try again in a few minutes."
            : "Ask Navigator runs on Apple’s on-device model. Turn on Apple Intelligence in the Settings app to use it."
    }
}

// MARK: Context

extension AskContext {
    /// The title page's title. A library page can play; a catalog page can
    /// only answer questions and open other titles.
    @MainActor
    init(page model: TitleModel) {
        let libraryItem = model.isCatalog ? nil : model.item
        var title = model.details?.metadata ?? model.catalog?.title
        if title == nil, let details = model.details {
            // a library title with no provider match still has facts
            var fallback = CatalogTitle(id: details.imdbID ?? details.item.id,
                                        kind: details.item.kind == .movie ? .movie : .series, name: details.item.name)
            fallback.year = details.item.year
            fallback.overview = details.overview
            fallback.certification = details.certification
            fallback.runtimeLabel = details.runtimeLabel
            fallback.genres = details.genres
            fallback.imdbRating = details.communityRating
            fallback.people = details.people
            title = fallback
        }
        self.init(title: title, libraryItem: libraryItem)
    }
}

/// Where the ship button sits on a screen without a title page toolbar
/// (Home): the same spot and gutter as Back mirrored to the trailing edge,
/// in the iPad tab bar's row when the bar sits at the top.
struct AskNavigatorCorner: View {
    let metrics: LayoutMetrics
    let topInset: CGFloat

    var body: some View {
        let width = Double(metrics.width)
        let tablet = TitleLayout.isTablet(width: width, height: Double(metrics.height))
        let gutter = TitleLayout.gutter(roomy: TitleLayout.isRoomy(width: width))
        let toolbar = ArtworkToolbar(topInset: Double(topInset), fontScale: 1, gutter: gutter, tablet: tablet,
                                     windowTopInset: Self.windowTopInset.map(Double.init))
        AskNavigatorButton(context: .none)
            .padding(.trailing, toolbar.backGutter - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2)
            .padding(.top, toolbar.paddingTop)
            .ignoresSafeArea(edges: .top)
    }

    // the window's status bar inset, without the room the iPad floating
    // tab bar adds; the same reading the title page uses for Back
    private static var windowTopInset: CGFloat? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        return scene?.keyWindow?.safeAreaInsets.top
    }
}
#endif
