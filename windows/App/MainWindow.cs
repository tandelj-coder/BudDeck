using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Data;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using BudsCore;

namespace BudDeck;

/// <summary>The whole window, redrawn whenever something changes.</summary>
public class MainWindow : Window
{
    const string Privacy = "https://www.termsfeed.com/live/03e26106-6bb7-49c7-8c26-c198f5d8fe9e";
    static SolidColorBrush Paint(byte r, byte g, byte b) { var x = new SolidColorBrush(Color.FromRgb(r, g, b)); x.Freeze(); return x; }
    static readonly Brush Bg = Paint(0x0C, 0x1B, 0x20), CardBg = Paint(0x14, 0x2A, 0x31), Raised = Paint(0x21, 0x40, 0x4A), Ink = Paint(0xEA, 0xF3, 0xF2),
        Muted = Paint(0x9D, 0xB6, 0xB9), Accent = Paint(0xFF, 0xC9, 0x4A), OnAccent = Paint(0x24, 0x1A, 0x00), Warn = Paint(0xFF, 0x8A, 0x75);

    readonly Controller c;
    readonly ScrollViewer scroll = new() { VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
    bool findOpen;
    public bool ReallyClose;

    public MainWindow(Controller c)
    {
        this.c = c;
        Title = "BudDeck";
        Width = 400; SizeToContent = SizeToContent.Height; MaxHeight = SystemParameters.WorkArea.Height; ResizeMode = ResizeMode.CanMinimize;
        Background = Bg; Foreground = Ink; FontFamily = new FontFamily("Segoe UI"); FontSize = 14;
        Icon = BitmapFrame.Create(new Uri("pack://application:,,,/icon.ico"));
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Content = scroll;
        c.Changed += Draw;
        Closing += (_, e) => { if (!ReallyClose) { e.Cancel = true; Hide(); } };
        Draw();
    }

    public void Draw() => scroll.Content = Page();

    FrameworkElement Page()
    {
        var p = new StackPanel { Margin = new Thickness(18) };
        var s = c.State;
        p.Children.Add(Words(c.Name ?? "BudDeck", 22, Ink, true));
        p.Children.Add(Words(Status(), 13, Muted));
        if (s.Phase == Phase.Ready && c.Remote is { } r) Controls(p, s, r);
        else if (s.Phase == Phase.Ready) Controls(p, s, null);
        else if (c.Connected && s.Phase == Phase.Off) p.Children.Add(Gap(Push("Try again", true, c.Reconnect), 12));

        var more = Card("Settings");
        more.Children.Add(Switch("Low latency in games", c.Settings.GameAuto, v => { c.Settings.GameAuto = v; c.Settings.Save(); Draw(); }));
        if (c.Settings.GameAuto && c.Front is { } app)
        {
            bool on = c.Settings.Games.Contains(app);
            more.Children.Add(Gap(Push(on ? $"{app} counts as a game" : $"Count {app} as a game", on, () =>
            { if (!c.Settings.Games.Remove(app)) c.Settings.Games.Add(app); c.Settings.Save(); Draw(); }), 6));
        }
        more.Children.Add(Switch("Start with Windows", Settings.StartWithWindows, v => { Settings.StartWithWindows = v; Draw(); }));
        Add(p, more);
        p.Children.Add(Gap(Push("Privacy Policy", false, () => Process.Start(new ProcessStartInfo(Privacy) { UseShellExecute = true })), 12));
        return p;
    }

    string Status() => c.State.Message ?? (c.Name is null ? "Pair your headphones in Windows Bluetooth settings. Full controls work with Redmi Buds 6 Play, JBL Tune 770NC, and Nothing and CMF buds." : c.State.Phase switch
    {
        Phase.Ready => "Connected" + (c.State.Firmware is { } f ? $", firmware {f}" : ""),
        Phase.Connecting => "Connecting to the controls",
        _ => "Not connected to this PC",
    });

    void Controls(StackPanel p, BudsState s, Remote? r)
    {
        bool jbl = c.Model == Model.Jbl;
        var tiles = jbl || s.Nothing?.Single == true ? new[] { Tile("Battery", s.Left) } : new[] { Tile("Left", s.Left), Tile("Case", s.Case), Tile("Right", s.Right) };
        p.Children.Add(Gap(Grid(tiles, tiles.Length), 14));

        if (s.Nothing is { } nm) { NothingControls(p, s, r, nm); return; }
        var latency = Card(null);
        latency.Children.Add(Switch("Low latency", s.LowLatency == true, v => r?.SetLowLatency(v)));
        Add(p, latency);

        if (jbl)
        {
            var noise = Card("Noise control");
            noise.Children.Add(Grid(Enum.GetValues<Noise>().Select(n => Push(Known.Name(n), s.Noise == n, () => r?.SetNoise(n))), 2));
            Add(p, noise);
            var set = Card("Headphone settings");
            Choice(set, s, r, Extra.Voice, "Hear yourself in calls", (0, "Off"), (1, "Low"), (2, "Mid"), (3, "High"));
            Choice(set, s, r, Extra.AutoOff, "Switch off by itself", (0, "Never"), (30, "30 min"), (60, "1 hour"), (120, "2 hours"));
            Choice(set, s, r, Extra.Limit, "Volume limit", (0, "Off"), (1, "On"));
            Choice(set, s, r, Extra.Prompts, "Prompts", (1, "Voice"), (0, "Tones"));
            set.Children.Add(Gap(Push("Turn headphones off", false, () => r?.PowerOff()), 10));
            Add(p, set);
            return;
        }

        var eq = Card("Buds EQ");
        eq.Children.Add(Grid(Known.Eq.Select(e => Push(e.Name, s.Eq == e.Id, () => r?.SetEq(e.Id))), 3));
        Add(p, eq);

        var taps = Card("Taps");
        bool one = Known.IsOneBud(s.Gestures);
        taps.Children.Add(Push(one ? "Bring back my old taps" : "Turn on one-bud mode", !one, c.ToggleOneBud));
        taps.Children.Add(Words("One-bud mode: either bud can do everything. Keep both out of the case while you change it.", 12, Muted));
        foreach (var g in Known.Gestures)
        {
            (int Left, int Right)? now = s.Gestures.TryGetValue(g.Id, out var v) ? v : null;
            taps.Children.Add(Gap(Words(g.Name, 13, Muted), 8));
            taps.Children.Add(Grid(new[]
            {
                Menu($"Left: {Known.Action(now?.Left)}", g.Actions, a => r?.SetGesture(g.Id, a, null)),
                Menu($"Right: {Known.Action(now?.Right)}", g.Actions, a => r?.SetGesture(g.Id, null, a)),
            }, 2));
        }
        Add(p, taps);

        var find = Card("Find my buds");
        if (!findOpen) find.Children.Add(Push("Play a sound", false, () => { findOpen = true; Draw(); }));
        else
        {
            find.Children.Add(Words("Take the buds out of your ears first. The sound is loud enough to hurt.", 13, Warn));
            find.Children.Add(Gap(Grid(new[] { Push("Left", false, () => r?.Find(1, true)), Push("Right", false, () => r?.Find(2, true)), Push("Stop", false, () => { r?.Find(3, false); findOpen = false; Draw(); }) }, 3), 8));
        }
        Add(p, find);
    }

    /// <summary>Nothing and CMF: only the controls this model has.</summary>
    void NothingControls(StackPanel p, BudsState s, Remote? r, NothingModel m)
    {
        int? Val(string k) => s.Values.TryGetValue(k, out var v) ? v : null;
        if (m.HasNoise)
        {
            var noise = Card("Noise control");
            int? now = Val("noise");
            bool anc = now != null && m.Levels.Any(l => l.Code == now);
            var modes = new List<FrameworkElement>();
            if (m.NoiseOff is int off) modes.Add(Push("Off", now == off, () => r?.SetValue("noise", off)));
            if (m.NoiseClear is int clear) modes.Add(Push("Transparency", now == clear, () => r?.SetValue("noise", clear)));
            if (m.AncCode is int a) modes.Add(Push("Noise cancelling", anc, () => r?.SetValue("noise", a)));
            noise.Children.Add(Grid(modes, modes.Count));
            if (anc && m.Levels.Count > 1)
                noise.Children.Add(Gap(Grid(m.Levels.Select(l => Push(Nothing.Label(l.Key), now == l.Code, () => r?.SetValue("noise", l.Code))), m.Levels.Count), 8));
            Add(p, noise);
        }
        var toggles = Card(null);
        if (m.Latency) toggles.Children.Add(Switch("Low latency", s.LowLatency == true, v => r?.SetLowLatency(v)));
        if (m.Spatial) toggles.Children.Add(Switch("Spatial audio", Val("spatial") == 1, v => r?.SetValue("spatial", v ? 1 : 0)));
        if (m.Dual) toggles.Children.Add(Switch("Dual connection", Val("dual") == 1, v => r?.SetValue("dual", v ? 1 : 0)));
        if (m.InEar) toggles.Children.Add(Switch("In-ear detection", Val("inEar") == 1, v => r?.SetValue("inEar", v ? 1 : 0)));
        if (toggles.Children.Count > 0) Add(p, toggles);
        if (m.Presets.Count > 0 || m.Bass > 0)
        {
            var eq = Card("Sound in the buds");
            if (m.Presets.Count > 0) eq.Children.Add(Grid(m.Presets.Select(x => Push(Nothing.Label(x.Key), s.Eq == x.Code, () => r?.SetEq(x.Code))), 3));
            if (m.Bass > 0)
            {
                eq.Children.Add(Gap(Switch("Bass enhancement", Val("bass") == 1, v => r?.SetValue("bass", v ? 1 : 0)), 8));
                if (Val("bass") == 1) eq.Children.Add(Grid(Enumerable.Range(1, m.Bass).Select(i => Push($"{i}", Val("bassLevel") == i, () => r?.SetValue("bassLevel", i))), m.Bass));
            }
            Add(p, eq);
        }
        if (m.Slots.Count > 0)
        {
            var taps = Card("Gestures");
            foreach (var g in m.Slots.GroupBy(x => x.Gesture))
            {
                taps.Children.Add(Gap(Words(Nothing.Label(g.Key), 13, Muted), 8));
                taps.Children.Add(Grid(g.Select(slot =>
                {
                    int? v = Val(slot.Key);
                    var label = slot.Actions.FirstOrDefault(x => v != null && x.Codes.Contains(v.Value))?.Label ?? "Unknown";
                    Button b = null!;
                    b = Push($"{char.ToUpperInvariant(slot.Side[0])}{slot.Side[1..]}: {label}", false, () =>
                    {
                        var menu = new ContextMenu { PlacementTarget = b, Placement = PlacementMode.Bottom };
                        foreach (var x in slot.Actions) { var i = new MenuItem { Header = x.Label }; i.Click += (_, _) => r?.SetValue(slot.Key, x.Codes[0]); menu.Items.Add(i); }
                        menu.IsOpen = true;
                    });
                    return (FrameworkElement)b;
                }), 2));
            }
            Add(p, taps);
        }
        if (m.Ring)
        {
            var find = Card("Find my buds");
            if (!findOpen) find.Children.Add(Push("Play a sound", false, () => { findOpen = true; Draw(); }));
            else
            {
                find.Children.Add(Words("Take the buds out of your ears first. The sound is loud enough to hurt.", 13, Warn));
                find.Children.Add(Gap(Grid(new[] { Push("Left", false, () => r?.Find(1, true)), Push("Right", false, () => r?.Find(2, true)), Push("Stop", false, () => { r?.Find(3, false); findOpen = false; Draw(); }) }, 3), 8));
            }
            Add(p, find);
        }
    }

    // Building blocks

    static TextBlock Words(string text, double size, Brush color, bool bold = false) =>
        new() { Text = text, FontSize = size, Foreground = color, FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal, TextWrapping = TextWrapping.Wrap };
    static FrameworkElement Gap(FrameworkElement e, double top) { e.Margin = new Thickness(e.Margin.Left, top, e.Margin.Right, e.Margin.Bottom); return e; }

    static StackPanel Card(string? title)
    {
        var s = new StackPanel();
        if (title is not null) { var t = Words(title, 16, Ink, true); t.Margin = new Thickness(0, 0, 0, 8); s.Children.Add(t); }
        return s;
    }
    static void Add(StackPanel page, StackPanel card) =>
        page.Children.Add(new Border { Background = CardBg, CornerRadius = new CornerRadius(16), Padding = new Thickness(16, 14, 16, 14), Margin = new Thickness(0, 12, 0, 0), Child = card });

    static FrameworkElement Grid(IEnumerable<FrameworkElement> items, int columns)
    {
        var g = new UniformGrid { Columns = columns, Margin = new Thickness(-3) };
        foreach (var i in items) { i.Margin = new Thickness(3); g.Children.Add(i); }
        return g;
    }

    static readonly ControlTemplate Rounded = MakeTemplate();
    static ControlTemplate MakeTemplate()
    {
        var border = new FrameworkElementFactory(typeof(Border), "b");
        border.SetValue(Border.CornerRadiusProperty, new CornerRadius(10));
        border.SetValue(Border.BorderThicknessProperty, new Thickness(2));
        border.SetValue(Border.BorderBrushProperty, Brushes.Transparent);
        border.SetBinding(Border.BackgroundProperty, new Binding("Background") { RelativeSource = RelativeSource.TemplatedParent });
        var text = new FrameworkElementFactory(typeof(ContentPresenter));
        text.SetValue(HorizontalAlignmentProperty, HorizontalAlignment.Center);
        text.SetValue(VerticalAlignmentProperty, VerticalAlignment.Center);
        text.SetValue(MarginProperty, new Thickness(8, 7, 8, 7));
        border.AppendChild(text);
        var t = new ControlTemplate(typeof(Button)) { VisualTree = border };
        var hover = new Trigger { Property = IsMouseOverProperty, Value = true };
        hover.Setters.Add(new Setter(OpacityProperty, 0.85, "b"));
        var focus = new Trigger { Property = IsKeyboardFocusedProperty, Value = true };
        focus.Setters.Add(new Setter(Border.BorderBrushProperty, Ink, "b"));
        t.Triggers.Add(hover); t.Triggers.Add(focus);
        return t;
    }
    static Button Push(string text, bool on, Action go)
    {
        var words = Words(text, 13, on ? OnAccent : Ink, true);
        words.TextAlignment = TextAlignment.Center;
        var b = new Button { Content = words, Background = on ? Accent : Raised, Template = Rounded, MinHeight = 38, Cursor = Cursors.Hand };
        AutomationProperties.SetName(b, text);
        AutomationProperties.SetItemStatus(b, on ? "Selected" : "");
        b.Click += (_, _) => go();
        return b;
    }
    static Button Menu(string text, IEnumerable<int> actions, Action<int> pick)
    {
        Button b = null!;
        b = Push(text, false, () =>
        {
            var m = new ContextMenu { PlacementTarget = b, Placement = PlacementMode.Bottom };
            foreach (var a in actions) { var i = new MenuItem { Header = Known.Action(a) }; i.Click += (_, _) => pick(a); m.Items.Add(i); }
            m.IsOpen = true;
        });
        return b;
    }
    static FrameworkElement Switch(string text, bool on, Action<bool> change)
    {
        var row = new DockPanel { Margin = new Thickness(0, 3, 0, 3) };
        var b = Push(on ? "On" : "Off", on, () => change(!on));
        b.Width = 64; b.MinHeight = 34;
        AutomationProperties.SetName(b, $"{text}, {(on ? "on" : "off")}");
        DockPanel.SetDock(b, Dock.Right);
        row.Children.Add(b);
        var t = Words(text, 14, Ink); t.VerticalAlignment = VerticalAlignment.Center;
        row.Children.Add(t);
        return row;
    }
    static void Choice(StackPanel card, BudsState s, Remote? r, Extra e, string title, params (int Value, string Name)[] options)
    {
        if (!s.Extras.TryGetValue(e, out var now)) return; // the headphones did not report it
        card.Children.Add(Gap(Words(title, 13, Muted), 6));
        card.Children.Add(Gap(Grid(options.Select(o => Push(o.Name, o.Value == now, () => r?.SetExtra(e, o.Value))), options.Length), 4));
    }

    static FrameworkElement Tile(string name, Battery? b)
    {
        bool low = b is { Charging: false, Percent: <= 20 };
        var fill = new System.Windows.Controls.Grid { Height = 6 };
        double pct = b?.Percent ?? 0;
        fill.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(pct, GridUnitType.Star) });
        fill.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(100 - pct, GridUnitType.Star) });
        if (pct > 0) fill.Children.Add(new Border { Background = low ? Warn : Accent, CornerRadius = new CornerRadius(3) });
        var s = new StackPanel();
        s.Children.Add(Words(b is null ? "--" : $"{b.Percent}%", 22, Ink, true));
        s.Children.Add(Gap(new Border { Background = Raised, CornerRadius = new CornerRadius(3), Child = fill }, 6));
        s.Children.Add(Gap(Words(b?.Charging == true ? $"{name}, charging" : name, 12, Muted), 6));
        return new Border { Background = CardBg, CornerRadius = new CornerRadius(14), Padding = new Thickness(12), Child = s };
    }

    /// <summary>Saves a picture of the page, for checking the design without headphones.</summary>
    public void SavePicture(string path)
    {
        var page = Page();
        var root = new Border { Background = Bg, Width = 384, Child = page };
        TextElementDefaults(root);
        root.Measure(new Size(384, double.PositiveInfinity));
        root.Arrange(new Rect(root.DesiredSize));
        root.UpdateLayout();
        var image = new RenderTargetBitmap((int)(root.ActualWidth * 1.5), (int)(root.ActualHeight * 1.5), 144, 144, PixelFormats.Pbgra32);
        image.Render(root);
        var png = new PngBitmapEncoder();
        png.Frames.Add(BitmapFrame.Create(image));
        using var f = System.IO.File.Create(path);
        png.Save(f);
    }
    static void TextElementDefaults(DependencyObject d) => System.Windows.Documents.TextElement.SetFontFamily(d, new FontFamily("Segoe UI"));
}
