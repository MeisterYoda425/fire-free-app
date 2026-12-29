'use strict';
// Podcasts, like the phone (Podcasts.java): iTunes search, RSS feeds, subscriptions and positions kept on this device only.
// Feeds allow no web page to read them, so the Windows shell fetches them. Only the podcast hosts are asked; nothing about Jellyfin goes there.
const Podcasts = {
  waiting: new Map(), cache: new Map(), n: 0,
  get data() { return S.pod = S.pod || {subs: [], pos: {}, done: {}, rate: 1}; },

  /** Text behind an address, through the shell. */
  get(url) {
    return new Promise((ok, no) => {
      const id = String(++this.n), late = setTimeout(() => { this.waiting.delete(id); no(new Error('timeout')); }, 40000);
      this.waiting.set(id, (good, text) => { clearTimeout(late); this.waiting.delete(id); good ? ok(text) : no(new Error('fetch')); });
      shell.postMessage(`get\n${id}\n${url}`);
    });
  },
  got(m) {
    const a = m.indexOf('\n'), b = m.indexOf('\n', a + 1), f = this.waiting.get(m.slice(0, a));
    if (f) f(m.slice(a + 1, b) === 'ok', m.slice(b + 1));
  },

  async search(term) {
    const r = JSON.parse(await this.get('https://itunes.apple.com/search?media=podcast&country=DE&limit=25&term=' + encodeURIComponent(term))).results || [];
    return r.map(o => ({f: Logic.webUrl(o.feedUrl), t: String(o.collectionName || o.trackName || ''), a: String(o.artistName || ''), i: Logic.webUrl(o.artworkUrl600 || o.artworkUrl100)})).filter(s => s.f);
  },
  async feed(url) {
    if (!this.cache.has(url) || Date.now() - this.cache.get(url).at > 36e5) { const f = Logic.feed(await this.get(url)); if (!f.episodes.length) throw new Error('empty'); this.cache.set(url, Object.assign(f, {at: Date.now()})); }
    return this.cache.get(url);
  },

  isSub(f) { return this.data.subs.some(s => s.f === f); },
  toggle(show) {
    const was = this.isSub(show.f);
    this.data.subs = was ? this.data.subs.filter(s => s.f !== show.f) : [show, ...this.data.subs];
    save();
    return !was;
  },
  mark(key, on) { const d = this.data; if (on) { d.done[key] = 1; delete d.pos[key]; } else delete d.done[key]; save(); },

  play(show, e) {
    const at = Logic.resumeAt(this.data.pos[e.key], e.sec, this.data.done[e.key]);
    if (this.data.done[e.key]) this.mark(e.key, false);
    Music.start([{Id: 'pod:' + e.key, Type: 'Podcast', key: e.key, url: e.url, image: show.i, Name: e.title, Artists: [show.t], RunTimeTicks: e.sec * TICKS}], 0);
    if (at) Music.a.currentTime = at;
  },
  /** While it plays: keeps the place, and marks the episode when it is (nearly) over. */
  keep(t, a, now) {
    const at = a.currentTime, d = isFinite(a.duration) && a.duration || t.RunTimeTicks / TICKS, p = this.data.pos;
    if (at < 1 || this.data.done[t.key]) return;
    if (Logic.finished(at, d)) return this.mark(t.key, true);
    if (now || !(Math.abs((p[t.key] || 0) - at) < 5)) { p[t.key] = Math.floor(at); save(); }
  },

  // ---- pages
  open: s => { location.hash = '#/pod/' + [s.f, s.t, s.a, s.i].map(encodeURIComponent).join('/'); },
  tiles(list) { return h('div', {className: 'grid square'}, ...list.map(s => h('button', {className: 'card square', onclick: () => this.open(s)}, h('span', {className: 'pic'}, img(s.i)), h('b', {}, s.t), h('small', {}, s.a)))); },
  /** The tab "Podcasts" in the music. */
  tab() {
    const out = h('div'), box = h('input', {type: 'search', className: 'field', placeholder: 'Podcast suchen oder Feed-Adresse einfügen', ariaLabel: 'Podcast suchen', value: this.term || ''});
    let n = 0;
    const own = () => this.data.subs.length ? this.tiles(this.data.subs) : h('p', {className: 'mute'}, 'Noch nichts abonniert. Suche oben nach einem Podcast.');
    const run = async () => {
      const q = this.term = box.value.trim(), g = ++n;
      if (!q) return out.replaceChildren(own());
      if (/^https?:\/\//i.test(q)) return Logic.webUrl(q) ? this.open({f: Logic.webUrl(q), t: '', a: '', i: ''}) : out.replaceChildren(h('p', {className: 'mute'}, 'Diese Adresse geht nicht.'));
      out.replaceChildren(h('p', {className: 'mute'}, 'Sucht …'));
      const l = await this.search(q).catch(() => null);
      if (g === n) out.replaceChildren(l && l.length ? this.tiles(l) : h('p', {className: 'mute'}, l ? 'Nichts gefunden.' : 'Keine Verbindung.'));
    };
    box.onkeydown = e => { if (e.key === 'Enter') run(); };
    box.oninput = () => { if (!box.value) run(); };
    run();
    return [box, out];
  },
  async page(f, t, a, i) {
    if (!shell || !Logic.webUrl(f)) return [h('p', {className: 'mute'}, 'Diese Adresse geht nicht.')];
    const feed = await this.feed(f).catch(() => null);
    if (!feed) return [h('div', {className: 'empty'}, h('h2', {}, 'Dieser Podcast antwortet nicht'), pill('Erneut versuchen', route, true))];
    const show = {f, t: t || feed.title, a, i: Logic.webUrl(i) || feed.image}, data = this.data, rows = h('div');
    const sub = pill(this.isSub(f) ? 'Abonniert' : 'Abonnieren', () => { sub.lastChild.textContent = this.toggle(show) ? 'Abonniert' : 'Abonnieren'; sub.classList.toggle('on', !this.isSub(f)); }, !this.isSub(f));
    const draw = () => rows.replaceChildren(...feed.episodes.map(e => {
      const pos = data.pos[e.key] || 0, done = data.done[e.key], fresh = !done && !pos && e.date && Date.now() - e.date <= 14 * 864e5;
      const mark = icon('check', done ? 'Als ungehört markieren' : 'Als gehört markieren', () => { this.mark(e.key, !done); draw(); });
      mark.classList.toggle('on', !!done);
      return h('div', {className: 'track pod'}, h('button', {className: 'hit', onclick: () => this.play(show, e)}, h('span', {className: 'tt'}, h('b', {}, e.title),
        h('small', {}, [fresh && 'Neu', e.date && new Date(e.date).toLocaleDateString('de-DE'), e.sec && length(Math.max(1, Math.round(e.sec / 60))), done ? 'Gehört' : pos && e.sec > pos && 'noch ' + length(Math.max(1, Math.round((e.sec - pos) / 60)))].filter(Boolean).join(' · ')),
        e.desc && h('p', {}, e.desc), !done && pos > 0 && e.sec > 0 && h('span', {className: 'prog'}, bar(Math.min(100, 100 * pos / e.sec))))), mark);
    }));
    draw();
    return [h('section', {className: 'album'}, img(show.i), h('div', {}, h('h1', {}, show.t), show.a && h('p', {}, show.a), h('p', {className: 'mute'}, feed.episodes.length + (feed.episodes.length === 1 ? ' Folge' : ' Folgen')), h('div', {className: 'head'}, sub))), rows];
  },
};
