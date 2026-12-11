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
    @Namespace private var zoom

    var body: some View {
        if AskAvailability.current != .unsupported {
            Button {
                haptics.play(.selection)
                presented = true
            } label: {
                LucideIcon(.ship, size: 21)
            }
            .glassIconButton(compact: true)
            // the sheet grows out of the glass and shrinks back into it, as
            // system glass buttons open their sheets
            .matchedTransitionSource(id: "ask", in: zoom)
            .accessibilityLabel("Ask Navigator")
            .accessibilityIdentifier("ask-navigator")
            .sheet(isPresented: $presented, onDismiss: go) {
                AskNavigatorSheet(actions: AskNavigatorActions(app: app, settings: settings, context: context)) { place in
                    destination = place
                    presented = false
                }
                .navigationTransition(.zoom(sourceID: "ask", in: zoom))
            }
        }
    }

    // the player is a full-screen cover on the root view; it can only
    // open once this sheet has finished closing
    private func go() {
        guard let destination else { return }
        self.destination = nil
        switch destination {
        case let .route(route, artwork):
            router.open(route, artwork: artwork)
        }
    }
}

/// Ask Navigator: a short transcript over a composer, in a sheet so the
/// screen it was opened from stays the context.
struct AskNavigatorSheet: View {
    let actions: AskNavigatorActions
    let onDestination: (AskDestination) -> Void

    /// The empty sheet's height: header, shortcuts and composer, measured.
    @State private var restingHeight: CGFloat = 0
    /// Nil while the sheet rests at its measured height, before the first
    /// question.
    @State private var chosenDetent: PresentationDetent?

    var body: some View {
        Group {
            if #available(iOS 26, *), AskAvailability.current == .available {
                AskNavigatorPanel(actions: actions, onDestination: onDestination, restingHeight: $restingHeight) {
                    // the first question grows the sheet so its answer and
                    // any title choices have room
                    if chosenDetent == nil { chosenDetent = .medium }
                }
            } else {
                AskUnavailableView(availability: AskAvailability.current)
            }
        }
        // the composer focuses on open, and the keyboard lifts a sheet to
        // its largest detent; offering only the short height until the
        // first question keeps it short
        .presentationDetents(chosenDetent == nil ? [resting] : [.medium, .large], selection: detent)
        .presentationDragIndicator(.visible)
    }

    private var resting: PresentationDetent {
        restingHeight > 0 ? .height(restingHeight) : .medium
    }

    // reads the resting detent until the first question picks medium, so
    // a new measurement never strands the selection
    private var detent: Binding<PresentationDetent> {
        Binding { chosenDetent ?? resting } set: { if chosenDetent != nil { chosenDetent = $0 } }
    }
}

@available(iOS 26, *)
private struct AskNavigatorPanel: View {
    let actions: AskNavigatorActions
    let onDestination: (AskDestination) -> Void
    @Binding var restingHeight: CGFloat
    let onFirstQuestion: () -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var conversation: AskNavigatorConversation?
    @State private var draft = ""
    @FocusState private var composerFocused: Bool
    @State private var headerHeight: CGFloat = 0
    @State private var composerHeight: CGFloat = 0

    var body: some View {
        VStack(spacing: 0) {
            AskHeader { dismiss() }
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }
            if let conversation {
                transcript(conversation)
                composer(conversation)
            } else {
                Spacer(minLength: 0)
            }
        }
        .background(Palette.background.opacity(0.001))
        .onChange(of: headerHeight + composerHeight, initial: true) {
            // a first guess; the transcript corrects it once it has a size
            if restingHeight == 0, headerHeight > 0, composerHeight > 0 { restingHeight = headerHeight + composerHeight }
        }
        .onChange(of: conversation?.messages.isEmpty) { _, empty in
            if empty == false { onFirstQuestion() }
        }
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
        ScrollViewReader { reader in
            ScrollView {
                VStack(alignment: .leading, spacing: Spacing.l) {
                    ForEach(conversation.messages) { message in
                        AskMessageRow(message: message, working: conversation.isResponding && message.id == conversation.messages.last?.id,
                                      activity: conversation.activity) { entry in
                            conversation.choose(entry, from: message)
                        }
                        .id(message.id)
                        .transition(.opacity)
                    }
                    Color.clear.frame(height: 1).id(Self.bottom)
                }
                .padding(.horizontal, Spacing.l)
                // empty, the transcript takes no room, so the resting sheet
                // is just the header over the composer
                .padding(.vertical, conversation.messages.isEmpty ? 0 : Spacing.m)
                .frame(maxWidth: .infinity, alignment: .leading)
                .animation(reduceMotion ? nil : Motion.reveal, value: conversation.messages.count)
            }
            .scrollDismissesKeyboard(.interactively)
            .defaultScrollAnchor(.bottom)
            .onScrollGeometryChange(for: CGFloat.self) { $0.contentSize.height - $0.containerSize.height } action: { _, extra in
                // the sheet adds chrome of its own, so measuring parts does
                // not give its height; grow or shrink the resting height by
                // what the empty transcript lacks or has spare
                guard conversation.messages.isEmpty, restingHeight > 0, abs(extra) > 0.5 else { return }
                restingHeight += extra
            }
            .onChange(of: conversation.messages.last?.text) {
                reader.scrollTo(Self.bottom, anchor: .bottom)
            }
            .onChange(of: conversation.messages.count) {
                withAnimation(reduceMotion ? nil : Motion.reveal) { reader.scrollTo(Self.bottom, anchor: .bottom) }
            }
        }
    }

    private static let bottom = "ask-bottom"

    // MARK: Composer

    private func composer(_ conversation: AskNavigatorConversation) -> some View {
        HStack(spacing: Spacing.s) {
            TextField("", text: $draft, prompt: navigatorPrompt(placeholder))
                .foregroundStyle(Palette.foreground)
                .glassField()
                .focused($composerFocused)
                .submitLabel(.send)
                .onSubmit { send(draft, in: conversation) }
                .accessibilityLabel("Message")
                .accessibilityIdentifier("ask-composer")
            Button {
                if conversation.isResponding {
                    conversation.stop()
                } else {
                    send(draft, in: conversation)
                }
            } label: {
                LucideIcon(conversation.isResponding ? .x : .arrowUp, size: 20, strokeWidth: 2.25)
                    .contentTransition(.identity)
            }
            .glassIconButton()
            .disabled(!conversation.isResponding && draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .accessibilityLabel(conversation.isResponding ? "Stop" : "Send")
            .accessibilityIdentifier("ask-send")
        }
        .padding(.horizontal, Spacing.l)
        .padding(.top, Spacing.s)
        .padding(.bottom, Spacing.m)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { composerHeight = $0 }
    }

    // an example of what to ask, not an instruction: about the title on
    // screen, or a play request on Home
    private var placeholder: String {
        if let name = actions.context.name { return "Who’s in \(name)?" }
        return "Play Breaking Bad"
    }

    private func send(_ text: String, in conversation: AskNavigatorConversation) {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !conversation.isResponding else { return }
        conversation.send(text)
        draft = ""
    }
}

// MARK: Pieces

private struct AskHeader: View {
    let close: () -> Void

    var body: some View {
        HStack(spacing: Spacing.s) {
            LucideIcon(.ship, size: 20)
                .foregroundStyle(Palette.mutedForeground)
            Text("Ask Navigator")
                .navigatorFont(.navigationTitle)
                .foregroundStyle(Palette.foreground)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: Spacing.s)
            Button(action: close) {
                LucideIcon(.x, size: 20)
            }
            .glassIconButton(compact: true)
            .accessibilityLabel("Close")
            .accessibilityIdentifier("ask-close")
        }
        .padding(.leading, Spacing.l)
        // the button's hit area is wider than its glass; line the glass up
        // with the 16-point gutter
        .padding(.trailing, Spacing.l - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2)
        .padding(.top, Spacing.l)
        .padding(.bottom, Spacing.xs)
    }
}

private struct AskMessageRow: View {
    let message: AskMessage
    let working: Bool
    let activity: String?
    let choose: (CatalogEntry) -> Void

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
            VStack(alignment: .leading, spacing: Spacing.m) {
                if message.text.isEmpty, working {
                    AskWorking(activity: activity)
                } else if !message.text.isEmpty {
                    Text(message.text)
                        .navigatorFont(.body)
                        .foregroundStyle(Palette.foreground)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let choice = message.choice {
                    VStack(spacing: Spacing.s) {
                        ForEach(choice.options) { entry in
                            AskResultRow(entry: entry) { choose(entry) }
                        }
                    }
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

/// One title to pick: poster, name, year and type, as the web result card.
private struct AskResultRow: View {
    let entry: CatalogEntry
    let action: () -> Void

    @Environment(\.displayScale) private var displayScale

    var body: some View {
        Button(action: action) {
            HStack(spacing: Spacing.m) {
                ArtworkImage(sources: ArtworkURL.candidates([entry.title.poster], usage: .poster, pixelWidth: 40 * displayScale))
                    .frame(width: 40, height: 60)
                    .clipShape(RoundedRectangle(cornerRadius: Radius.small, style: .continuous))
                VStack(alignment: .leading, spacing: Spacing.xxs) {
                    Text(entry.title.name)
                        .navigatorFont(.cardTitle)
                        .foregroundStyle(Palette.foreground)
                        .lineLimit(2)
                    Text(subtitle)
                        .navigatorFont(.cardSubtitle)
                        .foregroundStyle(Palette.mutedForeground)
                }
                Spacer(minLength: Spacing.s)
                LucideIcon(.chevronRight, size: 18)
                    .foregroundStyle(Palette.mutedForeground)
            }
            .padding(Spacing.s)
            .frame(maxWidth: .infinity, alignment: .leading)
            // poster radius 6 plus 8 points of padding: concentric corners
            .background(Palette.card, in: RoundedRectangle(cornerRadius: Radius.largeButton, style: .continuous))
            // the card fill matches the sheet in light mode; the border keeps the row's edge
            .overlay {
                RoundedRectangle(cornerRadius: Radius.largeButton, style: .continuous).strokeBorder(Palette.border, lineWidth: 1)
            }
            .contentShape(RoundedRectangle(cornerRadius: Radius.largeButton, style: .continuous))
        }
        .cardButton()
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(entry.title.name), \(subtitle)")
        .accessibilityIdentifier("ask-choice")
    }

    private var subtitle: String {
        let kind = entry.title.kind == .movie ? "Movie" : "TV Series"
        let parts = [entry.title.year.map(String.init), kind, entry.libraryItemID == nil ? "Not in library" : nil]
        return parts.compactMap { $0 }.joined(separator: " · ")
    }
}

private struct AskUnavailableView: View {
    let availability: AskAvailability
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            AskHeader { dismiss() }
            VStack(alignment: .leading, spacing: Spacing.s) {
                Text(title)
                    .navigatorFont(.headline)
                    .foregroundStyle(Palette.foreground)
                Text(message)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Spacing.l)
            Spacer(minLength: 0)
        }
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
