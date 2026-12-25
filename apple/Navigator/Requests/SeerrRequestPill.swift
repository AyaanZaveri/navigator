#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: browse.requests
/// The one pill of a title the library lacks, in the secondary pill style.
/// It says whether Seerr can get the title and how far an earlier request
/// got, and is disabled once there is nothing to send. Every state is this
/// same pill, so its words and icon change in place. A movie sends in one
/// tap; a show opens the season sheet. A library show with seasons left to
/// ask for gets it in the season header instead, as "Request seasons".
struct SeerrRequestPill: View {
    let model: SeerrTitleModel
    let type: SeerrMediaType
    /// The title, for the TMDB lookup.
    let title: CatalogTitle
    /// "Request seasons" in the episode rail's season header, for a library
    /// show missing seasons, instead of the "Request" pill in the action row.
    var seasonHeader = false

    @Environment(SeerrAccount.self) private var account: SeerrAccount?
    @Environment(MetadataSettings.self) private var metadataSettings: MetadataSettings?
    @Environment(HapticsService.self) private var haptics
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var picking = false
    /// Seerr takes long enough to answer that the pill says what it waits for.
    @State private var isSlow = false
    /// The time left goes under the status, for want of room beside it.
    @State private var isStacked = false

    private var metadata: MetadataClient { metadataSettings?.client ?? MetadataClient() }

    /// What the pill says. Nil words draw an empty pill for the moment
    /// before Seerr usually answers, since words that flash by read as a blink.
    private struct Face: Equatable {
        var key: String
        var text: String?
        var glyph: StatusGlyph.Phase
        var waits = false
        var progress: SeerrProgress?
    }

    private var status: SeerrTitleStatus? { model.status(account: account, title: title, type: type) }

    private func face(_ status: SeerrTitleStatus?) -> Face {
        if model.isSending, !picking { return Face(key: "sending", text: "Requesting…", glyph: .waiting, waits: true) }
        if let status {
            let state = status.displayState(for: type)
            if state == .downloading, let progress = status.progress {
                return Face(key: "progress", text: "\(state.pillLabel) \(progress.percent)%",
                            glyph: .progress(Double(progress.percent) / 100), progress: progress)
            }
            if state != .available { return Face(key: state.pillLabel, text: state.pillLabel, glyph: state.pillGlyph) }
        } else if model.isChecking(account: account, title: title, type: type) {
            return isSlow ? Face(key: "checking", text: "Checking Seerr", glyph: .waiting, waits: true) : Face(key: "blank", glyph: .blank)
        }
        return Face(key: "missing", text: "Not in your Jellyfin library", glyph: .icon(.serverOff))
    }

    var body: some View {
        let status = status
        let face = face(status)
        let requestable = status?.isRequestable(for: type) ?? false
        // a stack, not a group, so the sheet stays attached when the header action goes away
        ZStack {
            if seasonHeader {
                // beside the season menu, where the seasons are: a plus in the play row read as "add to list".
                // plain text like a section header's "See all", so it stays quieter than the season title
                if requestable {
                    Button {
                        haptics.play(.impact)
                        start()
                    } label: {
                        HStack(spacing: Spacing.xs) {
                            LucideIcon(.plus, size: 16, strokeWidth: 2.25)
                            Text("Request seasons")
                                .lineLimit(1)
                        }
                        .navigatorFont(.control)
                        .foregroundStyle(Palette.mutedForeground)
                        .frame(minHeight: ControlMetrics.minHeight)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(HeaderActionPressStyle())
                    .fixedSize()
                    .accessibilityLabel("Request more seasons of \(title.name) on Seerr")
                }
            } else {
                Button {
                    haptics.play(.impact)
                    start()
                } label: {
                    content(face)
                        .frame(maxWidth: .infinity)
                }
                .pillButton(.secondary)
                .accessibilityLabel(spokenLabel(face, requestable: requestable))
                .accessibilityValue(face.waits ? "In progress" : "")
                .accessibilityHint(face.key == "missing" ? "Add this title to your Jellyfin server to play it" : "")
                .accessibilityRemoveTraits(requestable ? [] : .isButton)
                .animation(reduceMotion ? Motion.easeOut(0.2) : Motion.removal, value: face.key)
            }
        }
        // waiting and downloading keep full strength: they are news that moves, and the disabled
        // fade also dimmed the shimmer until it hardly showed
        .disabled(!requestable && !face.waits && face.progress == nil && face.text != nil)
        .allowsHitTesting(requestable && !model.isSending)
        .accessibilityIdentifier(face.key == "missing" ? "detail-not-in-library" : "title-request")
        .task(id: face.key == "blank") {
            guard face.key == "blank" else { return }
            try? await Task.sleep(for: .milliseconds(400))
            if !Task.isCancelled { isSlow = true }
        }
        .task(id: face.progress != nil && scenePhase == .active) {
            guard face.progress != nil, scenePhase == .active else { return }
            await model.follow(account: account, metadata: metadata, title: title, type: type)
        }
        .sheet(isPresented: $picking, onDismiss: { model.errorMessage = nil }) {
            SeerrSeasonSheet(model: model, name: title.name) { seasons in
                await send(seasons)
            }
        }
        // a show's errors show in its sheet
        .alert("Could not request", isPresented: Binding(
            get: { !picking && model.errorMessage != nil },
            set: { if !$0 { model.errorMessage = nil } }
        )) {
            Button("OK", role: .cancel) { model.errorMessage = nil }
        } message: {
            Text(model.errorMessage ?? "")
        }
    }

    // MARK: Content

    /// The status, and the time left at the far end, gray and in regular
    /// weight. It keeps the status' size: two sizes on one line read as a
    /// mistake. Where "1h 5m left" does not fit, it goes under the status,
    /// and only there it is smaller.
    private func content(_ face: Face) -> some View {
        let time = face.progress?.minutesLeft.map { TimeLeft.format(minutes: $0).label }
        let layout = time != nil && isStacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(spacing: Spacing.m))
        // one structure for every state, so the glyph is the same view throughout and can turn from one into the next
        return HStack(spacing: time != nil && isStacked ? Spacing.m : Spacing.s) {
            StatusGlyph(phase: face.glyph)
            layout {
                words(face)
                    // the status is never cut for the time: the probe below knows that both fit
                    .fixedSize(horizontal: time != nil, vertical: false)
                if let time {
                    Text(time)
                        .font(isStacked ? TypeRole.footnote.font : TypeRole.body.font)
                        .foregroundStyle(Palette.mutedForeground)
                        .frame(maxWidth: isStacked ? nil : .infinity, alignment: .trailing)
                        .transition(.opacity)
                }
            }
        }
        // the pill's side padding is made for a centered label; text that runs the whole width needs less
        .padding(.horizontal, time == nil ? 0 : -Spacing.xs)
        // two lines of large text grow the pill instead of touching its edges
        .padding(.vertical, time != nil && isStacked ? Spacing.s : 0)
        // the probe measures the whole pill: against the narrower stacked text it would never go back to one line
        .frame(maxWidth: time == nil ? nil : .infinity)
        .background { if let time { fitProbe(face.text ?? "", time) } }
        .lineLimit(1)
    }

    /// Finds out whether the status and the time fit on one line.
    private func fitProbe(_ status: String, _ time: String) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 0) {
                Color.clear.frame(width: ControlMetrics.iconSize + Spacing.s, height: 1)
                Text(status)
                Spacer(minLength: Spacing.m)
                Text(time).font(TypeRole.body.font)
            }
            .onAppear { isStacked = false }
            Color.clear.onAppear { isStacked = true }
        }
        .padding(.horizontal, -Spacing.xs)
        .hidden()
        .accessibilityHidden(true)
    }

    private func words(_ face: Face) -> some View {
        DissolvingLabel(id: face.key) {
            // only a short wait shimmers: a download can take hours, and its number moves by itself
            if face.waits {
                ShimmerText(text: face.text ?? "", role: .action)
            } else {
                Text(face.text ?? " ")
                    .monospacedDigit()
                    .contentTransition(reduceMotion ? .identity : .numericText())
                    .animation(reduceMotion ? nil : Motion.easeOut(0.2), value: face.text)
            }
        }
        .lineLimit(1)
    }

    private func spokenLabel(_ face: Face, requestable: Bool) -> String {
        guard let text = face.text else { return "Checking Seerr" }
        if face.key == "missing" || face.key == "checking" { return text }
        if requestable || face.waits { return "\(text) \(title.name) on Seerr" }
        let time = face.progress?.minutesLeft.map { ", \(TimeLeft.format(minutes: $0).spoken)" } ?? ""
        return "\(title.name): \(text.lowercased()) on Seerr\(time)"
    }

    private func start() {
        guard !model.isSending else { return }
        model.errorMessage = nil
        if type == .movie {
            Task { _ = await send([]) }
        } else {
            picking = true
        }
    }

    private func send(_ seasons: [Int]) async -> Bool {
        let sent = await model.send(account: account, title: title, metadata: metadata, type: type, seasons: seasons)
        if sent {
            haptics.play(.success)
            AccessibilityNotification.Announcement("Requested \(title.name)").post()
        } else {
            haptics.play(.failure)
        }
        return sent
    }
}

/// A text action's press: it dims, as the synopsis "More" does, since a
/// scale on bare text reads as a jitter.
private struct HeaderActionPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.opacity(configuration.isPressed ? 0.7 : 1)
    }
}

extension SeerrState {
    /// The pill's words, as on the web app.
    var pillLabel: String {
        switch self {
        case .available: "Available"
        case .downloading: "Downloading"
        case .processing, .pending: "Requested"
        case .blocked: "Blocked"
        case .partial: "Request more"
        // a declined or failed request is just another chance to ask, so it reads like a fresh one
        case .requestable, .declined, .failed: "Request"
        }
    }

    var pillGlyph: StatusGlyph.Phase {
        switch self {
        case .pending, .processing: .clock
        // on its way, with no size to show progress from. a spinner here could turn for hours
        case .downloading: .icon(.download)
        case .available: .check
        case .blocked: .blocked
        case .partial, .declined, .failed, .requestable: .plus
        }
    }
}

/// The seasons of a show, to choose what to request. Seasons nobody asked
/// for are a checklist and start checked; seasons on the server or already
/// asked for sit below with their state. Like the Filters sheet: no Cancel
/// beside the grabber's swipe, only Close, and a Request checkmark at the top trailing
/// edge.
struct SeerrSeasonSheet: View {
    let model: SeerrTitleModel
    let name: String
    /// Sends the request and says whether it went through.
    let send: ([Int]) async -> Bool

    @Environment(\.dismiss) private var dismiss
    @Environment(HapticsService.self) private var haptics
    @State private var chosen: Set<Int>
    /// The list as it was when the sheet opened. The new state arrives as the
    /// sheet closes, and rows that change groups then cross each other.
    @State private var seasons: [SeerrSeason]
    /// On from the tap until a failure, so the button keeps waiting while the
    /// sheet leaves instead of offering the request again.
    @State private var isBusy = false

    init(model: SeerrTitleModel, name: String, send: @escaping ([Int]) async -> Bool) {
        self.model = model
        self.name = name
        self.send = send
        _seasons = State(initialValue: model.status?.seasons ?? [])
        _chosen = State(initialValue: Set(model.status?.openSeasons.map(\.seasonNumber) ?? []))
    }

    private var open: [SeerrSeason] { seasons.filter(\.isOpen) }
    private var settled: [SeerrSeason] { seasons.filter { !$0.isOpen } }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(open) { season in
                        row(season)
                    }
                } header: {
                    ListHeader("Seasons to request")
                } footer: {
                    if let message = model.errorMessage {
                        ListFooter(message, isError: true)
                            .accessibilityIdentifier("seerr-seasons-error")
                    }
                }
                .groupedRows()
                if !settled.isEmpty {
                    Section {
                        ForEach(settled) { season in
                            HStack(spacing: Spacing.m) {
                                SeasonPoster(season: season)
                                Text(season.name)
                                    .foregroundStyle(Palette.foreground)
                                Spacer(minLength: 0)
                                Text(season.detail)
                                    .font(TypeRole.rowDetail.font)
                                    .monospacedDigit()
                                    .foregroundStyle(Palette.mutedForeground)
                            }
                            .lineLimit(1)
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("seerr-season-\(season.seasonNumber)")
                        }
                    } header: {
                        ListHeader("Available or requested")
                    }
                    .groupedRows()
                }
            }
            .groupedList()
            .navigationTitle(name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    // the system close, as the Seerr and sign-in sheets have; a swipe down does the same
                    SheetCloseButton { dismiss() }
                        .disabled(model.isSending)
                        .accessibilityIdentifier("seerr-seasons-close")
                }
                ToolbarItem(placement: .confirmationAction) {
                    submitButton
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        // a sheet in flight keeps its choices until the request finishes
        .interactiveDismissDisabled(model.isSending)
    }

    /// One open season: a checklist row, checked while it will be sent.
    private func row(_ season: SeerrSeason) -> some View {
        let isOn = chosen.contains(season.seasonNumber)
        return Button {
            haptics.play(.selection)
            if isOn { chosen.remove(season.seasonNumber) } else { chosen.insert(season.seasonNumber) }
        } label: {
            HStack(spacing: Spacing.m) {
                SeasonPoster(season: season)
                if season.detail.isEmpty {
                    Text(season.name).foregroundStyle(Palette.foreground)
                } else {
                    SubtitleRow(title: season.name, subtitle: season.detail)
                }
                Spacer(minLength: 0)
                LucideIcon(.check, size: ControlMetrics.iconSize, strokeWidth: ControlMetrics.actionIconStroke)
                    .foregroundStyle(Palette.primary)
                    .opacity(isOn ? 1 : 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(model.isSending)
        .accessibilityAddTraits(isOn ? .isSelected : [])
        .accessibilityIdentifier("seerr-season-\(season.seasonNumber)")
    }

    @ViewBuilder private var submitButton: some View {
        let action = {
            isBusy = true
            Task {
                if await send(chosen.sorted()) { dismiss() } else { isBusy = false }
            }
        }
        // a round check the size of the close x, so the name sits in the optical center
        SheetConfirmButton(title: "Request", spoken: buttonLabel, isBusy: isBusy) { action() }
        .disabled(chosen.isEmpty)
        .accessibilityIdentifier("seerr-seasons-submit")
    }

    /// What the confirm button sends, for VoiceOver. Always a count: "all" is
    /// wrong once some seasons are already requested.
    private var buttonLabel: String {
        chosen.count == 1 ? "Request 1 season" : "Request \(chosen.count) seasons"
    }
}

/// A season's poster at the start of its row, in the style of an Ask
/// Navigator result. Small, so a phone still shows five or six seasons at once.
private struct SeasonPoster: View {
    let season: SeerrSeason

    @Environment(\.displayScale) private var displayScale

    var body: some View {
        ArtworkImage(sources: ArtworkURL.candidates([season.poster], usage: .poster, pixelWidth: 40 * displayScale), symbol: false)
            .frame(width: 40, height: 60)
            .clipShape(RoundedRectangle(cornerRadius: Radius.small, style: .continuous))
            // the row's name says it all
            .accessibilityHidden(true)
    }
}

private extension SeerrSeason {
    /// The state in words, or the episode count for a season nobody asked for.
    var detail: String {
        switch state {
        case .available: "Available"
        case .partial: "Partly available"
        case .downloading: progress.map { "Downloading \($0.percent)%" } ?? "Downloading"
        case .processing, .pending: "Requested"
        case .declined: "Declined"
        case .failed: "Failed"
        default: episodeCount > 0 ? "\(episodeCount) episode\(episodeCount == 1 ? "" : "s")" : ""
        }
    }
}
#endif
