'use strict';
// Music, audiobooks and radio: two players take turns, so the next song is ready before the last one ends (no gap, or faded over)
const BANDS = [60, 230, 910, 3600, 14000], EQ = {Aus: [0, 0, 0, 0, 0], Bass: [6, 4, 0, 0, 0], Höhen: [0, 0, 0, 3, 6], Stimme: [-3, 0, 4, 3, 0], Rock: [4, 2, -2, 2, 4], Leise: [5, 2, 0, 2, 4]};
const by = t => (t.Artists || []).join(', ') || t.AlbumArtist || '';
/** Bookmarks of an audio book, in seconds; kept on this device. */
const marks = t => (S.marks || {})[t.Id] || [];
const chapterAt = (t, sec) => { const c = (t.Chapters || []).filter(x => x.StartPositionTicks / TICKS <= sec); return c.length ? c.at(-1).Name || 'Kapitel ' + c.length : 'Lesezeichen'; };
const isBook = t => t.Type === 'AudioBook', isPod = t => t.Type === 'Podcast', live = t => !!t.url && !isPod(t), skips = t => isBook(t) || isPod(t), RATES = [.75, 1, 1.25, 1.5, 1.75, 2];

const Music = {
  els: [new Audio(), new Audio()], air: new Audio(), list: [], base: [], pos: -1, off: 0, fails: 0, duck: 1, // below 1 while the DJ talks

  // ---- queue
  start(tracks, at, mix) {
    if (!tracks.length) return toast('Hier sind keine Lieder.');
    clipOff();
    if (!Dj.starting) Dj.end(); // other music: the DJ is over
    this.base = [...tracks]; this.mixed = !!mix; this.smart = null; this.journey = false; this.feed = this.source = null;
    this.list = mix ? Taste.order(Logic.shuffle(tracks, S.heard || [])) : [...tracks];
    this.go(mix ? 0 : at || 0);
  },
  /** 0 in order, 1 shuffled, 2 Smart Shuffle: every playlist remembers its own (S.mixOf). */
  get mode() { return this.smart ? 2 : this.mixed ? 1 : 0; },
  /** A playlist in its remembered mode; `at` = the song that was chosen, it comes first. */
  playFrom(id, tracks, at) {
    const mode = (S.mixOf || {})[id] || 0, first = tracks[at];
    this.start(tracks, at || 0, mode > 0 && !first);
    if (!tracks.length) return;
    this.source = id;
    if (mode && first) { this.mixed = true; this.list = [first, ...Taste.order(Logic.shuffle(tracks.filter(x => x !== first), S.heard || []))]; this.pos = 0; this.changed(); this.draw(); }
    if (mode === 2) this.smartMix();
  },
  setMode(m) { for (let i = 0; i < 3 && this.mode !== m; i++) this.mix(); },
  /** A long list comes in parts: `feed` (set after start) brings the next one before the queue runs out. */
  async grow() {
    const f = this.feed;
    if (!f || f.busy || this.list.length - this.pos > 20) return;
    f.busy = true;
    const l = await f().catch(() => null);
    f.busy = false;
    if (this.feed !== f || !l) return; // another queue, or the server did not answer: the next song asks again
    if (!l.length) { this.feed = null; return; }
    this.list.push(...l); this.base.push(...l); this.changed();
  },
  /** Adds songs behind the playing one (`next`) or at the end. */
  add(tracks, next) {
    if (!tracks.length) return toast('Hier sind keine Lieder.');
    if (!this.t || this.t.url) return this.start(tracks, 0);
    this.list.splice(next ? this.pos + 1 : this.list.length, 0, ...tracks); this.base.push(...tracks);
    toast(next ? 'Wird als Nächstes gespielt' : 'Zur Warteschlange hinzugefügt'); this.changed();
  },
  remove(i) { const [t] = this.list.splice(i, 1); this.base = this.base.filter(x => x !== t); if (i < this.pos) this.pos--; this.changed(); },
  move(from, to) { Object.assign(this, Logic.move(this.list, this.pos, from, to)); this.changed(); },
  clear() { this.feed = null; this.list = [this.t]; this.base = [this.t]; this.pos = 0; this.changed(); },
  changed() { this.keep(); this.drawNow(); },
  mix() { // the songs to come in another order, or back in their own
    if (this.mixed && !this.smart && !this.t.url) { this.smartMix(); return keepMode(this.source, 2); }
    if (this.smart) { const x = this.smart; this.smart = null; this.list = this.list.filter(t => t === this.t || !x.has(t.Id)); }
    this.mixed = !this.mixed; toast(this.mixed ? 'Zufall an' : 'Zufall aus');
    if (this.mixed) { this.list = [this.t, ...Taste.order(Logic.shuffle(this.base.filter(x => x !== this.t), S.heard || []))]; this.pos = 0; } else { this.list = [...this.base]; this.pos = Math.max(0, this.list.indexOf(this.t)); }
    this.draw(); this.keep(); keepMode(this.source, this.mode);
  },
  /** Smart Shuffle: a fitting song of the library after every third one. */
  async smartMix() {
    const x = this.smart = new Set(), t = this.t, up = this.list.slice(this.pos + 1), have = new Set(this.list.map(i => i.Id));
    this.draw(); toast('Smart Shuffle: passende Lieder kommen dazu');
    const seeds = [t, ...[0, 1, 2].map(i => up[Math.floor(i * up.length / 3)])].filter((s, i, l) => s && l.indexOf(s) === i);
    const found = await Promise.all(seeds.map(s => api(`/Items/${s.Id}/InstantMix?userId=${S.user}&limit=60`).then(r => Logic.shuffle(r.Items || []), () => [])));
    if (this.smart !== x) return;
    const add = [];
    for (let i = 0; i < 60; i++) for (const l of found) if (l[i] && !have.has(l[i].Id)) { have.add(l[i].Id); add.push(l[i]); }
    if (!add.length) { this.smart = null; this.draw(); return toast('Keine passenden Lieder gefunden'); }
    add.slice(0, Math.min(40, Math.max(5, Math.floor(up.length / 3)))).forEach((s, i) => { x.add(s.Id); this.list.splice(Math.min(this.list.length, this.pos + 4 + i * 4 - 1), 0, s); });
    this.draw(); this.changed();
  },
  repeat() { S.repeat = {all: 'one', one: ''}[S.repeat] ?? 'all'; save(); this.draw(); toast({all: 'Warteschlange wird wiederholt', one: 'Titel wird wiederholt'}[S.repeat] || 'Wiederholen aus'); },

  // ---- playing
  get a() { return this.t && this.t.url ? this.air : this.els[0]; },
  volume(el) { return (S.volume ?? 1) * (el.track ? Logic.gain(el.track, opt('gain')) : 1) * this.duck * (el === Karaoke.a ? 1 - Karaoke.mix : Karaoke.on && el === this.a ? Karaoke.mix : 1); },
  level() { for (const e of [...this.els, this.air, Karaoke.a]) e.volume = this.volume(e); },
  loud(v) { S.volume = v; save(); this.level(); },
  nudge(d) { this.loud(Math.max(0, Math.min(1, (S.volume ?? 1) + d))); for (const x of Object.values(this.ui)) { x.vol.value = S.volume; fillBar(x.vol); } },
  /** Learns: a song that was heard for a while. */
  /** Heard in private: the server, the mixes and the DJ learn nothing of it. Until the app is closed; books keep their place. */
  hush() {
    if (!this.secret) this.report('Stopped');
    this.secret = !this.secret;
    if (!this.secret && !this.quiet) this.report('');
    toast(this.secret ? 'Privat: Was du hörst, zählt nicht mit' : 'Was du hörst, zählt wieder mit'); this.draw();
  },
  /** Does the sleep timer end with this song? */
  get halts() { const n = this.list[this.pos + 1]; return sleep.end === 'album' ? S.repeat === 'one' || !n || n.AlbumId !== this.t.AlbumId : sleep.end; },
  noted() { if (!this.secret && this.t && !this.t.url && !isBook(this.t) && !this.quiet && this.a.currentTime >= 30) Taste.note(this.t, false); },
  load(el, t, at = 0) {
    let plain = false, ran = false;
    if (el === this.a) this.cease();
    this.unhook(el);
    el.track = t; el.preload = 'auto';
    const broken = (heard, on) => { // a format this machine does not know: let the server make an MP3 of it
      if (plain || t.url) { if (el !== this.a) { el.track = null; return; } if (this.quiet) return; toast(`„${t.Name}“ lässt sich nicht abspielen.`); return ++this.fails <= 3 && this.pos + 1 < this.list.length && this.go(this.pos + 1); }
      this.unhook(el);
      plain = true; el.src = `${S.server}/Audio/${t.Id}/stream.mp3?audioCodec=mp3&audioBitRate=320000`; if (heard) el.currentTime = heard; if (el === this.a && on) el.play().catch(() => {});
    };
    el.onerror = () => {
      if (el.track !== t) return;
      const heard = el.currentTime || at, on = !el.paused, code = (el.error || {}).code;
      if (el !== this.a || this.quiet || own && !t.url) broken(heard, on); else this.hold(heard, on, () => broken(heard, on), code === 2 || ran && code !== 3);
    };
    el.onplaying = () => { ran = true; if (el === this.a) { this.fails = 0; this.cease(); } };
    el.onwaiting = () => stalled(el, n => { if (el === this.a && el.track === t && !(own && !t.url)) this.hold(el.currentTime, true, () => {}, n >= (el.hls || plain ? STUCK_MADE : STUCK)); });
    const own = t.url || Offline.url(t.Id), file = `${S.server}/Audio/${t.Id}/stream?static=true`;
    if (own || !opt('song') || isBook(t)) el.src = own || file; else this.small(el, t, file);
    el.volume = this.volume(el); if (at) el.currentTime = at;
    el.defaultPlaybackRate = el.playbackRate = isPod(t) ? Podcasts.data.rate : t.url ? 1 : isBook(t) ? S.bookRate || 1 : S.rate || 1;
  },
  unhook(el) { if (el.hls) el.hls.close(); el.hls = null; },
  /** The song broke off. With the server away song and place stay, and it goes on by itself; `other` is for a server that is there. */
  hold(at, on, other, dropped) {
    if (this.away) return;
    const el = this.a, t = this.t;
    if (at > this.dropAt + 10) this.drops = 0;
    this.dropAt = at; this.want = on;
    this.away = away({
      there: t.url ? async () => navigator.onLine : reach, // a station or podcast does not come from the server
      back: n => {
        this.away = null;
        if (!n && !(dropped && ++this.drops < 3)) return other();
        this.load(el, t, live(t) ? 0 : at); if (this.want) el.play().catch(() => {});
      },
      lost: n => {
        if (!n) toast('Keine Verbindung, versuche es weiter');
        const i = n < 4 || !this.want ? -1 : this.list.findIndex((x, k) => k > this.pos && Offline.url(x.Id)); // after half a minute a downloaded song is better than silence
        if (i > 0) this.go(i);
      },
      out: () => { this.away = null; toast('Keine Verbindung zum Server.'); el.pause(); }
    });
  },
  cease() { if (this.away) this.away.stop(); this.away = null; },
  /** Converted by the server, in pieces: a converted file as one stream could not be jumped in. A song that is small enough already comes as it is. */
  async small(el, t, file) {
    el.removeAttribute('src'); el.load(); // the old song ends; play() and a place asked for now hold for the new one
    const whole = () => { if (el.hls !== hls) return; const at = el.currentTime, on = !el.paused; el.hls = null; el.src = file; el.currentTime = at; if (on) el.play().catch(() => {}); };
    const hls = el.hls = Object.assign(new Hls(el, whole), {id: Math.random().toString(36).slice(2)}); // without an id of its own the next song would end the conversion of this one
    const url = `${S.server}/Audio/${t.Id}/universal?userId=${S.user}&deviceId=${S.device}&playSessionId=${hls.id}&maxStreamingBitrate=${opt('song') * 1000}&container=mp3,flac,m4a,aac,ogg,opus,wav&transcodingContainer=mp4&transcodingProtocol=hls&audioCodec=aac&enableRedirection=false`;
    try {
      const r = await fetch(url, {headers: {Authorization: auth()}, signal: hls.stop.signal});
      if (!r.ok || !/mpegurl/i.test(r.headers.get('Content-Type'))) { hls.close(); return whole(); }
      const text = await r.text();
      if (el.hls === hls) await hls.open(url, el.currentTime, text);
    } catch { if (el.hls === hls) { hls.close(); whole(); } }
  },
  /** Plays number i of the queue. fade: seconds over the last one; at: start in seconds; quiet: only get ready. */
  go(i, {fade = 0, at = 0, quiet = false} = {}) {
    Karaoke.off(); // before a fade reads the old volume
    this.cease(); this.drops = this.dropAt = 0; this.over = false;
    if (this.t && !this.ended) { this.report('Stopped'); this.noted(); }
    if (i >= this.list.length && i > 0) {
      if (S.repeat === 'all') i = 0; else { this.ended = true; if (Dj.s && Dj.s.started) { this.a.pause(); return Dj.song(); } if (opt('similar') && !this.t.url && !isBook(this.t)) return this.more(); this.a.pause(); House.light(); return; }
    }
    if (i < 0) return;
    const old = this.a, t = this.list[i];
    this.pos = i; this.t = t; this.quiet = quiet; this.ended = false; this.counted = false; this.fading = 0; clearInterval(this.ramp);
    this.session = Math.random().toString(36).slice(2); this.lines = this.first = null; this.off = (S.off || {})[t.Id] || 0;
    if (t.url) { this.els.forEach(e => e.pause()); this.load(this.air, t); }
    else {
      const spare = this.els[1], ready = spare.track === t && !at;
      if (ready && spare.currentTime) spare.currentTime = 0; // the song before, stopped near its end
      this.air.pause();
      if (ready || fade) { if (!ready) this.load(spare, t, at); this.els.reverse(); this.els[0].volume = this.volume(this.els[0]); } else { spare.pause(); spare.track = null; this.load(this.els[0], t, at); }
      if (fade && old !== this.a) this.blend(old, this.a, fade); else if (old !== this.a) old.pause();
    }
    const a = this.a;
    if (!quiet) { if (this.ctx) this.ctx.resume(); a.play().catch(() => {}); this.report(''); }
    this.draw(); this.keep(); this.grow();
    if (!t.url && !isBook(t)) this.lyrics(t); else this.lines = [];
    Dj.song();
    if (navigator.mediaSession) {
      navigator.mediaSession.metadata = new MediaMetadata({title: t.Name, artist: by(t), album: t.Album || '', artwork: cover(t) ? [{src: cover(t, 512), sizes: '512x512'}] : []});
    }
  },
  blend(from, to, sec) {
    const t0 = performance.now(), v = from.volume;
    to.volume = 0;
    this.ramp = setInterval(() => {
      const k = Math.min(1, (performance.now() - t0) / 1000 / sec);
      to.volume = this.volume(to) * Math.sin(k * Math.PI / 2); from.volume = v * Math.cos(k * Math.PI / 2);
      if (k === 1) { clearInterval(this.ramp); from.pause(); from.track = null; }
    }, 60);
  },
  /** Seconds to fade into the next song: never inside an album, a book or with the timer at the end of the song. */
  fadeSec(n) { const c = this.t; return !n || c.url || isBook(c) || isBook(n) || sleep.end || S.repeat === 'one' || c.AlbumId && c.AlbumId === n.AlbumId ? 0 : Math.max(opt('fade'), this.journey ? 6 : 0); },
  /** The queue is over: goes on with songs like the last one. */
  async more() {
    this.a.pause();
    const list = this.list, seen = new Set(list.map(t => t.Id)), r = await api(`/Items/${this.t.Id}/InstantMix?userId=${S.user}&limit=60`).catch(() => null);
    const add = (r && r.Items || []).filter(t => !seen.has(t.Id));
    if (this.list !== list) return;
    if (!add.length) return House.light();
    this.list = [...list, ...add]; this.base.push(...add); this.go(list.length);
  },
  next() {
    if (skips(this.t)) return void (this.a.currentTime += opt('jumpBook'));
    if (!this.t.url && !this.quiet && this.a.currentTime < 30 && (this.list[this.pos + 1] || opt('similar'))) { if (!this.secret) Taste.note(this.t, true); Dj.skipped = !!Dj.s; } // pushed away
    this.go(this.pos + 1);
  },
  back() { if (skips(this.t)) this.a.currentTime -= opt('jumpBook'); else this.a.currentTime > 4 || !this.pos ? this.a.currentTime = 0 : this.go(this.pos - 1); },
  pause() { this.want = false; Dj.hush(); clearInterval(this.ramp); this.level(); this.els[1].pause(); this.a.pause(); },
  toggle() {
    if (!this.a.paused) return this.pause();
    if (this.away) { this.want = true; toast('Keine Verbindung, versuche es weiter'); return this.away.ask(); }
    if (this.ctx) this.ctx.resume(); if (this.quiet) { this.quiet = false; this.report(''); } clipOff();
    if (this.a.error) this.load(this.a, this.t, live(this.t) ? 0 : this.a.currentTime); // given up before: asks again
    this.a.play().catch(() => {});
  },
  report(kind) { if (this.t && !(this.secret && !isBook(this.t)) && !this.t.url && !(this.quiet && kind)) post('/Sessions/Playing' + (kind && '/' + kind), {ItemId: this.t.Id, PlaySessionId: (this.a.hls || {}).id || this.session, PositionTicks: Math.round((this.a.currentTime || 0) * TICKS), IsPaused: this.a.paused, PlayMethod: this.a.hls ? 'Transcode' : 'DirectPlay', CanSeek: true, VolumeLevel: Math.round((S.volume ?? 1) * 100), IsMuted: this.a.muted}); },
  rate(v) { if (isPod(this.t)) Podcasts.data.rate = v; else if (isBook(this.t)) S.bookRate = v; else S.rate = v; save(); for (const e of isPod(this.t) ? [this.air] : this.els) if (e.track) e.playbackRate = e.defaultPlaybackRate = v; },

  /** The queue survives closing the app; at most 500 songs, only what the lists show. */
  keep() {
    if (!this.t || this.t.url) return;
    const from = Math.max(0, this.pos - 100), slim = this.list.slice(from, from + 500).map(({Id, Type, Name, Artists, AlbumArtist, ArtistItems, Album, AlbumId, AlbumPrimaryImageTag, ImageTags, RunTimeTicks, NormalizationGain, AlbumNormalizationGain, Chapters, UserData}) => ({Id, Type, Name, Artists, AlbumArtist, ArtistItems, Album, AlbumId, AlbumPrimaryImageTag, ImageTags, RunTimeTicks, NormalizationGain, AlbumNormalizationGain, Chapters, UserData: {IsFavorite: !!(UserData || {}).IsFavorite}}));
    try { localStorage.setItem('firefree-queue', JSON.stringify({user: S.user, list: slim, pos: this.pos - from, at: this.a.currentTime || 0})); } catch { localStorage.removeItem('firefree-queue'); }
  },
  restore() {
    try {
      const q = JSON.parse(localStorage.getItem('firefree-queue'));
      if (!q || q.user !== S.user || !q.list[q.pos]) return;
      this.list = q.list; this.base = [...q.list]; this.go(q.pos, {at: q.at, quiet: true});
    } catch { localStorage.removeItem('firefree-queue'); }
  },
  reset() { this.cease(); Dj.end(); Karaoke.off(); this.pause(); this.air.pause(); this.els.forEach(this.unhook); this.t = null; this.list = []; localStorage.removeItem('firefree-queue'); document.getElementById('mini').hidden = true; document.body.classList.remove('music'); Bar.send(); },

  /** Right click on a line: plays it again and again; once more, a click on a line or another song ends it. */
  again(l) {
    if (this.loop) { this.loop = null; return toast('Wiederholung beendet'); }
    const next = this.lines.find(x => x.at > l.at), off = this.off / 1000, from = Math.max(0, l.at - off);
    this.loop = {id: this.t.Id, from, to: next ? next.at - off : from + 6}; this.free = 0; this.a.currentTime = from; toast('Zeile wird wiederholt. Nochmal rechts klicken beendet es.');
    clearInterval(this.looping); this.looping = setInterval(() => { const o = this.loop; if (!o || !this.t || this.t.Id !== o.id) { this.loop = null; return clearInterval(this.looping); } if (this.a.currentTime >= o.to) this.a.currentTime = o.from; }, 60);
  },

  // ---- sound: the equalizer and the picture need the song to run through the audio graph, so it is only built when one of them is used
  graph() {
    if (this.ctx) return;
    const c = this.ctx = new AudioContext(), pre = this.pre = c.createGain();
    this.bands = BANDS.map((f, k) => { const b = c.createBiquadFilter(); b.type = k === 0 ? 'lowshelf' : k === 4 ? 'highshelf' : 'peaking'; b.frequency.value = f; return b; });
    this.eye = c.createAnalyser(); this.eye.fftSize = 2048; this.eye.smoothingTimeConstant = 0;
    [pre, ...this.bands, this.eye, c.destination].reduce((x, y) => (x.connect(y), y));
    for (const e of [...this.els, Karaoke.a]) c.createMediaElementSource(e).connect(pre);
    Out.apply(c);
  },
  /** 0..1: how strongly the music moves the DJ's light, gently: its bass, and less than a voice does. */
  pulse() {
    if (!this.t || this.t.url || this.a.paused) return 0;
    this.graph(); if (this.ctx.state === 'suspended') this.ctx.resume();
    const d = this.low = this.low || new Float32Array(this.eye.frequencyBinCount), to = Math.max(4, Math.round(160 / (this.ctx.sampleRate / this.eye.fftSize)));
    this.eye.getFloatFrequencyData(d);
    let top = -99;
    for (let i = 1; i < to; i++) top = Math.max(top, d[i]);
    this.high = Math.max(top, (this.high ?? top) - .02); // loud and quiet songs count the same
    return .55 * Math.max(0, Math.min(1, 1 + (top - this.high) / 18));
  },
  eq(g) {
    S.eq = g.some(Boolean) ? g : null; save();
    if (!S.eq && !this.ctx) return;
    this.graph(); this.ctx.resume(); this.bands.forEach((b, k) => { b.gain.value = g[k]; });
    this.pre.gain.value = 10 ** (-Math.max(0, ...g) / 20); // louder bands must not clip
  },

  // ---- lyrics
  async lyrics(t) {
    const r = await api(`/Audio/${t.Id}/Lyrics`).catch(() => null);
    if (this.t !== t) return;
    this.lines = r && r.Lyrics ? r.Lyrics.map(l => ({at: l.Start == null ? null : l.Start / TICKS, text: l.Text || '', cues: l.Cues || []})) : [];
    Logic.hold(this.lines, TICKS);
    this.drawNow();
  },
  async translate() {
    if (this.first) { this.lines = this.first; this.first = null; return this.drawNow(); }
    const t = this.t, l = this.lines;
    toast('Wird übersetzt …', loopCanvas(LoopLogic.TINY, LoopLogic.THINK));
    try {
      const r = await translate(l.filter(x => x.text).map(x => x.text), `„${t.Name}“ von ${(t.Artists || []).join(', ') || t.AlbumArtist || 'unbekannt'}`);
      if (this.t !== t) return;
      if (!r) return toast('Der Liedtext ist schon in deiner Sprache.');
      let k = 0;
      this.first = l; this.lines = l.map(x => x.text ? {at: x.at, text: r[k++], cues: []} : x); this.drawNow();
    } catch { toast('Übersetzen gerade nicht möglich.'); }
  },
  shift(ms) { this.off = ms ? this.off + ms : 0; S.off = {...S.off, [this.t.Id]: this.off || undefined}; save(); toast(this.off ? `Versatz ${(this.off / 1000).toFixed(1).replace('.', ',')} s` : 'Versatz zurückgesetzt'); this.cur = -1; this.time(); },

  // ---- controls: the bar at the bottom and the big view show the same ones
  /** Buttons and position line; `at` ('mini' or 'big') is where time() finds them again. */
  controls(at) {
    const t = this.t, book = isBook(t), u = this.ui[at] = {};
    const sw = (ic, label, on, run) => { const b = icon(ic, label, run); b.classList.add('sw'); b.classList.toggle('on', !!on); b.ariaPressed = String(!!on); return b; };
    u.play = icon(this.a.paused ? 'play' : 'pause', 'Abspielen oder Pause', () => this.toggle()); u.play.classList.add('go');
    u.bar = h('input', {type: 'range', min: 0, max: (t.RunTimeTicks || 0) / TICKS || 1, step: 'any', value: 0, ariaLabel: 'Position', oninput: () => { this.a.currentTime = +u.bar.value; }});
    u.now = h('span', {className: 'time'}, '0:00'); u.len = h('span', {className: 'time'}, Logic.time((t.RunTimeTicks || 0) / TICKS));
    u.vol = h('input', {type: 'range', className: 'vol', min: 0, max: 1, step: .02, value: S.volume ?? 1, ariaLabel: 'Lautstärke', oninput: () => { this.loud(+u.vol.value); for (const x of Object.values(this.ui)) { x.vol.value = S.volume; fillBar(x.vol); } }});
    fillBar(u.vol); u.vol.addEventListener('wheel', e => { e.preventDefault(); if (e.deltaY && notch(e)) this.nudge(e.deltaY < 0 ? .05 : -.05); }, {passive: false});
    u.keys = live(t) ? [u.play] : isPod(t) ? [icon('back10', opt('jumpBook') + ' Sekunden zurück', () => this.back()), u.play, icon('fwd10', opt('jumpBook') + ' Sekunden vor', () => this.next()), h('button', {className: 'round rate', title: 'Tempo', onclick: () => this.tempo()}, String(Podcasts.data.rate).replace('.', ',') + '×')] : [!book && sw(this.smart ? 'smart' : 'shuffle', this.smart ? 'Smart Shuffle' : 'Zufall', this.mixed, () => this.mix()), icon(book ? 'back10' : 'prev', book ? '30 Sekunden zurück' : 'Zurück', () => this.back()), u.play, icon(book ? 'fwd10' : 'next', book ? '30 Sekunden vor' : 'Weiter', () => this.next()),
      !book && sw(S.repeat === 'one' ? 'one' : 'repeat', 'Wiederholen', S.repeat, () => this.repeat())].filter(Boolean);
    return u;
  },
  ui: {},
  draw() {
    const t = this.t, box = document.getElementById('mini'), u = this.controls('mini');
    box.hidden = false; document.body.classList.add('music');
    box.replaceChildren(h('button', {className: 'song', ariaLabel: 'Läuft gerade öffnen', onclick: () => Dj.s && Dj.s.started ? Dj.open() : this.open(true)}, img(cover(t, 96)), h('span', {}, h('b', {}, t.Name), h('small', {}, [this.secret && !isBook(t) && 'Privat', by(t)].filter(Boolean).join(' · ')))),
      h('div', {className: 'mid'}, h('div', {className: 'keys'}, ...u.keys), live(t) ? h('small', {}, 'Live') : h('div', {className: 'line'}, u.now, u.bar, u.len)), h('div', {className: 'end'}, u.vol, ...(shell ? [icon('pip', 'Mini-Player', () => Small.open())] : []), icon('more', 'Mehr', () => this.menu())));
    box.oncontextmenu = e => { e.preventDefault(); this.menu(); };
    this.drawNow(); Bar.send();
  },
  menu() {
    const t = this.t, synced = this.lines && this.lines.some(l => l.at != null);
    if (t.url) return menu(t.Name, '', [isPod(t) && ['Tempo', () => this.tempo()], ['Einschlaftimer', () => sleepMenu()]]);
    menu(t.Name, by(t), [Dj.s && ['DJ', () => Dj.open()], ...(isBook(t) ? [] : trackActions(t)),
      this.lines && this.lines.length > 0 && [this.first ? 'Originaltext zeigen' : 'Liedtext übersetzen', () => this.translate()], t.Type === 'Audio' && ['Liedtext suchen', () => findLyrics(t)],
      !isBook(t) && [this.secret ? 'Privat hören ausschalten' : 'Privat hören', () => this.hush()],
      synced && ['Liedtext-Versatz', () => { const d = panel('Liedtext-Versatz', h('p', {}, 'Passt den Text an, wenn er zu früh oder zu spät kommt. Gilt nur für dieses Lied.'), h('div', {className: 'head'}, pill('Text später', () => this.shift(-100)), pill('Text früher', () => this.shift(100)), pill('Zurücksetzen', () => this.shift(0)), pill('Fertig', () => d.close(), true))); }],
      ['Tempo', () => this.tempo()],
      ['Klang', soundPanel], ['Einschlaftimer', () => sleepMenu()], ['Abspielen auf …', () => Remote.pick([t.Id], this.a.currentTime, () => this.pause())], !isBook(t) && ['Info zum Titel', () => trackInfo(t)]]);
  },

  tempo() { menu('Tempo', '', RATES.map(r => [String(r).replace('.', ',') + '×' + (this.a.playbackRate === r ? ' ✓' : ''), () => { this.rate(r); this.draw(); }])); },

  // ---- big view
  open(on) { document.getElementById('now').hidden = !on; document.body.classList.toggle('sheet', on); clearInterval(this.eyes); if (on) { this.eyes = setInterval(() => this.time(), 90); this.drawNow(); this.last = 0; requestAnimationFrame(x => this.sing(x)); } },
  drawNow() {
    const box = document.getElementById('now'), t = this.t;
    if (box.hidden || !t) return;
    const lines = this.lines || [], synced = lines.some(l => l.at != null), book = isBook(t), top = (box.querySelector('.queue') || {}).scrollTop || 0, u = this.controls('big');
    this.rows = lines.map(l => h(synced ? 'button' : 'p', {dir: 'auto', className: 'lyric', oncontextmenu: synced ? e => { e.preventDefault(); this.again(l); } : null, onclick: synced ? () => { this.free = 0; this.loop = null; this.a.currentTime = Math.max(0, l.at - this.off / 1000); } : null}, ...(l.cues.length ? words(l) : [l.text || '♪'])));
    this.cur = null;
    const link = (id, text) => id ? h('a', {href: '#/item/' + id, onclick: () => this.open(false)}, text) : text, art = cover(t, 900);
    const views = t.url ? [] : book ? ['Kapitel', 'Lesezeichen'] : ['Liedtext', 'Als Nächstes', 'Visualizer'], empty = !book && this.lines && !lines.length;
    let view = views.includes(this.view) ? this.view : views[0];
    if (view === 'Liedtext' && empty && !this.view) view = 'Als Nächstes'; // nothing to read: show what comes, unless the text was asked for
    const old = box.querySelector('.glow'), glow = old && old.dataset.of === art ? old : h('div', {className: 'glow'}, art && img(cover(t, 200)));
    if (glow !== old) { glow.dataset.of = art; this.art = img(art); this.art.loading = 'eager'; } // the same cover stays when only the tab changes
    const side = view === 'Liedtext' ? h('div', {className: 'lyrics' + (synced ? ' synced' : ''), onwheel: () => { this.free = performance.now() + 4000; }, ontouchmove: () => { this.free = performance.now() + 4000; }}, ...(this.rows.length ? this.rows : [h('p', {className: 'mute'}, this.lines ? 'Kein Liedtext vorhanden.' : 'Liedtext wird geladen')]))
      : view === 'Visualizer' ? visual()
      : view === 'Lesezeichen' ? h('div', {className: 'queue'}, ...(marks(t).length ? marks(t).map(m => h('div', {className: 'track'}, h('button', {className: 'hit', onclick: () => { this.a.currentTime = m; }}, h('span', {className: 'tt'}, h('b', {}, chapterAt(t, m)), h('small', {}, Logic.time(m)))), icon('close', 'Lesezeichen löschen', () => { S.marks[t.Id] = marks(t).filter(x => x !== m); save(); this.drawNow(); }))) : [h('small', {}, 'Noch keine Lesezeichen.')]))
      : view === 'Kapitel' ? h('div', {className: 'queue'}, ...(t.Chapters || []).map((c, k) => h('button', {className: 'track hit', onclick: () => { this.a.currentTime = c.StartPositionTicks / TICKS; }}, h('span', {className: 'n'}, k + 1), h('span', {className: 'tt'}, h('b', {}, c.Name || 'Kapitel ' + (k + 1))), h('span', {className: 'time'}, Logic.time(c.StartPositionTicks / TICKS)))))
      : view && h('div', {className: 'queue'}, ...this.list.slice(this.pos + 1, this.pos + 300).map((x, k) => this.queued(x, this.pos + 1 + k)), h('small', {}, S.repeat ? 'Danach: von vorn' : opt('similar') ? 'Danach: ähnliche Titel' : 'Danach: Ende'));
    if (!t.url && !book && lines.length) Karaoke.look(t);
    box.className = view ? '' : 'alone';
    box.replaceChildren(...[glow, icon('down', 'Schließen', () => this.open(false)),
      h('div', {className: 'deck'}, this.art,
        h('div', {className: 'what'}, h('div', {}, h('h2', {}, t.Name), h('p', {}, this.secret && !isBook(t) && 'Privat · ', ...(t.ArtistItems && t.ArtistItems.length ? t.ArtistItems.flatMap((x, k) => [k ? ', ' : '', link(x.Id, x.Name)]) : [by(t)]), t.Album && ' · ', t.Album && link(t.AlbumId, t.Album))), !t.url && liked(t), icon('more', 'Mehr', () => this.menu())),
        !live(t) && h('div', {className: 'pos'}, u.bar, u.now, u.len), h('div', {className: 'keys'}, ...u.keys), h('div', {className: 'loud'}, svg('quiet'), u.vol, svg('loud'))),
      view && h('div', {className: 'side'}, h('div', {className: 'head'}, ...views.map(v => pill(v, () => { this.view = v; this.drawNow(); }, v === view)), h('span', {className: 'grow'}),
        view === 'Liedtext' && lines.length > 0 && Karaoke.button(), view === 'Liedtext' && lines.length > 0 && pill(this.first ? 'Original' : 'Übersetzen', () => this.translate()), view === 'Lesezeichen' && pill('Hier setzen', () => { const m = Math.floor(this.a.currentTime); if (marks(t).some(x => Math.abs(x - m) < 3)) return toast('Hier ist schon eins.'); S.marks = {...S.marks, [t.Id]: [...marks(t), m].sort((a, b) => a - b)}; save(); this.drawNow(); }, null, 'plus'), view === 'Als Nächstes' && this.list.some(x => !x.url) && pill('Als Playlist speichern', () => toPlaylist(this.list.filter(x => !x.url).map(x => x.Id)), null, 'plus'), view === 'Als Nächstes' && this.list.length > this.pos + 1 && pill('Leeren', () => this.clear())), view === 'Liedtext' && Karaoke.slider(), side)].filter(Boolean));
    if (box.querySelector('.queue')) box.querySelector('.queue').scrollTop = top;
    this.time();
  },
  queued(t, i) {
    const e = trackRow(this.smart && this.smart.has(t.Id) ? {...t, Artists: ['Vorschlag', by(t)].filter(Boolean)} : t, () => this.go(i), null, [['Nach vorn holen', () => this.move(i, this.pos + 1)], ['Aus der Warteschlange entfernen', () => this.remove(i), 'bad']]);
    return dragRow(e, i, (from, to) => this.move(from, to));
  },

  time() {
    const a = this.a, t = a.currentTime, d = a.duration, n = this.list[this.pos + 1];
    if (!this.t || live(this.t)) return;
    for (const u of Object.values(this.ui)) { if (isFinite(d)) u.bar.max = d; u.bar.value = t; fillBar(u.bar); u.now.textContent = Logic.time(t); }
    if (isPod(this.t)) return Podcasts.keep(this.t, a);
    if (!this.counted && t > 1) { this.counted = true; if (!this.secret) S.heard = [this.t.Id, ...(S.heard || []).filter(i => i !== this.t.Id)].slice(0, 1000); save(); }
    if (n && isFinite(d) && !a.paused && !this.fading && S.repeat !== 'one' && !this.halts) { // get the next song ready, fade when it is time
      const f = this.fadeSec(n);
      if (d - t < 20 + f && this.els[1].track !== n && !n.url) this.load(this.els[1], n);
      if (f && d > 3 * f && d - t <= f) { this.fading = 1; return this.go(this.pos + 1, {fade: d - t}); }
    }
  },
  /** One frame of the lyrics: which line, how much of each word is sung, and the glide to the line. */
  sing(now) {
    if (document.getElementById('now').hidden) return;
    requestAnimationFrame(x => this.sing(x));
    const dt = Math.min(.1, (now - (this.last || now)) / 1000), box = this.rows && this.rows[0] && this.rows[0].parentNode;
    this.last = now;
    if (!box || !box.isConnected || !this.lines.some(l => l.at != null)) return;
    const at = this.a.currentTime + this.off / 1000;
    let k = -1;
    while (k + 1 < this.lines.length && (this.lines[k + 1].at ?? 0) <= at + .15) k++;
    const e = this.rows[k], first = this.cur == null;
    if (k !== this.cur) {
      if (this.rows[this.cur]) this.rows[this.cur].classList.remove('on');
      if (e) e.classList.add('on');
      this.cur = k;
    }
    if (!e) { this.y = box.scrollTop; return; } // before the first line
    for (const w of e.children) { const f = Logic.sung(at, w.at, w.end); if (f !== w.f) w.style.setProperty('--f', (w.f = f) * 100 + '%'); }
    if (now < (this.free || 0)) { this.y = box.scrollTop; return; } // the user is reading elsewhere
    const goal = Math.max(0, Math.min(box.scrollHeight - box.clientHeight, e.offsetTop - box.offsetTop - box.clientHeight * .4 + e.offsetHeight / 2));
    this.y = first || matchMedia('(prefers-reduced-motion: reduce)').matches ? goal : this.y + (goal - this.y) * (1 - Math.exp(-dt * 6));
    if (Math.abs(box.scrollTop - this.y) > .4) box.scrollTop = this.y;
  },
};
for (const e of [...Music.els, Music.air]) {
  if (e !== Music.air) e.crossOrigin = 'anonymous'; // for the equalizer; radio stations do not allow it
  e.ontimeupdate = () => { if (e === Music.a) Music.time(); };
  e.onended = () => {
    if (e !== Music.a) return;
    if (Music.halts) { House.night(); sleep(0); e.currentTime = 0; setTimeout(() => Music.report('Progress')); return; } // told only after the good night
    if (!Music.t.url && !Offline.url(Music.t.Id) && !Music.over && Logic.earlyEnd(e.currentTime, (Music.t.RunTimeTicks || 0) / TICKS)) return Music.hold(e.currentTime, true, () => { Music.over = true; e.onended(); }, true);
    if (isPod(Music.t)) { Podcasts.mark(Music.t.key, true); return; } // also with "repeat" on
    if (S.repeat === 'one') { Music.noted(); Music.report('Stopped'); e.currentTime = 0; Music.counted = false; e.play(); Music.report(''); return; }
    if (isBook(Music.t)) return Music.report('Stopped');
    Music.go(Music.pos + 1);
  };
  e.onplay = e.onpause = () => { if (!e.paused) Sample.stop(false); if (e !== Music.a || !Music.t) return; if (!e.paused) House.light(Music.t); for (const u of Object.values(Music.ui)) setIcon(u.play, e.paused ? 'play' : 'pause'); Bar.send(); if (!(e.ended && Music.halts)) Music.report('Progress'); if (e.paused) { if (!e.ended) Dj.hush(); Music.keep(); if (isPod(Music.t)) Podcasts.keep(Music.t, e, true); } };
}
setInterval(() => { if (Music.t && !Music.a.paused) { Music.report('Progress'); Music.keep(); } }, 10000);
/** The keys outside the page (media keys, buttons in the taskbar): the video while one is open, else the music. */
const Keys = {
  play: () => Video.v ? Video.resume() : Music.t && Music.a.paused && Music.toggle(), pause: () => Video.v ? Video.pause() : Music.t && Music.pause(), toggle: () => Video.v ? Video.toggle() : Music.t && Music.toggle(),
  next: () => Video.v ? Video.playNext() : Music.t && Music.next(), back: () => Video.v ? Video.jump(-opt('jump')) : Music.t && Music.back(),
};
if (navigator.mediaSession) for (const [k, f] of Object.entries({play: Keys.play, pause: Keys.pause, nexttrack: Keys.next, previoustrack: Keys.back})) navigator.mediaSession.setActionHandler(k, f);

/** The words of a line with their times (karaoke); text between two words belongs to the one before. */
function words(l) {
  return Logic.cues(l.text, l.cues).map(c => { const s = h('span', {}, c.text); s.at = c.start / TICKS; s.end = c.end / TICKS; return s; });
}
/** Bars that move with the music. */
/** Other lyrics for a song, found by the server; the words are replaced only after they were read and agreed to. */
async function findLyrics(t) {
  const why = e => e.status === 403 ? 'Dein Konto darf Liedtexte nicht ändern.' : 'Der Server antwortet nicht.';
  const box = h('div', {className: 'rows'}, h('p', {className: 'mute', role: 'status'}, 'Der Server sucht …')), d = panel('Liedtext suchen', h('p', {}, t.Name + ' · ' + by(t)), box);
  const [l, old] = await Promise.all([api(`/Audio/${t.Id}/RemoteSearch/Lyrics`).catch(why), api(`/Audio/${t.Id}/Lyrics`).catch(e => e.status === 404 ? null : 'unknown')]);
  if (!Array.isArray(l) || !l.length) return box.replaceChildren(h('p', {className: 'mute', role: 'status'}, typeof l === 'string' ? l : 'Nichts gefunden. Der Server sucht nur, wenn in Jellyfin eine Erweiterung für Liedtexte eingerichtet ist.'));
  const lines = x => ((x.Lyrics || {}).Lyrics || []), timed = x => lines(x).some(y => y.Start != null), has = old && (old === 'unknown' || (old.Lyrics || []).length > 0), exact = has && (old.Lyrics || []).some(y => (y.Cues || []).length);
  box.replaceChildren(...l.map(x => h('button', {className: 'set', onclick: () => {
    const p = panel('Diesen Liedtext nehmen?', h('div', {className: 'lyric-new', tabIndex: 0}, lines(x).map(y => y.Text).join('\n')),
      h('p', {}, exact ? 'Der jetzige Text läuft Wort für Wort mit, der neue kann das vielleicht nicht. Er ersetzt ihn auf dem Server für alle Benutzer, das lässt sich hier nicht rückgängig machen.' : has ? 'Er ersetzt den jetzigen Text auf dem Server für alle Benutzer. Das lässt sich hier nicht rückgängig machen.' : 'Der Text wird auf dem Server gespeichert, für alle Benutzer.'),
      h('div', {className: 'head'}, pill('Abbrechen', () => p.close()), pill(has ? 'Ersetzen' : 'Speichern', async () => {
        p.close();
        try { await api(`/Audio/${t.Id}/RemoteSearch/Lyrics/${encodeURIComponent(x.Id)}`, {method: 'POST'}); } catch (e) { return toast(why(e)); }
        d.close(); toast('Liedtext gespeichert');
        if (Music.t && Music.t.Id === t.Id) { Music.first = null; Music.lyrics(Music.t); }
      }, true)));
  }}, h('span', {}, (lines(x).find(y => (y.Text || '').trim()) || {}).Text || 'Ohne Text', h('small', {}, [x.ProviderName, timed(x) ? 'läuft mit' : 'ohne Zeiten', lines(x).length + (lines(x).length === 1 ? ' Zeile' : ' Zeilen')].filter(Boolean).join(' · '))), svg('fwd'))));
}
/** The average colour of a picture. */
const tint = src => new Promise((done, fail) => h('img', {crossOrigin: 'anonymous', src, onerror: fail, onload() {
  const k = h('canvas', {width: 1, height: 1}).getContext('2d'); k.drawImage(this, 0, 0, 1, 1); done([...k.getImageData(0, 0, 1, 1).data].slice(0, 3));
}}));
/** The whole spectrum as one wave in the cover's colours, low notes left, high ones right, two slower echoes behind (like TV and phone). */
function visual() {
  Music.graph(); Music.ctx.resume();
  const W = 960, H = 480, N = 48, c = h('canvas', {className: 'visual', width: W, height: H, ariaLabel: 'Visualizer'}), g = c.getContext('2d'), db = new Float32Array(Music.eye.frequencyBinCount), rows = [0, 1, 2].map(() => new Array(N).fill(0));
  let shown = false, last = 0, peak = -50, song = null, fill = ['#c06', '#c6c', '#66f'];
  const colours = t => { // average colour of the cover, turned a little for low and high notes
    song = t; const src = cover(t, 64); if (!src) return;
    tint(src).then(c => { const [hue, sat] = Logic.hue(...c); if (song === t) fill = [-40, 0, 45].map(d => `hsl(${(hue + d + 360) % 360} ${sat}% 60%)`); }, () => {});
  };
  const paint = now => {
    if (c.isConnected) shown = true; else if (shown) return;
    if (c.isConnected && !document.hidden) {
      const dt = Math.min(.1, (now - last) / 1000 || .016), t = Music.list[Music.pos]; last = now;
      if (t && t !== song) colours(t);
      Music.eye.getFloatFrequencyData(db);
      const [to, top] = Logic.bands(db, Music.ctx.sampleRate, N, peak); peak = top;
      g.clearRect(0, 0, W, H);
      const lin = g.createLinearGradient(0, 0, W, 0); fill.forEach((x, k) => lin.addColorStop(k / 2, x)); g.fillStyle = lin; g.strokeStyle = '#fffc'; g.lineWidth = 3;
      for (let k = 2; k >= 0; k--) {
        const r = rows[k]; to.forEach((v, n) => r[n] += (v - r[n]) * (1 - Math.exp(-dt * (v > r[n] ? 26 - 7 * k : [9, 3.2, 1.4][k]))));
        const y = Array.from({length: N + 2}, (_, n) => n === 0 || n === N + 1 ? 0 : H * .47 * Math.min(1, n / 5, (N + 1 - n) / 5) * (r[n - 1] * .5 + (r[Math.max(0, n - 2)] + r[Math.min(N - 1, n)]) * .25));
        const line = (sign, back) => y.forEach((_, m) => { const n = back ? N + 1 - m : m, q = back ? n + 1 : n - 1, x = n * W / (N + 1), v = H / 2 + sign * y[n]; if (!m) back ? g.lineTo(x, v) : g.moveTo(x, v); else g.quadraticCurveTo(q * W / (N + 1), H / 2 + sign * y[q], (q + n) / 2 * W / (N + 1), H / 2 + sign * (y[q] + y[n]) / 2); if (m === N + 1) g.lineTo(x, v); });
        g.globalAlpha = [.95, .5, .28][k]; g.beginPath(); line(-1); line(1, true); g.closePath(); g.fill();
        if (!k) { g.globalAlpha = 1; g.beginPath(); line(-1); g.stroke(); }
      }
    }
    if (!document.getElementById('now').hidden) requestAnimationFrame(paint);
  };
  requestAnimationFrame(paint);
  return c;
}
function soundPanel() {
  const g = [...(S.eq || EQ.Aus)], own = S.eqOwn || [], all = [...own, ...Object.entries(EQ)], now = () => (all.find(([, v]) => v.every((x, k) => x === g[k])) || ['Eigener'])[0]; // own ones: [name, bands]
  const pick = select(now(), [...Object.keys(EQ), ...own.map(x => x[0]), 'Eigener'].map(n => [n, n]), n => { const v = (all.find(x => x[0] === n) || [])[1]; if (v) { v.forEach((x, k) => { g[k] = x; bars[k].value = x; fillBar(bars[k]); }); Music.eq([...g]); } mine(); });
  const bars = g.map((x, k) => h('input', {type: 'range', min: -9, max: 9, step: 1, value: x, ariaLabel: BANDS[k] + ' Hertz', oninput: () => { g[k] = +bars[k].value; fillBar(bars[k]); pick.value = now(); mine(); Music.eq([...g]); }}));
  bars.forEach(fillBar);
  const keep = l => { S.eqOwn = l; save(); d.close(); soundPanel(); }, others = n => (S.eqOwn || []).filter(x => x[0] !== n);
  const save_ = pill('Speichern', () => enter('Name der Vorgabe', {max: 30, check: n => Object.hasOwn(EQ, n) || n === 'Eigener' ? 'Den Namen gibt es schon.' : ''}, n => keep([...others(n), [n, [...g]]])));
  const drop = pill('Löschen', () => keep(others(pick.value))), mine = () => { drop.hidden = !own.some(x => x[0] === pick.value); };
  mine();
  const d = panel('Klang', h('div', {className: 'rows'}, line('Voreinstellung', '', pick), ...bars.map((b, k) => line(BANDS[k] < 1000 ? BANDS[k] + ' Hz' : BANDS[k] / 1000 + ' kHz', '', b))), h('div', {className: 'head'}, drop, save_));
}

// ------------------------------------------------------------------ output device; '' = the computer's standard one. Needs a secure context (the shell marks the app as one)
const Out = {
  can: () => !!navigator.mediaDevices && 'setSinkId' in HTMLMediaElement.prototype,
  apply(x) { const id = S.out || ''; if (x && x.setSinkId && (x.sinkId || '') !== id) x.setSinkId(id).then(() => { if (x === Video.ac) Video.hear(); }).catch(() => {}); }, // a device that is gone: stays on the standard one
  set(id) { S.out = id; save(); for (const x of [...Music.els, Music.air, Karaoke.a, Music.ctx, Voice.ctx, Video.ac, Video.v]) this.apply(x); },
  async panel() {
    try { (await navigator.mediaDevices.getUserMedia({audio: true})).getTracks().forEach(t => t.stop()); } catch {} // the devices have names only with this permission
    const l = (await navigator.mediaDevices.enumerateDevices()).filter(x => x.kind === 'audiooutput' && x.deviceId && x.label && !['default', 'communications'].includes(x.deviceId));
    if (!l.length) return toast('Die Geräte lassen sich nicht auflisten.');
    menu('Ausgabegerät', '', [['', 'Standard des Computers'], ...l.map(x => [x.deviceId, x.label])].map(([id, t]) => [t, () => this.set(id), id === (S.out || '') && 'ok']));
  },
};
// every other sound (title music, trailers, the DJ's clips) takes the same way out
const playSound = HTMLMediaElement.prototype.play;
HTMLMediaElement.prototype.play = function () { Out.apply(this); return playSound.call(this); };

// ------------------------------------------------------------------ translation: the user's own Gemini key first, else Google; the lines of the song leave the device, for Gemini also title and artist
async function translate(lines, song) {
  const key = S.gemini, uniq = [...new Set(lines)]; // a chorus is sent once
  let why = '';
  // best first; with web search (free keys are refused at once), without, then other models join in when the big one is overloaded
  const gemini = (model, web) => async () => {
    const got = await geminiAsk(model, `Übersetze den Liedtext von ${song} originalgetreu in die Sprache mit dem Code "de". ${web ? 'Suche zuerst im Internet, worum es in dem Lied geht und was Slang, Redewendungen, Namen und Anspielungen darin bedeuten. ' : ''}Lies dann das ganze Lied, bevor du übersetzt: wer spricht zu wem, in welchem Ton. Gib die gemeinte Bedeutung wieder: Slang, Umgangssprache, Schimpfwörter und Redewendungen so, wie man sie in der Zielsprache wirklich sagt, nicht Wort für Wort, nichts beschönigen, nichts erklären, nichts dazuerfinden. Geht ein Satz über mehrere Zeilen, übersetze ihn als einen Satz und verteile ihn wieder auf dieselben Zeilen. Sprachbilder müssen in der Zielsprache einen Sinn ergeben. Prüfe zum Schluss jede Zeile: Würde ein Muttersprachler das so sagen oder singen? Wenn nicht, formuliere sie neu, ohne den Sinn zu ändern. Gleiche Wörter und Anreden bleiben im ganzen Lied gleich. Die Zeilen können Dialekt sein, auch algerisches Arabisch (Darja) in arabischer Schrift oder in lateinischen Buchstaben mit Ziffern (3 = ع, 7 = ح, 9 = ق), gemischt mit Französisch. Zeilen, die schon in der Zielsprache sind, bleiben unverändert. Antworte nur mit einem JSON-Array: für jede Eingabezeile ein Objekt mit derselben Nummer n und der Übersetzung t.\n\n${JSON.stringify(uniq.map((t, n) => ({n, t})))}`,
      G.array(G.object({n: G.integer, t: G.string})), {web});
    const t = Logic.fill(lines, uniq, got);
    if (!t) throw Error('Gemini lieferte nicht alle Zeilen');
    return t;
  };
  if (key) try {
    return await Logic.first([gemini('gemini-flash-latest', true), gemini('gemini-flash-latest'), gemini('gemini-3.6-flash'), gemini('gemini-flash-lite-latest'), gemini('gemini-3.1-flash-lite')], 5000);
  } catch (e) { why = e instanceof SyntaxError ? 'Gemini-Antwort unlesbar' : e.name === 'TimeoutError' ? 'Gemini ist gerade überlastet' : /^Gemini/.test(e.message) ? e.message : 'Gemini nicht erreichbar'; }
  if (why) toast(why + ', Google übersetzt.');
  const ask = async (l, from) => {
    const r = await fetch(`https://translate.googleapis.com/translate_a/t?client=gtx&sl=${from}&tl=de`, {method: 'POST', signal: AbortSignal.timeout(14000), body: new URLSearchParams(l.map(q => ['q', q]))});
    if (!r.ok) throw new Error('HTTP ' + r.status);
    let d = await r.json();
    if (l.length === 1 && !Array.isArray(d[0])) d = [d.length > 1 ? d : d[0]];
    if (d.length !== l.length) throw new Error('lines');
    return d.map(x => Array.isArray(x) ? x : [x, '']);
  };
  const d = await ask(lines, 'auto');
  return d.every(x => x[1] === 'de') ? null : d.map((x, k) => x[1] === 'de' ? lines[k] : x[0]);
}
