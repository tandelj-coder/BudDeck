namespace BudsCore;

/// <summary>Which headphones these are. Only the exact models with known controls are ever sent commands.</summary>
public enum Model { Buds, Jbl, Nothing, Other }
public enum Phase { Off, Connecting, Ready }
public enum Noise { Anc, Ambient, Talk, Off }

/// <summary>JBL settings, each kept as a number. Missing from the state means the headphones did not report it.</summary>
public enum Extra
{
    /// <summary>Hear your own voice in calls: 0 off, 1 low, 2 mid, 3 high.</summary>
    Voice,
    /// <summary>Volume limit: 0 or 1.</summary>
    Limit,
    /// <summary>Minutes without use before switching off, 0 for never.</summary>
    AutoOff,
    /// <summary>1 for spoken prompts, 0 for tones.</summary>
    Prompts,
}

public record Battery(int Percent, bool Charging);

public record BudsState
{
    public Phase Phase { get; init; } = Phase.Off;
    public Battery? Left { get; init; }
    public Battery? Right { get; init; }
    public Battery? Case { get; init; }
    public string? Firmware { get; init; }
    public int? Eq { get; init; }
    public bool? LowLatency { get; init; }
    public Noise? Noise { get; init; }
    public string? Message { get; init; }
    /// <summary>Gesture id to (left, right) action.</summary>
    public IReadOnlyDictionary<int, (int Left, int Right)> Gestures { get; init; } = new Dictionary<int, (int, int)>();
    public IReadOnlyDictionary<Extra, int> Extras { get; init; } = new Dictionary<Extra, int>();
    /// <summary>Nothing and CMF: which model, and its settings by name.</summary>
    public NothingModel? Nothing { get; init; }
    public IReadOnlyDictionary<string, int> Values { get; init; } = new Dictionary<string, int>();
}

/// <summary>What the app can ask of a connected pair. Each model answers only what it supports.</summary>
public abstract class Remote
{
    public BudsState State { get; protected set; } = new() { Phase = Phase.Connecting };
    public event Action<BudsState>? Changed;
    /// <summary>The connection cannot be used; it should be closed and tried again later.</summary>
    public event Action<string>? Failed;
    public bool HasFailed { get; private set; }

    protected void Set(BudsState s) { State = s; Changed?.Invoke(s); }
    protected void Fail(string why) { if (HasFailed) return; HasFailed = true; Failed?.Invoke(why); }

    public abstract void Start();
    public abstract void Tick();
    public abstract void Feed(byte[] chunk);
    public abstract void SetLowLatency(bool on);
    public virtual void SetEq(int id) { }
    public virtual void SetGesture(int id, int? left, int? right) { }
    public virtual void Find(int target, bool on) { }
    public virtual void SetNoise(Noise n) { }
    public virtual void SetExtra(Extra e, int value) { }
    public virtual void PowerOff() { }
    /// <summary>Brand settings kept by name in <see cref="BudsState.Values"/>, such as "bass" or a gesture key.</summary>
    public virtual void SetValue(string key, int value) { }
}

public static class Known
{
    public static Model ModelOf(string? name)
    {
        var n = new string((name ?? "").ToLowerInvariant().Where(char.IsLetterOrDigit).ToArray());
        return n.Contains("buds6play") ? Model.Buds : n.Contains("tune770nc") ? Model.Jbl : BudsCore.Nothing.IsNothing(name) ? Model.Nothing : Model.Other;
    }

    /// <summary>Presets the Buds 6 Play firmware lists.</summary>
    public static readonly (int Id, string Name)[] Eq = { (0, "Balanced"), (5, "Bass"), (1, "Voice"), (6, "Treble"), (7, "Volume") };
    public static readonly (int Id, string Name, int[] Actions)[] Gestures =
    {
        (4, "Single tap", new[] { 1, 3, 2, 4, 5, 9, 8 }), (1, "Double tap", new[] { 1, 3, 2, 4, 5, 8 }),
        (2, "Triple tap", new[] { 1, 3, 2, 4, 5, 8 }), (3, "Press and hold", new[] { 0, 9, 8 }),
    };
    static readonly string[] Actions = { "Voice assistant", "Play / pause", "Previous track", "Next track", "Volume up", "Volume down", "Noise control", "Low latency", "Nothing", "Take photo" };
    public static string Action(int? id) => id is null or 255 ? "Not set" : id < Actions.Length ? Actions[id.Value] : $"Action {id}";

    /// <summary>The same taps on both sides, so either bud can do everything: play, next, previous, assistant.</summary>
    public static readonly IReadOnlyDictionary<int, int> OneBud = new Dictionary<int, int> { [4] = 1, [1] = 3, [2] = 2, [3] = 0 };
    public static bool IsOneBud(IReadOnlyDictionary<int, (int Left, int Right)> g) =>
        OneBud.Keys.Any(g.ContainsKey) && OneBud.All(o => !g.TryGetValue(o.Key, out var v) || v == (o.Value, o.Value));

    public static string Name(Noise n) => n switch { Noise.Anc => "Noise cancelling", Noise.Ambient => "Ambient", Noise.Talk => "TalkThru", _ => "Off" };
}
