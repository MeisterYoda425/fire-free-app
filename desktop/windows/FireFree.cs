// Fire Free for Windows: a window around the app folder, drawn by the WebView2 that Windows already has.
using System;
using System.Drawing;
using System.IO;
using System.Net;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

static class Program {
    [STAThread] static void Main() {
        Application.EnableVisualStyles();
        Application.Run(new Window());
    }
}

sealed class Window : Form {
    // plain http on purpose: from an https page the browser would refuse a Jellyfin server without a certificate
    const string Host = "firefree.example", Home = "http://" + Host + "/index.html";
    readonly WebView2 web = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = Color.Black };
    FormWindowState before;
    bool Full { get { return FormBorderStyle == FormBorderStyle.None; } }

    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr w, int attribute, ref int value, int size);
    [DllImport("user32.dll")] static extern bool ReleaseCapture();
    [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr w);
    [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr w, int message, IntPtr a, IntPtr b);
    [DllImport("user32.dll")] static extern int GetSystemMetrics(int what);

    public Window() {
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
        if (m.Msg != 0x83 || m.WParam == IntPtr.Zero || Full) { base.WndProc(ref m); return; } // WM_NCCALCSIZE
        int top = Marshal.ReadInt32(m.LParam, 4);
        base.WndProc(ref m);
        // a maximized window reaches over the screen by its border
        Marshal.WriteInt32(m.LParam, 4, IsZoomed(Handle) ? top + GetSystemMetrics(33) + GetSystemMetrics(92) : top);
    }

    /** The page draws the window buttons and reports where the mouse went down. */
    void Page(string what) {
        if (what == "close") Close();
        else if (what == "update") Renew();
        else if (what == "min") WindowState = FormWindowState.Minimized;
        else if (what == "max") WindowState = WindowState == FormWindowState.Maximized ? FormWindowState.Normal : FormWindowState.Maximized;
        else if (what == "move" || what == "top") { ReleaseCapture(); SendMessage(Handle, 0xA1, (IntPtr)(what == "top" ? 12 : 2), IntPtr.Zero); }
    }

    /** Fetches the newest installer from GitHub, checks it against SHA256SUMS and lets it replace this version. */
    async void Renew() {
        const string from = "https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/", name = "FireFree-Setup.exe";
        if (renewing) return;
        renewing = true;
        try {
            string file = Path.Combine(Path.GetTempPath(), name), sums, hash;
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            using (var w = new WebClient()) sums = await w.DownloadStringTaskAsync(from + "SHA256SUMS");
            using (var w = new WebClient()) {
                int last = -1;
                w.DownloadProgressChanged += (s, e) => { if (e.ProgressPercentage != last) web.CoreWebView2.PostWebMessageAsString("" + (last = e.ProgressPercentage)); };
                await w.DownloadFileTaskAsync(from + name, file);
            }
            using (var sha = SHA256.Create()) using (var f = File.OpenRead(file)) hash = BitConverter.ToString(sha.ComputeHash(f)).Replace("-", "");
            if (!Regex.IsMatch(sums, "^" + hash + @"\s+\*?" + Regex.Escape(name) + @"\s*$", RegexOptions.IgnoreCase | RegexOptions.Multiline)) throw new Exception("Die Prüfsumme stimmt nicht.");
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(file, "/S /open") {UseShellExecute = false, WorkingDirectory = Path.GetTempPath()});
            Close();
        } catch (Exception x) { renewing = false; web.CoreWebView2.PostWebMessageAsString("!" + x.Message); }
    }
    bool renewing;

    async System.Threading.Tasks.Task Start() {
        // the sign-in lives here, never next to the exe (that folder may be synced or shared)
        string data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FireFree");
        await web.EnsureCoreWebView2Async(await CoreWebView2Environment.CreateAsync(null, data));
        CoreWebView2 c = web.CoreWebView2;
        c.SetVirtualHostNameToFolderMapping(Host, Path.Combine(Application.StartupPath, "app"), CoreWebView2HostResourceAccessKind.DenyCors);
        c.Settings.AreDefaultContextMenusEnabled = false;
        c.Settings.AreDevToolsEnabled = false;
        c.Settings.IsStatusBarEnabled = false;
        c.Settings.IsZoomControlEnabled = false; // the page has its own size setting
        c.NavigationStarting += (s, e) => { if (new Uri(e.Uri).Host != Host) e.Cancel = true; }; // this window only ever shows the app
        c.WebMessageReceived += (s, e) => { string what = e.TryGetWebMessageAsString(); BeginInvoke((Action)(() => Page(what))); };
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
        c.Navigate(Home);
        web.Focus();
    }
}
