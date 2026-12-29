#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: downloads.offline-title
/// Loads the facts and pictures that downloaded titles do not have yet, so
/// the page of a download that you never opened is complete with no
/// connection. Both follow the metadata source: after you change it, what an
/// older download shows changes with the rest of the app.
/// Titles load one after another: a download needs the network more.
@MainActor
@Observable
final class DownloadDetailsLoader {
    static let shared = DownloadDetailsLoader()

    /// Counts the saved facts, so a card on the shelf reads its own again.
    private(set) var saves = 0

    @ObservationIgnored private weak var app: AppModel?
    @ObservationIgnored private var task: Task<Void, Never>?
    /// Something was added during a pass, such as the rest of a season.
    @ObservationIgnored private var runsAgain = false
    /// When each file's pictures were last asked for. A server that never
    /// sends one of them is not asked every time you open the app.
    @ObservationIgnored private var asked: [UUID: (revision: Int, date: Date)] = [:]

    func didSave() { saves += 1 }

    /// The app passes itself at launch; a new download calls this without it.
    func fill(_ app: AppModel? = nil) {
        self.app = app ?? self.app
        guard let app = self.app, app.service != nil, !DownloadManager.shared.isPreviewing else { return }
        guard task == nil else {
            runsAgain = true
            return
        }
        task = Task {
            repeat {
                runsAgain = false
                await pass(app)
            } while runsAgain
            task = nil
        }
    }

    private func pass(_ app: AppModel) async {
        guard let service = app.service, let account = app.downloadAccount else { return }
        let metadata = app.metadataSettings.client
        let photos = CastRailLayout(fontScale: 1, roomy: UIDevice.current.userInterfaceIdiom == .pad)
        let scale = UITraitCollection.current.displayScale
        let titles = DownloadTitle.titles(DownloadManager.shared.records(for: account))
        await DownloadDetailsStore.shared.prune(keeping: Set(titles.map(\.id)), account: account)
        let store = DownloadDetailsStore.shared
        // before the settings open, the source reads as the default one
        let knowsSource = app.metadataSettings.status == .ready
        for title in titles {
            // the pictures first: the live activity and the shelf show them now
            if knowsSource { await loadPictures(title, service: service, metadata: metadata) }
            var saved = await store.details(id: title.id, account: account)
            if saved == nil || knowsSource && saved?.titleRevision != metadata.titleRevision {
                let model = TitleModel(summary: title.summary)
                // it saves what it loaded for the download. with no server it saves nothing, and
                // the next time the app opens tries again
                await model.warm(service: service, metadata: metadata)
                await model.loadSeasonFacts(for: title, service: service, metadata: metadata)
                saved = await store.details(id: title.id, account: account) ?? saved
            }
            // the title page may have saved the facts, which has no pictures
            guard let details = saved?.details else { continue }
            await loadPlainLogo(title, details: details, app: app, account: account)
            let cast = details.cast.prefix(Self.photoLimit)
            let photographed = await store.photos(of: cast.map(\.id), id: title.id, account: account)
            for person in cast where photographed[person.id] == nil {
                guard let url = CastCell.imageURL(person, layout: photos, app: app, scale: scale),
                      let photo = await Self.photo(url) else { continue }
                try? await store.savePhoto(photo, person: person.id, id: title.id, account: account)
            }
        }
    }

    private func loadPictures(_ title: DownloadTitle, service: JellyfinService, metadata: MetadataClient) async {
        let downloads = DownloadManager.shared
        for record in title.records where downloads.needsArtwork(record.id, revision: metadata.titleRevision) {
            if let last = asked[record.id], last.revision == metadata.titleRevision, last.date.timeIntervalSinceNow > -Self.askAgain { continue }
            guard let plan = try? await service.downloadArtwork(for: record, metadata: metadata) else { continue }
            asked[record.id] = (metadata.titleRevision, .now)
            await downloads.replaceArtwork(of: record.id, with: plan)
        }
    }

    private static let askAgain: TimeInterval = 10 * 60

    /// Light mode draws a one-color logo in place of a colored one. It is a
    /// picture of its own, so it is saved too.
    private func loadPlainLogo(_ title: DownloadTitle, details: TitleDetails, app: AppModel, account: DownloadAccount) async {
        let store = DownloadDetailsStore.shared
        guard let plain = title.plainLogoTitle(details), await store.photos(of: [Self.plainLogo], id: title.id, account: account).isEmpty,
              let url = await PlainLogos.shared.url(for: plain, token: app.metadataSettings.preferences.tmdbToken),
              let picture = await Self.photo(url) else { return }
        try? await store.savePhoto(picture, person: Self.plainLogo, id: title.id, account: account)
    }

    private static let plainLogo = "plain-logo"

    /// Puts the saved one-color logo in memory, so the page draws it with no connection.
    static func restorePlainLogo(_ title: DownloadTitle, details: TitleDetails) async {
        guard let plain = title.plainLogoTitle(details), let url = PlainLogos.shared.cached(plain),
              let file = await DownloadDetailsStore.shared.photos(of: [plainLogo], id: title.id, account: title.lead.account)[plainLogo]
        else { return }
        await ImagePipeline.shared.adopt(file, for: url)
    }

    /// A long-running show can list hundreds of people. Nobody scrolls that
    /// far offline, and the rest show their initials.
    private static let photoLimit = 40

    private static func photo(_ url: URL) async -> Data? {
        guard !ImagePipeline.shared.isMissing(url), let (data, response) = try? await URLSession.shared.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200, UIImage(data: data) != nil else { return nil }
        return data
    }
}

extension DownloadTitle {
    /// The title itself, as its page knows it before the details load: a
    /// show's episodes carry the show's genres but not its other facts.
    var summary: MediaItem {
        isSeries ? MediaItem(id: id, kind: .series, name: name, genres: lead.item.genres) : lead.item
    }

    /// The same identity as `TitleModel.plainLogoTitle`.
    func plainLogoTitle(_ details: TitleDetails) -> PlainLogoTitle? {
        PlainLogoTitle(kind: isSeries ? .series : .movie, imdbID: details.imdbID ?? details.metadata?.id,
                       tmdbID: details.metadata?.tmdbID ?? details.tmdbID)
    }
}
#endif
