namespace BudsCore;

/// <summary>One message to or from the JBL: 05 | type | length(2) | command(2) | data, numbers little-endian.</summary>
public record Race(byte Type, int Cmd, byte[] Data)
{
    public byte[] Encode()
    {
        int n = Data.Length + 2;
        return new byte[] { 5, Type, (byte)n, (byte)(n >> 8), (byte)Cmd, (byte)(Cmd >> 8) }.Concat(Data).ToArray();
    }
}

public class RaceParser
{
    readonly List<byte> buf = new();
    public List<Race> Feed(byte[] chunk)
    {
        buf.AddRange(chunk);
        var result = new List<Race>();
        while (true)
        {
            int s = 0;
            while (s + 1 < buf.Count && !(buf[s] == 5 && buf[s + 1] is >= 0x5A and <= 0x5D)) s++;
            buf.RemoveRange(0, s);
            if (buf.Count < 6) return result;
            int len = buf[2] | buf[3] << 8;
            if (len is < 2 or > 2048) { buf.RemoveAt(0); continue; }
            if (buf.Count < 4 + len) return result;
            result.Add(new Race(buf[1], buf[4] | buf[5] << 8, buf.GetRange(6, len - 2).ToArray()));
            buf.RemoveRange(0, 4 + len);
        }
    }
}

/// <summary>JBL Tune 770NC. There is no handshake: the first valid answer means it is ready.
/// Command numbers come from the JBL-Headphones-Linux protocol notes (MIT). See THIRD_PARTY.md.</summary>
public class JblSession : Remote
{
    record Cmd(int Id, byte[] Data, int Limit = 3, double SentAt = 0, int Tries = 0);
    const int NoiseGet = 0x0901, NoiseSet = 0x0E06, BatteryGet = 0x0CD6, Media = 0x1101, CfgGet = 0x2C83, CfgSet = 0x2C82, LimitGet = 0x0014, LimitSet = 0x0015;

    readonly Action<byte[]> send;
    readonly Func<double> now;
    readonly RaceParser parser = new();
    readonly Queue<Cmd> queue = new();
    Cmd? pending;
    double polledAt;
    double? checkAt;
    Noise? wanted;
    Queue<byte[]> tries = new();
    string lastReply = "none";
    int? voiceOn, voiceLevel;

    public JblSession(Action<byte[]> send, Func<double> now) { this.send = send; this.now = now; }

    static byte[] B(params int[] v) => v.Select(x => (byte)x).ToArray();
    void Ask(int id, params int[] data) { queue.Enqueue(new Cmd(id, B(data))); Pump(); }
    /// <summary>Extras are asked for once, so an older firmware that ignores them does not hold up the rest.</summary>
    void Once(int id, params int[] data) { queue.Enqueue(new Cmd(id, B(data), 1)); Pump(); }
    void Pump() { if (pending is null && queue.TryDequeue(out var c)) Transmit(c); }
    void Transmit(Cmd c) { pending = c with { SentAt = now(), Tries = c.Tries + 1 }; send(new Race(0x5A, c.Id, c.Data).Encode()); }

    public override void Start()
    {
        ReadNoise(); ReadBattery(); ReadLatency();
        foreach (var e in Enum.GetValues<Extra>()) ReadExtra(e);
    }
    void ReadNoise() => Ask(NoiseGet, 5, 0);
    void ReadBattery() { polledAt = now(); Ask(BatteryGet, 0); }
    void ReadLatency() => Ask(Media, 0xA9, 0);
    void ReadExtra(Extra e)
    {
        switch (e)
        {
            case Extra.Voice: Once(CfgGet, 6, 0); Once(CfgGet, 7, 0); break;
            case Extra.Limit: Once(LimitGet); break;
            case Extra.AutoOff: Once(CfgGet, 1, 0); break;
            case Extra.Prompts: Once(CfgGet, 9, 0); break;
        }
    }
    public override void SetExtra(Extra e, int value)
    {
        switch (e)
        {
            case Extra.Voice: if (value > 0) Once(CfgSet, 6, 0, value, 0); Once(CfgSet, 7, 0, value > 0 ? 1 : 0); break;
            case Extra.Limit: Once(LimitSet, value); break;
            case Extra.AutoOff: int s = value > 0 ? value * 60 : 1800; Once(CfgSet, 1, 0, value > 0 ? 1 : 0, 0, s & 255, s >> 8); break;
            case Extra.Prompts: Once(CfgSet, 9, 0, value == 1 ? 0 : 255); break;
        }
        ReadExtra(e);
    }
    public override void PowerOff() => Once(Media, 0x18, 0);

    public override void SetNoise(Noise n) { wanted = n; tries = new Queue<byte[]>(Commands(n)); TryNoise(); }
    /// <summary>Firmware versions differ in what they accept, so there is more than one way to ask.</summary>
    static byte[][] Commands(Noise n) => n switch
    {
        Noise.Anc => new[] { B(0, 0x0A, 1, 0), B(0, 0x0A, 1) },
        Noise.Ambient => new[] { B(0, 0x0A, 0x0A, 4), B(0, 0x0A, 0x0A) },
        Noise.Talk => new[] { B(0, 0x0A, 9, 4), B(0, 0x0A, 0x0B, 4), B(0, 0x0A, 0x0B), B(0, 0x0A, 9) },
        _ => new[] { B(0, 0x0B), B(0, 0x0B) },
    };
    void TryNoise()
    {
        if (!tries.TryDequeue(out var c)) return;
        lastReply = "none";
        checkAt = now() + 0.6; // switching takes a moment
        queue.Enqueue(new Cmd(NoiseSet, c));
        Pump();
    }
    /// <summary>Called with each mode the headphones report.</summary>
    void CheckNoise(bool asked)
    {
        if (wanted is not { } w) return;
        if (State.Noise == w) { wanted = null; checkAt = null; }
        else if (!asked) return;
        else if (tries.Count > 0) TryNoise();
        else { wanted = null; Set(State with { Message = $"The headphones stayed on {(State.Noise is { } n ? Known.Name(n) : "their mode")} (reply {lastReply})." }); }
    }
    /// <summary>JBL calls these Video mode and Audio mode.</summary>
    public override void SetLowLatency(bool on)
    {
        if (on) Ask(Media, 0xA8, 0, 0xC5, 0, 0x2E, 0, 0x64, 0, 0, 0, 0xFA, 0, 0, 0);
        else Ask(Media, 0xA8, 0, 0, 1, 0x35, 0, 0x96, 0, 0, 0, 0xFA, 0, 0, 0);
        ReadLatency();
    }

    public override void Tick()
    {
        if (HasFailed) return;
        if (checkAt is { } t && now() >= t && pending?.Id != NoiseSet) { checkAt = null; ReadNoise(); }
        if (pending is not { } c) { if (State.Phase == Phase.Ready && now() - polledAt > 120) ReadBattery(); return; }
        if (now() - c.SentAt < 2.5) return;
        if (c.Tries < c.Limit) { Transmit(c); return; }
        if (State.Phase != Phase.Ready) { Fail("The headphones did not answer. Close the JBL Headphones app on your phone and try again."); return; }
        pending = null; // not every firmware has every feature, so an unanswered read just stays unknown
        Pump();
    }

    public override void Feed(byte[] chunk) { foreach (var f in parser.Feed(chunk)) Handle(f); }

    void Handle(Race f)
    {
        var d = f.Data;
        bool answered = f.Type == 0x5B && f.Cmd == pending?.Id;
        var s = State;
        BudsState With(BudsState st, Extra e, int v) => st with { Extras = new Dictionary<Extra, int>(st.Extras) { [e] = v } };
        switch (f.Cmd)
        {
            case NoiseGet: // also sent by itself when the button on the ear cup is pressed
                if (d.Length >= 4 && d[0] == 5 && d[1] == 0)
                {
                    if (d[2] == 0) s = s with { Message = null, Noise = d[3] switch { 0 => Noise.Off, 1 => Noise.Anc, 0x0A => Noise.Ambient, 0x09 or 0x0B => Noise.Talk, _ => s.Noise } };
                }
                else answered = false;
                break;
            case BatteryGet:
                if (d.Length >= 3)
                {
                    answered = pending?.Id == BatteryGet;
                    if (d[0] == 0 && d[2] <= 100) s = s with { Left = new Battery(d[2], false) };
                }
                else answered = false; // only an acknowledgement; the level follows
                break;
            case Media when d.Length >= 11 && d[0] == 0: s = s with { LowLatency = (d[7] | d[8] << 8) <= 100 }; break;
            case CfgGet when answered && d.Length >= 4 && d[0] == 0:
                if (d[1] == 6) voiceLevel = Math.Clamp((int)d[3], 1, 3);
                else if (d[1] == 7) voiceOn = d[3];
                else if (d[1] == 1 && d.Length >= 7) s = With(s, Extra.AutoOff, d[3] == 0 ? 0 : (d[5] | d[6] << 8) / 60);
                else if (d[1] == 9) s = With(s, Extra.Prompts, d[3] == 255 ? 0 : 1);
                if (voiceOn is { } on) s = With(s, Extra.Voice, on == 0 ? 0 : voiceLevel ?? 2);
                break;
            case LimitGet when answered && d.Length >= 2 && d[0] == 0: s = With(s, Extra.Limit, d[1]); break;
            case NoiseSet when answered: lastReply = Convert.ToHexString(d); break;
        }
        if (answered) s = s with { Phase = Phase.Ready };
        var done = answered ? pending : null;
        if (answered) pending = null;
        Set(s);
        if (f.Cmd == NoiseGet) CheckNoise(done?.Id == NoiseGet && checkAt is null);
        Pump();
    }
}
