import Foundation

public struct NetworkLogo: Decodable, Equatable, Sendable {
    public let aspect: Double
    private let xml: String

    public func svg(ink: String, surface: String) -> String {
        xml.replacingOccurrences(of: "__INK__", with: ink)
            .replacingOccurrences(of: "__SURFACE__", with: surface)
    }

    public static func matching(_ companyName: String) -> NetworkLogo? {
        TitleCompany.logoMark(for: companyName).flatMap { marks[$0] }
    }

    /// The bundled mark with this key, such as `netflix`.
    public static func named(_ key: String) -> NetworkLogo? { marks[key] }

    /// Every bundled mark key.
    public static var keys: [String] { marks.keys.sorted() }

    // Same source vectors as Expo. Upstream credits are in
    // mobile/assets/network-logos/SOURCES.md.
    private static let marks: [String: NetworkLogo] = {
        guard let url = Bundle.module.url(forResource: "NetworkMarks", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return [:] }
        return (try? JSONDecoder().decode([String: NetworkLogo].self, from: data)) ?? [:]
    }()
}
