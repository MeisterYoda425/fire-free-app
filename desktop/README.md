# Fire Free für Windows, Mac und iPhone

Selbst geschrieben, ohne fremde Bibliotheken. Die Oberfläche in `app/` ist auf allen Systemen dieselbe, dazu kommt je eine kleine Hülle.

| Ordner | Inhalt |
|---|---|
| `app/logic.js` | Regeln wie im Android-Player: Suche mit Tippfehlern, Weiterschauen, Zufall. Test: `node test.js` |
| `app/player.js` | Video (Original oder HLS über Media Source), Vorschaubilder, Kapitel, Tempo |
| `app/music.js`, `app/library.js`, `app/offline.js` | Musik: Warteschlange, Überblenden, Klang, Liedtexte, Mixe, Radio, Fernbedienung, Offline-Lieder, Wecker |
| `app/films.js` | Startseite, Filter, Personen, Kindersicherung, Jahresrückblick |
| `app/admin.js` | Serververwaltung für Administratoren |
| `app/app.js`, `app/app.css` | Grundgerüst, Einstellungen und Aussehen |
| `windows/` | Fenster in C# mit WebView2. Bauen: `windows\build.ps1` |
| `apple/` | Fenster in Swift mit WebKit. Bauen auf einem Mac mit Xcode: `sh apple/build.sh` |

Ergebnisse landen in `dist/`.

- **Windows:** `FireFree-Setup.exe` starten (installiert ohne Administratorrechte, mit Startmenü und Deinstallation) oder `FireFree-Windows.zip` entpacken. Neue Versionen holen sich Windows und Mac von GitHub und prüfen sie gegen `SHA256SUMS`. Die Datei ist nicht signiert, SmartScreen fragt deshalb beim ersten Start nach.
- **Mac:** ab macOS 13. Die App ist nicht bei Apple beglaubigt: beim ersten Start in den Systemeinstellungen unter „Datenschutz & Sicherheit“ erlauben.
- **iPhone, iPad:** ab iOS 17.1. Die `.ipa` ist unsigniert und muss mit einer Apple-ID signiert werden (Xcode, AltStore oder Sideloadly).

## Datenschutz

Die Anmeldung bleibt auf dem Gerät, das Zugangszeichen steht nie in einer Adresse. Ohne dein Zutun spricht die App mit deinem Jellyfin-Server und, falls dort ein TMDB-Schlüssel hinterlegt ist, für die Top 10 mit themoviedb.org. Dabei werden die TMDB-Nummern deiner Titel abgefragt. Einmal am Tag fragt sie bei GitHub nach einer neuen Version, das lässt sich in den Einstellungen abschalten. Weitere Dienste nutzt sie nur, wenn du die Funktion öffnest:

- **Liedtext übersetzen:** Die Liedzeilen gehen an Google Übersetzer, mit eigenem Schlüssel stattdessen an Google Gemini.
- **Radio:** Die Senderliste kommt von radio-browser.info, der Ton direkt vom Sender.
