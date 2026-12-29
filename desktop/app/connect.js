'use strict';
// Windows only (needs windows/FireFree.cs): this PC as a device the phone can control, like Remote.java, and the small window on top
const Connect = {
  COMMANDS: ['VolumeUp', 'VolumeDown', 'Mute', 'Unmute', 'ToggleMute', 'SetVolume', 'SetAudioStreamIndex', 'SetSubtitleStreamIndex', 'DisplayContent'],

  /** The shell holds the socket as long as someone is signed in. */
  sync() {
    if (!shell) return;
    const want = S.server && S.token ? S.server + S.token : '';
    if (want === (this.is || '')) return;
    this.is = want; Group.up = false; Group.alone('', true);
    shell.postMessage(want ? ['link', S.server, auth(), S.device].join('\n') : 'unlink');
  },

  /** A line from the shell; false if it is not for us. */
  message(m) {
    const i = m.indexOf('\n'), kind = i < 0 ? m : m.slice(0, i), rest = m.slice(i + 1);
    if (kind === 'link' || kind === 'gone') Group.linked(kind === 'link');
    if (kind === 'gone') return true;
    if (kind === 'link') post('/Sessions/Capabilities/Full', {PlayableMediaTypes: ['Video', 'Audio'], SupportedCommands: this.COMMANDS, SupportsMediaControl: true, SupportsPersistentIdentifier: false});
    else if (kind === 'ws') { const g = Logic.together(rest); if (g) Group.got(g); else this.run(Logic.command(rest)); }
    else if (kind === 'get') Podcasts.got(rest);
    else if (kind === 'disk') Films.free(+rest);
    else return false;
    return true;
  },

  /** One command after the other: "pause" must not overtake the "play" before it. */
  run(c) { if (c && S.token) this.chain = (this.chain || Promise.resolve()).then(() => this[c.kind](c)).catch(() => toast('Der Befehl vom anderen Gerät hat nicht geklappt.')); },

  /** The other device draws its remote from these reports: tell it at once. */
  tell() { setTimeout(() => { if (Video.v && Video.src) post('/Sessions/Playing/Progress', Video.state()); else Music.report('Progress'); }, 400); },

  async play({how, ids, ticks, index}) {
    const plain = id => id.replace(/-/g, '').toLowerCase();
    const by = new Map((await api(`/Items?userId=${S.user}&ids=${ids}${FIELDS}`)).Items.map(i => [plain(i.Id), i])); // the age limit is applied by api()
    const found = ids.map(id => by.get(id)).filter(Boolean), first = by.get(ids[index]) || found[0];
    if (!first) return toast('Das darf oder kann hier nicht abgespielt werden.');
    const music = /^(Audio|AudioBook|MusicAlbum|Playlist|MusicArtist)$/.test(first.Type);
    if (music) {
      const whole = /^(MusicAlbum|Playlist|MusicArtist)$/.test(first.Type), list = whole ? await tracksOf(first) : found.filter(i => i.Type === first.Type);
      if (how !== 'PlayNow') return Music.add(list, how === 'PlayNext');
      if (Video.v) await Video.close();
      Music.start(list, Math.max(0, list.indexOf(first)));
      if (ticks) Music.a.currentTime = ticks / TICKS;
      return;
    }
    if (how !== 'PlayNow') return;
    Small.close(); shell.postMessage('show');
    if (first.Type === 'BoxSet') return open(first);
    if (first.Type === 'Series') return playNow(first);
    await Video.play(first, ticks / TICKS);
  },

  state({name, ticks}) {
    const v = Video.v;
    if (v) {
      ({Stop: () => { v.pause(); Video.close(); }, Pause: () => Video.pause(), Unpause: () => Video.resume(), PlayPause: () => Video.toggle(), NextTrack: () => Video.playNext(), PreviousTrack: () => Video.playPrev(),
        Seek: () => Video.seek(ticks / TICKS), Rewind: () => Video.jump(-opt('jump')), FastForward: () => Video.jump(opt('jump'))})[name]();
    } else if (Music.t) {
      ({Stop: () => { Music.pause(); Music.report('Stopped'); Music.quiet = true; }, Pause: () => Music.pause(), Unpause: () => { if (Music.a.paused) Music.toggle(); }, PlayPause: () => Music.toggle(), NextTrack: () => Music.next(), PreviousTrack: () => Music.back(),
        Seek: () => { Music.a.currentTime = ticks / TICKS; }, Rewind: () => { Music.a.currentTime -= 10; }, FastForward: () => { Music.a.currentTime += 10; }})[name]();
    } else return;
    if (name !== 'Stop') this.tell();
  },

  volume({name, value}) {
    const all = () => [...Music.els, Music.air, Video.v].filter(Boolean);
    const to = Logic.muted(name, (Video.v || Music.a).muted);
    if (to != null) { for (const e of all()) e.muted = to; }
    else {
      const x = Math.max(0, Math.min(1, name === 'SetVolume' ? value / 100 : (Video.v ? Video.v.volume : S.volume ?? 1) + (name === 'VolumeUp' ? .1 : -.1)));
      Music.loud(x); if (Video.v) Video.v.volume = x;
      for (const u of Object.values(Music.ui)) { u.vol.value = x; fillBar(u.vol); }
    }
    this.tell();
  },

  audio({index}) {
    if (!Video.src || index === Video.audio || !Video.src.MediaStreams.some(s => s.Type === 'Audio' && s.Index === index)) return;
    return Video.play(Video.item, Video.v.currentTime, index, Video.sub);
  },

  sub({index}) {
    if (!Video.src || index === Video.sub) return;
    const find = i => Video.src.MediaStreams.find(s => s.Type === 'Subtitle' && s.Index === i), text = i => i === -1 || (find(i) || {}).DeliveryMethod === 'External';
    if (index !== -1 && !find(index)) return;
    if (text(index) && text(Video.sub)) { Video.sub = index; Video.subtitle(); this.tell(); } else return Video.play(Video.item, Video.v.currentTime, Video.audio, index);
  },

  show({id}) { if (!Video.v) { Small.close(); location.hash = '#/item/' + id; } },
};

/** The buttons over the taskbar: the shell draws them, this tells it what runs ('play', 'pause' or nothing) and whether something can follow. */
const Bar = {
  send() {
    if (!shell || DEVICE !== 'Windows') return;
    const a = Video.v || Music.t && Music.a, now = ['bar', a ? a.paused ? 'pause' : 'play' : '', (Video.v ? Video.following : Music.t && !live(Music.t)) ? 1 : 0].join('\n');
    if (now !== this.last) shell.postMessage(this.last = now);
  },
};

// ------------------------------------------------------------------ mini player: the window shrinks and stays on top (FireFree.cs), the page shows only this
const Small = {
  open() {
    if (!Music.t) return toast('Gerade läuft keine Musik.');
    if (document.fullscreenElement) document.exitFullscreen();
    Music.open(false);
    const art = h('div', {className: 'pic'}), name = h('b'), who = h('small'), words = h('p', {role: 'status', dir: 'auto'});
    const prev = icon('prev', 'Zurück', () => Music.back()), play = icon('pause', 'Abspielen oder Pause', () => Music.toggle()), next = icon('next', 'Weiter', () => Music.next());
    play.classList.add('go');
    this.box = h('section', {id: 'small', ariaLabel: 'Mini-Player'}, art, h('div', {}, name, who, words), h('div', {className: 'keys'}, prev, play, next, icon('full', 'Zurück zum großen Fenster', () => this.close())));
    let shown, line, paused;
    const draw = () => {
      const t = Music.t; if (!t) return this.close();
      if (t !== shown) { shown = t; art.replaceChildren(img(cover(t, 200))); name.textContent = t.Name; who.textContent = by(t); prev.hidden = next.hidden = live(t); }
      const at = Music.a.currentTime + Music.off / 1000, now = !t.url && (Music.lines || []).filter(l => l.at != null && l.at <= at + .15).at(-1), text = now ? now.text : '';
      if (text !== line) words.textContent = line = text;
      if (Music.a.paused !== paused) setIcon(play, (paused = Music.a.paused) ? 'play' : 'pause');
    };
    document.body.append(this.box); document.documentElement.classList.add('mini'); shell.postMessage('mini');
    draw(); this.t = setInterval(draw, 200);
  },
  close() {
    if (!this.box) return;
    clearInterval(this.t); this.box.remove(); this.box = null;
    document.documentElement.classList.remove('mini'); shell.postMessage('unmini');
  },
};
