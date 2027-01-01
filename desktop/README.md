# Fire Free für Windows, Mac und iPhone

Selbst geschrieben, ohne fremde Bibliotheken. Die Oberfläche in `app/` ist auf allen Systemen dieselbe, dazu kommt je eine kleine Hülle.

| Ordner | Inhalt |
|---|---|
| `app/logic.js` | Regeln wie im Android-Player: Suche mit Tippfehlern, Weiterschauen, Zufall. Test: `node test.js` |
| `app/player.js` | Video (Original oder HLS über Media Source), Vorschaubilder, Kapitel, Tempo |
| `app/music.js`, `app/library.js`, `app/offline.js` | Musik: Warteschlange, Überblenden, Klang, Liedtexte, Mixe, Radio, Fernbedienung, Offline-Lieder, Wecker |
| `app/taste.js`, `app/ai.js` | DJ, Mix der Woche und zur Tageszeit, Auto-Playlists, Gelerntes (Überspringen); Film-Berater, Fragen zum Film, übersetzte Untertitel |
| `app/downloads.js` | Filme und Folgen ohne Server: in Teilen in der IndexedDB, Stand wird nachgemeldet |
| `app/connect.js`, `app/podcasts.js` | Nur Windows: vom Handy steuern, Mini-Player, Podcasts |
| `app/stories.js` | Geschichten zu Liedern, die der eigene Dienst noch nicht hat: Auftrag vom Dienst oder (ohne Dienst) Auszug von Wikipedia, eine Anfrage an Gemini, Prüfung (wie `StoryLogic.java`, `DjHome.java`, `server/stories.py`) |
| `app/djlogic.js` | was der DJ versteht und sagt, reine Rechnung (wie `TasteLogic.java`): Wünsche, „klingt wie“, Ansagen, Satz je Lied, Gemini-Kontingent und Obergrenze, Aufnahme an den Pausen teilen |
| `app/dj.js`, `app/loop.js` | Seite des DJ und seine Stimme (Zusatzdienst, sonst Gemini, sonst die von Windows); die Schleife (Rechnung wie `LoopLogic.java`) |
| `app/house.js` | Seite „Zuhause“: Szenen, Licht, Heizung, Haus und Kameras aus Home Assistant (über den Zusatzdienst), großes Rad, Livebild |
| `app/extras.js` | Zusatzdienst (`server/appapi.py`, Port 8095): Karaoke, Monatsrückblick, „Heute vor einem Jahr“; „Platz schaffen“ und Bibliotheks-Check stehen in `admin.js` |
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

- **Zusatzdienst:** die Jellyfin-Anmeldung geht zusätzlich nur an Port 8095 desselben Rechners oder an die selbst eingetragene Adresse, ohne Weiterleitungen, und nie von sich aus von https auf http.
- **Liedtext übersetzen:** Die Liedzeilen gehen an Google Übersetzer, mit eigenem Schlüssel stattdessen an Google Gemini.
- **Gemini (nur mit eigenem Schlüssel, er reist nur in der Kopfzeile):** Film-Berater: Wunsch, Genrenamen, danach bis zu 60 Kandidaten (Titel, Jahr, Genres, Länge). Fragen zum Film: Frage, Titel, Jahr, Staffel und Folge, Minute, Darsteller mit Rollen, Untertitel bis zur aktuellen Stelle. Übersetzte Untertitel: die Untertitelzeilen. DJ: was du ihm sagst (die letzten drei Runden), Tageszeit, Genrenamen, bis zu 250 Künstlernamen, das laufende Lied und, wenn Gemini spricht, seine Sätze. Höchstens 6 Anfragen in der Stunde und 40 am Tag. Nie Serveradresse, Benutzername, IDs oder Anmeldung.
- **DJ-Stimme:** zuerst die des Zusatzdienstes (`/api/stimme`, kostenlos, nichts verlässt das Haus), die Hintergründe zu Liedern kommen von dort (`/api/geschichten`). Ohne ihn mit eigenem Schlüssel die von Gemini: alle Sätze eines Blocks in einer Anfrage, weil das Gratis-Kontingent klein ist; nach einem 429 wartet sie bis zur genannten Zeit, bei verbrauchtem Tag bis 9 Uhr. Sonst nur eine deutsche Stimme, die auf dem Gerät selbst läuft; sonst, und auf iPhone und iPad, steht die Ansage als Text da.
- **Gelerntes:** Verlauf, Mixe und Regeln bleiben auf dem Gerät, je Benutzer.
- **Radio:** Die Senderliste kommt von radio-browser.info, der Ton direkt vom Sender.
- **Podcasts (Windows):** Die Suche fragt die öffentliche iTunes-Suche von Apple, Feed, Bilder und Ton kommen direkt vom Anbieter. Abos und Stellen bleiben auf diesem Gerät. Feeds werden ohne Anmeldedaten und nur aus dem öffentlichen Internet geladen.

Unter Windows meldet sich die App zusätzlich bei deinem Server als steuerbares Gerät (dauerhafte Verbindung nur dorthin, die Anmeldung steht in der Kopfzeile).
