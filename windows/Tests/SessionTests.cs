using BudsCore;
using Xunit;

/// <summary>Behaves like the earbuds: does its half of the handshake and stores settings. Sends one byte at a time.</summary>
class FakeBuds
{
    public readonly BudsSession S;
    public double Clock;
    public int Ignore;
    public string? Failure;
    readonly Dictionary<int, byte[]> config = new() { [7] = new byte[] { 1 }, [0x2F] = new byte[] { 0 }, [2] = new byte[] { 4, 8, 8, 1, 1, 1, 2, 2, 3, 3, 0, 0 } };
    readonly Queue<byte> wire = new();
    readonly FrameParser parser = new();
    readonly byte[] mine = Enumerable.Range(0, 16).Select(i => (byte)(i * 7)).ToArray();

    public FakeBuds() { S = new BudsSession(Receive, () => Clock); S.Failed += w => Failure = w; }
    public FakeBuds Open() { S.Start(); Pump(); return this; }
    public void Pump() { while (wire.TryDequeue(out var b)) S.Feed(new[] { b }); }
    void Push(Frame f) { foreach (var b in f.Encode()) wire.Enqueue(b); }
    void Receive(byte[] data)
    {
        if (Ignore > 0) { Ignore--; return; }
        foreach (var f in parser.Feed(data))
        {
            void Reply(params byte[] d) => Push(new Frame(0x04, f.Op, f.Seq, d));
            switch (f.Op)
            {
                case 0x50 when f.IsRequest: Reply(Auth.Answer(f.Data[1..]).Prepend((byte)1).ToArray()); break;
                case 0x51 when f.IsRequest: Reply(1); Push(new Frame(0xC0, 0x50, 9, mine.Prepend((byte)1).ToArray())); break;
                case 0x50: Assert.Equal(Auth.Answer(mine), f.Data[1..]); Push(new Frame(0xC0, 0x51, 10, new byte[] { 1, 0 })); break;
                case 0x02: Reply(5, 1, 0x10, 0x51, 0x10, 0x51, 4, 7, 80, 203, 255); break;
                case 0xF3: var v = config[f.Data[1]]; Reply(new[] { (byte)(2 + v.Length), (byte)0, f.Data[1] }.Concat(v).ToArray()); break;
                case 0xF2:
                    if (f.Data[2] == 2) { var g = config[2]; for (int i = 0; i < g.Length; i += 3) if (g[i] == f.Data[3]) for (int k = 1; k < 3; k++) if (f.Data[3 + k] != 255) g[i + k] = f.Data[3 + k]; }
                    else if (f.Data[2] != 9) config[f.Data[2]] = f.Data[3..];
                    Reply(); break;
            }
        }
    }
}

public class SessionTests
{
    [Theory]
    [InlineData("9762e8a1836d32cc4b7b8605c553545f", "f7fe2d0211bab715efe4c33ac740574d")]
    [InlineData("9ddc4d55a9f74b1c2df9d11a2762b281", "ac0512878403a24c87d1b6cb974061c9")]
    [InlineData("60c881a805416aeeaa3a1e079d879568", "787748b987ecf34ab33464eaa78f44ba")]
    public void CipherMatchesCapturedPairs(string c, string a) => Assert.Equal(Convert.FromHexString(a), Auth.Answer(Convert.FromHexString(c)));

    [Fact] public void ConnectsAndReads()
    {
        var s = new FakeBuds().Open().S.State;
        Assert.Equal(Phase.Ready, s.Phase); Assert.Equal(new Battery(80, false), s.Left); Assert.Equal(new Battery(75, true), s.Right); Assert.Null(s.Case);
        Assert.Equal("1.0.5.1", s.Firmware); Assert.Equal(1, s.Eq); Assert.Equal((2, 3), s.Gestures[2]);
    }
    [Fact] public void SettingsAreReadBack()
    {
        var b = new FakeBuds().Open(); b.S.SetEq(5); b.S.SetLowLatency(true); b.S.SetGesture(1, 4, null); b.Pump();
        Assert.Equal(5, b.S.State.Eq); Assert.True(b.S.State.LowLatency); Assert.Equal((4, 1), b.S.State.Gestures[1]);
    }
    [Fact] public void LostMessageIsResent()
    {
        var b = new FakeBuds().Open(); b.Ignore = 1; b.S.SetEq(6); b.Pump(); Assert.Equal(1, b.S.State.Eq);
        b.Clock += 3; b.S.Tick(); b.Pump(); Assert.Equal(6, b.S.State.Eq);
    }
    [Fact] public void SilenceFails() { var b = new FakeBuds { Ignore = 99 }.Open(); for (int i = 0; i < 5; i++) { b.Clock += 3; b.S.Tick(); } Assert.NotNull(b.Failure); }
    [Fact] public void OneBudMode()
    {
        var b = new FakeBuds().Open(); Assert.False(Known.IsOneBud(b.S.State.Gestures));
        foreach (var (id, a) in Known.OneBud) b.S.SetGesture(id, a, a);
        b.Pump(); Assert.True(Known.IsOneBud(b.S.State.Gestures));
    }
}

class FakeJbl
{
    public readonly JblSession S;
    public double Clock;
    public byte Mode = 1;
    public int? Size;
    public bool Stuck, NoExtras;
    public string? Failure;
    byte? next; byte latency = 150, limit;
    readonly Dictionary<int, byte[]> cfg = new() { [6] = new byte[] { 2, 0 }, [7] = new byte[] { 0 }, [9] = new byte[] { 0 }, [1] = new byte[] { 1, 0, 8, 7 } };
    readonly Queue<byte> wire = new();
    readonly RaceParser parser = new();
    public FakeJbl() { S = new JblSession(Receive, () => Clock); S.Failed += w => Failure = w; }
    public FakeJbl Open() { S.Start(); Pump(); return this; }
    public void Pump() { while (wire.TryDequeue(out var b)) S.Feed(new[] { b }); }
    public void Settle() { for (int i = 0; i < 12; i++) { Pump(); Clock += 0.5; if (next is { } n) { Mode = n; next = null; } S.Tick(); Pump(); } }
    public void Push(byte t, int c, params byte[] d) { foreach (var b in new Race(t, c, d).Encode()) wire.Enqueue(b); }
    void Receive(byte[] data)
    {
        foreach (var f in parser.Feed(data)) switch (f.Cmd)
        {
            case 0x0901: Push(0x5B, f.Cmd, 5, 0, 0, Mode); break;
            case 0x0CD6: Push(0x5B, f.Cmd, 0); Push(0x5D, f.Cmd, 0, 0, 50); break;
            case 0x0E06:
                if (Stuck) { } else if (f.Data[1] == 0x0B) next = 0; else if (Size is null || Size == f.Data.Length) next = f.Data[2];
                Push(0x5B, f.Cmd, 0); break;
            case 0x2C83 or 0x0014 when NoExtras: break;
            case 0x2C83: Push(0x5B, f.Cmd, new byte[] { 0, f.Data[0], 0 }.Concat(cfg[f.Data[0]]).ToArray()); break;
            case 0x2C82: cfg[f.Data[0]] = f.Data[2..]; Push(0x5B, f.Cmd, 0); break;
            case 0x0014: Push(0x5B, f.Cmd, 0, limit); break;
            case 0x0015: limit = f.Data[0]; Push(0x5B, f.Cmd, 0, limit); break;
            default:
                if (f.Data[0] == 0xA8) { latency = f.Data[6]; Push(0x5B, f.Cmd, 0); }
                else Push(0x5B, f.Cmd, 0, 0xA9, 0, 0, 1, 53, 0, latency, 0, 0, 0, 250, 0, 0, 0);
                break;
        }
    }
}

public class JblTests
{
    [Fact] public void Reads()
    {
        var s = new FakeJbl().Open().S.State;
        Assert.Equal(Phase.Ready, s.Phase); Assert.Equal(Noise.Anc, s.Noise); Assert.Equal(50, s.Left!.Percent); Assert.False(s.LowLatency);
        Assert.Equal(new Dictionary<Extra, int> { [Extra.Voice] = 0, [Extra.Limit] = 0, [Extra.AutoOff] = 30, [Extra.Prompts] = 1 }, s.Extras);
    }
    [Theory, InlineData(3), InlineData(4)] public void EveryModeInEitherFormat(int size)
    {
        var j = new FakeJbl { Size = size }.Open();
        foreach (var n in new[] { Noise.Off, Noise.Anc, Noise.Ambient, Noise.Talk, Noise.Anc }) { j.S.SetNoise(n); j.Settle(); Assert.Equal(n, j.S.State.Noise); }
    }
    [Fact] public void SaysSoWhenStuck() { var j = new FakeJbl { Stuck = true }.Open(); j.S.SetNoise(Noise.Ambient); j.Settle(); Assert.Equal("The headphones stayed on Noise cancelling (reply 00).", j.S.State.Message); }
    [Fact] public void LatencyEarcupAndExtras()
    {
        var j = new FakeJbl().Open(); j.S.SetLowLatency(true); j.Pump(); Assert.True(j.S.State.LowLatency);
        j.Push(0x5C, 0x0901, 5, 0, 0, 0x0A); j.Pump(); Assert.Equal(Noise.Ambient, j.S.State.Noise);
        j.S.SetExtra(Extra.Voice, 3); j.S.SetExtra(Extra.AutoOff, 120); j.S.SetExtra(Extra.Limit, 1); j.S.SetExtra(Extra.Prompts, 0); j.Pump();
        Assert.Equal(new Dictionary<Extra, int> { [Extra.Voice] = 3, [Extra.Limit] = 1, [Extra.AutoOff] = 120, [Extra.Prompts] = 0 }, j.S.State.Extras);
    }
    [Fact] public void MissingExtrasDoNotBlock()
    {
        var j = new FakeJbl { NoExtras = true }.Open(); for (int i = 0; i < 8; i++) { j.Clock += 2.6; j.S.Tick(); j.Pump(); }
        Assert.Empty(j.S.State.Extras); j.S.SetNoise(Noise.Off); j.Settle(); Assert.Equal(Noise.Off, j.S.State.Noise);
    }
    [Fact] public void Models()
    {
        Assert.Equal(Model.Jbl, Known.ModelOf("JBL TUNE770NC")); Assert.Equal(Model.Buds, Known.ModelOf("Redmi Buds 6 Play"));
        foreach (var n in new[] { "JBL LIVE770NC", "WH-1000XM5", null }) Assert.Equal(Model.Other, Known.ModelOf(n));
    }
}
