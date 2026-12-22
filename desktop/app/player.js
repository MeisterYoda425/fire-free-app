'use strict';
const TICKS = 1e7, MSE = window.MediaSource || window.ManagedMediaSource;
const canMse = c => !!MSE && MSE.isTypeSupported(`video/mp4; codecs="${c}"`);

// ------------------------------------------------------------------ HLS (fMP4) through Media Source: the token stays in the header
class Hls {
  constructor(video, onError) { this.v = video; this.onError = onError; this.stop = new AbortController(); this.next = 0; this.busy = false; }

  async get(url, kind) {
    for (let n = 0; ; n++) try {
      const r = await fetch(url, {headers: {Authorization: auth()}, signal: this.stop.signal});
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return await r[kind]();
    } catch (e) { if (this.stop.signal.aborted || n >= 5) throw e; await new Promise(ok => setTimeout(ok, 500 * 2 ** n)); } // about 15 s: a short network gap
  }

  async open(url, at) {
    const master = Logic.m3u8(await this.get(url, 'text'), url), list = Logic.m3u8(await this.get(master.url, 'text'), master.url);
    if (!list.init || !list.segs.length) throw new Error('Leerer Stream');
    this.segs = list.segs;
    this.ms = new MSE();
    this.src = URL.createObjectURL(this.ms);
    this.v.disableRemotePlayback = true; // needed by ManagedMediaSource (iPhone)
    this.v.src = this.src;
    await new Promise(ok => this.ms.addEventListener('sourceopen', ok, {once: true}));
    this.sb = this.ms.addSourceBuffer(`video/mp4; codecs="${master.codecs}"`);
    this.ms.duration = list.duration;
    this.init = list.init;
    this.seek(at);
    this.v.currentTime = at;
    // go on where the part under the playhead ends: after a jump back `next` would still point behind the part further on
    this.onseek = () => { const a = this.ahead(); this.seek(this.v.currentTime + (a > 0 ? a + .3 : 0)); this.fill(); };
    this.v.addEventListener('seeking', this.onseek);
    this.tick = setInterval(() => this.fill(), 500);
    await this.fill();
  }

  seek(t) { const i = this.segs.findIndex(s => t < s.end); this.next = i < 0 ? this.segs.length : i; this.fresh = true; }

  /** Seconds buffered from the playhead on; -1 when the playhead itself has nothing. */
  ahead() {
    const b = this.v.buffered, t = this.v.currentTime;
    for (let i = 0; i < b.length; i++) if (t >= b.start(i) - .3 && t < b.end(i)) return b.end(i) - t;
    return -1;
  }

  write(fn) {
    return new Promise((ok, no) => {
      this.sb.addEventListener('updateend', ok, {once: true});
      this.sb.addEventListener('error', () => no(new Error('Format')), {once: true});
      try { fn(); } catch (e) { no(e); }
    });
  }

  async fill() {
    if (this.busy || this.stop.signal.aborted) return;
    this.busy = true;
    try {
      while (this.next < this.segs.length && this.ahead() < 40 && !this.stop.signal.aborted) {
        const i = this.next;
        // the server starts a new conversion after a jump: its init segment belongs to the segments that follow
        const data = await this.get(this.segs[i].url, 'arrayBuffer');
        if (this.next !== i) continue; // jumped meanwhile
        if (this.fresh) { const init = await this.get(this.init, 'arrayBuffer'); await this.write(() => this.sb.appendBuffer(init)); this.fresh = false; }
        const t = this.v.currentTime;
        if (this.v.buffered.length && this.v.buffered.start(0) < t - 90) await this.write(() => this.sb.remove(0, t - 60));
        await this.write(() => this.sb.appendBuffer(data));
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
const maxRate = () => ({1080: 12e6, 720: 5e6, 480: 2e6}[opt('quality')] || 120e6);
function deviceProfile(plain) {
  const video = ['h264'];
  if (!plain && !broken.has('hevc') && canMse('hvc1.2.4.L153.B0')) video.push('hevc');
  if (!plain && !broken.has('av1') && canMse('av01.0.12M.10')) video.push('av1');
  const wide = {1080: 1920, 720: 1280, 480: 854}[opt('quality')], rate = maxRate();
  const no = (Property, Value) => ({Condition: 'EqualsAny', Property, Value, IsRequired: false});
  return {
    MaxStreamingBitrate: rate, MaxStaticBitrate: rate,
    DirectPlayProfiles: [{Type: 'Video', Container: 'mp4,m4v', VideoCodec: video.join(','), AudioCodec: 'aac,mp3,opus,flac'}],
    TranscodingProfiles: [{Type: 'Video', Protocol: 'hls', Container: 'mp4', Context: 'Streaming', VideoCodec: video.join(','), AudioCodec: 'aac', MaxAudioChannels: '6', MinSegments: 1, BreakOnNonKeyFrames: false}],
    CodecProfiles: [
      ...(wide ? [{Type: 'Video', Conditions: [{Condition: 'LessThanEqual', Property: 'Width', Value: String(wide), IsRequired: false}]}] : []),
      {Type: 'Video', Codec: 'h264', Conditions: [no('VideoProfile', 'high|main|baseline|constrained baseline'), no('VideoRangeType', 'SDR')]},
      {Type: 'VideoAudio', Conditions: [{Condition: 'Equals', Property: 'IsSecondaryAudio', Value: 'false', IsRequired: false}]}, // a browser plays only the first track of a file
      {Type: 'Video', Codec: 'hevc,av1', Conditions: [{Condition: 'LessThanEqual', Property: 'VideoBitDepth', Value: '10', IsRequired: false}, no('VideoRangeType', 'SDR|HDR10|HDR10Plus|HLG|DOVIWithHDR10|DOVIWithHLG|DOVIWithSDR|DOVIWithHDR10Plus')]}],
    SubtitleProfiles: [{Format: 'vtt', Method: 'External'}],
  };
}

const post = (path, body) => api(path, {method: 'POST', body}).catch(() => {}); // reports: playback never waits for them

// ------------------------------------------------------------------ video
const Video = {
  box: document.getElementById('video'), item: null,

  async play(item, at, audio, sub, plain) {
    const run = this.run = {}; // a newer play() makes this one stop
    await this.end();
    Music.pause();
    this.item = item;
    this.build(item);
    const v = this.v;
    try {
      const info = await api(`/Items/${item.Id}/PlaybackInfo?userId=${S.user}`, {method: 'POST', body: {UserId: S.user, DeviceProfile: deviceProfile(plain), StartTimeTicks: Math.round(at * TICKS), MaxStreamingBitrate: maxRate(),
        AudioStreamIndex: audio, SubtitleStreamIndex: sub, EnableDirectPlay: true, EnableDirectStream: true, EnableTranscoding: true, AutoOpenLiveStream: true}});
      if (this.run !== run) return;
      const src = info.MediaSources && info.MediaSources[0];
      if (!src) throw new Error(info.ErrorCode || 'Keine Quelle');
      if (audio == null && sub == null) { // the languages from the settings
        const w = Logic.tracks(src.MediaStreams, {audio: opt('audio'), subs: opt('subs'), subLang: opt('subLang')}, src.DefaultAudioStreamIndex, src.DefaultSubtitleStreamIndex ?? -1);
        if (w.audio !== src.DefaultAudioStreamIndex || w.sub !== (src.DefaultSubtitleStreamIndex ?? -1)) return this.play(item, at, w.audio, w.sub, plain);
      }
      this.src = src; this.session = info.PlaySessionId; this.audio = audio ?? src.DefaultAudioStreamIndex; this.sub = sub ?? src.DefaultSubtitleStreamIndex ?? -1;
      this.method = src.TranscodingUrl ? 'Transcode' : 'DirectPlay';
      this.tracks();
      const failed = e => {
        if (this.run !== run) return;
        if (!plain) return this.play(item, v.currentTime || at, audio, sub, true); // once more with the simplest format
        toast('Das Video lässt sich nicht abspielen.' + (e && e.message ? ' ' + e.message : '')); this.close();
      };
      v.onloadeddata = () => { if (v.videoWidth) return; broken.add((src.MediaStreams.find(s => s.Type === 'Video') || {}).Codec); failed(); }; // sound without a picture
      if (src.TranscodingUrl) { this.hls = new Hls(v, failed); await this.hls.open(Logic.noKey(S.server + src.TranscodingUrl), at); }
      else { v.src = `${S.server}/Videos/${item.Id}/stream?static=true&mediaSourceId=${src.Id}`; v.onerror = () => failed(v.error); v.currentTime = at; }
      if (this.run !== run) return; // closed while it was loading
      this.subtitle();
      await v.play().catch(() => {});
      post('/Sessions/Playing', this.state());
      this.timer = setInterval(() => post('/Sessions/Playing/Progress', this.state()), 10000);
      this.more(run);
    } catch (e) { if (this.run === run) { if (!plain) return this.play(item, at, audio, sub, true); toast('Das Video lässt sich nicht abspielen. ' + e.message); this.close(); } }
  },

  state() { return {ItemId: this.item.Id, MediaSourceId: this.src.Id, PlaySessionId: this.session, PositionTicks: Math.round(this.v.currentTime * TICKS), IsPaused: this.v.paused, CanSeek: true,
    PlayMethod: this.method, AudioStreamIndex: this.audio, SubtitleStreamIndex: this.sub, VolumeLevel: Math.round(this.v.volume * 100)}; },

  /** Next episode and the skippable parts; the film runs without them. */
  async more(run) {
    const it = this.item;
    this.following = null; this.parts = [];
    const [eps, seg] = await Promise.all([
      it.SeriesId ? api(`/Shows/${it.SeriesId}/Episodes?userId=${S.user}&isMissing=false&startItemId=${it.Id}&limit=2`).catch(() => null) : null,
      api(`/MediaSegments/${it.Id}?includeSegmentTypes=Intro&includeSegmentTypes=Outro`).catch(() => null)]);
    if (this.run !== run) return;
    this.following = eps && eps.Items[1] || null;
    this.parts = seg && seg.Items || [];
    this.nextB.hidden = !this.following;
  },

  tracks() {
    const pick = (type, sel, cur, none) => {
      const l = this.src.MediaStreams.filter(s => s.Type === type);
      sel.replaceChildren(...(none ? [h('option', {value: -1}, 'Untertitel aus')] : []), ...l.map(s => h('option', {value: s.Index}, s.DisplayTitle || s.Language || type)));
      sel.value = cur; sel.hidden = none ? !l.length : l.length < 2;
    };
    pick('Audio', this.audioS, this.audio); pick('Subtitle', this.subS, this.sub, true);
  },

  async subtitle() {
    const s = this.src.MediaStreams.find(x => x.Type === 'Subtitle' && x.Index === this.sub), v = this.v;
    if (!s || s.DeliveryMethod !== 'External' || !s.DeliveryUrl) return; // none, or already in the picture
    try {
      const r = await fetch(Logic.noKey(S.server + s.DeliveryUrl), {headers: {Authorization: auth()}});
      if (!r.ok) throw new Error();
      const t = h('track', {kind: 'subtitles', src: this.vtt = URL.createObjectURL(new Blob([await r.text()], {type: 'text/vtt'})), default: true});
      if (this.v === v) { v.append(t); t.track.mode = 'showing'; }
    } catch { toast('Untertitel konnten nicht geladen werden.'); }
  },

  build(item) {
    const v = this.v = h('video', {playsInline: true, volume: S.volume ?? 1});
    const title = item.SeriesName ? `${item.SeriesName} · S${item.ParentIndexNumber ?? '?'} F${item.IndexNumber ?? '?'} · ${item.Name}` : item.Name;
    const again = () => this.play(item, v.currentTime, +this.audioS.value, +this.subS.value);
    this.playB = icon('pause', 'Pause', () => this.toggle());
    this.nextB = icon('next', 'Nächste Folge', () => this.playNext()); this.nextB.hidden = true;
    this.bar = h('input', {type: 'range', min: 0, max: 1, step: 'any', value: 0, ariaLabel: 'Position', oninput: () => { v.currentTime = +this.bar.value; }});
    this.now = h('span', {className: 'time'}, '0:00'); this.len = h('span', {className: 'time'}, '');
    this.audioS = h('select', {ariaLabel: 'Tonspur', hidden: true, onchange: again}); this.subS = h('select', {ariaLabel: 'Untertitel', hidden: true, onchange: again});
    const vol = h('input', {type: 'range', className: 'vol', min: 0, max: 1, step: .02, value: v.volume, ariaLabel: 'Lautstärke', oninput: () => { v.volume = +vol.value; S.volume = v.volume; save(); }});
    this.skip = h('button', {className: 'pill skip', hidden: true});
    this.osd = h('div', {className: 'osd'},
      h('div', {className: 'osd-top'}, icon('back', 'Zurück', () => this.close()), h('b', {}, title)),
      h('div', {className: 'osd-bottom'}, h('div', {className: 'line'}, this.now, this.bar, this.len),
        h('div', {className: 'line'}, this.playB, icon('back10', '10 Sekunden zurück', () => { v.currentTime -= 10; }), icon('fwd10', '10 Sekunden vor', () => { v.currentTime += 10; }), this.nextB, vol,
          h('span', {className: 'grow'}), this.audioS, this.subS, document.fullscreenEnabled && icon('full', 'Vollbild', full))));
    this.wait = h('div', {className: 'spin'});
    this.box.replaceChildren(v, this.wait, this.osd, this.skip);
    this.box.hidden = false;
    document.body.classList.add('playing');
    v.onclick = () => this.toggle(); v.ondblclick = full;
    v.onplay = v.onpause = () => { setIcon(this.playB, v.paused ? 'play' : 'pause', v.paused ? 'Abspielen' : 'Pause'); this.wake(); if (this.timer) post('/Sessions/Playing/Progress', this.state()); };
    v.onwaiting = v.onseeking = () => { this.wait.hidden = false; }; v.onplaying = v.onseeked = v.oncanplay = () => { this.wait.hidden = true; };
    v.ontimeupdate = () => this.time();
    v.onended = () => this.following && opt('autoplay') ? this.playNext() : this.close();
    this.box.onpointermove = () => this.wake();
    this.wake();
  },

  time() {
    const v = this.v, t = v.currentTime, d = isFinite(v.duration) ? v.duration : (this.item.RunTimeTicks || 0) / TICKS;
    this.bar.max = d || 1; this.bar.value = t; fillBar(this.bar);
    this.now.textContent = Logic.time(t); this.len.textContent = '-' + Logic.time(d - t);
    const p = (this.parts || []).find(s => t >= s.StartTicks / TICKS && t < s.EndTicks / TICKS - 1), b = this.skip;
    const next = this.following && (p ? p.Type === 'Outro' : d > 300 && d - t < 40);
    const intro = p && p.Type === 'Intro' && opt('intro');
    if (intro === 'auto' && this.skipped !== p) { this.skipped = p; v.currentTime = p.EndTicks / TICKS; } // once: whoever goes back wants to see it
    b.hidden = !next && (!intro || intro === 'off');
    if (!b.hidden) { b.textContent = next ? 'Nächste Folge' : 'Intro überspringen'; b.onclick = () => next ? this.playNext() : (v.currentTime = p.EndTicks / TICKS); }
  },

  toggle() { this.v.paused ? this.v.play().catch(() => {}) : this.v.pause(); },
  wake() { this.box.classList.remove('idle'); clearTimeout(this.idle); this.idle = setTimeout(() => { if (this.v && !this.v.paused) this.box.classList.add('idle'); }, 3000); },
  playNext() { if (this.following) this.play(this.following, 0); },

  /** Stops the stream and tells the server where it ended. */
  async end() {
    clearInterval(this.timer); this.timer = 0;
    if (!this.v) return;
    const s = this.src && this.session && this.state(), v = this.v;
    this.v = null; this.src = null; this.session = null;
    if (this.hls) { this.hls.close(); this.hls = null; }
    if (this.vtt) { URL.revokeObjectURL(this.vtt); this.vtt = null; }
    v.onerror = v.onpause = v.ontimeupdate = v.onloadeddata = null; v.pause(); v.removeAttribute('src'); v.load();
    if (s) { await post('/Sessions/Playing/Stopped', s); if (s.PlayMethod === 'Transcode') api(`/Videos/ActiveEncodings?deviceId=${S.device}&playSessionId=${s.PlaySessionId}`, {method: 'DELETE'}).catch(() => {}); }
  },

  async close() {
    this.run = null;
    this.box.hidden = true; this.box.replaceChildren(); document.body.classList.remove('playing');
    if (document.fullscreenElement) document.exitFullscreen();
    await this.end();
    route(); // progress bars and "Fortsetzen" are fresh
  },
};
const full = () => document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen().catch(() => {});

// ------------------------------------------------------------------ music
const Music = {
  a: new Audio(), list: [], pos: -1,

  start(tracks, at, mix) {
    if (!tracks.length) return toast('Hier sind keine Lieder.');
    this.list = mix ? Logic.shuffle(tracks, S.heard || []) : [...tracks];
    this.go(mix ? 0 : at || 0);
  },

  go(i) {
    this.report('Stopped');
    if (i > 0 && i >= this.list.length && opt('similar')) return this.more();
    if (i < 0 || i >= this.list.length) { this.a.pause(); return; }
    this.pos = i;
    const t = this.t = this.list[i], a = this.a;
    this.session = Math.random().toString(36).slice(2); this.counted = false; this.lines = null;
    let plain = false;
    a.onerror = () => { // a format this machine does not know: let the server make an MP3 of it
      if (plain) { toast(`„${t.Name}“ lässt sich nicht abspielen.`); return this.pos + 1 < this.list.length && this.go(this.pos + 1); }
      plain = true; a.src = `${S.server}/Audio/${t.Id}/stream.mp3?audioCodec=mp3&audioBitRate=320000`; a.play().catch(() => {});
    };
    a.src = `${S.server}/Audio/${t.Id}/stream?static=true`; a.volume = S.volume ?? 1;
    a.play().catch(() => {});
    this.report('');
    this.draw(); this.lyrics(t);
    if (navigator.mediaSession) {
      navigator.mediaSession.metadata = new MediaMetadata({title: t.Name, artist: (t.Artists || []).join(', '), album: t.Album || '', artwork: cover(t) ? [{src: cover(t, 512), sizes: '512x512'}] : []});
      for (const [k, f] of Object.entries({play: () => a.play(), pause: () => a.pause(), nexttrack: () => this.go(this.pos + 1), previoustrack: () => this.back()})) navigator.mediaSession.setActionHandler(k, f);
    }
  },

  /** The queue is over: goes on with songs like the last one. */
  async more() {
    this.a.pause();
    const list = this.list, seen = new Set(list.map(t => t.Id)), r = await api(`/Items/${this.t.Id}/InstantMix?userId=${S.user}&limit=60`).catch(() => null);
    const add = (r && r.Items || []).filter(t => !seen.has(t.Id));
    if (this.list !== list || !add.length) return;
    this.list = [...list, ...add]; this.go(list.length);
  },

  back() { this.a.currentTime > 4 || !this.pos ? this.a.currentTime = 0 : this.go(this.pos - 1); },
  pause() { this.a.pause(); },
  toggle() { this.a.paused ? this.a.play().catch(() => {}) : this.a.pause(); },
  report(kind) { if (this.t) post('/Sessions/Playing' + (kind && '/' + kind), {ItemId: this.t.Id, PlaySessionId: this.session, PositionTicks: Math.round((this.a.currentTime || 0) * TICKS), IsPaused: this.a.paused, PlayMethod: 'DirectPlay', CanSeek: true}); },

  async lyrics(t) {
    const r = await api(`/Audio/${t.Id}/Lyrics`).catch(() => null);
    if (this.t !== t) return;
    this.lines = r && r.Lyrics ? r.Lyrics.map(l => ({at: l.Start == null ? null : l.Start / TICKS, text: l.Text || ''})) : [];
    this.drawNow();
  },

  draw() {
    const t = this.t, box = document.getElementById('mini');
    box.hidden = false; document.body.classList.add('music');
    this.playB = icon(this.a.paused ? 'play' : 'pause', 'Abspielen oder Pause', () => this.toggle());
    this.bar = h('input', {type: 'range', min: 0, max: (t.RunTimeTicks || 0) / TICKS || 1, step: 'any', value: 0, ariaLabel: 'Position', oninput: () => { this.a.currentTime = +this.bar.value; }});
    this.now = h('span', {className: 'time'}, '0:00');
    const vol = h('input', {type: 'range', className: 'vol', min: 0, max: 1, step: .02, value: this.a.volume, ariaLabel: 'Lautstärke', oninput: () => { this.a.volume = +vol.value; S.volume = this.a.volume; save(); fillBar(vol); }});
    fillBar(vol);
    box.replaceChildren(h('button', {className: 'song', ariaLabel: 'Läuft gerade öffnen', onclick: () => this.open(document.getElementById('now').hidden)}, img(cover(t, 96)), h('span', {}, h('b', {}, t.Name), h('small', {}, (t.Artists || []).join(', ')))),
      icon('prev', 'Zurück', () => this.back()), this.playB, icon('next', 'Weiter', () => this.go(this.pos + 1)), this.now, this.bar, vol);
    this.drawNow();
  },

  open(on) { document.getElementById('now').hidden = !on; document.body.classList.toggle('sheet', on); if (on) this.drawNow(); },

  drawNow() {
    const box = document.getElementById('now');
    if (box.hidden || !this.t) return;
    const synced = this.lines && this.lines.some(l => l.at != null);
    this.rows = (this.lines || []).map(l => h(synced ? 'button' : 'p', {dir: 'auto', className: 'lyric', onclick: synced ? () => { this.a.currentTime = l.at; } : null}, l.text || '♪'));
    this.cur = -1;
    box.replaceChildren(icon('down', 'Schließen', () => this.open(false)),
      h('div', {className: 'now-left'}, img(cover(this.t, 600)), h('h2', {}, this.t.Name), h('p', {}, (this.t.Artists || []).join(', ')), h('p', {className: 'mute'}, this.t.Album || '')),
      h('div', {className: 'lyrics' + (synced ? ' synced' : '')}, ...(this.rows.length ? this.rows : [h('p', {className: 'mute'}, this.lines ? 'Kein Liedtext vorhanden.' : 'Liedtext wird geladen')])),
      h('div', {className: 'queue'}, h('h3', {}, 'Warteschlange'), ...this.list.slice(this.pos + 1, this.pos + 40).map((t, k) => trackRow(t, () => this.go(this.pos + 1 + k)))));
    this.time();
  },

  time() {
    const a = this.a, t = a.currentTime;
    if (!this.bar || !this.t) return;
    if (isFinite(a.duration)) this.bar.max = a.duration;
    this.bar.value = t; fillBar(this.bar); this.now.textContent = Logic.time(t);
    if (!this.counted && t > 30) { this.counted = true; S.heard = [this.t.Id, ...(S.heard || []).filter(i => i !== this.t.Id)].slice(0, 300); save(); }
    if (!this.rows || document.getElementById('now').hidden || !this.lines.some(l => l.at != null)) return;
    let k = -1;
    while (k + 1 < this.lines.length && (this.lines[k + 1].at ?? 0) <= t + .15) k++;
    if (k === this.cur) return;
    if (this.rows[this.cur]) this.rows[this.cur].classList.remove('on');
    this.cur = k;
    if (this.rows[k]) { this.rows[k].classList.add('on'); this.rows[k].scrollIntoView({block: 'center', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth'}); }
  },
};
Music.a.ontimeupdate = () => Music.time();
Music.a.onended = () => Music.go(Music.pos + 1);
Music.a.onplay = Music.a.onpause = () => { if (Music.playB) setIcon(Music.playB, Music.a.paused ? 'play' : 'pause'); if (Music.t) Music.report('Progress'); };
setInterval(() => { if (Music.t && !Music.a.paused) Music.report('Progress'); }, 10000);
