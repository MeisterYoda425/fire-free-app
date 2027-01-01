'use strict';
// ------------------------------------------------------------------ "Zuhause" as a page of its own: scenes, lamps, heating, the house and its cameras (what it knows and the messages: extras.js)
const SVGNS = 'http://www.w3.org/2000/svg';
const sv = (tag, at, ...kids) => { const e = document.createElementNS(SVGNS, tag); for (const [k, v] of Object.entries(at)) if (v != null) e.setAttribute(k, v); e.append(...kids.filter(Boolean)); return e; };
/** Lines on a field of 24 x 24, the same signs as on the television. */
const SIGNS = {
  garage: 'M3 21V9l9-6 9 6v12M7 21v-9h10v9M7 16.500h10', fenster: 'M4 3h16v18H4zM12 3v18M4 12h16', schloss: 'M5 11h14v10H5zM8 11V7l1.200-2.800L12 3l2.800 1.200L16 7v4',
  schild: 'M12 3l8 3v6l-2.500 5.500L12 21l-5.500-3.500L4 12V6z', tropfen: 'M12 3l4.500 6 1.500 5-1.800 4.600-4.200 1.900-4.200-1.900L6 14l1.500-5z', thermometer: 'M10 14V5l2-2 2 2v9M8.500 17.500a3.500 3.500 0 1 0 7 0a3.500 3.500 0 1 0-7 0',
  blitz: 'M13 3L5 14h7l-1 7 8-11h-7z', stecker: 'M9 3v5M15 3v5M6 8h12v4l-2.500 4h-7L6 12zM12 16v5', rollladen: 'M3 3h18M5 3v18M19 3v18M5 8h14M5 13h14', klingel: 'M6 17v-7l2-4.400L12 4l4 1.600L18 10v7M4 17h16M10.500 20.500h3',
  kamera: 'M3 7h12v10H3zM15 11l6-3v8l-6-3', warnung: 'M12 4l10 16H2zM12 10v4.500M12 17v.4', mond: 'M20 14.500l-4.500.7-4.300-2.200L9 8.600 9.600 4l-4 3.200L4 11.800l1.600 5 4.200 3 5-.2 3.800-2.400z', punkt: 'M9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0',
};
const sign = name => sv('svg', {viewBox: '0 0 24 24', 'aria-hidden': 'true', class: 'sign'}, sv('path', {d: SIGNS[name]}));

/** Video of a camera: the list goes on for ever, always the newest parts are played. */
class LiveHls extends Hls {
  async open(url) {
    const master = Logic.m3u8(await this.get(url, 'text'), url);
    this.list = master.url; this.done = new Set(); this.fresh = true; this.asked = 0; this.news = Date.now();
    if (!canMse(master.codecs)) throw new Error('Format');
    await this.begin(master.codecs, {segs: [], init: '', duration: Infinity}, 0);
  }
  seek() {} // nothing to go back to
  /** As Ext.ask: the sign-in goes to our own service only, and no picture stays on the disk. */
  async get(url, kind) {
    if (!url.startsWith(Ext.base + '/api/zuhause/live/')) throw new Error('Fremde Adresse');
    for (let n = 0; ; n++) try {
      const r = await fetch(url, {headers: {Authorization: auth()}, redirect: 'error', cache: 'no-store', signal: this.stop.signal});
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return await r[kind]();
    } catch (e) { if (this.stop.signal.aborted || n >= 4) throw e; await new Promise(ok => setTimeout(ok, 500 * 2 ** n)); }
  }
  async fill() {
    if (this.busy || this.stop.signal.aborted || Date.now() - this.asked < 1000) return;
    this.busy = true; this.asked = Date.now();
    try {
      const l = Logic.m3u8(await this.get(this.list, 'text'), this.list);
      if (this.fresh && l.init && l.segs.length) { const init = await this.get(l.init, 'arrayBuffer'); await this.write(() => this.sb.appendBuffer(init)); l.segs.slice(0, -2).forEach(s => this.done.add(s.url)); this.fresh = false; }
      for (const s of this.fresh ? [] : l.segs) {
        if (this.done.has(s.url)) continue;
        const data = await this.get(s.url, 'arrayBuffer');
        await this.write(() => this.sb.appendBuffer(data));
        this.done.add(s.url); this.news = Date.now();
      }
      if (Date.now() - this.news > 20000) throw new Error('Die Kamera sendet nichts mehr');
      const b = this.v.buffered, n = b.length, t = this.v.currentTime;
      if (n && (ahead(this.v) < 0 || b.end(n - 1) - t > 15)) this.v.currentTime = Math.max(b.start(n - 1), b.end(n - 1) - 4);
      if (n && b.start(0) < t - 60) await this.write(() => this.sb.remove(0, t - 30));
    } catch (e) { if (!this.stop.signal.aborted) { this.close(); this.onError(e); } } finally { this.busy = false; }
  }
}

const COLORS = [['#FF5A4A', 'Rot'], ['#FF9A3C', 'Orange'], ['#FFD08A', 'Warmweiß'], ['#5FD38A', 'Grün'], ['#3FC7D6', 'Türkis'], ['#3FA7FF', 'Blau'], ['#7A5CFF', 'Violett'], ['#E65CC8', 'Pink']];
Object.assign(House, {
  draws: new Set(), orders: new Map(), shots: new Map(),
  /** A page of its own; over a film a panel, the film goes on. */
  open() {
    if (!Video.v) { location.hash = '#/zuhause'; return; }
    const d = panel('Zuhause', this.board()); d.classList.add('over'); d.focus();
  },
  /** Draws again wherever something of the house is shown. */
  changed() { for (const f of [...this.draws]) f(); },
  show(box, draw) {
    let was = false;
    const f = () => { if (box.isConnected) was = true; else if (was) { this.draws.delete(f); return; } draw(); };
    this.draws.add(f); f();
  },
  awake() { return !document.hidden && !this.gone; },

  // ---- orders: shown at once; one after the other for each device
  VERBS: {an: 'einschalten', aus: 'ausschalten', umschalten: 'umschalten', auf: 'öffnen', zu: 'schließen', stopp: 'anhalten', abschliessen: 'abschließen', starten: 'starten'},
  /** `late`: waits whether the finger goes on. */
  order(d, aktion, wert, late = 0) {
    const go = () => {
      const o = this.orders.get(d.id) || {q: []}, last = o.q[o.q.length - 1], now = this.list.find(x => x.id === d.id);
      this.orders.set(d.id, o); this.given++;
      if (last && last[0] === aktion) last[1] = wert; else o.q.push([aktion, wert]);
      if (now) Object.assign(now, Logic.homeDone(now, aktion, wert));
      this.changed();
      clearTimeout(o.t); o.t = setTimeout(() => { o.t = 0; this.send(d.id, o); }, late);
    };
    if (!d.heikel) return go();
    const verb = this.VERBS[aktion] || 'ändern', is = d.art && Logic.houseState(d);
    ask(`${d.name} wirklich ${verb}?`, is ? 'Gerade: ' + is : 'Dabei schaltet auch ein Tor, eine Tür oder ein Schloss.', 'Ja, ' + verb, go);
  },
  async send(id, o) {
    if (o.busy) return;
    o.busy = true;
    const who = this.who, [aktion, wert] = o.q.shift();
    let r = null;
    try {
      r = aktion === 'gutenacht' ? await Ext.json('/api/zuhause/gutenacht', {method: 'POST', body: {}, wait: 30000}) : await Ext.json('/api/zuhause/geraet', {method: 'POST', body: {id, aktion, wert, warten: true}, wait: 15000});
      if (aktion === 'gutenacht') toast(r.text); else if (aktion === 'starten') toast(`„${(this.scenes.find(s => s.id === id) || {}).name}“ gestartet.`);
    } catch (e) { toast(e.text || 'Das hat nicht geklappt.'); }
    o.busy = false; this.given++;
    if (who !== this.who) return this.orders.delete(id);
    if (o.q.length) { if (!o.t) this.send(id, o); return; }
    this.orders.delete(id);
    const k = this.list.findIndex(x => x.id === id);
    if (r && r.geraet && k >= 0) this.list[k] = r.geraet;
    this.changed();
    if (!r || !r.bestaetigt) setTimeout(() => this.load().then(() => this.changed(), () => {}), r ? 1000 : 0); // refused: springs back; an older service does not say how it ended
  },

  // ---- the page
  board() {
    const box = h('div', {className: 'home'}), known = [];
    let shown = '', trouble = '', busy = true;
    const draw = () => {
      const bell = this.any && this.bell, now = JSON.stringify([this.list, this.scenes, this.cams, this.error, trouble, busy, bell && [bell.nr, bell.url]]);
      if (now === shown || box.querySelector(':active')) return; // nothing jumps away under the finger
      shown = now;
      const key = box.contains(document.activeElement) && document.activeElement.dataset.key, p = Logic.home(this.list, known, !!bell);
      for (const d of [...p.lamps, ...p.heats, ...p.rest]) if (!known.includes(d.id)) known.push(d.id);
      const part = (name, title, ...kids) => h('section', {className: 'zone ' + name}, h('h2', {}, title), h('div', {}, ...kids));
      const fit = p.lamps.length || p.heats.length || bell ? Math.max(bell ? 4 : 8, Math.ceil(p.heats.length * 1.6) - (bell ? 4 : 0)) : p.rest.length, more = p.rest.slice(fit), house = bell || p.rest.length > 0, n = this.cams.length;
      const pills = [...this.scenes.map(s => Object.assign(pill(s.name, () => this.order(s, 'starten')), {title: s.raum || ''})), ...p.pills.map(d => h('button', {className: 'pill', title: d.zustand, onclick: () => this.order(d, 'gutenacht')}, sign('mond'), d.name))];
      pills.forEach((b, k) => { b.dataset.key = 'pill' + k; });
      const main = [p.lamps.length > 0 && part('lamps', 'Licht', ...p.lamps.map(d => this.lamp(d))), p.heats.length > 0 && part('heats', 'Heizung', ...p.heats.map(d => this.heat(d))),
        house && part('things', 'Haus', bell && this.bellTile(bell), ...p.rest.slice(0, fit).map(d => this.thing(d)))].filter(Boolean);
      const cols = [p.lamps.length && 'minmax(0,1fr)', p.heats.length && (p.lamps.length ? '250px' : 'minmax(0,1fr)'), house && (p.lamps.length || p.heats.length ? '320px' : 'minmax(0,1fr)')].filter(Boolean).join(' ');
      const all = [pills.length > 0 && h('div', {className: 'pills'}, ...pills), main.length > 0 && Object.assign(h('div', {className: 'main'}, ...main), {style: '--cols:' + cols}),
        n > 0 && part('cams' + (n === 1 ? ' one' : ''), n === 1 ? 'Kamera' : 'Kameras', ...this.cams.map(c => this.cam(c))), more.length > 0 && part('things more', 'Mehr', ...more.map(d => this.thing(d)))].filter(Boolean);
      const none = !all.length && (busy ? h('div', {className: 'spin late'}) : h('div', {className: 'empty'}, h('h2', {}, trouble || this.error ? 'Zuhause ist gerade nicht erreichbar' : 'Noch nichts freigegeben'), h('p', {className: 'mute'}, trouble || this.error || 'Ein Administrator wählt auf der Seite „Fire Free · Dienst“ unter „Geräte und Benutzer auswählen“ aus, was hier erscheint.')));
      const old = all.length && (trouble || this.error) && h('p', {className: 'mute', role: 'status'}, (trouble || this.error) + ' Stand von ' + new Date(this.at).toLocaleTimeString('de', {hour: '2-digit', minute: '2-digit'}) + '.');
      box.replaceChildren(...[h('h1', {}, 'Zuhause'), old, ...(none ? [none] : all)].filter(Boolean));
      const f = key && [...box.querySelectorAll('[data-key]')].find(x => x.dataset.key === key);
      if (f) f.focus({preventScroll: true});
    };
    const fresh = () => this.load().then(() => { trouble = ''; }, () => { trouble = 'Der Dienst auf dem Server antwortet nicht.'; }).then(() => { busy = false; this.changed(); });
    box.onpointerup = () => setTimeout(draw, 400); // what came while something was held
    this.show(box, draw); fresh();
    let was = false, n = 0;
    const t = setInterval(() => {
      if (box.isConnected) was = true; else if (was) { clearInterval(t); this.changed(); if (!document.querySelector('.home')) this.forget(); return; }
      if (!was || !this.awake()) return;
      if (++n % 5 === 0) fresh();
      this.look(box);
    }, 1000);
    return box;
  },
  /** Click: switch. Right click or held: the dial. */
  touch(b, d) {
    let t = 0, held = false;
    const hold = () => { // letting go is no click: not on the tile, and not beside the dial that has just opened
      held = true; this.more(d.id);
      const eat = e => { if (e.detail) { e.stopPropagation(); e.preventDefault(); } }, up = () => setTimeout(() => { removeEventListener('click', eat, true); removeEventListener('pointerup', up, true); removeEventListener('pointercancel', up, true); }, 50);
      addEventListener('click', eat, true); addEventListener('pointerup', up, true); addEventListener('pointercancel', up, true);
    };
    b.onpointerdown = e => { held = false; if (e.button) return; const x = e.clientX, y = e.clientY; clearTimeout(t); t = setTimeout(hold, 500); b.onpointermove = m => { if (Math.hypot(m.clientX - x, m.clientY - y) > 10) clearTimeout(t); }; };
    b.onpointerup = b.onpointercancel = b.onpointerleave = () => clearTimeout(t);
    b.oncontextmenu = e => { e.preventDefault(); clearTimeout(t); if (!held) this.more(d.id); };
    b.onclick = () => { const a = Logic.homePress(d); if (!d.erreichbar) toast(`${d.name} ist nicht erreichbar.`); else if (a) this.order(d, a); else this.more(d.id); };
    b.dataset.key = d.id;
    return b;
  },
  more(id) {
    const d = this.list.find(x => x.id === id), press = d && ['auf', 'stopp', 'zu'].filter(a => d.aktionen.includes(a));
    if (!d || !d.erreichbar) return;
    if (Logic.homeTurns(d)) this.dial(d);
    else if (press.length > 1) menu(d.name, Logic.houseState(d), press.map(a => [{auf: 'Öffnen', stopp: 'Anhalten', zu: 'Schließen'}[a], () => this.order(d, a)]));
  },
  lamp(d) {
    const full = d.an && d.helligkeit == null, v = !d.erreichbar || !d.an ? 0 : full ? 100 : d.helligkeit;
    const ring = sv('svg', {viewBox: '0 0 64 64', 'aria-hidden': 'true'}, sv('circle', {cx: 32, cy: 32, r: 28, class: 'rail'}), v > 0 && sv('circle', {cx: 32, cy: 32, r: 28, pathLength: 100, 'stroke-dasharray': v + ' 100', transform: 'rotate(-90 32 32)', stroke: d.farbe || '#FFF1D6'}));
    return this.touch(h('button', {className: 'lamp' + (d.erreichbar ? '' : ' gone'), title: d.name, ariaPressed: String(!!d.an), ariaLabel: [d.name, d.raum, Logic.houseState(d)].filter(Boolean).join(', ')}, h('span', {className: 'ring'}, ring, d.erreichbar ? h('b', {}, full ? 'An' : d.an ? Logic.short(d.helligkeit) : 'Aus') : sign('warnung')), h('span', {}, d.name), h('small', {}, d.raum)), d);
  },
  heat(d) {
    const lo = d.soll_min ?? 5, hi = d.soll_max ?? 30, at = v => Math.max(0, Math.min(100, 100 * (v - lo) / (hi - lo || 1))) + '%', has = d.ist != null, name = d.raum || d.name;
    const note = !d.erreichbar ? 'Nicht erreichbar' : !d.an ? 'Aus' : d.soll != null ? `Soll ${Logic.short(d.soll)}°` : Logic.houseState(d);
    return this.touch(h('button', {className: 'heat' + (d.erreichbar ? '' : ' gone'), title: d.name, ariaLabel: `${name}, ${has ? Logic.short(d.ist) + ' Grad, ' : ''}${note}`}, h('span', {className: 'two'}, h('span', {}, name), h('b', {}, has ? Logic.short(d.ist) + '°' : '')), h('small', {}, note),
      d.erreichbar && h('span', {className: 'bar'}, has && h('i', {style: 'width:' + at(d.ist)}), d.soll != null && h('u', {style: 'left:' + at(d.soll)}))), d);
  },
  thing(d) {
    const can = d.erreichbar && (Logic.homePress(d) || Logic.homeTurns(d)), kids = [sign(Logic.homeSign(d)), h('span', {}, d.name), h('small', {}, Logic.houseState(d))], c = 'thing' + (Logic.homeLoud(d) ? ' loud' : d.erreichbar ? '' : ' gone');
    return can ? this.touch(h('button', {className: c, title: d.name}, ...kids), d) : h('div', {className: c, title: d.name}, ...kids);
  },
  bellTile(m) {
    const b = h(m.kamera ? 'button' : 'div', {className: 'cam', onclick: m.kamera ? () => this.live({id: m.kamera, name: m.name}) : null}, m.url ? h('img', {alt: '', src: m.url}) : sign('klingel'), h('span', {}, m.name, h('small', {}, 'Geklingelt um ' + m.um)));
    b.dataset.key = 'klingel';
    return b;
  },

  // ---- cameras: pictures only while the page is seen, nothing of it is kept
  cam(c) {
    let s = this.shots.get(c.id);
    if (!s) this.shots.set(c.id, s = {at: 0, url: ''});
    const b = h('button', {className: 'cam' + (c.erreichbar ? '' : ' gone'), ariaLabel: `${c.name}, ${c.erreichbar ? 'Livebild öffnen' : 'nicht erreichbar'}`, onclick: () => { if (c.erreichbar) this.live(c); }}, sign(c.erreichbar ? 'kamera' : 'warnung'), h('img', {alt: '', decoding: 'sync', hidden: !s.url || !c.erreichbar, src: s.url || null}), h('span', {}, c.name, !c.erreichbar && h('small', {}, 'Nicht erreichbar')));
    b.dataset.key = 'cam' + c.id; b.dataset.cam = c.id;
    return b;
  },
  /** Every ten seconds a new picture for each camera in view. */
  look(box) {
    if (document.querySelector('dialog.live')) return;
    for (const b of box.querySelectorAll('[data-cam]:not(.gone)')) {
      const s = this.shots.get(b.dataset.cam), r = b.getBoundingClientRect();
      if (!s || Date.now() - s.at < 10000 || r.bottom < 0 || r.top > innerHeight) continue;
      s.at = Date.now();
      this.still(b.dataset.cam).then(x => this.shot(b.dataset.cam, s, URL.createObjectURL(x)), () => { this.shot(b.dataset.cam, s, ''); s.at = Date.now() + 20000; });
    }
  },
  /** On every tile of this camera: the panel over a film may have the page behind it. */
  shot(id, s, url) {
    const old = s.url; s.url = url;
    for (const i of document.querySelectorAll(`[data-cam="${CSS.escape(id)}"] img`)) { i.hidden = !url; if (url) i.src = url; }
    if (old) URL.revokeObjectURL(old);
    if (!document.querySelector('.home')) this.forget();
  },
  forget() { for (const s of this.shots.values()) if (s.url) URL.revokeObjectURL(s.url); this.shots.clear(); },
  still(id, big) { return Ext.ask(`/api/zuhause/kamera?id=${encodeURIComponent(id)}${big ? '&live=1' : ''}`, {wait: 15000}).then(r => r.blob()); },
  paint(img, blob) { const u = URL.createObjectURL(blob), free = () => URL.revokeObjectURL(u); img.onload = img.onerror = free; img.src = u; },
  /** The large picture, without sound: single pictures each second until the video stands, or for good. Ends with the panel, the page, a hidden window, and after ten minutes as at the service. */
  live(c) {
    const img = h('img', {alt: 'Livebild', hidden: true}), v = h('video', {muted: true, autoplay: true, playsInline: true, hidden: true, disablePictureInPicture: true}), note = h('p', {role: 'status'}, 'Wird geladen …');
    const d = h('dialog', {className: 'live', ariaLabel: c.name + ', Livebild'}, img, v, note, h('div', {className: 'line'}, icon('back', 'Zurück', () => d.close()), h('b', {}, c.name)));
    let over = false, nr = '', hls = null, plays = false, t = 0;
    const end = () => { if (hls) hls.close(); hls = null; if (nr) Ext.ask(`/api/zuhause/live/${nr}/ende`, {method: 'POST', body: {}, keep: true}).catch(() => {}); nr = ''; v.removeAttribute('src'); };
    const pics = async () => {
      if (over || plays) return;
      let wait = 1000;
      try { const b = await this.still(c.id, true); if (over || plays) return; this.paint(img, b); img.hidden = false; note.hidden = true; }
      catch { if (over || plays) return; wait = 5000; img.hidden = true; note.textContent = 'Die Kamera antwortet gerade nicht.'; note.hidden = false; }
      clearTimeout(t); t = setTimeout(pics, wait);
    };
    const broke = () => { if (over) return; end(); plays = false; v.hidden = true; pics(); };
    const hidden = () => { if (!this.awake()) d.close(); }, limit = setTimeout(() => d.close(), 600000);
    v.onplaying = () => { if (over || !hls) return; plays = true; v.hidden = false; img.hidden = note.hidden = true; };
    v.onerror = () => { if (hls) broke(); };
    d.shut = () => { if (over) return; over = true; clearTimeout(t); clearTimeout(limit); document.removeEventListener('visibilitychange', hidden); end(); d.remove(); };
    d.onclose = d.shut;
    document.addEventListener('visibilitychange', hidden);
    document.body.append(d); d.showModal(); pics();
    (async () => {
      let r;
      try { r = await Ext.json('/api/zuhause/live', {method: 'POST', body: {id: c.id}, wait: 45000}); } catch { return; } // the pictures go on
      if (!/^[\w-]+$/.test(r.nr || '')) return;
      nr = r.nr;
      if (over) return end(); // closed before the answer came
      if (!MSE || !String(r.liste).startsWith('/api/zuhause/live/')) return end();
      hls = new LiveHls(v, broke);
      try { await hls.open(Ext.base + r.liste); v.play().catch(() => {}); } catch { broke(); }
    })();
  },

  // ---- the large dial
  dial(d) {
    const id = d.id, R = 108, S = 240, at = a => { const r = (135 + 270 * a) * Math.PI / 180; return [S / 2 + R * Math.cos(r), S / 2 + R * Math.sin(r)]; };
    const arc = (to, cls, stroke) => { const [a, b] = at(0), [x, y] = at(to); return sv('path', {d: `M${a} ${b}A${R} ${R} 0 ${to > 2 / 3 ? 1 : 0} 1 ${x} ${y}`, class: cls, stroke}); };
    const now = () => this.list.find(x => x.id === id), lamp = d.art === 'lampe', heat = d.art === 'heizung', colors = d.aktionen.includes('farbe'), number = Logic.homeStep(d, 1, 1) || Logic.homeStep(d, -1, 1) || d.aktionen.includes('helligkeit');
    const wheel = h('div', {className: 'wheel', tabIndex: 0, role: 'slider', ariaLabel: `${d.name}: ${heat ? 'Temperatur' : lamp ? 'Helligkeit' : 'Öffnung'}`}), dots = h('div', {className: 'colors'});
    const turn = a => { const x = now(); if (a && x && x.erreichbar) this.order(x, ...a, 350); }, step = (dir, by) => turn(Logic.homeStep(now() || d, dir, by));
    const body = h('div', {}, h('h2', {}, heat && d.raum || d.name), wheel, number && h('div', {className: 'signs'}, h('button', {ariaLabel: 'Weniger', onclick: () => step(-1, 10)}, '−'), h('button', {ariaLabel: 'Mehr', onclick: () => step(1, 10)}, '+')), colors && dots,
      !lamp && !heat && h('div', {className: 'signs words'}, ...[['auf', 'Öffnen'], ['stopp', 'Anhalten'], ['zu', 'Schließen']].filter(a => d.aktionen.includes(a[0])).map(([a, t]) => pill(t, () => this.order(now() || d, a)))));
    const box = h('dialog', {className: 'dial', onclose: () => box.remove(), onclick: e => { if (e.target === box) box.close(); }}, body);
    const draw = () => {
      const x = now();
      if (!x || !x.erreichbar) { if (box.open) box.close(); return; }
      const lo = heat ? x.soll_min ?? 5 : 0, hi = heat ? x.soll_max ?? 30 : 100, v = heat ? x.soll : lamp ? !x.an ? 0 : x.helligkeit ?? 100 : x.position, part = y => Math.max(0, Math.min(1, (y - lo) / (hi - lo || 1)));
      const text = heat ? Logic.short(v) + '°' : lamp && !x.an ? 'Aus' : lamp && x.helligkeit == null ? 'An' : Logic.short(v) + ' %', [mx, my] = heat && x.ist != null ? at(part(x.ist)) : [], c = S / 2, k = f => [c + (mx - c) * f, c + (my - c) * f];
      wheel.replaceChildren(sv('svg', {viewBox: `0 0 ${S} ${S}`, 'aria-hidden': 'true'}, arc(1, 'rail'), part(v) > 0 && arc(part(v), '', lamp ? x.farbe || '#FFF1D6' : '#fff'), mx != null && sv('path', {d: `M${k(.82)}L${k(.9)}`, class: 'tick'})), h('b', {}, text, heat && x.ist != null && h('small', {}, `Jetzt ${Logic.short(x.ist)}°`)));
      wheel.ariaValueMin = lo; wheel.ariaValueMax = hi; wheel.ariaValueNow = v; wheel.ariaValueText = text;
      if (colors) { if (!dots.children.length) dots.append(...COLORS.map(([c, n]) => h('button', {ariaLabel: n, title: n, style: '--c:' + c, onclick: () => this.order(now() || d, 'farbe', c.toLowerCase())}))); COLORS.forEach(([c], k) => { dots.children[k].ariaPressed = String(!!x.an && Logic.sameColor(x.farbe, c)); }); }
    };
    let held = false, sum = 0;
    const point = (e, on) => { const r = wheel.getBoundingClientRect(); return Logic.dialPart((e.clientX - r.left) / r.width * S - S / 2, (e.clientY - r.top) / r.height * S - S / 2, R, on); };
    if (number) {
      wheel.onpointerdown = e => { const p = e.button ? null : point(e, false); if (p == null) return; held = true; wheel.setPointerCapture(e.pointerId); turn(Logic.homeTurn(now() || d, p)); };
      wheel.onpointermove = e => { if (held) { const p = point(e, true); if (p != null) turn(Logic.homeTurn(now() || d, p)); } };
      wheel.onpointerup = wheel.onpointercancel = e => { if (held) setTimeout(() => { held = false; }); };
      box.addEventListener('wheel', e => { // a mouse goes notch by notch, a touchpad by the way it makes
        e.preventDefault();
        if (e.ctrlKey || held) return;
        sum = notch(e) ? -Math.sign(e.deltaY) * 40 : sum - e.deltaY;
        const n = Math.trunc(sum / 40); sum -= n * 40;
        if (n) step(Math.sign(n), 5 * Math.abs(n));
      }, {passive: false});
    }
    const flip = () => { const x = now(); if (lamp && x) this.order(x, Logic.homePress(x)); };
    wheel.onclick = e => { const r = wheel.getBoundingClientRect(); if (!held && Math.hypot(e.clientX - r.left - r.width / 2, e.clientY - r.top - r.height / 2) < r.width * .3) flip(); };
    wheel.onkeydown = e => {
      const dir = {ArrowUp: 1, ArrowRight: 1, ArrowDown: -1, ArrowLeft: -1, PageUp: 2, PageDown: -2}[e.key];
      if (!(dir && number) && e.key !== 'Enter' && e.key !== ' ' || e.ctrlKey || e.altKey || e.metaKey) return;
      e.preventDefault(); e.stopPropagation(); // here the arrows turn, they do not wander
      if (dir) step(Math.sign(dir), 5 * Math.abs(dir)); else if (!e.repeat) flip();
    };
    document.body.append(box); box.showModal(); this.show(box, draw); wheel.focus({preventScroll: true});
  },
  /** The window went away: no camera goes on behind it. */
  away() { this.gone = true; document.querySelectorAll('dialog.live').forEach(d => d.shut()); },
});
for (const [on, what] of [[window, 'focus'], [window, 'pointerdown'], [document, 'visibilitychange']]) on.addEventListener(what, () => { if (!document.hidden) House.gone = false; });
addEventListener('pagehide', () => document.querySelectorAll('dialog.live').forEach(d => d.shut()));
pages.zuhause = () => { clipOff(); Theme.stop(); return [House.board()]; }; // a trailer or title music of the page before must not go on under this one
