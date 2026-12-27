using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace BudsCore;

// Nothing and CMF earbuds and headphones.
// Message: 55 60 01 | type(2, little-endian) | length(2) | seq | data | crc16(2).
// Commands and the model list come from BudsLink (GPL-3.0), which credits ear-web and earctl.

public record NothingAction(string Name, int[] Codes) { public string Label => Nothing.Label(Name); }
public record NothingSlot(string Side, int Device, int Button, string Gesture, int Type, NothingAction[] Actions)
{
    public string Key => $"g:{Device}:{Button}:{Type}";
}

public class NothingModel
{
    public string Id = "", Name = "", Pattern = "^$";
    public bool Single, HasCase, Listening, Latency, Ring, RingLegacy, Dual, Spatial, InEar;
    public int Bass;
    public List<(string Key, int Code)> Presets = new();
    public int? NoiseOff, NoiseClear;
    public List<(string Key, int Code)> Levels = new();
    public List<NothingSlot> Slots = new();
    public bool HasNoise => Levels.Count > 0 || NoiseClear != null;
    public int? AncCode => Levels.Where(l => l.Key == "adaptive").Select(l => (int?)l.Code).FirstOrDefault()
        ?? Levels.Where(l => l.Key == "on").Select(l => (int?)l.Code).FirstOrDefault() ?? Levels.Select(l => (int?)l.Code).FirstOrDefault();
    public bool Matches(string name) => Regex.IsMatch(name, Pattern, RegexOptions.IgnoreCase);

    static readonly string[] Order = { "low", "mid", "high", "adaptive", "on" };

    public static NothingModel From(JsonElement o)
    {
        bool B(string k) => o.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.True;
        var m = new NothingModel
        {
            Id = o.GetProperty("id").GetString()!, Name = o.GetProperty("name").GetString()!, Pattern = o.GetProperty("pattern").GetString()!,
            Single = B("single"), HasCase = B("hasCase"), Listening = B("listening"), Latency = B("latency"), Ring = B("ring"),
            RingLegacy = B("ringLegacy"), Dual = B("dual"), Spatial = B("spatial"), InEar = B("inEar"),
            Bass = o.TryGetProperty("bass", out var b) ? b.GetInt32() : 0,
        };
        foreach (var p in o.GetProperty("eq").EnumerateObject()) m.Presets.Add((p.Name, p.Value.GetInt32()));
        m.Presets.Sort((x, y) => x.Code.CompareTo(y.Code));
        if (o.TryGetProperty("noise", out var n) && n.ValueKind == JsonValueKind.Object)
        {
            if (n.TryGetProperty("off", out var off) && off.ValueKind == JsonValueKind.Number) m.NoiseOff = off.GetInt32();
            if (n.TryGetProperty("transparency", out var t) && t.ValueKind == JsonValueKind.Number) m.NoiseClear = t.GetInt32();
            foreach (var l in n.GetProperty("levels").EnumerateObject()) m.Levels.Add((l.Name, l.Value.GetInt32()));
            m.Levels.Sort((x, y) => Rank(x.Key).CompareTo(Rank(y.Key)));
        }
        if (o.TryGetProperty("slots", out var s))
            foreach (var x in s.EnumerateArray())
                m.Slots.Add(new NothingSlot(x.GetProperty("side").GetString()!, x.GetProperty("device").GetInt32(), x.GetProperty("button").GetInt32(),
                    x.GetProperty("gesture").GetString()!, x.GetProperty("type").GetInt32(),
                    x.GetProperty("actions").EnumerateArray().Select(a => new NothingAction(a.GetProperty("name").GetString()!,
                        a.GetProperty("codes").EnumerateArray().Select(c => c.GetInt32()).ToArray())).ToArray()));
        return m;
    }
    static int Rank(string k) { var i = Array.IndexOf(Order, k); return i < 0 ? 9 : i; }
}

public static class Nothing
{
    public static readonly List<NothingModel> Models =
        JsonDocument.Parse(NothingModelsData.Json).RootElement.EnumerateArray().Select(NothingModel.From).ToList();

    /// <summary>For Nothing or CMF buds not in the list yet: the controls nearly every model shares.</summary>
    public static readonly NothingModel Generic = new()
    {
        Id = "?", Name = "Nothing or CMF", HasCase = true, NoiseOff = 5, NoiseClear = 7, Levels = { ("on", 4) }, Latency = true, Ring = true,
    };

    /// <summary>No Nothing or CMF pair has been tried with BudDeck yet.</summary>
    public const string Untested = "Connected. Nothing and CMF support is new and untested, so tell us if a control does nothing.";
    public static bool IsNothing(string? name)
    {
        var n = name ?? "";
        return n.Contains("nothing", StringComparison.OrdinalIgnoreCase) || n.Contains("cmf", StringComparison.OrdinalIgnoreCase) || Models.Any(m => m.Matches(n));
    }
    public static NothingModel? ById(string id) => Models.FirstOrDefault(m => string.Equals(m.Id, id, StringComparison.OrdinalIgnoreCase));
    public static NothingModel? ByName(string? name) => name == null ? null : Models.FirstOrDefault(m => m.Matches(name));

    static readonly Dictionary<string, string> Labels = new()
    {
        ["dirac"] = "Dirac OPTEO", ["pop"] = "Pop", ["rock"] = "Rock", ["electronic"] = "Electronic", ["enhance_vocals"] = "Vocals",
        ["classical"] = "Classical", ["custom"] = "Custom", ["balanced"] = "Balanced", ["more_bass"] = "More bass",
        ["more_treble"] = "More treble", ["voice"] = "Voice", ["advance"] = "Advanced",
        ["low"] = "Low", ["mid"] = "Mid", ["high"] = "High", ["adaptive"] = "Adaptive", ["on"] = "On",
        ["double"] = "Double tap", ["triple"] = "Triple tap", ["hold"] = "Hold", ["action-hold"] = "Press and hold",
        ["double-action-hold"] = "Double tap and hold", ["pinch"] = "Pinch", ["double-pinch"] = "Double pinch", ["triple-pinch"] = "Triple pinch",
        ["pinch-hold"] = "Pinch and hold", ["double-pinch-hold"] = "Double pinch and hold",
        ["no-action"] = "Nothing", ["play-pause"] = "Play or pause", ["skip-back"] = "Previous track", ["skip-forward"] = "Next track",
        ["voice-assistant"] = "Voice assistant", ["volume-up"] = "Volume up", ["volume-down"] = "Volume down", ["noise-control"] = "Noise control",
    };
    public static string Label(string key)
    {
        if (Labels.TryGetValue(key, out var l)) return l;
        var s = key.Replace('-', ' ').Replace('_', ' ');
        return s.Length == 0 ? s : char.ToUpperInvariant(s[0]) + s[1..];
    }

    public static int Crc(ReadOnlySpan<byte> data)
    {
        int c = 0xFFFF;
        foreach (var b in data)
        {
            c ^= b;
            for (int i = 0; i < 8; i++) c = (c & 1) != 0 ? (c >> 1) ^ 0xA001 : c >> 1;
        }
        return c & 0xFFFF;
    }

    public static byte[] Encode(int type, int seq, params byte[] data)
    {
        var head = new byte[] { 0x55, 0x60, 0x01, (byte)type, (byte)(type >> 8), (byte)data.Length, 0, (byte)seq }.Concat(data).ToArray();
        var c = Crc(head);
        return head.Concat(new[] { (byte)c, (byte)(c >> 8) }).ToArray();
    }

    public const int ModelGet = 0xC01C, ModelRet = 0x401C, ProtocolGet = 0xC001, ProtocolSet = 0xF001;
    public const int FirmwareGet = 0xC042, FirmwareRet = 0x4042, TimeSet = 0xF00A;
    public const int BatteryGet = 0xC007, BatteryRet = 0x4007, BatteryEvt = 0xE001;
    public const int GestureGet = 0xC018, GestureSet = 0xF003, GestureRet = 0x4018;
    public const int NoiseGet = 0xC01E, NoiseSet = 0xF00F, NoiseRet = 0x401E, NoiseEvt = 0xE003;
    public const int EqGet = 0xC01F, EqSet = 0xF010, EqRet = 0x401F, ModeGet = 0xC050, ModeSet = 0xF01D, ModeRet = 0x4050;
    public const int BassGet = 0xC04E, BassSet = 0xF051, BassRet = 0x404E, BassEvt = 0x7051;
    public const int SpatialGet = 0xC04F, SpatialSet = 0xF052, SpatialRet = 0x404F;
    public const int InEarGet = 0xC00E, InEarSet = 0xF004, InEarRet = 0x400E;
    public const int LatencyGet = 0xC041, LatencySet = 0xF040, LatencyRet = 0x4041, LatencyEvt = 0x7040;
    public const int RingSet = 0xF002, DualGet = 0xC027, DualSet = 0xF01A, DualRet = 0x4027, DualEvt = 0xE006;
}

public record NothingFrame(int Type, int Seq, byte[] Data);

public class NothingParser
{
    readonly List<byte> buf = new();

    public List<NothingFrame> Feed(byte[] chunk)
    {
        buf.AddRange(chunk);
        var output = new List<NothingFrame>();
        while (true)
        {
            int s = 0;
            while (s < buf.Count && buf[s] != 0x55) s++;
            buf.RemoveRange(0, s);
            if (buf.Count < 8) return output;
            bool crc = ((buf[1] | buf[2] << 8) & 0x20) != 0;
            int len = buf[5] | buf[6] << 8, total = 8 + len + (crc ? 2 : 0);
            if (len > 1024) { buf.RemoveAt(0); continue; }
            if (buf.Count < total) return output;
            output.Add(new NothingFrame(buf[3] | buf[4] << 8, buf[7], buf.GetRange(8, len).ToArray()));
            buf.RemoveRange(0, total);
        }
    }
}

public class NothingSession : Remote
{
    class Cmd { public int Type; public byte[] Data = Array.Empty<byte>(); public int Seq; public double SentAt; }
    readonly Action<byte[]> send;
    readonly Func<double> now;
    readonly string? deviceName;
    readonly NothingParser parser = new();
    readonly Queue<Cmd> queue = new();
    Cmd? pending;
    int seq;
    double startedAt, polledAt;
    NothingModel? Model => State.Nothing;

    public NothingSession(Action<byte[]> send, Func<double> now, string? name) { this.send = send; this.now = now; deviceName = name; }

    void Ask(int type, params byte[] data) { queue.Enqueue(new Cmd { Type = type, Data = data }); Pump(); }
    void Pump()
    {
        if (pending != null || queue.Count == 0) return;
        var c = queue.Dequeue();
        seq = seq >= 250 ? 1 : seq + 1;
        c.Seq = seq; c.SentAt = now(); pending = c;
        send(Nothing.Encode(c.Type, c.Seq, c.Data));
    }
    void Put(params (string Key, int Value)[] kv)
    {
        var v = new Dictionary<string, int>(State.Values);
        foreach (var (k, x) in kv) v[k] = x;
        Set(State with { Values = v });
    }

    public override void Start() { startedAt = now(); Ask(Nothing.ProtocolGet); Ask(Nothing.ProtocolSet); Ask(Nothing.ModelGet); }

    public override void Tick()
    {
        var t = now();
        if (pending != null && t - pending.SentAt > 0.6) { pending = null; Pump(); }
        if (Model == null && t - startedAt > 2.5)
        {
            var m = Nothing.ByName(deviceName);
            if (m != null) Ready(m);
            else Ready(Nothing.Generic, "BudDeck doesn't know this exact model yet, so it shows the controls most Nothing and CMF buds share.");
        }
        if (Model != null && t - polledAt > 60) { polledAt = t; Ask(Nothing.BatteryGet); }
    }

    void Ready(NothingModel m, string? note = null)
    {
        if (Model != null) return;
        Set(State with { Phase = Phase.Ready, Nothing = m, Message = note ?? Nothing.Untested });
        polledAt = now();
        Ask(Nothing.BatteryGet); Ask(Nothing.FirmwareGet);
        var e = (uint)DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        Ask(Nothing.TimeSet, (byte)(e >> 24), (byte)(e >> 16), (byte)(e >> 8), (byte)e);
        if (m.Presets.Count > 0) { Ask(Nothing.EqGet); Ask(Nothing.ModeGet); }
        if (m.HasNoise) Ask(Nothing.NoiseGet);
        if (m.Bass > 0) Ask(Nothing.BassGet);
        if (m.Latency) Ask(Nothing.LatencyGet);
        if (m.InEar) Ask(Nothing.InEarGet);
        if (m.Spatial) Ask(Nothing.SpatialGet);
        if (m.Dual) Ask(Nothing.DualGet);
        if (m.Slots.Count > 0) Ask(Nothing.GestureGet);
    }

    public override void Feed(byte[] chunk)
    {
        foreach (var f in parser.Feed(chunk))
        {
            if (pending?.Seq == f.Seq) pending = null;
            Handle(f);
            Pump();
        }
    }

    Noise? Kind(int b)
    {
        var m = Model;
        if (m == null) return null;
        return b == m.NoiseOff ? BudsCore.Noise.Off : b == m.NoiseClear ? BudsCore.Noise.Ambient : m.Levels.Any(l => l.Code == b) ? BudsCore.Noise.Anc : null;
    }

    void Handle(NothingFrame f)
    {
        var d = f.Data;
        var m = Model;
        switch (f.Type)
        {
            case Nothing.ModelRet when m == null && d.Length >= 2:
                var found = Nothing.ById((d[0] | d[1] << 8).ToString("X"));
                if (found != null) Ready(found);
                break;
            case Nothing.FirmwareRet: Set(State with { Firmware = Encoding.ASCII.GetString(d).Trim() }); break;
            case Nothing.BatteryRet or Nothing.BatteryEvt: ReadBattery(d); break;
            case Nothing.NoiseRet or Nothing.NoiseEvt when d.Length >= 2:
                if (Kind(d[1]) is { } kind) { Set(State with { Noise = kind }); Put(("noise", d[1])); }
                break;
            case Nothing.EqRet or Nothing.ModeRet when d.Length >= 1:
                if (m != null && m.Presets.Any(p => p.Code == d[0])) { Set(State with { Eq = d[0] }); Put(("eq", d[0])); }
                break;
            case Nothing.BassRet or Nothing.BassEvt when d.Length >= 2 && d[0] <= 1: Put(("bass", d[0]), ("bassLevel", d[1] / 2)); break;
            case Nothing.LatencyRet or Nothing.LatencyEvt when d.Length >= 1: Set(State with { LowLatency = d[0] == 1 }); break;
            case Nothing.InEarRet when d.Length >= 3 && d[2] <= 1: Put(("inEar", d[2])); break;
            case Nothing.SpatialRet when d.Length >= 1: Put(("spatial", d[0] == 1 ? 1 : 0)); break;
            case Nothing.DualRet or Nothing.DualEvt when d.Length >= 1: Put(("dual", d[0] == 1 ? 1 : 0)); break;
            case Nothing.GestureRet when d.Length >= 1:
                var list = new List<(string, int)>();
                for (int k = 0, i = 1; k < d[0] && i + 3 < d.Length; k++, i += 4) list.Add(($"g:{d[i]}:{d[i + 1]}:{d[i + 2]}", d[i + 3]));
                Put(list.ToArray());
                break;
        }
    }

    void ReadBattery(byte[] d)
    {
        if (d.Length == 0) return;
        var s = State;
        for (int k = 0; k < d[0]; k++)
        {
            int i = 1 + k * 2;
            if (i + 1 >= d.Length) break;
            var b = new Battery(d[i + 1] & 0x7F, (d[i + 1] & 0x80) != 0);
            s = d[i] switch { 2 or 6 => s with { Left = b }, 3 => s with { Right = b }, 4 => s with { Case = b }, _ => s };
        }
        Set(s);
    }

    public override void SetLowLatency(bool on) { Ask(Nothing.LatencySet, (byte)(on ? 1 : 2), 0); Set(State with { LowLatency = on }); }

    public override void SetEq(int id)
    {
        var m = Model;
        if (m == null || !m.Presets.Any(p => p.Code == id)) return;
        Ask(m.Listening ? Nothing.ModeSet : Nothing.EqSet, (byte)id, 0);
        Set(State with { Eq = id }); Put(("eq", id));
    }

    public override void SetNoise(Noise n)
    {
        var m = Model;
        if (m == null) return;
        int? b = n switch { BudsCore.Noise.Off => m.NoiseOff, BudsCore.Noise.Ambient or BudsCore.Noise.Talk => m.NoiseClear, _ => m.AncCode };
        if (b != null) NoiseByte(b.Value);
    }

    void NoiseByte(int b)
    {
        Ask(Nothing.NoiseSet, 1, (byte)b, 0);
        Set(State with { Noise = Kind(b) ?? BudsCore.Noise.Anc }); Put(("noise", b));
    }

    /// <summary>Left is 1, right is 2, anything else is both, as for the Xiaomi buds.</summary>
    public override void Find(int target, bool on)
    {
        var m = Model;
        if (m == null) return;
        byte v = (byte)(on ? 1 : 0);
        if (m.RingLegacy) Ask(Nothing.RingSet, v);
        else if (m.Single) Ask(Nothing.RingSet, 6, v);
        else if (target is 1 or 2) Ask(Nothing.RingSet, (byte)(target + 1), v);
        else { Ask(Nothing.RingSet, 2, v); Ask(Nothing.RingSet, 3, v); }
    }

    public override void SetValue(string key, int value)
    {
        var m = Model;
        if (m == null) return;
        switch (key)
        {
            case "noise": NoiseByte(value); break;
            case "bass" or "bassLevel":
                int on = key == "bass" ? value : 1;
                int level = Math.Clamp(key == "bassLevel" ? value : State.Values.GetValueOrDefault("bassLevel", 1), 1, Math.Max(1, m.Bass));
                Ask(Nothing.BassSet, (byte)on, (byte)(level * 2));
                Put(("bass", on), ("bassLevel", level));
                break;
            case "spatial": Ask(Nothing.SpatialSet, (byte)value); Put((key, value)); break;
            case "dual": Ask(Nothing.DualSet, (byte)value); Put((key, value)); break;
            case "inEar": Ask(Nothing.InEarSet, 1, 1, (byte)value); Put((key, value)); break;
            default:
                var slot = m.Slots.FirstOrDefault(s => s.Key == key);
                if (slot == null) return;
                Ask(Nothing.GestureSet, 1, (byte)slot.Device, (byte)slot.Button, (byte)slot.Type, (byte)value);
                Put((key, value));
                break;
        }
    }
}
