import Foundation

/// Which headphones these are. Only the exact models with known controls are ever sent commands.
public enum Model {
    case buds, jbl, nothing, other
    public static func of(_ name: String?) -> Model {
        let n = (name ?? "").lowercased().filter { $0.isLetter || $0.isNumber }
        return n.contains("buds6play") ? .buds : n.contains("tune770nc") ? .jbl : Nothing.isNothing(name) ? .nothing : .other
    }
}

public enum Noise: String, CaseIterable, Identifiable {
    case anc = "Noise cancelling", ambient = "Ambient", talk = "TalkThru", off = "Off"
    public var id: String { rawValue }
}

/// JBL settings, each kept as a number. Missing from the state means the headphones did not report it.
public enum Extra: CaseIterable {
    /// Hear your own voice in calls: 0 off, 1 low, 2 mid, 3 high.
    case voice
    /// Volume limit: 0 or 1.
    case limit
    /// Minutes without use before switching off, 0 for never.
    case autoOff
    /// 1 for spoken prompts, 0 for tones.
    case prompts
}

/// What the app can ask of a connected pair. Each model answers only what it supports.
public protocol Remote: AnyObject {
    var state: BudsState { get }
    func start()
    func tick()
    func feed(_ chunk: [UInt8])
    func setLowLatency(_ on: Bool)
    func setEq(_ id: UInt8)
    func setGesture(_ id: UInt8, left: UInt8?, right: UInt8?)
    func find(_ target: UInt8, on: Bool)
    func setNoise(_ n: Noise)
    func setExtra(_ e: Extra, _ value: Int)
    func powerOff()
    /// Brand settings kept by name in `BudsState.values`, such as "bass" or a gesture key.
    func set(_ key: String, _ value: Int)
}
public extension Remote {
    func set(_ key: String, _ value: Int) {}
    func setEq(_ id: UInt8) {}
    func setGesture(_ id: UInt8, left: UInt8?, right: UInt8?) {}
    func find(_ target: UInt8, on: Bool) {}
    func setNoise(_ n: Noise) {}
    func setExtra(_ e: Extra, _ value: Int) {}
    func powerOff() {}
}

/// One message to or from the JBL: 05 | type | length(2) | command(2) | data, numbers little-endian.
public struct Race {
    public var type: UInt8, cmd: Int, data: [UInt8]
    public init(_ type: UInt8, _ cmd: Int, _ data: [UInt8]) { self.type = type; self.cmd = cmd; self.data = data }
    public var encoded: [UInt8] {
        let n = data.count + 2
        return [5, type, UInt8(n & 255), UInt8(n >> 8), UInt8(cmd & 255), UInt8(cmd >> 8)] + data
    }
}

public struct RaceParser {
    private var buf: [UInt8] = []
    public init() {}
    public mutating func feed(_ chunk: [UInt8]) -> [Race] {
        buf += chunk
        var out: [Race] = []
        while true {
            var s = 0
            while s + 1 < buf.count, !(buf[s] == 5 && (0x5A...0x5D).contains(buf[s + 1])) { s += 1 }
            buf.removeFirst(s)
            guard buf.count >= 6 else { return out }
            let len = Int(buf[2]) | Int(buf[3]) << 8
            if len < 2 || len > 2048 { buf.removeFirst(); continue }
            guard buf.count >= 4 + len else { return out }
            out.append(Race(buf[1], Int(buf[4]) | Int(buf[5]) << 8, Array(buf[6..<(4 + len)])))
            buf.removeFirst(4 + len)
        }
    }
}

/// JBL Tune 770NC. There is no handshake: the first valid answer means it is ready.
/// Command numbers come from the JBL-Headphones-Linux protocol notes (MIT). See THIRD_PARTY.md.
public final class JblSession: Remote {
    private struct Cmd { let id: Int, data: [UInt8]; var limit = 3, sentAt: TimeInterval = 0, tries = 0 }
    private static let noiseGet = 0x0901, noiseSet = 0x0E06, battery = 0x0CD6, media = 0x1101
    private static let cfgGet = 0x2C83, cfgSet = 0x2C82, limitGet = 0x0014, limitSet = 0x0015

    private let send: ([UInt8]) -> Void
    private let now: () -> TimeInterval
    private let onState: (BudsState) -> Void
    private let onFail: (String) -> Void
    private var parser = RaceParser()
    private var queue: [Cmd] = []
    private var pending: Cmd?
    private var polledAt: TimeInterval = 0
    private var wanted: Noise?
    private var tries: [[UInt8]] = []
    private var checkAt: TimeInterval?
    private var lastReply = "none"
    private var voiceOn: Int?, voiceLevel: Int?
    private var failed = false
    public private(set) var state = BudsState(phase: .connecting) { didSet { if state != oldValue { onState(state) } } }

    public init(send: @escaping ([UInt8]) -> Void, now: @escaping () -> TimeInterval,
                onState: @escaping (BudsState) -> Void, onFail: @escaping (String) -> Void) {
        self.send = send; self.now = now; self.onState = onState; self.onFail = onFail
    }

    private func ask(_ id: Int, _ data: [UInt8]) { queue.append(Cmd(id: id, data: data)); pump() }
    private func pump() { if pending == nil, !queue.isEmpty { transmit(queue.removeFirst()) } }
    private func transmit(_ c: Cmd) {
        var c = c
        c.sentAt = now(); c.tries += 1; pending = c
        send(Race(0x5A, c.id, c.data).encoded)
    }

    public func start() { readNoise(); readBattery(); readLatency(); Extra.allCases.forEach(readExtra) }
    private func readNoise() { ask(Self.noiseGet, [5, 0]) }
    private func readBattery() { polledAt = now(); ask(Self.battery, [0]) }
    private func readLatency() { ask(Self.media, [0xA9, 0]) }

    /// Extras are asked for once, so an older firmware that ignores them does not hold up the rest.
    private func once(_ id: Int, _ data: [UInt8]) { queue.append(Cmd(id: id, data: data, limit: 1)); pump() }
    private func readExtra(_ e: Extra) {
        switch e {
        case .voice: once(Self.cfgGet, [6, 0]); once(Self.cfgGet, [7, 0])
        case .limit: once(Self.limitGet, [])
        case .autoOff: once(Self.cfgGet, [1, 0])
        case .prompts: once(Self.cfgGet, [9, 0])
        }
    }
    public func setExtra(_ e: Extra, _ value: Int) {
        switch e {
        case .voice:
            if value > 0 { once(Self.cfgSet, [6, 0, UInt8(value), 0]) }
            once(Self.cfgSet, [7, 0, value > 0 ? 1 : 0])
        case .limit: once(Self.limitSet, [UInt8(value)])
        case .autoOff:
            let s = value > 0 ? value * 60 : 1800
            once(Self.cfgSet, [1, 0, value > 0 ? 1 : 0, 0, UInt8(s & 255), UInt8(s >> 8)])
        case .prompts: once(Self.cfgSet, [9, 0, value == 1 ? 0 : 255])
        }
        readExtra(e)
    }
    public func powerOff() { once(Self.media, [0x18, 0]) }

    public func setNoise(_ n: Noise) { wanted = n; tries = Self.commands(n); tryNoise() }
    /// Firmware versions differ in what they accept, so there is more than one way to ask.
    private static func commands(_ n: Noise) -> [[UInt8]] {
        switch n {
        case .off: return [[0, 0x0B], [0, 0x0B]]
        case .anc: return [[0, 0x0A, 1, 0], [0, 0x0A, 1]]
        case .ambient: return [[0, 0x0A, 0x0A, 4], [0, 0x0A, 0x0A]]
        case .talk: return [[0, 0x0A, 0x09, 4], [0, 0x0A, 0x0B, 4], [0, 0x0A, 0x0B], [0, 0x0A, 0x09]]
        }
    }
    private func tryNoise() {
        guard !tries.isEmpty else { return }
        lastReply = "none"
        checkAt = now() + 0.6 // switching takes a moment
        ask(Self.noiseSet, tries.removeFirst())
    }
    /// Called with each mode the headphones report.
    private func checkNoise(asked: Bool) {
        guard let w = wanted else { return }
        if state.noise == w { wanted = nil; checkAt = nil }
        else if !asked { return }
        else if !tries.isEmpty { tryNoise() }
        else { wanted = nil; state.message = "The headphones stayed on \(state.noise?.rawValue ?? "their mode") (reply \(lastReply))." }
    }
    /// JBL calls these Video mode and Audio mode.
    public func setLowLatency(_ on: Bool) {
        ask(Self.media, on ? [0xA8, 0, 0xC5, 0, 0x2E, 0, 0x64, 0, 0, 0, 0xFA, 0, 0, 0] : [0xA8, 0, 0, 1, 0x35, 0, 0x96, 0, 0, 0, 0xFA, 0, 0, 0])
        readLatency()
    }

    public func tick() {
        guard !failed else { return }
        if let t = checkAt, now() >= t, pending?.id != Self.noiseSet { checkAt = nil; readNoise() }
        guard let c = pending else { if state.phase == .ready, now() - polledAt > 120 { readBattery() }; return }
        guard now() - c.sentAt >= 2.5 else { return }
        if c.tries < c.limit { return transmit(c) }
        if state.phase != .ready { failed = true; return onFail("The headphones did not answer. Close the JBL Headphones app on your phone and try again.") }
        pending = nil // not every firmware has every feature, so an unanswered read just stays unknown
        pump()
    }

    public func feed(_ chunk: [UInt8]) { for f in parser.feed(chunk) { handle(f) } }

    private func handle(_ f: Race) {
        let d = f.data
        var answered = f.type == 0x5B && f.cmd == pending?.id, s = state
        switch f.cmd {
        case Self.noiseGet: // also sent by itself when the button on the ear cup is pressed
            if d.count >= 4, d[0] == 5, d[1] == 0 {
                if d[2] == 0 {
                    s.noise = [0: Noise.off, 1: .anc, 0x0A: .ambient, 0x09: .talk, 0x0B: .talk][d[3]] ?? s.noise
                    s.message = nil
                }
            } else { answered = false }
        case Self.battery:
            if d.count >= 3 {
                answered = pending?.id == Self.battery
                if d[0] == 0, d[2] <= 100 { s.left = Battery(percent: Int(d[2]), charging: false) }
            } else { answered = false } // only an acknowledgement; the level follows
        case Self.media: if d.count >= 11, d[0] == 0 { s.lowLatency = Int(d[7]) | Int(d[8]) << 8 <= 100 }
        case Self.cfgGet:
            if answered, d.count >= 4, d[0] == 0 {
                switch d[1] {
                case 6: voiceLevel = min(3, max(1, Int(d[3])))
                case 7: voiceOn = Int(d[3])
                case 1: if d.count >= 7 { s.extras[.autoOff] = d[3] == 0 ? 0 : (Int(d[5]) | Int(d[6]) << 8) / 60 }
                case 9: s.extras[.prompts] = d[3] == 255 ? 0 : 1
                default: break
                }
                if let on = voiceOn { s.extras[.voice] = on == 0 ? 0 : voiceLevel ?? 2 }
            }
        case Self.limitGet: if answered, d.count >= 2, d[0] == 0 { s.extras[.limit] = Int(d[1]) }
        case Self.noiseSet: if answered { lastReply = d.map { String(format: "%02X", $0) }.joined(separator: " ") }
        default: break
        }
        if answered { s.phase = .ready }
        state = s
        let done = answered ? pending : nil
        if answered { pending = nil }
        if f.cmd == Self.noiseGet { checkNoise(asked: done?.id == Self.noiseGet && checkAt == nil) }
        pump()
    }
}
