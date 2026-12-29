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
    const genres = await api(`/MusicGenres?userId=${S.user}&${byName}`).then(x => x.Items.map(g => g.Name), () => null);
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
/** "Fließend" in a playlist: order by tempo and key, on this device only. The server keeps its order. */
const Flow = {
  known: new Map(), // measurements of this session
  on: id => !!(S.flowOf || {})[id],
  /** The songs in flowing order, null when too few are measured or the service is not there. */
  async order(l) {
    const ids = [...new Set(l.map(t => t.Id))].filter(i => !this.known.has(i));
    try { for (let k = 0; k < ids.length; k += 100) for (const [i, m] of Object.entries((await Ext.json('/api/takt?ids=' + ids.slice(k, k + 100))).lieder)) if (m.status === 'fertig') this.known.set(i, m); } catch { /* no service: what is known has to do */ }
    return Logic.flowing(l, this.known);
  },
  /** The choice over the songs. It stays away while there is nothing to choose. */
  choice(id, order, flowing) {
    const box = h('div', {className: 'head', hidden: true}), set = on => { S.flowOf = {...S.flowOf, [id]: on}; save(); if (on) { keepMode(id, 0); if (Music.source === id && Music.t) Music.setMode(0); } route(); };
    order.then(l => { if (l) { box.hidden = false; box.append(pill('Eigene Reihenfolge', () => set(false), !flowing), pill('Fließend', () => set(true), flowing)); } });
    return box;
  },
};

/** "Passt dazu" under a playlist: songs of the own library that are not in it. */
const Fits = {
  now: {}, // what is on show, so that adding one leaves the others in place
  async kin(names) {
    const lib = (await Dj.library())[1], out = [];
    for (const n of names) out.push(...DjLogic.kin(await Dj.related(n).catch(() => []), lib));
    return out;
  },
  async find(list) {
    const aff = Logic.affinity(list), top = (m, n) => [...m].filter(x => x[0]).sort((x, y) => y[1] - x[1]).slice(0, n).map(x => x[0]);
    const kin = !opt('news') ? [] : await Promise.race([this.kin(top(aff.a, 3)).catch(() => []), new Promise(ok => setTimeout(ok, 4000, []))]); // a slow answer is kept for the next time
    const from = await Promise.all([['artists', [...top(aff.a, 20), ...kin.slice(0, 20)]], ['genres', top(aff.g, 4)]].filter(x => x[1].length).map(([k, l]) => Taste.songs(`${k}=${l.map(encodeURIComponent).join('%7C')}&sortBy=Random&limit=300`)));
    return Logic.fitting(list, from.flat(), kin, id => Taste.skip(id));
  },
  box(id, all) {
    const list = all.filter(t => t.Type === 'Audio'), box = h('section', {hidden: true}), inside = new Set(list.map(t => t.Id));
    if (list.length < 5) return null;
    this.open = box; // a late answer for another playlist changes nothing here
    const draw = l => {
      this.now = {id, l}; box.hidden = !l.length;
      box.replaceChildren(h('div', {className: 'head'}, h('h2', {}, 'Passt dazu'), pill('Andere vorschlagen', fresh)), h('div', {className: 'tracks'}, ...l.map((t, k) => {
        const add = icon('plus', `„${t.Name}“ zu dieser Playlist hinzufügen`, async () => {
          add.disabled = true;
          if (!await change('POST', `/Playlists/${id}/Items?userId=${S.user}&ids=${t.Id}`, 'Hinzugefügt')) { add.disabled = false; return; }
          if (this.now.id === id) this.now.l = this.now.l.filter(x => x !== t);
          if (box.isConnected) route();
        }), e = trackRow(t, () => Music.start(l, k));
        add.classList.add('add'); e.append(add);
        return e;
      })));
    };
    const fresh = () => this.find(list).then(l => { if (this.open === box) draw(l); }, () => {}), kept = this.now.id === id ? this.now.l.filter(t => !inside.has(t.Id)) : [];
    kept.length ? draw(kept) : fresh();
    return box;
  },
};

/** "Neu von deinen Künstlern": once a week, from Friday on, Deezer is asked about the 30 most played artists, one after another. Only their names go there; the shell fetches, without any sign-in. */
const Fresh = {
  can: () => !!shell && opt('news'),
  async get(path) {
    const r = JSON.parse(await Podcasts.get('https://api.deezer.com/' + path));
    if (r.error || !r.data) throw new Error('deezer'); // errors come as a normal answer, also "too many questions"
    return r.data;
  },
  async load() {
    const user = S.user, old = Taste.read('fresh', {}), week = Logic.friday(Taste.day());
    if (this.busy || old.week === week || Date.now() - (this.tried || 0) < 36e5) return false;
    this.busy = true; this.tried = Date.now();
    try {
      const ids = {}, list = [];
      let bad = 0;
      for (const name of Logic.topArtists(await songs('filters=IsPlayed&sortBy=PlayCount&sortOrder=Descending&limit=500'), 30)) {
        if (S.user !== user || !this.can()) return false;
        try {
          const id = ids[name] = (old.ids || {})[name] ?? (Logic.sameArtist(name, await this.get('search/artist?limit=10&q=' + encodeURIComponent(name))) || {id: 0}).id;
          if (id) list.push(...Logic.releases(name, await this.get(`artist/${id}/albums?limit=1000`), Taste.day()));
        } catch { delete ids[name]; if (++bad > 2) return false; list.push(...(old.list || []).filter(r => r.artist === name)); } // Deezer is away: the old list stays, next try in an hour
        await new Promise(ok => setTimeout(ok, 500));
      }
      if (S.user !== user) return false;
      Taste.write('fresh', {week, ids, list}); this.tried = 0;
      return true;
    } catch { return false; } finally { this.busy = false; }
  },
  async row() {
    const from = Logic.isoDay(Taste.day() - 60), seen = new Set(), l = Taste.read('fresh', {}).list?.filter(r => r.date > from && !seen.has(r.id) && seen.add(r.id)).sort((a, b) => b.date.localeCompare(a.date)) || [];
    if (!l.length) return null;
    const own = await api(`/Items?userId=${S.user}&recursive=true&enableImages=false&enableUserData=false&includeItemTypes=MusicAlbum,Audio&artists=${[...new Set(l.map(r => r.artist))].map(encodeURIComponent).join('%7C')}`).then(r => r.Items, () => []);
    return row('Neu von deinen Künstlern', l.map(r => {
      const mine = Logic.ownAlbum(r, own), what = {album: 'Album', ep: 'EP', single: 'Single'}[r.kind], note = h('small', {}, mine ? 'In deiner Sammlung' : what + ' · ' + new Date(r.date + 'T12:00').toLocaleDateString('de-DE', {day: 'numeric', month: 'long'}));
      const pic = img(r.pic); if (r.pic) pic.referrerPolicy = 'no-referrer';
      return h('button', {className: 'card square', title: r.name, ariaLabel: `${r.name} von ${r.artist}, ` + (mine ? 'in deiner Sammlung' : what + ', Hörprobe'), onclick: () => mine ? open({Id: mine, Type: 'MusicAlbum'}) : Sample.toggle(r, note)}, h('span', {className: 'pic'}, pic), h('b', {}, r.name), h('small', {}, r.artist), note);
    }), 'square');
  },
  /** The place on the music page: what is known at once, the new list when it is there. */
  box() {
    const box = h('div', {hidden: true}), draw = () => this.row().then(r => { if (r) { box.replaceChildren(r); box.hidden = false; } });
    if (this.can()) { draw(); this.load().then(ok => ok && draw()); }
    return box;
  },
};
/** 30 seconds of a new release. The music waits and goes on afterwards, unless something else has started. */
const Sample = {
  a: new Audio(), n: 0,
  async toggle(r, note) {
    const same = this.id === r.id, held = this.wait;
    this.stop(same);
    if (same) return;
    this.wait = held; // from one to the next the music stays still
    const n = ++this.n, text = note.textContent;
    this.id = r.id; this.done = () => { note.textContent = text; }; note.textContent = 'Hörprobe lädt …';
    try {
      const t = (await Fresh.get(`album/${r.id}/tracks?limit=10`)).find(x => x.preview); // asked each time: these addresses run out
      if (n !== this.n) return;
      if (!t) throw new Error('none');
      const sound = await fetch(t.preview, {credentials: 'omit', referrerPolicy: 'no-referrer', signal: AbortSignal.timeout(15000)}).then(x => { if (!x.ok) throw new Error('none'); return x.blob(); });
      if (n !== this.n) return;
      URL.revokeObjectURL(this.a.src); this.a.src = URL.createObjectURL(sound);
      if (!Music.a.paused) { this.wait = true; Music.pause(); }
      this.a.volume = S.volume ?? 1; this.a.onended = this.a.onerror = () => this.stop();
      await this.a.play();
      if (n === this.n) note.textContent = 'Hörprobe läuft';
    } catch { if (n === this.n) { this.stop(); toast('Keine Hörprobe verfügbar.'); } }
  },
  /** `back`: the music that was interrupted goes on. */
  stop(back = true) {
    if (!this.id) return;
    this.n++; this.id = 0; this.a.onended = this.a.onerror = null; this.a.pause(); this.done();
    if (back && this.wait && Music.t && Music.a.paused) Music.toggle();
    this.wait = false;
  },
};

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
  session(more) { return this.s = {w: null, last: null, wish: '', step: 0, used: -1, fresh: false, replied: false, talked: [], n: 0, played: new Set(), started: false, loading: true, next: null, notes: new Map(), ...more}; },
  show(t, pending) { this.text = t; this.at0 = Date.now(); this.pending = !!pending; }, // pending: he is still looking
  play(tracks) {
    if (this.s && this.s.started && Music.t && !Music.t.url) { // turning to other songs: what was played stays behind the "back" key
      Music.list.splice(Music.pos + 1, Infinity, ...tracks); Music.base.push(...tracks);
      return Music.go(Music.pos + 1);
    }
    this.starting = true; try { Music.start(tracks, 0); } finally { this.starting = false; } },

  async start() {
    const s = this.session();
    this.show(this.of('start', 'Einen Moment, ich suche dir etwas zusammen.', 'Gleich geht es los.', 'Moment, ich blättere kurz durch deine Sammlung.'), true);
    const b = await this.choose(s, {hello: DjLogic.hello(Taste.part(), this.of)});
    if (b) b.cue = ['morgen', 'tag', 'abend', 'nacht'][Taste.part()];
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
    this.say(b.line, undefined, null, b.round, b.tracks, b.cue, '', b.lead);
    if (b.notes.length) this.playing(s, b.notes);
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
    const sure = DjLogic.clear(local, text) && !(S.gemini && (local.mood || local.like && !local.kin)) && await this.finds(local); // "wie X" without known relatives, or a mood: Gemini knows the songs, genres are only a guess
    if (a !== this.asking || s !== this.s) return;
    const ask = S.gemini && !(sure && (exact || local.kin || local.said.length)) ? this.askWish(text, s, here, lib) : null;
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
  /** "Wie X": the artists Deezer's listeners put next to X, and those next to them, as far as the library has them. Only the name goes there.
   *  (The server's own "similar" goes by genre: next to Chris Rea it lists every pop singer.) */
  async kin(w, artists) {
    if (!w.like || w.film || w.heard) return;
    for (const a of DjLogic.kin(await this.related(w.like).catch(() => []), artists)) if (!w.artists.includes(a)) { w.artists.push(a); w.kin = w.heard = true; }
    if (!w.kin && w.artists.length === 1 && !S.gemini) { w.like = ''; w.named = true; } // nobody similar known: just X
  },
  async related(name) {
    const all = Taste.read('related', {}), k = DjLogic.fold(name), old = all[k];
    if (old && Date.now() - old.at < 60 * 864e5) return old.l;
    if (!shell) return [];
    const get = async path => JSON.parse(await Promise.race([Podcasts.get('https://api.deezer.com/' + path), new Promise((ok, no) => setTimeout(() => no(new Error('late')), 5000))])).data || [];
    const found = await get('search/artist?limit=5&q=' + encodeURIComponent(name)), x = found.find(a => DjLogic.fold(a.name) === k) || found.find(a => DjLogic.closest(name, [a.name]));
    if (!x) return [];
    const near = await get(`artist/${x.id}/related?limit=50`), far = await Promise.all(near.slice(0, 8).map(a => get(`artist/${a.id}/related?limit=20`).catch(() => [])));
    const l = [near, ...far].map(a => a.map(y => y.name));
    if (l[0].length) Taste.write('related', {...Object.fromEntries(Object.entries(all).sort((a, b) => b[1].at - a[1].at).slice(0, 60)), [k]: {at: Date.now(), l}});
    return l;
  },
  /** Gemini's answer where it leads to something, else what was understood without it, else an honest no. */
  async settle(r, local, text, lib) {
    if (r) {
      if (r.action || r.any || !DjLogic.empty(r.wish) && await this.finds(r.wish)) return r;
      if (!r.music) { r.wish = DjLogic.wish(); return r; }
      if (!DjLogic.has(local)) local.heard = true; // Gemini knew nobody similar here
    }
    const x = {reply: '', action: '', music: false, any: false, none: true, wish: DjLogic.wish()}, asks = !r && DjLogic.asks(text);
    if (!asks && !DjLogic.empty(local) && await this.finds(local)) return {...x, none: false, music: true, wish: local};
    if (!asks && !r && DjLogic.anything(text)) return {...x, none: false, music: true, any: true};
    x.reply = DjLogic.sorry(asks ? DjLogic.wish() : r ? r.wish : local, !!S.gemini, this.of); // Gemini's own sentence promised music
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
    const s = this.session({started: old.started, played: old.played, talked: old.talked, n: old.n, ...this.adopt(old, text, r.wish, true, !!r.reply)});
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
    if (this.skipped) { this.quick++; this.pressed = Date.now(); } // two in one block, not only in a row
    this.skipped = false;
    if (this.quick >= 2 && s.started && !s.loading) return void this.other(true);
    if (!s.started) { if (!this.starting && !this.pending) this.end(); return; } // another song was chosen while it was loading
    if (this.starting) return;
    const id = Music.t.Id, up = Music.list.slice(Music.pos + 1), note = s.notes.get(id);
    if (id !== s.at) { if (s.at && this.speaking) this.hush(); s.at = id; if (note) s.notes.delete(id); } // the words belonged to the song before
    else if (!Music.ended && !(s.next && s.next.id === id)) return this.fill(s, up);
    if (s.next && id === s.next.id && !Music.ended) { const b = s.next; s.next = null; b.used = true; s.title = b.title; this.quick = 0; if (Date.now() - b.made > this.OLD) this.say(DjLogic.note(b.song, null, Taste.day(), this.of), undefined, null, undefined, b.tracks); else this.say(b.line, b.clip, null, b.round, b.tracks, 'weiter', b.sound, b.lead); }
    else {
      if (s.next && !up.some(t => t.Id === s.next.id)) s.next = null; // taken out of the queue or skipped past
      if (note && !Music.ended && !this.pending) { if (Date.now() - note.made > this.OLD) note.text = DjLogic.note(note.song, null, Taste.day(), this.of), note.clip = null; this.say(note.text, note.clip, note, note.round, undefined, 'weiter', note.sound); }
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
    await this.words(s, [b, ...b.notes]);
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
    const s = this.session({started: true, played: old.played, talked: old.talked, n: old.n + 1}), away = new Set((Music.t.Genres || []));
    this.quick = 0; this.hush(); this.show(skipped ? 'Okay, nicht deins. Ich suche etwas anderes.' : this.of('turntext', 'Alles klar, andere Richtung.', 'Gut, etwas anderes.', 'Dann biegen wir ab.'), true);
    this.begin(s, await this.choose(s, {away, hello: DjLogic.lead(skipped ? 'skipped' : 'other', this.of)}));
  },
  stop() { if (this.s && this.s.started) Music.pause(); this.end(); },
  end() { this.s = null; this.asking++; this.hush(); this.show(''); },

  // ---- choosing
  async library() {
    if (this.lib && this.lib.user === S.user && Date.now() - this.lib.at < 36e5) return this.lib.l; // the app may run for days, new artists come in meanwhile
    const [g, a] = await Promise.all([api(`/MusicGenres?userId=${S.user}&recursive=true`), api(`/Artists?userId=${S.user}&enableImages=false&limit=8000`)]); // no musicScope: most artists have songs only for the playlists
    const l = [g.Items.map(x => x.Name), a.Items.map(x => x.Name)];
    this.lib = {user: S.user, at: Date.now(), l, ids: new Map(a.Items.map(x => [x.Name, x.Id]))};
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
    return {id: tracks[0].Id, round, made, tracks, song: songs[0], title: DjLogic.title(kind, songs, part), line: DjLogic.speakable(lead + DjLogic.announce(kind, songs, part, day, this.of)),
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
      const x = found && s.fresh && (s.w.named && pool.find(t => DjLogic.names(s.wish, t.Name)) || DjLogic.has(s.w) && pool.find(t => DjLogic.fold(Logic.artistOf(t)) === DjLogic.fold(s.w.artists[0]))); // the song that was named, or X himself, opens
      if (x) got = [x, ...got.filter(t => t !== x)];
      if (got.length < 4 && !found) { // fill up (a wish block stays pure, also when short)
        const have = new Set(got.map(t => t.Id));
        let more = unheard([...await Taste.liked(), ...await Taste.songs('sortBy=Random&limit=100')]).filter(t => !have.has(t.Id));
        if (!more.length && !got.length) { s.played.clear(); more = unheard(await Taste.songs('sortBy=Random&limit=100')); } // a small library, all played
        got = [...got, ...Logic.pick(more, weigh, size - got.length, 2)];
      }
      if (!got.length) return null;
      got.forEach(t => s.played.add(t.Id));
      const cue = s.fresh && found && s.w && DjLogic.steps(s.w).indexOf(s.step) === 0 ? 'wunsch' : 'weiter'; // the occasion, for a fixed sentence of the own voice
      s.fresh = false; s.n++;
      return {cue, ...this.block(s, found ? DjLogic.WISH : themed ? theme : DjLogic.MIXED, got, lead), lead: DjLogic.speakable(lead.slice(hello.length))};
    } catch (e) { console.warn('DJ', e.message); return null; }
  },

  // ---- Gemini (optional): what was said, genres and artists, the songs with rough numbers; never an address, a user name or an id
  async askWish(text, s, here, [genres, artists]) {
    try {
      const liked = await Taste.liked().then(l => l.map(DjLogic.song), () => []), o = G.object({art: {type: 'STRING', enum: ['musik', 'frage', 'plauderei', 'steuerung']}, aktion: G.string, antwort: G.string, vorbild: G.string, vorbild_ist_kuenstler: G.boolean, nur_diese: G.boolean, lieblinge: G.boolean,
        kuenstler: G.array(G.string), aehnliche: G.array(G.string), genres: G.array(G.string), ohne: G.array(G.string), von: G.integer, bis: G.integer});
      o.required = ['art', 'antwort'];
      return DjLogic.answer(await askGemini(DjLogic.question(text, s.talked, here, Taste.part(), Taste.day(), DjLogic.ranked(genres, liked, false, 80), DjLogic.ranked(artists, liked, true, 250)), o, {quick: true, timeout: 12000, most: 2, next: 5000, may: () => this.may()}), genres, artists);
    } catch { return null; }
  },
  /** Whether one more request may go to Gemini (DjLogic.asked), and counts it. */
  may(most) { const l = DjLogic.asked(Taste.read('dj-asks', []), Date.now(), most); if (l) { Taste.write('dj-asks', l); Taste.write('dj-asked', Taste.read('dj-asked', 0) + 1); } return !!l; }, // dj-asked: the service counts them too
  /** The stories the user's own service knows take the place of the library's sentences; the first song's comes after the announcement of its block. */
  async words(s, l, missing, ask) {
    if (s !== this.s) return;
    l = l.filter(x => !x.tracks || opt('djTells') === 0);
    if (!l.length) return;
    const told = await Stories.get(l.map(x => x.song), () => s === this.s && !this.hurried(), missing, ask);
    for (const x of l) {
      const t = told[x.song.id] && DjLogic.speakable(told[x.song.id]);
      if (!t || x.used || x.tracks && x.line.length + t.length >= 480) continue;
      x.sound = told[x.song.id]; // the own voice says only the story, which the service has spoken ahead
      if (!x.tracks) x.text = DjLogic.framed(t, x.song, Taste.day(), this.of);
      else x.line += ' ' + t; // more has no room on a phone
    }
  },
  /** The block that plays: words and sound of what is there at once; stories written meanwhile replace those of songs still to come. Only with the own
   *  voice: another request to Gemini for the sound is not worth it, the next time they are there. */
  async playing(s, l) {
    const missing = [];
    await this.words(s, l, missing, false);
    await this.sound(s, l);
    if (!missing.length || !Stories.free()) return;
    const on = () => s === this.s && !this.hurried(), told = await Stories.get(l.filter(x => missing.includes(x.song.id)).map(x => x.song), on);
    for (const x of l) {
      const t = told[x.song.id] && DjLogic.speakable(told[x.song.id]);
      if (!t || x.used || s !== this.s || x.text.includes(t)) continue;
      const text = DjLogic.framed(t, x.song, Taste.day(), this.of), clip = x.round.by === 3 ? await Voice.song(DjLogic.intro(x.song), told[x.song.id], t, true, true, () => this.coming(s, x)) : null;
      if (!x.used && (clip || S.djSilent)) { x.text = text; x.clip = clip; x.sound = told[x.song.id]; }
    }
  },
  /** The sound of what waits: by the user's own service, else by Gemini, all in one request; it is spoken when its song starts. */
  async sound(s, l) {
    if (s !== this.s || S.djSilent || !DUCKS) return;
    l = l.filter(x => !x.used);
    if (!l.length) return;
    const round = l[0].round;
    if (round.by === 3 || !round.by && await Voice.offered()) {
      round.by = 3; // nobody else speaks beside it, what it has not spoken in time gets a fixed sentence of its own (say)
      for (const x of l) {
        const on = () => this.coming(s, x), make = wait => Voice.song(DjLogic.intro(x.song, x.lead), x.sound || '', DjLogic.speakable(x.sound || ''), wait, wait, on);
        x.clip = await make(false);
        if (!x.clip) make(true).then(c => { if (on()) x.clip = c; });
      }
    }
    if (!S.gemini || round.by > 1 || s !== this.s || this.hurried()) return;
    const clips = await Voice.make(l.map(x => x.line || x.text), false, () => s === this.s);
    l.forEach((x, i) => { x.clip = clips[i]; });
  },
  /** Whether this is still going to be said: not said yet, and its block neither pushed away nor replaced. */
  coming: (s, x) => s === Dj.s && !x.used && (x.tracks ? s.next === x : s.notes.get(x.song.id) === x),
  /** While somebody presses on, no request for a voice goes to Gemini. */
  hurried() { return Date.now() - (this.pressed || 0) < 20000; },
  /** One sentence at once, for a song that plays already. */
  async now(text, tracks, round, wanted) {
    return !S.gemini || round.by > 1 || this.hurried() ? null : (await Voice.make([text], true, wanted))[0];
  },

  // ---- voice: the own service's or Gemini's with the user's key (dj.js), else a German voice of the device itself (online voices would send the text away)
  voice: () => DUCKS && speech && speech.getVoices().find(v => v.localService && /^de/i.test(v.lang)),
  /** `clip`: made ahead, null = there is none; undefined = still to be made. `note`: a word to a song, which is not talked into later. */
  async say(text, clip, note, round = {by: 0}, tracks, cue = note || tracks ? 'weiter' : '', story = '', lead = '') {
    if (note) note.used = true;
    this.hush();
    this.lateRun = null;
    const about = note ? note.song : tracks ? DjLogic.song(tracks[0]) : null;
    if (S.djSilent || Music.a.muted || sleep.back) { this.show(text); return this.unspoken(text); }
    // the voice may be slow: its sentence is shown meanwhile, after 13 s the device's voice has to do (TOO_LATE_MS in Dj.java)
    const n = this.said, song = Music.t && Music.t.Id;
    let late = false;
    const mine = DUCKS && (round.by === 3 || !round.by && await Voice.offered());
    if (n !== this.said) return;
    this.show(clip && clip.said || (mine && about ? DjLogic.intro(about, lead) : text)); // with the own voice the screen shows what is heard; an answer has no song and stays as it is
    if (!clip && mine) { // the same voice says something it has ready, and the rest as soon as it can
      round.by = 3;
      this.late(about, text, story, song, lead);
      const f = n === this.said && Voice.fixed(cue, this.of);
      if (f) clip = await Voice.own(f, false, () => n === this.said);
      if (!clip) return;
      if (about && !lead && n === this.said) this.show(f); // the answer to a wish stays to be read, it is said next
    } else if (!clip && !note && round.by !== 2 && DUCKS) clip = await Promise.race([this.now(text, tracks, round, () => !late && n === this.said), new Promise(ok => setTimeout(() => { late = true; ok(null); }, 13000))]);
    if (n !== this.said) return; // something newer is being said, or nothing any more
    if (song !== (Music.t && Music.t.Id)) return this.unspoken(text); // its song is over
    if (clip) {
      round.by = round.by || 1;
      this.duck(clip.ms + 3000);
      return Voice.play(clip, () => { if (n === this.said) this.loud(); });
    }
    const v = round.by === 1 || round.by === 3 ? null : this.voice();
    if (!v) { const why = Voice.why(); this.unspoken(text); if (why) toast(why); return; }
    round.by = 2;
    const u = this.utter = new SpeechSynthesisUtterance(text);
    u.voice = v; u.lang = v.lang; this.at = 0;
    u.onboundary = e => { this.at = (e.charIndex + e.charLength || e.charIndex) / text.length; };
    u.onend = u.onerror = e => { if (e && e.error) console.warn('DJ voice', e.error); if (n === this.said) this.loud(); }; // a cancelled sentence must not turn the music up under a newer one
    this.duck(5000 + text.length * 120);
    speech.speak(u);
  },
  /** The voice was not ready when the song began: it speaks as soon as it is, while the song still has some time to go. */
  async late(about, text, story, song, lead) {
    const run = this.lateRun = {}, on = () => run === this.lateRun && !!this.s && !!Music.t && Music.t.Id === song;
    const clip = about ? await Voice.song(DjLogic.intro(about, lead), story, DjLogic.speakable(story), true, false, on) : await Voice.own(text, true, on);
    for (let i = 0; i < 20 && on() && this.speaking; i++) await new Promise(ok => setTimeout(ok, 1000)); // after what is being said
    if (!clip || !on() || this.speaking || Music.a.paused || Music.a.muted || S.djSilent || (Music.a.duration - Music.a.currentTime) * 1000 < clip.ms + 12000) return;
    if (clip.said) this.show(clip.said);
    const n = ++this.said;
    this.duck(clip.ms + 3000);
    Voice.play(clip, () => { if (n === this.said) this.loud(); });
  },
  /** Without a voice the sentence is only shown; a short note when the DJ's page is not there. */
  unspoken(text) { if (location.hash !== '#/dj') toast(text); },
  /** Music down while he talks. The timer makes sure it comes up again, also when a voice never reports back. */
  duck(most) { this.speaking = true; this.watch = setTimeout(() => this.loud(), most); this.fade(.16); },
  loud() { clearTimeout(this.watch); this.speaking = false; this.fade(1); },
  /** Down in 0.4 s, up in 0.8 s (AudioPlayer.setSpeech). */
  fade(to) {
    clearInterval(this.ramp);
    if (Music.duck !== to) this.ramp = setInterval(() => { const d = Music.duck; Music.duck = d > to ? Math.max(to, d - .07) : Math.min(to, d + .035); Music.level(); if (Music.duck === to) clearInterval(this.ramp); }, 33);
  },
  hush() { this.said++; Voice.stop(); if (this.utter) { this.utter = null; speech.cancel(); } this.loud(); },
  /** How much of the sentence is spoken, 0..1. */
  part() { return !this.speaking ? 1 : this.utter ? this.at : Voice.part(); },

  open() { Music.open(false); if (!this.s) this.start(); location.hash = '#/dj'; },
};
