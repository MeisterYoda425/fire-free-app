// Fire Free for Windows: a window around the app folder, drawn by the WebView2 that Windows already has.
using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

static class Program {
    [STAThread] static void Main(string[] args) {
        bool dj = Array.IndexOf(args, "/dj") >= 0; // from the menu of the taskbar button
        ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12; // for the socket, podcast feeds and updates
        Application.EnableVisualStyles();
        // one window only: a second one would share the storage and clear away the first one's running download
        bool first;
        using (var one = new Mutex(true, @"Local\FireFree.App", out first)) {
            if (first) Application.Run(new Window(dj)); else Front(dj);
        }
    }

    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr w);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr w, int how);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr w);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int RegisterWindowMessage(string name);
    [DllImport("user32.dll")] static extern bool PostMessage(IntPtr w, int message, IntPtr a, IntPtr b);
    [DllImport("user32.dll")] static extern bool AllowSetForegroundWindow(int process);
    public static readonly int Show = RegisterWindowMessage("FireFree.Show"), Quit = RegisterWindowMessage("FireFree.Quit"), Dj = RegisterWindowMessage("FireFree.Dj");

    static void Front(bool dj) {
        AllowSetForegroundWindow(-1);
        PostMessage((IntPtr)0xFFFF, dj ? Dj : Show, IntPtr.Zero, IntPtr.Zero); // a window that is put away beside the clock has no handle to be found by
        Process me = Process.GetCurrentProcess();
        foreach (Process p in Process.GetProcessesByName(me.ProcessName)) {
            if (p.Id == me.Id || p.SessionId != me.SessionId || p.MainWindowHandle == IntPtr.Zero) continue;
            if (IsIconic(p.MainWindowHandle)) ShowWindow(p.MainWindowHandle, 9); // restore
            SetForegroundWindow(p.MainWindowHandle);
        }
    }
}

sealed class Window : Form {
    // plain http on purpose: from an https page the browser would refuse a Jellyfin server without a certificate
    const string Host = "firefree.example", Home = "http://" + Host + "/index.html";
    readonly WebView2 web = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = Color.Black };
    FormWindowState before;
    bool Full { get { return FormBorderStyle == FormBorderStyle.None; } }
    bool keep, quit; // setting "keep running when closed"; a real end was asked for
    NotifyIcon tray;

    void Away() {
        if (tray == null) {
            var m = new ContextMenuStrip();
            m.Items.Add("Öffnen", null, (s, e) => Back());
            m.Items.Add("Abspielen oder Pause", null, (s, e) => Tell("toggle"));
            m.Items.Add("Nächstes Lied", null, (s, e) => Tell("next"));
            m.Items.Add("DJ starten", null, (s, e) => { Back(); StartDj(); });
            m.Items.Add("Beenden", null, (s, e) => { quit = true; Close(); });
            tray = new NotifyIcon { Icon = Icon, Text = "Fire Free", ContextMenuStrip = m };
            tray.MouseClick += (s, e) => { if (e.Button == MouseButtons.Left) Back(); };
        }
        tray.Visible = true;
        Hide();
        Tell("hidden");
    }

    void Back() {
        Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
        if (tray != null) tray.Visible = false;
        web.Focus();
    }

    protected override void OnResize(EventArgs e) { base.OnResize(e); if (WindowState == FormWindowState.Minimized) Tell("away"); } // no live picture of a camera behind a window made small

    void Tell(string what) { if (web.CoreWebView2 != null) web.CoreWebView2.PostWebMessageAsString(what); }

    protected override void OnFormClosing(FormClosingEventArgs e) {
        // only the user's own close; Windows shutting down, the update and the installer end the app
        if (keep && !quit && e.CloseReason == CloseReason.UserClosing) { e.Cancel = true; Away(); }
        base.OnFormClosing(e);
    }

    protected override void OnFormClosed(FormClosedEventArgs e) {
        if (tray != null) tray.Dispose();
        base.OnFormClosed(e);
    }

    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr w, int attribute, ref int value, int size);
    [DllImport("user32.dll")] static extern bool ReleaseCapture();
    [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr w);
    [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr w, int message, IntPtr a, IntPtr b);
    [DllImport("user32.dll")] static extern int GetSystemMetrics(int what);
    [DllImport("user32.dll")] static extern void keybd_event(byte key, byte scan, int flags, IntPtr extra);

    public Window(bool dj) {
        this.dj = dj;
        Text = "Fire Free";
        BackColor = Color.Black;
        float zoom;
        using (Graphics g = Graphics.FromHwnd(IntPtr.Zero)) zoom = g.DpiX / 96; // Form.DeviceDpi says 96 without an app.config
        Size desk = Screen.PrimaryScreen.WorkingArea.Size;
        ClientSize = new Size(Math.Min((int)(1280 * zoom), desk.Width * 9 / 10), Math.Min((int)(780 * zoom), desk.Height * 9 / 10));
        MinimumSize = new Size((int)(420 * zoom), (int)(480 * zoom));
        StartPosition = FormStartPosition.CenterScreen;
        Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
        Controls.Add(web);
        Load += async (s, e) => {
            try { await Start(); }
            catch (WebView2RuntimeNotFoundException) { Fail("Es fehlt die „WebView2 Runtime“ von Microsoft. Unter Windows 11 ist sie dabei, sonst gibt es sie kostenlos bei Microsoft."); }
            catch (Exception x) { Fail(x.Message); }
        };
    }

    void Fail(string why) {
        MessageBox.Show(this, "Fire Free kann nicht starten.\n\n" + why, "Fire Free", MessageBoxButtons.OK, MessageBoxIcon.Error);
        Close();
    }

    protected override void OnHandleCreated(EventArgs e) {
        base.OnHandleCreated(e);
        int on = 1;
        DwmSetWindowAttribute(Handle, 20, ref on, 4); // dark title bar
    }

    /** No title bar: the picture reaches the top edge. The other three borders stay, for resizing and the shadow. */
    protected override void WndProc(ref Message m) {
        if (m.Msg == Program.Show) Back();
        if (m.Msg == Program.Dj) { Back(); StartDj(); }
        if (m.Msg == TaskbarButton) Buttons();
        if (m.Msg == 0x111 && ((long)m.WParam >> 16 & 0xFFFF) == 0x1800) { Tell("bar " + new[] {"back", "toggle", "next"}[(int)((long)m.WParam & 0xFFFF) % 3]); return; } // WM_COMMAND, THBN_CLICKED
        if (m.Msg == Program.Quit) { quit = true; Close(); return; }
        if (m.Msg != 0x83 || m.WParam == IntPtr.Zero || Full) { base.WndProc(ref m); return; } // WM_NCCALCSIZE
        int top = Marshal.ReadInt32(m.LParam, 4);
        base.WndProc(ref m);
        // a maximized window reaches over the screen by its border
        Marshal.WriteInt32(m.LParam, 4, IsZoomed(Handle) ? top + GetSystemMetrics(33) + GetSystemMetrics(92) : top);
    }

    /** The page draws the window buttons and reports where the mouse went down. Longer requests are lines: name, then arguments. */
    void Page(string what) {
        string[] a = what.Split('\n');
        if (a[0] == "link" && a.Length == 4) Link(a[1], a[2], a[3]);
        else if (what == "unlink") Unlink();
        else if (a[0] == "get" && a.Length == 3) Get(a[1], a[2]);
        else if (what == "mini") Mini(true);
        else if (what == "unmini") Mini(false);
        else if (what == "show") { if (!Visible) Back(); else if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal; }
        else if (what == "disk") Say("disk\n" + new DriveInfo(Path.GetPathRoot(Data)).AvailableFreeSpace);
        else if (what == "dictate" && ContainsFocus) { // the web view has no speech recognition: Windows' own dictation (Windows key + H) types into the field
            web.Focus();
            foreach (int k in new[] {0x5B, 0x48, -0x48, -0x5B}) keybd_event((byte)Math.Abs(k), 0, (Math.Abs(k) == 0x5B ? 1 : 0) | (k < 0 ? 2 : 0), IntPtr.Zero);
        }
        else if (a[0] == "tray" && a.Length == 2) { keep = a[1] == "1"; ready = true; if (dj) StartDj(); } // the page's first message
        else if (a[0] == "bar" && a.Length == 3) { playing = a[1]; more = a[2] == "1"; Draw(); }
        else if (what == "close") Close();
        else if (what == "update") Renew();
        else if (what == "min") WindowState = FormWindowState.Minimized;
        else if (what == "max") WindowState = WindowState == FormWindowState.Maximized ? FormWindowState.Normal : FormWindowState.Maximized;
        else if (what == "move" || what == "top") { ReleaseCapture(); SendMessage(Handle, 0xA1, (IntPtr)(what == "top" ? 12 : 2), IntPtr.Zero); }
    }

    void Say(string what) { if (!IsDisposed && web.CoreWebView2 != null) web.CoreWebView2.PostWebMessageAsString(what); }

    // ------------------------------------------------------------------ the taskbar: back, pause and next below the preview of the window, and "DJ starten" in the menu of the button
    [ComImport, Guid("ea1afb91-9e28-4b86-90e9-9e9f8a5eefaf"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface ITaskbarList3 { // every method in its place, although only three are used
        [PreserveSig] int HrInit();
        [PreserveSig] int AddTab(IntPtr w); [PreserveSig] int DeleteTab(IntPtr w); [PreserveSig] int ActivateTab(IntPtr w); [PreserveSig] int SetActiveAlt(IntPtr w);
        [PreserveSig] int MarkFullscreenWindow(IntPtr w, int on);
        [PreserveSig] int SetProgressValue(IntPtr w, ulong done, ulong all); [PreserveSig] int SetProgressState(IntPtr w, int state);
        [PreserveSig] int RegisterTab(IntPtr tab, IntPtr w); [PreserveSig] int UnregisterTab(IntPtr tab); [PreserveSig] int SetTabOrder(IntPtr tab, IntPtr before); [PreserveSig] int SetTabActive(IntPtr tab, IntPtr w, int flags);
        [PreserveSig] int ThumbBarAddButtons(IntPtr w, int count, [MarshalAs(UnmanagedType.LPArray)] ThumbButton[] l);
        [PreserveSig] int ThumbBarUpdateButtons(IntPtr w, int count, [MarshalAs(UnmanagedType.LPArray)] ThumbButton[] l);
    }
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode, Pack = 8)]
    struct ThumbButton { public int Mask, Id, Bitmap; public IntPtr Icon; [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 260)] public string Tip; public int Flags; }

    [DllImport("user32.dll")] static extern bool DestroyIcon(IntPtr icon);
    static readonly int TaskbarButton = Program.RegisterWindowMessage("TaskbarButtonCreated"); // also comes after a restart of the Explorer and when the window is shown again
    ITaskbarList3 bar;
    IntPtr[] icons = {};
    string playing = ""; // what the page reports: "play", "pause" or nothing there
    bool more; // something can follow
    bool ready, dj; // the page listens; it shall start the DJ

    void StartDj() { dj = !ready; if (ready) Tell("dj"); }

    void Buttons() {
        if (bar != null) Marshal.ReleaseComObject(bar);
        bar = null;
        try {
            var b = (ITaskbarList3)Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("56FDF344-FD6D-11d0-958A-006097C9A090")));
            if (b.HrInit() < 0) return;
            foreach (IntPtr i in icons) DestroyIcon(i);
            icons = new[] { Glyph(4, 4, 6, 4, 6, 16, 4, 16, -1, 16, 4, 16, 16, 7, 10), Glyph(6, 4, 16, 10, 6, 16), Glyph(5, 4, 8, 4, 8, 16, 5, 16, -1, 12, 4, 15, 4, 15, 16, 12, 16), Glyph(4, 4, 13, 10, 4, 16, -1, 14, 4, 16, 4, 16, 16, 14, 16) };
            if (b.ThumbBarAddButtons(Handle, 3, Row()) >= 0) bar = b;
        } catch (Exception) { } // no taskbar of this kind: the app works without
    }

    void Draw() { if (bar != null) bar.ThumbBarUpdateButtons(Handle, 3, Row()); }

    ThumbButton[] Row() {
        bool on = playing == "play";
        Func<int, IntPtr, string, bool, ThumbButton> one = (id, icon, tip, can) => new ThumbButton { Mask = 2 | 4 | 8, Id = id, Icon = icon, Tip = tip, Flags = can ? 0 : 1 };
        return new[] { one(0, icons[0], "Zurück", playing != ""), one(1, icons[on ? 2 : 1], on ? "Pause" : "Abspielen", playing != ""), one(2, icons[3], "Weiter", playing != "" && more) };
    }

    /** Shapes on a field of 20 x 20, -1 between two of them. shortcut: the colour is chosen when the buttons are made; another Windows theme shows after the next start. */
    static IntPtr Glyph(params int[] p) {
        int size = GetSystemMetrics(49); // small icon
        object light = Microsoft.Win32.Registry.GetValue(@"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize", "SystemUsesLightTheme", 0);
        using (var b = new Bitmap(size, size)) {
            using (Graphics g = Graphics.FromImage(b)) using (var ink = new SolidBrush(light is int && (int)light == 1 ? Color.Black : Color.White)) {
                g.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
                g.ScaleTransform(size / 20f, size / 20f);
                var shape = new System.Collections.Generic.List<Point>();
                for (int i = 0; i <= p.Length; i++) {
                    if (i == p.Length || p[i] < 0) { g.FillPolygon(ink, shape.ToArray()); shape.Clear(); }
                    else { shape.Add(new Point(p[i], p[i + 1])); i++; }
                }
            }
            return b.GetHicon();
        }
    }

    /** Right click on the button in the taskbar. In its own thread, once the page is there: it must not slow the start. */
    static void JumpMenu() {
        var t = new Thread(() => {
            try {
                var dj = new System.Windows.Shell.JumpTask { Title = "DJ starten", Description = "Der DJ spielt aus deiner Sammlung", Arguments = "/dj", ApplicationPath = Application.ExecutablePath, IconResourcePath = Application.ExecutablePath };
                new System.Windows.Shell.JumpList(new[] { dj }, false, false).Apply();
            } catch (Exception) { } // only a shortcut
        });
        t.SetApartmentState(ApartmentState.STA); t.IsBackground = true; t.Start();
    }

    // ------------------------------------------------------------------ "play on this PC": Jellyfin's socket. A browser cannot put the token in a header there, so the shell holds it.
    CancellationTokenSource link;

    void Unlink() { if (link != null) link.Cancel(); link = null; }

    async void Link(string server, string auth, string device) {
        Unlink();
        Uri u;
        if (!Uri.TryCreate(server.TrimEnd('/') + "/socket?deviceId=" + Uri.EscapeDataString(device), UriKind.Absolute, out u) || (u.Scheme != "http" && u.Scheme != "https")) return;
        Uri at = new UriBuilder(u) { Scheme = u.Scheme == "https" ? "wss" : "ws" }.Uri;
        CancellationTokenSource stop = link = new CancellationTokenSource();
        int wait = 1000;
        while (!stop.IsCancellationRequested) {
            DateTime since = DateTime.UtcNow; bool up = false;
            try {
                using (var ws = new ClientWebSocket()) {
                    ws.Options.SetRequestHeader("Authorization", auth); // never in the address; .NET drops it on a redirect
                    await ws.ConnectAsync(at, stop.Token);
                    Say("link");
                    KeepAlive(ws, stop.Token); up = true;
                    var part = new byte[16384];
                    var all = new MemoryStream();
                    while (ws.State == WebSocketState.Open) {
                        var r = await ws.ReceiveAsync(new ArraySegment<byte>(part), stop.Token);
                        if (r.MessageType == WebSocketMessageType.Close) break;
                        all.Write(part, 0, r.Count);
                        if (all.Length > 1 << 20) break;
                        if (!r.EndOfMessage) continue;
                        if (!stop.IsCancellationRequested) Say("ws\n" + Encoding.UTF8.GetString(all.ToArray()));
                        all.SetLength(0);
                    }
                }
            } catch (Exception) { } // server away or restarting: try again, never show or log the request
            if (up && !stop.IsCancellationRequested) Say("gone"); // whoever watches together has to know
            wait = (DateTime.UtcNow - since).TotalSeconds > 15 ? 1000 : Math.Min(60000, wait * 2);
            try { await Task.Delay(wait, stop.Token); } catch (OperationCanceledException) { return; }
        }
    }

    static async void KeepAlive(ClientWebSocket ws, CancellationToken stop) {
        var hello = new ArraySegment<byte>(Encoding.UTF8.GetBytes("{\"MessageType\":\"KeepAlive\"}"));
        try {
            while (ws.State == WebSocketState.Open) {
                await Task.Delay(30000, stop);
                await ws.SendAsync(hello, WebSocketMessageType.Text, true, stop);
            }
        } catch (Exception) { } // the socket is gone, the loop above notices
    }

    // ------------------------------------------------------------------ podcast feeds: they allow no other web page to read them, so the shell does. Only the open internet, without any sign-in.
    async void Get(string id, string url) {
        try { string text = await Task.Run(() => Download(url)); Say("get\n" + id + "\nok\n" + text); }
        catch (Exception) { Say("get\n" + id + "\nno\n"); }
    }

    static bool Public(IPAddress a) {
        if (a.IsIPv4MappedToIPv6) a = a.MapToIPv4();
        byte[] b = a.GetAddressBytes();
        if (a.AddressFamily == AddressFamily.InterNetworkV6) return (b[0] & 0xE0) == 0x20 && !(b[0] == 0x20 && b[1] == 2); // global unicast, without 6to4
        return !(b[0] == 0 || b[0] == 10 || b[0] == 127 || b[0] >= 224 || (b[0] == 169 && b[1] == 254) || (b[0] == 172 && b[1] >= 16 && b[1] < 32)
            || (b[0] == 192 && b[1] == 168) || (b[0] == 100 && b[1] >= 64 && b[1] < 128));
    }

    // shortcut: the name is looked up once for the check and again by the request; a name that changes in between would slip through
    static string Download(string url) {
        DateTime end = DateTime.UtcNow.AddSeconds(30);
        for (int hop = 0; hop < 5; hop++) {
            var u = new Uri(url);
            if (u.Scheme != "http" && u.Scheme != "https") throw new IOException("scheme");
            IPAddress[] l = Dns.GetHostAddresses(u.DnsSafeHost);
            foreach (IPAddress a in l) if (!Public(a)) throw new IOException("local address");
            var q = (HttpWebRequest)WebRequest.Create(u);
            q.AllowAutoRedirect = false; // every hop is checked
            q.UserAgent = "FireFreePlayer/1.0";
            q.Timeout = q.ReadWriteTimeout = 12000;
            q.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
            using (var r = (HttpWebResponse)q.GetResponse()) {
                int code = (int)r.StatusCode;
                if (code >= 300 && code < 400 && r.Headers["Location"] != null) { url = new Uri(u, r.Headers["Location"]).AbsoluteUri; continue; }
                if (code != 200) throw new IOException("status");
                using (var s = r.GetResponseStream()) {
                    var all = new MemoryStream();
                    var part = new byte[16384];
                    int n;
                    while (all.Length < 8000000 && (n = s.Read(part, 0, part.Length)) > 0) {
                        all.Write(part, 0, n);
                        if (DateTime.UtcNow > end) throw new IOException("too slow");
                    }
                    byte[] bytes = all.ToArray();
                    string head = Encoding.ASCII.GetString(bytes, 0, Math.Min(bytes.Length, 200));
                    return (Regex.IsMatch(head, "encoding=[\"'](iso-8859-1|windows-1252)", RegexOptions.IgnoreCase) ? Encoding.GetEncoding(1252) : Encoding.UTF8).GetString(bytes);
                }
            }
        }
        throw new IOException("redirects");
    }

    // ------------------------------------------------------------------ the small player: this same window, small and on top
    Rectangle bounds;
    FormWindowState was;
    bool mini;

    float Zoom() { using (Graphics g = Graphics.FromHwnd(Handle)) return g.DpiX / 96; }

    void Mini(bool on) {
        if (on == mini || Full) return;
        mini = on;
        float z = Zoom();
        if (on) {
            was = WindowState;
            WindowState = FormWindowState.Normal;
            bounds = Bounds;
            MinimumSize = new Size((int)(320 * z), (int)(150 * z));
            Size = new Size((int)(400 * z), (int)(180 * z));
            Rectangle desk = Screen.FromControl(this).WorkingArea;
            Location = new Point(desk.Right - Width - (int)(16 * z), desk.Bottom - Height - (int)(16 * z));
            TopMost = true;
        } else {
            TopMost = false;
            MinimumSize = new Size((int)(420 * z), (int)(480 * z));
            Bounds = bounds;
            WindowState = was;
        }
    }

    /** Fetches the newest installer from GitHub, checks it against SHA256SUMS and lets it replace this version. */
    async void Renew() {
        const string from = "https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/", name = "FireFree-Setup.exe";
        if (renewing) return;
        renewing = true;
        try {
            string file = Path.Combine(Path.GetTempPath(), name), sums, hash;
            using (var w = new WebClient()) sums = await w.DownloadStringTaskAsync(from + "SHA256SUMS");
            using (var w = new WebClient()) {
                int last = -1;
                w.DownloadProgressChanged += (s, e) => { if (e.ProgressPercentage != last) web.CoreWebView2.PostWebMessageAsString("" + (last = e.ProgressPercentage)); };
                await w.DownloadFileTaskAsync(from + name, file);
            }
            using (var sha = SHA256.Create()) using (var f = File.OpenRead(file)) hash = BitConverter.ToString(sha.ComputeHash(f)).Replace("-", "");
            if (!Regex.IsMatch(sums, "^" + hash + @"\s+\*?" + Regex.Escape(name) + @"\s*$", RegexOptions.IgnoreCase | RegexOptions.Multiline)) throw new Exception("Die Prüfsumme stimmt nicht.");
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(file, "/S /open") {UseShellExecute = false, WorkingDirectory = Path.GetTempPath()});
            quit = true; Close();
        } catch (Exception x) { renewing = false; web.CoreWebView2.PostWebMessageAsString("!" + x.Message); }
    }
    bool renewing;

    static readonly string Data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FireFree");

    async System.Threading.Tasks.Task Start() {
        // the sign-in lives here, never next to the exe (that folder may be synced or shared)
        // a command from the phone may start sound before anyone has clicked
        // the app counts as a secure page although it is plain http: only then can the output device be chosen
        var options = new CoreWebView2EnvironmentOptions("--autoplay-policy=no-user-gesture-required --unsafely-treat-insecure-origin-as-secure=http://" + Host);
        await web.EnsureCoreWebView2Async(await CoreWebView2Environment.CreateAsync(null, Data, options));
        CoreWebView2 c = web.CoreWebView2;
        c.SetVirtualHostNameToFolderMapping(Host, Path.Combine(Application.StartupPath, "app"), CoreWebView2HostResourceAccessKind.DenyCors);
        c.Settings.AreDefaultContextMenusEnabled = false;
        c.Settings.AreDevToolsEnabled = false;
        c.Settings.IsStatusBarEnabled = false;
        c.Settings.IsZoomControlEnabled = false; // the page has its own size setting
        c.Settings.IsPinchZoomEnabled = false;
        c.Settings.IsSwipeNavigationEnabled = false; // a swipe on the music bar or in the player means something else
        c.NavigationStarting += (s, e) => { if (new Uri(e.Uri).Host != Host) e.Cancel = true; }; // this window only ever shows the app
        c.PermissionRequested += (s, e) => { // the names of the output devices come with the microphone permission; only for the app's own page
            if (e.PermissionKind == CoreWebView2PermissionKind.Microphone && new Uri(e.Uri).Host == Host) e.State = CoreWebView2PermissionState.Allow;
        };
        c.ContentLoading += (s, e) => { ready = false; Unlink(); Mini(false); }; // a reloaded page asks again; not raised for #-changes
        c.WebMessageReceived += (s, e) => { if (new Uri(e.Source).Host != Host) return; string what = e.TryGetWebMessageAsString(); BeginInvoke((Action)(() => Page(what))); };
        c.NewWindowRequested += (s, e) => { // links to the outside (Jellyfin's own web page) belong in the normal browser
            e.Handled = true;
            Uri u;
            if (e.IsUserInitiated && Uri.TryCreate(e.Uri, UriKind.Absolute, out u) && (u.Scheme == "http" || u.Scheme == "https")) System.Diagnostics.Process.Start(u.AbsoluteUri);
        };
        c.ContainsFullScreenElementChanged += (s, e) => {
            if (c.ContainsFullScreenElement) {
                before = WindowState;
                WindowState = FormWindowState.Normal; // a maximized window would keep the taskbar visible
                FormBorderStyle = FormBorderStyle.None;
                WindowState = FormWindowState.Maximized;
            } else {
                FormBorderStyle = FormBorderStyle.Sizable;
                WindowState = before;
            }
        };
        bool menu = false;
        c.NavigationCompleted += (s, e) => { if (!menu) JumpMenu(); menu = true; };
        c.Navigate(Home);
        web.Focus();
    }
}
