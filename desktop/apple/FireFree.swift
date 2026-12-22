// Fire Free for Mac, iPhone and iPad: a window around the app folder, drawn by the system's own WebKit.
import AVFoundation
import SwiftUI
import WebKit

@main
struct FireFreeApp: App {
    init() {
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setCategory(.playback) // sound with the mute switch on and with the screen locked
        #endif
    }

    var body: some Scene {
        WindowGroup {
            WebPage().ignoresSafeArea().background(Color.black).preferredColorScheme(.dark)
                #if os(macOS)
                .frame(minWidth: 420, minHeight: 480)
                #endif
        }
        #if os(macOS)
        .defaultSize(width: 1280, height: 780)
        #endif
    }
}

/// Hands out the files of the bundled app folder as firefree://app/...
final class AppFiles: NSObject, WKURLSchemeHandler {
    private let root = Bundle.main.resourceURL!.appendingPathComponent("app").standardizedFileURL
    private let types = ["html": "text/html", "js": "text/javascript", "css": "text/css"]

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        let url = task.request.url!, file = root.appendingPathComponent(url.path).standardizedFileURL
        guard file.path.hasPrefix(root.path + "/"), let data = try? Data(contentsOf: file) else {
            task.didFailWithError(URLError(.fileDoesNotExist))
            return
        }
        let head = ["Content-Type": (types[file.pathExtension] ?? "application/octet-stream") + "; charset=utf-8", "Content-Length": String(data.count)]
        task.didReceive(HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: head)!)
        task.didReceive(data)
        task.didFinish()
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {}
}

/// This window only ever shows the app.
final class Guard: NSObject, WKNavigationDelegate {
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        let url = action.request.url
        if action.targetFrame == nil, let url, url.scheme == "http" || url.scheme == "https" { // links to the outside belong in the normal browser
            #if os(macOS)
            NSWorkspace.shared.open(url)
            #else
            UIApplication.shared.open(url)
            #endif
        }
        decisionHandler(url?.scheme == "firefree" ? .allow : .cancel)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.reload() }
}

struct WebPage {
    func makeCoordinator() -> Guard { Guard() }

    @MainActor func make(_ delegate: Guard) -> WKWebView {
        let c = WKWebViewConfiguration()
        c.setURLSchemeHandler(AppFiles(), forURLScheme: "firefree")
        c.mediaTypesRequiringUserActionForPlayback = [] // the next song or episode starts by itself
        c.preferences.isElementFullscreenEnabled = true
        #if os(iOS)
        c.allowsInlineMediaPlayback = true
        #endif
        let w = WKWebView(frame: .zero, configuration: c)
        w.navigationDelegate = delegate
        w.underPageBackgroundColor = .black
        #if os(iOS)
        w.isOpaque = false
        w.backgroundColor = .black
        w.scrollView.contentInsetAdjustmentBehavior = .never // the page keeps clear of the notch itself
        #endif
        w.load(URLRequest(url: URL(string: "firefree://app/index.html")!))
        return w
    }
}

#if os(macOS)
extension WebPage: NSViewRepresentable {
    func makeNSView(context: Context) -> WKWebView { make(context.coordinator) }
    func updateNSView(_ view: WKWebView, context: Context) {}
}
#else
extension WebPage: UIViewRepresentable {
    func makeUIView(context: Context) -> WKWebView { make(context.coordinator) }
    func updateUIView(_ view: WKWebView, context: Context) {}
}
#endif
