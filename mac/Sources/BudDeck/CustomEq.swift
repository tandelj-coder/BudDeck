import BudsCore
import Combine
import CoreAudio
import Foundation

/// The custom equalizer's settings, and the switch that runs it only while Bluetooth headphones are the Mac's output.
final class CustomEq: ObservableObject {
    static let shared = CustomEq()

    @Published var on: Bool { didSet { defaults.set(on, forKey: "eqOn"); follow() } }
    @Published var bands: [Double] { didSet { keep(bands, "eqBands"); push() } }
    @Published var bass: Double { didSet { keep(bass, "eqBass"); push() } }
    @Published var macMic: Bool { didSet { defaults.set(macMic, forKey: "macMic"); follow() } }
    @Published private(set) var own: [EqPreset]
    @Published private(set) var status = ""
    /// App bundle id to preset name.
    @Published private(set) var rules: [String: String] { didSet { defaults.set(rules, forKey: "eqRules"); follow() } }
    @Published private(set) var output: OutputDevice? // the Bluetooth headphones in use, whatever the brand
    /// The app whose rule is in charge right now.
    @Published private(set) var ruleApp: String?
    private var loading = false

    private let defaults = UserDefaults.standard
    private var tap: SystemTap?
    private var timer: Timer?
    private var retryAt = Date.distantPast

    private init() {
        on = defaults.bool(forKey: "eqOn")
        macMic = defaults.bool(forKey: "macMic")
        let b = defaults.array(forKey: "eqBands") as? [Double] ?? []
        bands = b.count == 10 ? b : Array(repeating: 0, count: 10)
        bass = defaults.double(forKey: "eqBass")
        own = (defaults.dictionary(forKey: "eqOwn") as? [String: [Double]] ?? [:])
            .filter { $0.value.count == 10 }.map { EqPreset($0.key, $0.value) }.sorted { $0.name < $1.name }
        rules = defaults.dictionary(forKey: "eqRules") as? [String: String] ?? [:]
        let t = Timer(timeInterval: 1, repeats: true) { [weak self] _ in self?.follow() }
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    var all: [EqPreset] { Equalizer.presets + (Model.of(output?.name) == .jbl ? [Equalizer.jbl] : []) + own }
    var current: EqPreset? { all.first { $0.bands == bands } }
    func choose(_ p: EqPreset) { bands = p.bands; if !on { on = true } }

    func next() {
        let list = all, i = list.firstIndex { $0.bands == bands } ?? -1
        choose(list[(i + 1) % list.count])
        Controller.shared.show(list[(i + 1) % list.count].name)
    }
    func paste(_ text: String) -> Bool {
        guard let p = EqPreset(shared: text) else { return false }
        choose(p)
        save(p.name)
        return true
    }
    func setRule(_ app: String, _ preset: String?) { rules[app] = preset; if preset != nil, !on { on = true } }

    func save(_ name: String) {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty, !(Equalizer.presets + [Equalizer.jbl]).contains(where: { $0.name == n }) else { return }
        own = (own.filter { $0.name != n } + [EqPreset(n, bands)]).sorted { $0.name < $1.name }
        store()
    }
    func delete(_ p: EqPreset) { own.removeAll { $0.name == p.name }; store() }
    private func store() { defaults.set(Dictionary(uniqueKeysWithValues: own.map { ($0.name, $0.bands) }), forKey: "eqOwn") }
    private func push() {
        // A rule for the app that is playing wins over the sliders.
        let rule = ruleApp.flatMap { rules[$0] }.flatMap { n in all.first { $0.name == n } }
        tap?.equalizer.set(bands: rule?.bands ?? bands, bass: rule == nil ? bass : 0)
    }
    /// Each pair of headphones keeps its own EQ; the plain key is the starting point for a new pair.
    private func keep(_ value: Any, _ key: String) {
        guard !loading else { return }
        defaults.set(value, forKey: key)
        if let o = output { defaults.set(value, forKey: "\(key).\(o.name)") }
    }
    private func load(_ o: OutputDevice) {
        loading = true
        if let b = defaults.array(forKey: "eqBands.\(o.name)") as? [Double], b.count == 10 { bands = b }
        if let b = defaults.object(forKey: "eqBass.\(o.name)") as? Double { bass = b }
        loading = false
    }

    /// Checks what the Mac is playing through and starts or stops to match.
    private func follow() {
        if macMic { MacMic.keep() }
        let out = OutputDevice.current()
        let isBuds = out?.isBluetooth ?? false
        let use = isBuds ? out : nil
        if use != output { let changed = use?.name != output?.name; output = use; if changed, let use { load(use) } }
        let app = on && isBuds && !rules.isEmpty ? Playing.app(in: rules) : nil
        if app != ruleApp { ruleApp = app; push() }
        // Below 44.1 kHz the buds are in call mode, so leave the audio alone.
        let wanted = on && isBuds && (out?.rate ?? 0) >= 44_100 ? out : nil
        if let t = tap, t.device != wanted { t.stop(); tap = nil }
        if tap == nil, let wanted, Date() >= retryAt {
            do {
                let t = try SystemTap(wanted)
                try t.start()
                tap = t
                push()
            } catch { retryAt = Date().addingTimeInterval(5); say("Could not start the equalizer: \(error.localizedDescription)"); return }
        }
        if !on { say("") }
        else if !isBuds { say("Waiting for Bluetooth headphones to be this Mac's sound output.") }
        else if wanted == nil { say("Paused while the headphones are in a call.") }
        else if let t = tap { say(t.heard ? (ruleApp.flatMap { a in rules[a].map { "Active: \($0) for \(Playing.name(a))" } } ?? "Active") : "Play something to hear it. If it is silent, allow BudDeck in System Settings > Privacy & Security > Screen & System Audio Recording.") }
    }
    private func say(_ s: String) { if s != status { status = s } }
}

struct OutputDevice: Equatable {
    let id: AudioObjectID, uid: String, name: String, rate: Double

    static func current() -> OutputDevice? {
        guard let id = read(AudioObjectID(kAudioObjectSystemObject), kAudioHardwarePropertyDefaultOutputDevice, AudioObjectID(0)), id != 0,
              let uid = text(id, kAudioDevicePropertyDeviceUID), let rate = read(id, kAudioDevicePropertyNominalSampleRate, Float64(0)) else { return nil }
        return OutputDevice(id: id, uid: uid, name: text(id, kAudioObjectPropertyName) ?? "", rate: rate)
    }

    var isBluetooth: Bool { Self.isBluetooth(id) }
    static func isBluetooth(_ id: AudioObjectID) -> Bool {
        let kind = read(id, kAudioDevicePropertyTransportType, UInt32(0))
        return kind == kAudioDeviceTransportTypeBluetooth || kind == kAudioDeviceTransportTypeBluetoothLE
    }

    /// A property that is a list of object ids.
    static func list(_ what: AudioObjectPropertySelector) -> [AudioObjectID] {
        let system = AudioObjectID(kAudioObjectSystemObject)
        var address = AudioObjectPropertyAddress(mSelector: what, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain), size: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(system, &address, 0, nil, &size) == noErr, size > 0 else { return [] }
        var ids = [AudioObjectID](repeating: 0, count: Int(size) / MemoryLayout<AudioObjectID>.size)
        return AudioObjectGetPropertyData(system, &address, 0, nil, &size, &ids) == noErr ? ids : []
    }

    static func read<T>(_ object: AudioObjectID, _ what: AudioObjectPropertySelector, _ start: T) -> T? {
        var address = AudioObjectPropertyAddress(mSelector: what, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
        var value = start, size = UInt32(MemoryLayout<T>.size)
        let code = withUnsafeMutablePointer(to: &value) { AudioObjectGetPropertyData(object, &address, 0, nil, &size, $0) }
        return code == noErr ? value : nil
    }
    static func text(_ object: AudioObjectID, _ what: AudioObjectPropertySelector) -> String? {
        let none: Unmanaged<CFString>? = nil
        guard let found = read(object, what, none), let s = found else { return nil }
        return s.takeRetainedValue() as String
    }
}

/// Takes what every other app plays, mutes the original, and plays the equalized version to the headphones.
/// macOS removes the tap by itself if BudDeck quits.
final class SystemTap {
    struct Failed: LocalizedError { let step: String, code: OSStatus; var errorDescription: String? { "\(step) (\(code))" } }

    let device: OutputDevice
    let equalizer: Equalizer
    private(set) var heard = false
    private var tapId = AudioObjectID(0)
    private var mixId = AudioObjectID(0)
    private var proc: AudioDeviceIOProcID?
    private let queue = DispatchQueue(label: "buddeck.audio", qos: .userInteractive)

    init(_ device: OutputDevice) throws {
        self.device = device
        equalizer = Equalizer(rate: device.rate)
    }

    func start() throws {
        do { try open() } catch { stop(); throw error }
    }

    private func open() throws {
        // BudDeck must not hear itself, or the sound would loop.
        var address = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyTranslatePIDToProcessObject, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
        var pid = getpid(), me = AudioObjectID(0), size = UInt32(MemoryLayout<AudioObjectID>.size)
        try check(AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &address, UInt32(MemoryLayout<pid_t>.size), &pid, &size, &me), "finding BudDeck")
        guard me != 0 else { throw Failed(step: "finding BudDeck", code: -1) }

        let tap = CATapDescription(stereoGlobalTapButExcludeProcesses: [me])
        tap.uuid = UUID()
        tap.muteBehavior = .mutedWhenTapped
        try check(AudioHardwareCreateProcessTap(tap, &tapId), "listening to the Mac's sound")

        let mix: [String: Any] = [
            kAudioAggregateDeviceNameKey: "BudDeck EQ",
            kAudioAggregateDeviceUIDKey: UUID().uuidString,
            kAudioAggregateDeviceMainSubDeviceKey: device.uid,
            kAudioAggregateDeviceIsPrivateKey: true,
            kAudioAggregateDeviceIsStackedKey: false,
            kAudioAggregateDeviceTapAutoStartKey: true,
            kAudioAggregateDeviceSubDeviceListKey: [[kAudioSubDeviceUIDKey: device.uid]],
            kAudioAggregateDeviceTapListKey: [[kAudioSubTapDriftCompensationKey: true, kAudioSubTapUIDKey: tap.uuid.uuidString]],
        ]
        try check(AudioHardwareCreateAggregateDevice(mix as CFDictionary, &mixId), "connecting to the headphones")
        try check(AudioDeviceCreateIOProcIDWithBlock(&proc, mixId, queue) { [weak self] _, input, _, output, _ in self?.render(input, output) }, "preparing audio")
        try check(AudioDeviceStart(mixId, proc), "starting audio")
    }

    func stop() {
        if let proc { AudioDeviceStop(mixId, proc); AudioDeviceDestroyIOProcID(mixId, proc) }
        if mixId != 0 { AudioHardwareDestroyAggregateDevice(mixId) }
        if tapId != 0 { AudioHardwareDestroyProcessTap(tapId) }
        proc = nil; mixId = 0; tapId = 0
    }

    private func check(_ code: OSStatus, _ step: String) throws { if code != noErr { throw Failed(step: step, code: code) } }

    private func render(_ input: UnsafePointer<AudioBufferList>, _ output: UnsafeMutablePointer<AudioBufferList>) {
        let ins = UnsafeMutableAudioBufferListPointer(UnsafeMutablePointer(mutating: input)), outs = UnsafeMutableAudioBufferListPointer(output)
        for b in outs { if let d = b.mData { memset(d, 0, Int(b.mDataByteSize)) } }
        // The tap is always the last input. Each side is one stereo buffer or two mono ones.
        guard let i = side(ins, fromEnd: true), let o = side(outs, fromEnd: false) else { return }
        let n = min(i.frames, o.frames)
        if !heard { for k in 0..<n where i.left[k * i.stride] != 0 { heard = true; break } }
        equalizer.process(i.left, i.right, inStride: i.stride, o.left, o.right, outStride: o.stride, frames: n)
    }

    private func side(_ list: UnsafeMutableAudioBufferListPointer, fromEnd: Bool) -> (left: UnsafeMutablePointer<Float>, right: UnsafeMutablePointer<Float>, stride: Int, frames: Int)? {
        guard list.count > 0 else { return nil }
        let b = list[fromEnd ? list.count - 1 : 0], ch = Int(b.mNumberChannels)
        guard ch > 0, let d = b.mData else { return nil }
        let p = d.assumingMemoryBound(to: Float.self), frames = Int(b.mDataByteSize) / (4 * ch)
        if ch >= 2 { return (p, p + 1, ch, frames) }
        if list.count >= 2, let other = list[fromEnd ? list.count - 2 : 1].mData {
            let q = other.assumingMemoryBound(to: Float.self)
            return fromEnd ? (q, p, 1, frames) : (p, q, 1, frames)
        }
        return (p, p, 1, frames)
    }
}
