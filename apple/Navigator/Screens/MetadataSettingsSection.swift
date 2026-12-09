import NavigatorKit
import SwiftUI

struct MetadataSettingsSection: View {
    @Environment(HapticsService.self) private var haptics
    @State private var feedback: Feedback?

    let settings: MetadataSettings

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.l) {
            SettingsHeading(title: "Metadata")
            switch settings.status {
            case .loading:
                SettingsNote(text: "Loading metadata settings…")
            case .unavailable:
                VStack(alignment: .leading, spacing: Spacing.s) {
                    SettingsNote(text: "Could not open secure storage for metadata settings.")
                    Button("Try again") { settings.restore() }
                        .navigatorButton(.secondary)
                        .accessibilityIdentifier("metadata-retry")
                }
            case .ready:
                sourcePicker
                ForEach(Credential.allCases) { credential in
                    CredentialField(
                        credential: credential,
                        saved: credential.value(in: settings.preferences) != nil,
                        busy: settings.isSaving,
                        feedback: feedback(for: .credential(credential))
                    ) { value in
                        var preferences = settings.preferences
                        credential.set(value, in: &preferences)
                        return await save(preferences, for: .credential(credential),
                                          message: credential.message(saved: value != nil, provider: preferences.provider))
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("metadata-settings")
    }

    private var sourcePicker: some View {
        VStack(alignment: .leading, spacing: Spacing.s) {
            Text("Metadata and discovery source")
                .navigatorFont(.bodyMedium)
            FlowLayout(spacing: Spacing.s) {
                ForEach(MetadataProvider.allCases, id: \.self) { provider in
                    let selected = settings.preferences.provider == provider
                    let needsToken = provider == .tmdb && settings.preferences.tmdbToken == nil
                    Button(provider.title) {
                        guard !selected, !settings.isSaving else { return }
                        haptics.play(.selection)
                        var updated = settings.preferences
                        updated.provider = provider
                        Task {
                            await save(updated, for: .source, message: provider.selectionMessage)
                        }
                    }
                    .navigatorButton(selected ? .secondary : .outline)
                    .disabled(settings.isSaving || needsToken)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .accessibilityHint(needsToken ? "Save a TMDB token to enable this option" : "")
                    .accessibilityIdentifier("metadata-source-\(provider.rawValue)")
                }
            }
            if let feedback = feedback(for: .source) {
                SettingsNote(text: feedback.message, isError: feedback.isError)
            }
        }
    }

    private func feedback(for action: Action) -> Feedback? {
        feedback?.action == action ? feedback : nil
    }

    @discardableResult
    private func save(_ preferences: MetadataPreferences, for action: Action, message: String) async -> Bool {
        guard !settings.isSaving else { return false }
        feedback = Feedback(action: action, message: "Updating settings…")
        do {
            try await settings.save(preferences)
            feedback = Feedback(action: action, message: message)
            return true
        } catch {
            feedback = Feedback(action: action, message: error.localizedDescription, isError: true)
            return false
        }
    }
}

private struct CredentialField: View {
    let credential: Credential
    let saved: Bool
    let busy: Bool
    let feedback: Feedback?
    let update: @MainActor (String?) async -> Bool

    @Environment(\.formScrollProxy) private var scrollProxy
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var draft = ""
    @FocusState private var editing: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.s) {
            Text(credential.label)
                .navigatorFont(.bodyMedium)
            SettingsNote(text: credential.help)
            SecureField(saved ? "Replace saved credential" : credential.label, text: $draft, prompt: navigatorPrompt(saved ? "Replace saved credential" : credential.label))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($editing)
                .submitLabel(.done)
                .onSubmit(commit)
                .navigatorField(focused: editing)
                .disabled(busy)
                .accessibilityLabel(credential.label)
                .accessibilityIdentifier("metadata-\(credential.rawValue)-input")
            FlowLayout(spacing: Spacing.s) {
                Button(credential.saveLabel, action: commit)
                    .navigatorButton(.secondary)
                    .disabled(busy || value.isEmpty)
                    .accessibilityIdentifier("metadata-\(credential.rawValue)-save")
                if saved {
                    Button(credential.removeLabel) {
                        Task { if await update(nil) { draft = "" } }
                    }
                    .navigatorButton(.ghost)
                    .disabled(busy)
                    .accessibilityIdentifier("metadata-\(credential.rawValue)-remove")
                }
            }
            if let feedback {
                SettingsNote(text: feedback.message, isError: feedback.isError)
            } else if saved {
                SettingsNote(text: "Saved on this device.")
            }
        }
        .id(credential)
        .onChange(of: editing) { _, editing in
            guard editing, let scrollProxy else { return }
            // Keep the field and its Save button above the keyboard.
            Task {
                try? await Task.sleep(for: .milliseconds(300))
                withAnimation(reduceMotion ? nil : .smooth) { scrollProxy.scrollTo(credential, anchor: .center) }
            }
        }
    }

    private var value: String { draft.trimmingCharacters(in: .whitespacesAndNewlines) }

    private func commit() {
        let value = value
        guard !busy, !value.isEmpty else { return }
        Task {
            if await update(value) {
                draft = ""
                editing = false
            }
        }
    }
}

private enum Action: Equatable {
    case source
    case credential(Credential)
}

private struct Feedback {
    let action: Action
    let message: String
    var isError = false
}

private enum Credential: String, CaseIterable, Identifiable {
    case tmdb
    case mdblist

    var id: Self { self }
    var label: String { self == .tmdb ? "TMDB API Read Access Token" : "MDBList API key" }
    var saveLabel: String { self == .tmdb ? "Save TMDB token" : "Save MDBList key" }
    var removeLabel: String { self == .tmdb ? "Remove token" : "Remove key" }

    var help: String {
        switch self {
        case .tmdb: "Save a TMDB token to use its Home catalogs, title details and artwork."
        case .mdblist: "Add Rotten Tomatoes critic scores to movie and TV details."
        }
    }

    func value(in preferences: MetadataPreferences) -> String? {
        switch self {
        case .tmdb: preferences.tmdbToken
        case .mdblist: preferences.mdbListKey
        }
    }

    func set(_ value: String?, in preferences: inout MetadataPreferences) {
        switch self {
        case .tmdb:
            preferences.tmdbToken = value
            // A new token switches Cinemeta to TMDB, as before. Jellyfin stays
            // the source until it is changed above. Removing the token moves
            // TMDB back to Jellyfin.
            if value == nil {
                if preferences.provider == .tmdb { preferences.provider = .jellyfin }
            } else if preferences.provider == .cinemeta {
                preferences.provider = .tmdb
            }
        case .mdblist:
            preferences.mdbListKey = value
        }
    }

    func message(saved: Bool, provider: MetadataProvider) -> String {
        switch (self, saved) {
        case (.tmdb, true): provider == .tmdb ? "TMDB token saved. Using TMDB for title metadata and discovery." : "TMDB token saved."
        case (.tmdb, false): "TMDB token removed. \(provider.selectionMessage)"
        case (.mdblist, true): "MDBList key saved. Rotten Tomatoes scores appear when available."
        case (.mdblist, false): "MDBList key removed."
        }
    }
}

private extension MetadataProvider {
    var title: String {
        switch self {
        case .jellyfin: "Jellyfin"
        case .tmdb: "TMDB"
        case .cinemeta: "Cinemeta"
        }
    }

    var selectionMessage: String {
        self == .jellyfin ? "Using Jellyfin for library titles. Other titles use Cinemeta."
            : "Using \(title) for title metadata and discovery."
    }
}
