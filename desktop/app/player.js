'use strict';
const TICKS = 1e7, MSE = window.MediaSource || window.ManagedMediaSource;
const canMse = c => !!MSE && MSE.isTypeSupported(`video/mp4; codecs="${c}"`);

/** Seconds buffered from the playhead on; -1 when the playhead itself has nothing. */
function ahead(v) {
  const b = v.buffered, t = v.currentTime;
  for (let i = 0; i < b.length; i++) if (t >= b.start(i) - .3 && t < b.end(i)) return b.end(i) - t;
  return -1;
}

// ------------------------------------------------------------------ HLS (fMP4) through Media Source: the token stays in the header
class Hls {
  constructor(video, onError) { this.most = 40; this.v = video; this.onError = onError; this.stop = new AbortController(); this.next = 0; this.busy = false; }

  async get(url, kind) {
    for (let n = 0; ; n++) try {
      const r = await fetch(url, {headers: {Authorization: this.auth || auth()}, signal: this.stop.signal});
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return await r[kind]();
    } catch (e) { if (this.stop.signal.aborted || n >= 5) throw e; await new Promise(ok => setTimeout(ok, 500 * 2 ** n)); } // about 15 s: a short network gap
  }

  async open(url, at, text) {
    const master = Logic.m3u8(text || await this.get(url, 'text'), url), list = Logic.m3u8(await this.get(master.url, 'text'), master.url);
    if (!list.init || !list.segs.length) throw new Error('Leerer Stream');
    await this.begin(master.codecs, list, at);
  }

  /** Plays a list of segments; their parts come through get(). */
  async begin(codecs, list, at) {
    this.segs = list.segs;
    this.ms = new MSE();
    this.src = URL.createObjectURL(this.ms);
    this.v.disableRemotePlayback = true; // needed by ManagedMediaSource (iPhone)
    this.v.src = this.src;
    await new Promise(ok => this.ms.addEventListener('sourceopen', ok, {once: true}));
    this.sb = this.ms.addSourceBuffer(`video/mp4; codecs="${codecs}"`);
    this.ms.duration = list.duration;
    this.init = list.init;
    this.seek(at);
    this.v.currentTime = at;
    // go on where the part under the playhead ends: after a jump back `next` would still point behind the part further on
    this.onseek = () => { const a = this.ahead(); this.seek(this.v.currentTime + (a > 0 ? a + .3 : 0)); this.fill(); };
    this.v.addEventListener('seeking', this.onseek);
    this.tick = setInterval(() => this.fill(), 500);
    this.fill(); // not awaited: playing starts with the first part, not after the whole buffer
  }

  seek(t) { const i = this.segs.findIndex(s => t < s.end); this.next = i < 0 ? this.segs.length : i; this.fresh = true; }

  ahead() { return ahead(this.v); }

  write(fn) {
    return new Promise((ok, no) => {
      this.sb.onupdateend = ok; this.sb.onerror = () => no(new Error('Format')); // error comes before updateend
      try { fn(); } catch (e) { no(e); }
    });
  }

  async fill() {
    if (this.busy || this.stop.signal.aborted) return;
    this.busy = true;
    try {
      while (this.next < this.segs.length && this.ahead() < this.most && !this.stop.signal.aborted) {
        const i = this.next;
        // the server starts a new conversion after a jump: its init segment belongs to the segments that follow
        const data = await this.get(this.segs[i].url, 'arrayBuffer');
        if (this.next !== i) continue; // jumped meanwhile
        if (this.fresh) { const init = await this.get(this.init, 'arrayBuffer'); await this.write(() => this.sb.appendBuffer(init)); this.fresh = false; }
        const t = this.v.currentTime;
        if (this.v.buffered.length && this.v.buffered.start(0) < t - 90) await this.write(() => this.sb.remove(0, t - 60));
        try { await this.write(() => this.sb.appendBuffer(data)); }
        catch (e) { if (e.name !== 'QuotaExceededError' || this.ahead() < 8) throw e; this.most = Math.max(8, this.ahead() - 2); break; } // the browser's buffer is full: less ahead
        if (this.next === i) this.next = i + 1;
        this.gap();
      }
      if (this.next >= this.segs.length && this.ms.readyState === 'open' && !this.sb.updating) this.ms.endOfStream();
    } catch (e) { if (!this.stop.signal.aborted) { this.close(); this.onError(e); } } finally { this.busy = false; }
  }

  /** Copied video is cut at key frames, so a segment may start a little after its listed time: go there instead of waiting forever. */
  gap() {
    const b = this.v.buffered, t = this.v.currentTime;
    if (this.ahead() >= 0) return;
    for (let i = 0; i < b.length; i++) if (b.start(i) > t && b.start(i) - t < 12) { this.v.currentTime = b.start(i) + .05; return; }
  }

  close() {
    this.stop.abort();
    clearInterval(this.tick);
    if (this.onseek) this.v.removeEventListener('seeking', this.onseek);
    if (this.src) URL.revokeObjectURL(this.src);
  }
}

// ------------------------------------------------------------------ what this machine can play
const broken = new Set(); // codecs this machine claims to know but shows no picture for
/** "Automatisch": how much the line to this server carries, measured like Jellyfin's own page does. No limit at home. */
const Line = {
  rate: 0, at: 0, of: '',
  measure() {
    if (opt('quality') !== -1 || !S.token) return Promise.resolve();
    if (this.of !== S.server) { this.of = S.server; this.at = this.rate = 0; }
    if (Date.now() - this.at > 36e5) { this.at = Date.now(); this.job = this.test(S.server); } // the last rate counts until the new one is there
    return this.job;
  },
  async test(server) {
    let best = 0;
    try {
      if ((await api('/System/Endpoint')).IsInNetwork) { if (this.of === server) this.rate = 0; return; }
      for (const [size, enough] of [[5e5, 5e5], [1e6, 2e7], [3e6, 5e7]]) {
        const t = performance.now(), n = (await (await fetch(`${server}/Playback/BitrateTest?Size=${size}`, {headers: {Authorization: auth()}, cache: 'no-store', signal: AbortSignal.timeout(5000)})).arrayBuffer()).byteLength;
        const now = n * 8000 / (performance.now() - t); best = Math.max(best, now);
        if (now < enough) break;
      }
    } catch {} // what was measured so far counts
    if (best && this.of === server) this.rate = Math.max(5e5, Math.round(best * .7));
  },
};
const maxRate = file => ({1080: 12e6, 720: 5e6, 480: 2e6}[opt('quality')] || !file && Line.rate || 120e6);
/** `file`: for a download, which is kept as MP4. */
function deviceProfile(plain, file) {
  const video = ['h264'];
  if (!plain && !broken.has('hevc') && canMse('hvc1.2.4.L153.B0')) video.push('hevc');
  if (!plain && !broken.has('av1') && canMse('av01.0.12M.10')) video.push('av1');
  const wide = {1080: 1920, 720: 1280, 480: 854}[opt('quality')], rate = maxRate(file), can = t => !plain && !!document.createElement('video').canPlayType(t);
  // MKV straight from the file: otherwise the server repacks it at every start and every jump
  const mkv = !file && can('video/x-matroska'), sound = ['aac', 'mp3', 'opus', 'flac', ...(mkv ? [['ac3', 'ac-3'], ['eac3', 'ec-3']].filter(([n, c]) => !broken.has(n) && can(`video/mp4; codecs="${c}"`)).map(x => x[0]) : [])];
  const no = (Property, Value) => ({Condition: 'EqualsAny', Property, Value, IsRequired: false});
  return {
    MaxStreamingBitrate: rate, MaxStaticBitrate: rate,
    DirectPlayProfiles: [{Type: 'Video', Container: mkv ? 'mp4,m4v,mkv' : 'mp4,m4v', VideoCodec: video.join(','), AudioCodec: sound.join(',')}],
    TranscodingProfiles: [{Type: 'Video', Protocol: 'hls', Container: 'mp4', Context: 'Streaming', VideoCodec: video.join(','), AudioCodec: 'aac', MaxAudioChannels: '6', MinSegments: 1, BreakOnNonKeyFrames: false}],
    CodecProfiles: [
      ...(wide ? [{Type: 'Video', Conditions: [{Condition: 'LessThanEqual', Property: 'Width', Value: String(wide), IsRequired: false}]}] : []),
      {Type: 'Video', Codec: 'h264', Conditions: [no('VideoProfile', 'high|main|baseline|constrained baseline'), no('VideoRangeType', 'SDR')]},
      {Type: 'VideoAudio', Conditions: [{Condition: 'Equals', Property: 'IsSecondaryAudio', Value: 'false', IsRequired: false}]}, // a browser plays only the first track of a file
      {Type: 'Video', Codec: 'hevc,av1', Conditions: [{Condition: 'LessThanEqual', Property: 'VideoBitDepth', Value: '10', IsRequired: false}, no('VideoRangeType', 'SDR|HDR10|HDR10Plus|HLG|DOVIWithHDR10|DOVIWithHLG|DOVIWithSDR|DOVIWithHDR10Plus')]}],
    SubtitleProfiles: ['vtt', 'ass', 'ssa'].map(Format => ({Format, Method: 'External'})),
  };
}

const post = (path, body) => api(path, {method: 'POST', body}).catch(() => {}); // reports: playback never waits for them

/** Preview pictures of a film. The server keeps sheets of many small ones (up to 20 MB each); here every sheet is made small once. */
function frames(id, trick) {
  const tp = Object.entries(trick || {})[0];
  if (!tp) return null;
  const [w, i] = Object.entries(tp[1]).sort((a, b) => a[0] - b[0])[0], per = i.TileWidth * i.TileHeight, sheets = new Map();
  let want = 0, wait, closed = false;
  const sheet = async n => { // undefined if it cannot be had
    if (!sheets.has(n)) sheets.set(n, (async () => {
      const r = await fetch(`${S.server}/Videos/${id}/Trickplay/${w}/${n}.jpg?mediaSourceId=${tp[0]}`, {headers: {Authorization: auth()}});
      if (!r.ok) throw 0;
      const m = await createImageBitmap(await r.blob(), {resizeWidth: 256 * i.TileWidth, resizeQuality: 'low'});
      if (closed) { m.close(); return; }
      sheets.set(n, m); return m;
    })());
    try { return await sheets.get(n); } catch { setTimeout(() => sheets.get(n) instanceof Promise && sheets.delete(n), 5000); }
  };
  return {
    /** Draws the picture at t seconds; the canvas stays hidden while its sheet is on the way. */
    at(cv, t) {
      want = Math.min(i.ThumbnailCount - 1, Math.floor(t * 1000 / i.Interval));
      const n = Math.floor(want / per), have = sheets.get(n);
      const draw = m => this.draw(cv, m, want);
      clearTimeout(wait);
      if (have && have.width) return draw(have);
      cv.hidden = true;
      wait = setTimeout(async () => { const m = await sheet(n); if (m && !closed && Math.floor(want / per) === n) draw(m); }, 120); // only where the mouse rests
    },
    draw(cv, m, k) { const c = k % per, sw = m.width / i.TileWidth, sh = sw * i.Height / i.Width; cv.height = Math.round(cv.width * i.Height / i.Width); cv.getContext('2d').drawImage(m, c % i.TileWidth * sw, Math.floor(c / i.TileWidth) * sh, sw, sh, 0, 0, cv.width, cv.height); cv.hidden = false; },
    /** One picture for a list, apart from the scrubbing. */
    async still(cv, t) { const k = Math.min(i.ThumbnailCount - 1, Math.floor(t * 1000 / i.Interval)), m = await sheet(Math.floor(k / per)); if (m && !closed) this.draw(cv, m, k); },
    /** All sheets, from the current place outwards, one after the other; only while the film has enough in reserve, they are up to 100 MB. */
    async all(from, spare = () => true) {
      if (closed) return;
      const at = Math.floor(from() * 1000 / i.Interval / per);
      for (const n of [...Array(Math.ceil(i.ThumbnailCount / per)).keys()].sort((a, b) => Math.abs(a - at) - Math.abs(b - at))) { while (!closed && !spare()) await new Promise(ok => setTimeout(ok, 2000)); if (closed) return; await sheet(n); }
    },
    /** Nobody is dragging any more: a sheet that comes later draws nothing. */
    rest() { clearTimeout(wait); want = -1; },
    close() { closed = true; clearTimeout(wait); sheets.forEach(m => m.close && m.close()); sheets.clear(); },
  };
}

// ------------------------------------------------------------------ video
const Video = {
  box: document.getElementById('video'), item: null,

  /** Music videos run like music: one after the other, by themselves, from the start again after the last. */
  list: [],
  queue(l, k) { this.list = l; this.play(l[k], 0); },
  beside(dir) { const n = this.list.length; return n > 1 ? this.list[(this.list.indexOf(this.item) + dir + n) % n] : null; },
  playPrev() { const p = this.v.currentTime < 5 && this.beside(-1); p ? this.play(p, 0) : this.seek(0); },

  async play(item, at, audio, sub, plain) {
    if (Group.takes(item, at)) return; // the group loads it for everybody
    const run = this.run = {}; // a newer play() makes this one stop
    clipOff(); if (!this.list.includes(item)) this.list = [];
    if (sub == null || !this.item || this.item.Id !== item.Id) this.german = false; // a fresh start shows the file's own
    if (!this.item || this.item.Id !== item.Id) { this.was = null; this.drops = 0; }
    this.rest = audio != null && !!this.v && !!this.item && this.item.Id === item.Id && this.v.paused && !this.v.ended && (this.v.played.length > 0 || !!this.rest); // paused: another sound track or quality does not start it
    const got = this.take(item, at, audio, sub, plain), file = this.src && this.item.Id === item.Id ? this.src.Id : ''; // of several versions the one that runs
    this.end(); // its report to the server runs beside the start
    Music.pause(); Theme.stop();
    this.item = item; this.from = at; this.following = this.full = null; this.parts = []; // nothing of the title before counts here
    this.build(item, got && got.v);
    if (this.last && this.last.id === item.Id) this.v.defaultPlaybackRate = this.v.playbackRate = this.last.rate; // another sound track keeps the speed
    const v = this.v;
    try {
      const failed = e => {
        if (this.run !== run || this.away) return;
        const again = simple => this.play(item, v.currentTime || at, ...(this.src ? [this.audio, this.sub] : [audio, sub]), simple);
        const other = () => {
          if (!plain) return again(true); // once more with the simplest format, from the server
          console.warn('Video', e && e.message); toast('Das Video lässt sich nicht abspielen.'); this.close();
        };
        if (this.kept) other(); else this.hold(v.currentTime, () => again(plain), other, e && (e.code === 2 || e instanceof TypeError));
      };
      const kept = !plain && !got && await Films.get(item.Id, audio, sub);
      if (this.run !== run) return;
      this.kept = !!kept;
      if (kept) await Films.play(run, kept, at, sub, failed);
      else {
      if (!got) await Promise.race([Line.measure(), new Promise(ok => setTimeout(ok, 1500))]);
      if (this.run !== run) return;
      const from = got || await this.source(item, at, audio, sub, plain, file), src = from.src;
      if (this.run !== run) return;
      Object.assign(this, {src, session: from.session, audio: from.audio, sub: from.sub});
      this.method = src.TranscodingUrl ? 'Transcode' : 'DirectPlay';
      this.tracks();
      v.onloadeddata = () => { if (v.videoWidth) return; broken.add((src.MediaStreams.find(s => s.Type === 'Video') || {}).Codec); failed(); }; // sound without a picture
      if (got && v.readyState > 1) v.onloadeddata();
      if (this.run !== run) return;
      const voice = src.MediaStreams.find(s => s.Index === this.audio);
      if (!src.TranscodingUrl && voice && /^e?ac3$/.test(voice.Codec)) v.addEventListener('timeupdate', function heard() { // Dolby this machine only claims to know: a picture without sound
        if (v.currentTime < at + 3) return;
        v.removeEventListener('timeupdate', heard); if (v.webkitAudioDecodedByteCount === 0) { broken.add(voice.Codec); failed(); }
      });
      if (src.TranscodingUrl) { this.hls = new Hls(v, failed); await this.hls.open(Logic.noKey(S.server + src.TranscodingUrl), at); }
      else { v.onerror = () => failed(v.error); if (!got) { v.src = this.file(item, src); v.currentTime = at; } }
      }
      if (this.run !== run) return; // closed while it was loading
      v.onstall = n => {
        if (this.kept || this.away) return;
        this.hold(v.currentTime, () => this.play(item, v.currentTime || at, this.audio, this.sub, plain), () => {}, n >= (this.hls ? STUCK_MADE : STUCK));
        this.away.slow = true;
      };
      this.hear();
      this.subtitle();
      if (Group.id) Group.loaded(); else if (!this.rest) await v.play().catch(() => {});
      if (this.run !== run) return;
      Promise.resolve(this.told).then(() => { if (this.run === run) post('/Sessions/Playing', this.state()).then(() => { if (this.run === run && sub != null) this.tell(); }); }); // never before the end of the last title is reported: that would clear this one
      this.timer = setInterval(() => { post('/Sessions/Playing/Progress', this.state()); Films.stopped(item.Id, v.currentTime); }, 10000);
      this.more(run);
    } catch (e) {
      if (this.run !== run) return;
      this.hold(at, () => this.play(item, at, audio, sub, plain), () => { if (!plain) return this.play(item, at, audio, sub, true); console.warn('Video', e.message); toast('Das Video lässt sich nicht abspielen.'); this.close(); }, e instanceof TypeError);
    }
  },
  /** The picture broke off. With the server away the player stays open at its place and goes on by itself; `other` is for a server that is there. */
  hold(at, again, other, dropped) {
    if (this.away) return;
    if (at > (this.dropAt || 0) + 10) this.drops = 0;
    this.dropAt = at;
    this.away = away({
      back: n => { this.away = null; if (n || dropped && (this.drops = (this.drops || 0) + 1) < 3) again(); else other(); },
      lost: n => { if (n) return; toast('Verbindung unterbrochen …'); if (this.v.readyState < 3) this.wait.hidden = false; },
      out: () => { this.away = null; toast('Keine Verbindung zum Server.'); this.close(); }
    });
  },

  /** What the server says about playing this title: {src, session, audio, sub}. */
  async source(item, at, audio, sub, plain, file) {
    const ask = async () => {
      const info = await api(`/Items/${item.Id}/PlaybackInfo?userId=${S.user}`, {method: 'POST', body: {UserId: S.user, DeviceProfile: deviceProfile(plain), StartTimeTicks: Math.round(at * TICKS), MaxStreamingBitrate: maxRate(),
        MediaSourceId: audio == null && sub == null ? undefined : file, AudioStreamIndex: audio, SubtitleStreamIndex: sub, EnableDirectPlay: true, EnableDirectStream: true, EnableTranscoding: true, AutoOpenLiveStream: true}});
      if (!info.MediaSources || !info.MediaSources[0]) throw new Error(info.ErrorCode || 'Keine Quelle');
      return info;
    };
    /** The languages from the settings, if they are not the file's own. */
    const other = m => { const own = m.DefaultSubtitleStreamIndex ?? -1, w = Logic.tracks(m.MediaStreams, {audio: opt('audio'), subs: opt('subs'), subLang: opt('subLang')}, m.DefaultAudioStreamIndex, own); return (w.audio !== m.DefaultAudioStreamIndex || w.sub !== own) && w; };
    const free = audio == null && sub == null, known = item.MediaSources || [], early = free && known.length === 1 && known[0].MediaStreams && other(known[0]); // from the title's page: saves the second question
    if (early) ({audio, sub} = early);
    // without the file's id the server ignores both numbers and takes the tracks it remembers for the title, also after "Aus"
    if ((audio != null || sub != null) && !file) file = known.length === 1 ? known[0].Id : (await api(`/Items/${item.Id}/PlaybackInfo?userId=${S.user}`)).MediaSources[0].Id;
    let info = await ask(), src = info.MediaSources[0];
    const w = free && !early && other(src);
    if (w) {
      ({audio, sub} = w); file = src.Id;
      const text = sub < 0 || (src.MediaStreams.find(s => s.Index === sub) || {}).IsTextSubtitleStream;
      if (src.TranscodingUrl || audio !== src.DefaultAudioStreamIndex || !text) { info = await ask(); src = info.MediaSources[0]; } // the file as it is needs no second answer
    }
    return {src, session: info.PlaySessionId, audio: audio ?? src.DefaultAudioStreamIndex, sub: Logic.seenSub(src, sub ?? src.DefaultSubtitleStreamIndex ?? -1)};
  },
  file: (item, src) => `${S.server}/Videos/${item.Id}/stream?static=true&mediaSourceId=${src.Id}`,

  // ---- the next episode, loaded ahead: one at most, only straight from the file; the browser limits how much it holds
  ready: null,
  mood: () => JSON.stringify([S.server, S.user, S.night, !!S.lag, S.set]), // what the prepared video depends on
  /** The running title has enough in reserve. A file that plays directly reports its buffer only roughly; the browser stops loading when it has enough. */
  spare() { const v = this.v; if (!v) return false; if (!this.hls) return v.networkState === 1 && v.readyState === 4; const a = ahead(v); return a > 25 || a >= 0 && v.currentTime + a > v.duration - 1; },
  /** A computer: only the shells of Windows and Mac are certain (an iPad calls itself a Mac), and phones do not tell whether they are on mobile data. */
  fixed: () => !!Update.mac || DEVICE === 'Windows',
  async prepare() {
    const item = this.following, r = this.ready = {id: item.Id, mood: this.mood()}; // stays without a video if it cannot be loaded ahead: asked once
    if (!this.fixed() || (navigator.connection || {}).saveData || Films.map.has(item.Id)) return;
    const from = await this.source(item, 0).catch(() => null);
    if (this.ready !== r || !from || from.src.TranscodingUrl) return;
    const v = h('video', {playsInline: true, preload: 'auto', muted: true});
    if (S.night || S.lag) v.crossOrigin = 'anonymous';
    v.onerror = () => { r.v = null; };
    v.src = this.file(item, from.src);
    Object.assign(r, from, {v});
  },
  /** The prepared title if it is exactly the wanted one; anything else is thrown away. */
  take(item, at, audio, sub, plain) {
    const r = this.ready, v = r && r.v; this.ready = null;
    if (!v) return null;
    if (r.id === item.Id && !at && audio == null && sub == null && !plain && r.mood === this.mood()) return r;
    v.onerror = null; v.removeAttribute('src'); v.load();
    return null;
  },

  state() { return {ItemId: this.item.Id, MediaSourceId: this.src.Id, PlaySessionId: this.session, PositionTicks: Math.round(this.v.currentTime * TICKS), IsPaused: this.v.paused, CanSeek: true,
    PlayMethod: this.method, AudioStreamIndex: this.audio, SubtitleStreamIndex: this.sub, VolumeLevel: Math.round(this.v.volume * 100)}; },

  /** What comes after this title. No answer is not "nothing": it asks again, at the latest when the title is over. */
  async follow(run, it, n) {
    clearTimeout(this.later);
    let next, sure = true;
    try { next = it.SeriesId ? (await api(`/Shows/${it.SeriesId}/Episodes?userId=${S.user}&isMissing=false&startItemId=${it.Id}&limit=2`)).Items[1] : null; } catch { sure = false; }
    if (this.run !== run) return;
    this.following = next || this.beside(1) || !sure && Films.after(it) || null; this.nextB.hidden = !this.following;
    if (it.Type === 'Movie' && !this.following) sequel(it).then(f => { if (this.run !== run || !f) return; this.following = f; setIcon(this.nextB, 'next', 'Nächster Film: ' + f.Name); this.nextB.hidden = false; Bar.send(); }, () => { if (this.run === run) this.ask(run, it, n); });
    this.unsure = !sure && this.ask(run, it, n);
    Bar.send();
    if (n && this.v.ended && (this.following || !this.unsure)) this.v.onended();
  },
  ask(run, it, n) { const ms = Logic.waitMs(n); if (ms > 0) this.later = setTimeout(() => this.follow(run, it, n + 1), ms); return ms > 0; },

  /** The skippable parts and what comes next; the film runs without them. */
  async more(run) {
    const it = this.item;
    this.askB.hidden = !S.gemini;
    const [, seg, full] = await Promise.all([
      this.follow(run, it, 0),
      api(`/MediaSegments/${it.Id}?includeSegmentTypes=Intro&includeSegmentTypes=Recap&includeSegmentTypes=Outro`).catch(() => null), api(`/Items/${it.Id}?userId=${S.user}`).catch(() => null)]);
    if (this.run !== run) return;
    this.parts = seg && seg.Items || (Films.map.get(it.Id) || {}).skips || [];
    this.full = full; this.frames = frames(it.Id, full && full.Trickplay); if (this.frames) setTimeout(f => f.all(() => this.v ? this.v.currentTime : 0, () => this.spare()), 4000, this.frames); // the film itself first
    this.epsB.hidden = !it.SeriesId && !this.beside(1); setIcon(this.epsB, 'list', it.SeriesId ? 'Folgen' : 'Warteschlange'); this.prevB.hidden = !this.beside(-1);
    this.chapB.hidden = false; this.drawMarks(); Bar.send();
    if (it.SeriesId && this.v.currentTime < 60 && !at(it)) { // back after weeks: what happened in the episode before
      const l = (await api(`/Shows/${it.SeriesId}/Episodes?userId=${S.user}&isMissing=false&adjacentTo=${it.Id}&fields=Overview`).catch(() => ({Items: []}))).Items, e = l[l.findIndex(x => x.Id === it.Id) - 1];
      if (this.run !== run || !Logic.recapDue(e, Date.now())) return;
      const box = h('div', {className: 'recap'}, h('small', {}, 'Zuletzt passiert'), h('b', {}, `S${e.ParentIndexNumber ?? '?'} F${e.IndexNumber ?? '?'} · ${e.Name}`), h('p', {}, prose(e.Overview)));
      this.box.append(box); setTimeout(() => box.remove(), 15000);
    }
  },

  tracks() {
    const n = t => this.src.MediaStreams.filter(s => s.Type === t).length;
    this.audioB.hidden = !n('Audio'); this.subB.hidden = !n('Subtitle') && this.kept; // without any, the menu still searches the net
  },
  /** Fine lines on the timeline where a chapter begins. */
  drawMarks() {
    const d = (this.full && this.full.RunTimeTicks || this.item.RunTimeTicks || 0) / TICKS, l = Logic.chapters(this.full && this.full.Chapters);
    this.marks.replaceChildren(...(d && l.length > 1 ? l : []).map(c => c.StartPositionTicks / TICKS / d).filter(f => f > 0 && f < 1).map(f => { const e = h('i'); e.style.setProperty('--f', f); return e; }));
  },
  /** The server remembers the tracks of a title from the progress only: at once, the next one could be too late. */
  tell() { post('/Sessions/Playing/Progress', this.state()); },
  /** Another track, or none (-1): text changes at once, a track inside the picture needs the film again. */
  pickSub(i, german, off = 0) {
    const text = i => i === -1 || (this.src.MediaStreams.find(s => s.Type === 'Subtitle' && s.Index === i) || {}).DeliveryMethod === 'External', cur = this.sub;
    this.german = german;
    if (i === cur || text(i) && text(cur)) { this.sub = i; this.subtitle(off); this.tell(); } else this.play(this.item, this.v.currentTime, this.audio, i);
  },
  /** Key C: subtitles off, and back to what was there. */
  toggleSubs() {
    if (!this.src) return;
    if (this.sub !== -1) { this.was = [this.sub, this.german, this.off]; this.pickSub(-1, false); return toast('Untertitel aus'); }
    const l = this.src.MediaStreams.filter(s => s.Type === 'Subtitle');
    if (!l.length) return toast('Keine Untertitel');
    const w = this.was && l.some(s => s.Index === this.was[0]) ? this.was : null, best = Logic.tracks(this.src.MediaStreams, {audio: '', subs: 'always', subLang: opt('subLang') || 'de'}, this.audio, -1).sub;
    this.pickSub(w ? w[0] : best >= 0 ? best : l[0].Index, !!w && w[1], w ? w[2] : 0);
    toast('Untertitel an');
  },
  /** The server's subtitle providers, German first, then English; a result is loaded into the library and shown. */
  async findSubs() {
    const v = this.v, id = this.item.Id; toast('Untertitel werden gesucht …');
    let l;
    try { l = (await Promise.all(['ger', 'eng'].map(g => api(`/Items/${id}/RemoteSearch/Subtitles/${g}`).then(r => r.map(x => ({...x, lang: g})))))).flat(); }
    catch (e) { return toast(e.status === 403 ? 'Dein Konto darf keine Untertitel laden.' : 'Kein Untertitel-Anbieter auf dem Server eingerichtet.'); }
    if (this.v !== v) return;
    if (!l.length) return toast('Keine Untertitel gefunden.');
    menu('Untertitel im Netz', '', l.slice(0, 30).map(r => [`${r.lang === 'ger' ? 'DE' : 'EN'} · ${r.Name || r.ProviderName}`, () => this.loadSub(r.Id)]));
  },
  async loadSub(sid) {
    const run = this.run, id = this.item.Id, before = this.src.MediaStreams, audio = this.audio; toast('Untertitel werden geladen …');
    try {
      await api(`/Items/${id}/RemoteSearch/Subtitles/${encodeURIComponent(sid)}`, {method: 'POST'});
      for (let n = 0; n < 10; n++) { // the server needs a moment until it lists the new file
        const info = await api(`/Items/${id}/PlaybackInfo?userId=${S.user}`, {method: 'POST', body: {UserId: S.user, DeviceProfile: deviceProfile()}});
        if (this.run !== run) return;
        const found = Logic.newSub(before, info.MediaSources[0].MediaStreams, audio);
        if (found) { this.german = false; return this.play(this.item, this.v.currentTime, found.audio, found.sub); }
        await new Promise(ok => setTimeout(ok, 1500));
        if (this.run !== run) return;
      }
      toast('Geladen. Er erscheint beim nächsten Start des Films.');
    } catch (e) { toast(e.status === 403 ? 'Dein Konto darf keine Untertitel laden.' : 'Untertitel konnten nicht geladen werden.'); }
  },
  /** Held down (space bar or finger): double speed until it is let go. */
  holdStart() {
    if (this.holding || Group.id) return void (this.holding ||= -1); // together everybody has the same speed
    this.held = false;
    this.holding = setTimeout(() => {
      const v = this.v; if (!v || v.paused) return;
      this.held = true; this.slow = v.playbackRate; v.playbackRate = 2; this.faster(0); toast('2×');
    }, 400);
  },
  holdEnd() {
    clearTimeout(this.holding); this.holding = 0;
    if (this.held && this.v && this.slow) { this.v.playbackRate = this.slow; this.faster(0); }
    this.slow = 0;
  },
  /** Choose the sound track or the subtitles; the film goes on where it is. */
  streams(type) {
    const au = type === 'Audio', cur = au ? this.audio : this.sub, at = () => this.v.currentTime;
    const set = (i, german) => this.pickSub(i, german);
    const row = (i, t) => [t + (i === cur && (au || !this.german) ? '  (jetzt)' : ''), () => { if (au) { if (i !== cur) this.play(this.item, at(), i, this.sub); } else if (i !== cur || this.german) set(i, false); }];
    const from = !au && S.gemini && Logic.sourceSub(this.src.MediaStreams);
    const translated = from && ['Deutsch (übersetzt)' + (this.german ? '  (jetzt)' : ''), () => { if (!this.german) set(from.Index, true); }];
    menu(au ? 'Tonspur' : 'Untertitel', '', [!au && row(-1, 'Aus'), ...this.src.MediaStreams.filter(s => s.Type === type).map(s => row(s.Index, s.DisplayTitle || s.Language || type)), translated, au && ['Nachtmodus: ' + (S.night ? 'An' : 'Aus'), () => { S.night = !S.night; save(); this.play(this.item, at(), this.audio, this.sub); }], au && ['Ton später: ' + (S.lag ? S.lag.toFixed(2).replace('.', ',') + ' s' : 'Aus'), () => this.lagging()], !au && this.track && ['Versatz: ' + this.late(), () => this.shift()], !au && !this.kept && ['Im Netz suchen …', () => this.findSubs()]].filter(Boolean));
  },

  /** Night mode: loud parts softer, voices louder. The limit follows the volume, which acts before the sound gets here. */
  quiet(v) {
    if (v.crossOrigin !== 'anonymous') v.crossOrigin = 'anonymous'; // else a direct stream stays silent in the audio graph
    const c = this.ac ??= new AudioContext();
    this.ear = c.createMediaElementSource(v); this.press = null; this.dull = () => this.ear.disconnect();
    Out.apply(c); v.addEventListener('volumechange', () => this.limit()); c.resume();
  },
  limit() { if (this.press) this.press.threshold.value = Math.max(-100, -42 + 20 * Math.log10(Math.max(.001, this.v.volume))); },
  /** The way of the sound, once the track is known; again when the delay or the output device changes. */
  hear() {
    if (!this.dull || !this.src) return;
    this.dull();
    const c = this.ac, to = c.destination, most = to.maxChannelCount, n = (this.src.MediaStreams.find(s => s.Index === this.audio) || {}).Channels || 2, nodes = [];
    const add = x => { (nodes.at(-1) || this.ear).connect(x); nodes.push(x); return x; };
    to.channelCount = Math.min(most, n < 3 ? 2 : n > 6 && most > 7 ? 8 : 6); // two is the default: surround would shrink
    if (n > 6 && (S.night || most < 8)) { // Web Audio mixes 7.1 down by dropping everything but the front pair, the voices too: first to 5.1
      const all = add(c.createChannelSplitter(8)), six = c.createChannelMerger(6);
      for (let i = 0; i < 8; i++) all.connect(six, i, i < 6 ? i : i - 2);
      nodes.push(six);
    }
    if (S.lag) add(c.createDelay(1)).delayTime.value = S.lag;
    this.press = null;
    if (S.night) {
      const k = this.press = add(c.createDynamicsCompressor()); k.ratio.value = 8; k.knee.value = 20; k.attack.value = .005; k.release.value = .3; this.limit();
      add(c.createGain()).gain.value = 2;
    }
    (nodes.at(-1) || this.ear).connect(to);
    this.dull = () => [this.ear, ...nodes].forEach(x => x.disconnect());
  },
  /** Only later: for earlier sound the picture would have to wait. Belongs to this machine and its speakers. */
  lagging() {
    const say = x => x.toFixed(2).replace('.', ',') + ' s', now = S.lag || 0;
    const by = d => () => { S.lag = d ? Math.min(1, Math.max(0, Math.round((now + d) * 100) / 100)) : 0; save(); if (this.dull) this.hear(); else this.play(this.item, this.v.currentTime, this.audio, this.sub); this.lagging(); };
    menu('Ton später: ' + (now ? say(now) : 'Aus'), 'Wenn der Ton vor dem Bild kommt. Gilt für alle Filme auf diesem Gerät.', [...[.2, .05].filter(() => now < 1).map(d => [say(d) + ' später', by(d)]), ...[.05, .2].filter(d => now >= d).map(d => [say(d) + ' weniger', by(-d)]), now && ['Zurücksetzen', by(0)]].filter(Boolean));
  },
  /** Subtitles too early or too late: moves every line of this file. */
  late() { return (this.off > 0 ? '+' : '') + this.off.toFixed(1).replace('.', ',') + ' s'; },
  shift() {
    const by = d => () => { this.off = d ? Math.round((this.off + d) * 10) / 10 : 0; this.timing(); this.shift(); };
    menu('Untertitel-Versatz: ' + this.late(), '', [['0,5 s später', by(.5)], ['0,1 s später', by(.1)], ['0,1 s früher', by(-.1)], ['0,5 s früher', by(-.5)], this.off && ['Zurücksetzen', by(0)]].filter(Boolean));
  },
  timing() {
    const l = this.track && this.track.track.cues; if (!l) return;
    for (const c of [...l]) { c.was ??= [c.startTime, c.endTime]; c.startTime = Math.max(0, c.was[0] + this.off); c.endTime = Math.max(0, c.was[1] + this.off); }
    this.place(l);
  },
  /** Where the lines stand; a file that places a line itself keeps its place. */
  place(cues) {
    const pos = opt('subPos');
    for (const c of [...cues || []]) { c.spot ??= c.line; if (c.spot === 'auto') c.line = pos === 'top' ? 0 : pos === 'high' ? -4 : 'auto'; }
  },

  /** 10 seconds back; without subtitles the part heard twice shows them: "Was hat er gesagt?" */
  async back() {
    const v = this.v, t = v.currentTime; this.jump(-opt('jump'));
    const s = this.src && this.sub === -1 && opt('echo') && Logic.echo(this.src.MediaStreams, this.audio); if (!s) return;
    this.echoTo = Math.max(this.echoTo, t);
    if (this.echo) { this.echo.track.mode = 'showing'; return; }
    try { const e = await this.vttOf(s); if (this.v !== v || this.echo) return URL.revokeObjectURL(e.src); this.echo = e; e.onload = () => URL.revokeObjectURL(e.src); e.addEventListener('load', () => this.place(e.track.cues)); v.append(e); e.track.mode = this.sub === -1 && v.currentTime < this.echoTo ? 'showing' : 'hidden'; } catch {} // only a help
  },

  async vttText(s) {
    let x = s.Vtt; // kept with a download
    if (x == null) { const r = await fetch(Logic.noKey(S.server + s.DeliveryUrl), {headers: {Authorization: auth()}}); if (!r.ok) throw new Error(); x = await r.text(); }
    return x.includes('[Script Info]') ? Logic.ass(x) : x;
  },
  async vttOf(s) {
    const x = await this.vttText(s);
    return h('track', {kind: 'subtitles', src: URL.createObjectURL(new Blob([x], {type: 'text/vtt'}))});
  },

  async subtitle(off = 0) {
    if (this.track) { this.track.track.mode = 'disabled'; this.track.remove(); this.track = null; URL.revokeObjectURL(this.vtt); this.vtt = null; }
    this.off = off; this.xlat = null;
    const n = this.subRun = (this.subRun || 0) + 1;
    const s = this.src.MediaStreams.find(x => x.Type === 'Subtitle' && x.Index === this.sub), v = this.v;
    if (!s || s.DeliveryMethod !== 'External' || !s.DeliveryUrl) return; // none, or already in the picture
    try {
      const t = await this.vttOf(s);
      if (this.v !== v || this.sub !== s.Index || this.subRun !== n) return URL.revokeObjectURL(t.src); // closed or changed meanwhile
      this.vtt = t.src; this.track = t;
      if (this.german && S.gemini) { const id = [this.item.Id, this.src.Id, s.Index].join(); t.onload = () => Subs.translate(this, t, id); }
      t.addEventListener('load', () => this.timing()); v.append(t); t.track.mode = 'showing';
    } catch { toast('Untertitel konnten nicht geladen werden.'); }
  },

  build(item, have) {
    const v = this.v = Object.assign(have || h('video', {playsInline: true}), {muted: Music.air.muted, volume: S.volume ?? 1});
    const title = item.SeriesName ? `${item.SeriesName} · S${item.ParentIndexNumber ?? '?'} F${item.IndexNumber ?? '?'} · ${item.Name}` : item.Name;
    this.playB = icon('pause', 'Pause', () => this.toggle());
    this.nextB = icon('next', item.SeriesId ? 'Nächste Folge' : 'Nächstes', () => this.playNext()); this.nextB.hidden = true; this.prevB = icon('prev', 'Zurück zum vorigen', () => this.playPrev()); this.prevB.hidden = true;
    this.bar = h('input', {type: 'range', min: 0, max: 1, step: 'any', value: 0, ariaLabel: 'Position', oninput: () => this.seek(+this.bar.value), onpointermove: e => this.peek(e), onpointerleave: () => { this.shot.hidden = true; }});
    this.shot = h('div', {className: 'shot', hidden: true}, h('canvas', {width: 256, height: 144}), h('span'));
    this.epsB = icon('list', 'Folgen', () => this.episodes()); this.epsB.hidden = true; this.chapB = icon('marks', 'Kapitel und Szenen', () => this.chapters()); this.chapB.hidden = true;
    this.rateB = h('button', {className: 'round rate', title: 'Tempo', onclick: () => this.speed()}, '1×');
    this.now = h('span', {className: 'time'}, '0:00'); this.len = h('span', {className: 'time'}, ''); this.ends = h('span', {className: 'time ends'}); this.marks = h('div', {className: 'marks', ariaHidden: 'true'});
    this.audioB = icon('audio', 'Tonspur', () => this.streams('Audio')); this.subB = icon('subs', 'Untertitel', () => this.streams('Subtitle')); this.audioB.hidden = this.subB.hidden = true;
    this.askB = icon('ask', 'Fragen zum Film', () => Ai.ask()); this.askB.hidden = true;
    const vol = h('input', {type: 'range', className: 'vol', min: 0, max: 1, step: .02, value: v.volume, ariaLabel: 'Lautstärke', oninput: () => { v.muted = false; v.volume = +vol.value; S.volume = v.volume; save(); }});
    this.skip = h('button', {className: 'pill skip', hidden: true});
    this.osd = h('div', {className: 'osd'},
      h('div', {className: 'osd-top'}, icon('back', 'Zurück', () => this.close()), h('b', {}, title), this.mates = h('span', {className: 'mates', role: 'status'})),
      h('div', {className: 'osd-bottom'}, this.shot, h('div', {className: 'line'}, this.now, h('div', {className: 'seek'}, this.bar, this.marks), this.len, this.ends),
        h('div', {className: 'line'}, this.prevB, this.playB, icon('back10', opt('jump') + ' Sekunden zurück', () => this.back()), icon('fwd10', opt('jump') + ' Sekunden vor', () => this.jump(opt('jump'))), this.nextB, vol,
          h('span', {className: 'grow'}), this.epsB, this.chapB, this.rateB, this.audioB, this.subB, this.askB, House.button(), this.groupB = Group.button(), icon('info', 'Darsteller und Technik', () => this.about()), document.pictureInPictureEnabled && icon('pip', 'Bild im Bild', () => this.pip()), document.fullscreenEnabled && icon('full', 'Vollbild', full))));
    this.wait = h('div', {className: 'spin'});
    this.who = h('div', {className: 'whois', hidden: true, ariaLabel: 'Darsteller'}); this.osd.querySelector('.osd-bottom').prepend(this.who);
    this.box.replaceChildren(v, this.wait, this.osd, this.skip);
    this.echo = null; this.echoTo = 0; if (S.night || S.lag) this.quiet(v);
    this.box.hidden = false; Object.assign(this.box.dataset, {subs: opt('subSize'), subcolor: opt('subColor'), subback: opt('subBack')});
    document.body.classList.add('playing');
    v.onclick = e => { if (e.pointerType !== 'touch') return this.toggle(); if (!this.held) this.tap(e); this.held = false; };
    v.onpointerdown = e => { if (e.pointerType === 'touch') this.holdStart(); }; v.onpointerup = v.onpointercancel = e => { if (e.pointerType === 'touch') this.holdEnd(); }; v.oncontextmenu = e => e.preventDefault();
    v.onratechange = () => this.clock(); v.ondblclick = () => { if (!touched()) full(); };
    this.box.onpointerdown = () => { this.dim = this.box.classList.contains('idle'); };
    v.onplay = v.onpause = () => { this.icon(); this.wake(); this.whois(); Bar.send(); if (this.timer && !(sleep.end && v.ended)) post('/Sessions/Playing/Progress', this.state()); };
    v.onwaiting = v.onseeking = () => { this.wait.hidden = false; stalled(v, n => { if (this.v === v && v.onstall) v.onstall(n); }); }; v.addEventListener('playing', () => { if (this.v === v && this.away && this.away.slow) { this.away.stop(); this.away = null; } }); v.onplaying = v.onseeked = v.oncanplay = () => { this.wait.hidden = true; };
    v.ontimeupdate = () => this.time(); Group.watch(v); Group.draw();
    v.onended = () => { if (sleep.end) { sleep.end = false; House.night(); return setTimeout(() => this.close()); } if (Group.id && this.following) return this.wake(); if (this.unsure && !this.following && opt('autoplay')) { this.wait.hidden = false; toast('Verbindung unterbrochen …'); return this.follow(this.run, this.item, 1); } this.list.length && this.following ? this.playNext() : this.following && this.onward ? this.auto() : this.close(); };
    this.box.onpointermove = e => { this.alone = 0; if (e.pointerType !== 'touch' || e.target !== v) this.wake(); };
    this.wake();
  },

  /** The next one may start by itself: episodes, never the next film of a collection. */
  get onward() { return !Group.id && opt('autoplay') && this.item.Type !== 'Movie'; },
  time() {
    const v = this.v, t = v.currentTime, d = isFinite(v.duration) ? v.duration : (this.item.RunTimeTicks || 0) / TICKS;
    if (this.echo && this.echo.track.mode === 'showing' && (t >= this.echoTo || this.sub !== -1)) { this.echo.track.mode = 'hidden'; this.echoTo = 0; }
    const to = Group.aim ?? t; this.bar.max = d || 1; this.bar.value = to; fillBar(this.bar);
    this.now.textContent = Logic.time(to); this.len.textContent = '-' + Logic.time(d - to); this.clock();
    const p = (this.parts || []).find(s => t >= s.StartTicks / TICKS && t < s.EndTicks / TICKS - 1), b = this.skip;
    const following = !!this.following && !this.list.length, mode = p && (p.Type === 'Intro' ? opt('intro') : p.Type === 'Recap' ? opt('recap') || opt('intro') : opt('outro'));
    const act = p && Logic.partAction(p.Type, mode, p.EndTicks / TICKS, d, following), next = act ? act.do === 'next' : following && d > 300 && d - t < 40;
    if (act && act.go && !Group.id && this.skipped !== p && !(act.do === 'next' && (sleep.end || !this.onward))) { this.skipped = p; if (next) return this.auto(); v.currentTime = p.EndTicks / TICKS; } // once: whoever goes back wants to see it
    if (this.following && !this.ready && this.item.SeriesId && !this.list.length && this.method === 'DirectPlay' && !sleep.end && d > 0) { // a minute before the credits
      const end = (this.parts || []).find(s => s.Type === 'Outro');
      if (d - t < 60 + (end ? d - end.StartTicks / TICKS : 40) && this.spare()) this.prepare();
    }
    b.hidden = !next && !act;
    if (!b.hidden) { b.textContent = next ? (this.item.Type === 'Movie' ? 'Nächster Film' : 'Nächste Folge') + (this.onward && d - t < 15 ? ' in ' + Math.ceil(d - t) : '') : {Intro: 'Intro', Recap: 'Rückblick', Outro: 'Abspann'}[p.Type] + ' überspringen'; b.onclick = () => next ? this.playNext() : this.seek(p.EndTicks / TICKS); }
  },
  /** "Endet um 22:41" beside the time that is left. */
  clock() {
    const v = this.v; if (!v) return;
    const d = isFinite(v.duration) ? v.duration : (this.item.RunTimeTicks || 0) / TICKS;
    this.ends.textContent = d ? 'Endet um ' + Logic.endsAt(Date.now(), d - v.currentTime, v.playbackRate) : '';
  },

  /** "Wer ist das?" while the film stands, as with X-Ray: the actors; picking one shows what else there is with them. Only Jellyfin's data. */
  async whois() {
    const v = this.v, box = this.who, it = this.item;
    if (!v.paused || v.ended) return void (box.hidden = true);
    if (!box.firstChild) {
      if (!this.full || it.Type === 'MusicVideo') return;
      const own = this.full.People; // another sound track empties `full` meanwhile
      const show = it.SeriesId ? (await api(`/Items/${it.SeriesId}?userId=${S.user}`).catch(() => ({}))).People : [];
      const l = Logic.actors(own, show);
      if (this.v !== v || box.firstChild || !l.length) return;
      box.append(...l.map(p => h('button', {onclick: () => this.person(p)}, img(pic(p.Id, 'Primary', p.PrimaryImageTag, 180)), h('b', {}, p.Name), h('small', {}, p.Role || ''))));
    }
    box.hidden = !v.paused;
  },
  /** Stays over the film: closing leads back to the same picture. */
  async person(p) {
    const it = this.item, l = await items(`personIds=${p.Id}&includeItemTypes=Movie,Series&sortBy=ProductionYear&sortOrder=Descending`).catch(() => null);
    if (this.item !== it) return;
    if (!l) return failed();
    const other = l.filter(x => x.Id !== it.Id && x.Id !== it.SeriesId);
    const cards = other.map(x => { const c = card(x, 'poster'); c.oncontextmenu = e => e.preventDefault(); c.onclick = () => ask(`„${x.Name}“ öffnen?`, 'Der Film wird beendet, deine Stelle bleibt gemerkt.', 'Öffnen', () => open(x)); return c; });
    const d = panel(p.Name, p.Role && h('p', {className: 'mute'}, 'Hier als ' + p.Role), other.length ? h('div', {className: 'scroll'}, ...cards) : h('p', {className: 'mute'}, 'Sonst ist nichts mit dieser Person in deiner Sammlung.'), h('div', {className: 'head'}, pill('Zurück zum Film', () => d.close(), true)));
    d.classList.add('folgen');
  },

  /** A finger on the picture: once shows or hides the controls, twice jumps (left, right) or pauses (middle). */
  tap(e) {
    const side = e.clientX < innerWidth * .35 ? -1 : e.clientX > innerWidth * .65 ? 1 : 0, now = performance.now(), twice = now - (this.tapAt || 0) < 350 && side === this.tapSide;
    this.tapAt = now; this.tapSide = side; this.alone = 0; clearTimeout(this.tapped);
    if (twice) { if (side) { side < 0 ? this.back() : this.jump(opt('jump')); toast(opt('jump') + (side < 0 ? ' Sekunden zurück' : ' Sekunden vor')); } else this.toggle(); return this.wake(); }
    if (this.dim) return this.wake();
    this.tapped = setTimeout(() => this.v && this.box.classList.add('idle'), 350);
  },
  /** Whatever a hand does goes through these four: while watching together it holds for everybody. */
  seek(t) { if (Group.id) Group.seek(t); else this.v.currentTime = t; },
  /** Two fingers on the touchpad: along the film, there when they are off, */
  drag() {
    const d = this.v.duration, from = Group.aim ?? this.v.currentTime, to = s => Math.max(0, Math.min(d - 1, from - s * .15));
    if (!isFinite(d)) return null;
    return {go: s => { const t = to(s); this.hint(`${Logic.time(t)}  (${t < from ? '−' : '+'}${Logic.time(Math.abs(t - from))})`, t / d); }, end: s => { if (this.v) this.seek(to(s)); }};
  },
  /** and louder or softer. */
  turn() {
    const vol = this.osd.querySelector('.vol'), from = this.v.muted ? 0 : this.v.volume;
    return {go: s => { vol.value = Math.max(0, Math.min(1, from + s * .002)); vol.oninput(); fillBar(vol); this.hint('Lautstärke ' + Math.round(vol.value * 100) + ' %', +vol.value); }};
  },
  hint(text, part) {
    if (!this.hud || !this.hud.isConnected) this.box.append(this.hud = h('div', {className: 'hud'}, h('b'), h('span', {}, h('i'))));
    this.hud.firstChild.textContent = text; this.hud.querySelector('i').style.transform = `scaleX(${part})`; this.hud.classList.add('on');
    clearTimeout(this.hudOff); this.hudOff = setTimeout(() => this.hud.classList.remove('on'), 800);
  },
  jump(s) { this.seek(Math.max(0, (Group.aim ?? this.v.currentTime) + s)); },
  pause() { if (Group.id) Group.pause(); else this.v.pause(); },
  resume() { if (Group.id) Group.resume(); else this.v.play().catch(() => {}); },
  toggle() { if (Group.id) Group.toggle(); else if (this.v.paused) this.resume(); else this.pause(); if (this.away) { this.rest = this.v.paused; this.away.ask(); } },
  icon() { const off = Group.id ? !Group.going : this.v.paused; setIcon(this.playB, off ? 'play' : 'pause', off ? 'Abspielen' : 'Pause'); },
  wake() { this.clock(); this.box.classList.remove('idle'); clearTimeout(this.idle); this.idle = setTimeout(() => { if (this.v && !this.v.paused) this.box.classList.add('idle'); }, 3000); },
  playNext() { if (this.following) this.play(this.following, 0); },
  /** The next episode by itself; after some without a hand on the mouse it asks first. */
  auto() {
    this.alone = (this.alone || 0) + 1;
    if (!opt('still') || this.alone < opt('still')) return this.playNext();
    this.alone = 0; this.v.pause(); if (document.fullscreenElement) document.exitFullscreen();
    ask('Schaust du noch?', 'Als Nächstes: ' + this.following.Name, 'Weiter schauen', () => this.playNext());
  },
  faster(by) { if (Group.id) return; const l = [.5, .75, 1, 1.25, 1.5, 1.75, 2], v = this.v; v.playbackRate = l[Math.min(l.length - 1, Math.max(0, l.indexOf(v.playbackRate) + by))]; this.rateB.textContent = String(v.playbackRate).replace('.', ',') + '×'; },
  speed() { menu('Tempo', '', [.5, .75, 1, 1.25, 1.5, 1.75, 2].map(r => [String(r).replace('.', ',') + '×' + (r === this.v.playbackRate ? '  (jetzt)' : ''), () => { this.v.playbackRate = r; this.faster(0); }])); },
  pip() { if (document.pictureInPictureElement) document.exitPictureInPicture(); else if (this.v.requestPictureInPicture) this.v.requestPictureInPicture().catch(() => toast('Bild im Bild geht hier nicht.')); },
  chapters() {
    const id = this.item.Id, all = S.scenes || {}, l = all[id] || [], next = Logic.scene(l, this.v.currentTime), gone = next.length < l.length, c = Logic.chapters(this.full && this.full.Chapters);
    menu('Kapitel und Szenen', '', [[gone ? 'Gemerkte Szene entfernen' : 'Diese Szene merken', () => { S.scenes = {...all, [id]: next}; if (!next.length) delete S.scenes[id]; save(); toast(gone ? 'Szene entfernt' : 'Szene gemerkt'); }, 'ok'],
      ...l.map(t => [`${Logic.time(t)}  Gemerkte Szene`, () => this.seek(t)]), ...(c.length > 1 ? c : []).map(c => [`${Logic.time(c.StartPositionTicks / TICKS)}  ${c.Name}`, () => this.seek(c.StartPositionTicks / TICKS)])]);
  },
  async episodes() {
    if (!this.item.SeriesId) {
      const k = this.list.indexOf(this.item), from = Math.max(0, k - 5), d = panel('Warteschlange', ...this.list.slice(from, k + 60).map((t, n) => { const e = trackRow(t, () => { d.close(); if (t !== this.item) this.play(t, 0); }); e.classList.toggle('on', from + n === k); return e; }));
      return;
    }
    const it = this.item, [l, holes] = await whole(it.SeriesId).catch(() => [[]]);
    if (this.item !== it) return;
    if (!l.length) return toast('Keine Folgen gefunden');
    const d = panel(it.SeriesName, ...episodeView(l, it, e => { d.close(); if (e.Id !== it.Id) this.play(e, at(e)); }, false, holes));
    d.classList.add('folgen');
    const n = d.querySelector('.now'); if (n) n.scrollIntoView({block: 'center'});
  },
  /** Who plays here, and what the server is doing; the film waits. */
  async about() {
    const v = this.v, was = !v.paused; v.pause();
    let cast = (this.full || {}).People || [];
    if (!cast.length && this.item.SeriesId) cast = (await api(`/Items/${this.item.SeriesId}?userId=${S.user}`).catch(() => ({}))).People || [];
    if (this.v !== v) return; // closed meanwhile
    const d = panel(this.item.Name, h('p', {}, prose((this.full || {}).Overview)), cast.length > 0 && h('div', {className: 'scroll cast'}, ...cast.slice(0, 20).map(circle)), h('div', {className: 'head'}, pill('Technik', () => { d.close(); this.stats(); }), pill('Weiter', () => d.close(), true)));
    d.addEventListener('close', () => { if (was && this.v === v) v.play().catch(() => {}); });
  },
  /** Technical overlay, like the nerd view of the big services. */
  stats() {
    if (this.tech) { this.tech.remove(); clearInterval(this.techT); this.tech = null; return; }
    const v = this.v, e = this.tech = h('pre', {className: 'tech'}); this.box.append(e);
    const draw = () => {
      if (this.v !== v || !this.src) { clearInterval(this.techT); e.remove(); if (this.tech === e) this.tech = null; return; }
      const s = this.src.MediaStreams.find(x => x.Type === 'Video') || {}, a = this.src.MediaStreams.find(x => x.Index === this.audio) || {}, f = v.getVideoPlaybackQuality ? v.getVideoPlaybackQuality() : {}, b = v.buffered, end = [...Array(b.length).keys()].find(k => b.start(k) <= v.currentTime + .1 && b.end(k) >= v.currentTime);
      e.textContent = [`Wiedergabe   ${this.method === 'Transcode' ? 'Server rechnet um' : 'Original'}`, `Datei        ${s.DisplayTitle || ''}`, `Bild jetzt   ${v.videoWidth} × ${v.videoHeight}`, `Ton          ${a.DisplayTitle || ''}`, `Puffer       ${end == null ? 0 : (b.end(end) - v.currentTime).toFixed(0)} s`, `Verworfen    ${f.droppedVideoFrames || 0} von ${f.totalVideoFrames || 0} Bildern`].join('\n');
    };
    draw(); this.techT = setInterval(draw, 1000);
  },
  /** Picture of the place under the mouse. The server keeps sheets of many small pictures. */
  peek(e) {
    const box = this.bar.getBoundingClientRect(), x = Math.min(1, Math.max(0, (e.clientX - box.left) / box.width)), t = x * this.bar.max, [cv, tx] = this.shot.children;
    this.shot.hidden = false; tx.textContent = Logic.time(t); cv.hidden = !this.frames;
    const z = S.size / 100, half = this.shot.offsetWidth / 2, host = this.shot.parentNode.getBoundingClientRect(); this.shot.style.left = Math.min(host.width / z - half - 10, Math.max(half + 10, (e.clientX - host.left) / z)) + 'px';
    if (this.frames) this.frames.at(cv, t);
  },

  /** Stops the stream and tells the server where it ended. */
  async end() {
    if (this.away) this.away.stop(); this.away = null; clearTimeout(this.later); this.unsure = false;
    clearInterval(this.timer); this.timer = 0;
    this.holdEnd(); if (this.dull) this.dull(); this.dull = null;
    if (!this.v) return;
    const s = this.src && this.session && this.state(), v = this.v, id = this.item.Id, stood = v.currentTime;
    if (s && !v.readyState && !stood) s.PositionTicks = Math.round((this.from || 0) * TICKS); // closed before the first picture: the place stays
    this.last = {id, rate: v.playbackRate};
    this.v = null; this.src = null; this.session = null; this.xlat = null; if (this.frames) this.frames.close(); this.frames = null; if (document.pictureInPictureElement) document.exitPictureInPicture().catch(() => {});
    if (this.hls) { this.hls.close(); this.hls = null; }
    if (this.vtt) { URL.revokeObjectURL(this.vtt); this.vtt = this.track = null; }
    v.onerror = v.onpause = v.ontimeupdate = v.onloadeddata = null; v.pause(); v.removeAttribute('src'); v.load();
    if (this.blob) { URL.revokeObjectURL(this.blob); this.blob = null; }
    Films.stopped(id, stood); Bar.send();
    if (s) { await (this.told = Promise.race([post('/Sessions/Playing/Stopped', s), new Promise(ok => setTimeout(ok, 1500))])); if (s.PlayMethod === 'Transcode') api(`/Videos/ActiveEncodings?deviceId=${S.device}&playSessionId=${s.PlaySessionId}`, {method: 'DELETE'}).catch(() => {}); }
  },

  async close() {
    Group.leave(true);
    const v = this.v, l = this.list, at = l.indexOf(this.item), on = v && !v.paused && !v.ended && at >= 0 && l[at].Type === 'MusicVideo' ? v.currentTime : -1; // a running music video goes on as music
    this.run = null; this.take({});
    this.box.hidden = true; this.box.replaceChildren(); document.body.classList.remove('playing');
    if (document.fullscreenElement) document.exitFullscreen();
    await this.end();
    if (on >= 0) { Music.start(l, at); Music.a.currentTime = on; }
    Auto.run(true); // the episode may be done with
    route(); // progress bars and "Fortsetzen" are fresh
  },
};
const full = () => document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen().catch(() => {});
const keys = () => panel('Tastenkürzel', h('div', {className: 'rows'}, ...[['Pfeiltasten', 'Durch Karten, Listen und Knöpfe bewegen'], ['Enter', 'Öffnen oder abspielen'], ['Esc', 'Zurück'], ['Leertaste', 'Abspielen oder Pause'], ['Leertaste halten im Video', 'Doppeltes Tempo'], ['C', 'Untertitel an oder aus'], ['← → im Video', opt('jump') + ' Sekunden zurück oder vor'], ['↓ im Video', 'Zu den Knöpfen'], ['Strg + ← →', 'Voriges oder nächstes Lied'], ['+ und −', 'Musik lauter oder leiser'], ['S und R', 'Zufall und Wiederholen'], ['Strg oder Umschalt + Klick', 'Mehrere Lieder markieren'], ['F', 'Vollbild'], ['M', 'Ton aus'], ['N', 'Nächste Folge'], ['< >', 'Langsamer oder schneller'], ['P', 'Bild im Bild'], ['I', 'Technische Daten'], ['Strg + F', 'Suche'], ['Strg + / −', 'Größer oder kleiner'], ['Esc', 'Schließen']].map(([k, t]) => h('div', {className: 'set'}, h('span', {}, t), h('span', {className: 'val'}, k)))));
