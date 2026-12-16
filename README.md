# Fire Free Player

[![Lizenz: MIT](https://img.shields.io/badge/Lizenz-MIT-blue)](LICENSE)

Ein eigener [Jellyfin](https://jellyfin.org)-Player für **Fire TV** (Fernbedienung) und **Android-Handys** (Touch) in einer einzigen APK. Er ist in reinem Java mit Android-Views gebaut, ohne Gradle und ohne AndroidX, und deshalb klein und schnell. Er gehört zum Startbildschirm [Fire Free](https://github.com/MeisterYoda425/fire-free).

> English summary at the end of this file.

## Was er kann

**Filme und Serien**
- Startseite mit Hero, „Weiterschauen“ (inklusive nächster Folge), Vorschlägen und Top-10-Reihen (optional über TMDB).
- Detailseiten mit Staffeln und Folgen, „noch X Folgen“, Trailer, Favoriten und gesehen/ungesehen.
- Player:
  - Direct Play, wenn das Gerät die Datei kann; sonst transkodiert der Server (HLS).
  - Ton- und Untertitelspur, pro Serie gemerkt.
  - Untertitel suchen, Timing, Darstellung.
  - Kapitel, Trickplay-Vorschau, Intro überspringen, nächste Folge.
  - Schlaf-Timer, Nachtmodus, Geschwindigkeit, Bild-in-Bild, Pause-Bildschirm.

**Musik** (am Handy wie Spotify bedient)
- Läuft gerade:
  - zeitsynchrone Liedtexte mit Karaoke-Füllung;
  - Warteschlange zum Ziehen und Wischen;
  - Musikvideo zum Song im Player, mit eigenem Ton und Vollbild;
  - Wischen über das Cover wechselt den Song.
- Bibliothek:
  - Playlists, Alben, Künstler, Lieblingssongs;
  - Merkliste für Filme und Serien;
  - Jellyfin-Mediatheken;
  - Mixe: Meistgehört, Nie gehört, Vergessene Perlen, Jahrzehnte.
- Playlists: anlegen und Songs hinzufügen. Song nach rechts wischen = Warteschlange.
- Wiedergabe:
  - lückenlose Wiedergabe, Crossfade, Equalizer;
  - „Gleiche Lautstärke“ (ReplayGain pro Titel oder Album);
  - Smart Shuffle, Radio aus einem Song;
  - die Warteschlange bleibt über einen Neustart erhalten.
- Hörbücher mit Kapiteln und eigener Geschwindigkeit.

**Offline**
- Musik, Filme und Folgen herunterladen.
- Ohne Server erscheint ein Offline-Banner und die Downloads öffnen sich.

**Sonstiges**
- Anmeldung nur per Quick Connect. Es wird nie ein Passwort eingetippt.
- Fernsteuerung von anderen Jellyfin-Geräten.

## Installieren

Die fertige APK liegt unter [Releases](https://github.com/MeisterYoda425/fire-free-app/releases/latest): `fire-free-player.apk` herunterladen und installieren. Dieselbe Datei läuft auf dem Fire TV und auf dem Handy.

- **Handy:** APK im Browser öffnen, „Installation aus unbekannten Quellen“ für den Browser erlauben.
- **Fire TV:** Mit der App *Downloader* die Adresse der APK eingeben, oder per ADB: `adb install -r fire-free-player.apk`.
- Prüfsumme: `SHA256SUMS` im selben Release.

Beim ersten Start fragt die App nach der Adresse deines Jellyfin-Servers.

## Bauen

Voraussetzungen: Android SDK (build-tools, eine `platforms/android-*`) und ein JDK 11 oder neuer. Windows mit PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1
```

Vorher einmal `python -I libs/fetch.py` (lädt Media3/ExoPlayer nach `libs/`). Das Ergebnis liegt in `build/fire-free-player.apk`. Beim Bauen laufen die Selbsttests der Logik-Klassen auf der JVM.

Optional, nicht im Repo:
- `jellyfin.local`: eine Zeile mit der Standard-Serveradresse. Ohne die Datei fragt die App danach.
- `tmdb.local`: ein TMDB-API-Schlüssel für die Top-10-Reihen. Ohne Schlüssel gibt es diese Reihen nicht.

Der Signierschlüssel `player.keystore` wird beim ersten Bauen lokal erzeugt und nie hochgeladen.

## Datenschutz

Die App spricht nur mit deinem eigenen Jellyfin-Server und, falls eingerichtet, mit TMDB. Der Jellyfin-Schlüssel steht nur im `Authorization`-Header und wird nie geloggt.

## English summary

Fire Free Player is a lightweight Jellyfin client for Fire TV and Android phones in one APK. It is written in plain Java with Android views, with no Gradle and no AndroidX.

It covers:
- movies and series with direct play or HLS fallback;
- per-series audio and subtitle memory, trickplay and chapters;
- a Spotify-like music player with synced lyrics, queue gestures and in-player music videos;
- a library with smart mixes, playlists, audiobooks and offline downloads.

Build it with `build.ps1` (Android SDK + JDK). It is MIT licensed.
