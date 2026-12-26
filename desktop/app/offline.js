'use strict';
// Songs kept on this device (IndexedDB), and the alarm clock
const Offline = {
  map: new Map(), // id: {t, url, size}
  db() { return this.open = this.open || new Promise((ok, no) => { const r = indexedDB.open('firefree', 1); r.onupgradeneeded = () => r.result.createObjectStore('songs', {keyPath: 'id'}); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); }); },
  async run(mode, f) { const db = await this.db(); return new Promise((ok, no) => { const x = db.transaction('songs', mode), r = f(x.objectStore('songs')); x.oncomplete = () => ok(r && r.result); x.onerror = x.onabort = () => no(x.error); }); },
  put(e) { this.map.set(e.id, {t: e.t, size: e.blob.size, url: URL.createObjectURL(e.blob)}); },
  async load() { try { for (const e of await this.run('readonly', s => s.getAll())) if (e.server === S.server) this.put(e); } catch { /* no storage: everything comes from the server */ } },
  url(id) { return (this.map.get(id) || {}).url; },
  async add(list) {
    list = list.filter(t => t.Type === 'Audio' && !t.url && !this.map.has(t.Id));
    if (!list.length) return toast('Das ist schon gespeichert.');
    if (this.busy) return toast('Es wird gerade schon etwas gespeichert.');
    this.busy = true;
    if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});
    let n = 0, bad = 0, full = false;
    for (const t of list) {
      toast(`Wird gespeichert: ${++n} von ${list.length}`);
      try {
        const r = await fetch(`${S.server}/Audio/${t.Id}/stream?static=true`);
        if (!r.ok) throw 0;
        const {Id, Type, Name, Artists, AlbumArtist, ArtistItems, Album, AlbumId, AlbumPrimaryImageTag, ImageTags, RunTimeTicks, NormalizationGain, AlbumNormalizationGain, IndexNumber} = t;
        const e = {id: t.Id, server: S.server, blob: await r.blob(), t: {Id, Type, Name, Artists, AlbumArtist, ArtistItems, Album, AlbumId, AlbumPrimaryImageTag, ImageTags, RunTimeTicks, NormalizationGain, AlbumNormalizationGain, IndexNumber}};
        await this.run('readwrite', s => s.put(e)); this.put(e);
      } catch (x) { bad++; if (x && x.name === 'QuotaExceededError') { full = true; break; } }
    }
    this.busy = false;
    toast(full ? 'Der Speicherplatz ist voll.' : bad ? `${bad} von ${list.length} Liedern ließen sich nicht speichern.` : list.length === 1 ? 'Lied gespeichert' : `${list.length} Lieder gespeichert`);
  },
  async remove(ids) {
    try { await this.run('readwrite', s => { for (const id of ids) s.delete(id); }); } catch { return failed(); }
    for (const id of ids) { const e = this.map.get(id); if (e) { this.map.delete(id); if (!Music.els.some(a => a.src === e.url)) URL.revokeObjectURL(e.url); } } // a song that plays keeps its file
    toast('Von diesem Gerät entfernt');
  },
  row(l) { const all = l.length && l.every(t => this.map.has(t.Id)); return all ? ['Offline-Kopie entfernen', () => this.remove(l.map(t => t.Id))] : ['Offline speichern', () => this.add(l)]; },
  page() {
    const l = [...this.map.values()].map(e => e.t).sort((a, b) => (a.Album || '').localeCompare(b.Album || '') || (a.IndexNumber || 0) - (b.IndexNumber || 0)), mb = [...this.map.values()].reduce((a, e) => a + e.size, 0) / 1048576;
    if (!l.length) return [h('p', {className: 'mute'}, 'Noch nichts gespeichert. Im Menü eines Lieds, Albums oder einer Playlist gibt es „Offline speichern“. Diese Lieder laufen auch ohne Server.')];
    return [h('div', {className: 'head'}, pill('Abspielen', () => Music.start(l, 0), true, 'play'), pill('Zufall', () => Music.start(l, 0, true), null, 'shuffle'), pill('Alle entfernen', () => ask('Alle Offline-Lieder entfernen?', 'Sie bleiben auf dem Server und werden nur von diesem Gerät gelöscht.', 'Entfernen', async () => { await this.remove([...this.map.keys()]); route(); })), h('small', {}, mb < 1000 ? Math.round(mb) + ' MB' : (mb / 1024).toFixed(1).replace('.', ',') + ' GB')), trackList(l)];
  },
};

// ------------------------------------------------------------------ alarm clock: works while the app is open and the computer is awake
const Alarm = {
  days: {all: 'Jeden Tag', work: 'Montag bis Freitag', end: 'Am Wochenende'},
  async tick(now = new Date()) {
    const day = now.toDateString();
    if (!Logic.alarm(opt('alarm'), opt('alarmDays'), now) || S.rang === day + opt('alarm')) return;
    S.rang = day + opt('alarm'); save();
    const id = opt('alarmList'), l = await (id ? tracksOf({Id: id, Type: 'Playlist'}) : Taste.songs('sortBy=Random&limit=100')).catch(() => []), list = l.length ? l : [...Offline.map.values()].map(e => e.t);
    if (!list.length) return;
    if (Video.v) await Video.close();
    Music.start(list, 0, true); toast('Guten Morgen!');
    const t0 = Date.now(), up = setInterval(() => { const k = (Date.now() - t0) / 30000, a = Music.a; if (k >= 1 || a.paused && k > .1) { clearInterval(up); Music.loud(S.volume ?? 1); } else a.volume = Music.volume(a) * Math.max(.02, k * k); }, 200); // quiet start, like the phone
  },
  async panel() {
    const time = h('input', {type: 'time', className: 'field', value: opt('alarm'), ariaLabel: 'Uhrzeit'}), lists = await items('includeItemTypes=Playlist&' + byName).catch(() => []);
    const days = select(opt('alarmDays'), Object.entries(this.days), () => {}), what = select(opt('alarmList'), [['', 'Zufallsmix'], ...lists.map(p => [p.Id, p.Name])], () => {});
    const done = on => { put('alarm', on ? time.value : ''); put('alarmDays', days.value); put('alarmList', what.value); d.close(); toast(on && time.value ? `Wecker auf ${time.value} Uhr gestellt` : 'Der Wecker ist aus.'); route(); };
    const d = panel('Wecker', h('p', {}, 'Startet Musik leise und wird lauter. Dafür muss Fire Free geöffnet und das Gerät wach sein.'), h('div', {className: 'rows'}, line('Uhrzeit', '', time), line('Tage', '', days), line('Musik', '', what)), h('div', {className: 'head'}, pill('Ausschalten', () => done(false)), pill('Stellen', () => done(true), true)));
  },
};
setInterval(() => Alarm.tick(), 15000);
