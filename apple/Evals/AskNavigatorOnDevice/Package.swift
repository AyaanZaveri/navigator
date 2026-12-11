// swift-tools-version: 6.2
import PackageDescription
let package = Package(
    name: "AskEval",
    platforms: [.macOS("27.0")],
    dependencies: [.package(path: "../../Packages/NavigatorKit")],
    targets: [
        .executableTarget(name: "AskEval"),
        // v3 runs the tools and rules the app ships, from NavigatorKit,
        // against a recording mock of the library
        .executableTarget(name: "AskEvalShipped", dependencies: [.product(name: "NavigatorKit", package: "NavigatorKit")]),
    ]
)
