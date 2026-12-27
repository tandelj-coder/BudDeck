import Foundation

/// One message on the wire: FE DC BA | flags | opcode | length(2) | [status] | seq | data | EF
public struct Frame {
    public var flags: UInt8, op: UInt8, seq: UInt8, data: [UInt8], status: UInt8
    public init(_ flags: UInt8, _ op: UInt8, _ seq: UInt8, _ data: [UInt8], status: UInt8 = 0) {
        self.flags = flags; self.op = op; self.seq = seq; self.data = data; self.status = status
    }
    public var isRequest: Bool { flags & 0x80 != 0 }
    public var encoded: [UInt8] {
        let body = (isRequest ? [seq] : [status, seq]) + data
        return [0xFE, 0xDC, 0xBA, flags, op, UInt8(body.count >> 8), UInt8(body.count & 255)] + body + [0xEF]
    }
}

/// Bluetooth delivers arbitrary chunks, so frames are cut out of a running buffer.
public struct FrameParser {
    private var buf: [UInt8] = []
    public init() {}
    public mutating func feed(_ chunk: [UInt8]) -> [Frame] {
        buf += chunk
        var out: [Frame] = []
        while true {
            var s = 0
            while s + 2 < buf.count, !(buf[s] == 0xFE && buf[s + 1] == 0xDC && buf[s + 2] == 0xBA) { s += 1 }
            buf.removeFirst(s)
            guard buf.count >= 7 else { return out }
            let len = Int(buf[5]) << 8 | Int(buf[6]), total = 8 + len
            if len > 2048 { buf.removeFirst(3); continue }
            guard buf.count >= total else { return out }
            let head = buf[3] & 0x80 != 0 ? 1 : 2
            if buf[total - 1] != 0xEF || len < head { buf.removeFirst(3); continue }
            out.append(Frame(buf[3], buf[4], buf[6 + head], Array(buf[(7 + head)..<(total - 1)]), status: head == 2 ? buf[7] : 0))
            buf.removeFirst(total)
        }
    }
}

public struct Battery: Equatable { public var percent: Int; public var charging: Bool }
public enum Phase { case off, connecting, ready }

public struct BudsState: Equatable {
    public var phase = Phase.off
    public var left: Battery?, right: Battery?, box: Battery?
    public var firmware: String?
    public var eq: UInt8?
    public var lowLatency: Bool?
    public var gestures: [UInt8: [UInt8]] = [:] // gesture: [left, right]
    public var message: String?
    public var noise: Noise?
    public var extras: [Extra: Int] = [:]
    /// Nothing and CMF: which model, and its settings by name.
    public var nothing: NothingModel?
    public var values: [String: Int] = [:]
    public init(phase: Phase = .off, message: String? = nil) { self.phase = phase; self.message = message }
}

public enum Buds {
    /// Presets the Buds 6 Play firmware lists.
    public static let eq = [Preset(id: 0, name: "Balanced"), Preset(id: 5, name: "Bass"), Preset(id: 1, name: "Voice"),
                            Preset(id: 6, name: "Treble"), Preset(id: 7, name: "Volume")]
    public static let gestures = [
        Gesture(id: 4, name: "Single tap", actions: [1, 3, 2, 4, 5, 9, 8]), Gesture(id: 1, name: "Double tap", actions: [1, 3, 2, 4, 5, 8]),
        Gesture(id: 2, name: "Triple tap", actions: [1, 3, 2, 4, 5, 8]), Gesture(id: 3, name: "Press and hold", actions: [0, 9, 8]),
    ]
    public struct Preset: Identifiable { public let id: UInt8, name: String }
    public struct Gesture: Identifiable { public let id: UInt8, name: String, actions: [UInt8] }
    /// The same taps on both sides, so either bud can do everything: play, next, previous, assistant.
    public static let oneBud: [UInt8: UInt8] = [4: 1, 1: 3, 2: 2, 3: 0]
    public static func isOneBud(_ g: [UInt8: [UInt8]]) -> Bool {
        oneBud.keys.contains { g[$0] != nil } && oneBud.allSatisfy { id, a in g[id].map { $0 == [a, a] } ?? true }
    }
    public static func action(_ id: UInt8?) -> String {
        guard let id, id != 255 else { return "Not set" }
        let names: [UInt8: String] = [0: "Voice assistant", 1: "Play / pause", 2: "Previous track", 3: "Next track",
            4: "Volume up", 5: "Volume down", 6: "Noise control", 7: "Low latency", 8: "Nothing", 9: "Take photo"]
        return names[id] ?? "Action \(id)"
    }
}

/// Everything said over one Bluetooth connection. Commands go out one at a time,
/// and each setting is read back before the UI shows it. Use from one thread.
public final class Session: Remote {
    private struct Pending { var frame: [UInt8]; var op: UInt8; var seq: UInt8; var sentAt: TimeInterval; var tries: Int; var auth: Bool }
    private enum Step { case waitAnswer, waitChallenge, waitResult, ready }

    private let send: ([UInt8]) -> Void
    private let now: () -> TimeInterval
    private let onState: (BudsState) -> Void
    private let onFail: (String) -> Void
    private var parser = FrameParser()
    private var queue: [(op: UInt8, data: [UInt8])] = []
    private var pending: Pending?
    private var seq: UInt8 = 0
    private var step = Step.waitAnswer
    private var expected: [UInt8] = []
    private var startedAt: TimeInterval = 0
    private var failed = false
    public private(set) var state = BudsState(phase: .connecting) { didSet { if state != oldValue { onState(state) } } }

    public init(send: @escaping ([UInt8]) -> Void, now: @escaping () -> TimeInterval,
                onState: @escaping (BudsState) -> Void, onFail: @escaping (String) -> Void) {
        self.send = send; self.now = now; self.onState = onState; self.onFail = onFail
    }

    public func start() {
        startedAt = now()
        let challenge = (0..<16).map { _ in UInt8.random(in: 0...255) }
        expected = Auth.answer(challenge)
        transmit(0x50, [1] + challenge, auth: true)
    }

    public func setEq(_ id: UInt8) { enqueue(0xF2, [3, 0, 7, id]); read(7) }
    public func setLowLatency(_ on: Bool) { enqueue(0xF2, [3, 0, 0x2F, on ? 1 : 0]); read(0x2F) }
    public func setGesture(_ id: UInt8, left: UInt8?, right: UInt8?) { enqueue(0xF2, [5, 0, 2, id, left ?? 255, right ?? 255]); read(2) }
    /// 1 = left, 2 = right, 3 = both.
    public func find(_ target: UInt8, on: Bool) { enqueue(0xF2, [4, 0, 9, on ? 1 : 0, target]) }
    public func refresh() { enqueue(0x02, [255, 255, 255, 255]); read(7); read(0x2F); read(2) }

    private func read(_ id: UInt8) { enqueue(0xF3, [0, id]) }
    private func enqueue(_ op: UInt8, _ data: [UInt8]) { queue.append((op, data)); pump() }
    private func pump() {
        guard step == .ready, pending == nil, !queue.isEmpty else { return }
        let c = queue.removeFirst()
        transmit(c.op, c.data)
    }
    private func transmit(_ op: UInt8, _ data: [UInt8], auth: Bool = false) {
        let f = Frame(0xC4, op, seq, data).encoded
        pending = Pending(frame: f, op: op, seq: seq, sentAt: now(), tries: 1, auth: auth)
        seq &+= 1
        send(f)
    }
    private func fail(_ why: String) { if !failed { failed = true; onFail(why) } }

    /// Call a few times a second: resends lost messages and gives up on dead ones.
    public func tick() {
        guard !failed else { return }
        if step != .ready, now() - startedAt > 25 { return fail("The buds did not finish the handshake") }
        guard var p = pending, now() - p.sentAt >= 2.5 else { return }
        if p.tries < 3 { p.tries += 1; p.sentAt = now(); pending = p; return send(p.frame) }
        if p.auth { return fail("The buds did not answer") }
        pending = nil
        state.message = "The buds did not reply to that. Try again."
        pump()
    }

    public func feed(_ chunk: [UInt8]) { for f in parser.feed(chunk) where !failed { handle(f) } }

    private func handle(_ f: Frame) {
        if f.op == 0x50 || f.op == 0x51 { return handshake(f) }
        guard step == .ready else { return }
        if f.isRequest {
            if f.flags & 0x40 != 0 { send(Frame(0x04, f.op, f.seq, []).encoded) }
            if f.op == 0x0E { readInfo(f.data, batteryId: 0) } else if f.op == 0xF4 { readConfig(f.data) }
            return
        }
        guard let p = pending, p.op == f.op, p.seq == f.seq else { return }
        pending = nil
        if f.status != 0 { state.message = "The buds refused that setting (code \(f.status))." }
        else if f.op == 0x02 { readInfo(f.data, batteryId: 7) }
        else if f.op == 0xF3 { var s = state; s.message = nil; state = s; readConfig(f.data) }
        pump()
    }

    private func handshake(_ f: Frame) {
        if step == .ready { return }
        if !f.isRequest {
            guard let p = pending, p.op == f.op, p.seq == f.seq else { return }
            if f.status != 0 { return fail("The buds refused the handshake") }
            pending = nil
            if f.op == 0x50 {
                guard f.data.count == 17, Array(f.data[1...]) == expected else { return fail("Unexpected handshake answer") }
                step = .waitChallenge
                transmit(0x51, [1, 0], auth: true)
            }
        } else if f.op == 0x50 {
            guard step != .waitAnswer, f.data.count == 17 else { return fail("Handshake out of order") }
            send(Frame(0x04, 0x50, f.seq, [1] + Auth.answer(Array(f.data[1...]))).encoded)
            step = .waitResult
        } else {
            guard step == .waitResult else { return fail("Handshake out of order") }
            send(Frame(0x04, 0x51, f.seq, [1]).encoded)
            if f.data.count > 1, f.data[1] != 0 { return fail("The buds rejected this app") }
            step = .ready; pending = nil
            state.phase = .ready
            refresh()
        }
    }

    /// Records of [length][id][value], where length counts the id.
    private func readInfo(_ d: [UInt8], batteryId: UInt8) {
        var i = 0, s = state
        while i + 1 < d.count {
            let len = Int(d[i])
            guard len >= 1, i + 1 + len <= d.count else { break }
            let v = Array(d[(i + 2)..<(i + 1 + len)])
            if d[i + 1] == batteryId {
                func level(_ n: Int, _ old: Battery?) -> Battery? {
                    guard n < v.count else { return old }
                    let pct = Int(v[n] & 127)
                    return v[n] == 255 || pct > 100 ? nil : Battery(percent: pct, charging: v[n] & 128 != 0)
                }
                s.left = level(0, s.left); s.right = level(1, s.right); s.box = level(2, s.box)
            } else if batteryId == 7, d[i + 1] == 1, v.count >= 2 {
                s.firmware = "\(v[0] >> 4).\(v[0] & 15).\(v[1] >> 4).\(v[1] & 15)"
            }
            i += 1 + len
        }
        state = s
    }

    /// Records of [length][id high][id low][value], where length counts the id.
    private func readConfig(_ d: [UInt8]) {
        var i = 0, s = state
        while i + 2 < d.count {
            let len = Int(d[i])
            guard len >= 2, i + 1 + len <= d.count else { break }
            let v = Array(d[(i + 3)..<(i + 1 + len)])
            switch Int(d[i + 1]) << 8 | Int(d[i + 2]) {
            case 7 where v.count == 1: s.eq = v[0]
            case 0x2F where v.count == 1: s.lowLatency = v[0] == 1
            case 2 where v.count % 3 == 0: for g in stride(from: 0, to: v.count, by: 3) { s.gestures[v[g]] = [v[g + 1], v[g + 2]] }
            default: break
            }
            i += 1 + len
        }
        state = s
    }
}
