<div align="center">

<img src="docs/logo.png" width="96" alt="Fire Free Logo">

# Fire Free Player

**Ein schneller, schlichter [Jellyfin](https://jellyfin.org)-Player für Fire TV, Android-Handys und Android Auto, alles in einer APK.**

[![Release](https://img.shields.io/github/v/release/MeisterYoda425/fire-free-app?label=Download&color=ff5a1f)](https://github.com/MeisterYoda425/fire-free-app/releases/latest)
[![Lizenz: MIT](https://img.shields.io/badge/Lizenz-MIT-blue)](LICENSE)
![Android 7.1+](https://img.shields.io/badge/Android-7.1%2B-3ddc84)
![Ohne Gradle](https://img.shields.io/badge/Java-ohne%20Gradle%20%26%20AndroidX-555)

<img src="docs/screenshots/hero.png" alt="Fire Free Player auf Fernseher und Handy">

</div>

Fire Free Player ist in reinem Java mit Android-Views gebaut, ohne Gradle und ohne AndroidX. Deshalb ist er klein, startet schnell und läuft auch auf einem älteren Fire TV Stick flüssig. Auf dem Fernseher steuerst du ihn mit der Fernbedienung, auf dem Handy per Touch, im Auto über Android Auto. Er gehört zum Startbildschirm [Fire Free](https://github.com/MeisterYoda425/fire-free).

> English summary at the end of this file.

---

## Auf dem Handy

<table>
<tr>
<td width="33%"><img src="docs/screenshots/phone-start.png" alt="Startseite"></td>
<td width="33%"><img src="docs/screenshots/phone-detail.png" alt="Detailseite"></td>
<td width="33%"><img src="docs/screenshots/phone-bonus.png" alt="Bonusmaterial und Besetzung"></td>
</tr>
<tr>
<td align="center"><b>Startseite</b><br><sub>Hero, Weiterschauen, Top 10</sub></td>
<td align="center"><b>Detailseite</b><br><sub>4K, HDR, Ton und Fortschritt auf einen Blick</sub></td>
<td align="center"><b>Bonusmaterial</b><br><sub>Trailer, Titelsong, Besetzung, Ähnliches</sub></td>
</tr>
<tr>
<td><img src="docs/screenshots/phone-albums.png" alt="Alben"></td>
<td><img src="docs/screenshots/phone-album.png" alt="Albumseite"></td>
<td><img src="docs/screenshots/phone-nowplaying.png" alt="Läuft gerade"></td>
</tr>
<tr>
<td align="center"><b>Musikbibliothek</b><br><sub>Alben, Künstler, Playlists, A–Z-Leiste</sub></td>
<td align="center"><b>Albumseite</b><br><sub>Abspielen, Zufall, Playlist, Download</sub></td>
<td align="center"><b>Läuft gerade</b><br><sub>Cover-Hintergrund, Liedtexte, Warteschlange</sub></td>
</tr>
</table>

## Auf dem Fernseher

<table>
<tr>
<td width="50%"><img src="docs/screenshots/tv-filme.png" alt="Filme auf dem Fernseher"></td>
<td width="50%"><img src="docs/screenshots/tv-detail.png" alt="Detailseite auf dem Fernseher"></td>
</tr>
<tr>
<td align="center"><b>Filme</b><br><sub>Großer Hero mit Logo und Trailer</sub></td>
<td align="center"><b>Detailseite</b><br><sub>Endet um, Kritiken, Regie, Studio</sub></td>
</tr>
<tr>
<td colspan="2"><img src="docs/screenshots/tv-musik.png" alt="Musik auf dem Fernseher"></td>
</tr>
<tr>
<td colspan="2" align="center"><b>Musik</b><br><sub>Weiterhören, Zuletzt gehört, Radio, Podcasts und Hörbücher in einer Leiste</sub></td>
</tr>
</table>

---

## Was er kann

| | |
|---|---|
| 🎬 **Filme & Serien** | Direct Play, wenn das Gerät die Datei kann, sonst HLS vom Server. Ton- und Untertitelspur pro Serie gemerkt, Kapitel, Trickplay-Vorschau, Intro überspringen, nächste Folge, Schlaf-Timer, Nachtmodus, Bild-in-Bild. |
| 🎵 **Musik wie Spotify** | Zeitsynchrone Liedtexte mit Wort-für-Wort-Füllung, Warteschlange zum Ziehen und Wischen, Wischen am Mini-Player wechselt den Song, Musikvideos im Player, lückenlos, Crossfade, Equalizer, ReplayGain, Smart Shuffle, Mixe. |
| 📻 **Radio, Podcasts, Hörbücher** | Internetradio, Podcasts und Hörbücher mit Kapiteln und eigener Geschwindigkeit, alles im selben Player. |
| 🚗 **Android Auto** | Bibliothek durchsuchen, Playlists öffnen, Radio, Zufall, Wiederholen, Herz, Liedtextzeile. |
| 📱➜📺 **Vom Handy aufs TV** | Musik oder Film per Tippen an den Fernseher schicken. Danach wird das Handy zur Fernbedienung, mit Steuerkreuz, Lautstärketasten und Vorschaubildern. |
| ✏️ **Titel bearbeiten** | Administratoren ändern Angaben und Bilder oder ordnen falsch erkannte Titel neu zu, am Handy und am PC. |
| ⏰ **Wecker** | Mit Lieblingssongs, einer Playlist oder Radio wecken. |
| ⬇️ **Offline** | Musik, Filme und Folgen herunterladen, smarte Downloads, Offline-Modus ohne Server. |
| 📶 **Mobile Daten sparen** | Musik im Mobilfunk auf 320 bis 64 kbit/s umrechnen lassen. |
| 🛠️ **Server-Verwaltung** | Für Admins: Dashboard, Nutzer und Geräte, Bibliotheken, Plugins, geplante Aufgaben, Protokolle, Statistik. |
| 🔐 **Anmeldung** | Per Quick Connect, ohne ein Passwort zu tippen. |

## Herunterladen

| Gerät | Datei |
|---|---|
| **Fire TV** | [`fire-free-player-tv.apk`](https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/fire-free-player-tv.apk) |
| **Android-Handy** (mit Android Auto) | [`fire-free-player-phone.apk`](https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/fire-free-player-phone.apk) |
| **Beides in einer Datei** | [`fire-free-player.apk`](https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/fire-free-player.apk) |
| **Windows** | [`FireFree-Setup.exe`](https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/FireFree-Setup.exe) |
| **Mac** (ab macOS 13) | [`FireFree-Mac.zip`](https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/FireFree-Mac.zip) |
| **iPhone** (ab iOS 17.1) | [`FireFree-iPhone.ipa`](https://github.com/MeisterYoda425/fire-free-app/releases/latest/download/FireFree-iPhone.ipa) |

## Installieren

- **Handy:** APK öffnen und „Installation aus unbekannten Quellen“ erlauben.
- **Fire TV:** Mit der App *Downloader* die APK-Adresse öffnen oder per ADB: `adb install -r fire-free-player-tv.apk`.
- **Windows:** `FireFree-Setup.exe` starten. Die App kommt ins Startmenü, meldet neue Versionen selbst und lässt sich über „Installierte Apps“ wieder entfernen. Ohne Installation geht es mit `FireFree-Windows.zip` aus dem Release. Meldet sich Windows SmartScreen, auf „Weitere Informationen“ und „Trotzdem ausführen“ gehen.
- **Mac:** ZIP entpacken und `Fire Free` in den Ordner *Programme* ziehen. Beim ersten Öffnen blockiert macOS die App, weil sie nicht bei Apple registriert ist: *Systemeinstellungen › Datenschutz & Sicherheit › Dennoch öffnen*.
- **iPhone:** Apple erlaubt keine direkte Installation. Mit [Sideloadly](https://sideloadly.io) am PC oder Mac und einer Apple-ID die `.ipa` auf das angeschlossene iPhone laden, dann am iPhone unter *Einstellungen › Allgemein › VPN & Geräteverwaltung* der Apple-ID vertrauen und unter *Datenschutz & Sicherheit* den Entwicklermodus einschalten. Mit kostenloser Apple-ID läuft die App 7 Tage und muss dann erneut geladen werden. Diese Version ist noch wenig getestet.

Danach die Adresse deines Jellyfin-Servers eingeben und per Quick Connect anmelden. Die drei APKs nutzen denselben Paketnamen und Schlüssel, die Einstellungen bleiben beim Wechsel erhalten.

Die Prüfsumme steht in `SHA256SUMS` im selben Release.

**Updates:** Ab 0.4.1 schaut die App einmal am Tag hier nach einer neuen Version. Gibt es eine, erscheint „Update verfügbar“ in den Einstellungen. Die App prüft Prüfsumme und Signatur, und Android fragt vor der Installation nach. Von Hand geht es über „Nach Updates suchen“. Windows und Mac machen es ab 0.4.4 genauso und installieren das Update selbst. Auf iPhone und iPad erlaubt Apple das nicht: Dort meldet die App die neue Version, geladen wird sie wieder mit Sideloadly.

## Selbst bauen

Voraussetzungen: Android SDK (build-tools und eine `platforms/android-*`) und JDK 11 oder neuer.

```powershell
python -I libs/fetch.py        # lädt Media3/ExoPlayer nach libs/
powershell -ExecutionPolicy Bypass -File build.ps1
```

Das Ergebnis liegt in `build/fire-free-player.apk`. Mit `-Variant tv`, `-Variant phone` oder `-Variant release` (alle drei) entstehen die getrennten APKs. Beim Bauen laufen die Selbsttests der Logik-Klassen auf der JVM.

Optional, nicht im Repo:
- `jellyfin.local`: eine Zeile mit der Standard-Serveradresse.
- `tmdb.local`: ein TMDB-API-Schlüssel für die Top-10-Reihen.

Der Signierschlüssel `player.keystore` entsteht beim ersten Bauen lokal und wird nie hochgeladen.

## Datenschutz

Die App spricht nur mit deinem eigenen Jellyfin-Server und, falls eingerichtet, mit TMDB, dem Radio-Verzeichnis und den Podcast-Feeds. Bei der Bildersuche für einen Titel lädt sie die Vorschaubilder direkt vom Anbieter, zum Beispiel TMDB oder TheTVDB. Tippst du auf „Liedtext übersetzen“, gehen die Textzeilen des Liedes an Google Übersetzer oder, wenn du dafür einen eigenen Schlüssel hinterlegt hast, samt Titel und Künstler an Google Gemini, das dazu auch im Internet suchen darf. Serverdaten sind nicht dabei. Der Jellyfin-Schlüssel steht nur im `Authorization`-Header an deinen Server. Er wird nie geloggt und nie an andere Dienste geschickt. Keine Werbung, kein Tracking.

Suchst du unter „Neu“ nach kostenloser Musik, geht dein Suchwort an das Internet Archive (archive.org), von dort kommen auch die Bilder. Laden kann sie nur der [Fire-Free-Dienst](https://github.com/MeisterYoda425/fire-free) auf deinem Server, und nur auf Auftrag eines Administrators. Der Dienst fragt danach LRCLIB nach dem Liedtext und iTunes nach dem Albumbild.

---

## English summary

**Fire Free Player** is a lightweight Jellyfin client for Fire TV (remote), Android phones (touch) and Android Auto, all in one APK. It is written in plain Java with Android views, with no Gradle and no AndroidX.

Features:
- Movies and series with direct play or HLS fallback, per-series track memory, trickplay and chapters.
- A Spotify-like music player with word-synced lyrics, queue gestures and music videos.
- Radio, podcasts and audiobooks in the same player.
- Android Auto support.
- Phone-to-TV hand-off, after which the phone works as a remote.
- An alarm, offline downloads and mobile-data saving.
- A full admin section and Quick Connect login.

Download the APK from [Releases](https://github.com/MeisterYoda425/fire-free-app/releases/latest), or build it with `build.ps1` (Android SDK and JDK). MIT licensed.
