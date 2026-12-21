// swift-tools-version: 5.9
import PackageDescription

var targets: [Target] = [
    .target(name: "BudsCore"),
    .testTarget(name: "BudsCoreTests", dependencies: ["BudsCore"]),
]
#if os(macOS)
targets.append(.executableTarget(name: "BudDeck", dependencies: ["BudsCore"], linkerSettings: [.linkedFramework("IOBluetooth"), .linkedFramework("CoreAudio"), .linkedFramework("Carbon")]))
#endif

let package = Package(name: "BudDeck", platforms: [.macOS("14.4")], targets: targets)
