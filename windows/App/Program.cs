using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Windows;
using BudsCore;
using Forms = System.Windows.Forms;

namespace BudDeck;

static class Program
{
    [STAThread]
    static void Main(string[] args)
    {
        if (args.Length == 2 && args[0] == "--pictures") { Pictures(args[1]); return; }

        // Opening BudDeck again brings the running one to the front.
        using var one = new Mutex(true, "BudDeck.single", out bool first);
        using var wake = new EventWaitHandle(false, EventResetMode.AutoReset, "BudDeck.show");
        if (!first) { wake.Set(); return; }

        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        var c = new Controller();
        var window = new MainWindow(c);
        void Show() { window.Show(); if (window.WindowState == WindowState.Minimized) window.WindowState = WindowState.Normal; window.Activate(); }

        using var icon = new Forms.NotifyIcon { Text = "BudDeck", Visible = true, Icon = System.Drawing.Icon.ExtractAssociatedIcon(Environment.ProcessPath!) };
        icon.MouseClick += (_, e) => { if (e.Button == Forms.MouseButtons.Left) Show(); };
        var menu = new Forms.ContextMenuStrip();
        menu.Opening += (_, e) =>
        {
            e.Cancel = false;
            menu.Items.Clear();
            menu.Items.Add("Open BudDeck", null, (_, _) => Show());
            if (c.Remote is { } r)
            {
                menu.Items.Add(new Forms.ToolStripMenuItem("Low latency", null, (_, _) => r.SetLowLatency(c.State.LowLatency != true)) { Checked = c.State.LowLatency == true });
                if (c.Model == Model.Jbl)
                    foreach (var n in Enum.GetValues<Noise>())
                        menu.Items.Add(new Forms.ToolStripMenuItem(n == Noise.Off ? "Noise control off" : Known.Name(n), null, (_, _) => r.SetNoise(n)) { Checked = c.State.Noise == n });
            }
            menu.Items.Add("Quit", null, (_, _) => { window.ReallyClose = true; c.Stop(); app.Shutdown(); });
        };
        icon.ContextMenuStrip = menu;
        c.Changed += () => icon.Text = Tip(c);

        var stop = false;
        var waiter = new Thread(() => { while (true) { wake.WaitOne(); if (stop) return; app.Dispatcher.BeginInvoke(Show); } }) { IsBackground = true };
        waiter.Start();

        c.Start();
        if (!args.Contains("--tray")) Show();
        app.Run();
        stop = true;
        wake.Set();
        waiter.Join(1000);
        icon.Visible = false;
    }

    static string Tip(Controller c)
    {
        var s = c.State;
        var parts = c.Model == Model.Jbl || s.Nothing?.Single == true ? new[] { ("Battery", s.Left) } : new[] { ("L", s.Left), ("R", s.Right), ("Case", s.Case) };
        var text = string.Join("  ", parts.Where(p => p.Item2 is not null).Select(p => $"{p.Item1} {p.Item2!.Percent}%"));
        return text.Length > 0 ? $"BudDeck: {text}" : "BudDeck";
    }

    static void Pictures(string folder)
    {
        Directory.CreateDirectory(folder);
        _ = new Application();
        void Save(string name, Model m, string device, BudsState s)
        {
            var c = new Controller();
            c.Demo(m, device, s);
            new MainWindow(c).SavePicture(Path.Combine(folder, name + ".png"));
        }
        Save("windows-buds", Model.Buds, "Redmi Buds 6 Play", new()
        {
            Phase = Phase.Ready, Left = new(82, false), Right = new(17, false), Case = new(64, true), Firmware = "2.0.2.2", Eq = 5, LowLatency = true,
            Gestures = new Dictionary<int, (int, int)> { [4] = (8, 8), [1] = (1, 1), [2] = (2, 3), [3] = (0, 0) },
        });
        Save("windows-jbl", Model.Jbl, "JBL TUNE770NC", new()
        {
            Phase = Phase.Ready, Left = new(64, false), LowLatency = false, Noise = Noise.Anc,
            Extras = new Dictionary<Extra, int> { [Extra.Voice] = 2, [Extra.Limit] = 0, [Extra.AutoOff] = 30, [Extra.Prompts] = 1 },
        });
        Save("windows-cmf", Model.Nothing, "Jigar's CMF Buds Neo", new()
        {
            Phase = Phase.Ready, Left = new(70, false), Right = new(75, false), Case = new(50, true), Firmware = "1.0.1.38", Eq = 0, LowLatency = true,
            Noise = Noise.Anc, Nothing = BudsCore.Nothing.ById("B193"),
            Values = new Dictionary<string, int> { ["noise"] = 4, ["eq"] = 0, ["bass"] = 1, ["bassLevel"] = 1, ["spatial"] = 1, ["dual"] = 1, ["g:2:1:2"] = 2 },
        });
        Save("windows-empty", Model.Other, null!, new());
    }
}
