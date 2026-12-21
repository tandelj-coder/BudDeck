using System.Security.Cryptography;

namespace BudsCore;

/// <summary>One message on the wire: FE DC BA | flags | opcode | length(2) | [status] | seq | data | EF</summary>
public record Frame(byte Flags, byte Op, byte Seq, byte[] Data, byte Status = 0)
{
    public bool IsRequest => (Flags & 0x80) != 0;
    public byte[] Encode()
    {
        var body = (IsRequest ? new[] { Seq } : new[] { Status, Seq }).Concat(Data).ToArray();
        return new byte[] { 0xFE, 0xDC, 0xBA, Flags, Op, (byte)(body.Length >> 8), (byte)body.Length }.Concat(body).Append((byte)0xEF).ToArray();
    }
}

/// <summary>Bluetooth delivers arbitrary chunks, so frames are cut out of a running buffer.</summary>
public class FrameParser
{
    readonly List<byte> buf = new();
    public List<Frame> Feed(byte[] chunk)
    {
        buf.AddRange(chunk);
        var result = new List<Frame>();
        while (true)
        {
            int s = 0;
            while (s + 2 < buf.Count && !(buf[s] == 0xFE && buf[s + 1] == 0xDC && buf[s + 2] == 0xBA)) s++;
            buf.RemoveRange(0, s);
            if (buf.Count < 7) return result;
            int len = buf[5] << 8 | buf[6], total = 8 + len;
            if (len > 2048) { buf.RemoveRange(0, 3); continue; }
            if (buf.Count < total) return result;
            int head = (buf[3] & 0x80) != 0 ? 1 : 2;
            if (buf[total - 1] != 0xEF || len < head) { buf.RemoveRange(0, 3); continue; }
            result.Add(new Frame(buf[3], buf[4], buf[6 + head], buf.GetRange(7 + head, len - head).ToArray(), head == 2 ? buf[7] : (byte)0));
            buf.RemoveRange(0, total);
        }
    }
}

/// <summary>Redmi Buds 6 Play. Commands go out one at a time, and each setting is read back before it is shown.
/// Use from one thread.</summary>
public class BudsSession : Remote
{
    record Pending(byte[] Frame, byte Op, byte Seq, double SentAt, int Tries, bool Auth);
    enum Step { WaitAnswer, WaitChallenge, WaitResult, Ready }

    readonly Action<byte[]> send;
    readonly Func<double> now;
    readonly FrameParser parser = new();
    readonly Queue<(byte Op, byte[] Data)> queue = new();
    Pending? pending;
    byte seq;
    Step step = Step.WaitAnswer;
    byte[] expected = Array.Empty<byte>();
    double startedAt;

    public BudsSession(Action<byte[]> send, Func<double> now) { this.send = send; this.now = now; }

    public override void Start()
    {
        startedAt = now();
        var challenge = RandomNumberGenerator.GetBytes(16);
        expected = Auth.Answer(challenge);
        Transmit(0x50, challenge.Prepend((byte)1).ToArray(), true);
    }

    public override void SetEq(int id) { Ask(0xF2, 3, 0, 7, id); Read(7); }
    public override void SetLowLatency(bool on) { Ask(0xF2, 3, 0, 0x2F, on ? 1 : 0); Read(0x2F); }
    public override void SetGesture(int id, int? left, int? right) { Ask(0xF2, 5, 0, 2, id, left ?? 255, right ?? 255); Read(2); }
    /// <summary>1 = left, 2 = right, 3 = both.</summary>
    public override void Find(int target, bool on) => Ask(0xF2, 4, 0, 9, on ? 1 : 0, target);

    void Refresh() { Ask(0x02, 255, 255, 255, 255); Read(7); Read(0x2F); Read(2); }
    void Read(int id) => Ask(0xF3, 0, id);
    void Ask(byte op, params int[] data) { queue.Enqueue((op, data.Select(x => (byte)x).ToArray())); Pump(); }
    void Pump() { if (step == Step.Ready && pending is null && queue.TryDequeue(out var c)) Transmit(c.Op, c.Data); }
    void Transmit(byte op, byte[] data, bool auth = false)
    {
        var f = new Frame(0xC4, op, seq, data).Encode();
        pending = new Pending(f, op, seq++, now(), 1, auth);
        send(f);
    }

    public override void Tick()
    {
        if (HasFailed) return;
        if (step != Step.Ready && now() - startedAt > 25) { Fail("The buds did not finish the handshake"); return; }
        if (pending is not { } p || now() - p.SentAt < 2.5) return;
        if (p.Tries < 3) { pending = p with { Tries = p.Tries + 1, SentAt = now() }; send(p.Frame); return; }
        if (p.Auth) { Fail("The buds did not answer"); return; }
        pending = null;
        Set(State with { Message = "The buds did not reply to that. Try again." });
        Pump();
    }

    public override void Feed(byte[] chunk) { foreach (var f in parser.Feed(chunk)) if (!HasFailed) Handle(f); }

    void Handle(Frame f)
    {
        if (f.Op is 0x50 or 0x51) { Handshake(f); return; }
        if (step != Step.Ready) return;
        if (f.IsRequest)
        {
            if ((f.Flags & 0x40) != 0) send(new Frame(0x04, f.Op, f.Seq, Array.Empty<byte>()).Encode());
            if (f.Op == 0x0E) ReadInfo(f.Data, 0); else if (f.Op == 0xF4) ReadConfig(f.Data);
            return;
        }
        if (pending is not { } p || p.Op != f.Op || p.Seq != f.Seq) return;
        pending = null;
        if (f.Status != 0) Set(State with { Message = $"The buds refused that setting (code {f.Status})." });
        else if (f.Op == 0x02) ReadInfo(f.Data, 7);
        else if (f.Op == 0xF3) { State = State with { Message = null }; ReadConfig(f.Data); }
        Pump();
    }

    void Handshake(Frame f)
    {
        if (step == Step.Ready) return;
        if (!f.IsRequest)
        {
            if (pending is not { } p || p.Op != f.Op || p.Seq != f.Seq) return;
            if (f.Status != 0) { Fail("The buds refused the handshake"); return; }
            pending = null;
            if (f.Op != 0x50) return;
            if (f.Data.Length != 17 || !f.Data.Skip(1).SequenceEqual(expected)) { Fail("Unexpected handshake answer"); return; }
            step = Step.WaitChallenge;
            Transmit(0x51, new byte[] { 1, 0 }, true);
        }
        else if (f.Op == 0x50)
        {
            if (step == Step.WaitAnswer || f.Data.Length != 17) { Fail("Handshake out of order"); return; }
            send(new Frame(0x04, 0x50, f.Seq, Auth.Answer(f.Data[1..]).Prepend((byte)1).ToArray()).Encode());
            step = Step.WaitResult;
        }
        else
        {
            if (step != Step.WaitResult) { Fail("Handshake out of order"); return; }
            send(new Frame(0x04, 0x51, f.Seq, new byte[] { 1 }).Encode());
            if (f.Data.Length > 1 && f.Data[1] != 0) { Fail("The buds rejected this app"); return; }
            step = Step.Ready;
            pending = null;
            Set(State with { Phase = Phase.Ready });
            Refresh();
        }
    }

    /// <summary>Records of [length][id][value], where length counts the id.</summary>
    void ReadInfo(byte[] d, int batteryId)
    {
        var s = State;
        for (int i = 0; i + 1 < d.Length;)
        {
            int len = d[i];
            if (len < 1 || i + 1 + len > d.Length) break;
            var v = d[(i + 2)..(i + 1 + len)];
            Battery? Level(int n, Battery? old) => n >= v.Length ? old : v[n] == 255 || (v[n] & 127) > 100 ? null : new Battery(v[n] & 127, (v[n] & 128) != 0);
            if (d[i + 1] == batteryId) s = s with { Left = Level(0, s.Left), Right = Level(1, s.Right), Case = Level(2, s.Case) };
            else if (batteryId == 7 && d[i + 1] == 1 && v.Length >= 2) s = s with { Firmware = $"{v[0] >> 4}.{v[0] & 15}.{v[1] >> 4}.{v[1] & 15}" };
            i += 1 + len;
        }
        Set(s);
    }

    /// <summary>Records of [length][id high][id low][value], where length counts the id.</summary>
    void ReadConfig(byte[] d)
    {
        var s = State;
        for (int i = 0; i + 2 < d.Length;)
        {
            int len = d[i];
            if (len < 2 || i + 1 + len > d.Length) break;
            var v = d[(i + 3)..(i + 1 + len)];
            switch (d[i + 1] << 8 | d[i + 2])
            {
                case 7 when v.Length == 1: s = s with { Eq = v[0] }; break;
                case 0x2F when v.Length == 1: s = s with { LowLatency = v[0] == 1 }; break;
                case 2 when v.Length % 3 == 0:
                    var g = s.Gestures.ToDictionary(x => x.Key, x => x.Value);
                    for (int k = 0; k < v.Length; k += 3) g[v[k]] = (v[k + 1], v[k + 2]);
                    s = s with { Gestures = g };
                    break;
            }
            i += 1 + len;
        }
        Set(s);
    }
}
