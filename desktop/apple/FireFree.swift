// Fire Free for Mac, iPhone and iPad: a window around the app folder, drawn by the system's own WebKit.
import AVFoundation
import CryptoKit
import SwiftUI
import WebKit

@main
struct FireFreeApp: App {
    init() {
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setCategory(.playback) // sound with the mute switch on and with the screen locked
        #else
        if CommandLine.arguments.contains("--update") { // for the test in the build: update without a window
            Task { do { try await Renewer.run(); exit(0) } catch { print(error.localizedDescription); exit(1) } }
        }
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

#if os(macOS)
/// Fetches the newest version from GitHub, checks it against SHA256SUMS and puts it in the place of this one.
final class Renewer: NSObject, WKScriptMessageHandler {
    private var busy = false

    func userContentController(_ c: WKUserContentController, didReceive message: WKScriptMessage) {
        guard !busy else { return }
        busy = true
        let web = message.webView
        Task { @MainActor in
            do { try await Renewer.run(); Renewer.restart() } catch {
                busy = false
                let why = String(decoding: (try? JSONEncoder().encode(["!" + error.localizedDescription])) ?? Data(), as: UTF8.self)
                _ = try? await web?.evaluateJavaScript("Update.say(\(why)[0]); 0")
            }
        }
    }

    static func run() async throws {
        func fail(_ s: String) -> Error { NSError(domain: "FireFree", code: 1, userInfo: [NSLocalizedDescriptionKey: s]) }
        func load(_ name: String) async throws -> Data {
            let (d, r) = try await URLSession.shared.data(from: URL(string: "https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/" + name)!)
            guard (r as? HTTPURLResponse)?.statusCode == 200 else { throw fail("GitHub antwortet nicht.") }
            return d
        }
        let name = "FireFree-Mac.zip", files = FileManager.default, here = Bundle.main.bundleURL
        guard files.isWritableFile(atPath: here.deletingLastPathComponent().path) else { throw fail("Bitte ziehe Fire Free zuerst in den Ordner Programme.") }
        let sums = String(decoding: try await load("SHA256SUMS"), as: UTF8.self), zip = try await load(name)
        let hash = SHA256.hash(data: zip).map { String(format: "%02x", $0) }.joined()
        guard sums.split(whereSeparator: \.isNewline).contains(where: { $0.lowercased().hasPrefix(hash) && $0.hasSuffix(name) }) else { throw fail("Die Prüfsumme stimmt nicht.") }
        let dir = try files.url(for: .itemReplacementDirectory, in: .userDomainMask, appropriateFor: here, create: true), file = dir.appendingPathComponent(name)
        try zip.write(to: file)
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/ditto")
        p.arguments = ["-x", "-k", file.path, dir.path]
        try p.run()
        p.waitUntilExit()
        let new = dir.appendingPathComponent("Fire Free.app")
        guard p.terminationStatus == 0, files.fileExists(atPath: new.path) else { throw fail("Die Datei ist beschädigt.") }
        _ = try files.replaceItemAt(here, withItemAt: new)
    }

    @MainActor static func restart() {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/bin/sh")
        p.arguments = ["-c", "sleep 1; open \"$0\"", Bundle.main.bundlePath]
        try? p.run()
        NSApp.terminate(nil)
    }
}
#endif

struct WebPage {
    func makeCoordinator() -> Guard { Guard() }

    @MainActor func make(_ delegate: Guard) -> WKWebView {
        let c = WKWebViewConfiguration()
        c.setURLSchemeHandler(AppFiles(), forURLScheme: "firefree")
        c.mediaTypesRequiringUserActionForPlayback = [] // the next song or episode starts by itself
        c.preferences.isElementFullscreenEnabled = true
        #if os(iOS)
        c.allowsInlineMediaPlayback = true
        #else
        c.userContentController.add(Renewer(), name: "update")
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
