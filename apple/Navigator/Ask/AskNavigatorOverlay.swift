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
            // the home indicator's inset is ignored, so only the keyboard
            // is left in the proxy. both cases come from one layout pass,
            // so the gap changes with the keyboard's own animation
            GeometryReader { proxy in
                let keyboard = proxy.safeAreaInsets.bottom > 0
                Group {
                    if #available(iOS 26, *), AskAvailability.current == .available {
                        AskNavigatorPanel(actions: actions) { dismiss($0) }
                    } else {
                        AskUnavailableView(availability: AskAvailability.current)
                    }
                }
                .padding(.horizontal, Spacing.m)
                .padding(.bottom, keyboard ? Spacing.s : restingGap)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
                .opacity(shown ? 1 : 0)
                // rises with the keyboard; a fade alone with reduce motion
                .offset(y: shown || reduceMotion ? 0 : 16)
            }
            .ignoresSafeArea(.container, edges: .bottom)
        }
        // voiceover's two-finger scrub closes it, as the dim area does
        .accessibilityAction(.escape) { dismiss(nil) }
        .onAppear { withAnimation(Motion.easeOut(0.3)) { shown = true } }
    }

    private func dismiss(_ destination: AskDestination?) {
        withAnimation(Motion.easeOut(0.15)) { shown = false } completion: { close(destination) }
    }
}

/// With the keyboard closed, the composer rests where iOS floats its tab
/// bar: 22 points above the screen edge, clear of the home indicator. The
/// safe area put it 42 points up, which left a band of empty space.
private let restingGap: CGFloat = 22

/// Radius of the composer capsule and the panel above it, so the two read
/// as one set. The panel's content sits 16 points in, the composer's ship.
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
                    // the card rises out of the composer it sits on
                    transcript(conversation)
                        .transition(reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.94, anchor: .bottom)))
                }
                composer(conversation)
            }
        }
        .animation(reduceMotion ? Motion.reveal : Motion.arrive, value: conversation?.messages.isEmpty)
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
                        .transition(arrival(for: message.role))
                    }
                }
                .padding(Spacing.l)
                .frame(maxWidth: .infinity, alignment: .leading)
                .animation(reduceMotion ? Motion.reveal : Motion.arrive, value: conversation.messages.count)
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
            // the card grows with its content instead of jumping a line
            // at a time; no overshoot, so its edge stays steady
            .animation(reduceMotion ? nil : Motion.arriveFrame, value: transcriptHeight)
            .onChange(of: conversation.messages.last?.text) {
                // the last message, not a marker after it: a marker took the
                // list's 16-point spacing and padded the panel's bottom
                reader.scrollTo(conversation.messages.last?.id, anchor: .bottom)
            }
            .onChange(of: conversation.messages.count) {
                withAnimation(reduceMotion ? nil : Motion.reveal) { reader.scrollTo(conversation.messages.last?.id, anchor: .bottom) }
            }
        }
        .clipShape(shape)
        .glassSurface(in: shape)
        // the web's teal beam while Navigator answers, on the card the
        // answer arrives in. on the thin composer the beam had too little
        // edge to show; the card appears with the question, so it is on
        // screen for the whole answer
        .navigatorBeam(active: conversation.isResponding, in: shape)
    }

    /// A question pops up from the composer's corner, as a sent message
    /// does in Messages. A reply only fades: its parts animate themselves.
    private func arrival(for role: AskMessage.Role) -> AnyTransition {
        guard !reduceMotion, role == .person else { return .opacity }
        return .opacity
            .combined(with: .scale(scale: 0.8, anchor: .bottomTrailing))
            .combined(with: .offset(y: 12))
    }

    // MARK: Composer

    /// The web composer: the ship, the field and the send button in one
    /// glass capsule.
    private func composer(_ conversation: AskNavigatorConversation) -> some View {
        HStack(spacing: Spacing.m) {
            // the web's 1.5 stroke, so the ship is as light as the
            // placeholder beside it
            LucideIcon(.ship, size: 22, strokeWidth: 1.5)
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
        .glassField(leading: Spacing.l, trailing: 4)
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

/// Send, or Stop while Navigator answers. A ghost arrow while the field is
/// empty, as on the web, then a native glass circle tinted with the
/// foreground color, so it presses and flexes like the system's glass.
@available(iOS 26, *)
private struct AskSendButton: View {
    let responding: Bool
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        let active = responding || enabled
        Button(action: action) {
            ZStack {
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
            .glassEffect(active ? .regular.tint(Palette.foreground).interactive() : .identity, in: Circle())
            // a 44-point target inside the 52-point capsule
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
        }
        // the interactive glass is the press feedback
        .buttonStyle(.plain)
        .disabled(!active)
        .accessibilityLabel(responding ? "Stop response" : "Send message")
        .accessibilityIdentifier("ask-send")
    }
}

// MARK: Pieces

@available(iOS 26, *)
private struct AskMessageRow: View {
    let message: AskMessage
    let working: Bool
    let activity: String?
    let open: (CatalogEntry) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// A title card drops into place from just above, a little small, and
    /// settles with the arrival spring.
    private var cardArrival: AnyTransition {
        reduceMotion ? .opacity : .opacity
            .combined(with: .scale(scale: 0.92, anchor: .top))
            .combined(with: .offset(y: -8))
    }

    var body: some View {
        switch message.role {
        case .person:
            Text(message.text)
                .navigatorFont(.body)
                .foregroundStyle(Palette.foreground)
                .padding(.horizontal, Spacing.m)
                .padding(.vertical, Spacing.s)
                // translucent, so the glass and the artwork behind it show
                // through, as the chips below a reply do
                .background(Palette.foreground.opacity(0.1), in: RoundedRectangle(cornerRadius: Radius.plate, style: .continuous))
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.leading, Spacing.huge)
                .accessibilityLabel("You: \(message.text)")
        case .navigator:
            // as on the web: the titles the reply used, then its words
            VStack(alignment: .leading, spacing: Spacing.m) {
                ForEach(message.results) { entry in
                    AskResultRow(entry: entry) { open(entry) }
                        .transition(cardArrival)
                }
                if message.text.isEmpty, working {
                    AskWorking(activity: activity)
                        .transition(.opacity)
                } else if !message.text.isEmpty {
                    // writes itself in, a piece at a time
                    AskStreamingText(text: message.text)
                        .navigatorFont(.body)
                        .foregroundStyle(Palette.foreground)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                        .transition(.opacity)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .animation(reduceMotion ? Motion.reveal : Motion.arrive, value: message.results.count)
            .animation(Motion.reveal, value: message.text.isEmpty)
        }
    }
}

/// The status line while the model or a tool works.
private struct AskWorking: View {
    let activity: String?

    var body: some View {
        // the web's gap-2.5 between the loader and the label
        HStack(spacing: 10) {
            AskPixelLoader()
            // the same glint as "Finding versions" on a title page
            ShimmerText(text: activity ?? "Thinking", role: .caption)
                .contentTransition(.opacity)
                .animation(Motion.select, value: activity)
        }
    }
}

/// The web's working mark (activity-status.tsx): a 3 by 3 grid of
/// 4-point dots that light up in a wave shaped like a chevron, so the
/// status reads as moving forward. Each cell runs the web's
/// `navigator-pixel-on` keyframes: 15% opacity, up to full by 18% of the
/// 650 ms cycle, held to 42%, then back down. Reduce Motion leaves the
/// cells still, as the web does.
private struct AskPixelLoader: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    // the wave starts as the mark appears, as css delays do
    @State private var start = Date.now

    private static let cell: CGFloat = 4
    private static let gap: CGFloat = 1.5
    private static let period = 0.65
    private static let base = 0.15

    var body: some View {
        TimelineView(.animation(paused: reduceMotion)) { context in
            let elapsed = reduceMotion ? -1 : context.date.timeIntervalSince(start)
            Grid(horizontalSpacing: Self.gap, verticalSpacing: Self.gap) {
                ForEach(0..<3, id: \.self) { row in
                    GridRow {
                        ForEach(0..<3, id: \.self) { column in
                            // dots, not the web's 1-pixel-radius squares:
                            // ios draws its own status marks (typing
                            // dots, page dots) round
                            Circle()
                                .fill(Palette.foreground)
                                .frame(width: Self.cell, height: Self.cell)
                                .opacity(Self.opacity(row: row, column: column, elapsed: elapsed))
                        }
                    }
                }
            }
        }
        .accessibilityHidden(true)
    }

    /// The middle row leads and the outer rows trail by 90 ms a step, so
    /// the lit cells form a ">" that travels left to right.
    private static func opacity(row: Int, column: Int, elapsed: Double) -> Double {
        let delay = Double(column + abs(row - 1)) * 0.09
        // before its delay a cell rests at the base, as css does
        guard elapsed >= delay else { return base }
        let phase = (elapsed - delay).truncatingRemainder(dividingBy: period) / period
        // smoothstep stands in for the css ease-in-out of each segment
        func ease(_ t: Double) -> Double { t * t * (3 - 2 * t) }
        switch phase {
        case ..<0.18: return base + (1 - base) * ease(phase / 0.18)
        case ..<0.42: return 1
        default: return 1 - (1 - base) * ease((phase - 0.42) / 0.58)
        }
    }
}

/// A title the reply used, drawn like the top of its title page: the
/// type and genres, then the same glass fact chips. A tap opens the page.
private struct AskResultRow: View {
    let entry: CatalogEntry
    let action: () -> Void

    @Environment(AppModel.self) private var app
    @Environment(\.displayScale) private var displayScale
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// The full title. Search results carry no genres, runtime or ratings,
    /// so the row loads them itself instead of slowing the request down.
    @State private var details: CatalogTitle?

    private var title: CatalogTitle { details ?? entry.title }

    var body: some View {
        Button(action: action) {
            // centered on the poster, as one block beside it
            HStack(alignment: .center, spacing: Spacing.m) {
                ArtworkImage(sources: ArtworkURL.candidates([title.poster], usage: .poster, pixelWidth: 52 * displayScale))
                    // as tall as the text block beside it, so neither
                    // leaves a gap above and below the other
                    .frame(width: 52, height: 78)
                    .clipShape(RoundedRectangle(cornerRadius: Radius.small, style: .continuous))
                VStack(alignment: .leading, spacing: Spacing.s) {
                    // the name and its identity line read as one group;
                    // the chips sit apart from them
                    VStack(alignment: .leading, spacing: Spacing.xxs) {
                        Text(title.name)
                            .navigatorFont(.bodyMedium)
                            .foregroundStyle(Palette.foreground)
                            .lineLimit(2)
                        MetadataLine(parts: identity, color: Palette.mutedForeground,
                                     separatorColor: Palette.mutedForeground, alignment: .leading)
                    }
                    TitleFacts(content: facts)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
        }
        .cardButton()
        .accessibilityElement(children: .combine)
        .accessibilityHint("Opens the title page")
        .accessibilityIdentifier("ask-result")
        .animation(reduceMotion ? nil : Motion.reveal, value: details?.id)
        .task(id: entry.id) {
            // tied titles arrive with details already loaded
            guard entry.title.genres == nil else { return details = entry.title }
            let full = try? await app.metadataSettings.client.title(kind: entry.title.kind, imdbID: entry.title.id)
            details = CatalogTitle.merge(entry.title, full) ?? entry.title
        }
    }

    /// "TV show · Drama · Mystery", the title page's identity line.
    private var identity: [String] {
        var item = MediaItem(id: title.id, kind: title.kind == .movie ? .movie : .series, name: title.name, overview: nil, year: title.year)
        item.genres = title.genres ?? []
        return HeroPresentation.metadata(for: item, rating: false)
    }

    /// The title page's chips: release, seasons or runtime, IMDb and the
    /// age rating.
    private var facts: TitleFacts.Content {
        var content = TitleFacts.Content()
        content.release = TitleFormat.titleRelease(date: TitleFormat.day(title.releaseDate), year: title.year)
        if title.kind == .series {
            content.seasons = TitleFormat.seasonCount(title.seasons?.map(\.number) ?? [])
        } else {
            content.runtime = TitleFormat.runtime(title.runtimeLabel)
        }
        content.imdb = TitleFormat.rating(title.imdbRating)
        content.certification = title.certification
        return content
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
