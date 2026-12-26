'use strict';
// The server's own service (server/appapi.py): karaoke and the listening history. Whatever it cannot answer stays hidden.
const Ext = {
  get base() { return Logic.apiBase(S.server, (S.ext || {})[S.server]); },
  /** The sign-in goes to this one address only, and only after it showed itself to be the service; redirects are refused. A 401 here signs nobody out. */
  async ask(path, {method = 'GET', wait = 8000, body} = {}) {
    const base = this.base;
    if (!S.token || !base || !await this.there()) throw new Error('aus');
    const r = await fetch(base + path, {method, redirect: 'error', headers: {Authorization: auth(), ...(body && {'Content-Type': 'application/json'})}, body: body && JSON.stringify(body), signal: AbortSignal.timeout(wait)});
    if (!r.ok) throw Object.assign(new Error('HTTP ' + r.status), {status: r.status, text: ((await r.json().catch(() => 0)) || {}).text});
    return r;
  },
  json(path, o) { return this.ask(path, o).then(r => r.json()); },
  seen: {},
  /** Asked without any sign-in. A yes holds ten minutes, a no one minute. */
  there() {
    const base = this.base, old = this.seen[base];
    if (old && Date.now() < old.until) return old.answer;
    const e = this.seen[base] = {until: Date.now() + 60000};
    return e.answer = fetch(base + '/api/da', {redirect: 'error', credentials: 'omit', signal: AbortSignal.timeout(4000)})
      .then(async r => Logic.ourService(r.status, await r.json())).catch(() => false)
      .then(ok => { e.until = Date.now() + (ok ? 600000 : 60000); return ok; });
  },
  settings() {
    enter('Zusatzdienst', {note: 'Karaoke, Hörverlauf, „Platz schaffen“ und der Bibliotheks-Check kommen von einem Dienst neben Jellyfin. Leer: Port 8095 auf demselben Rechner, bei https der Pfad /firefree auf derselben Adresse. Deine Anmeldung geht an die Adresse, die hier steht; mit http:// davor auch unverschlüsselt.', value: (S.ext || {})[S.server] || '', hint: this.base, max: 200, empty: true,
      check: t => !t || Logic.apiBase(S.server, t) ? '' : 'Das ist keine Adresse.'}, t => { S.ext = {...S.ext, [S.server]: t || undefined}; save(); this.seen = {}; route(); });
  },
};

// ------------------------------------------------------------------ karaoke: the track without the voice plays along with the song, the slider mixes the two
const Karaoke = {
  a: new Audio(), mix: 0, on: false, of: null, st: null, run: 0, // mix: share of the voice. run: a newer song makes older answers void
  /** For the big view: asks once per song whether there is karaoke for it. */
  look(t) {
    if (this.of === t.Id) return;
    this.off(); this.of = t.Id; this.st = null; this.wanted = false; this.fails = 0;
    this.get(t, 'GET');
  },
  async get(t, method) {
    const run = this.run;
    const st = await Ext.json('/api/karaoke/' + t.Id, {method}).catch(() => null);
    if (run !== this.run || Music.t !== t) return;
    clearTimeout(this.poll);
    if (!st) { // one failed question changes nothing: the last state stays, a few more tries
      if (method === 'GET' && this.st && ++this.fails <= 5) this.poll = setTimeout(() => this.get(t, 'GET'), 3000 * this.fails);
      else if (this.wanted) { this.wanted = false; toast('Karaoke antwortet gerade nicht.'); }
      return;
    }
    this.fails = 0;
    this.st = st;
    if (st.status === 'fehlt' && method === 'GET') this.wanted = false; // the server forgot the order
    if (st && st.status === 'fehler' && this.wanted) { this.wanted = false; toast(st.text || 'Karaoke hat nicht geklappt.'); }
    if (st && /^(wartet|läuft)$/.test(st.status)) this.poll = setTimeout(() => this.get(t, 'GET'), 3000);
    if (st && st.status === 'fertig' && this.wanted) this.load(t);
    Music.drawNow();
  },
  press() {
    const t = Music.t, st = this.st;
    if (this.on) { this.off(); this.of = t.Id; this.st = st; return Music.drawNow(); }
    if (this.wanted) return toast(st.grund || (st.platz ? 'Platz ' + st.platz + ' in der Warteschlange' : 'Wird gerade vorbereitet …'));
    this.wanted = true; this.fails = 0;
    if (st.status === 'fertig') return this.load(t);
    clearTimeout(this.poll);
    if (/^(wartet|läuft)$/.test(st.status)) return this.get(t, 'GET');
    toast('Die Spur ohne Stimme wird erzeugt. Das dauert etwas.'); this.get(t, 'POST');
  },
  /** An audio element cannot send the sign-in, so the file comes by fetch. */
  async load(t) {
    const run = this.run;
    toast('Karaoke wird geladen …');
    try {
      const blob = await (await Ext.ask(`/api/karaoke/${t.Id}.m4a`, {wait: 120000})).blob();
      if (run !== this.run || Music.t !== t) return;
      const a = this.a;
      this.url = URL.createObjectURL(blob);
      a.oncanplay = () => {
        a.oncanplay = null; a.track = t; this.on = true; this.wanted = false; a.currentTime = Music.a.currentTime; Music.level();
        this.tick = setInterval(() => this.step(), 100); this.step(); Music.drawNow();
      };
      a.onerror = () => { this.off(); toast('Karaoke lässt sich nicht abspielen.'); Music.drawNow(); };
      a.src = this.url;
    } catch { if (run === this.run) { this.wanted = false; toast('Karaoke ließ sich nicht laden.'); } }
  },
  step() {
    const m = Music.a, a = this.a;
    if (!Music.t || Music.t.Id !== a.track.Id) return this.off();
    a.muted = m.muted;
    if (m.paused || m.seeking) return a.pause();
    const f = Logic.follow(m.currentTime, a.currentTime);
    // shortcut: two players can be a few milliseconds apart (slight echo between the ends of the slider); decode both into buffers if that bothers
    if (f.seek != null) a.currentTime = f.seek;
    a.playbackRate = m.playbackRate * f.rate;
    if (a.paused && m.currentTime < a.duration - .3) a.play().catch(() => {});
  },
  /** Back to the song alone; also forgets what was asked. */
  off() {
    this.run++; clearTimeout(this.poll); clearInterval(this.tick); this.on = false; this.wanted = false; this.of = null;
    const a = this.a; a.oncanplay = a.onerror = null; a.track = null;
    if (this.url) { a.pause(); a.removeAttribute('src'); a.load(); URL.revokeObjectURL(this.url); this.url = null; }
    Music.level();
  },
  /** The button in the lyrics view; nothing without text or service. */
  button() { return this.st && this.of === Music.t.Id && pill(Logic.karaokeLabel(this.st), () => this.press(), this.on); },
  slider() {
    if (!this.on) return null;
    const s = h('input', {type: 'range', min: 0, max: 1, step: .05, value: this.mix, ariaLabel: 'Stimme: links ohne, rechts original', oninput: () => { this.mix = +s.value; fillBar(s); Music.level(); }});
    fillBar(s);
    return h('div', {className: 'voice'}, h('small', {}, 'ohne Stimme'), s, h('small', {}, 'Original'));
  },
};

// ------------------------------------------------------------------ listening history (only what the server writes for this account)
const Past = {
  get: q => Ext.json('/api/verlauf/' + q).then(r => r.aktiv ? r : null).catch(() => null),
  today: () => new Date().toLocaleDateString('sv-SE').slice(0, 7),
  time: s => s < 5400 ? Math.round(s / 60) + ' Minuten' : Math.round(s / 3600) + ' Stunden',
  row(x) {
    const run = async () => {
      if (x.art !== 'Audio' && x.art !== 'AudioBook') return open({Id: x.id});
      const i = await api(`/Items/${x.id}?userId=${S.user}`).catch(() => null);
      i ? Music.start([i], 0) : toast('Das Lied gibt es nicht mehr.');
    };
    return h('li', {}, h('button', {className: 'track hit', onclick: run}, h('span', {className: 'tt'}, h('b', {}, x.name), h('small', {}, [x.kuenstler, this.time(x.sekunden)].filter(Boolean).join(' · ')))));
  },
  /** The tiles on the music page: they appear only when there is something to show. */
  strip() {
    const box = h('div');
    (async () => {
      const [month, ago] = await Promise.all([this.get('monat?monat=' + this.today()), this.get('heute-vor-einem-jahr')]), tiles = [];
      const last = month && !month.titel.length && await this.get('monat?monat=' + Logic.monthShift(this.today(), -1)), m = last || month;
      if (ago && ago.titel.length) tiles.push(tile('Heute vor einem Jahr', ago.titel[0].name, ['#7A3BD6', '#C0266B'], () => { location.hash = '#/history/ago'; }));
      if (m && m.titel.length) tiles.push(tile('Monatsrückblick', this.name(m.monat), ['#1E6BD0', '#1E8C6E'], () => { location.hash = '#/history/' + m.monat; }));
      const s = strip('Dein Verlauf', tiles);
      if (s) box.append(s);
    })();
    return box;
  },
  name: month => new Date(month + '-15').toLocaleDateString('de-DE', {month: 'long', year: 'numeric'}),
  async page(which) {
    const list = l => h('ol', {className: 'top'}, ...l.map(x => this.row(x)));
    const nothing = [h('div', {className: 'empty'}, h('h2', {}, 'Dafür gibt es keinen Verlauf'))];
    if (which === 'ago') {
      const r = await this.get('heute-vor-einem-jahr');
      return r && r.titel.length ? [h('div', {className: 'head'}, h('h1', {}, 'Heute vor einem Jahr'), h('small', {}, new Date(r.datum + 'T12:00').toLocaleDateString('de-DE'))), list(r.titel)] : nothing;
    }
    const month = /^\d{4}-\d\d$/.test(which) ? which : this.today(), r = await this.get('monat?monat=' + month);
    if (!r) return nothing;
    const go = by => { location.hash = '#/history/' + Logic.monthShift(month, by); };
    const sum = (...kinds) => kinds.reduce((n, k) => n + ((r.arten[k] || {}).sekunden || 0), 0), big = (n, t) => h('div', {}, h('b', {}, n), h('small', {}, t));
    return [h('div', {className: 'head'}, h('h1', {}, this.name(month)), pill('Monat davor', () => go(-1)), month < this.today() && pill('Monat danach', () => go(1))),
      r.titel.length ? h('div', {className: 'big'}, big(this.time(sum('Audio')), 'Musik'), big(this.time(sum('Movie', 'Episode', 'MusicVideo')), 'Filme und Serien'), big(Object.keys(r.tage).length, 'Tage dabei')) : h('p', {className: 'mute'}, 'In diesem Monat wurde nichts aufgezeichnet.'),
      h('div', {className: 'columns'}, r.titel.length > 0 && h('section', {}, h('h2', {}, 'Am längsten'), list(r.titel)),
        r.kuenstler.length > 0 && h('section', {}, h('h2', {}, 'Künstler'), h('ol', {className: 'top'}, ...r.kuenstler.map(k => h('li', {}, h('div', {className: 'track'}, h('span', {className: 'tt'}, h('b', {}, k.name), h('small', {}, this.time(k.sekunden))))))))) ];
  },
};
