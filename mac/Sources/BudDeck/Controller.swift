import AppKit
import BudsCore
import Combine
import Foundation
import IOBluetooth

/// Finds the buds, keeps the control connection open and runs the game automation. Main thread only.
final class Controller: NSObject, ObservableObject, IOBluetoothRFCOMMChannelDelegate {
    static let shared = Controller()

    @Published private(set) var state = BudsState()
    @Published private(set) var name: String?
    @Published private(set) var model = Model.other
    @Published private(set) var known: [IOBluetoothDevice] = [] // paired headphones that have controls
    @Published private(set) var flash: String? // shown in the menu bar after a shortcut
    @Published private(set) var onMac = false
    @Published var gameAuto: Bool { didSet { defaults.set(gameAuto, forKey: "gameAuto") } }
    @Published private(set) var games: Set<String> { didSet { defaults.set(Array(games), forKey: "games") } }
    @Published private(set) var front: NSRunningApplication?

    private let defaults = UserDefaults.standard
    private var device: IOBluetoothDevice?
    private var channel: IOBluetoothRFCOMMChannel?
    private var session: Remote?
    private var timer: Timer?
    private var opening = false
    private var openedAt = Date.distantPast
    private var retryAt = Date.distantPast
    private var retryDelay = 2.0
    private var ticks = 0
    private var picked: String? // chosen from the Switch menu
    private var pickedUntil = Date.distantPast // time for it to connect
    private var switchedOn = false
    private var awayTicks = 0

    private static let jblId: [UInt8] = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0x99, 0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF]
    private static let budsId: [UInt8] = [0x00, 0x00, 0xFD, 0x2D, 0x00, 0x00, 0x10, 0x00, 0x80, 0x00, 0x00, 0x80, 0x5F, 0x9B, 0x34, 0xFB]
    private static let nothingId: [UInt8] = [0xAE, 0xAC, 0x4A, 0x03, 0xDF, 0xF5, 0x49, 0x8F, 0x84, 0x3A, 0x34, 0x48, 0x7C, 0xF1, 0x33, 0xEB]
    private var usualChannel: BluetoothRFCOMMChannelID { model == .jbl ? 21 : model == .nothing ? 0 : 6 } // seen on real ones

    override init() {
        gameAuto = UserDefaults.standard.bool(forKey: "gameAuto")
        games = Set(UserDefaults.standard.stringArray(forKey: "games") ?? [])
        super.init()
        let t = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in self?.tick() }
        RunLoop.main.add(t, forMode: .common) // keeps running while the menu is open
        timer = t
        tick()
    }

    // MARK: Commands

    var ready: Bool { state.phase == .ready }
    func setEq(_ id: UInt8) { session?.setEq(id) }
    func setLowLatency(_ on: Bool) { session?.setLowLatency(on) }
    func setGesture(_ id: UInt8, left: UInt8? = nil, right: UInt8? = nil) { session?.setGesture(id, left: left, right: right) }
    func find(_ target: UInt8, on: Bool) { session?.find(target, on: on) }

    func setNoise(_ n: Noise) { session?.setNoise(n) }
    func set(_ key: String, _ value: Int) { session?.set(key, value) }
    func setExtra(_ e: Extra, _ value: Int) { session?.setExtra(e, value) }
    func powerOff() { session?.powerOff() }

    var oneBud: Bool { Buds.isOneBud(state.gestures) }
    /// Keeps the old taps, so they can be brought back exactly.
    func toggleOneBud() {
        if oneBud {
            let old = defaults.dictionary(forKey: "tapsBefore") as? [String: [Int]] ?? [:]
            for (id, v) in old where v.count == 2 { if let id = UInt8(id) { setGesture(id, left: UInt8(v[0]), right: UInt8(v[1])) } }
            if old.isEmpty { state.message = "No earlier taps were saved. Set them below." }
        } else if !state.gestures.isEmpty {
            defaults.set(Dictionary(uniqueKeysWithValues: state.gestures.map { ("\($0.key)", $0.value.map(Int.init)) }), forKey: "tapsBefore")
            for (id, a) in Buds.oneBud { setGesture(id, left: a, right: a) }
        }
    }

    func nextNoise() {
        let all = Noise.allCases
        guard let now = state.noise, let i = all.firstIndex(of: now) else { return }
        setNoise(all[(i + 1) % all.count])
        show(all[(i + 1) % all.count].rawValue)
    }

    func show(_ text: String) {
        flash = text
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { if self.flash == text { self.flash = nil } }
    }

    /// The Buds 6 Play hold one connection, so these move them between this Mac and the phone.
    func useOnMac(_ other: IOBluetoothDevice? = nil) {
        if let other { drop(); select(other); picked = other.addressString; pickedUntil = Date().addingTimeInterval(20) }
        guard let device else { return }
        retryAt = .distantPast; retryDelay = 2
        if device.openConnection(self) != kIOReturnSuccess { state.message = Self.takeFailed }
    }
    func release() {
        drop()
        _ = device?.closeConnection()
        onMac = false
        state = BudsState()
    }
    private static let takeFailed = "Could not connect. Disconnect them from your phone first, then try again."

    @objc func connectionComplete(_ device: IOBluetoothDevice!, status: IOReturn) {
        DispatchQueue.main.async { if status != kIOReturnSuccess { self.state.message = Self.takeFailed } }
    }

    // MARK: Connection

    private func tick() {
        session?.tick()
        ticks += 1
        if ticks % 4 == 1 { look(); watchGames() } // every two seconds
    }

    private func look() {
        let paired = (IOBluetoothDevice.pairedDevices() as? [IOBluetoothDevice]) ?? []
        let supported = paired.filter { Model.of($0.name) != .other }
        if supported.map(\.addressString) != known.map(\.addressString) { known = supported }
        // Prefer the pair the Mac is playing through, then the current one if it is still here.
        let here = supported.filter { $0.isConnected() }, output = OutputDevice.current()?.name
        let best = supported.first { $0.addressString == picked && ($0.isConnected() || Date() < pickedUntil) } ?? here.first { $0.name == output } ?? here.first { $0.addressString == device?.addressString } ?? here.first ?? device ?? supported.first
        if let best, best.addressString != device?.addressString { drop(); select(best) }
        guard let device else { return }
        let connected = device.isConnected()
        if connected != onMac { onMac = connected; if !connected { drop(); state = BudsState() } }
        if opening, Date().timeIntervalSince(openedAt) > 15 { lost("The headphones did not open the control channel.") }
        if connected, !opening, channel == nil, Date() >= retryAt { open(device) }
    }

    private func select(_ d: IOBluetoothDevice) {
        device = d; name = d.name; model = Model.of(d.name); onMac = false; state = BudsState()
        retryAt = .distantPast; retryDelay = 2
    }

    private func open(_ device: IOBluetoothDevice) {
        opening = true; openedAt = Date()
        state = BudsState(phase: .connecting)
        // Ask which channel the control service is on. The answer arrives in sdpQueryComplete.
        if device.performSDPQuery(self) != kIOReturnSuccess { if usualChannel == 0 { lost("Could not look up the control service.") } else { openChannel(usualChannel) } }
    }

    @objc func sdpQueryComplete(_ device: IOBluetoothDevice!, status: IOReturn) {
        DispatchQueue.main.async {
            guard self.opening, self.channel == nil else { return }
            // The service may be listed under its short id or its full one.
            let ids: [Any] = (self.model == .jbl ? [Self.jblId] : self.model == .nothing ? [Self.nothingId] : [[0xFD, 0x2D], Self.budsId]).map { (raw: [UInt8]) -> Any in
                raw.withUnsafeBufferPointer { IOBluetoothSDPUUID(bytes: $0.baseAddress, length: $0.count) as Any }
            }
            let records = (self.device?.services as? [IOBluetoothSDPServiceRecord]) ?? []
            var id = self.usualChannel, found: BluetoothRFCOMMChannelID = 0
            if let match = records.first(where: { r in ids.contains { r.hasService(from: [$0]) } }),
               match.getRFCOMMChannelID(&found) == kIOReturnSuccess, found != 0 { id = found }
            if id == 0 { return self.lost("These buds did not list their control service. Turn Bluetooth off and on, then try again.") }
            self.openChannel(id)
        }
    }

    private func openChannel(_ id: BluetoothRFCOMMChannelID) {
        var c: IOBluetoothRFCOMMChannel?
        guard device?.openRFCOMMChannelAsync(&c, withChannelID: id, delegate: self) == kIOReturnSuccess, let c else { return lost("Could not open the control channel. Close the headphones' own app on your phone.") }
        channel = c
    }

    func rfcommChannelOpenComplete(_ rfcommChannel: IOBluetoothRFCOMMChannel!, status error: IOReturn) {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.opening else { return }
            guard error == kIOReturnSuccess else { return self.lost("Could not open the control channel. Close the headphones' own app on your phone.") }
            self.opening = false
            let send: ([UInt8]) -> Void = { [weak self] in self?.write($0) }
            let now: () -> TimeInterval = { ProcessInfo.processInfo.systemUptime }
            let onState: (BudsState) -> Void = { [weak self] s in if s.phase == .ready { self?.retryDelay = 2 }; self?.state = s }
            let onFail: (String) -> Void = { [weak self] in self?.lost($0) }
            let s: Remote = switch self.model {
            case .jbl: JblSession(send: send, now: now, onState: onState, onFail: onFail)
            case .nothing: NothingSession(send: send, now: now, onState: onState, name: self.name)
            default: Session(send: send, now: now, onState: onState, onFail: onFail)
            }
            self.session = s
            s.start()
        }
    }

    func rfcommChannelData(_ rfcommChannel: IOBluetoothRFCOMMChannel!, data dataPointer: UnsafeMutableRawPointer!, length dataLength: Int) {
        let bytes = [UInt8](UnsafeRawBufferPointer(start: dataPointer, count: dataLength))
        DispatchQueue.main.async { self.session?.feed(bytes) }
    }

    func rfcommChannelClosed(_ rfcommChannel: IOBluetoothRFCOMMChannel!) {
        DispatchQueue.main.async { if self.channel === rfcommChannel { self.lost("The headphones closed the connection.") } }
    }

    private func write(_ bytes: [UInt8]) {
        var b = bytes
        _ = channel?.writeSync(&b, length: UInt16(b.count))
    }

    private func drop() {
        let c = channel
        channel = nil; session = nil; opening = false; switchedOn = false
        _ = c?.close()
    }
    private func lost(_ why: String) {
        drop()
        retryAt = Date().addingTimeInterval(retryDelay); retryDelay = min(retryDelay * 2, 60)
        state = BudsState(phase: .off, message: why)
    }

    // MARK: Games

    func isGame(_ app: NSRunningApplication) -> Bool {
        if let id = app.bundleIdentifier, games.contains(id) { return true }
        guard let url = app.bundleURL, let kind = Bundle(url: url)?.object(forInfoDictionaryKey: "LSApplicationCategoryType") as? String else { return false }
        return kind.contains("games")
    }
    func toggleGame(_ app: NSRunningApplication) {
        guard let id = app.bundleIdentifier else { return }
        if games.contains(id) { games.remove(id) } else { games.insert(id) }
    }

    private func watchGames() {
        let app = NSWorkspace.shared.frontmostApplication
        if app?.processIdentifier != ProcessInfo.processInfo.processIdentifier, app != front { front = app }
        guard gameAuto, ready, let front else { return }
        if isGame(front) {
            awayTicks = 0
            if !switchedOn, state.lowLatency == false { switchedOn = true; setLowLatency(true) }
        } else if switchedOn {
            awayTicks += 1
            if awayTicks >= 5 { switchedOn = false; awayTicks = 0; setLowLatency(false) } // about ten seconds
        }
    }
}
