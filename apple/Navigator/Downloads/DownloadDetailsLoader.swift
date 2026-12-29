#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: downloads.offline-title
/// Loads the facts of downloaded titles that have none saved yet, so the
/// page of a download that you never opened is complete with no connection.
/// Titles load one after another: a download needs the network more.
@MainActor
final class DownloadDetailsLoader {
    static let shared = DownloadDetailsLoader()

    private weak var app: AppModel?
    private var task: Task<Void, Never>?
    /// Something was added during a pass, such as the rest of a season.
    private var runsAgain = false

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
        for title in titles {
            if await !store.has(id: title.id, account: account) {
                let model = TitleModel(summary: title.summary)
                // it saves what it loaded for the download. with no server it saves nothing, and
                // the next time the app opens tries again
                await model.warm(service: service, metadata: metadata)
                await model.loadSeasonFacts(for: title, service: service, metadata: metadata)
            }
            // read back from the store: the title page may have saved the facts, which has no photos
            guard let cast = await store.details(id: title.id, account: account)?.details.cast.prefix(Self.photoLimit) else { continue }
            let saved = await store.photos(of: cast.map(\.id), id: title.id, account: account)
            for person in cast where saved[person.id] == nil {
                guard let url = CastCell.imageURL(person, layout: photos, app: app, scale: scale),
                      let photo = await Self.photo(url) else { continue }
                try? await store.savePhoto(photo, person: person.id, id: title.id, account: account)
            }
        }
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
}
#endif
