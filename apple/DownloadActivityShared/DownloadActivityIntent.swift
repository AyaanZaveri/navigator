#if os(iOS)
import AppIntents
import Foundation

/// What the Live Activity's button asks for. The system runs the intent in
/// the app's process, but the extension must compile the type too. The app
/// sets `handler`, so the extension does not link NavigatorKit.
@MainActor
enum DownloadActivityActions {
    static var handler: (@MainActor (ToggleDownloadsIntent.Action) async -> Void)?
}

struct ToggleDownloadsIntent: LiveActivityIntent {
    enum Action: String, AppEnum {
        case pause
        case resume

        static let typeDisplayRepresentation: TypeDisplayRepresentation = "Download action"
        static let caseDisplayRepresentations: [Action: DisplayRepresentation] = [.pause: "Pause", .resume: "Resume"]
    }

    static let title: LocalizedStringResource = "Pause or resume downloads"
    // only the live activity's button uses it; a shortcut could name no file.
    static let isDiscoverable = false

    @Parameter(title: "Action")
    var action: Action

    init() {}

    init(_ action: Action) {
        self.action = action
    }

    func perform() async throws -> some IntentResult {
        await DownloadActivityActions.handler?(action)
        return .result()
    }
}
#endif
