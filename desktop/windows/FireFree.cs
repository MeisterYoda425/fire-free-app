// Fire Free for Windows: a window around the app folder, drawn by the WebView2 that Windows already has.
using System;
using System.Drawing;
using System.IO;
using System.Runtime.InteropServices;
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

    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr w, int attribute, ref int value, int size);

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

    async System.Threading.Tasks.Task Start() {
        // the sign-in lives here, never next to the exe (that folder may be synced or shared)
        string data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FireFree");
        await web.EnsureCoreWebView2Async(await CoreWebView2Environment.CreateAsync(null, data));
        CoreWebView2 c = web.CoreWebView2;
        c.SetVirtualHostNameToFolderMapping(Host, Path.Combine(Application.StartupPath, "app"), CoreWebView2HostResourceAccessKind.DenyCors);
        c.Settings.AreDefaultContextMenusEnabled = false;
        c.Settings.AreDevToolsEnabled = false;
        c.Settings.IsStatusBarEnabled = false;
        c.NavigationStarting += (s, e) => { if (new Uri(e.Uri).Host != Host) e.Cancel = true; }; // this window only ever shows the app
        c.NewWindowRequested += (s, e) => e.Handled = true;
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
