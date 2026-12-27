using BudsCore;
using Xunit;

/// <summary>Behaves like a CMF Buds Neo, answering the way BudsLink's notes describe. Sends one byte at a time.</summary>
class FakeNothing
{
    public readonly NothingSession S;
    public double Clock;
    public int NoiseNow = 5;
    readonly int? id;
    readonly Queue<byte> wire = new();
    readonly NothingParser parser = new();
    public readonly List<(int Type, byte[] Data)> Seen = new();

    public FakeNothing(int? id = 0xB193, string? name = "Jigar's CMF Buds Neo") { this.id = id; S = new NothingSession(Receive, () => Clock, name); }
    void Reply(int t, int seq, params byte[] d) { foreach (var b in Nothing.Encode(t, seq, d)) wire.Enqueue(b); }
    void Receive(byte[] data)
    {
        foreach (var f in parser.Feed(data))
        {
            Seen.Add((f.Type, f.Data));
            switch (f.Type)
            {
                case Nothing.ModelGet: if (id is int i) Reply(Nothing.ModelRet, f.Seq, (byte)i, (byte)(i >> 8)); break;
                case Nothing.BatteryGet: Reply(Nothing.BatteryRet, f.Seq, 3, 2, 70, 3, 0x80 | 75, 4, 50); break;
                case Nothing.NoiseGet: Reply(Nothing.NoiseRet, f.Seq, 1, (byte)NoiseNow); break;
                case Nothing.NoiseSet: NoiseNow = f.Data[1]; Reply(0x700F, f.Seq); Reply(Nothing.NoiseEvt, 0, 1, (byte)NoiseNow); break;
                case Nothing.BassGet: Reply(Nothing.BassRet, f.Seq, 1, 2); break;
                case Nothing.GestureGet: Reply(Nothing.GestureRet, f.Seq, 2, 2, 1, 2, 2, 3, 1, 2, 9); break;
                default: Reply(0x7000 | (f.Type & 0xFFF), f.Seq); break;
            }
        }
    }
    public FakeNothing Run() { S.Start(); Settle(); return this; }
    public void Settle() { for (int k = 0; k < 200; k++) { while (wire.TryDequeue(out var b)) S.Feed(new[] { b }); Clock += 0.1; S.Tick(); } }
    public int[] Last(int t) => Seen.Last(x => x.Type == t).Data.Select(b => (int)b).ToArray();
}

public class NothingTests
{
    [Fact] public void CrcIsModbus() => Assert.Equal(0x4B37, Nothing.Crc("123456789"u8));

    [Fact] public void Models()
    {
        Assert.Equal(22, Nothing.Models.Count);
        Assert.Equal("B193", Nothing.ByName("Jigar's CMF Buds Neo")?.Id);
        Assert.Equal(Model.Nothing, Known.ModelOf("CMF Buds Neo"));
        Assert.Equal(Model.Other, Known.ModelOf("Galaxy Buds2 Pro"));
    }

    [Fact] public void ReadsCmfBudsNeo()
    {
        var s = new FakeNothing().Run().S.State;
        Assert.Equal(Phase.Ready, s.Phase);
        Assert.Equal("CMF Buds Neo", s.Nothing?.Name);
        Assert.Equal(new Battery(70, false), s.Left); Assert.Equal(new Battery(75, true), s.Right); Assert.Equal(50, s.Case?.Percent);
        Assert.Equal(Noise.Off, s.Noise);
        Assert.Equal(1, s.Values["bass"]); Assert.Equal(9, s.Values["g:3:1:2"]);
    }

    [Fact] public void Settings()
    {
        var f = new FakeNothing().Run();
        f.S.SetValue("noise", 3); f.S.SetEq(1); f.S.SetValue("bassLevel", 4); f.S.SetValue("g:2:1:2", 9); f.S.Find(2, true);
        f.Settle();
        Assert.Equal(new[] { 1, 3, 0 }, f.Last(Nothing.NoiseSet)); Assert.Equal(Noise.Anc, f.S.State.Noise);
        Assert.Equal(new[] { 1, 0 }, f.Last(Nothing.ModeSet)); Assert.Equal(new[] { 1, 8 }, f.Last(Nothing.BassSet));
        Assert.Equal(new[] { 1, 2, 1, 2, 9 }, f.Last(Nothing.GestureSet)); Assert.Equal(new[] { 3, 1 }, f.Last(Nothing.RingSet));
        f.S.SetNoise(Noise.Ambient); f.Settle();
        Assert.Equal(7, f.NoiseNow); Assert.Equal(Noise.Ambient, f.S.State.Noise);
    }

    [Fact] public void Fallbacks()
    {
        Assert.Equal("B193", new FakeNothing(id: null).Run().S.State.Nothing?.Id);
        var s = new FakeNothing(0xB999, "Nothing Ear (9)").Run().S.State;
        Assert.Same(Nothing.Generic, s.Nothing); Assert.NotNull(s.Message);
    }
}
