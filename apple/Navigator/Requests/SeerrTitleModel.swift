import NavigatorKit
import Observation

/// One title page's request state on the connected Seerr server.
@MainActor
@Observable
final class SeerrTitleModel {
    /// Nil hides the Request pill: not connected, the title has no TMDB ID,
    /// or Seerr did not answer. A page does not show Seerr's errors; Settings
    /// is where a lost sign-in is fixed.
    private(set) var status: SeerrTitleStatus?
    private(set) var isSending = false
    /// What went wrong sending a request, until the next try.
    var errorMessage: String?

    /// The TMDB ID found for the title, kept so each return to the
    /// foreground reads the state without another lookup.
    @ObservationIgnored private var resolved: (key: String, tmdbID: Int)?

    /// Whether the title page shows the Request pill. A title that is all
    /// on the server has nothing left to request.
    func isVisible(for type: SeerrMediaType) -> Bool { status.map { $0.displayState(for: type) != .available } ?? false }

    /// Reads the title's state from Seerr. Without a connection the pill goes away.
    func refresh(account: SeerrAccount?, metadata: MetadataClient, title: CatalogTitle, type: SeerrMediaType) async {
        guard let session = account?.session else {
            status = nil
            return
        }
        // seerr asks tmdb for every title, and one dropped answer hid the pill for the whole visit, so ask twice
        for attempt in 0..<2 {
            do {
                if attempt > 0 { try await Task.sleep(for: .seconds(3)) }
                var next: SeerrTitleStatus?
                if let tmdbID = try await tmdbID(for: title, type: type, account: account, metadata: metadata) {
                    next = try await account?.client.titleStatus(session, type: type, tmdbID: tmdbID)
                }
                guard !Task.isCancelled else { return }
                status = next
                return
            } catch {
                guard !Task.isCancelled else { return }
            }
        }
        status = nil
    }

    /// Sends a request and reads the state again. Returns whether it went through.
    func send(account: SeerrAccount?, title: CatalogTitle, metadata: MetadataClient, type: SeerrMediaType, seasons: [Int] = []) async -> Bool {
        guard !isSending, let session = account?.session, let tmdbID = try? await tmdbID(for: title, type: type, account: account, metadata: metadata) else { return false }
        isSending = true
        errorMessage = nil
        defer { isSending = false }
        do {
            try await account?.client.request(session, type: type, tmdbID: tmdbID, seasons: seasons)
        } catch {
            errorMessage = error.localizedDescription
            return false
        }
        // the new state decides the pill; a failed read leaves the old one
        if let next = try? await account?.client.titleStatus(session, type: type, tmdbID: tmdbID) { status = next }
        return true
    }

    private func tmdbID(for title: CatalogTitle, type: SeerrMediaType, account: SeerrAccount?, metadata: MetadataClient) async throws -> Int? {
        let key = "\(title.kind)-\(title.id)-\(title.tmdbID ?? 0)"
        if let resolved, resolved.key == key { return resolved.tmdbID }
        var found = await metadata.tmdbID(for: title)
        // without a TMDB token a Cinemeta title has only its IMDb ID, which Seerr can look up itself
        if found == nil, let account, let session = account.session {
            found = try await account.client.tmdbID(session, imdbID: title.id, type: type)
        }
        guard let id = found else { return nil }
        resolved = (key, id)
        return id
    }
}
