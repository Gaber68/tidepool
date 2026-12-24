// Tidepool's own window: runs server.js without a black window, shows the panel, and adds the song and buttons you see when you hover its taskbar icon.
// server.js compiles this with the C# compiler that comes with Windows, which only knows C# 5.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;
using Microsoft.Win32;

public class TidepoolWindow : Form
{
    static readonly string[] Actions = { "previous", "toggle", "next", "quieter", "louder" };
    static readonly string[] Tips = { "Previous", "Play", "Next", "Quieter", "Louder" };

    const string Url = "http://127.0.0.1:8788/"; // PANEL_PORT in server.js

    readonly string music;
    readonly WebView2 web = new WebView2();
    readonly uint taskbarReady = RegisterWindowMessage("TaskbarButtonCreated");
    readonly Dictionary<string, IntPtr> icons = new Dictionary<string, IntPtr>();
    ITaskbarList3 taskbar;
    Image cover;
    string title = "Tidepool", artist = "Nothing playing";
    bool playing, glass = true;
    Color color = Color.White;
    int volume = 100;
    Process server;

    [STAThread]
    static void Main(string[] args)
    {
        SetProcessDpiAwarenessContext(new IntPtr(-4));
        bool first;
        using (new Mutex(true, "Tidepool " + Url.GetHashCode(), out first))
        {
            if (!first)
            {
                var open = FindOpen(Url);
                if (open != IntPtr.Zero) { ShowWindow(open, 9); SetForegroundWindow(open); }
                return;
            }
            Application.EnableVisualStyles();
            Application.Run(new TidepoolWindow(args.Length > 0 ? args[0] : null));
        }
    }

    /** [music] is the folder with songs, or null for the Music folder. */
    TidepoolWindow(string music)
    {
        this.music = music;
        Text = "Tidepool";
        BackColor = Color.Black;
        Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
        StartPosition = FormStartPosition.CenterScreen;
        float scale = CreateGraphics().DpiX / 96;
        var room = Screen.PrimaryScreen.WorkingArea;
        Size = new Size(Math.Min((int)(1320 * scale), room.Width), Math.Min((int)(860 * scale), room.Height));
        MinimumSize = new Size(Math.Min((int)(760 * scale), room.Width), Math.Min((int)(560 * scale), room.Height));
        web.Dock = DockStyle.Fill;
        web.DefaultBackgroundColor = Color.Black;
        Controls.Add(web);
        Load += delegate { OpenPanel(); };
    }

    /** Starts server.js and waits until it is ready. Returns what went wrong, or null. */
    async Task<string> StartServer()
    {
        var ready = new TaskCompletionSource<bool>();
        var said = new StringBuilder();
        server = new Process { EnableRaisingEvents = true };
        server.StartInfo = new ProcessStartInfo("node", "server.js --serve" + (music == null ? "" : " \"" + music.TrimEnd('\\') + "\""))
        {
            WorkingDirectory = Path.GetFullPath(Path.Combine(Application.StartupPath, "..")),
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true, // the server stops when this closes, so it never outlives this window
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardErrorEncoding = Encoding.UTF8,
        };
        server.OutputDataReceived += (s, e) => { if (e.Data == "ready") ready.TrySetResult(true); };
        server.ErrorDataReceived += (s, e) => { lock (said) if (said.Length < 1000) said.AppendLine(e.Data); };
        server.Exited += delegate { ready.TrySetResult(false); };
        try { server.Start(); }
        catch (System.ComponentModel.Win32Exception) { server = null; return "Tidepool needs Node.js. Install it from https://nodejs.org and open Tidepool again."; }
        server.BeginOutputReadLine();
        server.BeginErrorReadLine();
        if (await ready.Task) return null;
        server.WaitForExit();
        if (server.ExitCode == 3) return null; // already running somewhere else, so show that one
        lock (said) return "Tidepool could not start.\n\n" + said;
    }

    async void OpenPanel()
    {
        var problem = await StartServer();
        if (problem != null)
        {
            MessageBox.Show(this, problem, "Tidepool", MessageBoxButtons.OK, MessageBoxIcon.Warning);
            Close();
            return;
        }
        try
        {
            // Lets the taskbar's Play button start music before anything in the window was clicked.
            var options = new CoreWebView2EnvironmentOptions("--autoplay-policy=no-user-gesture-required");
            options.EnableTrackingPrevention = false; // it only ever shows this one local page
            var folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Tidepool");
            await web.EnsureCoreWebView2Async(await CoreWebView2Environment.CreateAsync(null, folder, options));
        }
        catch (Exception)
        {
            // No WebView2 on this PC: use the normal browser. The message keeps the server running.
            Process.Start(Url);
            MessageBox.Show(this, "Tidepool is open in your browser. Click OK when you want to stop it.", "Tidepool");
            Close();
            return;
        }
        var core = web.CoreWebView2;
        core.Settings.AreDevToolsEnabled = false;
        core.Settings.AreBrowserAcceleratorKeysEnabled = false;
        core.Settings.IsStatusBarEnabled = false;
        core.NavigationStarting += (s, e) => e.Cancel = !e.Uri.StartsWith(Url, StringComparison.Ordinal);
        core.NewWindowRequested += (s, e) => e.Handled = true;
        core.WebMessageReceived += (s, e) => Update(new JavaScriptSerializer { MaxJsonLength = 1000000 }.Deserialize<Dictionary<string, object>>(e.WebMessageAsJson));
        core.Navigate(Url);
    }

    void Update(Dictionary<string, object> now)
    {
        if (now.ContainsKey("cover"))
        {
            if (cover != null) cover.Dispose();
            var data = (string)now["cover"];
            cover = data == "" ? null : Image.FromStream(new MemoryStream(Convert.FromBase64String(data.Substring(data.IndexOf(',') + 1))));
        }
        else
        {
            title = (string)now["title"];
            artist = (string)now["artist"];
            playing = (bool)now["playing"];
            volume = Convert.ToInt32(now["volume"]);
            glass = (bool)now["glass"];
            color = ColorTranslator.FromHtml((string)now["color"]);
            Text = playing ? title + " - " + artist : "Tidepool";
            Buttons(false);
        }
        DwmInvalidateIconicBitmaps(Handle);
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        SetProp(Handle, Url, new IntPtr(1));
        // Dark title bar, our own picture in the taskbar, and no see-through preview of the whole window.
        foreach (var setting in new[] { 20, 7, 10, 11 })
        {
            int on = 1;
            DwmSetWindowAttribute(Handle, setting, ref on, 4);
        }
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        if (web.CoreWebView2 == null) return;
        // While minimized nothing is drawn and memory is handed back. The music goes on.
        bool hidden = WindowState == FormWindowState.Minimized;
        if (web.Visible != hidden) return;
        web.Visible = !hidden;
        web.CoreWebView2.MemoryUsageTargetLevel = hidden ? CoreWebView2MemoryUsageTargetLevel.Low : CoreWebView2MemoryUsageTargetLevel.Normal;
    }

    protected override void WndProc(ref Message m)
    {
        if (m.Msg == taskbarReady)
        {
            taskbar = (ITaskbarList3)new TaskbarList();
            taskbar.HrInit();
            Buttons(true);
        }
        else if (m.Msg == 0x0111 && ((long)m.WParam >> 16 & 0xffff) == 0x1800) // a taskbar button was clicked
        {
            int i = (int)((long)m.WParam & 0xffff);
            if (web.CoreWebView2 != null && i < Actions.Length) web.CoreWebView2.PostWebMessageAsString(Actions[i]);
            return;
        }
        else if (m.Msg == 0x0323) // the taskbar asks for the picture
        {
            int width = (int)((long)m.LParam >> 16 & 0xffff), height = (int)((long)m.LParam & 0xffff);
            using (var picture = glass ? DrawGlass(width, height, cover, title, artist, volume, playing, color) : Draw(width, height, cover, title, artist, volume))
            {
                var bitmap = picture.GetHbitmap(Color.Black);
                DwmSetIconicThumbnail(Handle, bitmap, 0);
                DeleteObject(bitmap);
            }
            return;
        }
        base.WndProc(ref m);
    }

    // ---- What you see when you hover the taskbar icon ----

    static Bitmap Draw(int width, int height, Image cover, string title, string artist, int volume)
    {
        height = Math.Min(height, width / 2);
        var picture = new Bitmap(width, height);
        using (var g = Graphics.FromImage(picture))
        using (var big = new Font("Segoe UI", height * 0.13f, FontStyle.Bold, GraphicsUnit.Pixel))
        using (var small = new Font("Segoe UI", height * 0.105f, GraphicsUnit.Pixel))
        using (var grey = new SolidBrush(Color.FromArgb(173, 173, 173)))
        using (var dark = new SolidBrush(Color.FromArgb(70, 70, 70)))
        using (var fit = new StringFormat { Trimming = StringTrimming.EllipsisCharacter, FormatFlags = StringFormatFlags.LineLimit })
        {
            g.Clear(Color.FromArgb(18, 18, 18));
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.InterpolationMode = InterpolationMode.HighQualityBicubic;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.AntiAlias;
            float gap = height * 0.1f, side = height * 0.56f, left = gap * 2 + side, room = width - left - gap;
            if (cover != null) g.DrawImage(cover, gap, gap, side, side);
            else
            {
                g.FillRectangle(dark, gap, gap, side, side);
                for (int i = 1; i < 4; i++) g.DrawEllipse(Pens.White, gap + side / 2 - side * i / 8, gap + side / 2 - side * i / 8, side * i / 4, side * i / 4);
            }
            g.DrawString(title, big, Brushes.White, new RectangleF(left, gap, room, big.Height * 2.1f), fit);
            g.DrawString(artist, small, grey, new RectangleF(left, gap + side - small.Height * 1.1f, room, small.Height * 1.1f), fit);
            float line = height * 0.83f, end = height * 0.55f;
            g.FillRectangle(dark, gap, line, width - gap * 2 - end, height * 0.035f);
            g.FillRectangle(Brushes.White, gap, line, (width - gap * 2 - end) * volume / 100, height * 0.035f);
            g.DrawString(volume == 0 ? "Muted" : volume + "%", small, grey, width - gap - end * 0.9f, line - small.Height * 0.42f);
        }
        return picture;
    }

    /** The liquid version. Everything is drawn from scratch each time, so nothing stays in memory. */
    static Bitmap DrawGlass(int width, int height, Image cover, string title, string artist, int volume, bool playing, Color color)
    {
        height = Math.Min(height, width * 3 / 4);
        var picture = new Bitmap(width, height);
        float w = width, h = height, pad = h * 0.05f, bar = h * 0.075f;
        var card = new RectangleF(pad, pad, w - pad * 2, h * 0.79f);
        var art = RectangleF.Inflate(card, -pad, -pad);
        art.Height = h * 0.43f;
        float text = art.Bottom + h * 0.03f, wave = w * 0.27f, room = art.Width - (playing ? wave : 0);
        using (var g = Graphics.FromImage(picture))
        using (var big = new Font("Segoe UI Semibold", h * 0.115f, GraphicsUnit.Pixel))
        using (var small = new Font("Segoe UI", h * 0.09f, GraphicsUnit.Pixel))
        using (var grey = new SolidBrush(Color.FromArgb(190, 196, 202)))
        using (var fit = new StringFormat(StringFormatFlags.NoWrap) { Trimming = StringTrimming.EllipsisCharacter })
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.InterpolationMode = InterpolationMode.HighQualityBicubic;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.AntiAlias;
            using (var back = new LinearGradientBrush(new RectangleF(-1, -1, w + 2, h + 2), Mix(Color.FromArgb(46, 50, 56), color, 0.10f), Color.FromArgb(16, 18, 21), 65f)) g.FillRectangle(back, 0, 0, w, h);
            Glass(g, card, h * 0.09f, 26);

            using (var shape = Round(art, h * 0.06f))
            using (var liquid = Liquid((int)art.Width + 1, (int)art.Height + 1, color, title.Length))
            {
                g.SetClip(shape);
                g.DrawImage(liquid, art.X, art.Y);
                g.ResetClip();
            }
            // Bubbles: place across, place down, size.
            foreach (var b in new[] { new[] { .30f, .34f, .05f }, new[] { .44f, .70f, .08f }, new[] { .70f, .22f, .065f }, new[] { .79f, .55f, .035f }, new[] { .92f, .38f, .05f }, new[] { .58f, .16f, .03f } })
                Bubble(g, art.X + art.Width * b[0], art.Y + art.Height * b[1], h * b[2]);
            if (cover != null)
            {
                float side = art.Height - pad * 1.4f;
                var box = new RectangleF(art.X + pad * 0.7f, art.Y + pad * 0.7f, side, side);
                using (var shape = Round(box, h * 0.045f))
                {
                    g.SetClip(shape);
                    g.DrawImage(cover, box);
                    g.ResetClip();
                    using (var edge = new Pen(Color.FromArgb(150, 255, 255, 255), 1)) g.DrawPath(edge, shape);
                }
            }

            g.DrawString(title, big, Brushes.White, new RectangleF(art.X, text, room, big.Height), fit);
            g.DrawString(artist, small, grey, new RectangleF(art.X, text + big.Height * 0.86f, room, small.Height), fit);
            if (playing) Sound(g, art.Right - wave, text + h * 0.12f, wave, h * 0.09f, color);

            float top = card.Bottom + h * 0.045f, length = w - pad * 2 - h * 0.30f;
            var track = new RectangleF(pad, top, length, bar);
            Glass(g, track, bar / 2, 40);
            if (volume > 0)
            {
                var full = new RectangleF(pad + 1, top + 1, Math.Max(bar - 2, (length - 2) * volume / 100), bar - 2);
                using (var shape = Round(full, full.Height / 2))
                using (var light = new LinearGradientBrush(RectangleF.Inflate(full, 1, 1), Color.FromArgb(110, Mix(color, Color.White, 0.3f)), Mix(color, Color.White, 0.75f), 0f)) g.FillPath(light, shape);
                Bubble(g, full.Right - bar * 0.4f, top - bar * 0.1f, bar * 0.7f);
            }
            using (var right = new StringFormat { Alignment = StringAlignment.Far })
                g.DrawString(volume == 0 ? "Muted" : volume + "%", small, grey, new RectangleF(pad, top + bar / 2 - small.Height / 2f, w - pad * 2, small.Height + 2), right);
        }
        return picture;
    }

    /** Dark liquid metal: bends a simple stripe pattern a few times, then lights its ridges. */
    static Bitmap Liquid(int width, int height, Color color, int seed)
    {
        var picture = new Bitmap(width, height);
        var pixels = new int[width * height];
        for (int py = 0; py < height; py++)
            for (int px = 0; px < width; px++)
            {
                double u = (double)px / height * 1.5 + seed * 0.7, v = (double)py / height * 1.7;
                double x = u, y = v;
                for (int i = 1; i < 5; i++)
                {
                    x += 0.62 / i * Math.Sin(i * 1.5 * y + i * 0.9 + seed);
                    y += 0.58 / i * Math.Cos(i * 1.25 * x + i * 1.7);
                }
                double fold = 0.5 + 0.5 * Math.Sin(2.3 * y + 1.1 * x);
                double light = 0.06 + 0.34 * fold * fold + 0.42 * Math.Pow(fold, 26) + 0.30 * Math.Pow(0.5 + 0.5 * Math.Sin(6.5 * y - 1.6 * x), 18) + 0.10 * Math.Sin(9 * y + 3 * x) * fold;
                light = Math.Max(0.03, light * (1.05 - 0.5 * Math.Abs((double)py / height - 0.5)));
                var tint = Mix(color, Color.White, (float)Math.Min(1, 0.25 + light * 0.7));
                light = Math.Min(1, light);
                pixels[py * width + px] = Color.FromArgb((int)(tint.R * light), (int)(tint.G * light), (int)(tint.B * light)).ToArgb();
            }
        var data = picture.LockBits(new Rectangle(0, 0, width, height), System.Drawing.Imaging.ImageLockMode.WriteOnly, System.Drawing.Imaging.PixelFormat.Format32bppArgb);
        Marshal.Copy(pixels, 0, data.Scan0, pixels.Length);
        picture.UnlockBits(data);
        return picture;
    }

    static Color Mix(Color a, Color b, float part)
    {
        return Color.FromArgb((int)(a.R + (b.R - a.R) * part), (int)(a.G + (b.G - a.G) * part), (int)(a.B + (b.B - a.B) * part));
    }

    static GraphicsPath Round(RectangleF box, float radius)
    {
        var path = new GraphicsPath();
        float d = Math.Min(radius * 2, Math.Min(box.Width, box.Height));
        path.AddArc(box.X, box.Y, d, d, 180, 90);
        path.AddArc(box.Right - d, box.Y, d, d, 270, 90);
        path.AddArc(box.Right - d, box.Bottom - d, d, d, 0, 90);
        path.AddArc(box.X, box.Bottom - d, d, d, 90, 90);
        path.CloseFigure();
        return path;
    }

    /** A see-through pane with a bright edge. */
    static void Glass(Graphics g, RectangleF box, float radius, int milk)
    {
        var around = RectangleF.Inflate(box, 1, 1);
        using (var shape = Round(box, radius))
        using (var fill = new LinearGradientBrush(around, Color.FromArgb(milk + 18, 255, 255, 255), Color.FromArgb(milk / 3, 255, 255, 255), 90f))
        using (var light = new LinearGradientBrush(around, Color.FromArgb(220, 255, 255, 255), Color.FromArgb(60, 255, 255, 255), 50f) { Blend = new Blend { Positions = new[] { 0f, .3f, .55f, .8f, 1f }, Factors = new[] { 0f, .9f, .35f, 1f, .1f } } })
        using (var glow = new Pen(Color.FromArgb(28, 255, 255, 255), 3))
        using (var edge = new Pen(light, 1))
        {
            g.FillPath(fill, shape);
            g.DrawPath(glow, shape);
            g.DrawPath(edge, shape);
        }
    }

    static void Bubble(Graphics g, float x, float y, float size)
    {
        using (var fill = new SolidBrush(Color.FromArgb(40, 255, 255, 255)))
        using (var edge = new Pen(Color.FromArgb(170, 255, 255, 255), Math.Max(0.7f, size * 0.1f)))
        {
            g.FillEllipse(fill, x - size / 2, y - size / 2, size, size);
            g.DrawEllipse(edge, x - size / 2, y - size / 2, size, size);
            g.FillEllipse(Brushes.White, x - size * 0.28f, y - size * 0.3f, size * 0.24f, size * 0.24f);
        }
    }

    /** The little sound wave shown while a song plays. */
    static void Sound(Graphics g, float x, float y, float width, float tall, Color color)
    {
        for (int line = 0; line < 3; line++)
        {
            var points = new PointF[41];
            for (int i = 0; i < points.Length; i++)
            {
                double t = i / 40.0, rise = Math.Pow(Math.Sin(Math.PI * t), 3);
                points[i] = new PointF(x + (float)t * width, y + (float)(Math.Cos((t - 0.5) * (22 - line * 5)) * rise * tall * (1 - line * 0.3) * (line == 1 ? -1 : 1)));
            }
            using (var pen = new Pen(Color.FromArgb(230 - line * 75, Mix(color, Color.White, 0.6f)), 1.1f)) g.DrawCurve(pen, points);
        }
    }

    void Buttons(bool add)
    {
        if (taskbar == null) return;
        var buttons = new ThumbButton[Actions.Length];
        for (int i = 0; i < buttons.Length; i++)
        {
            buttons[i].Mask = 2 | 4 | 8;
            buttons[i].Id = (uint)i;
            buttons[i].Icon = Shape(i == 1 && playing ? "pause" : Actions[i]);
            buttons[i].Tip = i == 1 && playing ? "Pause" : Tips[i];
        }
        if (add) taskbar.ThumbBarAddButtons(Handle, (uint)buttons.Length, buttons);
        else taskbar.ThumbBarUpdateButtons(Handle, (uint)buttons.Length, buttons);
    }

    IntPtr Shape(string name)
    {
        if (icons.ContainsKey(name)) return icons[name];
        // White on a dark taskbar, black on a light one.
        var light = Registry.GetValue(@"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize", "SystemUsesLightTheme", 0);
        int size = SystemInformation.SmallIconSize.Width;
        using (var picture = new Bitmap(size, size))
        using (var g = Graphics.FromImage(picture))
        using (var brush = new SolidBrush(1.Equals(light) ? Color.Black : Color.White))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.ScaleTransform(size / 16f, size / 16f);
            switch (name)
            {
                case "previous": g.FillRectangle(brush, 2, 3, 2, 10); g.FillPolygon(brush, Points(14, 3, 14, 13, 5, 8)); break;
                case "next": g.FillRectangle(brush, 12, 3, 2, 10); g.FillPolygon(brush, Points(2, 3, 2, 13, 11, 8)); break;
                case "toggle": g.FillPolygon(brush, Points(4, 2, 4, 14, 14, 8)); break;
                case "pause": g.FillRectangle(brush, 3, 2, 4, 12); g.FillRectangle(brush, 9, 2, 4, 12); break;
                default:
                    g.FillPolygon(brush, Points(0, 6, 3, 6, 7, 2, 7, 14, 3, 10, 0, 10));
                    if (name != "louder") { g.FillRectangle(brush, 9, 7, 6, 2); break; }
                    using (var wave = new Pen(brush, 1.5f))
                    {
                        g.DrawArc(wave, 5, 5, 6, 6, -55, 110);
                        g.DrawArc(wave, 3.5f, 2, 12, 12, -55, 110);
                    }
                    break;
            }
            return icons[name] = picture.GetHicon();
        }
    }

    static PointF[] Points(params float[] xy)
    {
        var points = new PointF[xy.Length / 2];
        for (int i = 0; i < points.Length; i++) points[i] = new PointF(xy[i * 2], xy[i * 2 + 1]);
        return points;
    }

    // ---- Windows ----

    /** Finds the open window that OnHandleCreated marked with this address. */
    static IntPtr FindOpen(string mark)
    {
        var found = IntPtr.Zero;
        EnumWindows((window, x) => { if (GetProp(window, mark) != IntPtr.Zero) found = window; return found == IntPtr.Zero; }, IntPtr.Zero);
        return found;
    }

    delegate bool Visit(IntPtr window, IntPtr x);
    [DllImport("user32.dll")] static extern bool EnumWindows(Visit visit, IntPtr x);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern bool SetProp(IntPtr window, string name, IntPtr value);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr GetProp(IntPtr window, string name);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr window, int how);
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr window);
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern uint RegisterWindowMessage(string name);
    [DllImport("gdi32.dll")] static extern bool DeleteObject(IntPtr bitmap);
    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr window, int setting, ref int value, int size);
    [DllImport("dwmapi.dll")] static extern int DwmSetIconicThumbnail(IntPtr window, IntPtr bitmap, int flags);
    [DllImport("dwmapi.dll")] static extern int DwmInvalidateIconicBitmaps(IntPtr window);

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    struct ThumbButton
    {
        public uint Mask, Id, Image;
        public IntPtr Icon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 260)] public string Tip;
        public uint Flags;
    }

    [ComImport, Guid("56FDF344-FD6D-11d0-958A-006097C9A090")] class TaskbarList { }

    // The order matters: it has to match Windows' own list of functions.
    [ComImport, Guid("ea1afb91-9e28-4b86-90e9-9e9f8a5eefaf"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface ITaskbarList3
    {
        void HrInit();
        void AddTab(IntPtr w); void DeleteTab(IntPtr w); void ActivateTab(IntPtr w); void SetActiveAlt(IntPtr w);
        void MarkFullscreenWindow(IntPtr w, bool on);
        void SetProgressValue(IntPtr w, ulong done, ulong total); void SetProgressState(IntPtr w, int state);
        void RegisterTab(IntPtr tab, IntPtr w); void UnregisterTab(IntPtr tab); void SetTabOrder(IntPtr tab, IntPtr before); void SetTabActive(IntPtr tab, IntPtr w, uint x);
        void ThumbBarAddButtons(IntPtr w, uint count, [MarshalAs(UnmanagedType.LPArray)] ThumbButton[] buttons);
        void ThumbBarUpdateButtons(IntPtr w, uint count, [MarshalAs(UnmanagedType.LPArray)] ThumbButton[] buttons);
    }
}
