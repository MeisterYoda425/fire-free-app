# Fire Free für Windows, Mac und iPhone

Selbst geschrieben, ohne fremde Bibliotheken. Die Oberfläche in `app/` ist auf allen Systemen dieselbe, dazu kommt je eine kleine Hülle.

| Ordner | Inhalt |
|---|---|
| `app/logic.js` | Regeln wie im Android-Player: Suche mit Tippfehlern, Weiterschauen, Zufall. Test: `node test.js` |
| `app/player.js` | Video (Original oder HLS über Media Source) und Musik |
| `app/app.js`, `app/app.css` | Seiten und Aussehen |
| `windows/` | Fenster in C# mit WebView2. Bauen: `windows\build.ps1` |
| `apple/` | Fenster in Swift mit WebKit. Bauen auf einem Mac mit Xcode: `sh apple/build.sh` |

Ergebnisse landen in `dist/`.

- **Windows:** `FireFree-Windows.zip` entpacken und `FireFree.exe` starten. Die Datei ist nicht signiert, SmartScreen fragt deshalb beim ersten Start nach.
- **Mac:** ab macOS 13. Die App ist nicht bei Apple beglaubigt: beim ersten Start in den Systemeinstellungen unter „Datenschutz & Sicherheit“ erlauben.
- **iPhone, iPad:** ab iOS 17.1. Die `.ipa` ist unsigniert und muss mit einer Apple-ID signiert werden (Xcode, AltStore oder Sideloadly).

Die Anmeldung bleibt auf dem Gerät. Die App spricht nur mit deinem Jellyfin-Server, das Zugangszeichen steht nie in einer Adresse.
