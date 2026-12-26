// Installer for Windows: puts the app into the user's programs folder (no administrator needed), adds it to the start menu and to
// "Installierte Apps". The same file is the uninstaller. Switches: /S = no window, /open = start the app
// afterwards (update out of the app), /uninstall, /data = with sign-in and offline music.
using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Win32;

static class Setup {
    const string KEY = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\FireFree";
    static readonly string Local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), Dir = Path.Combine(Local, "Programs", "Fire Free"), Exe = Path.Combine(Dir, "FireFree.exe"), Gone = Path.Combine(Dir, "Entfernen.exe"),
        Menu = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "Fire Free.lnk"), Desk = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "Fire Free.lnk");
    static string Version { get { return Assembly.GetExecutingAssembly().GetName().Version.ToString(3); } }

    [STAThread] static int Main(string[] a) {
        bool quiet = a.Contains("/S"), remove = a.Contains("/uninstall");
        Application.EnableVisualStyles();
        try {
            if (a.Contains("/moved")) { Uninstall(a.Contains("/data")); return 0; }
            if (remove && quiet) { Move(true, a.Contains("/data")); return 0; }
            if (quiet) { Close(); Install(File.Exists(Desk) || !File.Exists(Exe), x => { }); if (a.Contains("/open")) Open(); return 0; }
            Application.Run(new Window(remove));
            return 0;
        } catch (Exception e) {
            if (!quiet || a.Contains("/open")) MessageBox.Show(e.Message, "Fire Free", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

    [System.Runtime.InteropServices.DllImport("user32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)] static extern int RegisterWindowMessage(string name);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool PostMessage(IntPtr w, int message, IntPtr a, IntPtr b);

    /** The installed app locks its files while it runs. */
    static void Close() {
        foreach (var p in Process.GetProcessesByName("FireFree")) try {
            if (!string.Equals(p.MainModule.FileName, Exe, StringComparison.OrdinalIgnoreCase)) continue;
            PostMessage((IntPtr)0xFFFF, RegisterWindowMessage("FireFree.Quit"), IntPtr.Zero, IntPtr.Zero); // also ends one that sits beside the clock
            p.CloseMainWindow();
            if (!p.WaitForExit(5000)) throw new IOException("Fire Free läuft noch. Bitte schließe es und versuche es noch einmal.");
        } catch (InvalidOperationException) { /* just ended */ } catch (System.ComponentModel.Win32Exception) { /* another user's */ }
    }

    static void Open() { Process.Start(new ProcessStartInfo(Exe) {WorkingDirectory = Dir}); }

    static void Install(bool desk, Action<double> at) {
        Directory.CreateDirectory(Dir);
        string app = Path.Combine(Dir, "app");
        for (int i = 0; Directory.Exists(app); i++) try { Directory.Delete(app, true); } // no leftovers of an older version
            catch (Exception) { if (i == 20) throw; Thread.Sleep(500); } // the closing app still holds it for a moment
        using (var z = new ZipArchive(Assembly.GetExecutingAssembly().GetManifestResourceStream("app.zip")))
            for (int n = 0; n < z.Entries.Count; n++) {
                var e = z.Entries[n];
                at((n + 1.0) / (z.Entries.Count + 1));
                string name = e.FullName.Replace('\\', '/');
                if (!name.StartsWith("FireFree/") || name.EndsWith("/")) continue;
                string to = Path.GetFullPath(Path.Combine(Dir, name.Substring(9)));
                if (!to.StartsWith(Dir + "\\")) continue;
                Directory.CreateDirectory(Path.GetDirectoryName(to));
                e.ExtractToFile(to, true);
            }
        string me = Application.ExecutablePath;
        if (!string.Equals(me, Gone, StringComparison.OrdinalIgnoreCase)) File.Copy(me, Gone, true);
        Link(Menu);
        if (desk) Link(Desk);
        using (var k = Registry.CurrentUser.CreateSubKey(KEY)) {
            k.SetValue("DisplayName", "Fire Free");
            k.SetValue("DisplayVersion", Version);
            k.SetValue("Publisher", "Fire Free");
            k.SetValue("DisplayIcon", Exe);
            k.SetValue("InstallLocation", Dir);
            k.SetValue("UninstallString", "\"" + Gone + "\" /uninstall");
            k.SetValue("QuietUninstallString", "\"" + Gone + "\" /uninstall /S");
            k.SetValue("EstimatedSize", (int) (new DirectoryInfo(Dir).GetFiles("*", SearchOption.AllDirectories).Sum(f => f.Length) / 1024), RegistryValueKind.DWord);
            k.SetValue("NoModify", 1, RegistryValueKind.DWord);
            k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
        }
    }

    static void Link(string at) {
        dynamic sh = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell")), l = sh.CreateShortcut(at);
        l.TargetPath = Exe;
        l.WorkingDirectory = Dir;
        l.Description = "Filme, Serien und Musik von deinem Jellyfin-Server";
        l.Save();
    }

    /** A running file cannot delete itself: a copy in the temp folder does it. */
    static void Move(bool quiet, bool data) {
        string t = Path.Combine(Path.GetTempPath(), "FireFree-Entfernen.exe");
        File.Copy(Application.ExecutablePath, t, true);
        Process.Start(new ProcessStartInfo(t, "/moved" + (quiet ? " /S" : "") + (data ? " /data" : "")) {UseShellExecute = false, WorkingDirectory = Path.GetTempPath()});
    }

    static void Uninstall(bool data) {
        Thread.Sleep(800); // the first copy ends
        Close();
        if (Directory.Exists(Dir)) Directory.Delete(Dir, true);
        File.Delete(Menu);
        File.Delete(Desk);
        Registry.CurrentUser.DeleteSubKeyTree(KEY, false);
        string own = Path.Combine(Local, "FireFree"); // sign-in, settings, offline music
        if (data && Directory.Exists(own)) Directory.Delete(own, true);
    }

    // ------------------------------------------------------------------ the window: dark, without a frame, like the app
    static readonly Color Ink = Color.White, Soft = Color.FromArgb(168, 168, 176), Accent = Color.FromArgb(255, 107, 44);

    static GraphicsPath Round(RectangleF r, float d) {
        var p = new GraphicsPath();
        p.AddArc(r.X, r.Y, d, d, 180, 90); p.AddArc(r.Right - d, r.Y, d, d, 270, 90); p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90); p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
        p.CloseFigure();
        return p;
    }

    /** Pill button; `quiet` = the second choice. */
    sealed class Pill : Button {
        public bool Quiet;
        bool over;
        public Pill() { SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.SupportsTransparentBackColor, true); BackColor = Color.Transparent; Cursor = Cursors.Hand; }
        protected override void OnMouseEnter(EventArgs e) { over = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { over = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnPaint(PaintEventArgs e) {
            base.OnPaintBackground(e);
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var r = new RectangleF(2, 2, Width - 5, Height - 5);
            Color back = Quiet ? Color.FromArgb(over ? 70 : 42, 255, 255, 255) : over ? Color.FromArgb(222, 222, 226) : Color.White;
            using (var p = Round(r, r.Height)) {
                using (var b = new SolidBrush(Enabled ? back : Color.FromArgb(60, 255, 255, 255))) g.FillPath(b, p);
                if (Focused && ShowFocusCues) using (var pen = new Pen(Accent, 2)) g.DrawPath(pen, p);
            }
            TextRenderer.DrawText(g, Text, Font, ClientRectangle, Quiet || !Enabled ? Ink : Color.Black, TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
        }
    }

    /** Check box drawn as a switch. */
    sealed class Switch : CheckBox {
        public Switch() { SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.SupportsTransparentBackColor, true); BackColor = Color.Transparent; Cursor = Cursors.Hand; }
        protected override void OnPaint(PaintEventArgs e) {
            base.OnPaintBackground(e);
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float h = Height * .72f, w = h * 1.75f, y = (Height - h) / 2;
            using (var p = Round(new RectangleF(1, y, w, h), h)) {
                using (var b = new SolidBrush(Checked ? Accent : Color.FromArgb(70, 70, 76))) g.FillPath(b, p);
                if (Focused && ShowFocusCues) using (var pen = new Pen(Color.White, 1.5f)) g.DrawPath(pen, p);
            }
            float k = h * .76f, m = (h - k) / 2;
            g.FillEllipse(Brushes.White, Checked ? 1 + w - k - m : 1 + m, y + m, k, k);
            int x = (int)(w + h * .6f);
            TextRenderer.DrawText(g, Text, Font, new Rectangle(x, 0, Width - x, Height), Color.FromArgb(222, 222, 228), TextFormatFlags.VerticalCenter | TextFormatFlags.Left);
        }
    }

    sealed class Window : Form {
        readonly Pill go = new Pill(), stop = new Pill();
        readonly Switch opt = new Switch();
        readonly Bitmap logo, back = Glow();
        readonly bool remove;
        readonly float z;
        string head, text;
        double part = -1; // progress 0..1, -1 = no bar
        bool done, busy;

        [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr w, int attribute, ref int value, int size);
        [DllImport("user32.dll")] static extern bool ReleaseCapture();
        [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr w, int message, IntPtr a, IntPtr b);

        int D(double v) { return (int)Math.Round(v * z); }

        public Window(bool remove) {
            this.remove = remove;
            using (Graphics g = Graphics.FromHwnd(IntPtr.Zero)) z = g.DpiX / 96;
            bool have = File.Exists(Exe);
            Text = remove ? "Fire Free entfernen" : "Fire Free installieren";
            Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            logo = new Icon(Icon, 256, 256).ToBitmap();
            head = remove ? "Fire Free entfernen?" : have ? "Update auf " + Version : "Willkommen bei Fire Free";
            text = remove ? "Die App verschwindet von diesem PC. Dein Server und deine Filme bleiben, wie sie sind." : have ? "Fire Free ist schon installiert. Deine Anmeldung und Einstellungen bleiben erhalten." : "Filme, Serien und Musik von deinem eigenen Server. Die App kommt ins Startmenü und hält sich selbst aktuell.";
            AutoScaleMode = AutoScaleMode.None; // every size goes through D()
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.CenterScreen;
            ClientSize = new Size(D(560), D(380));
            BackColor = Color.FromArgb(10, 10, 15);
            DoubleBuffered = true;
            opt.Text = remove ? "Auch Anmeldung und offline gespeicherte Musik löschen" : "Symbol auf dem Desktop";
            opt.Checked = !remove && (!have || File.Exists(Desk));
            opt.Font = new Font("Segoe UI", 10);
            opt.Bounds = new Rectangle(D(40), D(262), D(480), D(28));
            go.Text = remove ? "Entfernen" : have ? "Aktualisieren" : "Installieren";
            go.Font = new Font("Segoe UI Semibold", 10.5f);
            go.Bounds = new Rectangle(D(364), D(312), D(160), D(46));
            go.Click += Run;
            stop.Text = "Abbrechen";
            stop.Quiet = true;
            stop.Font = go.Font;
            stop.Bounds = new Rectangle(D(222), D(312), D(134), D(46));
            stop.Click += (s, e) => base.Close();
            AcceptButton = go;
            CancelButton = stop;
            Controls.AddRange(new Control[] {opt, stop, go});
            ActiveControl = go;
        }

        protected override CreateParams CreateParams { get { var c = base.CreateParams; c.Style |= 0x20000; c.ClassStyle |= 0x20000; return c; } } // minimize from the taskbar, shadow
        protected override void OnHandleCreated(EventArgs e) { base.OnHandleCreated(e); int round = 2; DwmSetWindowAttribute(Handle, 33, ref round, 4); }
        protected override void OnMouseDown(MouseEventArgs e) { base.OnMouseDown(e); if (e.Button == MouseButtons.Left) { ReleaseCapture(); SendMessage(Handle, 0xA1, (IntPtr)2, IntPtr.Zero); } }
        protected override void OnFormClosing(FormClosingEventArgs e) { if (busy) e.Cancel = true; base.OnFormClosing(e); }

        protected override void OnPaint(PaintEventArgs e) {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.InterpolationMode = InterpolationMode.HighQualityBicubic;
            g.DrawImage(back, -8, -8, Width + 16, Height + 16);
            g.DrawImage(logo, D(40), D(40), D(72), D(72));
            using (var big = new Font("Segoe UI", 21, FontStyle.Bold)) TextRenderer.DrawText(g, head, big, new Rectangle(D(36), D(130), D(490), D(46)), Ink, TextFormatFlags.Left | TextFormatFlags.VerticalCenter);
            using (var f = new Font("Segoe UI", 10.5f)) TextRenderer.DrawText(g, text, f, new Rectangle(D(38), D(182), D(480), D(66)), Soft, TextFormatFlags.Left | TextFormatFlags.WordBreak);
            if (part < 0) return;
            var r = new RectangleF(D(40), D(274), D(480), D(6));
            using (var p = Round(r, r.Height)) using (var b = new SolidBrush(Color.FromArgb(50, 255, 255, 255))) g.FillPath(b, p);
            r.Width = Math.Max(r.Height, (float)(r.Width * part));
            using (var p = Round(r, r.Height)) using (var b = new SolidBrush(Accent)) g.FillPath(b, p);
        }

        /** Two soft lights, small and stretched later: GDI+'s own gradient draws a dark ring around them. */
        static Bitmap Glow() {
            var b = new Bitmap(140, 95);
            for (int y = 0; y < b.Height; y++) for (int x = 0; x < b.Width; x++) {
                double o = Light(x - 125, y + 5, 85) * .5, v = Light(x - 6, y - 100, 78) * .3;
                b.SetPixel(x, y, Color.FromArgb((int)(10 + 245 * o + 60 * v), (int)(10 + 82 * o + 50 * v), (int)(15 + 15 * o + 240 * v))); // blue stays above 12: WinForms paints exactly 13,11,12 as black;
            }
            return b;
        }
        static double Light(double x, double y, double r) { double d = Math.Max(0, 1 - Math.Sqrt(x * x + y * y) / r); return d * d * (3 - 2 * d); }

        void Say(string h, string t) { head = h; text = t; Invalidate(); }

        async void Run(object s, EventArgs e) {
            if (done) { Open(); base.Close(); return; }
            if (remove) { Setup.Move(false, opt.Checked); base.Close(); return; }
            bool desk = opt.Checked;
            busy = true;
            go.Enabled = stop.Enabled = opt.Visible = false;
            part = 0;
            Say("Wird installiert …", "Das dauert nur einen Moment.");
            var end = new TaskCompletionSource<Exception>();
            var t = new Thread(() => { try { Setup.Close(); Install(desk, x => BeginInvoke((Action)(() => { part = x; Invalidate(); }))); end.SetResult(null); } catch (Exception x) { end.SetResult(x); } });
            t.SetApartmentState(ApartmentState.STA); // the shortcuts need it
            t.Start();
            Exception bad = await end.Task;
            busy = false;
            go.Enabled = stop.Enabled = true;
            done = bad == null;
            if (done) { part = 1; go.Text = "Öffnen"; stop.Text = "Schließen"; Say("Fertig!", "Fire Free ist jetzt im Startmenü. Neue Versionen meldet die App von selbst."); }
            else { part = -1; opt.Visible = true; go.Text = "Noch einmal"; Say("Das hat nicht geklappt", bad.Message); }
        }
    }
}
