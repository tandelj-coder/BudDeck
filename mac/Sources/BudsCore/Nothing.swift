import Foundation

// Nothing and CMF earbuds and headphones.
// Message: 55 60 01 | type(2, little-endian) | length(2) | seq | data | crc16(2).
// Commands and the model list come from BudsLink (GPL-3.0), which credits ear-web and earctl.

public struct NothingAction: Decodable, Equatable { public let name: String, codes: [Int]; public var label: String { Nothing.label(name) } }
public struct NothingSlot: Decodable, Equatable, Identifiable {
    public let side: String, device: Int, button: Int, gesture: String, type: Int, actions: [NothingAction]
    public var key: String { "g:\(device):\(button):\(type)" }
    public var id: String { key }
}
public struct NothingNoise: Decodable, Equatable { public let off: Int?, transparency: Int?, levels: [String: Int] }

public struct NothingModel: Decodable, Equatable {
    public let id: String, name: String, pattern: String
    public let single: Bool, hasCase: Bool
    public let eq: [String: Int]
    public let listening: Bool
    public let bass: Int
    public let noise: NothingNoise?
    public let latency: Bool, ring: Bool, ringLegacy: Bool, dual: Bool, spatial: Bool, inEar: Bool
    public let slots: [NothingSlot]
    public var hasNoise: Bool { noise.map { !$0.levels.isEmpty || $0.transparency != nil } ?? false }
    /// Presets and noise levels in a steady order, by their codes.
    public var presets: [(key: String, code: Int)] { eq.map { ($0.key, $0.value) }.sorted { $0.code < $1.code } }
    public var levels: [(key: String, code: Int)] {
        let order = ["low", "mid", "high", "adaptive", "on"]
        return (noise?.levels ?? [:]).map { ($0.key, $0.value) }.sorted { (order.firstIndex(of: $0.key) ?? 9) < (order.firstIndex(of: $1.key) ?? 9) }
    }
    public var ancCode: Int? { noise?.levels["adaptive"] ?? noise?.levels["on"] ?? levels.first?.code }
    func matches(_ name: String) -> Bool { name.range(of: pattern, options: [.regularExpression, .caseInsensitive]) != nil }
}

public enum Nothing {
    public static let models: [NothingModel] = (try? JSONDecoder().decode([NothingModel].self, from: Data(nothingModelsJSON.utf8))) ?? []
    /// For Nothing or CMF buds not in the list yet: the controls nearly every model shares.
    public static let generic = NothingModel(id: "?", name: "Nothing or CMF", pattern: "^$", single: false, hasCase: true, eq: [:], listening: false,
        bass: 0, noise: NothingNoise(off: 5, transparency: 7, levels: ["on": 4]), latency: true, ring: true, ringLegacy: false,
        dual: false, spatial: false, inEar: false, slots: [])

    /// No Nothing or CMF pair has been tried with BudDeck yet.
    public static let untested = "Connected. Nothing and CMF support is new and untested, so tell us if a control does nothing."
    public static func isNothing(_ name: String?) -> Bool {
        let n = name ?? ""
        return n.localizedCaseInsensitiveContains("nothing") || n.localizedCaseInsensitiveContains("cmf") || models.contains { $0.matches(n) }
    }
    public static func byId(_ id: String) -> NothingModel? { models.first { $0.id.caseInsensitiveCompare(id) == .orderedSame } }
    public static func byName(_ name: String?) -> NothingModel? { name.flatMap { n in models.first { $0.matches(n) } } }

    static let labels = [
        "dirac": "Dirac OPTEO", "pop": "Pop", "rock": "Rock", "electronic": "Electronic", "enhance_vocals": "Vocals",
        "classical": "Classical", "custom": "Custom", "balanced": "Balanced", "more_bass": "More bass",
        "more_treble": "More treble", "voice": "Voice", "advance": "Advanced",
        "low": "Low", "mid": "Mid", "high": "High", "adaptive": "Adaptive", "on": "On",
        "double": "Double tap", "triple": "Triple tap", "hold": "Hold", "action-hold": "Press and hold",
        "double-action-hold": "Double tap and hold", "pinch": "Pinch", "double-pinch": "Double pinch", "triple-pinch": "Triple pinch",
        "pinch-hold": "Pinch and hold", "double-pinch-hold": "Double pinch and hold",
        "no-action": "Nothing", "play-pause": "Play or pause", "skip-back": "Previous track", "skip-forward": "Next track",
        "voice-assistant": "Voice assistant", "volume-up": "Volume up", "volume-down": "Volume down", "noise-control": "Noise control",
    ]
    public static func label(_ key: String) -> String {
        labels[key] ?? key.replacingOccurrences(of: "-", with: " ").replacingOccurrences(of: "_", with: " ").capitalized
    }

    public static func crc(_ data: [UInt8]) -> Int {
        var c = 0xFFFF
        for b in data {
            c ^= Int(b)
            for _ in 0..<8 { c = c & 1 != 0 ? (c >> 1) ^ 0xA001 : c >> 1 }
        }
        return c & 0xFFFF
    }
    public static func encode(_ type: Int, _ seq: Int, _ data: [UInt8]) -> [UInt8] {
        let head: [UInt8] = [0x55, 0x60, 0x01, UInt8(type & 255), UInt8(type >> 8), UInt8(data.count), 0, UInt8(seq)] + data
        let c = crc(head)
        return head + [UInt8(c & 255), UInt8(c >> 8)]
    }

    public static let modelGet = 0xC01C, modelRet = 0x401C, protocolGet = 0xC001, protocolSet = 0xF001
    public static let firmwareGet = 0xC042, firmwareRet = 0x4042, timeSet = 0xF00A
    public static let batteryGet = 0xC007, batteryRet = 0x4007, batteryEvt = 0xE001
    public static let gestureGet = 0xC018, gestureSet = 0xF003, gestureRet = 0x4018
    public static let noiseGet = 0xC01E, noiseSet = 0xF00F, noiseRet = 0x401E, noiseEvt = 0xE003
    public static let eqGet = 0xC01F, eqSet = 0xF010, eqRet = 0x401F, modeGet = 0xC050, modeSet = 0xF01D, modeRet = 0x4050
    public static let bassGet = 0xC04E, bassSet = 0xF051, bassRet = 0x404E, bassEvt = 0x7051
    public static let spatialGet = 0xC04F, spatialSet = 0xF052, spatialRet = 0x404F
    public static let inEarGet = 0xC00E, inEarSet = 0xF004, inEarRet = 0x400E
    public static let latencyGet = 0xC041, latencySet = 0xF040, latencyRet = 0x4041, latencyEvt = 0x7040
    public static let ringSet = 0xF002, dualGet = 0xC027, dualSet = 0xF01A, dualRet = 0x4027, dualEvt = 0xE006
}

public struct NothingFrame { public let type: Int, seq: Int, data: [UInt8] }

public struct NothingParser {
    private var buf: [UInt8] = []
    public init() {}
    public mutating func feed(_ chunk: [UInt8]) -> [NothingFrame] {
        buf += chunk
        var out: [NothingFrame] = []
        while true {
            var s = 0
            while s < buf.count, buf[s] != 0x55 { s += 1 }
            buf.removeFirst(s)
            guard buf.count >= 8 else { return out }
            let crc = (Int(buf[1]) | Int(buf[2]) << 8) & 0x20 != 0
            let len = Int(buf[5]) | Int(buf[6]) << 8, total = 8 + len + (crc ? 2 : 0)
            if len > 1024 { buf.removeFirst(1); continue }
            guard buf.count >= total else { return out }
            out.append(NothingFrame(type: Int(buf[3]) | Int(buf[4]) << 8, seq: Int(buf[7]), data: Array(buf[8..<(8 + len)])))
            buf.removeFirst(total)
        }
    }
}

public final class NothingSession: Remote {
    private struct Cmd { let type: Int; let data: [UInt8]; var seq = 0; var sentAt: TimeInterval = 0 }
    private let send: ([UInt8]) -> Void, now: () -> TimeInterval, onState: (BudsState) -> Void
    private let deviceName: String?
    private var parser = NothingParser(), queue: [Cmd] = [], pending: Cmd?
    private var seq = 0, startedAt: TimeInterval = 0, polledAt: TimeInterval = 0
    public private(set) var state = BudsState(phase: .connecting) { didSet { if state != oldValue { onState(state) } } }
    var model: NothingModel? { state.nothing }

    public init(send: @escaping ([UInt8]) -> Void, now: @escaping () -> TimeInterval, onState: @escaping (BudsState) -> Void, name: String?) {
        self.send = send; self.now = now; self.onState = onState; deviceName = name
    }

    private func ask(_ type: Int, _ data: [UInt8] = []) { queue.append(Cmd(type: type, data: data)); pump() }
    private func pump() {
        guard pending == nil, !queue.isEmpty else { return }
        var c = queue.removeFirst()
        seq = seq >= 250 ? 1 : seq + 1
        c.seq = seq; c.sentAt = now(); pending = c
        send(Nothing.encode(c.type, c.seq, c.data))
    }
    private func put(_ key: String, _ v: Int) { state.values[key] = v }

    public func start() { startedAt = now(); ask(Nothing.protocolGet); ask(Nothing.protocolSet); ask(Nothing.modelGet) }

    public func tick() {
        let t = now()
        if let p = pending, t - p.sentAt > 0.6 { pending = nil; pump() }
        if model == nil, t - startedAt > 2.5 {
            if let m = Nothing.byName(deviceName) { ready(m) }
            else { ready(Nothing.generic, note: "BudDeck doesn't know this exact model yet, so it shows the controls most Nothing and CMF buds share.") }
        }
        if model != nil, t - polledAt > 60 { polledAt = t; ask(Nothing.batteryGet) }
    }

    private func ready(_ m: NothingModel, note: String? = nil) {
        guard model == nil else { return }
        var s = state; s.phase = .ready; s.nothing = m; s.message = note ?? Nothing.untested; state = s
        polledAt = now()
        ask(Nothing.batteryGet); ask(Nothing.firmwareGet)
        let e = UInt32(Date().timeIntervalSince1970)
        ask(Nothing.timeSet, [UInt8(e >> 24 & 255), UInt8(e >> 16 & 255), UInt8(e >> 8 & 255), UInt8(e & 255)])
        if !m.eq.isEmpty { ask(Nothing.eqGet); ask(Nothing.modeGet) }
        if m.hasNoise { ask(Nothing.noiseGet) }
        if m.bass > 0 { ask(Nothing.bassGet) }
        if m.latency { ask(Nothing.latencyGet) }
        if m.inEar { ask(Nothing.inEarGet) }
        if m.spatial { ask(Nothing.spatialGet) }
        if m.dual { ask(Nothing.dualGet) }
        if !m.slots.isEmpty { ask(Nothing.gestureGet) }
    }

    public func feed(_ chunk: [UInt8]) {
        for f in parser.feed(chunk) {
            if pending?.seq == f.seq { pending = nil }
            handle(f)
            pump()
        }
    }

    private func noiseKind(_ b: Int) -> Noise? {
        guard let n = model?.noise else { return nil }
        return b == n.off ? .off : b == n.transparency ? .ambient : n.levels.values.contains(b) ? .anc : nil
    }

    private func handle(_ f: NothingFrame) {
        let d = f.data.map(Int.init)
        switch f.type {
        case Nothing.modelRet where model == nil && d.count >= 2:
            if let m = Nothing.byId(String(format: "%X", d[0] | d[1] << 8)) { ready(m) }
        case Nothing.firmwareRet: state.firmware = String(decoding: f.data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        case Nothing.batteryRet, Nothing.batteryEvt: battery(d)
        case Nothing.noiseRet where d.count >= 2, Nothing.noiseEvt where d.count >= 2:
            if let k = noiseKind(d[1]) { var s = state; s.noise = k; s.values["noise"] = d[1]; state = s }
        case Nothing.eqRet where !d.isEmpty, Nothing.modeRet where !d.isEmpty:
            if model?.eq.values.contains(d[0]) == true { var s = state; s.eq = UInt8(d[0]); s.values["eq"] = d[0]; state = s }
        case Nothing.bassRet where d.count >= 2 && d[0] <= 1, Nothing.bassEvt where d.count >= 2 && d[0] <= 1:
            var s = state; s.values["bass"] = d[0]; s.values["bassLevel"] = d[1] / 2; state = s
        case Nothing.latencyRet where !d.isEmpty, Nothing.latencyEvt where !d.isEmpty: state.lowLatency = d[0] == 1
        case Nothing.inEarRet where d.count >= 3 && d[2] <= 1: put("inEar", d[2])
        case Nothing.spatialRet where !d.isEmpty: put("spatial", d[0] == 1 ? 1 : 0)
        case Nothing.dualRet where !d.isEmpty, Nothing.dualEvt where !d.isEmpty: put("dual", d[0] == 1 ? 1 : 0)
        case Nothing.gestureRet where !d.isEmpty:
            var s = state, i = 1
            for _ in 0..<d[0] where i + 3 < d.count { s.values["g:\(d[i]):\(d[i + 1]):\(d[i + 2])"] = d[i + 3]; i += 4 }
            state = s
        default: break
        }
    }

    private func battery(_ d: [Int]) {
        guard !d.isEmpty else { return }
        var s = state
        for k in 0..<d[0] {
            let i = 1 + k * 2
            guard i + 1 < d.count else { break }
            let b = Battery(percent: d[i + 1] & 0x7F, charging: d[i + 1] & 0x80 != 0)
            switch d[i] { case 2, 6: s.left = b; case 3: s.right = b; case 4: s.box = b; default: break }
        }
        state = s
    }

    public func setLowLatency(_ on: Bool) { ask(Nothing.latencySet, [on ? 1 : 2, 0]); state.lowLatency = on }

    public func setEq(_ id: UInt8) {
        guard let m = model, m.eq.values.contains(Int(id)) else { return }
        ask(m.listening ? Nothing.modeSet : Nothing.eqSet, [id, 0])
        var s = state; s.eq = id; s.values["eq"] = Int(id); state = s
    }

    public func setNoise(_ n: Noise) {
        guard let x = model?.noise else { return }
        let b: Int? = switch n { case .off: x.off; case .ambient, .talk: x.transparency; case .anc: model?.ancCode }
        if let b { setNoiseByte(b) }
    }

    private func setNoiseByte(_ b: Int) {
        ask(Nothing.noiseSet, [1, UInt8(b), 0])
        var s = state; s.noise = noiseKind(b) ?? .anc; s.values["noise"] = b; state = s
    }

    /// Left is 1, right is 2, anything else is both, as for the Xiaomi buds.
    public func find(_ target: UInt8, on: Bool) {
        guard let m = model else { return }
        let v: UInt8 = on ? 1 : 0
        if m.ringLegacy { ask(Nothing.ringSet, [v]) }
        else if m.single { ask(Nothing.ringSet, [6, v]) }
        else if target == 1 || target == 2 { ask(Nothing.ringSet, [target + 1, v]) }
        else { ask(Nothing.ringSet, [2, v]); ask(Nothing.ringSet, [3, v]) }
    }

    public func set(_ key: String, _ value: Int) {
        guard let m = model else { return }
        switch key {
        case "noise": setNoiseByte(value)
        case "bass", "bassLevel":
            let on = key == "bass" ? value : 1
            let level = max(1, min(max(1, m.bass), key == "bassLevel" ? value : state.values["bassLevel"] ?? 1))
            ask(Nothing.bassSet, [UInt8(on), UInt8(level * 2)])
            var s = state; s.values["bass"] = on; s.values["bassLevel"] = level; state = s
        case "spatial": ask(Nothing.spatialSet, [UInt8(value)]); put(key, value)
        case "dual": ask(Nothing.dualSet, [UInt8(value)]); put(key, value)
        case "inEar": ask(Nothing.inEarSet, [1, 1, UInt8(value)]); put(key, value)
        default:
            guard let slot = m.slots.first(where: { $0.key == key }) else { return }
            ask(Nothing.gestureSet, [1, UInt8(slot.device), UInt8(slot.button), UInt8(slot.type), UInt8(value)])
            put(key, value)
        }
    }
}
