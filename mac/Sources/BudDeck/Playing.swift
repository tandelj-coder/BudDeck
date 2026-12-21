import AppKit
import CoreAudio
import Foundation

/// Finds which app is making sound right now, so an EQ rule follows the player and not just the front window.
enum Playing {
    static func app(in rules: [String: String]) -> String? {
        let playing = OutputDevice.list(kAudioHardwarePropertyProcessObjectList)
            .filter { OutputDevice.read($0, kAudioProcessPropertyIsRunningOutput, UInt32(0)) == 1 }
            .compactMap { OutputDevice.text($0, kAudioProcessPropertyBundleID) }
            // Safari plays through a shared helper; other browsers' helpers start with the browser's own id.
            .map { $0.hasPrefix("com.apple.WebKit") ? "com.apple.Safari" : $0 }
        let matches = rules.keys.filter { rule in playing.contains { $0 == rule || $0.hasPrefix(rule + ".") } }.sorted()
        let front = NSWorkspace.shared.frontmostApplication?.bundleIdentifier
        return matches.first { $0 == front } ?? matches.first
    }

    static func name(_ id: String) -> String {
        NSWorkspace.shared.urlForApplication(withBundleIdentifier: id)?.deletingPathExtension().lastPathComponent ?? id
    }
    static func open() -> [(id: String, name: String)] {
        NSWorkspace.shared.runningApplications.filter { $0.activationPolicy == .regular && $0.processIdentifier != ProcessInfo.processInfo.processIdentifier }
            .compactMap { a in a.bundleIdentifier.map { ($0, a.localizedName ?? $0) } }.sorted { $0.1.lowercased() < $1.1.lowercased() }
    }
}
