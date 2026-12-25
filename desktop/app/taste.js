'use strict';
// What this device has learned about the listener, the mixes and automatic playlists made of it, and the DJ (Taste.java, Dj.java)
const Taste = {
  day: () => Math.floor((Date.now() - new Date().getTimezoneOffset() * 6e4) / 864e5),
  part: () => Logic.dayPart(new Date().getHours()),
  key: name => `firefree-${name}-${S.user}`, // per user, apart from the settings
  read(name, none) { try { return JSON.parse(localStorage.getItem(this.key(name))) || none; } catch { return none; } },
  write(name, v) { try { localStorage.setItem(this.key(name), JSON.stringify(v)); } catch { /* storage full: not learned */ } },
  get history() { if (this.of !== S.user) { this.of = S.user; this.h = this.read('taste', {}); } return this.h; },
  /** A song left the player: `skipped` = pushed away within 30 s, else heard for a while. */
  note(t, skipped) { Logic.noted(this.history, t.Id, skipped, this.day(), this.part()); this.write('taste', this.h); },
  skip(id) { return Logic.skipOf(this.history, id, this.day()); },
  keep(id) { return Logic.rare(this.skip(id)); },
  /** Shuffled songs: the often skipped ones go behind the others. */
  order(list) { const held = t => +Logic.holdBack(t.Id, this.skip(t.Id), this.day()); return list.sort((a, b) => held(a) - held(b)); },

  /** From every music library: songs that exist only for the playlists count too. Each song once. */
  songs: async query => Logic.once(await songs(query)),
  async byIds(ids) {
    const got = new Map();
    for (let i = 0; i < ids.length; i += 80) for (const t of (await api(`/Items?userId=${S.user}&ids=${ids.slice(i, i + 80)}${TRACKS}`)).Items) got.set(t.Id, t);
    return ids.map(i => got.get(i)).filter(Boolean);
  },
  /** Favourites and the most played songs: what this user likes. */
  async liked() { return [...await this.songs('filters=IsFavorite&sortBy=Random&limit=200'), ...await this.songs('filters=IsPlayed&sortBy=PlayCount&sortOrder=Descending&limit=200')]; },

  /** kind 'week' or 'day': built once per week / time of day, then the same list. */
  async mix(kind) {
    const part = this.part(), day = this.day() - (new Date().getHours() < 5 ? 1 : 0); // the night belongs to the evening before
    const stamp = kind === 'week' ? String(Logic.week(this.day())) : day + ':' + part, saved = this.read('mix-' + kind);
    if (saved && saved.stamp === stamp) { const l = await this.byIds(saved.ids); if (l.length) return l; }
    const l = await (kind === 'week' ? this.weekly() : this.daytime(part));
    if (l.length) this.write('mix-' + kind, {stamp, ids: l.map(t => t.Id)});
    return l;
  },
  /** Songs the user hardly knows by artists and genres they like. */
  async weekly() {
    const aff = Logic.affinity(await this.liked()), top = [...aff.a].filter(x => x[0]).sort((x, y) => y[1] - x[1]).slice(0, 12).map(x => encodeURIComponent(x[0]));
    const from = await this.songs('sortBy=Random&limit=600');
    if (top.length) from.push(...await this.songs(`artists=${top.join('%7C')}&sortBy=Random&limit=300`));
    return Logic.pick(from.filter(t => { const u = t.UserData || {}; return !(u.PlayCount > 1) && !u.IsFavorite; }), t => (.05 + Logic.tasteOf(aff, t) ** 2) * this.keep(t.Id), 40, 3);
  },
  /** What this device usually hears now, filled up with songs that fit; without a history the usual favourites lead. */
  async daytime(part) {
    const own = await this.byIds(Logic.most(this.history, part, 60)), base = own.length >= 5 ? own : await this.liked();
    const aff = Logic.affinity(base), known = new Set(base.map(t => t.Id));
    return Logic.pick([...base, ...await this.songs('sortBy=Random&limit=500')], t => ((known.has(t.Id) ? 6 : .05) + Logic.tasteOf(aff, t) ** 2) * this.keep(t.Id), 40, 4);
  },

  // ---- automatic playlists: the rules stay on this device
  rules() { return this.read('rules', []); },
  saveRule(r, drop) {
    const l = this.rules(), k = l.findIndex(x => x.id === r.id);
    l.splice(k < 0 ? l.length : k, k < 0 ? 0 : 1, ...(drop ? [] : [r]));
    this.write('rules', l);
  },
  async editRule(old) {
    const r = {id: Date.now().toString(36), name: '', genre: '', decade: 0, favorite: false, old: false, count: 50, ...old};
    const genres = await api(`/MusicGenres?userId=${S.user}&${byName}${await musicScope()}`).then(x => x.Items.map(g => g.Name), () => null);
    if (!genres) return failed();
    const name = h('input', {className: 'field', value: r.name, maxLength: 60, placeholder: 'Name der Playlist', ariaLabel: 'Name der Playlist'});
    const check = k => h('input', {type: 'checkbox', className: 'switch', checked: r[k], onchange() { r[k] = this.checked; }});
    const d = panel('Auto-Playlist', h('form', {onsubmit: e => {
      e.preventDefault(); d.close();
      r.name = name.value.trim() || [r.favorite && 'Lieblinge', r.genre, r.decade && r.decade + 'er'].filter(Boolean).join(' ') || (r.old ? 'Lange nicht gehört' : 'Meine Mischung');
      this.saveRule(r);
      old ? route() : location.hash = '#/mix/rule-' + r.id;
    }}, name, h('div', {className: 'rows'},
      line('Genre', '', select(r.genre, [['', 'Alle'], ...genres.map(g => [g, g])], v => { r.genre = v; })),
      line('Jahrzehnt', '', select(r.decade, [[0, 'Alle'], ...[1960, 1970, 1980, 1990, 2000, 2010, 2020].map(y => [y, y + 'er'])], v => { r.decade = +v; })),
      line('Nur Favoriten', '', check('favorite')), line('Lange nicht gehört', '', check('old')),
      line('Anzahl', '', select(r.count, [25, 50, 100, 200].map(n => [n, n + ' Titel']), v => { r.count = +v; }))),
    h('div', {className: 'head'}, h('button', {type: 'button', className: 'pill', onclick: () => d.close()}, 'Abbrechen'),
      old && h('button', {type: 'button', className: 'pill', onclick: () => { d.close(); this.saveRule(r, true); location.hash.includes('rule-') ? location.hash = '#/music' : route(); }}, 'Löschen'),
      h('button', {className: 'pill on'}, 'Speichern'))));
  },
};

// iPhone and iPad do not let a page turn the music down: there the DJ only writes
const DUCKS = (() => { const a = new Audio(); a.volume = .5; return a.volume === .5; })();
const speech = window.speechSynthesis;
if (speech) speech.getVoices(); // loads them

/**
 * Plays blocks of songs from the own library that belong together, says something before each and to every song in it, and talks with the
 * listener. What he understands and says is in djlogic.js. He only plays songs the server returned, and Gemini's answers are only text
 * and a choice: the only commands are those of DjLogic.action().
 */
const Dj = {
  OLD: 72e5, s: null, text: '', at0: 0, said: 0, speaking: false, quick: 0, asking: 0, // s: the running session; a new direction is a new one, so whatever is still on its way is dropped
  of: DjLogic.bag(),
  session(more) { return this.s = {w: null, last: null, wish: '', step: 0, used: -1, fresh: false, replied: false, talked: [], lines: [], n: 0, played: new Set(), started: false, loading: true, next: null, notes: new Map(), ...more}; },
  show(t, pending) { this.text = t; this.at0 = Date.now(); this.pending = !!pending; }, // pending: he is still looking
  play(tracks) { this.starting = true; try { Music.start(tracks, 0); } finally { this.starting = false; } },

  async start() {
    const s = this.session();
    this.show(this.of('start', 'Einen Moment, ich suche dir etwas zusammen.', 'Gleich geht es los.', 'Moment, ich blättere kurz durch deine Sammlung.'), true);
    const b = await this.choose(s, {hello: DjLogic.hello(Taste.part(), this.of)});
    this.begin(s, b);
    this.library().catch(() => {}); // so that the first wish needs no time for it
  },
  /** Puts a block on at once: a cut, not "next", so the song before was not turned down. */
  begin(s, b) {
    if (s !== this.s) return;
    s.loading = false;
    if (!b) { this.show('Keine Verbindung zum Server.'); toast(this.text); if (!s.started) { this.end(); this.show('Keine Verbindung zum Server.'); } return; }
    if (Video.v) return this.end();
    this.quick = 0; s.title = b.title; s.next = null;
    this.play(b.tracks); s.started = true; s.at = b.id; b.used = true;
    s.notes = new Map(b.notes.map(n => [n.song.id, n]));
    this.say(b.line, undefined, null, b.round);
    if (b.notes.length) this.words(s, b, false).then(() => this.sound(s, b.notes));
    this.song();
  },

  /** Whatever the listener says: a wish, a question, a command. The music plays on until the answer is there. */
  async wish(said) {
    const text = said.trim().slice(0, 200), a = ++this.asking;
    if (!text) return;
    const s = this.s || this.session({loading: false}), here = s.started && Music.t ? DjLogic.song(Music.t) : null;
    this.hush();
    this.show(this.of('heard', `„${text}“, mal sehen.`, `„${text}“. Lass mich kurz nachdenken.`, `„${text}“. Moment.`), true);
    const act = DjLogic.action(text);
    if (act) return this.control(act, s);
    if (here && DjLogic.asksSong(text)) return this.chat(DjLogic.playing(here, Taste.day()));
    let lib = null;
    try { lib = await this.library(); } catch { /* said below */ }
    if (a !== this.asking || s !== this.s) return;
    if (!lib) { this.show('Ich erreiche den Server gerade nicht.'); if (!s.started) { this.end(); toast('Ich erreiche den Server gerade nicht.'); } return; }
    const local = DjLogic.follow(text, s.last, here, ...lib), exact = local.named; // "Queen": nothing for Gemini to add
    await this.kin(local, lib[1]);
    const sure = DjLogic.clear(local, text) && await this.finds(local);
    if (a !== this.asking || s !== this.s) return;
    const ask = S.gemini && !(sure && exact) ? this.askWish(text, s, here, lib) : null;
    if (sure || !ask) this.land(a, s, text, await this.settle(null, local, text, lib));
    if (!ask) return;
    const r = await ask;
    if (a !== this.asking) return;
    if (r && r.music && !DjLogic.empty(r.wish)) DjLogic.bind(r.wish, local);
    if (!sure) return this.land(a, s, text, await this.settle(r, local, text, lib));
    // Gemini's choice for a wish that plays already: it takes over after the current song, without a word in between
    if (r && r.music && !DjLogic.empty(r.wish) && DjLogic.holds(local, this.s ? this.s.step : 0) && await this.finds(r.wish) && a === this.asking) this.after(a, text, r.wish, false);
  },
  async finds(w) { try { return (await this.wished(w)).songs.length > 0; } catch { return false; } },
  /** "Wie X" without Gemini: X with the artists the server lists as similar (it goes by genres). */
  async kin(w, artists) {
    if (!DjLogic.has(w) || w.heard) return;
    const l = await api(`/Artists/${this.lib.ids.get(w.like)}/Similar?userId=${S.user}&limit=20`).then(r => r.Items, () => []);
    for (const x of l) if (artists.includes(x.Name) && !w.artists.includes(x.Name)) w.artists.push(x.Name);
    if (w.artists.length === 1) { w.like = ''; w.named = true; } // nobody similar known: just X
  },
  /** Gemini's answer where it leads to something, else what was understood without it, else an honest no. */
  async settle(r, local, text, lib) {
    if (r) {
      if (r.action || r.any || !DjLogic.empty(r.wish) && await this.finds(r.wish)) return r;
      if (!r.music) { r.wish = DjLogic.wish(); return r; }
      if (!DjLogic.has(local)) local.heard = true; // Gemini knew nobody similar here
    }
    const x = {reply: r ? r.reply : '', action: '', music: false, any: false, none: true, wish: DjLogic.wish()}, asks = !r && DjLogic.asks(text);
    if (!asks && !DjLogic.empty(local) && await this.finds(local)) return {...x, none: false, music: true, wish: local};
    if (!asks && !r && DjLogic.anything(text)) return {...x, none: false, music: true, any: true};
    x.reply = (x.reply + ' ' + DjLogic.sorry(asks ? DjLogic.wish() : r ? r.wish : local, !!S.gemini, this.of)).trim();
    return x;
  },
  /** Carries out an answer. */
  async land(a, old, text, r) {
    if (a !== this.asking || old !== this.s) return;
    this.pending = false;
    if (r.action) return this.control(r.action, old);
    old.talked = [...old.talked, DjLogic.exchange(text, r)].slice(-3);
    if (old.started && !r.music) { this.chat(r.none ? r.reply + ' Ich lasse es solange weiterlaufen.' : r.reply); if (!DjLogic.empty(r.wish)) this.after(a, text, r.wish, true); return; }
    this.hush();
    const s = this.session({started: old.started, played: old.played, talked: old.talked, lines: old.lines, n: old.n, ...this.adopt(old, text, r.wish, true, !!r.reply)});
    this.pending = true;
    this.begin(s, await this.choose(s, {hello: r.reply && r.reply + ' '}));
  },
  adopt: (s, text, w, fresh, replied) => DjLogic.empty(w) ? {w: null, wish: '', used: -1, fresh: false, last: s.last} : {w, last: w, wish: text, used: -1, fresh, replied},
  /** The wish takes over after the current song. */
  async after(a, text, w, fresh) {
    const s = this.s;
    if (a !== this.asking || !s || !s.started) return;
    if (s.loading) return void setTimeout(() => this.after(a, text, w, fresh), 300);
    s.loading = true;
    Object.assign(s, this.adopt(s, text, w, fresh, true));
    this.swap(s, await this.choose(s, {}));
  },
  /** The block takes the place of everything after the current song. */
  swap(s, b) {
    if (s !== this.s) return;
    s.loading = this.pending = false;
    if (!b) return;
    if (Music.ended) return this.begin(s, b);
    Music.list.splice(Music.pos + 1, Infinity, ...b.tracks); Music.base.push(...b.tracks);
    s.notes = new Map();
    this.later(s, b); Music.changed();
  },
  control(what, s) {
    this.pending = false;
    if (!s.started) { if (what === DjLogic.PAUSE || what === DjLogic.NEXT) this.end(); else this.start(); return; }
    if (what === DjLogic.NEXT) { this.show('Das nächste.'); Music.next(); } else if (what === DjLogic.PAUSE) { Music.pause(); this.show('Pause.'); } else if (what === DjLogic.PLAY) { this.show('Weiter.'); if (Music.a.paused) Music.toggle(); }
    else if (what === DjLogic.AGAIN) this.again(); else this.other(false);
  },
  chat(text) { this.pending = false; if (text) this.say(text); },

  /** Called by the player at every new song and at the end of the queue. */
  song() {
    const s = this.s;
    if (!s) return;
    if (this.skipped) this.quick++; // two in one block, not only in a row
    this.skipped = false;
    if (this.quick >= 2 && s.started && !s.loading) return void this.other(true);
    if (!s.started) { if (!this.starting && !this.pending) this.end(); return; } // another song was chosen while it was loading
    if (this.starting) return;
    const id = Music.t.Id, up = Music.list.slice(Music.pos + 1), note = s.notes.get(id);
    if (id !== s.at) { if (s.at && this.speaking) this.hush(); s.at = id; if (note) s.notes.delete(id); } // the words belonged to the song before
    else if (!Music.ended && !(s.next && s.next.id === id)) return this.fill(s, up);
    if (s.next && id === s.next.id && !Music.ended) { const b = s.next; s.next = null; b.used = true; s.title = b.title; this.quick = 0; if (Date.now() - b.made > this.OLD) this.say(DjLogic.note(b.song, null, Taste.day(), this.of)); else this.say(b.line, b.clip, null, b.round); }
    else {
      if (s.next && !up.some(t => t.Id === s.next.id)) s.next = null; // taken out of the queue or skipped past
      if (note && !Music.ended && !this.pending) { if (Date.now() - note.made > this.OLD) note.text = DjLogic.note(note.song, null, Taste.day(), this.of), note.clip = null, note.fact = false; this.say(note.text, note.clip, note, note.round); }
    }
    this.fill(s, up);
  },
  fill(s, up) { if (!s.loading && !s.next && (up.length <= 2 || Music.ended)) this.more(s); },
  async more(s) {
    s.loading = true;
    const b = await this.choose(s, {});
    if (s !== this.s) return;
    s.loading = false;
    if (!b) { if (Music.ended) { this.end(); toast('DJ: Keine Verbindung zum Server.'); } return; }
    if (Video.v && Music.ended) return this.end(); // never starts music over a film
    if (Music.ended) return this.begin(s, b); // the queue ran out while the block was chosen
    Music.list.push(...b.tracks); Music.base.push(...b.tracks);
    this.later(s, b); Music.changed();
  },
  /** The block waits in the queue: words and sound are made while the music plays. */
  async later(s, b) {
    s.next = b;
    for (const n of b.notes) s.notes.set(n.song.id, n);
    await this.words(s, b, true);
    this.sound(s, [b, ...b.notes]);
  },
  /** "Mehr davon": the next block stays with the theme of this one. */
  async again() {
    const old = this.s;
    if (!old || !old.started) return;
    this.asking++;
    const s = this.session({...old, next: null, loading: true}), t = Music.t;
    this.hush(); this.show(this.of('moretext', 'Gern. Davon kommt gleich mehr.', 'Bleiben wir dabei.', 'Ich lege nach.'), true);
    const l = await api(`/Items/${t.Id}/InstantMix?userId=${S.user}&limit=60`).then(r => r.Items, () => []);
    const got = Logic.pick(l.filter(x => x.Id !== t.Id && !s.played.has(x.Id)), x => Taste.keep(x.Id), 7, 2);
    if (s !== this.s) return;
    if (!got.length) { s.loading = false; return this.show('Mehr davon habe ich nicht gefunden.'); }
    got.forEach(x => s.played.add(x.Id));
    this.swap(s, this.block(s, DjLogic.MIXED, got, DjLogic.lead('more', this.of)));
  },
  /** "Andere Richtung" (or two songs pushed away quickly): another kind of music at once. */
  async other(skipped) {
    const old = this.s;
    if (!old || !old.started) return;
    this.asking++;
    const s = this.session({started: true, played: old.played, lines: old.lines, talked: old.talked, n: old.n + 1}), away = new Set((Music.t.Genres || []));
    this.quick = 0; this.hush(); this.show(skipped ? 'Okay, nicht deins. Ich suche etwas anderes.' : this.of('turntext', 'Alles klar, andere Richtung.', 'Gut, etwas anderes.', 'Dann biegen wir ab.'), true);
    this.begin(s, await this.choose(s, {away, hello: DjLogic.lead(skipped ? 'skipped' : 'other', this.of)}));
  },
  stop() { if (this.s && this.s.started) Music.pause(); this.end(); },
  end() { this.s = null; this.asking++; this.hush(); this.show(''); },

  // ---- choosing
  async library() {
    if (this.lib && this.lib.user === S.user) return this.lib.l;
    const scope = await musicScope(), [g, a] = await Promise.all([api(`/MusicGenres?userId=${S.user}&recursive=true${scope}`), api(`/Artists?userId=${S.user}&enableImages=false&limit=8000${scope}`)]);
    const l = [g.Items.map(x => x.Name), a.Items.map(x => x.Name)];
    this.lib = {user: S.user, l, ids: new Map(a.Items.map(x => [x.Name, x.Id]))};
    return l;
  },
  /** The library songs for one of DjLogic.steps(). */
  async by(w, st) {
    const many = (k, l) => l.length ? `${k}=${l.map(encodeURIComponent).join('%7C')}&` : '';
    const l = await Taste.songs((st & DjLogic.BY_ARTIST ? many('artists', w.artists) : '') + (st & DjLogic.BY_GENRE ? many('genres', w.genres) : '') + (st & DjLogic.BY_YEAR ? `years=${Array.from({length: Math.min(200, w.to - w.from + 1)}, (_, k) => w.from + k)}&` : '') + (st & DjLogic.BY_HEART ? 'filters=IsFavorite&' : '') + 'sortBy=Random&limit=200');
    return l.filter(t => DjLogic.allows(w, DjLogic.song(t)));
  },
  /** The songs that fit, by the first step that finds any. */
  async wished(w) {
    for (const step of DjLogic.steps(w)) { const songs = await this.by(w, step); if (songs.length) return {step, songs}; }
    return {step: 0, songs: []};
  },
  /** What is said with the songs, for now from the library's data alone. */
  block(s, kind, tracks, lead) {
    const songs = tracks.map(DjLogic.song), part = Taste.part(), day = Taste.day();
    const round = {by: 0}, made = Date.now(); // by: 1 = Gemini speaks, 2 = the device; a round stays with one voice
    return {id: tracks[0].Id, round, made, tracks, song: songs[0], lead, title: DjLogic.title(kind, songs, part), line: DjLogic.speakable(lead + DjLogic.announce(kind, songs, part, day, this.of)),
      facts: DjLogic.facts(kind, songs, part, day, s.wish) + (kind === DjLogic.WISH ? DjLogic.basis(s.w, s.step) : ''),
      notes: DjLogic.told(opt('djTells'), songs.length).map(i => ({round, made, song: songs[i], track: tracks[i], text: DjLogic.note(songs[i], songs[i - 1], day, this.of)}))};
  },
  /** The next block, or null when the server does not answer. Six to eight songs: all that is said in it costs one speech request, and few are free. */
  async choose(s, {away, hello = ''}) {
    try {
      const theme = s.n % 4, playing = Music.t && Music.t.Id, size = 6 + Math.floor(Math.random() * 3);
      const unheard = l => l.filter(t => !s.played.has(t.Id) && t.Id !== playing && !(away && (t.Genres || []).some(g => away.has(g)))), weigh = t => Taste.keep(t.Id);
      let pool = [], found = false, lead = hello;
      if (s.w) {
        const w = s.w, all = await this.wished(w), exact = all.step;
        s.step = exact; pool = unheard(all.songs);
        if (!s.fresh && !pool.length) for (const st of DjLogic.steps(w)) { // used up: the next looser step, said aloud below
          if (w.named && exact & DjLogic.BY_ARTIST && !(st & DjLogic.BY_ARTIST)) break; // Queen stays Queen
          pool = unheard(await this.by(w, st));
          if (pool.length) { s.step = st; break; }
        }
        if (!pool.length && (s.fresh || all.songs.length >= 8)) { s.step = exact; all.songs.forEach(t => s.played.delete(t.Id)); pool = unheard(all.songs); } // all of it played: from the top again, never silently something else
        found = pool.length > 0;
        if (found) {
          const steps = DjLogic.steps(w);
          lead += s.fresh ? DjLogic.opening(w, s.step, s.replied, this.of) : s.used >= 0 && steps.indexOf(s.step) > steps.indexOf(s.used) ? DjLogic.looser(w, s.used, s.step, this.of) : '';
          s.used = s.step;
        } else { lead += DjLogic.lead(all.songs.length ? 'usedup' : 'missed', this.of); s.w = null; s.wish = ''; }
      }
      if (!found) pool = unheard(theme === 0 ? await Taste.byIds(Logic.most(Taste.history, Taste.part(), 60))
        : await Taste.songs(['filters=IsPlayed&sortBy=DatePlayed&sortOrder=Ascending', 'filters=IsFavorite&sortBy=Random', 'filters=IsUnplayed&sortBy=Random'][theme - 1] + '&limit=100'));
      const themed = !found && pool.length >= 4;
      let got = Logic.pick(pool, found ? t => weigh(t) * DjLogic.rank(s.w, Logic.artistOf(t)) : weigh, size, 2);
      if (got.length < 4 && !found) { // fill up (a wish block stays pure, also when short)
        const have = new Set(got.map(t => t.Id));
        let more = unheard([...await Taste.liked(), ...await Taste.songs('sortBy=Random&limit=100')]).filter(t => !have.has(t.Id));
        if (!more.length && !got.length) { s.played.clear(); more = unheard(await Taste.songs('sortBy=Random&limit=100')); } // a small library, all played
        got = [...got, ...Logic.pick(more, weigh, size - got.length, 2)];
      }
      if (!got.length) return null;
      got.forEach(t => s.played.add(t.Id));
      s.fresh = false; s.n++;
      return this.block(s, found ? DjLogic.WISH : themed ? theme : DjLogic.MIXED, got, lead);
    } catch (e) { console.warn('DJ', e.message); return null; }
  },

  // ---- Gemini (optional): what was said, genres and artists, the songs with rough numbers; never an address, a user name or an id
  async askWish(text, s, here, [genres, artists]) {
    try {
      const liked = await Taste.liked().then(l => l.map(DjLogic.song), () => []), o = G.object({art: {type: 'STRING', enum: ['musik', 'frage', 'plauderei', 'steuerung']}, aktion: G.string, antwort: G.string, vorbild: G.string, vorbild_ist_kuenstler: G.boolean, nur_diese: G.boolean, lieblinge: G.boolean,
        kuenstler: G.array(G.string), aehnliche: G.array(G.string), genres: G.array(G.string), ohne: G.array(G.string), von: G.integer, bis: G.integer});
      o.required = ['art', 'antwort'];
      return DjLogic.answer(await askGemini(DjLogic.question(text, s.talked, here, Taste.part(), Taste.day(), DjLogic.ranked(genres, liked, false, 80), DjLogic.ranked(artists, liked, true, 250)), o, {quick: true, timeout: 6000}), genres, artists);
    } catch { return null; }
  },
  /**
   * The words of a block by Gemini: its announcement (`whole`) and the sentences to the other songs, all in one request, one more with web
   * search where the key may do that. What is missing, repeats itself or does not follow from the data stays as it is.
   */
  async words(s, b, whole) {
    if (!S.gemini || s !== this.s || !whole && !b.notes.length) return;
    try {
      const old = Taste.read('dj-told', {}), first = whole && opt('djTells') === 0 ? [b] : [], about = await this.about([b.tracks[0], ...b.notes.map(n => n.track)]), web = await this.web([...first, ...b.notes], old);
      const before = [...s.lines], put = (x, k, text, fact) => { if (!x.used) { x[k] = text; x.fact = fact; } before.push(text); };
      const open = b.notes.filter(n => { const f = web.get(n); if (f) put(n, 'text', f, true); return !f; });
      if (!whole && !open.length) return;
      const list = open.map((n, i) => DjLogic.item(i + 1, DjLogic.line(n.song, Taste.day()), about.get(n.song.id) || '', old[n.song.id] || '')).join(''), last = before.slice(-6), shape = {};
      let extra = '', angle = '', prompt;
      if (whole) {
        const fact = web.get(b) || '', story = about.get(b.song.id) || '';
        shape.ansage = G.string; angle = DjLogic.angle(!!(story || fact), this.of);
        extra = fact ? '\nBelegter Fakt zum ersten Lied, bau ihn ein: ' + fact : angle === DjLogic.STORY ? '\nHintergrund zum ersten Lied (Auszug): ' + story : '';
        prompt = DjLogic.wording(b.facts, extra, b.lead, angle, last);
      } else prompt = DjLogic.wording(b.facts, '', '', '', last) + '\nDie Ansage gibt es schon, es fehlen nur die Sätze zu den Liedern.';
      if (open.length) { shape.lieder = G.array(G.object({nr: G.integer, satz: G.string})); prompt += DjLogic.notes(list); }
      let o = null;
      for (const m of ['gemini-3.1-flash-lite', 'gemini-flash-lite-latest', 'gemini-3.6-flash']) { // one after the other: nobody waits, and the free requests are few
        try { o = await geminiAsk(m, prompt, G.object(shape), {timeout: 30000}); break; } catch (e) { if (e.end || e.status === 403) return; }
      }
      if (!o) return;
      const said = whole && DjLogic.checked(String(o.ansage || ''), b.facts + extra + b.lead);
      if (said && !DjLogic.repeats(said, before)) put(b, 'line', said, web.has(b) || angle === DjLogic.STORY);
      for (const x of Array.isArray(o.lieder) ? o.lieder : []) {
        const n = open[(x && x.nr) - 1];
        if (!n) continue;
        const story = about.get(n.song.id) || '', t = DjLogic.remark(String(x.satz || '')), ok = t && DjLogic.checked(t, DjLogic.line(n.song, Taste.day()) + story); // only the numbers of this very song
        if (ok && !DjLogic.repeats(ok, before) && !DjLogic.same(ok, old[n.song.id] || '')) put(n, 'text', ok, !!story);
      }
    } catch (e) { console.warn('DJ words', e.message); }
  },
  /** Facts from the web, each with a source; empty when the key may not search. */
  async web(songs, old) {
    const r = new Map();
    if (!songs.length) return r;
    const list = songs.map(({song: x}, i) => DjLogic.item(i + 1, x.title.slice(0, 80) + ' | ' + x.artist.slice(0, 60), '', old[x.id] || '')).join('');
    for (const m of ['gemini-flash-latest', 'gemini-2.5-flash-lite']) { // the second is the only one with free search (December 2026), and only for keys that used 2.5 before
      const off = Taste.read('dj-web', {});
      if (Date.now() < (off[m] || 0)) continue;
      try {
        const {text, grounding: g} = await geminiAsk(m, DjLogic.research(list), null, {web: true, plain: true}), sure = ((g || {}).groundingSupports || []).filter(x => (x.groundingChunkIndices || []).length && x.segment).map(x => x.segment.text || '');
        for (const [nr, line] of DjLogic.numbered(text)) { const n = songs[nr - 1], t = n && DjLogic.sourced(line, sure); if (t && !DjLogic.same(t, old[n.song.id] || '')) r.set(n, t); }
        return r;
      } catch (e) {
        if (!(e.status >= 400 && e.status < 500)) continue;
        const q = e.status === 429 && DjLogic.quota(e.body || '', Date.now());
        Taste.write('dj-web', {...off, [m]: q && q.id ? q.from : Date.now() + 864e5}); // not for this key: asked again tomorrow
      }
    }
    return r;
  },
  /** A short part of what the library says about the album, else the artist, by song id. */
  async about(tracks) {
    const from = t => [t.AlbumId, ((t.ArtistItems || [])[0] || {}).Id].filter(Boolean), ids = [...new Set(tracks.flatMap(from))], r = new Map();
    if (!ids.length) return r;
    const text = new Map((await api(`/Items?userId=${S.user}&ids=${ids}&fields=Overview&enableImages=false`).then(x => x.Items, () => [])).map(i => [i.Id, String(i.Overview || '').replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 400)]));
    for (const t of tracks) { const x = from(t).map(i => text.get(i)).find(x => x && x.length > 60); if (x) r.set(t.Id, x); }
    return r;
  },
  /** The sound of what waits, all in one request; it is spoken when its song starts. */
  async sound(s, l) {
    if (s !== this.s || S.djSilent || !DUCKS || !S.gemini) return;
    l = l.filter(x => !x.used);
    if (!l.length || l[0].round.by === 2) return;
    const clips = await Voice.make(l.map(x => x.line || x.text), false, () => s === this.s);
    l.forEach((x, i) => { x.clip = clips[i]; });
  },

  // ---- voice: Gemini's (dj.js) with the user's key, else a German voice of the device itself (online voices would send the text away)
  voice: () => DUCKS && speech && speech.getVoices().find(v => v.localService && /^de/i.test(v.lang)),
  /** `clip`: made ahead, null = there is none; undefined = still to be made. `note`: a word to a song, which is not talked into later. */
  async say(text, clip, note, round = {by: 0}) {
    if (note) note.used = true;
    this.hush();
    this.show(text);
    if (this.s) this.s.lines = [...this.s.lines, text].slice(-8);
    if (note && note.fact) { const old = Taste.read('dj-told', {}); delete old[note.song.id]; old[note.song.id] = text; Taste.write('dj-told', Object.fromEntries(Object.entries(old).slice(-300))); }
    if (S.djSilent || Music.a.muted || sleep.back) return this.unspoken(text);
    // Gemini may be slow: its sentence is shown meanwhile, after 13 s the device's voice has to do (TOO_LATE_MS in Dj.java)
    const n = this.said, song = Music.t && Music.t.Id;
    let late = false;
    if (!clip && !note && round.by !== 2 && S.gemini && DUCKS) clip = await Promise.race([Voice.make([text], true, () => !late && n === this.said).then(l => l[0]), new Promise(ok => setTimeout(() => { late = true; ok(null); }, 13000))]);
    if (n !== this.said) return; // something newer is being said, or nothing any more
    if (song !== (Music.t && Music.t.Id)) return this.unspoken(text); // its song is over
    if (clip) {
      round.by = 1;
      this.duck(clip.ms + 3000);
      return Voice.play(clip, () => { if (n === this.said) this.loud(); });
    }
    const v = round.by === 1 ? null : this.voice();
    if (!v) { const why = Voice.why(); this.unspoken(text); if (why) toast(why); return; }
    round.by = 2;
    const u = this.utter = new SpeechSynthesisUtterance(text);
    u.voice = v; u.lang = v.lang; this.at = 0;
    u.onboundary = e => { this.at = (e.charIndex + e.charLength || e.charIndex) / text.length; };
    u.onend = u.onerror = e => { if (e && e.error) console.warn('DJ voice', e.error); if (n === this.said) this.loud(); }; // a cancelled sentence must not turn the music up under a newer one
    this.duck(25000);
    speech.speak(u);
  },
  /** Without a voice the sentence is only shown; a short note when the DJ's page is not there. */
  unspoken(text) { if (location.hash !== '#/dj') toast(text); },
  /** Music down while he talks. The timer makes sure it comes up again, also when a voice never reports back. */
  duck(most) { this.speaking = true; this.watch = setTimeout(() => this.loud(), most); Music.duck = .16; Music.level(); },
  loud() { clearTimeout(this.watch); this.speaking = false; if (Music.duck !== 1) { Music.duck = 1; Music.level(); } },
  hush() { this.said++; Voice.stop(); if (this.utter) { this.utter = null; speech.cancel(); } this.loud(); },
  /** How much of the sentence is spoken, 0..1. */
  part() { return !this.speaking ? 1 : this.utter ? this.at : Voice.part(); },

  open() { Music.open(false); if (!this.s) this.start(); location.hash = '#/dj'; },
};
