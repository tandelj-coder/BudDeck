import Carbon.HIToolbox
import Foundation

/// Shortcuts that work in every app. Hold Control, Option and Command, then press the letter.
enum HotKeys {
    static let all: [(letter: String, does: String)] = [("E", "Next EQ"), ("B", "Custom EQ on or off"), ("L", "Low latency"), ("N", "Noise mode (JBL)"), ("U", "Use on Mac or release")]
    private static let codes = [kVK_ANSI_E, kVK_ANSI_B, kVK_ANSI_L, kVK_ANSI_N, kVK_ANSI_U]
    private static var refs: [EventHotKeyRef?] = []
    private static var installed = false

    static var on: Bool {
        get { UserDefaults.standard.object(forKey: "hotKeys") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "hotKeys"); apply() }
    }

    static func apply() {
        refs.forEach { if let r = $0 { UnregisterEventHotKey(r) } }
        refs = []
        guard on else { return }
        if !installed {
            installed = true
            var kind = EventTypeSpec(eventClass: OSType(kEventClassKeyboard), eventKind: UInt32(kEventHotKeyPressed))
            InstallEventHandler(GetApplicationEventTarget(), { _, event, _ in
                var id = EventHotKeyID()
                GetEventParameter(event, EventParamName(kEventParamDirectObject), EventParamType(typeEventHotKeyID), nil, MemoryLayout<EventHotKeyID>.size, nil, &id)
                let pressed = Int(id.id)
                DispatchQueue.main.async { HotKeys.run(pressed) }
                return noErr
            }, 1, &kind, nil, nil)
        }
        for (i, code) in codes.enumerated() {
            var ref: EventHotKeyRef?
            RegisterEventHotKey(UInt32(code), UInt32(controlKey | optionKey | cmdKey), EventHotKeyID(signature: 0x4244_434B, id: UInt32(i)), GetApplicationEventTarget(), 0, &ref)
            refs.append(ref)
        }
    }

    private static func run(_ i: Int) {
        let c = Controller.shared, eq = CustomEq.shared
        switch i {
        case 0: eq.next()
        case 1: eq.on.toggle(); c.show(eq.on ? "EQ on" : "EQ off")
        case 2: if let on = c.state.lowLatency { c.setLowLatency(!on); c.show(on ? "Low latency off" : "Low latency on") }
        case 3: c.nextNoise()
        default: if c.onMac { c.release(); c.show("Released") } else { c.useOnMac(); c.show("Connecting") }
        }
    }
}
