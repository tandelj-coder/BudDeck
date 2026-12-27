using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Threading;
using BudsCore;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Devices.Enumeration;
using Windows.Networking.Sockets;
using Windows.Storage.Streams;

namespace BudDeck;

/// <summary>Finds the headphones, keeps the control connection open and runs the game automation.
/// Everything runs on the window's thread; the awaits come back to it.</summary>
public class Controller
{
    static readonly Guid BudsService = new("0000fd2d-0000-1000-8000-00805f9b34fb");
    static readonly Guid JblService = new("00000000-0000-0000-0099-aabbccddeeff");
    static readonly Guid NothingService = new("aeac4a03-dff5-498f-843a-34487cf133eb");

    public BudsState State { get; private set; } = new();
    public string? Name { get; private set; }
    public Model Model { get; private set; } = Model.Other;
    public bool Connected { get; private set; }
    public Settings Settings { get; } = Settings.Load();
    /// <summary>The program in front, for the game list.</summary>
    public string? Front { get; private set; }
    public event Action? Changed;

    readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromMilliseconds(500) };
    readonly Dictionary<string, BluetoothDevice> devices = new();
    readonly SemaphoreSlim writing = new(1, 1);
    Remote? session;
    StreamSocket? socket;
    string? current;
    bool looking, switchedOn;
    int ticks, away;
    double retryAt, retryDelay = 2;
    static double Now => Environment.TickCount64 / 1000.0;

    public Remote? Remote => State.Phase == Phase.Ready ? session : null;

    public void Start() { timer.Tick += async (_, _) => await Tick(); timer.Start(); }
    /// <summary>For pictures of the window without any headphones.</summary>
    public void Demo(Model m, string name, BudsState s) { Model = m; Name = name; Connected = true; State = s; }
    public void Reconnect() { Drop(); retryAt = 0; retryDelay = 2; Set(new()); }
    public void Stop() { timer.Stop(); Drop(); }

    void Set(BudsState s) { State = s; Changed?.Invoke(); }

    async Task Tick()
    {
        session?.Tick();
        if (ticks++ % 4 != 0) return;
        WatchGames();
        if (looking) return;
        looking = true;
        try { await Look(); }
        catch (Exception e) { Lost($"Bluetooth is not available: {e.Message}"); }
        finally { looking = false; }
    }

    async Task Look()
    {
        var paired = await DeviceInformation.FindAllAsync(BluetoothDevice.GetDeviceSelectorFromPairingState(true));
        foreach (var info in paired.Where(i => Known.ModelOf(i.Name) != Model.Other && !devices.ContainsKey(i.Id)))
            if (await BluetoothDevice.FromIdAsync(info.Id) is { } found) devices[info.Id] = found;
        foreach (var gone in devices.Keys.Where(id => paired.All(p => p.Id != id)).ToList()) { devices[gone].Dispose(); devices.Remove(gone); }

        var here = devices.Where(d => d.Value.ConnectionStatus == BluetoothConnectionStatus.Connected).Select(d => d.Key).ToList();
        var best = here.Contains(current ?? "") ? current : here.FirstOrDefault() ?? (devices.ContainsKey(current ?? "") ? current : devices.Keys.FirstOrDefault());
        if (best != current)
        {
            Drop();
            current = best; retryAt = 0; retryDelay = 2;
            Name = best is null ? null : devices[best].Name;
            Model = Known.ModelOf(Name);
            Connected = false;
            Set(new());
        }
        bool now = best is not null && here.Contains(best);
        if (now != Connected) { Connected = now; if (!now) Drop(); Set(new()); }
        if (now && session is null && Now >= retryAt) await Open(devices[best!]);
    }

    async Task Open(BluetoothDevice device)
    {
        Set(new() { Phase = Phase.Connecting });
        var s = new StreamSocket();
        try
        {
            var id = RfcommServiceId.FromUuid(Model switch { Model.Jbl => JblService, Model.Nothing => NothingService, _ => BudsService });
            var found = await device.GetRfcommServicesForIdAsync(id, BluetoothCacheMode.Uncached);
            if (found.Services.Count == 0) throw new InvalidOperationException("no control service");
            var service = found.Services[0];
            await s.ConnectAsync(service.ConnectionHostName, service.ConnectionServiceName, SocketProtectionLevel.BluetoothEncryptionAllowNullAuthentication);
        }
        catch (Exception)
        {
            s.Dispose();
            Lost($"Could not open the control channel. Close the {Model switch { Model.Jbl => "JBL Headphones", Model.Nothing => "Nothing X", _ => "Xiaomi Earbuds" }} app and BudDeck on your other devices.");
            return;
        }
        socket = s;
        Action<byte[]> send = b => _ = Write(s, b);
        Remote r = Model switch
        {
            Model.Jbl => new JblSession(send, () => Now),
            Model.Nothing => new NothingSession(send, () => Now, Name),
            _ => new BudsSession(send, () => Now),
        };
        session = r;
        r.Changed += st => { if (session != r) return; if (st.Phase == Phase.Ready) retryDelay = 2; Set(st); };
        r.Failed += why => { if (session == r) Lost(why); };
        r.Start();
        _ = Read(s, r);
    }

    async Task Read(StreamSocket s, Remote r)
    {
        try
        {
            var buffer = new Windows.Storage.Streams.Buffer(1024);
            while (session == r)
            {
                var got = await s.InputStream.ReadAsync(buffer, 1024, InputStreamOptions.Partial);
                if (got.Length == 0) break;
                if (session == r) r.Feed(got.ToArray());
            }
        }
        catch (Exception) { } // the socket was closed, here or by the headphones
        if (session == r) Lost("The headphones closed the connection.");
    }

    async Task Write(StreamSocket s, byte[] data)
    {
        await writing.WaitAsync();
        try { if (s == socket) await s.OutputStream.WriteAsync(data.AsBuffer()); }
        catch (Exception) { } // the reader notices and reconnects
        finally { writing.Release(); }
    }

    void Drop() { session = null; switchedOn = false; socket?.Dispose(); socket = null; }
    void Lost(string why)
    {
        Drop();
        retryAt = Now + retryDelay;
        retryDelay = Math.Min(retryDelay * 2, 60);
        Set(new() { Message = why });
    }

    public void ToggleOneBud()
    {
        if (Remote is not { } r || State.Gestures.Count == 0) return;
        if (Known.IsOneBud(State.Gestures)) { foreach (var t in Settings.TapsBefore) r.SetGesture(t[0], t[1], t[2]); return; }
        Settings.TapsBefore = State.Gestures.Select(g => new[] { g.Key, g.Value.Left, g.Value.Right }).ToList();
        Settings.Save();
        foreach (var (id, a) in Known.OneBud) r.SetGesture(id, a, a);
    }

    // Games

    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);

    void WatchGames()
    {
        GetWindowThreadProcessId(GetForegroundWindow(), out var id);
        string? name = null;
        try { if (id != 0) using (var p = Process.GetProcessById((int)id)) name = p.ProcessName; } catch (Exception e) when (e is ArgumentException or InvalidOperationException) { }
        if (name is not null && id != Environment.ProcessId && name != "explorer" && name != Front) { Front = name; Changed?.Invoke(); }
        if (!Settings.GameAuto || Remote is not { } r) return;
        if (name is not null && Settings.Games.Contains(name))
        {
            away = 0;
            if (!switchedOn && State.LowLatency == false) { switchedOn = true; r.SetLowLatency(true); }
        }
        else if (switchedOn && ++away >= 5) { switchedOn = false; away = 0; r.SetLowLatency(false); } // about ten seconds
    }
}
