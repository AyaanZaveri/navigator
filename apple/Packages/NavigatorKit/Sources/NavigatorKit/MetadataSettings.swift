import Foundation
import Observation
import Security

public enum MetadataProvider: String, CaseIterable, Codable, Sendable {
    case cinemeta
    case tmdb
}

public struct MetadataPreferences: Codable, Equatable, Sendable {
    public var provider: MetadataProvider
    public var tmdbToken: String?
    public var mdbListKey: String?

    public init(provider: MetadataProvider = .cinemeta, tmdbToken: String? = nil, mdbListKey: String? = nil) {
        self.tmdbToken = tmdbToken?.nonBlank
        self.mdbListKey = mdbListKey?.nonBlank
        self.provider = self.tmdbToken == nil ? .cinemeta : provider
    }
}

@MainActor
@Observable
public final class MetadataSettings {
    public enum Status: Equatable, Sendable { case loading, ready, unavailable }

    public private(set) var status: Status = .loading
    public private(set) var preferences = MetadataPreferences()
    public private(set) var titleRevision = 0
    public private(set) var tmdbRevision = 0
    public private(set) var ratingsRevision = 0
    public private(set) var isSaving = false

    private let service: String
    private let session: URLSession

    public init(service: String = "app.navigator.apple.metadata", session: URLSession? = nil) {
        self.service = service
        self.session = session ?? CatalogHTTP.providerSession
    }

    public var client: MetadataClient {
        MetadataClient(preferences: preferences, session: session, cache: .shared, titleRevision: titleRevision)
    }

    public func restore() {
        guard !isSaving else { return }
        var query = keychainQuery
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var raw: CFTypeRef?
        let result = SecItemCopyMatching(query as CFDictionary, &raw)
        if result == errSecItemNotFound {
            apply(.init(preferences: .init(), titleRevision: 0, tmdbRevision: 0, ratingsRevision: 0))
        } else if result == errSecSuccess, let data = raw as? Data,
                  let saved = try? JSONDecoder().decode(Record.self, from: data) {
            apply(saved)
        } else {
            status = .unavailable
        }
    }

    public func save(_ updated: MetadataPreferences) async throws {
        guard status == .ready, !isSaving else { throw SettingsError.busy }
        isSaving = true
        defer { isSaving = false }

        let next = MetadataPreferences(provider: updated.provider, tmdbToken: updated.tmdbToken, mdbListKey: updated.mdbListKey)
        let validation = MetadataClient(preferences: next, session: session)
        async let tmdb: Void = next.tmdbToken != preferences.tmdbToken ? validation.validateTMDBToken() : ()
        async let ratings: Void = next.mdbListKey != preferences.mdbListKey ? validation.validateMDBListKey() : ()
        _ = try await (tmdb, ratings)
        try Task.checkCancellation()

        let saved = Record(
            preferences: next,
            titleRevision: titleRevision + (next.provider != preferences.provider ||
                (next.provider == .tmdb && next.tmdbToken != preferences.tmdbToken) ? 1 : 0),
            tmdbRevision: tmdbRevision + (next.tmdbToken != preferences.tmdbToken ? 1 : 0),
            ratingsRevision: ratingsRevision + (next.mdbListKey != preferences.mdbListKey ? 1 : 0)
        )
        try write(saved)
        apply(saved)
    }

    public enum SettingsError: LocalizedError {
        case busy
        case secureStorage

        public var errorDescription: String? {
            switch self {
            case .busy: "Metadata settings are busy. Try again."
            case .secureStorage: "Could not save metadata settings securely."
            }
        }
    }

    private struct Record: Codable {
        let preferences: MetadataPreferences
        let titleRevision: Int
        let tmdbRevision: Int
        let ratingsRevision: Int
    }

    private var keychainQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: "providers",
        ]
    }

    private func apply(_ record: Record) {
        preferences = MetadataPreferences(provider: record.preferences.provider, tmdbToken: record.preferences.tmdbToken,
                                          mdbListKey: record.preferences.mdbListKey)
        titleRevision = max(0, record.titleRevision)
        tmdbRevision = max(0, record.tmdbRevision)
        ratingsRevision = max(0, record.ratingsRevision)
        status = .ready
    }

    private func write(_ record: Record) throws {
        let data = try JSONEncoder().encode(record)
        let values: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]
        let status = SecItemUpdate(keychainQuery as CFDictionary, values as CFDictionary)
        if status == errSecItemNotFound {
            let attributes = keychainQuery.merging(values) { _, new in new }
            guard SecItemAdd(attributes as CFDictionary, nil) == errSecSuccess else { throw SettingsError.secureStorage }
        } else if status != errSecSuccess {
            throw SettingsError.secureStorage
        }
    }
}
