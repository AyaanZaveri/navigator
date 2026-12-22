import NavigatorKit
import Observation
import SwiftUI

/// One title page's request state on the connected Seerr server.
@MainActor
@Observable
final class SeerrTitleModel {
    /// Nil until Seerr answers, and when it does not know the title. A page
    /// does not show Seerr's errors; Settings is where a lost sign-in is fixed.
    private(set) var status: SeerrTitleStatus?
    /// Seerr answered, or did not after the first try. Until then a missing
    /// title says that Seerr is being asked, not that nothing can be done.
    private(set) var settled = false
    private(set) var isSending = false
    /// What went wrong sending a request, until the next try.
    var errorMessage: String?

    /// The status to draw: this page's own, or the one a card's prefetch
    /// left, so the page's first frame has it.
    func status(account: SeerrAccount?, title: CatalogTitle, type: SeerrMediaType) -> SeerrTitleStatus? {
        guard account?.session != nil else { return nil }
        return status ?? (settled ? nil : account?.knownStatus(for: title, type: type) ?? nil)
    }

    /// True while nothing is known about the title yet.
    func isChecking(account: SeerrAccount?, title: CatalogTitle, type: SeerrMediaType) -> Bool {
        !settled && status == nil && account?.knownStatus(for: title, type: type) == nil
    }

    /// Reads the title's state from Seerr. Without a connection it goes away.
    func refresh(account: SeerrAccount?, metadata: MetadataClient, title: CatalogTitle, type: SeerrMediaType) async {
        guard let account, account.session != nil else {
            status = nil
            settled = false
            return
        }
        if status == nil, let known = account.knownStatus(for: title, type: type) { status = known }
        // seerr asks tmdb for every title, and one dropped answer hid the pill for the whole visit, so ask twice
        for attempt in 0..<2 {
            do {
                if attempt > 0 { try await Task.sleep(for: .seconds(3)) }
                let next = try await account.titleStatus(for: title, type: type, metadata: metadata)
                guard !Task.isCancelled else { return }
                show(next)
                return
            } catch {
                guard !Task.isCancelled else { return }
                withAnimation(Motion.reveal) { settled = true }
            }
        }
        // an answer from a moment ago beats a sudden "not in your library"
        if account.knownStatus(for: title, type: type) == nil { show(nil) }
    }

    /// Follows a download while its page is open. A failed read keeps what is shown.
    func follow(account: SeerrAccount?, metadata: MetadataClient, title: CatalogTitle, type: SeerrMediaType) async {
        // seerr reads the download clients once a minute, so half that is enough
        while (try? await Task.sleep(for: .seconds(30))) != nil {
            guard let next = try? await account?.titleStatus(for: title, type: type, metadata: metadata), !Task.isCancelled else { continue }
            show(next)
        }
    }

    /// Sends a request and reads the state again. Returns whether it went through.
    func send(account: SeerrAccount?, title: CatalogTitle, metadata: MetadataClient, type: SeerrMediaType, seasons: [Int] = []) async -> Bool {
        guard !isSending, let account, let session = account.session,
              let tmdbID = try? await account.tmdbID(for: title, type: type, metadata: metadata) else { return false }
        isSending = true
        errorMessage = nil
        defer { isSending = false }
        do {
            try await account.client.request(session, type: type, tmdbID: tmdbID, seasons: seasons)
        } catch {
            errorMessage = error.localizedDescription
            return false
        }
        // the new state decides the pill; a failed read leaves the old one
        if let next = try? await account.client.titleStatus(session, type: type, tmdbID: tmdbID) {
            account.remember(next, for: title, type: type)
            show(next)
        }
        return true
    }

    /// A control that comes or goes with the state fades instead of popping.
    private func show(_ next: SeerrTitleStatus?) {
        withAnimation(Motion.reveal) {
            status = next
            settled = true
        }
    }
}
