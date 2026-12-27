'use strict';
// Films and episodes kept on this device (IndexedDB, its own database). A film is stored in parts, so it is never in memory as a whole:
// either the file itself in 8 MB pieces, or, if the server has to convert it, its HLS segments.
const PART = 8 << 20;
const Films = {
  map: new Map(), jobs: new Map(), // film id: what this user has stored; film id: what is on the way
  // stored entries are per user (`key`), their parts per download (`pk`): one can never overwrite or delete another's
  db() {
    return this.open = this.open || new Promise((ok, no) => {
      const r = indexedDB.open('firefree-films', 2);
      r.onupgradeneeded = () => { for (const n of [...r.result.objectStoreNames]) r.result.deleteObjectStore(n); r.result.createObjectStore('films', {keyPath: 'key'}); r.result.createObjectStore('parts'); }; // version 1 was never released
      r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error);
    });
  },
  async run(store, mode, f) {
    const db = await this.db();
    return new Promise((ok, no) => { const x = db.transaction(store, mode), r = f(x.objectStore(store)); x.oncomplete = () => ok(r && r.result); x.onerror = x.onabort = () => no(x.error || r && r.error); });
  },
  range: pk => IDBKeyRange.bound([pk], [pk, Infinity]),
  put(pk, n, blob) { return this.run('parts', 'readwrite', s => s.put(blob, [pk, n])); },
  part(pk, n) { return this.run('parts', 'readonly', s => s.get([pk, n])); },
  write(e) { return this.run('films', 'readwrite', s => s.put(e)); },

  /** The films of whoever is signed in. The user id is the server's own, so it holds under any address of that server. */
  async use() {
    const user = this.user = S.user;
    this.stop(j => j.user !== user);
    this.map.clear();
    try { for (const e of await this.run('films', 'readonly', s => s.getAll())) if (e.user === user && this.user === user) this.map.set(e.id, e); } catch { /* no storage: everything comes from the server */ }
  },
  async load() {
    await this.use();
    try { // what a closed or crashed app left half done (there is only one window, FireFree.cs)
      const whole = new Set((await this.run('films', 'readonly', s => s.getAll())).map(e => e.pk)), lost = new Set((await this.run('parts', 'readonly', s => s.getAllKeys())).map(k => k[0]).filter(pk => !whole.has(pk)));
      for (const pk of lost) await this.run('parts', 'readwrite', s => s.delete(this.range(pk)));
    } catch {}
    addEventListener('online', () => this.sync());
    setInterval(() => this.sync(), 60000);
  },

  // ---- getting them
  add(list) {
    list = list.filter(i => /^(Movie|Episode|Video|MusicVideo)$/.test(i.Type) && !this.map.has(i.Id) && !this.jobs.has(i.Id));
    if (!list.length) return toast('Das ist schon gespeichert.');
    // server and sign-in are fixed now: whoever signs in later must never be sent to this server, nor the other way round
    for (const i of list) this.jobs.set(i.Id, {item: i, pct: 0, stop: new AbortController(), pk: crypto.getRandomValues(new Uint32Array(4)).join('-'), server: S.server, user: S.user, auth: auth(), device: S.device});
    toast(list.length > 1 ? `${list.length} Videos werden heruntergeladen` : `„${list[0].Name}“ wird heruntergeladen`);
    this.changed(); this.next();
  },
  async next() {
    if (this.busy) return;
    this.busy = true;
    let job;
    while ((job = this.jobs.values().next().value)) {
      const id = job.item.Id;
      try { await this.fetch(job); toast(`„${job.item.Name}“ ist gespeichert`); }
      catch (x) {
        await this.run('parts', 'readwrite', s => s.delete(this.range(job.pk))).catch(() => {});
        if (!job.stop.signal.aborted && x instanceof TypeError && (job.tries = (job.tries || 0) + 1) <= 5) { await new Promise(ok => setTimeout(ok, 60000)); continue; } // the network is away: wait for it
        if (!job.stop.signal.aborted) { const full = x && x.name === 'QuotaExceededError'; toast(full ? 'Der Speicherplatz ist voll.' : `„${job.item.Name}“ ließ sich nicht herunterladen.`); if (full) this.jobs.clear(); }
      }
      if (this.jobs.get(id) === job) this.jobs.delete(id);
      this.changed();
    }
    this.busy = false;
  },
  stop(which = () => true) { for (const [id, j] of this.jobs) if (which(j)) { j.stop.abort(); this.jobs.delete(id); } },
  cancel(id) { const j = this.jobs.get(id); if (!j) return; j.stop.abort(); if (j !== this.jobs.values().next().value) this.jobs.delete(id); this.changed(); },

  async fetch(job) {
    const {stop: {signal}, server, user} = job, id = job.item.Id, call = (path, o) => api(path, {...o, server, who: job.auth, signal}), item = await call(`/Items/${id}?userId=${user}`);
    if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});
    const ask = (audio, sub) => call(`/Items/${id}/PlaybackInfo?userId=${user}`, {method: 'POST', body: {UserId: user, DeviceProfile: deviceProfile(false, true), MaxStreamingBitrate: maxRate(true), AudioStreamIndex: audio, SubtitleStreamIndex: sub,
      EnableDirectPlay: true, EnableDirectStream: true, EnableTranscoding: true, AutoOpenLiveStream: true}});
    let info = await ask(), src = info.MediaSources[0];
    const w = Logic.tracks(src.MediaStreams, {audio: opt('audio'), subs: opt('subs'), subLang: opt('subLang')}, src.DefaultAudioStreamIndex, src.DefaultSubtitleStreamIndex ?? -1);
    if (w.audio !== src.DefaultAudioStreamIndex || w.sub !== (src.DefaultSubtitleStreamIndex ?? -1)) { info = await ask(w.audio, w.sub); src = info.MediaSources[0]; }
    const e = {id, key: user + ':' + id, pk: job.pk, server, user, audio: w.audio, sub: w.sub, size: 0, pos: at(item), at: 0, dirty: false,
      item: (({Id, Type, Name, SeriesId, SeriesName, SeasonId, ParentIndexNumber, IndexNumber, ProductionYear, RunTimeTicks, OfficialRating, Overview}) => ({Id, Type, Name, SeriesId, SeriesName, SeasonId, ParentIndexNumber, IndexNumber, ProductionYear, RunTimeTicks, OfficialRating, Overview, UserData: {}}))(item),
      age: item.SeriesId ? await call(`/Items/${item.SeriesId}?userId=${user}`).then(x => Logic.age(x.OfficialRating), () => undefined) : undefined};
    const head = {headers: {Authorization: job.auth}, signal};
    const count = blob => { e.size += blob.size; };
    try {
      if (!src.TranscodingUrl) await this.file(job, e, `${server}/Videos/${id}/stream?static=true&mediaSourceId=${src.Id}`, src.Size, count);
      else await this.segments(job, e, Logic.noKey(server + src.TranscodingUrl), count);
    } finally {
      if (src.TranscodingUrl) api(`/Videos/ActiveEncodings?deviceId=${job.device}&playSessionId=${info.PlaySessionId}`, {method: 'DELETE', server, who: job.auth}).catch(() => {}); // also after a cancel
    }
    // text subtitles and the picture come along; addresses with a key in them are not stored
    const streams = [];
    for (const s of src.MediaStreams) {
      const {Index, Type, Codec, Language, DisplayTitle, IsForced, IsDefault, DeliveryMethod} = s, copy = {Index, Type, Codec, Language, DisplayTitle, IsForced, IsDefault, DeliveryMethod};
      if (Type === 'Subtitle' && DeliveryMethod === 'External') {
        const r = s.DeliveryUrl && await fetch(Logic.noKey(server + s.DeliveryUrl), head).catch(() => null);
        if (!r || !r.ok) continue;
        const t = await r.text(); copy.Vtt = t.includes('[Script Info]') ? Logic.ass(t) : t; copy.DeliveryUrl = 'local';
      }
      streams.push(copy);
    }
    e.src = {Id: src.Id, MediaStreams: streams};
    const cover = poster(item).replace(S.server, () => server), art = cover && await fetch(cover, {signal}).catch(() => null);
    if (art && art.ok) e.poster = await art.blob();
    const seg = await call(`/MediaSegments/${id}?includeSegmentTypes=Intro&includeSegmentTypes=Recap&includeSegmentTypes=Outro`).catch(() => null);
    e.skips = seg && seg.Items || [];
    signal.throwIfAborted();
    if (await this.run('parts', 'readonly', s => s.count(this.range(job.pk))) !== e.n) throw new Error('unvollständig');
    await this.write(e); if (this.user === user) this.map.set(id, e);
  },

  /** The file as it is. After a gap it goes on where it was (Range). */
  async file(job, e, url, expect, count) {
    const {signal} = job.stop;
    let got = 0, n = 0, tries = 0, total = expect || 0, pieces = [], held = 0;
    const flush = async () => { if (!held) return; const b = new Blob(pieces); pieces = []; held = 0; await this.put(e.pk, n++, b); count(b); };
    for (;;) try {
      const r = await fetch(url, {headers: {Authorization: job.auth, ...(got && {Range: `bytes=${got}-`})}, signal});
      if (!r.ok || got && r.status !== 206) throw new Error('HTTP ' + r.status);
      if (!got) { total = +r.headers.get('Content-Length') || total; e.mime = r.headers.get('Content-Type') || 'video/mp4'; }
      const rd = r.body.getReader();
      for (let c; !(c = await rd.read()).done;) {
        pieces.push(c.value); held += c.value.length; got += c.value.length; tries = 0;
        if (held >= PART) await flush();
        this.pct(job, total ? got / total : 0);
      }
      if (total && got < total) throw new Error('kurz');
      await flush();
      e.n = n; e.kind = 'file';
      return;
    } catch (x) {
      if (signal.aborted || x.name === 'QuotaExceededError' || ++tries > 6) throw x;
      await new Promise(ok => setTimeout(ok, 500 * 2 ** tries));
    }
  },

  /** Converted by the server: the same segments the player would stream. */
  async segments(job, e, url, count) {
    const net = new Hls(null), {signal} = job.stop;
    signal.throwIfAborted(); // the listener below would miss an earlier cancel
    net.auth = job.auth;
    signal.addEventListener('abort', () => net.stop.abort());
    const master = Logic.m3u8(await net.get(url, 'text'), url), list = Logic.m3u8(await net.get(master.url, 'text'), master.url);
    if (!list.init || !list.segs.length) throw new Error('Leerer Stream');
    e.kind = 'hls'; e.codecs = master.codecs; e.duration = list.duration; e.segs = list.segs.map(s => s.end); e.n = list.segs.length + 1;
    const keep = async (k, b) => { await this.put(e.pk, k, b); count(b); };
    for (let k = 1; k <= list.segs.length; k++) {
      await keep(k, await net.get(list.segs[k - 1].url, 'blob'));
      if (k === 1) await keep(0, await net.get(list.init, 'blob')); // part 0 is the init segment; it is only made once the first segment exists
      this.pct(job, k / list.segs.length);
    }
  },

  pct(job, x) { job.pct = Math.min(100, Math.floor(x * 100)); if (job.ui) { job.ui.value = job.pct; job.text.textContent = job.pct + ' %'; } },

  async remove(ids) {
    const gone = ids.map(id => this.map.get(id)).filter(Boolean);
    for (const e of gone) this.map.delete(e.id); // first: nothing running may write it back
    try {
      for (const e of gone) { await this.run('films', 'readwrite', s => s.delete(e.key)); await this.run('parts', 'readwrite', s => s.delete(this.range(e.pk))); }
    } catch { for (const e of gone) this.map.set(e.id, e); return failed(); }
    toast('Von diesem Gerät entfernt'); this.changed();
  },
  row(i) { return this.map.has(i.Id) ? ['Download entfernen', () => this.remove([i.Id])] : this.jobs.has(i.Id) ? ['Download abbrechen', () => this.cancel(i.Id)] : ['Herunterladen', () => this.add([i])]; },
  /** Button next to "Abspielen". */
  button(i) {
    const have = () => this.map.has(i.Id), b = icon('save', have() ? 'Download entfernen' : 'Herunterladen', () => {
      if (have()) return ask('Download entfernen?', 'Das Video wird nur von diesem Gerät gelöscht.', 'Entfernen', async () => { await this.remove([i.Id]); route(); });
      this.jobs.has(i.Id) ? location.hash = '#/downloads' : this.add([i]);
    });
    b.classList.toggle('on', have());
    return b;
  },
  changed() { const l = document.querySelector('#top .dl'); if (l) l.hidden = !this.map.size && !this.jobs.size; if (location.hash.startsWith('#/downloads') && !Video.v) route(); },
  free(bytes) { if (this.space && bytes > 0) this.space.textContent = `${this.gb([...this.map.values()].reduce((a, e) => a + e.size, 0))} belegt · ${this.gb(bytes)} frei`; },
  gb: b => b < 1e9 ? Math.round(b / 1048576) + ' MB' : (b / 1073741824).toFixed(1).replace('.', ',') + ' GB',

  /** Watched elsewhere in the meantime: go on from there. Without a server the stored place stays. */
  async fresh() {
    const ids = [...this.map.values()].filter(e => !e.dirty && e.user === S.user).map(e => e.id);
    if (!ids.length || !S.token) return;
    const r = await api(`/Items?userId=${S.user}&ids=${ids}`, {raw: true}).catch(() => null);
    let moved = false;
    for (const x of r && r.Items || []) {
      const e = this.map.get(x.Id), p = at(x);
      if (!e || e.dirty || !x.UserData || Math.floor(p) === Math.floor(e.pos)) continue;
      e.pos = Math.floor(p); moved = true; await this.write(e).catch(() => {});
    }
    if (moved && location.hash.startsWith('#/downloads') && !Video.v) route(); // the next look finds nothing new
  },

  // ---- the page: works without the server
  page() {
    this.fresh();
    const list = [...this.map.values()].filter(e => Logic.allowed(Kids.max, e.item, e.age)).sort((a, b) => (a.item.SeriesName || a.item.Name).localeCompare(b.item.SeriesName || b.item.Name) || (a.item.ParentIndexNumber || 0) - (b.item.ParentIndexNumber || 0) || (a.item.IndexNumber || 0) - (b.item.IndexNumber || 0));
    this.space = h('small', {}, this.gb([...this.map.values()].reduce((a, e) => a + e.size, 0)) + ' belegt');
    if (shell) shell.postMessage('disk'); else if (navigator.storage && navigator.storage.estimate) navigator.storage.estimate().then(r => this.free(r.quota - r.usage));
    for (const u of this.urls || []) URL.revokeObjectURL(u);
    this.urls = [];
    const art = e => { if (!e.poster) return img(''); const u = URL.createObjectURL(e.poster); this.urls.push(u); return img(u); };
    const jobs = [...this.jobs.values()].map(j => {
      j.ui = h('progress', {max: 100, value: j.pct, ariaLabel: 'Fortschritt ' + j.item.Name}); j.text = h('span', {className: 'val'}, j.pct + ' %');
      return h('div', {className: 'dl-row'}, h('span', {}, h('b', {}, j.item.SeriesName || j.item.Name), h('small', {}, j.item.SeriesName ? sub(j.item) : ''), j.ui), j.text, icon('close', 'Abbrechen', () => this.cancel(j.item.Id)));
    });
    const rows = list.map(e => {
      const i = e.item, d = (i.RunTimeTicks || 0) / TICKS;
      return h('div', {className: 'dl-row'}, h('button', {className: 'hit', onclick: () => Video.play(i, e.pos)}, h('span', {className: 'pic'}, art(e), e.pos > 0 && d > 0 && h('span', {className: 'prog'}, bar(100 * e.pos / d))),
        h('span', {}, h('b', {}, i.SeriesName || i.Name), h('small', {}, [i.SeriesName ? sub(i) : i.ProductionYear, this.gb(e.size)].filter(Boolean).join(' · ')))),
        icon('close', 'Download entfernen', () => ask(`„${i.Name}“ entfernen?`, 'Das Video wird nur von diesem Gerät gelöscht.', 'Entfernen', () => this.remove([i.Id]))));
    });
    return [h('div', {className: 'head'}, h('h1', {}, 'Downloads'), this.space), ...jobs, ...rows,
      !jobs.length && !rows.length && h('p', {className: 'mute'}, 'Noch nichts heruntergeladen. Bei Filmen und Folgen gibt es „Herunterladen“; sie laufen dann auch ohne Server.')];
  },

  // ---- playing them
  /** The stored film, if the wanted sound and subtitles are in it. */
  async get(id, audio, sub) {
    const e = this.map.get(id);
    if (!e) return null;
    const other = audio != null && audio !== e.audio;
    if (!other && !Logic.needsServer(e.src.MediaStreams, e.sub, sub)) return e;
    if (await api('/System/Info/Public').then(() => true, () => false)) return null;
    toast(other ? 'Ohne Server lässt sich die Tonspur nicht ändern.' : 'Ohne Server lassen sich diese Untertitel nicht ändern.');
    return e;
  },
  /** Video.play for a stored film: nothing is asked of the server. */
  async play(run, e, at, sub, failed) {
    const V = Video, v = V.v;
    V.src = e.src; V.session = Math.random().toString(36).slice(2); V.audio = e.audio; V.sub = sub == null || Logic.needsServer(e.src.MediaStreams, e.sub, sub) ? e.sub : sub; V.method = 'DirectPlay';
    V.tracks();
    v.onloadeddata = () => { if (!v.videoWidth) failed(); };
    if (e.kind === 'hls') { V.hls = new LocalHls(v, failed, e); await V.hls.start(e.codecs, e.duration, at); }
    else {
      const parts = [];
      for (let k = 0; k < e.n; k++) parts.push(await this.part(e.pk, k));
      if (V.run !== run) return;
      V.blob = URL.createObjectURL(new Blob(parts, {type: e.mime})); // only points to the parts on disk
      v.src = V.blob; v.onerror = () => failed(v.error); v.currentTime = at;
    }
  },
  /** Where a stored film was stopped; reported to the server as soon as it answers. */
  stopped(id, pos) {
    const e = this.map.get(id);
    if (!e || e.user !== S.user || !(pos > 0)) return;
    const d = (e.item.RunTimeTicks || 0) / TICKS;
    e.pos = d && pos > d * .9 ? 0 : Math.floor(pos); e.told = Math.floor(pos); e.at = Date.now(); e.dirty = true;
    this.write(e).catch(() => {});
    this.sync();
  },
  async sync() {
    if (this.syncing || !S.token) return;
    this.syncing = true;
    for (const e of this.map.values()) {
      if (!e.dirty || e.user !== S.user || (Video.v && Video.item && Video.item.Id === e.id)) continue;
      try {
        const x = await api(`/Items/${e.id}?userId=${S.user}`), last = Date.parse((x.UserData || {}).LastPlayedDate);
        const when = e.at;
        if (this.map.get(e.id) !== e) continue; // removed meanwhile
        if (last >= when) e.pos = Math.floor(at(x)); // watched elsewhere since: that counts
        else await api('/Sessions/Playing/Stopped', {method: 'POST', body: {ItemId: e.id, MediaSourceId: e.src.Id, PositionTicks: Math.round(e.told * TICKS)}});
        if (e.at === when && this.map.get(e.id) === e) { e.dirty = false; await this.write(e); }
      } catch (x) {
        if (x.status !== 404) break; // no server yet
        e.dirty = false; if (this.map.get(e.id) === e) await this.write(e).catch(() => {}); // the film is gone there: nothing to report
      }
    }
    this.syncing = false;
  },
  /** The next stored episode of the same series. */
  after(i) {
    if (!i.SeriesId) return null;
    const key = x => (x.ParentIndexNumber || 1e4) * 1e4 + (x.IndexNumber || 0); // extras (season 0) come last
    return [...this.map.values()].map(e => e.item).filter(x => x.SeriesId === i.SeriesId && key(x) > key(i)).sort((a, b) => key(a) - key(b))[0] || null;
  },
};

/** The player's own HLS, fed from the database instead of the server. */
class LocalHls extends Hls {
  constructor(video, onError, e) { super(video, onError); this.e = e; this.segs = e.segs.map((end, k) => ({end, url: k + 1})); this.init = 0; }
  async get(n, kind) { const b = await Films.part(this.e.pk, n); if (!b) throw new Error('Teil fehlt'); return b[kind](); }
  async start(codecs, duration, at) { const {segs, init} = this; return this.begin(codecs, {segs, init, duration}, at); }
}
