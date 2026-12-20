#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: browse.requests
/// The Request pill in a title page's action row, in the secondary pill
/// style. It says how far an earlier request got and is disabled once
/// there is nothing to send. A movie sends in one tap; a show opens the
/// season sheet.
struct SeerrRequestPill: View {
    let model: SeerrTitleModel
    let type: SeerrMediaType
    /// The title, for the TMDB lookup.
    let title: CatalogTitle
    /// A round plus beside the chooser, for a library show missing seasons,
    /// instead of the full pill.
    var compact = false

    @Environment(SeerrAccount.self) private var account: SeerrAccount?
    @Environment(MetadataSettings.self) private var metadataSettings: MetadataSettings?
    @Environment(HapticsService.self) private var haptics
    @State private var picking = false

    private var metadata: MetadataClient { metadataSettings?.client ?? MetadataClient() }

    var body: some View {
        if let status = model.status, model.isVisible {
            let state = status.displayState(for: type)
            let requestable = status.isRequestable(for: type)
            let label = state.pillLabel
            let sending = model.isSending && !picking
            Group {
                if compact {
                    // the same round glass button as like and watched, so a library page keeps its two rows
                    Button {
                        haptics.play(.impact)
                        start(status)
                    } label: {
                        LucideIcon(.plus, size: ControlMetrics.iconSize, strokeWidth: ControlMetrics.actionIconStroke)
                    }
                    .glassIconButton()
                    .accessibilityLabel("Request more seasons of \(title.name) on Seerr")
                } else {
                    Button {
                        haptics.play(.impact)
                        start(status)
                    } label: {
                        HStack(spacing: Spacing.s) {
                            if sending {
                                ProgressView()
                            } else {
                                LucideIcon(state.pillIcon, size: ControlMetrics.iconSize, strokeWidth: ControlMetrics.actionIconStroke)
                            }
                            Text(sending ? "Requesting…" : label)
                        }
                        .frame(maxWidth: .infinity)
                    }
                    .pillButton(.secondary)
                    .accessibilityLabel(requestable ? "\(label) \(title.name) on Seerr" : "\(title.name): \(label.lowercased()) on Seerr")
                    .accessibilityValue(sending ? "In progress" : "")
                }
            }
            .disabled(!requestable || model.isSending)
            .accessibilityIdentifier("title-request")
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
    }

    private func start(_ status: SeerrTitleStatus) {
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

extension SeerrState {
    /// The pill's words, as on the web app.
    var pillLabel: String {
        switch self {
        case .available: "Available"
        case .processing: "Downloading"
        case .pending: "Requested"
        case .blocked: "Blocked"
        // a declined or failed request is just another chance to ask, so it reads like a fresh one
        case .requestable, .partial, .declined, .failed: "Request"
        }
    }

    var pillIcon: Lucide {
        switch self {
        case .pending: .clock
        case .processing: .download
        case .available: .check
        case .blocked: .circleSlash
        case .partial, .declined, .failed, .requestable: .plus
        }
    }
}

/// The seasons of a show, to choose what to request. Open seasons start
/// selected; a season that is on the server or already asked for shows its
/// state and cannot be picked.
struct SeerrSeasonSheet: View {
    let model: SeerrTitleModel
    let name: String
    /// Sends the request and says whether it went through.
    let send: ([Int]) async -> Bool

    @Environment(\.dismiss) private var dismiss
    @State private var chosen: Set<Int>

    init(model: SeerrTitleModel, name: String, send: @escaping ([Int]) async -> Bool) {
        self.model = model
        self.name = name
        self.send = send
        _chosen = State(initialValue: Set(model.status?.openSeasons.map(\.seasonNumber) ?? []))
    }

    private var seasons: [SeerrSeason] { model.status?.seasons ?? [] }
    private var openCount: Int { seasons.filter(\.isOpen).count }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(seasons) { season in
                        Toggle(isOn: binding(for: season)) {
                            SubtitleRow(title: season.name, subtitle: season.detail)
                        }
                        .disabled(!season.isOpen || model.isSending)
                        .accessibilityIdentifier("seerr-season-\(season.seasonNumber)")
                    }
                } footer: {
                    if let message = model.errorMessage {
                        ListFooter(message, isError: true)
                            .accessibilityIdentifier("seerr-seasons-error")
                    } else {
                        ListFooter("Choose the seasons to add to your server")
                    }
                }
                .groupedRows()
            }
            .groupedList()
            .navigationTitle("Request \(name)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .disabled(model.isSending)
                        .accessibilityIdentifier("seerr-seasons-cancel")
                }
            }
            .safeAreaInset(edge: .bottom) {
                Button {
                    Task {
                        if await send(chosen.sorted()) { dismiss() }
                    }
                } label: {
                    HStack(spacing: Spacing.s) {
                        if model.isSending { ProgressView() }
                        Text(model.isSending ? "Requesting…" : buttonLabel)
                    }
                    .frame(maxWidth: .infinity, minHeight: 52)
                }
                .pillButton(.action)
                .disabled(chosen.isEmpty || model.isSending)
                .padding(.horizontal, 20)
                .padding(.bottom, Spacing.m)
                .accessibilityIdentifier("seerr-seasons-submit")
            }
        }
        .presentationDetents([.medium, .large])
        // a sheet in flight keeps its choices until the request finishes
        .interactiveDismissDisabled(model.isSending)
    }

    private var buttonLabel: String {
        chosen.count == openCount && openCount > 1 ? "Request all" : "Request \(chosen.count) season\(chosen.count == 1 ? "" : "s")"
    }

    private func binding(for season: SeerrSeason) -> Binding<Bool> {
        Binding {
            // a season that is not open reads as on: it is on the server or already requested
            season.isOpen ? chosen.contains(season.seasonNumber) : true
        } set: { isOn in
            if isOn { chosen.insert(season.seasonNumber) } else { chosen.remove(season.seasonNumber) }
        }
    }
}

private extension SeerrSeason {
    /// The state in words, or the episode count for a season nobody asked for.
    var detail: String {
        switch state {
        case .available: "Available"
        case .processing: "Downloading"
        case .pending: "Requested"
        case .declined: "Declined"
        case .failed: "Failed"
        default: episodeCount > 0 ? "\(episodeCount) episode\(episodeCount == 1 ? "" : "s")" : ""
        }
    }
}
#endif
