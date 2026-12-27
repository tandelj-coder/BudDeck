import BudsCore
import ServiceManagement
import SwiftUI

@main
struct BudDeckApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var buds = Controller.shared

    var body: some Scene {
        MenuBarExtra {
            Panel(buds: buds)
        } label: {
            Image(systemName: buds.model == .jbl ? "headphones" : "earbuds")
            if let f = buds.flash { Text(f) }
            else if let low = [buds.state.left, buds.state.right].compactMap({ $0?.percent }).min() { Text("\(low)%") }
        }
        .menuBarExtraStyle(.window)
    }
}

private let accent = Color(red: 1, green: 0.79, blue: 0.29)
private let ink = Color(red: 0.14, green: 0.10, blue: 0)
private let warn = Color(red: 1, green: 0.54, blue: 0.46)

struct Panel: View {
    @ObservedObject var buds: Controller
    @ObservedObject private var eq = CustomEq.shared
    @State private var open: Section? // one long section at a time, so the panel fits the screen
    @State private var newName = ""
    private enum Section { case taps, eq, apps, jbl, more, budsSound }
    @State private var note = ""
    @State private var shortcuts = HotKeys.on
    @State private var confirmFind = false
    @State private var atLogin = SMAppService.mainApp.status == .enabled

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            header
            if buds.ready {
                if buds.model == .jbl {
                    Tile(name: "Battery", battery: buds.state.left)
                    noise
                } else if buds.state.nothing?.single == true {
                    Tile(name: "Battery", battery: buds.state.left)
                } else {
                    HStack(spacing: 8) {
                        Tile(name: "Left", battery: buds.state.left)
                        Tile(name: "Case", battery: buds.state.box)
                        Tile(name: "Right", battery: buds.state.right)
                    }
                }
                if let m = buds.state.nothing { nothingNoise(m) }
                if buds.model != .nothing || buds.state.nothing?.latency == true {
                    Switch("Low latency", Binding(get: { buds.state.lowLatency == true }, set: { buds.setLowLatency($0) }))
                }
                if buds.model == .buds { equalizer }
                if let m = buds.state.nothing { nothingSound(m) }
            }
            customEq
            appRules
            if buds.ready, buds.model == .buds { taps; find }
            if buds.ready, buds.model == .jbl { jblSettings }
            if buds.ready, let m = buds.state.nothing {
                if !m.slots.isEmpty { nothingTaps(m) }
                if m.ring { find }
            }
            Divider()
            more
            Link("Privacy Policy", destination: URL(string: "https://www.termsfeed.com/live/03e26106-6bb7-49c7-8c26-c198f5d8fe9e")!).font(.caption)
        }
        .toggleStyle(.switch)
        .tint(accent)
        .padding(16)
        .frame(width: 320)
    }

    private var header: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline)
                Text(status).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            Spacer()
            if buds.known.count > 1 {
                Menu("Switch") {
                    ForEach(buds.known, id: \.addressString) { d in Button(d.name ?? "Headphones") { buds.useOnMac(d) } }
                }
                .fixedSize()
            }
            if buds.name != nil {
                Button(buds.onMac ? "Release" : "Use on Mac") { if buds.onMac { buds.release() } else { buds.useOnMac() } }
                    .help(buds.onMac ? "Disconnect so your phone can have them" : "Connect them to this Mac")
            }
        }
    }

    /// Headphones without controls still get the EQ, so show whatever is playing.
    private var generic: String? { buds.onMac ? nil : eq.output?.name }
    private var title: String { generic ?? buds.name ?? "BudDeck" }

    private var status: String {
        if generic != nil { return "Custom EQ, EQ per app and shortcuts work with these. More controls need headphones BudDeck knows: Xiaomi, JBL, Nothing or CMF." }
        if let m = buds.state.message { return m }
        if buds.name == nil { return "Connect Bluetooth headphones to start." }
        switch buds.state.phase {
        case .ready: return "Connected" + (buds.state.firmware.map { ", firmware \($0)" } ?? "")
        case .connecting: return "Connecting to the controls"
        case .off: return "Not connected to this Mac"
        }
    }

    private var equalizer: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Buds EQ").font(.subheadline.bold())
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                ForEach(Buds.eq) { p in chip(p.name, buds.state.eq == p.id) { buds.setEq(p.id) } }
            }
        }
    }

    private func fold(_ title: String, _ section: Section) -> some View {
        Button { open = open == section ? nil : section } label: {
            HStack {
                Text(title).font(.subheadline.bold())
                Spacer()
                Image(systemName: open == section ? "chevron.down" : "chevron.right")
            }
            .frame(maxWidth: .infinity, minHeight: 24)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(title), \(open == section ? "expanded" : "collapsed")")
    }

    private var customEq: some View {
        VStack(alignment: .leading, spacing: 8) {
            Switch("Custom EQ on this Mac", $eq.on)
            if !eq.status.isEmpty { Text(eq.status).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            fold("Edit custom EQ", .eq)
            if open == .eq {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                    ForEach(eq.all) { p in chip(p.name, eq.current == p) { eq.choose(p) } }
                }
                if let app = eq.ruleApp, let preset = eq.rules[app] {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("\(Playing.name(app)) is using its own preset, \(preset), so changes here are not heard in it.").fixedSize(horizontal: false, vertical: true)
                        Button("Remove the rule for \(Playing.name(app))") { eq.setRule(app, nil) }
                    }
                    .font(.caption)
                }
                VStack(spacing: 2) {
                    ForEach(Array(Equalizer.freqs.enumerated()), id: \.offset) { i, f in
                        slider(f < 1000 ? "\(Int(f)) Hz" : "\(Int(f / 1000)) kHz", -Equalizer.range...Equalizer.range,
                               Binding(get: { eq.bands[i] }, set: { eq.bands[i] = $0.rounded() }))
                    }
                    slider("Bass boost", 0...10, Binding(get: { eq.bass }, set: { eq.bass = $0.rounded() }))
                }
                HStack {
                    TextField("Name this EQ", text: $newName)
                    Button("Save") { eq.save(newName); newName = "" }
                }
                HStack {
                    Button("Copy EQ") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString((eq.current ?? EqPreset("My EQ", eq.bands)).shared, forType: .string)
                        note = "Copied. Paste it in BudDeck on your phone."
                    }
                    Button("Paste EQ") {
                        note = eq.paste(NSPasteboard.general.string(forType: .string) ?? "") ? "Added." : "Copy an EQ from BudDeck first."
                    }
                }
                if !note.isEmpty { Text(note).font(.caption).foregroundStyle(.secondary) }
                if let p = eq.current, eq.own.contains(p) { Button("Delete \(p.name)") { eq.delete(p) } }
            }
        }
    }

    private var noise: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Noise control").font(.subheadline.bold())
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 2), spacing: 6) {
                ForEach(Noise.allCases) { n in chip(n.rawValue, buds.state.noise == n) { buds.setNoise(n) } }
            }
        }
    }

    private func on(_ key: String) -> Binding<Bool> {
        Binding(get: { buds.state.values[key] == 1 }, set: { buds.set(key, $0 ? 1 : 0) })
    }

    @ViewBuilder private func nothingNoise(_ m: NothingModel) -> some View {
        if m.hasNoise, let n = m.noise {
            let now = buds.state.values["noise"], anc = now.map { n.levels.values.contains($0) } ?? false
            VStack(alignment: .leading, spacing: 6) {
                Text("Noise control").font(.subheadline.bold())
                HStack(spacing: 6) {
                    if let off = n.off { chip("Off", now == off) { buds.set("noise", off) } }
                    if let t = n.transparency { chip("Transparency", now == t) { buds.set("noise", t) } }
                    if let a = m.ancCode { chip("Noise cancelling", anc) { buds.set("noise", a) } }
                }
                if anc, m.levels.count > 1 {
                    HStack(spacing: 6) { ForEach(m.levels, id: \.key) { l in chip(Nothing.label(l.key), now == l.code) { buds.set("noise", l.code) } } }
                }
            }
        }
    }

    @ViewBuilder private func nothingSound(_ m: NothingModel) -> some View {
        if m.spatial { Switch("Spatial audio", on("spatial")) }
        if m.dual { Switch("Dual connection", on("dual")) }
        if m.inEar { Switch("In-ear detection", on("inEar")) }
        if !m.eq.isEmpty || m.bass > 0 {
            VStack(alignment: .leading, spacing: 8) {
                fold("Sound in the buds", .budsSound)
                if open == .budsSound {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                        ForEach(m.presets, id: \.code) { p in chip(Nothing.label(p.key), buds.state.eq.map(Int.init) == p.code) { buds.setEq(UInt8(p.code)) } }
                    }
                    if m.bass > 0 {
                        Switch("Bass enhancement", on("bass"))
                        if buds.state.values["bass"] == 1 {
                            HStack(spacing: 6) { ForEach(1...m.bass, id: \.self) { i in chip("\(i)", buds.state.values["bassLevel"] == i) { buds.set("bassLevel", i) } } }
                        }
                    }
                }
            }
        }
    }

    private func nothingTaps(_ m: NothingModel) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            fold("Gestures", .taps)
            if open == .taps {
                ForEach(Array(Dictionary(grouping: m.slots, by: \.gesture).sorted { $0.value[0].type < $1.value[0].type }), id: \.key) { g, slots in
                    Text(Nothing.label(g)).font(.caption).foregroundStyle(.secondary)
                    HStack {
                        ForEach(slots) { s in
                            let now = buds.state.values[s.key]
                            Menu("\(s.side.capitalized): \(s.actions.first { now.map($0.codes.contains) ?? false }?.label ?? "Unknown")") {
                                ForEach(s.actions, id: \.name) { a in Button(a.label) { buds.set(s.key, a.codes[0]) } }
                            }
                        }
                    }
                }
            }
        }
    }

    private var jblSettings: some View {
        VStack(alignment: .leading, spacing: 10) {
            fold("JBL settings", .jbl)
            if open == .jbl {
                extra("Hear yourself in calls", .voice, [(0, "Off"), (1, "Low"), (2, "Mid"), (3, "High")])
                extra("Switch off by itself", .autoOff, [(0, "Never"), (30, "30 min"), (60, "1 hour"), (120, "2 hours")])
                extra("Volume limit", .limit, [(0, "Off"), (1, "On")])
                extra("Prompts", .prompts, [(1, "Voice"), (0, "Tones")])
                Button("Turn headphones off") { buds.powerOff() }
            }
        }
    }
    private func pickRow(_ title: String, _ now: String, @ViewBuilder _ items: () -> some View) -> some View {
        HStack { Text(title); Spacer(); Menu(now, content: items).fixedSize() }
    }
    /// Hidden when the headphones do not report the setting.
    @ViewBuilder private func extra(_ title: String, _ e: Extra, _ options: [(Int, String)]) -> some View {
        if let now = buds.state.extras[e] {
            pickRow(title, options.first { $0.0 == now }?.1 ?? (e == .autoOff ? "\(now) min" : "\(now)")) {
                ForEach(options.map { OpenApp(id: "\($0.0)", name: $0.1) }) { o in Button(o.name) { buds.setExtra(e, Int(o.id) ?? 0) } }
            }
        }
    }

    private var appRules: some View {
        VStack(alignment: .leading, spacing: 8) {
            fold("EQ per app", .apps)
            if open == .apps {
                Text("Switches by itself while that app is playing.").font(.caption).foregroundStyle(.secondary)
                ForEach(eq.rules.keys.sorted(), id: \.self) { id in
                    HStack {
                        Text(Playing.name(id)).lineLimit(1)
                        Spacer()
                        Menu(eq.rules[id] ?? "") {
                            ForEach(eq.all) { p in Button(p.name) { eq.setRule(id, p.name) } }
                            Divider()
                            Button("Remove") { eq.setRule(id, nil) }
                        }
                        .fixedSize()
                    }
                }
                Menu("Add an open app") {
                    ForEach(Playing.open().filter { eq.rules[$0.id] == nil }.map { OpenApp(id: $0.id, name: $0.name) }) { app in
                        Menu(app.name) { ForEach(eq.all) { p in Button(p.name) { eq.setRule(app.id, p.name) } } }
                    }
                }
            }
        }
    }
    private struct OpenApp: Identifiable { let id: String, name: String }

    private func slider(_ name: String, _ range: ClosedRange<Double>, _ value: Binding<Double>) -> some View {
        HStack(spacing: 8) {
            Text(name).font(.caption).foregroundStyle(.secondary).frame(width: 66, alignment: .leading)
            Slider(value: value, in: range).controlSize(.small).accessibilityLabel(name)
            Text("\(value.wrappedValue > 0 ? "+" : "")\(Int(value.wrappedValue)) dB").font(.caption).frame(width: 46, alignment: .trailing)
        }
    }

    private func chip(_ name: String, _ on: Bool, _ go: @escaping () -> Void) -> some View {
        Button(action: go) {
            Text(name).lineLimit(1).minimumScaleFactor(0.7).padding(.horizontal, 4).frame(maxWidth: .infinity, minHeight: 28)
                .background(on ? accent : Color.primary.opacity(0.1), in: RoundedRectangle(cornerRadius: 8))
                .foregroundStyle(on ? ink : Color.primary)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private var taps: some View {
        VStack(alignment: .leading, spacing: 8) {
            fold("Taps", .taps)
            if open == .taps {
                Button(buds.oneBud ? "Bring back my old taps" : "Turn on one-bud mode") { buds.toggleOneBud() }
                Text("One-bud mode: either bud can do everything. Tap to play, twice for next, three times for previous, hold for the assistant. Keep both out of the case while you change it.")
                    .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                ForEach(Buds.gestures) { g in
                    Text(g.name).font(.caption).foregroundStyle(.secondary)
                    HStack {
                        tapMenu(g.name, "Left", g.actions, buds.state.gestures[g.id]?.first) { buds.setGesture(g.id, left: $0) }
                        tapMenu(g.name, "Right", g.actions, buds.state.gestures[g.id]?.last) { buds.setGesture(g.id, right: $0) }
                    }
                }
            }
        }
    }

    private func tapMenu(_ gesture: String, _ side: String, _ actions: [UInt8], _ now: UInt8?, _ pick: @escaping (UInt8) -> Void) -> some View {
        Menu("\(side): \(Buds.action(now))") {
            ForEach(actions, id: \.self) { a in Button(Buds.action(a)) { pick(a) } }
        }
        .accessibilityLabel("\(gesture), \(side), \(Buds.action(now))")
    }

    @ViewBuilder private var find: some View {
        if confirmFind {
            VStack(alignment: .leading, spacing: 6) {
                Text("Take the buds out of your ears first. The sound is loud enough to hurt.").font(.caption)
                HStack {
                    Button("Left") { buds.find(1, on: true) }
                    Button("Right") { buds.find(2, on: true) }
                    Button("Stop") { buds.find(3, on: false); confirmFind = false }
                }
            }
        } else {
            Button("Find my buds") { confirmFind = true }
        }
    }

    private var more: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                fold("Settings", .more)
                Button("Quit") { NSApplication.shared.terminate(nil) }
            }
            if open == .more {
                Switch("Low latency in games", $buds.gameAuto)
                if buds.gameAuto, let app = buds.front, let title = app.localizedName {
                    Button(buds.isGame(app) ? "\(title) counts as a game" : "Count \(title) as a game") { buds.toggleGame(app) }.font(.caption)
                }
                Switch("Keep music quality in calls", $eq.macMic)
                Text("Uses this Mac's microphone, because Bluetooth ones lower the sound quality.")
                    .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                Switch("Open at login", Binding(get: { atLogin }, set: { on in
                    do { if on { try SMAppService.mainApp.register() } else { try SMAppService.mainApp.unregister() } } catch {}
                    atLogin = SMAppService.mainApp.status == .enabled
                }))
                Switch("Keyboard shortcuts", Binding(get: { shortcuts }, set: { HotKeys.on = $0; shortcuts = $0 }))
                if shortcuts {
                    ForEach(HotKeys.all.map { OpenApp(id: $0.letter, name: $0.does) }) { k in
                        HStack { Text(k.name); Spacer(); Text("Control Option Command \(k.id)") }.font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }
}

/// A label on the left and its switch on the right.
struct Switch: View {
    let title: String
    let value: Binding<Bool>
    init(_ title: String, _ value: Binding<Bool>) { self.title = title; self.value = value }

    var body: some View {
        HStack {
            Text(title)
            Spacer()
            Toggle(title, isOn: value).labelsHidden()
        }
    }
}

/// A rounded tile that fills with the charge.
struct Tile: View {
    let name: String
    let battery: Battery?

    var body: some View {
        let low = battery.map { $0.percent <= 20 && !$0.charging } ?? false
        VStack(alignment: .leading, spacing: 5) {
            Text(battery.map { "\($0.percent)%" } ?? "--").font(.title2.bold())
            ProgressView(value: Double(battery?.percent ?? 0), total: 100).tint(low ? warn : accent).opacity(battery == nil ? 0 : 1)
            Text(battery?.charging == true ? "\(name), charging" : name).font(.caption).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.primary.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
    }
}
