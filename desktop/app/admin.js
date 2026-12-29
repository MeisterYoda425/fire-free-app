'use strict';
// Server administration, the same pages as on the phone (PhoneAdmin.java, AdminManage.java, AdminForm.java). Administrators only.
// One line per setting: key|label|type|extra, "#" = heading; b switch, i whole number, d decimal, s text, l comma list, p pick one, m pick several, f libraries (AdminLogic.java)
const SPEC = {
POLICY: `#Konto
IsAdministrator|Administrator|b
IsDisabled|Benutzer deaktiviert|b
IsHidden|In der Anmeldeliste verbergen|b
#Zugriff
EnableRemoteAccess|Zugriff von außerhalb des Heimnetzes|b
LoginAttemptsBeforeLockout|Fehlversuche bis zur Sperre (0 = Standard, -1 = nie)|i|-1..1000
MaxActiveSessions|Gleichzeitige Sitzungen (0 = unbegrenzt)|i|0..1000
MaxParentalRating|Höchste Altersfreigabe|p
#Wiedergabe
EnableMediaPlayback|Medien abspielen|b
EnableAudioPlaybackTranscoding|Audio transcodieren|b
EnableVideoPlaybackTranscoding|Video transcodieren|b
EnablePlaybackRemuxing|Remuxing|b
EnableSyncTranscoding|Transcodierung für Downloads/Sync|b
RemoteClientBitrateLimit|Bitratenlimit extern in bit/s (0 = keins)|i|0..1000000000
#Rechte
EnableContentDownloading|Downloads erlauben|b
EnableContentDeletion|Inhalte löschen erlauben|b
EnableRemoteControlOfOtherUsers|Andere Benutzer fernsteuern|b
EnableSharedDeviceControl|Geteilte Geräte steuern|b
EnableLiveTvAccess|Live-TV nutzen|b
EnableLiveTvManagement|Live-TV verwalten|b
#Bibliotheken
EnableAllFolders|Alle Bibliotheken freigeben|b
EnabledFolders|Freigegebene Bibliotheken|f`,
CONFIG: `#Allgemein
ServerName|Servername|s
UICulture|Sprache der Oberfläche (z. B. de-DE)|s
PreferredMetadataLanguage|Metadaten-Sprache (z. B. de)|s
MetadataCountryCode|Metadaten-Land (z. B. DE)|s
QuickConnectAvailable|Quick Connect|b
EnableMetrics|Metriken (Prometheus)|b
#Pfade
CachePath|Cache-Pfad|s
MetadataPath|Metadaten-Pfad|s
#Aufbewahrung
ActivityLogRetentionDays|Aktivitätsprotokoll behalten (Tage)|i|1..36500?
LogFileRetentionDays|Protokolldateien behalten (Tage)|i|1..36500
#Bibliotheken
LibraryScanFanoutConcurrency|Parallele Bibliothekscans (0 = automatisch)|i|0..64
LibraryMetadataRefreshConcurrency|Parallele Metadaten-Aktualisierungen (0 = automatisch)|i|0..64
ParallelImageEncodingLimit|Parallele Bildverarbeitung (0 = automatisch)|i|0..64
EnableNormalizedItemByNameIds|Normalisierte Namens-IDs|b
#Fortsetzen
MinResumePct|Fortsetzen ab (% gesehen)|i|0..100
MaxResumePct|Als gesehen ab (% gesehen)|i|0..100
MinResumeDurationSeconds|Mindestlaufzeit zum Fortsetzen (Sekunden)|i|0..86400
#Sicherheit und Netz
CorsHosts|CORS-Hosts (kommagetrennt)|l
EnableSlowResponseWarning|Warnung bei langsamen Antworten|b
SlowResponseThresholdMs|Schwelle für langsame Antworten (ms)|i|0..600000`,
ENC: `#Hardware
HardwareAccelerationType|Hardwarebeschleunigung|p|none=Keine;vaapi=VAAPI;qsv=Intel QSV;nvenc=NVIDIA NVENC;amf=AMD AMF;v4l2m2m=V4L2;videotoolbox=VideoToolbox;rkmpp=Rockchip
VaapiDevice|VAAPI-Gerät|s
QsvDevice|QSV-Gerät|s
EnableHardwareEncoding|Hardware-Encoding|b
HardwareDecodingCodecs|Hardware-Decoding für Codecs|m|h264=H.264;hevc=HEVC;mpeg2video=MPEG-2;vc1=VC-1;vp8=VP8;vp9=VP9;av1=AV1
EnableDecodingColorDepth10Hevc|HEVC 10-Bit decodieren|b
EnableDecodingColorDepth10Vp9|VP9 10-Bit decodieren|b
EnableEnhancedNvdecDecoder|Erweiterter NVDEC-Decoder|b
PreferSystemNativeHwDecoder|System-Decoder bevorzugen|b
EnableIntelLowPowerH264HwEncoder|Intel Low-Power H.264|b
EnableIntelLowPowerHevcHwEncoder|Intel Low-Power HEVC|b
AllowHevcEncoding|HEVC-Encoding erlauben|b
AllowAv1Encoding|AV1-Encoding erlauben|b
#Transcodierung
EncodingThreadCount|Encoding-Threads (-1 = automatisch)|i|-1..256
TranscodingTempPath|Temporärer Transcodier-Pfad|s
H264Crf|H.264 CRF (niedriger = besser)|i|0..51
H265Crf|H.265 CRF (niedriger = besser)|i|0..51
EncoderPreset|Encoder-Voreinstellung|p|=Automatisch;veryslow=veryslow;slower=slower;slow=slow;medium=medium;fast=fast;faster=faster;veryfast=veryfast;superfast=superfast;ultrafast=ultrafast
DeinterlaceMethod|Deinterlacing|p|yadif=YADIF;bwdif=BWDIF
DeinterlaceDoubleRate|Deinterlacing mit doppelter Rate|b
EnableThrottling|Transcodierung drosseln|b
ThrottleDelaySeconds|Drosseln nach (Sekunden)|i|10..86400
EnableSegmentDeletion|Alte Segmente löschen|b
SegmentKeepSeconds|Segmente behalten (Sekunden)|i|10..86400
EnableSubtitleExtraction|Untertitel extrahieren|b
#Tonemapping
EnableTonemapping|Tonemapping (Software)|b
EnableVppTonemapping|VPP-Tonemapping (Intel)|b
EnableVideoToolboxTonemapping|VideoToolbox-Tonemapping|b
TonemappingAlgorithm|Algorithmus|p|none=Keiner;clip=clip;linear=linear;gamma=gamma;reinhard=reinhard;hable=hable;mobius=mobius;bt2390=bt2390
TonemappingMode|Modus|p|auto=Automatisch;max=max;rgb=rgb;lum=lum;itp=itp
TonemappingRange|Bereich|p|auto=Automatisch;tv=TV;pc=PC
TonemappingDesat|Entsättigung|d|0..10
TonemappingPeak|Spitzenhelligkeit|d|0..10000
TonemappingParam|Parameter|d|0..10
#Audio
EnableAudioVbr|Audio mit variabler Bitrate|b
DownMixAudioBoost|Downmix-Verstärkung|d|0..10
DownMixStereoAlgorithm|Stereo-Downmix|p|None=Keiner;Dave750=Dave750;NightmodeDialogue=Nachtmodus;Rfc7845=RFC 7845;Ac4=AC-4
MaxMuxingQueueSize|Max. Muxing-Warteschlange|i|10..100000`,
NET: `#Adressen
BaseUrl|Basis-URL (Pfad, z. B. /jellyfin)|s
InternalHttpPort|HTTP-Port (intern)|i|1..65535
InternalHttpsPort|HTTPS-Port (intern)|i|1..65535
PublicHttpPort|HTTP-Port (öffentlich)|i|1..65535
PublicHttpsPort|HTTPS-Port (öffentlich)|i|1..65535
#Sicherheit
EnableHttps|HTTPS aktivieren|b
RequireHttps|HTTPS erzwingen|b
CertificatePath|Zertifikatspfad|s
EnableRemoteAccess|Fernzugriff erlauben|b
LocalNetworkSubnets|Lokale Netze (kommagetrennt)|l
LocalNetworkAddresses|Lokale Adressen (kommagetrennt)|l
KnownProxies|Bekannte Proxys (kommagetrennt)|l
#Erkennung
AutoDiscovery|Automatische Erkennung|b
EnableUPnP|UPnP|b
EnableIPv4|IPv4|b
EnableIPv6|IPv6|b
IgnoreVirtualInterfaces|Virtuelle Schnittstellen ignorieren|b
VirtualInterfaceNames|Virtuelle Schnittstellen (kommagetrennt)|l`,
LIBOPT: `#Überwachung
Enabled|Bibliothek aktiv|b
EnableRealtimeMonitor|Änderungen in Echtzeit überwachen|b
AutomaticRefreshIntervalDays|Metadaten automatisch aktualisieren (Tage, 0 = nie)|i|0..3650
#Metadaten
PreferredMetadataLanguage|Metadaten-Sprache (z. B. de)|s
MetadataCountryCode|Metadaten-Land (z. B. DE)|s
SaveLocalMetadata|NFO-Dateien speichern|b
EnableEmbeddedTitles|Eingebettete Titel bevorzugen|b
EnableEmbeddedExtrasTitles|Eingebettete Titel bei Extras|b
EnableEmbeddedEpisodeInfos|Eingebettete Folgeninfos|b
SeasonZeroDisplayName|Name von Staffel 0|s
#Bilder
EnableChapterImageExtraction|Kapitelbilder extrahieren|b
ExtractChapterImagesDuringLibraryScan|Kapitelbilder beim Scan|b
EnableTrickplayImageExtraction|Vorschaubilder (Trickplay) extrahieren|b
ExtractTrickplayImagesDuringLibraryScan|Trickplay beim Scan|b
EnableLUFSScan|Lautheit (LUFS) scannen|b
#Untertitel
SaveSubtitlesWithMedia|Untertitel bei den Medien speichern|b
SaveLyricsWithMedia|Liedtexte bei den Medien speichern|b
SkipSubtitlesIfEmbeddedSubtitlesPresent|Download überspringen, wenn eingebettet|b
RequirePerfectSubtitleMatch|Nur perfekte Untertitel-Treffer|b`,
};

const Admin = (() => {
  const E = encodeURIComponent, num = n => n == null || n < 0 ? '?' : n.toLocaleString('de-DE'), {day, ago} = Logic;
  const same = (a, b) => (a || '').replace(/-/g, '').toLowerCase() === (b || '').replace(/-/g, '').toLowerCase();
  const why = e => e.status === 403 ? 'Dafür fehlt die Berechtigung.' : e.status ? `Fehlgeschlagen (HTTP ${e.status})` : 'Server nicht erreichbar.';
  const total = q => api(`/Items?userId=${S.user}&recursive=true&limit=0&${q}`).then(r => r.TotalRecordCount, () => -1);
  const bytes = b => { let i = 0; while (b >= 1024 && i < 4) { b /= 1024; i++; } return (i ? b.toFixed(1).replace('.', ',') : b) + ' ' + ['B', 'KB', 'MB', 'GB', 'TB'][i]; };
  let admin, body, load, timer, gen = 0, filter = 'Alle', term = '', stat;

  const allowed = () => admin = admin || api('/Users/Me').then(u => Admin.is = u.Policy.IsAdministrator, () => { admin = null; return false; });
  /** Loads the page once more, but never under an open panel or while nobody looks. */
  const again = ms => { clearTimeout(timer); const b = body; timer = setTimeout(() => { if (!b.isConnected) return; if (document.hidden || document.querySelector('dialog[open]')) again(ms); else load().catch(() => again(ms)); }, ms); };
  async function act(method, path, ok, after, data) {
    try { await api(path, {method, body: data}); } catch (e) { return toast(why(e)); }
    toast(ok); if (after) after();
  }
  const reload = () => load().catch(e => toast(why(e)));

  const item = (title, note, value, run, tone) => h(run ? 'button' : 'div', {className: 'set', onclick: run}, h('span', {}, title, note && h('small', {className: tone || ''}, note)), value != null && h('span', {className: 'val'}, value), run && svg('fwd'));
  const meter = (title, value, pct) => h('div', {className: 'set'}, h('span', {}, title, h('span', {className: 'meter'}, bar(Math.max(0, Math.min(100, pct || 0))))), h('span', {className: 'val'}, value));
  const box = (title, ...rows) => { rows = rows.flat().filter(Boolean); return rows.length ? part(title, ...rows) : null; };
  const note = (t, tone) => h('p', {className: 'note ' + (tone || 'mute')}, t);
  const big = pairs => h('div', {className: 'big'}, ...pairs.map(([n, t]) => h('div', {}, h('b', {}, n), h('small', {}, t))));
  const go = (...p) => { location.hash = '#/admin/' + p.map(E).join('/'); };

  // ---------------------------------------------------------------- what runs now
  const title = n => n.SeriesName ? n.SeriesName + ' – ' + n.Name : (n.Artists || [])[0] ? n.Artists[0] + ' – ' + n.Name : n.Name;
  function session(s) {
    const n = s.NowPlayingItem, p = s.PlayState || {}, pos = p.PositionTicks || 0, run = (n || {}).RunTimeTicks || 0, dev = s.DeviceName || 'Gerät';
    const e = item(`${dev} · ${s.UserName}`, [n ? title(n) : s.Client, n && p.IsPaused && 'pausiert', s.TranscodingInfo && 'transcodiert'].filter(Boolean).join(' · '), n && Logic.time(pos / TICKS) + ' / ' + Logic.time(run / TICKS), () => sessionMenu(s, dev));
    if (n && run) e.firstChild.append(h('span', {className: 'meter'}, bar(100 * pos / run)));
    return e;
  }
  function sessionMenu(s, dev) {
    const n = s.NowPlayingItem, p = s.PlayState || {}, at = `/Sessions/${s.Id}/`, soon = () => again(1000), send = (path, t) => act('POST', at + path, t || 'Gesendet', soon);
    const info = [`${s.UserName} · ${s.Client} ${s.ApplicationVersion || ''}`, Logic.ip(s.RemoteEndPoint) && 'IP: ' + Logic.ip(s.RemoteEndPoint), n && (Logic.transcode(s.TranscodingInfo) || 'Direkte Wiedergabe')].filter(Boolean).join('\n');
    menu(dev, info, [n && [p.IsPaused ? 'Fortsetzen' : 'Pausieren', () => send('Playing/PlayPause')],
      n && ['30 Sekunden zurück', () => send('Playing/Seek?seekPositionTicks=' + Math.max(0, p.PositionTicks - 30 * TICKS))], n && ['30 Sekunden vor', () => send('Playing/Seek?seekPositionTicks=' + (p.PositionTicks + 30 * TICKS))],
      ['Nachricht senden', () => enter('Nachricht an ' + dev, {hint: 'Text der Nachricht', yes: 'Senden', max: 200}, t => act('POST', at + 'Message', 'Nachricht gesendet', null, {Header: 'Nachricht vom Administrator', Text: t, TimeoutMs: 15000}))],
      n && ['Wiedergabe stoppen', () => ask('Wiedergabe stoppen?', `Auf „${dev}“ wird die Wiedergabe beendet.`, 'Stoppen', () => send('Playing/Stop', 'Wiedergabe gestoppt')), 'bad'],
      s.DeviceId && s.DeviceId !== S.device && ['Abmelden erzwingen', () => ask('Abmelden erzwingen?', `„${dev}“ wird abgemeldet und muss sich neu anmelden.`, 'Abmelden', () => act('DELETE', '/Devices?id=' + E(s.DeviceId), 'Gerät abgemeldet', soon)), 'bad']]);
  }
  const scan = () => ask('Bibliotheken scannen?', 'Alle Bibliotheken werden jetzt nach Änderungen durchsucht. Das kann dauern und den Server belasten.', 'Scannen', () => act('POST', '/Library/Refresh', 'Scan gestartet', () => again(1500)));
  const LEVEL = {Warning: 'Warnung', Error: 'Fehler', Critical: 'Kritisch', Fatal: 'Kritisch', Debug: 'Debug', Trace: 'Debug'}, severe = l => /^(Error|Critical|Fatal)$/.test(l);
  const event = e => item(e.Name, [day(e.Date), LEVEL[e.Severity] || 'Info', e.ShortOverview].filter(Boolean).join(' · '), null, null, severe(e.Severity) ? 'bad' : '');

  // ---------------------------------------------------------------- tasks
  const STATE = {Completed: 'erfolgreich', Failed: 'fehlgeschlagen'};
  function task(t) {
    const l = t.LastExecutionResult, pct = t.CurrentProgressPercentage, runs = t.State === 'Running', next = t.State === 'Idle' && Logic.nextRun(t.Triggers || [], Date.now(), l && ago(l.EndTimeUtc));
    const info = [runs ? 'Läuft' + (pct != null ? ` · ${Math.round(pct)} %` : '') : t.State === 'Cancelling' ? 'Wird abgebrochen' : l ? `Bereit · zuletzt ${STATE[l.Status] || 'abgebrochen'} (${day(l.EndTimeUtc)}, ${Logic.time((ago(l.EndTimeUtc) - ago(l.StartTimeUtc)) / 1000)})` : 'Bereit · noch nie ausgeführt',
      l && l.Status === 'Failed' && l.ErrorMessage && 'Fehler: ' + l.ErrorMessage.slice(0, 160), next && 'Nächste: ' + day(new Date(next).toISOString())].filter(Boolean).join('\n');
    const e = item(t.Name, info, null, () => taskMenu(t), l && l.Status === 'Failed' ? 'bad' : '');
    if (runs && pct != null) e.firstChild.append(h('span', {className: 'meter'}, bar(pct)));
    return e;
  }
  function taskMenu(t) {
    const tr = t.Triggers || [], id = E(t.Id), H = 3600 * TICKS, soon = () => again(1500), store = l => act('POST', `/ScheduledTasks/${id}/Triggers`, 'Gespeichert', reload, l);
    const pre = [{Type: 'StartupTrigger'}, {Type: 'DailyTrigger', TimeOfDayTicks: 3 * H}, {Type: 'DailyTrigger', TimeOfDayTicks: 2 * H}, {Type: 'IntervalTrigger', IntervalTicks: 6 * H}, {Type: 'IntervalTrigger', IntervalTicks: 12 * H}, {Type: 'WeeklyTrigger', DayOfWeek: 'Monday', TimeOfDayTicks: 2 * H}, {Type: 'WeeklyTrigger', DayOfWeek: 'Sunday', TimeOfDayTicks: 4 * H}];
    menu(t.Name, `${t.Description || ''}\n\nAuslöser: ${tr.map(Logic.trigger).join(', ') || 'keine (nur manuell)'}`.trim(), [
      t.State === 'Idle' ? ['Jetzt ausführen', () => ask(t.Name, 'Diese Aufgabe jetzt ausführen?', 'Ausführen', () => act('POST', '/ScheduledTasks/Running/' + id, 'Aufgabe gestartet', soon))]
        : ['Abbrechen', () => ask(t.Name, 'Die laufende Aufgabe wird abgebrochen.', 'Aufgabe abbrechen', () => act('DELETE', '/ScheduledTasks/Running/' + id, 'Wird abgebrochen', soon)), 'bad'],
      ['Auslöser hinzufügen', () => menu('Auslöser hinzufügen', '', pre.map(p => [Logic.trigger(p), () => store([...tr, p])]))],
      ...tr.map((x, k) => ['Entfernen: ' + Logic.trigger(x), () => ask(t.Name, `Auslöser „${Logic.trigger(x)}“ entfernen?` + (tr.length === 1 ? ' Die Aufgabe läuft danach nur noch manuell.' : ''), 'Entfernen', () => store(tr.filter((_, j) => j !== k))), 'bad'])]);
  }

  // ---------------------------------------------------------------- forms: the whole object goes back with only the changed keys replaced, unknown keys survive
  function form(spec, data, path, {wrap = x => x, warn, lists = {}, lock = [], after = reload} = {}) {
    const made = [], parts = [];
    for (const f of Logic.fields(spec)) {
      if (f.type === 'h') { parts.push([f.label, []]); continue; }
      if (!(f.key in data) && !f.nullable && f.key !== 'MaxParentalRating') continue; // the server leaves out nulls
      const v = data[f.key], opts = lists[f.key] || f.options, disabled = lock.includes(f.key);
      let el, raw;
      if (f.type === 'b') { el = h('input', {type: 'checkbox', className: 'switch', checked: !!v, disabled}); raw = () => el.checked; }
      else if (f.type === 'p') { const c = String(v ?? ''); el = select(c, opts.some(o => o[0] === c) ? opts : [[c, c || '–'], ...opts], () => {}); raw = () => el.value; }
      else if (f.type === 'm' || f.type === 'f') {
        const known = opts.map(([x, t]) => [x, h('input', {type: 'checkbox', checked: (v || []).some(y => same(x, y))}), t]);
        el = h('div', {className: 'many'}, ...known.map(([, c, t]) => h('label', {}, c, t)));
        raw = () => [...(v || []).filter(y => !opts.some(o => same(o[0], y))), ...known.filter(k => k[1].checked).map(k => k[0])];
      } else if (f.key === 'Overview') { el = h('textarea', {className: 'field', rows: 6, value: v || ''}); raw = () => el.value;
      } else { const n = /[id]/.test(f.type); el = h('input', {className: 'field', type: n ? 'number' : 'text', value: v == null ? '' : Array.isArray(v) ? v.join(', ') : v, ...(n && {min: f.min, max: f.max, step: f.type === 'i' ? 1 : 'any', required: !f.nullable}), ...(/^(Server)?Name$/.test(f.key) && {required: true})}); raw = () => el.value; }
      made.push({f, raw, was: JSON.stringify(raw())});
      parts.at(-1)[1].push(h(f.type === 'm' || f.type === 'f' ? 'div' : 'label', {className: 'set'}, h('span', {}, f.label), el));
    }
    const changed = () => made.filter(m => JSON.stringify(m.raw()) !== m.was), save = h('button', {className: 'pill on', disabled: true}, 'Speichern');
    const check = () => { save.disabled = !changed().length; };
    return h('form', {oninput: check, onchange: check, onsubmit: e => {
      e.preventDefault();
      const l = changed(), out = {...data}, send = () => act('POST', path, 'Gespeichert', after, wrap(out));
      for (const m of l) out[m.f.key] = Logic.value(m.f, m.raw(), data[m.f.key]);
      const w = l.some(m => m.f.key === 'CorsHosts') ? 'Ohne „*“ oder die Adresse dieser App bei den CORS-Hosts kann Fire Free am PC den Server nicht mehr erreichen.' : warn;
      w ? ask('Änderungen speichern?', w, 'Speichern', send) : send();
    }}, ...parts.map(([t, rows]) => box(t, rows)).filter(Boolean), h('div', {className: 'save'}, save));
  }

  // ---------------------------------------------------------------- libraries
  const KINDS = [['movies', 'Filme'], ['tvshows', 'Serien'], ['music', 'Musik'], ['musicvideos', 'Musikvideos'], ['homevideos', 'Heimvideos'], ['books', 'Bücher'], ['boxsets', 'Sammlungen'], ['', 'Gemischt']];
  const COUNT = {movies: ['Movie', 'Filme'], tvshows: ['Episode', 'Folgen'], music: ['Audio', 'Titel'], musicvideos: ['MusicVideo', 'Musikvideos'], books: ['Book,AudioBook', 'Bücher']};
  const libName = t => /[/\\:*?"<>|]/.test(t) ? 'Keine Zeichen wie / \\ : * ? " < > |' : '';
  /** Folder of the server's file system. */
  async function folder(path, chosen) {
    const l = await api(`/Environment/DirectoryContents?path=${E(path)}&includeFiles=false&includeDirectories=true`).catch(() => null), up = Logic.parent(path);
    menu('Ordner wählen', path + (l ? '' : '\nOrdner konnten nicht gelesen werden'), [['Diesen Ordner wählen', () => chosen(path), 'ok'],
      ['Pfad eintippen', () => enter('Pfad auf dem Server', {hint: '/data/Filme', yes: 'Übernehmen', max: 1024, check: t => Logic.validPath(t) ? '' : 'Ein absoluter Pfad, z. B. /data/Filme'}, chosen)],
      up && ['Eine Ebene hoch', () => folder(up, chosen)], ...(l || []).filter(x => x.Path).sort((a, b) => a.Name.localeCompare(b.Name)).map(x => [x.Name, () => folder(x.Path, chosen)])]);
  }
  function libMenu(l) {
    const n = l.Name, V = '/Library/VirtualFolders', refresh = (m, x) => `/Items/${l.ItemId}/Refresh?recursive=true&metadataRefreshMode=${m}&imageRefreshMode=${m}${x}`;
    menu(n, '', [['Scannen', () => ask(n, 'Nach neuen und geänderten Dateien suchen?', 'Scannen', () => act('POST', refresh('Default', ''), 'Scan gestartet'))],
      ['Metadaten komplett neu laden', () => ask(n, 'Alle Metadaten und Bilder werden neu von den Quellen geladen. Das dauert lange und belastet den Server.', 'Komplett neu laden', () => act('POST', refresh('FullRefresh', '&replaceAllMetadata=false'), 'Aktualisierung gestartet')), 'bad'],
      ['Optionen', () => go('lib', l.ItemId)],
      ['Umbenennen', () => enter('Bibliothek umbenennen', {value: n, yes: 'Umbenennen', check: libName}, t => t !== n && act('POST', `${V}/Name?name=${E(n)}&newName=${E(t)}&refreshLibrary=true`, 'Umbenannt', reload))],
      ['Ordner hinzufügen', () => folder('/', p => act('POST', V + '/Paths?refreshLibrary=true', 'Ordner hinzugefügt', reload, {Name: n, PathInfo: {Path: p}}))],
      ...(l.Locations || []).map(p => ['Ordner entfernen: ' + p, () => ask(n, `Der Ordner „${p}“ wird aus der Bibliothek genommen (die Dateien bleiben liegen).`, 'Ordner entfernen', () => act('DELETE', `${V}/Paths?name=${E(n)}&path=${E(p)}&refreshLibrary=true`, 'Ordner entfernt', reload)), 'bad']),
      ['Bibliothek entfernen', () => enter(`„${n}“ entfernen?`, {note: 'Die Bibliothek verschwindet samt ihren Metadaten aus Jellyfin. Die Dateien selbst bleiben liegen. Tippe zum Bestätigen den Namen ein.', hint: n, yes: 'Entfernen', check: t => t === n ? '' : 'Der Name stimmt nicht'},
        () => act('DELETE', `${V}?name=${E(n)}&refreshLibrary=true`, 'Bibliothek entfernt', reload)), 'bad']]);
  }
  const addLib = () => menu('Art der Bibliothek', '', KINDS.map(([type, kind]) => [kind, () => enter('Name der Bibliothek', {value: kind, yes: 'Weiter', check: libName}, n => folder('/', p =>
    act('POST', `/Library/VirtualFolders?name=${E(n)}${type && '&collectionType=' + type}&refreshLibrary=true`, 'Bibliothek angelegt', reload, {LibraryOptions: {PathInfos: [{Path: p}]}})))]));

  // ---------------------------------------------------------------- users
  function userMenu(u) {
    const p = u.Policy || {}, id = E(u.Id), n = u.Name, other = !same(u.Id, S.user), yes = b => b ? 'ja' : 'nein', secret = {type: 'password', max: 256};
    /** Fresh rights from the server, one of them changed. */
    const flip = async (k, v) => { try { const f = (await api('/Users/' + id)).Policy; await act('POST', `/Users/${id}/Policy`, 'Gespeichert', reload, {...f, [k]: v}); } catch (e) { toast(why(e)); } };
    menu(n, [`Letzte Anmeldung: ${day(u.LastLoginDate)}`, `Letzte Aktivität: ${day(u.LastActivityDate)}`, `Administrator: ${yes(p.IsAdministrator)} · Deaktiviert: ${yes(p.IsDisabled)}`, `Zugriff von außen: ${yes(p.EnableRemoteAccess)} · Downloads: ${yes(p.EnableContentDownloading)}`, `Altersfreigabe: ${p.MaxParentalRating == null ? 'keine Begrenzung' : 'Stufe ' + p.MaxParentalRating}`, !other && 'Das ist dein Konto.'].filter(Boolean).join('\n'), [
      ['Rechte und Zugriff bearbeiten', () => go('policy', u.Id)],
      ['Umbenennen', () => enter('Benutzer umbenennen', {value: n, yes: 'Umbenennen'}, async t => { if (t === n) return; try { await act('POST', '/Users?userId=' + id, 'Umbenannt', reload, {...await api('/Users/' + id), Name: t}); } catch (e) { toast(why(e)); } })],
      ...(other ? [['Passwort setzen', () => enter('Neues Passwort für ' + n, {...secret, yes: 'Setzen'}, t => act('POST', `/Users/${id}/Password`, 'Passwort gesetzt', null, {NewPw: t, ResetPassword: false}))],
        [p.IsDisabled ? 'Benutzer aktivieren' : 'Benutzer deaktivieren', () => ask(n, p.IsDisabled ? 'Der Benutzer kann sich wieder anmelden.' : 'Der Benutzer wird gesperrt und kann sich nicht mehr anmelden.', p.IsDisabled ? 'Aktivieren' : 'Deaktivieren', () => flip('IsDisabled', !p.IsDisabled)), p.IsDisabled ? '' : 'bad'],
        [p.EnableContentDownloading ? 'Downloads sperren' : 'Downloads erlauben', () => flip('EnableContentDownloading', !p.EnableContentDownloading)],
        ['Passwort entfernen', () => ask(n, 'Das Passwort wird gelöscht. Der Benutzer kann sich danach ohne Passwort anmelden.', 'Passwort entfernen', () => act('POST', `/Users/${id}/Password`, 'Passwort entfernt', null, {ResetPassword: true})), 'bad'],
        ['Benutzer löschen', () => ask(`„${n}“ löschen?`, 'Der Benutzer mit allen Einstellungen und Wiedergabeständen wird gelöscht. Das lässt sich nicht rückgängig machen.', 'Endgültig löschen', () => act('DELETE', '/Users/' + id, 'Benutzer gelöscht', reload)), 'bad']] : [])]);
  }
  const addUser = () => enter('Neuer Benutzer', {hint: 'Name', yes: 'Weiter'}, n => enter('Passwort für ' + n, {type: 'password', max: 256, yes: 'Anlegen'}, t => act('POST', '/Users/New', 'Benutzer angelegt', reload, {Name: n, Password: t})));

  // ---------------------------------------------------------------- plugins
  const PLUGIN = {Active: 'Aktiv', Disabled: 'Deaktiviert', Restart: 'Neustart nötig', NotSupported: 'Nicht unterstützt', Malfunctioned: 'Fehlerhaft', Superseded: 'Ersetzt'};
  const latest = k => (k.versions || []).reduce((b, v) => !b || Logic.newer(b, v.version) ? v.version : b, '');
  const install = (k, version) => {
    const v = (k.versions || []).find(x => (!version || x.version === version) && x.repositoryUrl);
    act('POST', `/Packages/Installed/${E(k.name)}?assemblyGuid=${E(k.guid)}${version ? '&version=' + E(version) : ''}${v ? '&repositoryUrl=' + E(v.repositoryUrl) : ''}`, 'Installation gestartet, danach ist ein Neustart nötig', reload);
  };
  const RESTART = ' Der Server muss danach neu gestartet werden.';
  function pluginMenu(x, page, pkg, neu) {
    const path = `/Plugins/${E(x.Id)}/${E(x.Version)}`;
    menu(x.Name, `${x.Description || ''}\nVersion ${x.Version} · ${PLUGIN[x.Status] || x.Status}`.trim(), [page && ['Einstellungen', () => web('configurationpage?name=' + E(page))],
      neu && [`Auf Version ${neu} aktualisieren`, () => ask(x.Name, 'Die neue Version wird heruntergeladen.' + RESTART, 'Aktualisieren', () => install(pkg, neu))],
      x.Status === 'Active' && ['Deaktivieren', () => ask(x.Name, 'Das Plugin wird abgeschaltet.' + RESTART, 'Deaktivieren', () => act('POST', path + '/Disable', 'Deaktiviert, Neustart nötig', reload))],
      x.Status === 'Disabled' && ['Aktivieren', () => act('POST', path + '/Enable', 'Aktiviert, Neustart nötig', reload)],
      x.CanUninstall !== false && ['Deinstallieren', () => ask(`„${x.Name}“ deinstallieren?`, 'Das Plugin wird vom Server entfernt.' + RESTART, 'Deinstallieren', () => act('DELETE', path, 'Deinstalliert, Neustart nötig', reload)), 'bad']]);
  }
  function packageMenu(k, have) {
    const neu = latest(k), TRUST = ' Plugins laufen mit voller Server-Berechtigung: nur Quellen nutzen, denen du vertraust.';
    menu(k.name, `${k.description || k.overview || ''}\nNeueste Version: ${neu}${have ? ' · installiert: ' + have : ''}`.trim(), [
      !have && ['Installieren', () => ask(k.name, 'Das Plugin wird heruntergeladen und installiert.' + RESTART + TRUST, 'Installieren', () => install(k))],
      have && Logic.newer(have, neu) && [`Auf ${neu} aktualisieren`, () => ask(k.name, 'Die neue Version wird installiert.' + RESTART, 'Aktualisieren', () => install(k))],
      (k.versions || []).length > 1 && ['Bestimmte Version wählen', () => menu(k.name, 'Versionen', k.versions.slice(0, 15).map(v => [v.version, () => ask(`${k.name} ${v.version}`, 'Diese Version installieren?' + RESTART + TRUST, 'Installieren', () => install(k, v.version))]))]]);
  }

  // ---------------------------------------------------------------- the pages; each returns its elements
  const POWER = (t, text, yes, path, ok) => item(t, text[0], null, () => ask(t + '?', text[1], yes, async () => { try { await api(path, {method: 'POST'}); toast(ok); } catch (e) { toast(e.status ? why(e) : 'Keine Antwort: bitte prüfen, ob der Server reagiert hat.'); } }), 'bad');
  let extra = false, kind = '', fresh = '';
  const gone = new Set(); // deleted here; the report on the server is up to an hour old
  /** The finished report, or what to show meanwhile. */
  async function report(what) {
    const neu = fresh === what; fresh = '';
    const r = await Ext.json('/api/' + what + (neu ? '?neu=1' : '')).catch(() => null);
    if (r && r.status === 'fertig') return r;
    if (r && r.status === 'läuft') { again(3000); return [note('Der Server rechnet. Das kann eine Weile dauern …')]; }
    return [note('Der Bericht ließ sich nicht erstellen.', 'bad'), h('div', {className: 'head'}, pill('Erneut versuchen', reload, true))];
  }
  const again2 = (what, r) => h('div', {className: 'head'}, h('small', {}, 'Stand ' + new Date(r.stand * 1000).toLocaleTimeString('de-DE', {hour: '2-digit', minute: '2-digit'})), pill('Neu berechnen', () => { fresh = what; gone.clear(); reload(); }));
  const entry = (x, type, what, group) => menu(x.name, x.von || x.pfad || '', [
    ['Zum Titel', async () => { const i = type === 'Audio' && await get(`/Items/${x.id}?userId=${S.user}`); open({Id: i && i.AlbumId || x.id}); }],
    ['Bearbeiten', () => edit({Id: x.id, Name: x.name, Type: type})],
    /^(Movie|Series|Episode|Audio)$/.test(type) && ['Löschen', () => erase(x, type, what, group), 'bad']]);
  /** One item as it is on the server now; null when it is gone. */
  const now = id => api(`/Items/${id}?userId=${S.user}&fields=CanDelete,MediaSources,Path`).catch(e => { if (e.status === 404) return null; throw e; });
  const sizeOf = i => (i.MediaSources || []).reduce((n, m) => n + (m.Size || 0), 0);
  /** Everything the question shows, read fresh. `no`: why it must not be deleted; `old`: the list is outdated. */
  async function facts(x, type, group) {
    const i = await now(x.id);
    if (!Logic.sameTitle(x, type, i)) return {no: i ? 'Der Titel wurde inzwischen geändert. Die Liste wird neu geladen.' : 'Den Titel gibt es nicht mehr. Die Liste wird neu geladen.', old: true};
    // CanDelete first, because a refused delete answers like a lost sign-in
    if (!i.CanDelete) return {no: 'Löschen ist für dein Konto nicht erlaubt (Benutzer → Rechte → Inhalte löschen).'};
    let size = sizeOf(i), count = 0, keeps = [];
    if (type === 'Series') {
      const eps = (await api(`/Items?userId=${S.user}&parentId=${x.id}&recursive=true&includeItemTypes=Episode&fields=MediaSources`, {raw: true})).Items.filter(sizeOf);
      size = eps.reduce((n, e) => n + sizeOf(e), 0); count = eps.length;
    }
    if (group) {
      keeps = Logic.otherCopies(i, await Promise.all(group.filter(o => o.id !== x.id).map(o => now(o.id))));
      if (!keeps.length) return {no: 'Nicht gelöscht: Es gibt keine andere Kopie mit eigener Datei mehr.', old: true};
    }
    const name = (type === 'Episode' ? `${i.SeriesName || ''} S${i.ParentIndexNumber ?? '?'} F${i.IndexNumber ?? '?'} · ` : '') + i.Name + (i.ProductionYear ? ` (${i.ProductionYear})` : '');
    const kind = {Movie: 'Film', Series: 'Serie', Episode: 'Folge', Audio: 'Lied'}[type], keep = keeps[0];
    return {name, text: [`${kind}. ${size ? 'Größe: ' + bytes(size) : 'Größe unbekannt'}.`, type === 'Series' && `Die ganze Serie mit ${count} Folgen.`, i.Path && `Datei: ${i.Path}.`,
      keep && `Diese Kopie bleibt: ${keep.Path || keep.MediaSources[0].Path} (${bytes(sizeOf(keep))})${keeps.length > 1 ? ` und ${keeps.length - 1} weitere` : ''}.`,
      'Jellyfin löscht vom Datenträger, bei eigenem Ordner den ganzen Ordner. Das lässt sich nicht rückgängig machen.'].filter(Boolean).join(' ')};
  }
  /** Jellyfin's own delete, as for playlists. Checked before the question and once more before the request. */
  async function erase(x, type, what, group) {
    const renew = () => { fresh = what; gone.clear(); reload(); };
    const check = async () => {
      const f = await facts(x, type, group).catch(e => ({no: why(e)}));
      if (f.no) { toast(f.no); if (f.old) renew(); return null; }
      return f;
    };
    const f = await check();
    if (!f) return;
    ask(`„${f.name}“ löschen?`, f.text, 'Löschen', async () => {
      const g = await check();
      if (!g) return;
      if (g.name !== f.name || g.text !== f.text) { toast('Inzwischen hat sich etwas geändert. Nichts gelöscht.'); return renew(); }
      act('DELETE', '/Items/' + x.id, 'Gelöscht', () => { gone.add(x.id); pages.ix = null; reload(); });
    });
  }
  const views = {
    async dash() {
      const r = await Promise.all(['/System/Info', '/Items/Counts', '/Sessions?activeWithinSeconds=900', '/ScheduledTasks', '/System/ActivityLog/Entries?limit=5'].map(p => api(p).catch(e => e)));
      if (r.every(x => x instanceof Error)) throw r[0];
      const [i, c, s, t, a] = r.map(x => x instanceof Error ? null : x), users = (s || []).filter(x => x.UserName), play = users.filter(x => x.NowPlayingItem);
      again(10000);
      return [i && box('', item(i.ServerName, 'Jellyfin ' + i.Version, i.HasUpdateAvailable ? 'Update verfügbar' : null)),
        c && big([[num(c.MovieCount), 'Filme'], [num(c.SeriesCount), 'Serien'], [num(c.SongCount), 'Lieder'], [num(users.length), 'Aktive Sitzungen']]),
        box('', item('Bibliotheken scannen', 'Sucht nach neuen und geänderten Dateien', null, scan)),
        s && box('Läuft gerade', play.length ? play.map(session) : item('Gerade läuft nichts')),
        box('Laufende Aufgaben', (t || []).filter(x => x.State !== 'Idle').map(task)),
        a && box('Letzte Aktivität', a.Items.map(event), item('Alle anzeigen', null, null, () => go('care', 'activity'))),
        box('Verwalten', Object.entries(GROUPS).map(([k, [n, tabs]]) => item(n, tabs.filter(shown).map(x => NAMES[x]).join(', '), null, () => go(k)))),
        box('', item('Im Jellyfin-Dashboard öffnen', null, null, () => web('dashboard')))];
    },
    // ---- the two reports of the server's own service; deleting only one by one, asked with name and size
    async space() {
      const r = await report('platz');
      if (!r.status) return r;
      const seen = x => x.zuletzt ? 'Zuletzt gesehen am ' + new Date(Logic.ago(x.zuletzt)).toLocaleDateString('de-DE') : x.gesehen ? 'Gesehen, Datum unbekannt' : 'Nie gesehen';
      const list = (title, total, l, type) => box(`${title} · zusammen ${bytes(total)}`, l.filter(x => !gone.has(x.id)).map(x => item(x.name + (x.jahr ? ` (${x.jahr})` : ''), [x.folgen && x.folgen + ' Folgen', seen(x)].filter(Boolean).join(' · '), bytes(x.bytes), () => entry(x, type, 'platz'))));
      return [again2('platz', r), list('Filme', r.filme_bytes, r.filme, 'Movie'), list('Serien', r.serien_bytes, r.serien, 'Series')];
    },
    /** The switches of our own service; what changes files asks twice, as on its status page. */
    async service() {
      const r = await Ext.json('/api/einstellungen').catch(e => e.status === 404 ? {old: true} : null);
      if (!r || r.old) return [note(r ? 'Der Dienst auf dem Server ist zu alt dafür. Nach seinem nächsten Update stehen die Schalter hier.' : 'Der Dienst antwortet nicht.', r ? '' : 'bad')];
      const groups = {}, name = f => f.name.replace(/^· /, '');
      const set = async (f, wert, bestaetigt) => {
        try { toast((await Ext.json('/api/einstellungen', {method: 'POST', body: {id: f.key, wert, bestaetigt}})).text); }
        catch (e) { if (e.status === 428) return ask(name(f), e.text, 'Einschalten', () => set(f, wert, true)); toast(e.text || 'Das hat nicht geklappt.'); }
        reload();
      };
      for (const f of r.funktionen) {
        const s = select(f.wert, f.art === 'p' ? [['aus', 'Aus'], ['probelauf', 'Probelauf'], ['an', 'An']] : [['aus', 'Aus'], ['an', 'An']], v => { s.value = f.wert; set(f, v); });
        s.disabled = f.fest;
        (groups[f.gruppe] = groups[f.gruppe] || []).push(h('label', {className: 'set'}, h('span', {}, name(f), h('small', {}, [f.hilfe, f.fest && 'Auf dem Server fest eingestellt.', f.spaeter && 'Gilt ab dem nächsten Durchlauf.'].filter(Boolean).join(' '))), s));
      }
      return [note('Diese Schalter steuern den Dienst neben Jellyfin. „Probelauf“ ändert keine Dateien, sondern schreibt nur ins Protokoll, was er tun würde.'), ...Object.entries(groups).map(([g, l]) => box(g, l))];
    },
    async check() {
      const r = await report('check');
      if (!r.status) return r;
      const KINDS = {ohne_cover: 'Ohne Cover', ohne_liedtext: 'Ohne Liedtext', dubletten: 'Doppelt', falsche_staffel: 'Falsche Staffel', ...(r.kaputte_videos && {kaputte_videos: 'Kaputte Videos'})}, part = KINDS[kind] ? kind : 'ohne_cover', {anzahl, liste} = r[part];
      const line = (x, group) => item(x.name, [x.von, part === 'falsche_staffel' && `Steht in Staffel ${x.staffel}, ${x.dateiname != null && x.dateiname !== x.staffel ? 'Dateiname sagt ' + x.dateiname : 'Ordner sagt ' + x.ordner}`, x.grund, x.pfad].filter(Boolean).join('\n'), x.bytes ? bytes(x.bytes) : null, part === 'kaputte_videos' ? null : () => entry(x, x.art, 'check', group));
      const left = l => l.filter(x => !gone.has(x.id));
      return [again2('check', r), h('div', {className: 'head'}, ...Object.entries(KINDS).map(([k, n]) => pill(`${n} (${num(r[k].anzahl)})`, () => { kind = k; reload(); }, k === part))),
        anzahl > liste.length && note(`Die ersten ${num(liste.length)} von ${num(anzahl)}.`),
        part === 'kaputte_videos' && note(`Geprüfte Dateien: ${num(r[part].geprueft)}`),
        !anzahl && r[part].geprueft !== 0 && note('Hier ist alles in Ordnung.', 'ok'),
        ...(part === 'dubletten' ? liste.filter(g => left(g).length > 1).map(g => box(g[0].name, left(g).map(x => line(x, g)))) : [box(KINDS[part], left(liste).map(x => line(x)))])];
    },
    async libs() {
      const l = await api('/Library/VirtualFolders'), n = await Promise.all(l.map(x => COUNT[x.CollectionType] ? total(`parentId=${x.ItemId}&includeItemTypes=${COUNT[x.CollectionType][0]}`) : -1));
      return [box('', item('Bibliothek hinzufügen', null, null, addLib), item('Alle scannen', 'Sucht nach neuen und geänderten Dateien', null, scan)),
        box('Bibliotheken', l.map((x, k) => item(x.Name, [[(KINDS.find(y => y[0] === x.CollectionType) || KINDS[7])[1], n[k] >= 0 && `${num(n[k])} ${COUNT[x.CollectionType][1]}`].filter(Boolean).join(' · '), ...(x.Locations || [])].join('\n'), null, x.ItemId ? () => libMenu(x) : null)))];
    },
    async stats() {
      const u = 'userId=' + S.user, none = () => null, now = Date.now(), iso = d => new Date(now - d * 864e5).toISOString().slice(0, 19) + 'Z';
      const hours = type => api(`/Items?${u}&recursive=true&includeItemTypes=${type}&limit=3000&enableImages=false&enableUserData=false`).then(r => { const sum = r.Items.reduce((x, i) => x + (i.RunTimeTicks || 0), 0), n = r.Items.length, all = r.TotalRecordCount, std = Math.floor((all > n && n ? sum / n * all : sum) / TICKS / 3600); return (all > n ? 'ca. ' : '') + num(std) + ' Std.' + (std >= 48 ? ` (${num(Math.floor(std / 24))} Tage)` : ''); }, () => '–');
      // minDateCreated is ignored by Jellyfin 10.11: count the newest. shortcut: looks at the newest 10000 only, page further if that ever matters
      const added = types => api(`/Items?${u}&recursive=true&includeItemTypes=${types}&sortBy=DateCreated&sortOrder=Descending&fields=DateCreated&enableImages=false&enableUserData=false&limit=10000`).then(r => [7, 30].map(d => r.Items.filter(i => i.DateCreated >= iso(d)).length), () => [-1, -1]);
      const best = (path, count) => api(path).then(r => r.Items.map(i => [i.Name, count(i)]).filter(x => x[1]).sort((a, b) => b[1] - a[1]).slice(0, 8), () => []);
      stat = stat || Promise.all([api('/Items/Counts'), Promise.all(['Movie', 'Episode', 'Audio'].map(hours)), added('Movie,Episode'), added('Audio'),
        api('/Users').then(l => Promise.all(l.slice(0, 10).map(async x => { const q = (t, y) => api(`/Items?userId=${x.Id}&recursive=true&limit=0&${t}`).then(r => r.TotalRecordCount, () => -1), v = 'includeItemTypes=Movie,Episode&'; return [x.Name, ...await Promise.all([q(v + 'isPlayed=true'), q('filters=IsFavorite'), q(v + 'filters=IsResumable')])]; })), none),
        best(`/Genres?${u}&includeItemTypes=Movie,Series&recursive=true&fields=ItemCounts&enableImages=false`, i => (i.MovieCount || 0) + (i.SeriesCount || 0)), best(`/Artists/AlbumArtists?${u}&recursive=true&fields=ItemCounts&enableImages=false&limit=3000`, i => i.SongCount || 0),
        Promise.all([total('includeItemTypes=Movie'), total('includeItemTypes=Movie&is4K=true'), total('includeItemTypes=Movie,Series'), total('includeItemTypes=Movie,Series&imageTypes=Primary')]),
        api('/System/ActivityLog/Entries?limit=1000&minDate=' + iso(7)).then(r => r.Items.filter(e => /^(Video|Audio)Playback$/.test(e.Type)), none), api('/System/Info/Storage').catch(none)]);
      let r;
      try { r = await stat; } catch (e) { stat = null; throw e; }
      const [c, h3, nv, na, users, genres, artists, [films, k4, all, pics], plays, st] = r, share = (a, b) => `${num(a)} (${b > 0 ? Math.round(100 * a / b) : 0} %)`, line = (a, b) => item(a, null, b);
      const ranks = (l, unit) => l.map(([n, v]) => meter(n, `${num(v)} ${unit}`, 100 * v / l[0][1])), space = f => f && f.FreeSpace >= 0 ? `${bytes(f.FreeSpace)} frei von ${bytes(f.FreeSpace + f.UsedSpace)}` : '?', today = new Date().setHours(0, 0, 0, 0);
      return [big([[num(c.MovieCount), 'Filme'], [num(c.SeriesCount), 'Serien'], [num(c.EpisodeCount), 'Folgen'], [num(c.SongCount), 'Lieder']]), box('', line('Alben', num(c.AlbumCount)), line('Musikvideos', num(c.MusicVideoCount)), line('Bücher', num(c.BookCount))),
        box('Gesamtlaufzeit', ['Filme', 'Folgen', 'Musik'].map((t, k) => line(t, h3[k]))), box('Neu hinzugefügt', line('Filme und Folgen, 7 Tage', num(nv[0])), line('Filme und Folgen, 30 Tage', num(nv[1])), line('Lieder, 7 Tage', num(na[0])), line('Lieder, 30 Tage', num(na[1]))),
        box('Nutzung je Benutzer', (users || []).map(x => item(x[0], `Gesehen: ${num(x[1])} · Favoriten: ${num(x[2])} · Angefangen: ${num(x[3])}`))), box('Top-Genres (Filme und Serien)', ranks(genres, 'Titel')), box('Top-Künstler (nach Liedern)', ranks(artists, 'Lieder')),
        box('Qualität', k4 >= 0 && meter('Filme in 4K', share(k4, films), 100 * k4 / films), all >= 0 && pics >= 0 && meter('Ohne Cover (Filme und Serien)', share(all - pics, all), 100 * (all - pics) / all)),
        plays && box('Wiedergaben', line('Heute', num(plays.filter(e => ago(e.Date) >= today).length)), line('Letzte 7 Tage', num(plays.length))),
        st && box('Speicher', line('Programmdaten', space(st.ProgramDataFolder)), (st.Libraries || []).filter(l => (l.Folders || []).length).map(l => line(l.Name, space(l.Folders[0])))),
        box('', item('Neu berechnen', null, null, () => { stat = null; reload(); }))];
    },
    async users() { return [box('', item('Benutzer anlegen', null, null, addUser)), box('Benutzer', (await api('/Users')).map(u => item(u.Name, `Zuletzt aktiv: ${day(u.LastActivityDate)}${u.Policy.IsDisabled ? ' · deaktiviert' : ''}`, u.Policy.IsAdministrator ? 'Administrator' : null, () => userMenu(u))))]; },
    async policy(id) {
      const [u, f, r] = await Promise.all([api('/Users/' + E(id)), api('/Library/VirtualFolders'), api('/Localization/ParentalRatings').catch(() => [])]), self = same(id, S.user), seen = new Set();
      const ages = r.map(x => [String(x.Value ?? 0), x.Name]).sort((a, b) => a[0] - b[0]).filter(x => !seen.has(x[0]) && seen.add(x[0]));
      return [note(u.Name), self && note('Das ist dein eigenes Konto: Administrator-Recht und Aktivierung sind gesperrt, damit du dich nicht aussperrst.', 'bad'),
        form(SPEC.POLICY, u.Policy, `/Users/${E(id)}/Policy`, {lists: {MaxParentalRating: [['', 'Keine Begrenzung'], ...ages], EnabledFolders: f.map(x => [x.ItemId, x.Name])}, lock: self ? ['IsAdministrator', 'IsDisabled'] : []})];
    },
    async lib(id) {
      const l = (await api('/Library/VirtualFolders')).find(x => same(x.ItemId, id));
      return l ? [note(l.Name), form(SPEC.LIBOPT, l.LibraryOptions, '/Library/VirtualFolders/LibraryOptions', {wrap: o => ({Id: l.ItemId, LibraryOptions: o})})] : [note('Diese Bibliothek gibt es nicht mehr.', 'bad')];
    },
    async devices() {
      const l = (await api('/Devices')).Items;
      return [box('Geräte', l.map(d => { const own = d.Id === S.device, n = d.Name || 'Gerät'; return item(n + (own ? ' (dieses Gerät)' : ''), `${d.AppName || ''} ${d.AppVersion || ''}\n${d.LastUserName || '?'} · zuletzt ${day(d.DateLastActivity)}`, null, own ? null : () => ask(n, 'Das Gerät wird abgemeldet und aus der Liste entfernt. Es muss sich neu anmelden.', 'Gerät entfernen', () => act('DELETE', '/Devices?id=' + E(d.Id), 'Gerät entfernt', reload))); })) || note('Keine Geräte.')];
    },
    async sessions() { const l = (await api('/Sessions?activeWithinSeconds=900')).filter(s => s.UserName); again(10000); return [box('Sitzungen', l.map(session)) || note('Keine aktive Sitzung in den letzten 15 Minuten.')]; },
    async plugins() {
      const [p, i, cfg, pk] = await Promise.all([api('/Plugins'), api('/System/Info'), api('/web/ConfigurationPages').catch(() => []), api('/Packages').catch(() => [])]);
      return [box('Server', item('Version', null, i.Version), item('Server-Update', null, i.HasUpdateAvailable ? 'Verfügbar' : i.HasUpdateAvailable === false ? 'Aktuell' : 'Unbekannt')),
        box('Installiert', p.map(x => { const k = pk.find(y => same(y.guid, x.Id)), v = k && latest(k), neu = v && Logic.newer(x.Version, v) ? v : null, page = (cfg.find(y => same(y.PluginId, x.Id)) || {}).Name;
          return item(x.Name, [PLUGIN[x.Status] || x.Status, neu && 'Update ' + neu].filter(Boolean).join(' · '), x.Version, () => pluginMenu(x, page, k, neu), /^(Active|Disabled)$/.test(x.Status) ? '' : 'bad'); })) || note('Keine Plugins installiert.'), note('Änderungen an Plugins wirken erst nach einem Neustart des Servers (Wartung).')];
    },
    async catalog() {
      const [pk, p] = await Promise.all([api('/Packages'), api('/Plugins')]), out = h('div'), box1 = h('input', {type: 'search', className: 'field', placeholder: 'Plugins suchen', ariaLabel: 'Plugins suchen', value: term, oninput: () => fill()});
      const fill = () => {
        term = box1.value;
        const q = term.trim().toLowerCase(), l = pk.filter(k => `${k.name} ${k.category} ${k.overview}`.toLowerCase().includes(q)).sort((a, b) => a.name.localeCompare(b.name));
        out.replaceChildren(box('', l.map(k => { const have = (p.find(x => same(x.Id, k.guid)) || {}).Version, neu = latest(k); return item(k.name, [k.category, k.owner].filter(Boolean).join(' · ') + '\n' + (k.overview || '').slice(0, 140), !have ? neu : Logic.newer(have, neu) ? 'Update' : 'Installiert', () => packageMenu(k, have)); })) || note('Nichts gefunden.'));
      };
      fill();
      return [box1, out];
    },
    async repos() {
      const l = await api('/Repositories'), store = (x, ok) => act('POST', '/Repositories', ok, reload, x);
      return [box('', item('Repository hinzufügen', null, null, () => enter('Name des Repositories', {hint: 'Name', yes: 'Weiter'}, n => enter('Adresse des Repositories', {hint: 'https://…/manifest.json', yes: 'Hinzufügen', max: 1024, check: t => /^https?:\/\/\S+$/i.test(t) ? '' : 'Eine Adresse mit http:// oder https://'}, u => store([...l, {Name: n, Url: u, Enabled: true}], 'Repository hinzugefügt'))))),
        box('Repositories', l.map((r, k) => item(r.Name, r.Url, r.Enabled ? 'An' : 'Aus', () => menu(r.Name, r.Url, [[r.Enabled ? 'Ausschalten' : 'Einschalten', () => store(l.map((x, j) => j === k ? {...x, Enabled: !x.Enabled} : x), 'Gespeichert')],
          ['Entfernen', () => ask(`„${r.Name}“ entfernen?`, 'Das Repository wird aus der Liste genommen. Schon installierte Plugins bleiben.', 'Entfernen', () => store(l.filter((_, j) => j !== k), 'Entfernt')), 'bad']])))), note('Plugins aus einem Repository erscheinen im Katalog.')];
    },
    async cfg() { return [form(SPEC.CONFIG, await api('/System/Configuration'), '/System/Configuration')]; },
    async enc() { return [form(SPEC.ENC, await api('/System/Configuration/encoding'), '/System/Configuration/encoding', {warn: 'Falsche Hardware-Einstellungen können dazu führen, dass Videos nicht mehr transcodiert werden und die Wiedergabe abbricht.'})]; },
    async net() { return [note('Achtung: Falsche Werte hier sperren dich vom Server aus.', 'bad'), form(SPEC.NET, await api('/System/Configuration/network'), '/System/Configuration/network', {warn: 'Ein falscher Port, erzwungenes HTTPS ohne Zertifikat oder ein falsches Netz machen den Server für diese App und alle Geräte unerreichbar. Manche Änderungen gelten erst nach einem Neustart.'})]; },
    async keys() {
      const l = (await api('/Auth/Keys')).Items, make = async n => {
        try { await api('/Auth/Keys?app=' + E(n), {method: 'POST'}); const k = (await api('/Auth/Keys')).Items.find(x => !l.some(y => y.AccessToken === x.AccessToken)); if (k) secret(n, k.AccessToken); } catch (e) { toast(why(e)); }
        reload();
      };
      /** The only time the whole key is on screen. navigator.clipboard needs https, so the old way of copying. */
      const secret = (n, k) => { const f = h('input', {className: 'field', readOnly: true, value: k, ariaLabel: 'Schlüssel'}); panel('Neuer API-Schlüssel', h('p', {}, `Für „${n}“. Er wird nur jetzt vollständig angezeigt.`), f, h('div', {className: 'head'}, pill('Kopieren', () => { f.select(); toast(document.execCommand('copy') ? 'Schlüssel kopiert' : 'Bitte mit Strg+C kopieren'); }, true))); };
      return [box('', item('Schlüssel erstellen', 'Für Programme, die auf den Server zugreifen sollen', null, () => enter('Name des Programms', {hint: 'z. B. Home Assistant', yes: 'Erstellen'}, make))),
        box('Schlüssel', l.map(k => item(k.AppName, `••••${(k.AccessToken || '').slice(-4)} · erstellt ${day(k.DateCreated)}`, null, () => ask(`„${k.AppName}“ widerrufen?`, 'Programme mit diesem Schlüssel verlieren sofort den Zugriff. Das lässt sich nicht rückgängig machen.', 'Widerrufen', () => act('DELETE', '/Auth/Keys/' + E(k.AccessToken), 'Schlüssel widerrufen', reload))))) || note('Keine API-Schlüssel.')];
    },
    async backups() {
      const l = await api('/Backup');
      return [box('', item('Backup erstellen', 'Datenbank, Metadaten und Untertitel', null, () => ask('Backup erstellen?', 'Der Server sichert Datenbank, Metadaten und Untertitel. Das kann einige Minuten dauern.', 'Erstellen', () => act('POST', '/Backup/Create', 'Backup erstellt', reload, {Metadata: true, Trickplay: false, Subtitles: true, Database: true})))),
        box('Backups', [...l].reverse().map(b => item((b.Path || 'Backup').split(/[\\/]/).pop(), `${day(b.DateCreated)} · Server ${b.ServerVersion || '?'}`))) || note('Keine Backups gefunden.'), box('', item('Wiederherstellen', 'Geht nur im Jellyfin-Dashboard, der Server startet dabei neu', null, () => web('dashboard/backups')))];
    },
    async tasks() {
      const l = (await api('/ScheduledTasks')).filter(t => !t.IsHidden), groups = {};
      for (const t of l) (groups[t.Category || 'Sonstige'] = groups[t.Category || 'Sonstige'] || []).push(t);
      if (l.some(t => t.State !== 'Idle')) again(3000);
      return Object.entries(groups).map(([k, x]) => box(k, x.map(task)));
    },
    async logs() {
      const f = (await api('/System/Logs')).sort((a, b) => b.Name.startsWith('log_') - a.Name.startsWith('log_') || (a.DateModified < b.DateModified ? 1 : -1))[0]; // newest server log
      if (!f) return [note('Keine Protokolle gefunden.')];
      const t = await api('/System/Logs/Log?name=' + E(f.Name), {text: true});
      return [note(f.Name + ' · letzte 300 Zeilen (Schlüssel ausgeblendet)'), h('pre', {className: 'log'}, Logic.redact(t.trimEnd().split('\n').slice(-300).join('\n')))];
    },
    async activity() {
      const list = [], out = h('div'), chips = h('div', {className: 'head'}), q = n => api('/System/ActivityLog/Entries?limit=100&startIndex=' + n).then(r => r.Items);
      list.push(...await q(0));
      const show = () => {
        chips.replaceChildren(...['Alle', 'Fehler', 'Anmeldungen', 'Wiedergabe'].map(f => pill(f, () => { filter = f; show(); }, f === filter)));
        out.replaceChildren(box('', list.filter(e => Logic.activity(filter, e)).map(event)) || note('Keine passenden Einträge.'), list.length % 100 ? '' : pill('Mehr laden', async () => { try { list.push(...await q(list.length)); show(); } catch (e) { toast(why(e)); } }));
      };
      show();
      return [chips, out];
    },
    async power() {
      return [box('', POWER('Server neu starten', ['Alle Sitzungen werden unterbrochen', 'Der Server ist danach einige Minuten nicht erreichbar. Laufende Wiedergaben aller Nutzer brechen ab.'], 'Neu starten', '/System/Restart', 'Server startet neu …'),
        POWER('Server herunterfahren', ['Der Server muss danach von Hand wieder gestartet werden', 'Der Server geht aus und ist erst wieder erreichbar, wenn du ihn selbst startest. Laufende Wiedergaben aller Nutzer brechen ab.'], 'Herunterfahren', '/System/Shutdown', 'Server fährt herunter …'))];
    },
  };
  const EXTRA = ['space', 'check', 'service'], shown = t => extra || !EXTRA.includes(t); // only with the server's own service
  const GROUPS = {content: ['Inhalte', ['libs', 'stats', 'space', 'check']], people: ['Nutzer & Geräte', ['users', 'devices', 'sessions']], plugins: ['Plugins', ['plugins', 'catalog', 'repos']], settings: ['Einstellungen', ['cfg', 'enc', 'net', 'service', 'keys', 'backups']], care: ['Wartung', ['tasks', 'logs', 'activity', 'power']]};
  const NAMES = {libs: 'Bibliotheken', stats: 'Statistik', space: 'Platz schaffen', check: 'Bibliotheks-Check', users: 'Benutzer', devices: 'Geräte', sessions: 'Sitzungen', plugins: 'Installiert', catalog: 'Katalog', repos: 'Repositories', cfg: 'Allgemein', enc: 'Wiedergabe', net: 'Netzwerk', service: 'Fire-Free-Dienst', keys: 'API-Schlüssel', backups: 'Backups', tasks: 'Aufgaben', logs: 'Protokolle', activity: 'Aktivität', power: 'Neustart'};
  const ALONE = {policy: ['Rechte', 'people'], lib: ['Bibliothek', 'content']};

  async function page(name, arg) {
    if (!await allowed()) return [note('Die Serververwaltung ist nur für Administratoren.')];
    extra = await Ext.there();
    const g = GROUPS[name], one = ALONE[name], view = g ? (g[1].includes(arg) && shown(arg) ? arg : g[1][0]) : one ? name : 'dash', mine = body = h('div'), up = g ? '#/admin' : one ? '#/admin/' + one[1] : '#/settings';
    load = async () => {
      const n = ++gen, el = await views[view](arg);
      if (n !== gen || body !== mine) return;
      const stops = () => [...mine.querySelectorAll('button,input,select')], k = stops().indexOf(document.activeElement);
      mine.replaceChildren(...el.filter(Boolean));
      if (k >= 0 && stops()[k]) stops()[k].focus({preventScroll: true}); // keyboard users stay where they were
    };
    await load();
    return [h('div', {className: 'settings admin'}, h('div', {className: 'head'}, h('a', {className: 'round', href: up, title: 'Zurück', ariaLabel: 'Zurück'}, svg('back')), h('h1', {}, g ? g[0] : one ? one[0] : 'Server')),
      g && h('div', {className: 'head'}, ...g[1].filter(shown).map(t => pill(NAMES[t], () => go(name, t), t === view))), mine)];
  }
  // ---------------------------------------------------------------- one title: details, pictures, identify (ItemEdit.java)
  const TYPES = {Primary: 'Poster', Backdrop: 'Hintergrund', Logo: 'Logo', Thumb: 'Vorschaubild', Banner: 'Banner'};
  const get = (path, o) => api(path, o).catch(e => { toast(why(e)); return null; });
  function edit(i) {
    const fresh = all => act('POST', `/Items/${i.Id}/Refresh?recursive=true&metadataRefreshMode=FullRefresh&imageRefreshMode=FullRefresh&replaceAllMetadata=${all}&replaceAllImages=${all}`, 'Der Server lädt die Angaben neu');
    menu(i.Name, 'Bearbeiten', [['Angaben', () => details(i)], ['Bilder', () => pictures(i)], /^(Movie|Series|BoxSet|Person|MusicAlbum|MusicArtist|MusicVideo|Book)$/.test(i.Type) && ['Identifizieren', () => identify(i)],
      ['Fehlende Angaben laden', () => fresh(false)], ['Alles neu laden', () => ask('Alles neu laden?', `Angaben und Bilder von „${i.Name}“ werden ersetzt, auch eigene Änderungen.`, 'Neu laden', () => fresh(true)), 'bad']]);
  }
  async function details(i) {
    const o = await get(`/Items/${i.Id}?userId=${S.user}`), spec = Logic.itemSpec(i.Type);
    if (!o) return;
    for (const f of Logic.fields(spec)) if (f.key && !(f.key in o)) o[f.key] = null; // an empty field can be filled in, too
    const song = i.Type === 'Audio', text = l => (l || []).map(a => a.Name).join('; ');
    const was = {artistText: text(o.ArtistItems), albumArtistText: text(o.AlbumArtists)}, people = (typed, before, l) => typed === before ? l : Logic.names(typed || ''); // untouched names stay whole
    if (song) Object.assign(o, was);
    const d = panel('Angaben', form(spec, o, '/Items/' + i.Id, {after: () => { d.close(); route(); }, ...(song && {warn: 'Die Angaben ändern sich auf dem Server, für alle Benutzer.',
      wrap: ({artistText, albumArtistText, ...x}) => ({...x, ArtistItems: people(artistText, was.artistText, x.ArtistItems), AlbumArtists: people(albumArtistText, was.albumArtistText, x.AlbumArtists)})})}));
    d.classList.add('folgen');
  }
  async function pictures(i) {
    const l = await get(`/Items/${i.Id}/Images`), at = `/Items/${i.Id}/Images/`;
    if (!l) return;
    const again = () => { d.close(); route(); pictures(i); };
    const own = t => h('input', {type: 'file', accept: 'image/jpeg,image/png,image/webp', onchange() {
      const f = this.files[0];
      if (!f || f.size > 20 << 20) return f && toast('Bitte ein Bild bis 20 MB wählen.');
      send(at + t, f, again);
    }}).click();
    const list = i.Type === 'Playlist', d = panel('Bilder', h('p', {}, i.Name), h('div', {className: 'rows pics'}, ...Object.entries(list ? {Primary: 'Bild'} : TYPES).map(([t, n]) => {
      const of = l.filter(x => x.ImageType === t), x = of[0];
      return item(n, x ? `${x.Width} × ${x.Height}` + (of.length > 1 ? ` · ${of.length} Bilder` : '') : 'Keins vorhanden', x ? img(`${S.server}${at}${t}?maxHeight=180&quality=85&tag=${x.ImageTag}`) : '', () => menu(n, i.Name, [list ? ['Cover aus der Playlist', () => covers(i, again)] : ['Im Internet suchen', () => search(i, t, again)], ['Eigenes Bild wählen', () => own(t)],
        x && [list ? 'Automatisch aus den Covern' : of.length > 1 ? 'Erstes Bild löschen' : 'Löschen', () => ask('Bild löschen?', n + ' wird vom Server entfernt.', 'Löschen', () => act('DELETE', at + t + (t === 'Backdrop' ? '/0' : ''), 'Gelöscht', again)), 'bad']]));
    })));
  }
  /** Stores a picture on the server, which wants it as base64. */
  function send(path, blob, done) {
    const r = new FileReader();
    r.onload = () => fetch(S.server + path, {method: 'POST', headers: {Authorization: auth(), 'Content-Type': blob.type}, body: r.result.split(',')[1]}).then(x => { if (!x.ok) throw 0; toast('Bild gespeichert'); done(); }).catch(() => toast('Das Bild wurde nicht angenommen.'));
    r.readAsDataURL(blob);
  }
  /** One of the album covers of a playlist becomes its picture. */
  async function covers(i, again) {
    const box = h('div', {className: 'found Primary'}, note('Lädt …')), d = panel('Cover wählen', box), l = await tracksOf(i).catch(() => []);
    d.classList.add('folgen');
    const by = new Map(l.filter(t => t.AlbumId && t.AlbumPrimaryImageTag).map(t => [t.AlbumId, t]));
    box.replaceChildren(...by.size ? [...by.values()].map(t => h('button', {title: 'Übernehmen', onclick: () => fetch(pic(t.AlbumId, 'Primary', t.AlbumPrimaryImageTag, 1000)).then(x => { if (!x.ok) throw 0; return x.blob(); })
      .then(b => send(`/Items/${i.Id}/Images/Primary`, b, () => { d.close(); again(); })).catch(() => toast('Das Cover ließ sich nicht laden.'))}, img(cover(t, 300)), h('small', {}, t.Album || t.Name))) : [note('Keine Cover gefunden.')]);
  }
  // small versions, straight from the provider (no token goes there)
  const small = (thumb, url) => /^https:/.test(thumb || '') ? thumb : url.replace('image.tmdb.org/t/p/original/', 'image.tmdb.org/t/p/w342/');
  async function search(i, t, again) {
    const box = h('div', {className: 'found ' + t}, note('Sucht …')), d = panel(TYPES[t] + ' suchen', box);
    d.classList.add('folgen');
    const r = await get(`/Items/${i.Id}/RemoteImages?type=${t}&limit=60&includeAllLanguages=true`), l = r && r.Images || [];
    box.replaceChildren(...l.length ? l.filter(x => /^http/.test(x.Url)).map(x => h('button', {title: 'Übernehmen', onclick: () => act('POST', `/Items/${i.Id}/RemoteImages/Download?type=${t}&imageUrl=${E(x.Url)}`, 'Bild übernommen', () => { d.close(); again(); })},
      img(small(x.ThumbnailUrl, x.Url)), h('small', {}, [x.Width && `${x.Width} × ${x.Height}`, x.ProviderName, x.Language].filter(Boolean).join(' · ')))) : [note('Dafür wurde nichts gefunden.')]);
  }
  async function identify(i) {
    const box = h('div', {className: 'rows'}), f = h('input', {className: 'field', value: i.Name + (i.ProductionYear ? ` (${i.ProductionYear})` : ''), required: true, maxLength: 200, ariaLabel: 'Titel (Jahr) oder IMDb-Nummer', placeholder: 'Titel (Jahr) oder IMDb-Nummer'});
    let run = 0;
    const go = async () => {
      const my = ++run; box.replaceChildren(note('Sucht …'));
      const l = await get('/Items/RemoteSearch/' + i.Type, {method: 'POST', body: {SearchInfo: Logic.identity(f.value), ItemId: i.Id}});
      if (my !== run) return;
      box.replaceChildren(...l && l.length ? l.map(x => {
        const n = x.Name + (x.ProductionYear ? ` (${x.ProductionYear})` : '');
        return h('button', {className: 'set hit', onclick: () => ask(`Als „${n}“ zuordnen?`, `Angaben und Bilder von „${i.Name}“ werden ersetzt.`, 'Zuordnen', () => { toast('Der Server lädt die Angaben …'); act('POST', `/Items/RemoteSearch/Apply/${i.Id}?replaceAllImages=true`, 'Zugeordnet', () => { d.close(); route(); }, x); })},
          img(x.ImageUrl && small('', x.ImageUrl)), h('span', {}, n, h('small', {}, [x.SearchProviderName, x.Overview].filter(Boolean).join(' · '))));
      }) : [note('Kein Treffer. Versuch es mit dem Originaltitel oder ohne Jahr.')]);
    };
    const d = panel('Identifizieren', h('form', {className: 'line', onsubmit: e => { e.preventDefault(); go(); }}, f, h('button', {className: 'pill on'}, 'Suchen')), box);
    d.classList.add('folgen');
    go();
  }

  return {allowed, edit, details, pictures, send, page, reset: () => { admin = stat = null; Admin.is = false; }};
})();
