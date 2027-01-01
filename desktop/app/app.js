'use strict';
// ------------------------------------------------------------------ small helpers. Server text only ever goes in as text, never as HTML.
function h(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) if (v != null) k in e ? e[k] = v : e.setAttribute(k, v);
  e.append(...kids.filter(k => k || k === 0));
  return e;
}
const ICONS = {house: 'M12 2L21.4 10.6V21.4H2.6V10.6zM12 4.44L4.4 11.39V19.6H19.6V11.39zM11.2 10H12.8V20H11.2zM8.77 14.23L12.57 18.03 11.43 19.17 7.63 15.37zM11.43 15.83L15.23 12.03 16.37 13.17 12.57 16.97zM12 7.85a1.75 1.75 0 1 1 0 3.5 1.75 1.75 0 1 1 0-3.5zM8 12.65a1.75 1.75 0 1 1 0 3.5 1.75 1.75 0 1 1 0-3.5zM16 10.65a1.75 1.75 0 1 1 0 3.5 1.75 1.75 0 1 1 0-3.5z', save: 'M11 3h2v10l3.500-3.500L18 11l-6 6-6-6 1.500-1.500L11 13zM4 19h16v2H4z', marks: 'M6 3h12v18l-6-4.5L6 21zM8 5v12l4-3 4 3V5z', audio: 'M4 10v4h2v-4zM8 6v12h2V6zM12 3v18h2V3zM16 7v10h2V7zM20 10v4h2v-4z', subs: 'M3 4h18v16H3zM5 6v12h14V6zM7 11h4v2H7zM13 11h4v2h-4zM7 14h7v2H7zM16 14h1v2h-1z', play: 'M7 4v16l13-8z', pause: 'M6 4h4v16H6zM14 4h4v16h-4z', next: 'M5 4v16l10-8zM17 4h3v16h-3z', prev: 'M19 4v16L9 12zM4 4h3v16H4z', back: 'M15 4l-8 8 8 8 2-2-6-6 6-6z', down: 'M4 9l8 8 8-8-2-2-6 6-6-6z',
  people: 'M16 11a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM8 11a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM8 13c-2.700 0-7 1.300-7 4v2h14v-2c0-2.700-4.300-4-7-4zM16 13l-1 .1c1.200.9 2 2.100 2 3.900v2h6v-2c0-2.700-4.300-4-7-4z',
  mic: 'M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3zM5 11h2a5 5 0 0 0 10 0h2a7 7 0 0 1-6 6.900V21h-2v-3.100A7 7 0 0 1 5 11z',
  search: 'M10 3a7 7 0 1 0 4.2 12.6L19.6 21 21 19.6l-5.4-5.4A7 7 0 0 0 10 3zm0 2a5 5 0 1 1 0 10 5 5 0 0 1 0-10z', full: 'M4 4h6v2H6v4H4zM14 4h6v6h-2V6h-4zM4 14h2v4h4v2H4zM18 14h2v6h-6v-2h4z',
  smart: 'M12 0l1 3 3 1-3 1-1 3-1-3-3-1 3-1zM16 7l5 3-5 3v-2h-2l-7 9H3v-2h3l7-9h3zM3 9h4l2 2-1.500 2L6 11H3zM16 15l5 3-5 4v-3h-3l-2.500-2 1.500-2L14 17h2z', shuffle: 'M16 4l5 4-5 4V9h-2l-7 9H3v-2h3l7-9h3zM3 6h4l3 3-1.500 2L6 8H3zM16 12l5 4-5 4v-3h-3l-2.500-2.500 1.500-2L14 15h2z', heart: 'M12 21C5 15 3 12 3 8.500A4.500 4.500 0 0 1 12 6a4.500 4.500 0 0 1 9 2.500C21 12 19 15 12 21z', check: 'M9 19l-6-6 2-2 4 4L19 5l2 2z',
  back10: 'M11 5V1L5 6l6 5V7a6 6 0 1 1-6 6H3a8 8 0 1 0 8-8z', fwd10: 'M13 5V1l6 5-6 5V7a6 6 0 1 0 6 6h2a8 8 0 1 1-8-8z', fwd: 'M9 4l8 8-8 8-2-2 6-6-6-6z',
  gear: 'M10.06 4.76L10.35 2.14L13.65 2.14L13.94 4.76L15.75 5.5L17.81 3.86L20.14 6.19L18.5 8.25L19.24 10.06L21.86 10.35L21.86 13.65L19.24 13.94L18.5 15.75L20.14 17.81L17.81 20.14L15.75 18.5L13.94 19.24L13.65 21.86L10.35 21.86L10.06 19.24L8.25 18.5L6.19 20.14L3.86 17.81L5.5 15.75L4.76 13.94L2.14 13.65L2.14 10.35L4.76 10.06L5.5 8.25L3.86 6.19L6.19 3.86L8.25 5.5zM7.97 7.46L6.32 6.14L6.14 6.32L7.46 7.97L5.94 11.64L3.84 11.87L3.84 12.13L5.94 12.36L7.46 16.03L6.14 17.68L6.32 17.86L7.97 16.54L11.64 18.06L11.87 20.16L12.13 20.16L12.36 18.06L16.03 16.54L17.68 17.86L17.86 17.68L16.54 16.03L18.06 12.36L20.16 12.13L20.16 11.87L18.06 11.64L16.54 7.97L17.86 6.32L17.68 6.14L16.03 7.46L12.36 5.94L12.13 3.84L11.87 3.84L11.64 5.94zM12 8.400a3.600 3.600 0 1 0 0 7.200 3.600 3.600 0 0 0 0-7.200zm0 1.700a1.900 1.900 0 1 1 0 3.800 1.900 1.900 0 0 1 0-3.800z', minus: 'M4 11h16v2H4z', plus: 'M11 4h2v7h7v2h-7v7h-2v-7H4v-2h7z', info: 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm0 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16zM11 10.500h2V17h-2zM11 7h2v2h-2z',
  quiet: 'M4 9v6h4l5 5V4L8 9z', loud: 'M3 9v6h4l5 5V4L7 9zM14 8a5 5 0 0 1 0 8zM14 3.500a9 9 0 0 1 0 17v-2.200a7 7 0 0 0 0-12.600z',
  up: 'M6 14.600l6-6 6 6 1.400-1.400L12 5.800l-7.400 7.400z', list: 'M4 6h2v2H4zm4 0h12v2H8zM4 11h2v2H4zm4 0h12v2H8zM4 16h2v2H4zm4 0h12v2H8z', pip: 'M3 5h18v14H3zm2 2v10h14V7zm6 4h7v5h-7z',
  more: 'M5 10a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm7 0a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm7 0a2 2 0 1 0 0 4 2 2 0 0 0 0-4z', repeat: 'M17 2l5 4-5 4V7H6v4H4V7a2 2 0 0 1 2-2h11zM7 14v3h11v-4h2v4a2 2 0 0 1-2 2H7v3l-5-4z', one: 'M17 2l5 4-5 4V7H6v4H4V7a2 2 0 0 1 2-2h11zM7 14v3h11v-4h2v4a2 2 0 0 1-2 2H7v3l-5-4zM11 9h2v6h-1.500v-4H10v-1z', cast: 'M3 5h18v14h-7v-2h5V7H5v3H3zM3 18a2 2 0 0 1 2 2H3zm0-4a6 6 0 0 1 6 6H7a4 4 0 0 0-4-4z', clock: 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm0 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16zM11 7h2v4.500l3.500 2-1 1.700L11 12.700z',
  min: 'M6 11.500h12v1H6z', max: 'M6 6h12v12H6zM7 7v10h10V7z', ask: 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm0 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16zM11 16h2v2h-2zM12 6a3.500 3.500 0 0 1 3.500 3.500c0 2.300-2.500 2.500-2.500 4.500h-2c0-2.800 2.500-2.900 2.500-4.500a1.500 1.500 0 0 0-3 0h-2A3.500 3.500 0 0 1 12 6z', close: 'M6.700 6l5.300 5.300L17.300 6l.7.7-5.300 5.300 5.300 5.300-.7.7-5.300-5.300L6.700 18l-.7-.7 5.300-5.300L6 6.700z'};
function svg(name) {
  const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'), p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  s.setAttribute('viewBox', '0 0 24 24'); s.setAttribute('aria-hidden', 'true'); p.setAttribute('d', ICONS[name]); s.append(p);
  return s;
}
const icon = (name, label, onclick) => h('button', {className: 'round', title: label, ariaLabel: label, onclick}, svg(name));
const setIcon = (b, name, label) => { b.replaceChildren(svg(name)); if (label) b.title = b.ariaLabel = label; };
const fillBar = b => b.style.setProperty('--p', (100 * (b.value - b.min) / (b.max - b.min || 1)) + '%');
let toastT;
function toast(s, sign) { const t = document.getElementById('toast'); t.replaceChildren(...(sign ? [sign] : []), s); t.className = 'on'; clearTimeout(toastT); toastT = setTimeout(() => { t.className = ''; }, 5000); }

// ------------------------------------------------------------------ server
const S = JSON.parse(localStorage.getItem('firefree') || '{}'); // server, token, user, name, device, volume, heard, size, set
const save = () => localStorage.setItem('firefree', JSON.stringify(S));
if (!S.device) { S.device = [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join(''); save(); }
const VERSION = '0.6.0', DEVICE = /Windows/.test(navigator.userAgent) ? 'Windows' : /iPhone/.test(navigator.userAgent) ? 'iPhone' : /iPad/.test(navigator.userAgent) ? 'iPad' : /Mac/.test(navigator.userAgent) ? 'Mac' : 'Desktop';
const auth = () => `MediaBrowser Client="Fire Free Desktop", Device="${DEVICE}", DeviceId="${S.device}", Version="${VERSION}"` + (S.token ? `, Token="${S.token}"` : '');

// settings, kept on this device; `opt` reads one, `put` stores one
const DEFAULTS = {jump: 10, jumpBook: 30, recap: '', updates: true, djVoice: 'own', quality: -1, audio: '', subs: '', subLang: '', subSize: '', subColor: '', subBack: '', subPos: '', outro: 'button', tray: false, echo: true, autoplay: true, intro: 'button', similar: true, slides: true, gain: 'album', fade: 0, age: 99, spoiler: false, theme: true, clip: true, clipSound: true, news: true, rows: [], hidden: [], musicRows: [], musicHidden: [], autoGb: 20, song: 0, still: 4, alarm: '', alarmDays: 'all', alarmList: '', djTells: 0};
if (S.set && typeof S.set.still === 'boolean') S.set.still = S.set.still ? 4 : 0; // was a switch
const opt = k => ((S.set || {})[k]) ?? DEFAULTS[k];
const put = (k, v) => { S.set = {...S.set, [k]: v}; S.setAt = {...S.setAt, [k]: Date.now()}; save(); Sync.soon(k); if (k === 'tray') Tray.send(); };

async function api(path, {method = 'GET', body, server = S.server, text, raw, who = auth(), signal = AbortSignal.timeout(60000)} = {}) {
  const r = await fetch(server + path, {method, signal, headers: {Authorization: who, ...(body && {'Content-Type': 'application/json'})}, body: body && JSON.stringify(body)});
  if (r.status === 401 && S.token && who === auth()) { S.token = ''; pages.ix = scoped = null; Admin.reset(); Music.reset(); save(); route(); }
  if (!r.ok) throw Object.assign(new Error('HTTP ' + r.status), {status: r.status});
  if (method !== 'GET' && /^\/(User(PlayedItems|FavoriteItems|Items)\/|Sessions\/Playing\/Stopped)/.test(path)) { pages.wrote = (pages.wrote || 0) + 1; pages.ixAt = 0; } // seen, favourite or place changed: the search asks again
  const t = await r.text();
  if (text || !t) return text ? t : null;
  const j = JSON.parse(t);
  if (method !== 'GET' && j && /^\/User(Played|Favorite)?Items\//.test(path)) for (const e of pages.ix || []) if (path.includes(e.item.Id)) e.item.UserData = {...e.item.UserData, ...j}; // the answer is the new state: the search shows it at once
  if (Kids.max < 99 && !raw && j && Array.isArray(j.Items)) j.Items = await Kids.filter(j.Items);
  return j;
}
/** Does the server answer? Never throws, and never takes longer than five seconds. */
const reach = (server = S.server) => fetch(server + '/System/Info/Public', {cache: 'no-store', signal: AbortSignal.timeout(5000)}).then(r => r.ok, () => false);
/** Asks until the server is there again, for about ten minutes, and at once when the network returns. back(n): it answers after n failed questions; lost(n): it does not. */
function away({back, lost, out, there = reach}) {
  let n = 0, turn = 0, timer = 0;
  const stop = () => { turn = -1; clearTimeout(timer); removeEventListener('online', ask); };
  const ask = async () => {
    if (turn < 0) return;
    clearTimeout(timer); const mine = ++turn, ok = await there();
    if (turn !== mine) return;
    if (ok) { stop(); return back(n); }
    lost(n);
    if (turn !== mine) return; // lost() did something else
    const ms = Logic.waitMs(n++);
    if (ms < 0) { stop(); out(); } else timer = setTimeout(ask, ms);
  };
  addEventListener('online', ask); ask();
  return {ask, stop};
}
const STUCK = 3, STUCK_MADE = 8; // so many times eight seconds without data while the server answers: a dead connection; a conversion may start slowly
/** A connection that hangs gives no error: calls lost(n) every eight seconds while this element waits for data at the same place. */
function stalled(el, lost) {
  clearInterval(el.stall); let n = 0, at = el.currentTime;
  el.stall = setInterval(() => { if (el.paused || el.readyState > 2) return clearInterval(el.stall); if (el.currentTime !== at) { at = el.currentTime; n = 0; } lost(++n); }, 8000);
}
const FIELDS = '&fields=Overview,Genres,OriginalTitle,ChildCount,SortName&enableImageTypes=Primary,Backdrop,Thumb,Logo&imageTypeLimit=1';
const items = async q => (await api(`/Items?userId=${S.user}&recursive=true${FIELDS}&${q}`)).Items;

/** Like Jf.musicScope: only the real music library, without the store of the playlist songs. For lists of albums and artists only: songs count from everywhere. */
let scoped;
const musicScope = () => scoped = scoped || api(`/UserViews?userId=${S.user}`).then(r => {
  const music = r.Items.filter(v => v.CollectionType === 'music'), keep = music.filter(v => !/playlist/i.test(v.Name));
  return keep.length === 1 && music.length > 1 ? '&parentId=' + keep[0].Id : '';
}).catch(() => { scoped = null; return ''; });

const pic = (id, type, tag, height) => id && tag ? `${S.server}/Items/${id}/Images/${type}?maxHeight=${height}&quality=85&tag=${tag}` : '';
const poster = i => (i.ImageTags || {}).Primary ? pic(i.Id, 'Primary', i.ImageTags.Primary, 480) : pic(i.AlbumId, 'Primary', i.AlbumPrimaryImageTag, 480);
const cover = (i, n = 480) => i.image ? i.image : i.AlbumPrimaryImageTag ? pic(i.AlbumId, 'Primary', i.AlbumPrimaryImageTag, n) : pic(i.Id, 'Primary', (i.ImageTags || {}).Primary, n);
const backdrop = i => (i.BackdropImageTags || []).length ? pic(i.Id, 'Backdrop', i.BackdropImageTags[0], 1080) : pic(i.ParentBackdropItemId, 'Backdrop', (i.ParentBackdropImageTags || [])[0], 1080);
const scene = i => i.Type === 'Episode' ? pic(i.ParentThumbItemId, 'Thumb', i.ParentThumbImageTag, 320) || pic(i.ParentBackdropItemId, 'Backdrop', (i.ParentBackdropImageTags || [])[0], 320) || wide(i) : wide(i); // the show, not a random frame
const wide = i => i.Type === 'Episode' ? pic(i.Id, 'Primary', (i.ImageTags || {}).Primary, 320) || backdrop(i) : pic(i.Id, 'Thumb', (i.ImageTags || {}).Thumb, 320) || backdrop(i);
const img = src => src ? h('img', {src, alt: '', loading: 'lazy', decoding: 'async', onload() { this.classList.add('in'); }, onerror() { this.style.visibility = 'hidden'; }}) : h('span', {className: 'noimg'});

// ------------------------------------------------------------------ cards, rows, lists
const at = i => ((i.UserData || {}).PlaybackPositionTicks || 0) / TICKS;
const open = i => { location.hash = '#/item/' + i.Id; };
const sub = i => i.Type === 'Episode' ? `S${i.ParentIndexNumber ?? '?'} F${i.IndexNumber ?? '?'} · ${i.Name}` : i.Type === 'MusicAlbum' ? i.AlbumArtist || '' : i.Type === 'MusicArtist' ? 'Künstler' : i.Type === 'Playlist' ? 'Playlist' : String(i.ProductionYear || '');

function card(i, shape) {
  const pct = i.Type !== 'Series' && (i.UserData || {}).PlayedPercentage, big = shape.startsWith('wide'), left = i.Type === 'Series' && (i.UserData || {}).UnplayedItemCount;
  const b = h('button', {className: 'card ' + shape, oncontextmenu: e => { e.preventDefault(); itemMenu(i); }, onclick: () => { if (big && i.Type !== 'Series') return Video.play(i, at(i)); if (shape === 'poster') Move.from(i, b.firstChild); open(i); }},
    h('span', {className: 'pic'}, img(shape === 'wide' ? scene(i) : big ? wide(i) : poster(i)), left > 0 && h('span', {className: 'left', title: left + ' ungesehene Folgen'}, left), pct > 0 && h('span', {className: 'prog'}, bar(pct)), !pct && (i.UserData || {}).Played && h('span', {className: 'seen', title: 'Gesehen'}, svg('check'))),
    h('b', {}, i.SeriesName && i.Type === 'Episode' ? i.SeriesName : i.Name), h('small', {}, sub(i)));
  if (shape === 'wide still' && veiled(i)) b.classList.add('veil');
  if (big) b.ariaLabel = (i.SeriesName ? i.SeriesName + ', ' : '') + i.Name + ' abspielen';
  return b;
}
function bar(pct) { const s = h('i'); s.style.width = pct + '%'; return s; }

const veiled = e => opt('spoiler') && e.Type === 'Episode' && !(e.UserData || {}).Played && !at(e); // spoiler protection
function row(title, list, shape) {
  if (!list || !list.length) return null;
  const s = h('div', {className: 'scroll'}, ...list.map(i => i instanceof Node ? i : card(i, shape)));
  // a mouse has no sideways wheel: arrows at the title
  const by = d => glide(s, 'scrollLeft', goal(s, 'scrollLeft') + d * s.clientWidth * .8);
  return h('section', {className: 'row'}, h('div', {className: 'row-head'}, h('h2', {}, title), icon('back', 'Zurückblättern', () => by(-1)), icon('fwd', 'Weiterblättern', () => by(1))), s);
}

/** Rows and pages move like on a spring. The browser's own smooth scrolling stops and starts anew at every press. */
const gliding = new Map(); // element -> {scrollLeft: {to, x, v}, scrollTop: …}
const goal = (el, way) => { const g = (gliding.get(el) || {})[way]; return g ? g.to : el[way]; };
function glide(el, way, to) {
  const all = gliding.get(el) || {}, end = way === 'scrollLeft' ? el.scrollWidth - el.clientWidth : el.scrollHeight - el.clientHeight, g = all[way];
  to = Math.max(0, Math.min(end, to));
  if (matchMedia('(prefers-reduced-motion: reduce)').matches) return void (el[way] = to);
  if (g) return void (g.to = to);
  const n = all[way] = {to, x: el[way], v: 0}; gliding.set(el, all);
  let last = performance.now();
  const step = now => {
    const dt = Math.max(0, Math.min(.05, (now - last) / 1000)); last = now;
    if (el.isConnected && Math.abs(el[way] - n.x) < 2) { // else the wheel or a finger has taken over
      const [far, v] = Logic.spring(n.x - n.to, n.v, dt);
      n.x = n.to + far; n.v = v; el[way] = n.x;
      if (Math.abs(far) > .5 || Math.abs(v) > 20) return requestAnimationFrame(step);
      el[way] = n.to;
    }
    delete all[way]; if (!Object.keys(all).length) gliding.delete(el);
  };
  requestAnimationFrame(step);
}
// What a page looks like before its content is there: grey shapes in the places of the later ones
/** A clicked poster travels to its place on the film's page and back again (view transitions of the browser). Without them, without a loaded poster in sight or with reduced motion the poster stays where it is. */
const Move = {
  /** The place of the poster on the page of a film or series; after a click it is the very element that travels. */
  place(i) {
    if (!/^(Movie|Series)$/.test(i.Type) || !poster(i)) return null;
    return this.id === i.Id && this.cover || h('span', {className: 'pic cover'}, img(poster(i)));
  },
  from(i, pic) {
    const p = pic.querySelector('img');
    this.next = /^(Movie|Series)$/.test(i.Type) && p && p.complete && p.naturalWidth && innerWidth > 760 ? {to: '#/item/' + i.Id, id: i.Id, pic, src: p.src} : null;
  },
  /** Changes the page through `run`; a: the poster now, b: afterwards. */
  swap(a, b, run, home) {
    const r = a.getBoundingClientRect(), name = (e, n) => { e.style.viewTransitionName = n; };
    if (!document.startViewTransition || r.bottom <= 0 || r.top >= innerHeight) return run();
    const calm = matchMedia('(prefers-reduced-motion:reduce)').matches;
    document.documentElement.classList.toggle('homeward', home);
    if (!calm) name(a, 'poster');
    const t = this.t = document.startViewTransition(() => { name(a, ''); run(); if (!calm) name(b, 'poster'); }), end = () => { if (this.t === t) { name(b, ''); this.t = null; } };
    t.ready.catch(() => {}); t.finished.then(end, end);
  },
  /** Called with every change of page: true when the new page is already on show. */
  go(page, g) {
    const n = this.next, k = this.kept, at = location.hash;
    this.next = null; page.classList.remove('again');
    if (page.dataset.at === at) return false; // the same page, drawn afresh
    if (n && n.to === at && n.pic.isConnected) {
      const cover = h('span', {className: 'pic cover'}, h('img', {src: n.src, alt: '', decoding: 'sync'}));
      this.kept = {at: page.dataset.at, to: at, nodes: [...page.childNodes], y: scrollY, pic: n.pic}; this.id = n.id; this.cover = cover;
      this.swap(n.pic, cover, () => { if (g === turn) { page.replaceChildren(bones.hero(cover)); page.dataset.at = ''; scrollTo(0, 0); } }, false);
      return true;
    }
    const cover = this.cover; this.kept = this.cover = null;
    if (!k || k.at !== at || !cover.isConnected) return false;
    page.classList.add('again'); page.dataset.at = at; // at once: pages.home then sends no grey shapes
    this.swap(cover, k.pic, () => { if (g === turn) { page.replaceChildren(...k.nodes); scrollTo(0, k.y); } }, true);
    return true;
  },
};
const bones = {
  hero: cover => h('div', {className: 'hero bone', ariaHidden: 'true'}, cover, h('div', {}, ...['title', 'line short', 'line', 'line', 'line mid'].map(c => h('i', {className: c})), h('div', {className: 'head'}, h('i', {className: 'btn'}), h('i', {className: 'dot'}), h('i', {className: 'dot'})))),
  cards: (shape, n) => Array.from({length: n}, () => h('span', {className: 'card ' + shape}, h('span', {className: 'pic'}))),
  row: (title, shape) => h('section', {className: 'row bone', ariaHidden: 'true'}, h('div', {className: 'row-head'}, h('h2', {}, title)), h('div', {className: 'scroll'}, ...bones.cards(shape, 14))),
  grid: shape => h('div', {className: 'grid bone ' + shape, ariaHidden: 'true'}, ...bones.cards(shape, 36)),
  /** For a page by its name; the wheel for everything without a fixed shape. */
  page: (name, arg) => name === 'list' ? [h('div', {className: 'head'}, h('h1', {}, arg === 'Series' ? 'Serien' : arg === 'BoxSet' ? 'Sammlungen' : 'Filme')), bones.grid('poster')] : name === 'item' ? [bones.hero()] : [h('div', {className: 'spin late'})],
};
/** Descriptions from the internet sometimes come as a web page: shown as plain text. */
const prose = s => !/<\/?[a-z][^>]*>|&[a-z#0-9]+;/i.test(s || '') ? s || '' : new DOMParser().parseFromString(s.replace(/<(br|li|\/p|\/h\d)\b[^>]*>/gi, '\n$&'), 'text/html').body.textContent.replace(/\n\s*\n\s*/g, '\n\n').trim();
const troubled = e => h('div', {className: 'empty'}, h('h2', {}, e.status ? 'Das ließ sich nicht laden' : 'Keine Verbindung zum Server'), h('p', {className: 'mute'}, !e.status ? S.server : e.status === 404 ? 'Das gibt es auf dem Server nicht mehr.' : e.status === 403 ? 'Dafür fehlt deinem Konto die Berechtigung.' : `Der Server meldet einen Fehler (${e.status}).`), pill('Erneut versuchen', route, true), Offline.map.size > 0 && pill('Offline-Musik', () => { location.hash = '#/music/Offline'; }), Films.map.size > 0 && pill('Downloads', () => { location.hash = '#/downloads'; }));

/** Long lists: 120 cards at a time, more when the end comes into view. */
function grid(list, shape, tap) {
  const g = h('div', {className: 'grid ' + shape}), end = h('div');
  let n = 0, had = document.querySelectorAll('#page.again .grid .card').length; // on the way back at least as many as before, so that the place stays
  const more = () => { end.before(...list.slice(n, n += Math.max(120, had)).map(i => { const c = card(i, shape); if (tap) c.onclick = () => tap(i); return c; })); if (n >= list.length) { eye.disconnect(); end.remove(); } };
  const eye = new IntersectionObserver(e => e.some(x => x.isIntersecting) && more(), {rootMargin: '800px'});
  g.jump = k => { while (n <= k) more(); g.children[k].scrollIntoView(); g.children[k].focus({preventScroll: true}); };
  g.append(end); more(); if (end.isConnected || n < list.length) eye.observe(end);
  return list.length ? g : h('p', {className: 'mute'}, 'Hier ist noch nichts.');
}
/** For a long list sorted by name: straight to a letter. */
const toLetter = (list, g) => list.length > 40 && pill('A–Z', () => {
  const d = panel('Zum Buchstaben', h('div', {className: 'head letters'}, ...Logic.letters(list).map(([l, k]) => pill(l, () => { d.close(); g.jump(k); }))));
});
/** One song; `extra`: more menu entries, `only`: nothing but those. */
function trackRow(t, onclick, n, extra, only) {
  const more = () => menu(t.Name, by(t), [...(only ? [] : [...trackActions(t), ['Auswählen', () => Picked.toggle(row)]]), ...(extra || [])]);
  const row = h('div', {className: 'track', oncontextmenu: e => { e.preventDefault(); more(); }}, h('button', {className: 'hit', onclick: e => { if (only || !Picked.click(row, e)) onclick(e); }}, n != null ? h('span', {className: 'n'}, n) : img(cover(t, 80)), h('span', {className: 'tt'}, h('b', {}, t.Name), h('small', {}, by(t))), t.RunTimeTicks > 0 && h('span', {className: 'time'}, Logic.time(t.RunTimeTicks / TICKS))), icon('more', 'Mehr zu ' + t.Name, more));
  if (!only) row.song = t;
  return row;
}
const freeLine = i => [i.stand, i.von, i.file ? i.album : i.jahr, i.dauer, i.art, i.format, i.mb > 0 && (i.file ? '' : 'bis ') + (i.mb >= 1000 ? (i.mb / 1000).toFixed(1).replace('.', ',') + ' GB' : i.mb + ' MB')].filter(Boolean).join(' · ');
/** Free, legal music of the Internet Archive; the service on the server checks the licence again and loads it. */
const Free = {
  path: () => `/DisplayPreferences/firefree-musik?userId=${S.user}&client=firefree`,
  text: v => [v || []].flat().join(', '),
  get: u => fetch('https://archive.org' + u, {credentials: 'omit', referrerPolicy: 'no-referrer'}).then(r => r.json()), // no token goes along
  async ask(q, popular) {
    const d = await this.get('/advancedsearch.php?' + new URLSearchParams([['q', q], ['rows', 30], ['output', 'json'], ...(popular ? [['sort[]', 'downloads desc']] : []), ...['identifier', 'title', 'creator', 'year', 'collection', 'item_size', 'format'].map(f => ['fl[]', f])]));
    return d.response.docs.map(i => ({key: i.identifier, titel: String(i.title || ''), von: this.text(i.creator), jahr: i.year, mb: Math.floor((i.item_size || 0) / 1e6), art: this.text(i.collection).includes('etree') ? 'Konzert' : 'Album', format: Logic.freeKind(this.text(i.format))})).filter(i => i.format);
  },
  tracks: h => Logic.freeTracks(h.m.files || []).map(f => { const s = +f.length; return {key: h.key + '/' + f.name, file: f.name, titel: Logic.freeTitle(f, h.von), von: h.von || Free.text(f.creator), album: h.titel, format: Logic.freeKind(f.name), dauer: s ? Logic.time(s) : f.length || '', mb: Math.max(1, Math.floor((f.size || 0) / 1e6)), h}; }),
  /** Songs and albums for the typed words; the archive only knows whole albums, so the first 12 are looked into. */
  async find(q) {
    const look = async l => (await Promise.all(l.slice(0, 12).map(h => this.get('/metadata/' + h.key).then(m => { h.m = m; return this.tracks(h).filter(t => Logic.freeHit(q, t.von, t.titel)); }, () => [])))).flat().slice(0, 25);
    const albums = await this.ask(Logic.freeQuery(q), true), more = Logic.freeArtist(q);
    let songs = await look(albums);
    if (!songs.length && more) songs = await look(await this.ask(more));
    const p = (await api(this.path()).catch(() => ({}))).CustomPrefs || {};
    for (const x of [...songs, ...albums]) x.stand = (p[x.key] || '').split('|')[0].replace(/>.*/, '').replace('neu', 'wartet');
    return {songs, albums};
  },
  pic: (i, m) => h('img', {src: 'https://archive.org/' + (Logic.freeArt(m) ? 'download/' + i.key.split('/')[0] + '/' + Logic.freeArt(m).split('/').map(encodeURIComponent).join('/') : 'services/img/' + i.key.split('/')[0]), alt: '', loading: 'lazy', referrerPolicy: 'no-referrer'}),
  row(i, run) { return h('button', {className: 'set free', onclick: run}, this.pic(i), h('span', {}, h('b', {}, i.titel), h('small', {}, freeLine(i)))); },
  async open(i) {
    const a = i.h || i;
    try { a.m = a.m || await this.get('/metadata/' + a.key); } catch { return toast('Das Internet Archive antwortet nicht.'); }
    const m = a.m.metadata || {}, t = this.text, live = a.art === 'Konzert', date = t(m.date) || String(a.jahr || ''), cc = /creativecommons\.org\/licenses\/([a-z-]+)/.exec(t(m.licenseurl));
    const facts = [[live ? 'Aufgenommen' : 'Veröffentlicht', /^\d{4}-\d\d-\d\d/.test(date) ? date.slice(0, 10).split('-').reverse().join('.') : date], ['Ort', [t(m.venue), t(m.coverage)].filter(Boolean).join(', ')], ['Label', t(m.publisher)], ['Stil', live ? '' : t(m.subject).slice(0, 90)], ['Freigabe', cc ? 'Creative Commons ' + cc[1].toUpperCase() : live ? 'Vom Künstler freigegebenes Konzert' : 'Creative Commons']].filter(f => f[1]);
    const about = new DOMParser().parseFromString(t(m.description), 'text/html').body.textContent.trim(), all = this.tracks(a), go = x => { d.close(); this.target(x); };
    const d = panel(i.titel, h('div', {className: 'freehead'}, this.pic(i, a.m), h('div', {}, h('p', {}, [i.von, i.file && i.album].filter(Boolean).join(' · ')), ...facts.map(f => h('p', {className: 'mute'}, f[0] + ': ' + f[1])), !live && about && h('p', {className: 'mute'}, about.slice(0, 220) + (about.length > 220 ? '…' : '')))),
      h('div', {className: 'head'}, i.file && pill('Dieses Lied laden', () => go(i), true), pill(live ? 'Ganzes Konzert laden' : 'Ganzes Album laden', () => go(a), !i.file)),
      h('div', {className: 'rows'}, ...all.map(x => h('button', {className: 'set', title: 'Laden', onclick: () => go(x)}, h('span', {}, x.titel), h('small', {}, x.dauer)))));
  },
  /** Where to: the library, or one of the playlists. */
  async target(i) {
    const l = await items('includeItemTypes=Playlist&sortBy=DateLastContentAdded&sortOrder=Descending').catch(() => null);
    if (!l) return failed();
    menu(`„${i.titel}“ laden`, 'Oder gleich in eine Playlist einfügen:', [['In die Bibliothek', () => this.load(i), 'ok'], ...l.map(p => [p.Name, () => this.load(i, p.Id)])]);
  },
  async load(i, playlist) { // the order lies in the user's display preferences; the service picks up those of administrators
    try {
      if (!(await api('/Users/Me')).Policy.IsAdministrator) return toast('Das darf nur ein Administrator.');
      const d = await api(this.path());
      d.CustomPrefs = {...d.CustomPrefs, [i.key]: `neu${playlist ? '>' + playlist.replace(/-/g, '') : ''}|${i.titel}`};
      if (await change('POST', this.path(), 'Wird auf den Server geladen.', d)) i.stand = 'wartet';
    } catch { failed(); }
  },
};
const pill = (label, onclick, on, ic) => h('button', {className: 'pill' + (on ? ' on' : ''), ariaPressed: on == null ? null : String(!!on), onclick}, ic && svg(ic), label);
const length = m => m < 60 ? m + ' Min.' : Math.floor(m / 60) + ' Std. ' + (m % 60 ? m % 60 + ' Min.' : '');
const meta = i => [i.ProductionYear, Logic.fsk(i.OfficialRating) && h('span', {className: 'fsk'}, Logic.fsk(i.OfficialRating)), i.RunTimeTicks && i.Type !== 'Series' && length(Math.round(i.RunTimeTicks / TICKS / 60)), i.CommunityRating && '★ ' + i.CommunityRating.toFixed(1).replace('.', ','), ...Logic.genreNames(i.Genres || []).slice(0, 3)]
  .filter(Boolean).flatMap((x, k) => k ? [' · ', x] : [x]);
/** Round switch: on the list / seen. */
function flag(i, label, ic, on, path) {
  const b = icon(ic, label, async () => {
    set(!on);
    try { await api(`${path}/${i.Id}?userId=${S.user}`, {method: on ? 'POST' : 'DELETE'}); } catch { set(!on); toast('Das hat nicht geklappt.'); }
  });
  const set = x => { on = x; b.classList.toggle('on', on); b.ariaPressed = String(on); };
  set(on); return b;
}
const liked = i => flag(i, 'Favorit', /^(Music|Playlist|Audio)/.test(i.Type) ? 'heart' : 'plus', !!(i.UserData || {}).IsFavorite, '/UserFavoriteItems');
/** The episode to go on with. Jellyfin sorts an OVA without a number first: it only counts when no regular episode is left. */
async function upNext(id) {
  const e = (await api(`/Shows/NextUp?userId=${S.user}&seriesId=${id}&limit=1${FIELDS}`)).Items[0];
  return e && !e.ParentIndexNumber && !at(e) && (await episodes(id)).find(x => x.ParentIndexNumber && !x.UserData.Played) || e;
}
/** Plays a film, or the episode of a series that is up next. */
async function playNow(i) {
  if (i.Type !== 'Series') return Video.play(i, at(i));
  try { const e = await upNext(i.Id) || (await episodes(i.Id))[0]; e ? Video.play(e, at(e)) : open(i); } catch { toast('Der Server antwortet nicht.'); }
}

// ------------------------------------------------------------------ settings lines and panels
const line = (title, note, control) => h('label', {className: 'set'}, h('span', {}, title, note && h('small', {}, note)), control);
const select = (value, list, onchange) => { const s = h('select', {onchange: () => onchange(s.value)}, ...list.map(([v, t]) => h('option', {value: v}, t))); s.value = value; return s; };
const part = (title, ...lines) => h('section', {className: 'part'}, title && h('h2', {}, title), h('div', {}, ...lines));
/** Panel over the page. `menu`: rows [label, action, class]; `ask`: a question; `enter`: one line of text. */
function panel(title, ...body) {
  const d = h('dialog', {onclose: () => d.remove(), onclick: e => { if (e.target === d) d.close(); }}, h('div', {}, h('h2', {}, title), ...body));
  document.body.append(d); d.showModal();
  return d;
}
function menu(title, note, rows) {
  const d = panel(title, note && h('p', {}, note), h('div', {className: 'rows'}, ...rows.filter(Boolean).map(([t, run, tone]) => h('button', {className: 'set ' + (tone || ''), onclick: () => { d.close(); run(); }}, t))));
}
function ask(title, text, yes, run) {
  const d = panel(title, h('p', {}, text), h('div', {className: 'head'}, pill('Abbrechen', () => d.close()), pill(yes, () => { d.close(); run(); }, true)));
}
function enter(title, {note, hint = '', value = '', type = 'text', max = 80, yes = 'Speichern', empty, check = () => ''}, run) {
  const f = h('input', {className: 'field', type, value, placeholder: hint, maxLength: max, required: !empty, ariaLabel: title, autocomplete: type === 'password' ? 'new-password' : 'off'}), bad = h('p', {className: 'bad', role: 'alert'});
  const d = panel(title, note && h('p', {}, note), h('form', {onsubmit: e => {
    e.preventDefault();
    const t = type === 'password' ? f.value : f.value.trim(), no = !t && !empty ? 'Bitte etwas eingeben.' : check(t);
    if (no) { bad.textContent = no; return; }
    d.close(); run(t);
  }}, f, bad, h('div', {className: 'head'}, h('button', {type: 'button', className: 'pill', onclick: () => d.close()}, 'Abbrechen'), h('button', {className: 'pill on'}, yes))));
  f.focus();
}
/** Opens Jellyfin's own web page in the normal browser; the shells pass _blank links on. */
const web = path => h('a', {href: `${S.server}/web/#/${path}`, target: '_blank', rel: 'noopener'}).click();
/** Signs in another device that shows a code. */
const quick = () => enter('Quick Connect', {note: 'Gib den 6-stelligen Code ein, den das andere Gerät beim Anmelden zeigt.', hint: '000000', max: 7, yes: 'Freigeben', check: t => /^\d{6}$/.test(t.replace(/\s/g, '')) ? '' : 'Der Code besteht aus genau 6 Ziffern.'}, async t => {
  try { toast(await api('/QuickConnect/Authorize?code=' + t.replace(/\s/g, ''), {method: 'POST'}) === false ? 'Code ungültig oder abgelaufen.' : 'Gerät angemeldet.'); }
  catch (e) { toast(e.status === 400 || e.status === 404 ? 'Code ungültig oder abgelaufen.' : e.status ? 'Quick Connect ist auf dem Server ausgeschaltet.' : 'Server nicht erreichbar.'); }
});

/** The hit of the search whose name fits best, large above the lists. */
function bestHit(i, songs) {
  const kind = {MusicArtist: 'Künstler', Movie: 'Film', Series: 'Serie', MusicAlbum: 'Album', Audio: 'Lied', Playlist: 'Playlist', Episode: 'Folge'}[i.Type];
  const note = i.Type === 'Audio' ? (i.Artists || []).join(', ') : i.Type === 'Episode' ? `${i.SeriesName || ''} S${i.ParentIndexNumber ?? '?'} F${i.IndexNumber ?? '?'}` : /^(Movie|Series|MusicAlbum)$/.test(i.Type) ? sub(i) : '';
  return h('section', {className: 'lead'}, h('h2', {}, 'Bester Treffer'), h('button', {className: 'best', oncontextmenu: e => { e.preventDefault(); itemMenu(i); }, onclick: () => i.Type === 'Audio' ? Music.start([i, ...songs], 0) : open(i)},
    img(i.Type === 'Episode' ? wide(i) : poster(i)), h('span', {}, h('b', {}, i.Name), h('small', {}, [kind, note].filter(Boolean).join(' · ')))));
}

// ------------------------------------------------------------------ pages: each returns its elements
const byName = 'sortBy=SortName', SORT = {Name: byName, Neu: 'sortBy=DateCreated&sortOrder=Descending', Bewertung: 'sortBy=CommunityRating&sortOrder=Descending'};
const pages = {
  async music(tab, sort = 'Name') {
    const tabs = ['Übersicht', 'Lieder', 'Alben', 'Künstler', 'Playlists', 'Genres', 'Musikvideos', 'Hörbücher', 'Radio', ...(shell ? ['Podcasts'] : []), 'Offline'], scope = tab === 'Offline' || tab === 'Podcasts' ? '' : await musicScope();
    tab = tabs.includes(tab) ? tab : tabs[0];
    const go = (...p) => { location.hash = '#/music/' + p.map(encodeURIComponent).join('/'); }, all = async () => { const l = await Taste.songs('sortBy=Random&limit=300').catch(() => null); l ? Music.start(l, 0, true) : toast('Der Server antwortet nicht.'); };
    const frame = (n, ...el) => [h('div', {className: 'head'}, h('h1', {}, 'Musik'), h('small', {}, n || ''), ...tabs.map(k => pill(k, () => go(k), k === tab))), ...el.flat()];
    if (tab === 'Offline') return frame(Offline.map.size, Offline.page());
    if (tab === 'Lieder') return frame(0, await songPage(scope));
    if (tab === 'Radio') return frame(0, radioPage());
    if (tab === 'Podcasts') return frame(0, Podcasts.tab());
    if (tab === 'Übersicht') {
      const rows = rowOrder(MUSIC_ROWS, 'musicRows').filter(k => rowOn(k, 'musicHidden'));
      return frame(0, h('div', {className: 'head'}, pill('Alles mischen', all, true, 'shuffle'), pill('Klang-Reise', journeyPanel, null, 'play')), ...await Promise.all(rows.map(k => MUSIC_ROWS[k][1](scope))));
    }
    if (tab === 'Genres') { const l = Logic.genreGroups((await api(`/MusicGenres?userId=${S.user}&${byName}`)).Items); return frame(l.length, h('div', {className: 'head'}, ...l.map(g => pill(g.name, () => { location.hash = `#/genre/Audio/${g.ids.join(',')}/${encodeURIComponent(g.name)}`; })))); }
    if (tab === 'Hörbücher') { const l = await items(`includeItemTypes=AudioBook&${byName}`), on = l.filter(i => at(i) > 0); return frame(l.length, row('Weiterhören', on, 'square'), grid(l, 'square')); }
    const by = {...SORT, Künstler: 'sortBy=AlbumArtist,SortName', Jahr: 'sortBy=ProductionYear,SortName&sortOrder=Descending'}, sorts = {Alben: ['Name', 'Neu', 'Künstler', 'Jahr'], Playlists: ['Name', 'Neu'], Musikvideos: ['Name', 'Neu']}[tab] || [];
    const type = {Alben: 'MusicAlbum' + '&' + by[sort] + scope, Playlists: 'Playlist&' + by[sort], Musikvideos: 'MusicVideo&' + by[sort]}[tab], list = type ? await items('includeItemTypes=' + type) : (await api(`/Artists/AlbumArtists?userId=${S.user}&${byName}${scope}&fields=SortName`)).Items;
    const cards = grid(list, tab === 'Musikvideos' ? 'wide still' : 'square', tab === 'Musikvideos' && (i => Video.queue(list, list.indexOf(i))));
    return frame(list.length, h('div', {className: 'head'}, ...sorts.map(k => pill(k, () => go(tab, k), k === sort)), (!type || sort === 'Name') && toLetter(list, cards), tab === 'Playlists' && pill('Neue Playlist', () => toPlaylist([]), null, 'plus'), tab === 'Musikvideos' && list.length > 0 && pill('Alle zufällig abspielen', () => Video.queue(Logic.shuffle([...list]), 0), true, 'shuffle')), cards);
  },

  async mix(k) {
    const r = String(k).startsWith('rule-') && Taste.rules().find(x => 'rule-' + x.id === k);
    const m = r ? [r.name, Logic.ruleText(r), '', '#2B5BE0', '#7A3BD6'] : k === 'week' ? ['Mix der Woche', 'Neu für dich, jede Woche frisch', '', '#1E8C6E', '#1E6BD0'] : k === 'day' ? ['Mix zur Tageszeit', Logic.greeting(Taste.part()), '', '#E0A82B', '#C0266B'] : MIXES[k] || MIXES[0];
    const l = r ? await Taste.songs(Logic.ruleQuery(r)) : k === 'week' || k === 'day' ? await Taste.mix(k) : await Taste.songs(m[2]), t = tile(m[0], '', m.slice(3), () => Music.start(l, 0)); t.inert = true;
    if ((r ? Logic.ruleQuery(r) : m[2]).includes('sortBy=Random')) Taste.order(l); // often skipped songs to the end
    return [h('section', {className: 'album'}, t, h('div', {}, h('h1', {}, m[0]), h('p', {}, m[1]), h('p', {className: 'mute'}, [l.length + ' Titel', dur(l)].filter(Boolean).join(' · ')), h('div', {className: 'head'}, pill('Abspielen', () => Music.start(l, 0), true, 'play'), pill('Zufall', () => Music.start(l, 0, true), null, 'shuffle'), l.length > 0 && pill('Als Playlist speichern', () => toPlaylist(l.map(x => x.Id)), null, 'plus'), r && pill('Regeln ändern', () => Taste.editRule(r))))), trackList(l)];
  },

  async genre(type, id, name) {
    if (type !== 'Audio') { const l = await items(`includeItemTypes=Movie,Series&genreIds=${id.replaceAll(',', '%7C')}&${SORT.Bewertung}`); return [h('div', {className: 'head'}, h('h1', {}, name), h('small', {}, l.length)), grid(l, 'poster')]; }
    const scope = await musicScope(), [l, a] = await Promise.all([Taste.songs(`genreIds=${id.replaceAll(',', '%7C')}&sortBy=Random&limit=200`), items(`includeItemTypes=MusicAlbum&genreIds=${id.replaceAll(',', '%7C')}&${byName}${scope}`)]);
    return [h('div', {className: 'head'}, h('h1', {}, name), h('small', {}, [a.length === 1 ? '1 Album' : a.length > 1 && a.length + ' Alben', l.length === 1 ? '1 Lied' : (l.length < 190 ? l.length : 'viele') + ' Lieder'].filter(Boolean).join(' · ')), pill('Zufall', () => Music.start(l, 0, true), true, 'shuffle')), a.length > 0 && row('Alben', a, 'square'), h('h2', {}, 'Lieder'), trackList(l.slice(0, 60))];
  },

  async search() {
    const out = h('div'), box = h('input', {type: 'search', className: 'field', placeholder: 'Filme, Serien, Musik', ariaLabel: 'Suche', value: S.term || '', oninput: () => run()});
    let ix, n = 0, mode = 'lib';
    const tabs = h('div', {className: 'head'}), tab = () => tabs.replaceChildren(...[['Bibliothek', 'lib'], ['Neu', 'new'], ['Berater', 'ask']].map(([t, v]) => pill(t, () => { mode = v; box.placeholder = v === 'ask' ? 'z. B. lustiger Film unter 100 Minuten' : 'Filme, Serien, Musik'; tab(); run(); if (v === 'ask') box.focus(); }, mode === v)));
    const advise = async () => {
      const wish = box.value.trim(), g = ++n;
      if (!wish) return;
      out.replaceChildren(h('p', {className: 'mute', role: 'status'}, loopCanvas(LoopLogic.TINY, LoopLogic.THINK), 'Ich suche in deiner Sammlung …'));
      const a = await Ai.advise(wish, genres.map(x => x.Name)).catch(() => ({hits: [], note: 'Keine Verbindung zum Server.'}));
      if (g === n) out.replaceChildren(...[a.note && h('p', {className: 'mute', role: 'status'}, a.note), h('div', {className: 'rows'}, ...a.hits.map(x => Ai.hit(x)))].filter(Boolean));
    };
    box.onkeydown = e => { if (e.key === 'Enter' && mode === 'ask') { e.preventDefault(); if (!e.repeat) advise(); } };
    let genres = []; // the page does not wait for them
    api(`/Genres?userId=${S.user}&includeItemTypes=Movie,Series&${byName}`).then(r => { genres = r.Items; if (!box.value.trim()) refresh(); }, () => {});
    const again = t => pill(t, () => { box.value = t; run(); });
    const start = () => [(S.said || []).length && h('section', {}, h('h2', {}, 'Zuletzt gesucht'), h('div', {className: 'head'}, ...S.said.map(again), icon('close', 'Verlauf löschen', () => { S.said = []; save(); route(); }))), genres.length && h('section', {}, h('h2', {}, 'Genres'), h('div', {className: 'head'}, ...Logic.genres(genres).map(g => pill(g.name, () => { location.hash = `#/genre/Video/${g.ids.join(',')}/${encodeURIComponent(g.name)}`; }))))].filter(Boolean);
    out.addEventListener('click', () => { const t = box.value.trim(); if (t.length > 1 && mode !== 'ask') { S.said = [t, ...(S.said || []).filter(x => x !== t)].slice(0, 8); save(); } }, true); // remembered once a hit was opened
    const age = Kids.max, who = S.token, wrote = pages.wrote;
    if (!pages.ix || Date.now() - pages.ixAt > 6e5) musicScope().then(scope => Promise.all([scope ? api(`/UserViews?userId=${S.user}`).then(r => Promise.all(r.Items.filter(v => v.CollectionType === 'music' && /playlist/i.test(v.Name)).map(v => items('includeItemTypes=Audio&parentId=' + v.Id)))).then(x => x.flat(), () => []) : [], // songs that only live there
      items('includeItemTypes=Movie,Series&collapseBoxSetItems=false'), items('includeItemTypes=MusicAlbum,Audio' + scope), items('includeItemTypes=Playlist'), api(`/Artists/AlbumArtists?userId=${S.user}`).then(r => r.Items.map(i => ({...i, Type: 'MusicArtist'})))]) // artists from everywhere, like the songs
      .then(([more, ...l]) => { // a large answer (11 MB for 8000 songs): good for ten minutes
        if (age !== Kids.max || who !== S.token) return; // asked for someone else
        ix = pages.ix = Logic.index([...l.flat(), ...Logic.extra(l.flat(), more)]); pages.ixAt = wrote === pages.wrote ? Date.now() : 0; refresh();
      }).catch(() => { pages.ixAt = 0; if (!ix && mode !== 'ask') out.replaceChildren(h('p', {className: 'mute'}, 'Der Server antwortet nicht.')); }));
    // never over the advisor's answer, and hits that are on the screen stay where they are: a fresh index counts from the next letter on
    const refresh = () => { if (mode === 'lib' && !out.querySelector('.hits section')) run(); };
    const run = () => {
      const q = S.term = box.value.trim(), g = ++n;
      if (mode === 'ask') return out.replaceChildren(...(q ? [h('div', {className: 'head'}, pill('Vorschlagen', advise, true))] : [])); // asks only on demand
      if (!q) return out.replaceChildren(...start());
      if (mode === 'new') { // tab "Neu": only what is not on the server yet
        out.replaceChildren(h('p', {className: 'mute'}, 'Sucht kostenlose Musik im Internet …'));
        return setTimeout(async () => {
          if (g !== n) return;
          const l = await Free.find(q).catch(() => null);
          if (g !== n) return;
          const part = (t, x) => x.length && h('section', {}, h('h2', {}, t), ...x.map(i => Free.row(i, () => Free.open(i)))), r = l && [part('Lieder', l.songs), part('Alben und Konzerte', l.albums)].filter(Boolean);
          out.replaceChildren(...(r && r.length ? r : [h('p', {className: 'mute'}, l ? 'Nichts Kostenloses gefunden. Bekannte Hits gibt es dort selten, freie Künstler und Konzerte schon.' : 'Das Internet Archive antwortet nicht.')]));
        }, 600);
      }
      if (!ix) return out.replaceChildren(h('p', {className: 'mute'}, 'Suche wird vorbereitet'));
      const all = [['Movie', 'Series'], ['Audio'], ['MusicAlbum', 'Playlist'], ['MusicArtist']].map(t => Logic.search(ix, q, t, 200));
      const top = Logic.best(all.flat(), q), [films, songs, albums, artists] = all.map((l, k) => l.filter(i => i !== top).slice(0, k === 1 ? 12 : 20));
      const r = [top && bestHit(top, songs), row('Filme und Serien', films, 'poster'), row('Alben und Playlists', albums, 'square'), row('Künstler', artists, 'square'), songs.length && h('section', {className: 'list'}, h('h2', {}, 'Lieder'), ...songs.map((t, i) => trackRow(t, () => Music.start(songs, i))))].filter(Boolean);
      const found = h('div', {className: 'hits'}, ...r);
      out.replaceChildren(r.length ? found : h('p', {className: 'mute'}, 'Keine Treffer.'));
      if (q.length > 2) setTimeout(async () => { // episodes: too many for the index, the server looks for them
        if (g !== n) return;
        const said = quoted(q, () => g === n);
        const [e, who] = await Promise.all([items(`includeItemTypes=Episode&isMissing=false&limit=16&searchTerm=${encodeURIComponent(q)}`).catch(() => []), api(`/Persons?userId=${S.user}&searchTerm=${encodeURIComponent(q)}&limit=16`).then(x => x.Items, () => [])]);
        if (g === n && (e.length || who.length)) { // always behind what is there, which keeps its place; so an episode is shown large only if nothing else was found
          const b = r.length ? null : Logic.best(e, q);
          found.append(...[b && bestHit(b, []), row('Folgen', e.filter(i => i !== b), 'wide still'), strip('Personen', who.map(p => circle({...p, PrimaryImageTag: (p.ImageTags || {}).Primary})))].filter(Boolean)); out.replaceChildren(found);
        }
        const scenes = await said; // last, below all the others
        if (g === n && scenes) { const none = !found.children.length && !scenes.querySelector('.card') && h('p', {className: 'mute'}, 'Keine Treffer.'); found.append(scenes); out.replaceChildren(...[none, found].filter(Boolean)); }
      }, 300);
    };
    if (pages.ix) ix = pages.ix;
    run(); // the last one at once, the fresh one when it is here
    tab();
    setTimeout(() => box.focus());
    return [box, tabs, out];
  },

  admin: (...arg) => Admin.page(...arg),
  history: which => Past.page(which),
  dj: () => DjPage.page(),
  downloads: () => Films.page(),
  pod: (...arg) => Podcasts.page(...arg),

  async settings() {
    const admin = await Admin.allowed();
    const choice = (k, title, list, note) => line(title, note, select(opt(k), list, v => put(k, typeof DEFAULTS[k] === 'number' ? +v : v)));
    const toggle = (k, title, note) => { const c = h('input', {type: 'checkbox', className: 'switch', checked: opt(k), onchange: () => put(k, c.checked)}); return line(title, note, c); };
    const SKIP = [['button', 'Knopf zeigen'], ['auto', 'Automatisch'], ['off', 'Aus']];
    const langs = first => [['', first], ['de', 'Deutsch'], ['en', 'Englisch'], ['ja', 'Japanisch'], ['fr', 'Französisch'], ['es', 'Spanisch'], ['it', 'Italienisch'], ['tr', 'Türkisch'], ['ar', 'Arabisch']];
    const none = h('p', {className: 'mute', role: 'status', hidden: true}, 'Dazu gibt es keine Einstellung.');
    const find = h('input', {type: 'search', className: 'field', placeholder: 'Einstellung suchen', ariaLabel: 'Einstellung suchen', oninput() {
      const words = this.value.split(/\s+/).map(Logic.fold).filter(Boolean), parts = [...this.parentNode.querySelectorAll('.part')];
      for (const p of parts) {
        const rows = [...p.querySelectorAll('.set')], head = Logic.fold(p.querySelector('h2').textContent);
        for (const r of rows) { const t = head + ' ' + Logic.fold(r.textContent); r.hidden = !words.every(w => t.includes(w)); }
        p.hidden = rows.every(r => r.hidden);
      }
      none.hidden = parts.some(p => !p.hidden);
    }});
    return [h('div', {className: 'settings'}, h('h1', {}, 'Einstellungen'), find, none,
      part('Video', choice('quality', 'Qualität', [[-1, 'Automatisch'], [0, 'Original'], [1080, 'Bis 1080p'], [720, 'Bis 720p'], [480, 'Bis 480p']], 'Automatisch misst unterwegs die Leitung. Kleiner hilft bei langsamer Verbindung, der Server rechnet dann um'),
        choice('audio', 'Audiosprache', langs('Wie am Server eingestellt')),
        choice('subs', 'Untertitel', [['', 'Wie am Server eingestellt'], ['forced', 'Nur erzwungene'], ['always', 'Immer'], ['off', 'Aus']]),
        choice('subLang', 'Untertitelsprache', langs('Egal'), 'Gilt für „Nur erzwungene“ und „Immer“'),
        choice('subSize', 'Größe der Untertitel', [['s', 'Klein'], ['', 'Normal'], ['l', 'Groß'], ['xl', 'Sehr groß']]),
        choice('subColor', 'Farbe der Untertitel', [['', 'Weiß'], ['yellow', 'Gelb']]),
        choice('subBack', 'Hintergrund der Untertitel', [['', 'Abgedunkelt'], ['none', 'Keiner'], ['solid', 'Schwarz']]),
        choice('subPos', 'Position der Untertitel', [['', 'Unten'], ['high', 'Etwas höher'], ['top', 'Oben']]),
        toggle('echo', 'Untertitel beim Zurückspringen', 'Zeigt für die Stelle, zu der du zurückspringst, was gesagt wurde'),
        toggle('autoplay', 'Nächste Folge automatisch', 'Am Ende einer Folge startet die nächste von allein'),
        choice('still', '„Schaust du noch?“', [[2, 'Nach 2 Folgen'], [4, 'Nach 4 Folgen'], [6, 'Nach 6 Folgen'], [0, 'Nie']], 'Fragt nach, wenn so lange niemand etwas gedrückt hat'),
        choice('jump', 'Springen im Film', [5, 10, 15, 30].map(n => [n, n + ' Sekunden'])),
        choice('intro', 'Intro überspringen', SKIP),
        line('Rückblick überspringen', null, select(opt('recap') || opt('intro'), SKIP, v => put('recap', v))),
        choice('outro', 'Abspann überspringen', SKIP),
        choice('autoGb', 'Platz für automatisch geladene Folgen', [5, 10, 20, 50, 100].map(n => [n, n + ' GB']), 'Automatisch laden schaltest du bei jeder Serie unter „Mehr“ ein')),
      part('Musik', h('button', {className: 'set', onclick: () => Dj.open()}, h('span', {}, 'DJ', h('small', {}, 'Spielt aus deiner Sammlung und erzählt')), svg('fwd')), choice('jumpBook', 'Springen im Hörbuch', [10, 15, 30, 60].map(n => [n, n + ' Sekunden']), 'Auch in Podcasts'),
        line('Musikqualität', 'Kleiner spart unterwegs Daten, der Server rechnet dann um', select(opt('song'), [[0, 'Original'], [320, 'Hoch (320 kbit/s)'], [192, 'Mittel (192 kbit/s)'], [128, 'Klein (128 kbit/s)']], v => { put('song', +v); Music.els[1].track = null; })), // the next song may lie ready in the old one
        choice('fade', 'Überblenden', [...new Set([0, 2, 4, 6, 8, 12, opt('fade')])].sort((a, b) => a - b).map(n => [n, n ? n + ' Sekunden' : 'Aus']), 'Nie innerhalb eines Albums, dort geht es immer lückenlos weiter'),
        !!S.djOwnSeen && choice('djVoice', 'Stimme des DJs', [['own', 'Eigene Stimme (kostenlos)'], ['gemini', 'Google Gemini']], 'Die eigene Stimme kommt von deinem Server und spricht dann allein; hat er keine, übernimmt Gemini oder dein Gerät'),
        choice('djTells', 'DJ erzählt', DjLogic.TELLS.map((t, i) => [i, t]), 'Etwas über das Lied, während es beginnt. Dafür gehen Titel und Künstler an Wikipedia, mit Gemini-Schlüssel auch kurze Auszüge der Artikel an Google'),
        choice('gain', 'Gleiche Lautstärke', [['', 'Aus'], ['track', 'Jedes Lied'], ['album', 'Ganzes Album']], 'Laute Lieder werden leiser'),
        h('button', {className: 'set', onclick: soundPanel}, h('span', {}, 'Klang', h('small', {}, 'Equalizer mit fünf Reglern')), svg('fwd')),
        Out.can() && h('button', {className: 'set', onclick: () => Out.panel()}, h('span', {}, 'Ausgabegerät', h('small', {}, 'Lautsprecher oder Kopfhörer für den Ton von Fire Free')), svg('fwd')),
        toggle('similar', 'Danach ähnliche Titel', 'Nach der Warteschlange läuft ein passender Mix weiter'),
        !!shell && toggle('news', 'Neues von deinen Künstlern', 'Fragt einmal in der Woche Deezer nach neuen Alben und Singles. Dorthin gehen nur Künstlernamen, auch für ähnliche Künstler bei „Passt dazu“'),
        h('button', {className: 'set', onclick: () => enter('Gemini-Schlüssel', {note: 'Damit übersetzt Google Gemini Liedtexte und Untertitel, berät bei der Filmwahl, beantwortet Fragen zum Film macht den DJ gesprächiger und gibt ihm eine natürliche Stimme. Den kostenlosen Schlüssel gibt es bei aistudio.google.com. Gesendet werden je nach Funktion Liedzeilen, Untertitel, Titel, Künstler, Darsteller, Genres und dein Wunsch oder deine Frage; beim DJ, was du ihm sagst, die Genres und bis zu 250 Künstler deiner Sammlung, das laufende Lied und, wenn Gemini spricht, seine Sätze. Nie Serveradresse oder Anmeldung. Leer lassen schaltet es aus.', type: 'password', max: 200, empty: true}, k => { S.gemini = k.trim(); save(); route(); })}, h('span', {}, 'Gemini', h('small', {}, S.gemini ? 'An' : 'Aus, Liedtexte übersetzt Google')), svg('fwd')),
        line('Einschlaftimer', 'Hält Musik und Video nach dieser Zeit an', select(sleep.min, [[0, 'Aus'], [15, '15 Minuten'], [30, '30 Minuten'], [45, '45 Minuten'], [60, '1 Stunde'], [90, '1½ Stunden']], v => sleep(+v))),
        h('button', {className: 'set', onclick: () => Alarm.panel()}, h('span', {}, 'Wecker', h('small', {}, opt('alarm') ? `${opt('alarm')} Uhr · ${Alarm.days[opt('alarmDays')]}` : 'Aus')), svg('fwd'))),
      part('Kinder und Spoiler', line('Altersfreigabe', 'Zeigt nur Filme und Serien bis zu diesem Alter. Lockern geht nur mit der PIN.', select(Kids.max, Kids.LEVELS, v => Kids.set(+v))),
        S.pin && h('button', {className: 'set', onclick: () => Kids.change()}, h('span', {}, 'PIN ändern'), svg('fwd')),
        toggle('spoiler', 'Spoilerschutz', 'Ungesehene Folgen: unscharfes Bild, keine Beschreibung')),
      part('Darstellung', h('div', {className: 'set'}, h('span', {}, 'Größe'), ...sizer()), h('button', {className: 'set', onclick: () => rowPanel('Reihen der Startseite', ROWS, 'rows', 'hidden')}, h('span', {}, 'Reihen der Startseite', h('small', {}, 'Ein- und ausschalten, sortieren')), svg('fwd')),
        h('button', {className: 'set', onclick: () => rowPanel('Reihen der Musik', MUSIC_ROWS, 'musicRows', 'musicHidden')}, h('span', {}, 'Reihen der Musik', h('small', {}, 'Die Übersicht: ein- und ausschalten, sortieren')), svg('fwd')),
        h('button', {className: 'set', onclick: tmdbKey}, h('span', {}, 'TMDB-Schlüssel', h('small', {}, 'Für die Reihen Top 10 Filme und Serien')), svg('fwd')),
        toggle('clip', 'Trailer im Hintergrund', 'Spielt auf der Seite eines Titels seinen Trailer, wenn der Server einen hat'), toggle('clipSound', 'Trailer mit Ton'),
        toggle('theme', 'Titelmusik', 'Spielt auf der Seite eines Films oder einer Serie leise deren Musik, wenn es sie gibt'), toggle('slides', 'Großes Bild wechselt', 'Die Startseite zeigt alle neun Sekunden einen anderen Titel')),
      part('Konto', h('div', {className: 'set'}, h('span', {}, S.name || '', h('small', {}, S.server.replace(/^https?:\/\//, ''))), h('button', {className: 'pill', onclick: logout}, 'Abmelden')),
        Sync.line(), h('button', {className: 'set', onclick: pickFace}, h('span', {}, 'Profilbild ändern', h('small', {}, 'Sehen alle, die sich an diesem Server anmelden')), svg('fwd')),
        h('button', {className: 'set', onclick: quick}, h('span', {}, 'Quick Connect', h('small', {}, 'Ein anderes Gerät mit seinem Code anmelden')), svg('fwd')),
        admin && h('a', {className: 'set', href: '#/admin'}, h('span', {}, 'Server verwalten', h('small', {}, 'Bibliotheken, Benutzer, Plugins, Aufgaben')), svg('fwd'))),
      part('Zusatzdienst', h('button', {className: 'set', onclick: () => Ext.settings()}, h('span', {}, 'Adresse', h('small', {}, (S.ext || {})[S.server] || 'Automatisch: ' + Ext.base)), svg('fwd'))),
      part('App', Tray.can() && toggle('tray', 'Beim Schließen weiterlaufen', 'Die Musik spielt weiter, Fire Free sitzt neben der Uhr'), toggle('updates', 'Automatisch nach Updates suchen', 'Einmal am Tag bei GitHub'), h('button', {className: 'set', onclick: () => Update.check(true)}, h('span', {}, 'Jetzt nach Updates suchen', h('small', {}, 'Fire Free für ' + DEVICE + ' · Version ' + VERSION)), svg('fwd'))))];
  },

  async item(id) {
    const i = await api(`/Items/${id}?userId=${S.user}`), u = i.UserData || {};
    const fav = liked(i), seen = flag(i, 'Gesehen', 'check', !!u.Played, '/UserPlayedItems');
    if (['MusicAlbum', 'Playlist'].includes(i.Type)) {
      const list = i.Type === 'Playlist', own = list ? (await api(`/Playlists/${id}/Items?userId=${S.user}${TRACKS}`)).Items : await items(`parentId=${id}&includeItemTypes=Audio&sortBy=ParentIndexNumber,IndexNumber,SortName`);
      const order = list && Flow.order(own), l = list && Flow.on(id) && await Promise.race([order, new Promise(ok => setTimeout(ok, 3000))]) || own; // a slow service holds nothing up
      const drop = t => [['Aus dieser Playlist entfernen', async () => { if (await change('DELETE', `/Playlists/${id}/Items?entryIds=${t.PlaylistItemId}`, 'Entfernt')) route(); }, 'bad']];
      const songs = trackList(l, !list, list && drop, list && id);
      if (l === own && list) [...songs.children].forEach((e, k) => dragRow(e, k, async (from, to) => { if (from !== to && await change('POST', `/Playlists/${id}/Items/${l[from].PlaylistItemId}/Move/${to}`)) route(); }));
      const top = album(i, sub(i), l, fav);
      if (list) top.querySelector('.head').append(Flow.choice(id, order, l !== own));
      return [top, songs, list && Fits.box(id, own)];
    }
    if (i.Type === 'MusicArtist') {
      const [l, songs] = await Promise.all([items(`albumArtistIds=${id}&includeItemTypes=MusicAlbum&sortBy=ProductionYear&sortOrder=Descending`), items(`artistIds=${id}&includeItemTypes=Audio&${byName}&limit=500`)]);
      return [album(i, 'Künstler', songs, fav), row('Alben', l, 'square'), row('Auftritte', Logic.guestAlbums(songs, l), 'square'), i.Overview && h('section', {}, h('h2', {}, 'Über ' + i.Name), h('p', {className: 'about'}, prose(i.Overview))), h('section', {}, h('h2', {}, 'Lieder'), trackList(songs))];
    }
    if (i.Type === 'AudioBook') {
      const c = i.Chapters || [], go = s => { Music.start([i], 0); if (s) Music.a.currentTime = s; };
      return [h('section', {className: 'album'}, img(cover(i, 480)), h('div', {}, h('h1', {}, i.Name), h('p', {}, (i.Artists || []).join(', ') || i.AlbumArtist || ''), h('p', {className: 'mute'}, [i.ProductionYear, length(Math.round((i.RunTimeTicks || 0) / TICKS / 60)), c.length && c.length + ' Kapitel'].filter(Boolean).join(' · ')),
        h('div', {className: 'head'}, pill(at(i) ? 'Weiterhören ab ' + Logic.time(at(i)) : 'Anhören', () => go(at(i)), true, 'play'), at(i) > 0 && pill('Von vorn', () => go(0)), fav, seen))), i.Overview && h('p', {className: 'about'}, i.Overview),
        c.length > 0 && h('section', {}, h('h2', {}, 'Kapitel'), ...c.map((x, k) => h('button', {className: 'track hit', onclick: () => go(x.StartPositionTicks / TICKS)}, h('span', {className: 'n'}, k + 1), h('span', {className: 'tt'}, h('b', {}, x.Name || 'Kapitel ' + (k + 1))), h('span', {className: 'time'}, Logic.time(x.StartPositionTicks / TICKS)))))];
    }
    if (!(await Kids.filter([i])).length) return [h('div', {className: 'empty'}, h('h2', {}, 'Dieser Titel ist gesperrt'), h('p', {className: 'mute'}, 'Er passt nicht zur eingestellten Altersfreigabe.'))];
    if (/^(Movie|Series)$/.test(i.Type)) { clip(i); if (!(opt('clip') && opt('clipSound') && i.LocalTrailerCount)) Theme.play(i); }
    if (i.Type === 'Series') {
      const [[eps, holes], next, like, bonus] = await Promise.all([whole(id), upNext(id), api(`/Items/${id}/Similar?userId=${S.user}&limit=14${FIELDS}`).then(r => r.Items, () => []), extras(i)]);
      const now = next || eps.find(e => !e.UserData.Played) || eps[0];
      return [heroBox(i, [now && pill(`${at(now) ? 'Fortsetzen' : 'Abspielen'} · S${now.ParentIndexNumber ?? '?'} F${now.IndexNumber ?? '?'}`, () => Video.play(now, at(now)), true, 'play'), trailerB(i), fav, laterB(i), seen, icon('more', 'Mehr', () => itemMenu(i))], Move.place(i)), ...episodeView(eps, now, undefined, true, holes), castRow(i), ...bonus, row('Ähnliche Serien', like, 'poster')];
    }
    if (i.Type === 'BoxSet') return [heroBox(i, [fav, icon('more', 'Mehr', () => itemMenu(i))]), grid((await items(`parentId=${id}&${byName}`)).map(x => ({...x, inSet: i})), 'poster')];
    const [like, [eps, holes], bonus] = await Promise.all([api(`/Items/${id}/Similar?userId=${S.user}&limit=14${FIELDS}`).then(r => r.Items, () => []), i.Type === 'Episode' && i.SeriesId ? whole(i.SeriesId).catch(() => [[]]) : [[]], extras(i)]);
    return [heroBox(i, [pill(at(i) ? 'Fortsetzen ab ' + Logic.time(at(i)) : 'Abspielen', () => Video.play(i, at(i)), true, 'play'), at(i) > 0 && pill('Von vorn', () => Video.play(i, 0)), trailerB(i), fav, laterB(i), seen, Films.button(i), icon('info', 'Datei und Sprachen', () => fileInfo(i)), icon('more', 'Mehr', () => itemMenu(i))], Move.place(i)), ...episodeView(eps, i, undefined, true, holes), castRow(i), chapterRow(i), ...bonus, row('Ähnliche Titel', like, 'poster')];
  },
};

/** The row of scenes in which these words are said, from the own service; null without one. `still`: the words have not changed. */
async function quoted(words, still) {
  if (words.split(/\s+/).length < 3 || words.length > 200) return null;
  await new Promise(r => setTimeout(r, 200)); // the service wants half a second of quiet
  if (!still()) return null;
  try {
    const r = await Ext.json('/api/zitat?q=' + encodeURIComponent(words) + '&limit=20'), l = r.treffer || [];
    const m = new Map(l.length && still() ? (await items('includeItemTypes=Movie,Episode&collapseBoxSetItems=false&ids=' + [...new Set(l.map(x => x.id))])).map(i => [i.Id, i]) : []);
    const box = row('Szenen', l.filter(x => m.has(x.id)).map(x => {
      const i = m.get(x.id), name = i.SeriesName || i.Name, time = Logic.time(x.stelle);
      return h('button', {className: 'card wide still quote', title: x.text, ariaLabel: `${name}, ab ${time} abspielen: ${x.text}`, onclick: () => Video.play(i, Math.max(0, x.stelle - 2))}, h('span', {className: 'pic'}, img(wide(i))), h('b', {}, name), h('small', {}, [i.SeriesName && sub(i).split(' · ')[0], time].filter(Boolean).join(' · ')), h('q', {}, x.text));
    }));
    if (box) box.classList.add('scenes');
    if (r.gesamt && r.gelesen >= r.gesamt) return box;
    const hint = h('p', {className: 'mute'}, 'Es sind noch nicht alle Titel eingelesen.');
    if (!box) return h('section', {className: 'scenes'}, h('h2', {}, 'Szenen'), hint);
    box.append(hint); return box;
  } catch { return null; }
}
const episodes = id => api(`/Shows/${id}/Episodes?userId=${S.user}&isMissing=false${FIELDS}`).then(r => r.Items);
/** [the episodes, those the server only knows by name and does not have]; the second list is for showing only. */
async function whole(id) {
  const ask = path => api(`${path}userId=${S.user}&isMissing=true&enableImages=false`).then(r => r.Items.filter(i => i.LocationType === 'Virtual'), () => []);
  let [l, missing, shown] = await Promise.all([episodes(id), ask(`/Shows/${id}/Episodes?`), showsMissing()]);
  // an account that hides missing episodes gets none for the series, but each season still lists them
  if (!missing.length && !shown) missing = (await Promise.all([...new Set(l.filter(e => e.ParentIndexNumber > 0 && e.SeasonId).map(e => e.SeasonId))].map(s => ask(`/Items?parentId=${s}&includeItemTypes=Episode&`)))).flat();
  return [l, Logic.gaps(missing, l, Date.now())];
}
let missingOf = {};
/** Jellyfin's own setting of this account, asked once. */
const showsMissing = () => missingOf[S.user] = missingOf[S.user] || api('/Users/Me').then(u => u.Configuration.DisplayMissingEpisodes, () => { missingOf = {}; return false; });

/** Season tabs and the episodes with pictures, opened at `now`; for the series, a single episode and the running video. */
function episodeView(eps, now, play = e => Video.play(e, at(e)), mark = true, holes = []) {
  if (!eps.length) return [];
  const box = h('div', {className: 'episodes'}), extra = e => !e.ParentIndexNumber, seasons = [...new Set([...eps.filter(e => !extra(e)), ...eps.filter(extra)].map(e => e.SeasonId))], tabs = h('div', {className: 'head'});
  const show = s => {
    tabs.replaceChildren(...seasons.map(x => { const e = eps.find(y => y.SeasonId === x); return pill(extra(e) ? 'Extras' : e.SeasonName || 'Staffel ' + e.ParentIndexNumber, () => show(x), x === s); }));
    const list = eps.filter(e => e.SeasonId === s), all = list.every(e => e.UserData.Played);
    if (mark) tabs.append(h('span', {className: 'grow'}), pill('Staffel herunterladen', () => Films.add(list), null, 'save'), pill(all ? 'Staffel ungesehen' : 'Staffel gesehen', () => ask(all ? 'Staffel als ungesehen markieren?' : 'Staffel als gesehen markieren?', `Das gilt für ${list.length} Folgen.`, 'Markieren', async () => { if (await change(all ? 'DELETE' : 'POST', `/UserPlayedItems/${s}?userId=${S.user}`)) route(); }), null, 'check'));
    box.replaceChildren(...Logic.withGaps(list, holes).map(e => holes.includes(e) ? h('p', {className: 'gone'}, `Folge ${e.IndexNumber} fehlt`) : h('button', {className: 'episode' + (veiled(e) ? ' veil' : '') + (e.Id === now.Id ? ' now' : ''), oncontextmenu: x => { x.preventDefault(); if (mark) itemMenu(e); }, onclick: () => play(e)}, h('span', {className: 'pic'}, img(wide(e)), e.UserData.PlayedPercentage > 0 && h('span', {className: 'prog'}, bar(e.UserData.PlayedPercentage)), e.UserData.Played && h('span', {className: 'seen'}, svg('check'))),
      h('span', {}, h('b', {}, (e.IndexNumber == null ? '' : e.IndexNumber + '. ') + e.Name), h('small', {}, length(Math.round((e.RunTimeTicks || 0) / TICKS / 60))), h('p', {}, veiled(e) ? 'Beschreibung ausgeblendet (Spoilerschutz)' : prose(e.Overview))))));
  };
  show(eps.some(e => e.SeasonId === now.SeasonId) ? now.SeasonId : seasons[0]);
  return [tabs, box];
}

function heroBox(i, buttons, cover) {
  const logo = pic(i.Id, 'Logo', (i.ImageTags || {}).Logo, 300);
  return h('div', {className: 'hero'}, img(backdrop(i)), cover, h('div', {}, logo ? h('h1', {}, h('img', {crossOrigin: 'anonymous', alt: i.Name, onload: trim, onerror() { this.onload = this.onerror = null; this.removeAttribute('crossorigin'); this.src = logo; }, src: logo})) : h('h1', {}, i.Name), h('p', {className: 'meta'}, ...meta(i)), h('p', {className: 'text'}, prose(i.Overview)), h('div', {className: 'head'}, ...buttons)));
}
/** Many logos carry an empty border: cut it off, so they line up with the text below. */
function trim() {
  this.onload = null; this.classList.add('in');
  const c = h('canvas', {width: this.naturalWidth, height: this.naturalHeight}), g = c.getContext('2d', {willReadFrequently: true}), {width: w, height: t} = c;
  if (!w || !t) return;
  g.drawImage(this, 0, 0);
  const d = g.getImageData(0, 0, w, t).data;
  let x0 = w, x1 = -1, y0 = t, y1 = -1;
  for (let y = 0; y < t; y++) for (let x = 0; x < w; x++) if (d[(y * w + x) * 4 + 3] > 24) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; y1 = y; }
  if (x1 < 0 || (x1 - x0 + 1 === w && y1 - y0 + 1 === t)) return;
  c.width = x1 - x0 + 1; c.height = y1 - y0 + 1; g.drawImage(this, -x0, -y0); this.src = c.toDataURL();
}
/** The big picture of the start page: changes by itself, waits while it is in use. */
function slides(list) {
  const made = [], box = h('div', {className: 'slides'}), dots = h('div', {className: 'dots'}, ...list.map((i, k) => h('button', {title: i.Name, ariaLabel: i.Name, onclick: () => show(k)})));
  let n = 0;
  const make = k => { if (!made[k]) { const i = list[k]; made[k] = heroBox(i, [pill('Abspielen', () => playNow(i), true, 'play'), liked(i), icon('info', 'Mehr zu ' + i.Name, () => open(i))]); made[k].inert = true; made[k].firstChild.loading = 'eager'; dots.before(made[k]); } return made[k]; };
  const show = k => {
    n = k; make(k); make((k + 1) % list.length);
    requestAnimationFrame(() => { made.forEach((e, x) => { e.classList.toggle('on', x === k); e.inert = x !== k; }); [...dots.children].forEach((d, x) => { d.ariaCurrent = x === k ? 'true' : null; }); });
  };
  box.append(dots); show(0);
  const t = setInterval(() => {
    if (!box.isConnected) return clearInterval(t);
    if (opt('slides') && !document.hidden && !Video.v && scrollY < 200 && !box.matches(':focus-within') && !box.querySelector('.head:hover,.dots:hover') && !matchMedia('(prefers-reduced-motion:reduce)').matches && made[(n + 1) % list.length].firstChild.complete) show((n + 1) % list.length);
  }, 9000);
  return box;
}
const album = (i, line, songs, fav) => h('section', {className: 'album'}, img(cover(i, 480)), h('div', {}, h('h1', {}, i.Name), h('p', {}, line), h('p', {className: 'mute'}, [i.ProductionYear, songs.length + ' Titel', dur(songs)].filter(Boolean).join(' · ')),
  h('div', {className: 'head'}, ...(i.Type === 'Playlist' ? [pill('Abspielen', () => Music.playFrom(i.Id, songs), true, 'play'), modeButton(i.Id)] : [pill('Abspielen', () => Music.start(songs, 0), true, 'play'), pill('Zufall', () => Music.start(songs, 0, true), null, 'shuffle')]), fav, icon('more', 'Mehr', () => itemMenu(i)))));

// ------------------------------------------------------------------ sign-in
function login() {
  const server = h('input', {className: 'field', value: S.server || '', placeholder: '192.168.1.10:8096', inputMode: 'url', autocomplete: 'url'}), name = h('input', {className: 'field', autocomplete: 'username'}), pw = h('input', {className: 'field', type: 'password', autocomplete: 'current-password'});
  const msg = h('p', {className: 'bad', role: 'alert'});
  let wait = 0;
  const reach = async () => {
    const u = Logic.server(server.value);
    if (!u) throw new Error('Bitte die Adresse deines Jellyfin-Servers eingeben.');
    try { await api('/System/Info/Public', {server: u}); } catch { throw new Error('Unter dieser Adresse antwortet kein Jellyfin-Server.'); }
    S.server = u;
  };
  const done = r => { clearInterval(wait); Object.assign(S, {token: r.AccessToken, user: r.User.Id, name: r.User.Name}); save(); location.hash = '#/home'; route(); };
  const guard = f => async e => { e.preventDefault(); clearInterval(wait); msg.textContent = ''; S.token = ''; try { await reach(); await f(); } catch (x) { msg.textContent = x.status === 401 ? 'Name oder Passwort stimmt nicht.' : x.message; } };
  const quick = guard(async () => {
    const q = await api('/QuickConnect/Initiate', {method: 'POST'}).catch(() => { throw new Error('Quick Connect ist auf diesem Server aus.'); });
    code.replaceChildren('Gib diesen Code auf einem angemeldeten Gerät unter Quick Connect ein:', h('strong', {}, q.Code));
    wait = setInterval(async () => {
      if (!code.isConnected) return clearInterval(wait);
      try {
        if (!(await api('/QuickConnect/Connect?secret=' + q.Secret)).Authenticated) return;
        clearInterval(wait);
        done(await api('/Users/AuthenticateWithQuickConnect', {method: 'POST', body: {Secret: q.Secret}}));
      } catch (e) { if (e.status) { clearInterval(wait); code.replaceChildren(); msg.textContent = 'Der Code ist abgelaufen. Fordere einen neuen an.'; } }
    }, 2500);
  });
  const code = h('p', {className: 'code'});
  return h('form', {className: 'login', onsubmit: guard(async () => done(await api('/Users/AuthenticateByName', {method: 'POST', body: {Username: name.value, Pw: pw.value}})))},
    h('h1', {}, 'Anmelden'), h('label', {}, 'Server', server), h('label', {}, 'Name', name), h('label', {}, 'Passwort', pw), msg,
    h('div', {className: 'head'}, h('button', {className: 'pill on'}, 'Anmelden'), h('button', {className: 'pill', type: 'button', onclick: quick}, 'Mit Code anmelden')), code);
}

// ------------------------------------------------------------------ frame
const TABS = [['Start', '#/home'], ['Filme', '#/list/Movie'], ['Serien', '#/list/Series'], ['Musik', '#/music']];
/** Size of everything in percent; kept on this device. */
const SIZES = [70, 80, 90, 100, 110, 125, 150];
function size(step) {
  const now = SIZES.includes(S.size) ? S.size : 90;
  S.size = step == null ? 90 : SIZES[Math.min(SIZES.length - 1, Math.max(0, SIZES.indexOf(now) + step))];
  save(); document.documentElement.style.setProperty('--z', S.size / 100);
  document.querySelectorAll('output.size').forEach(o => { o.value = S.size + ' %'; });
}
size(0);
const sizer = () => [icon('minus', 'Kleiner', () => size(-1)), h('output', {className: 'size', value: S.size + ' %'}), icon('plus', 'Größer', () => size(1))];
/** Pauses everything after that many minutes, 0 = off. */
function sleep(min) {
  clearTimeout(sleep.t); clearInterval(sleep.soft); if (sleep.back) sleep.back(); sleep.min = min; sleep.end = false; sleep.at = Date.now() + min * 60000;
  if (min) sleep.t = setTimeout(() => { // the last 30 seconds get quieter
    Dj.hush(); House.load().catch(() => {}); // is there still something to switch off?
    const l = [...Music.els, Music.air, Karaoke.a, Video.v].filter(Boolean).map(e => [e, e.volume]); let n = 30;
    sleep.back = () => { sleep.back = null; for (const [e, v] of l) e.volume = e === Video.v ? v : Music.volume(e); };
    sleep.soft = setInterval(() => {
      if (--n > 0) { for (const [e, v] of l) e.volume = v * n / 30; return; }
      clearInterval(sleep.soft); sleep.min = 0; House.night(); Music.pause(); if (Video.v) { Group.leave(true); Video.v.pause(); } sleep.back();
    }, 1000);
  }, min * 60000 - 30000);
}
sleep.min = 0;
async function logout() { Films.stop(); await api('/Sessions/Logout', {method: 'POST'}).catch(() => {}); S.token = ''; S.said = []; pages.ix = scoped = null; Admin.reset(); Music.reset(); save(); route(); }
let faceAt = ''; // a new picture has the same address
/** The own profile picture: the middle of any picture as a square, stored only after a look at it. */
function pickFace() {
  h('input', {type: 'file', accept: 'image/jpeg,image/png,image/webp', async onchange() {
    const p = this.files[0] && await createImageBitmap(this.files[0]).catch(() => null);
    if (!p) return this.files[0] && toast('Dieses Bild lässt sich nicht öffnen.');
    const c = h('canvas', {width: 512, height: 512, className: 'newface', ariaLabel: 'Vorschau'}), n = Math.min(p.width, p.height), g = c.getContext('2d');
    g.fillStyle = '#000'; g.fillRect(0, 0, 512, 512); g.drawImage(p, (p.width - n) / 2, (p.height - n) / 2, n, n, 0, 0, 512, 512);
    const d = panel('Profilbild ändern?', c, h('p', {}, 'Dein bisheriges Bild wird auf dem Server ersetzt.'), h('div', {className: 'head'}, pill('Abbrechen', () => d.close()), pill('Ersetzen', () => {
      d.close(); c.toBlob(b => Admin.send('/UserImage?userId=' + S.user, b, () => { faceAt = '&t=' + Date.now(); route(); }), 'image/jpeg', .9);
    }, true)));
  }}).click();
}
function me() {
  Admin.allowed(); // the song menus want to know it without waiting
  const menu = h('div', {id: 'me', popover: 'auto'}, h('b', {}, S.name || ''), h('small', {}, S.server.replace(/^https?:\/\//, '')),
    h('div', {className: 'sizes'}, h('span', {}, 'Größe'), ...sizer()), Group.can() && pill('Gemeinsam schauen', () => { menu.hidePopover(); Group.panel(); }), h('button', {className: 'pill', onclick: () => { menu.hidePopover(); logout(); }}, 'Abmelden'));
  const face = h('button', {className: 'round face', title: 'Profil', ariaLabel: 'Profil', popoverTargetElement: menu}, h('span', {}, (S.name || '?')[0].toUpperCase()), h('img', {alt: '', onerror() { this.remove(); }, src: `${S.server}/UserImage?userId=${S.user}${faceAt}`}));
  return [face, menu];
}
// Windows has no title bar here (windows/FireFree.cs): the page draws the buttons, the empty part at the top moves the window
const shell = (window.chrome || {}).webview;
if (shell) {
  document.body.classList.add('shell');
  document.body.append(h('div', {id: 'win'}, ...[['min', 'Minimieren'], ['max', 'Maximieren'], ['close', 'Schließen']].map(([m, t]) => h('button', {title: t, ariaLabel: t, tabIndex: -1, onclick: () => shell.postMessage(m)}, svg(m)))));
  addEventListener('mousedown', e => {
    const small = document.documentElement.classList.contains('mini'); // the mini player moves at every free spot
    if (e.button || !small && e.clientY > 84 * S.size / 100 || document.fullscreenElement || e.target.closest('button,a,input,select,nav,dialog,[popover]')) return;
    e.preventDefault(); shell.postMessage(small ? 'move' : e.detail === 2 ? 'max' : e.clientY < 5 ? 'top' : 'move');
  });
}
/** New versions from GitHub. Windows and Mac fetch, check and install them in their shell; on the iPhone only the signing program can. */
const Update = {
  page: 'https://github.com/MeisterYoda425/fire-free-app/releases/latest',
  mac: DEVICE === 'Mac' && ((window.webkit || {}).messageHandlers || {}).update,
  async check(asked) {
    if (!asked && (!opt('updates') || Date.now() - (S.updateAt || 0) < 864e5)) return;
    try {
      const r = await fetch('https://api.github.com/repos/MeisterYoda425/fire-free-app/releases/latest', {signal: AbortSignal.timeout(10000)});
      if (!r.ok) throw r.status;
      const {tag_name: tag = '', assets = []} = await r.json(), v = tag.replace(/^v/, ''), file = {Windows: 'FireFree-Setup.exe', Mac: 'FireFree-Mac.zip'}[DEVICE] || 'FireFree-iPhone.ipa';
      S.updateAt = Date.now(); save();
      if (!Logic.newer(VERSION, v) || !assets.some(a => a.name === file)) { if (asked) toast('Fire Free ist aktuell.'); return; }
      if (Video.v) return; // never over a film; tomorrow again
      if (shell || this.mac) ask(`Version ${v} ist da`, 'Fire Free lädt das Update, startet kurz neu und ist dann aktuell. Deine Anmeldung bleibt.', 'Jetzt aktualisieren', () => this.run());
      else ask(`Version ${v} ist da`, 'Auf dem iPhone und iPad muss die neue Datei wie beim ersten Mal mit deinem Signierprogramm installiert werden.', 'Zu GitHub', () => window.open(this.page, '_blank'));
    } catch { if (asked) toast('GitHub ist gerade nicht erreichbar.'); }
  },
  run() {
    this.note = h('p', {role: 'status'}, 'Wird geladen …'); this.bar = h('progress', {max: 100});
    this.box = panel('Update', this.note, this.bar);
    shell ? shell.postMessage('update') : this.mac.postMessage('');
  },
  /** From the shell: percent, or "!" and what went wrong. */
  say(m) {
    if (!this.box) return;
    if (m[0] === '!') { this.bar.remove(); this.note.textContent = 'Das hat nicht geklappt: ' + m.slice(1); return; }
    this.bar.value = +m; if (+m >= 100) this.note.textContent = 'Wird installiert, Fire Free startet gleich neu …';
  },
};
/** Windows: closing the window only puts it away, the music goes on and a symbol sits beside the clock. */
const Tray = {
  can: () => !!shell && DEVICE === 'Windows',
  send() { if (this.can()) shell.postMessage('tray\n' + (opt('tray') ? 1 : 0)); },
  message(m) {
    if (m === 'hidden') { if (Video.v) { Group.leave(true); Video.v.pause(); } Sample.stop(); Theme.stop(); House.away(); }
    else if (m === 'away') House.away(); // made small: films and music go on
    else if (m === 'toggle') { if (Music.t) Music.toggle(); }
    else if (m === 'next') { if (Music.t) Music.next(); }
    else if (m === 'dj') { if (S.token) { Small.close(); if (Video.v) Video.close(); Dj.open(); if (Dj.s && Dj.s.started && Music.a.paused) Music.toggle(); } }
    else if (m.startsWith('bar ')) Keys[m.slice(4)]();
    else return false;
    return true;
  },
};
if (shell) shell.addEventListener('message', e => { const m = String(e.data); if (!Tray.message(m) && !Connect.message(m)) Update.say(m); });
let turn = 0;
async function route() {
  if (S.token && Films.user !== S.user) await Films.use();
  const page = document.getElementById('page'), top = document.getElementById('top'), g = ++turn, [, name = 'home', ...arg] = location.hash.split('/').map(x => { try { return decodeURIComponent(x); } catch { return x; } });
  Music.open(false); Sample.stop(); Theme.stop();
  document.querySelectorAll('dialog[open]').forEach(d => d.close());
  const signed = !!(S.server && S.token);
  Connect.sync();
  top.replaceChildren(h('a', {className: 'logo', href: '#/home'}, 'fire free'), ...(signed ? [h('nav', {}, ...TABS.map(([t, u]) => h('a', {href: u, ariaCurrent: (location.hash || '#/home').startsWith(u) ? 'page' : null}, t))),
    Object.assign(House.button(), {id: 'house'}), icon('cast', 'Fernbedienung', () => Remote.choose()), h('a', {className: 'round dl', href: '#/downloads', title: 'Downloads', ariaLabel: 'Downloads', hidden: !Films.map.size && !Films.jobs.size}, svg('save')), h('a', {className: 'round', href: '#/search', title: 'Suche', ariaLabel: 'Suche'}, svg('search')),
    h('a', {className: 'round', href: '#/settings', title: 'Einstellungen', ariaLabel: 'Einstellungen'}, svg('gear')), ...me()] : []));
  if (!signed) { page.replaceChildren(login()); return; }
  const moved = Move.go(page, g), old = page.dataset.at === location.hash ? scrollY : 0;
  if (!moved && !old && name !== 'home') page.replaceChildren(...bones.page(name, arg[0]));
  try {
    const el = await (Object.hasOwn(pages, name) && typeof pages[name] === 'function' ? pages[name] : pages.home)(...arg);
    if (moved && Move.t) await (page.classList.contains('again') ? Move.t.finished : Move.t.updateCallbackDone).catch(() => {}); // the way back shows the page already, only fresh data waits
    if (g !== turn) return;
    const y = moved ? scrollY : old;
    page.replaceChildren(...el.filter(Boolean)); page.dataset.at = location.hash; scrollTo(0, y);
    if (arrowed && !page.contains(document.activeElement) && !document.getElementById('top').contains(document.activeElement)) { const l = targets(page), o = spots[location.hash] || {n: 0}, x = o.t && l.find(y => y.textContent === o.t) || l[o.n] || l[0]; if (x) hop(x, o.n > 0); }
  } catch (e) {
    if (g === turn && S.token) page.replaceChildren(troubled(e));
  }
}
addEventListener('scroll', () => document.body.classList.toggle('down', scrollY > 60), {passive: true});
history.scrollRestoration = 'manual'; // route() sets the place itself; the browser would scroll the old page first
addEventListener('hashchange', () => { if (Video.v) Video.close(); else route(); });
addEventListener('pagehide', () => {
  const m = Music.t && !Music.t.url && !Music.quiet, state = Video.src ? Video.state() : m && {ItemId: Music.t.Id, PlaySessionId: Music.session, PositionTicks: Math.round((Music.a.currentTime || 0) * TICKS)};
  if (state) fetch(S.server + '/Sessions/Playing/Stopped', {method: 'POST', keepalive: true, headers: {Authorization: auth(), 'Content-Type': 'application/json'}, body: JSON.stringify(state)});
});
// ---- arrow keys: from card to card, as with a remote control
let arrowed = false; const spots = {}; // spots: where the cursor was on a page, for the way back
addEventListener('pointerdown', e => { arrowed = false; document.body.classList.toggle('touch', e.pointerType === 'touch'); }, true);
const touched = () => document.body.classList.contains('touch'); // the last thing used was a finger, not the mouse
/** Swipes on an element: {left, right, up, down}; sliders and lists that scroll sideways keep their own. */
function swipe(el, to) {
  let from = null;
  el.addEventListener('touchstart', e => { from = e.touches.length === 1 && !e.target.closest('input,.queue,.lyrics,.scroll') ? e.touches[0] : null; }, {passive: true});
  el.addEventListener('touchend', e => {
    if (!from) return;
    const t = e.changedTouches[0], x = t.clientX - from.clientX, y = t.clientY - from.clientY, far = Math.max(Math.abs(x), Math.abs(y)); from = null;
    const run = far > 60 && (Math.abs(x) > Math.abs(y) * 1.5 ? x < 0 ? to.left : to.right : Math.abs(y) > Math.abs(x) * 1.5 ? y < 0 ? to.up : to.down : null);
    if (run) { e.preventDefault(); run(); }
  });
}
// ---- two fingers on the touchpad: a page back or on where nothing scrolls sideways; in a film along it and louder
const notch = e => !((e.wheelDeltaX || 0) % 120 || (e.wheelDeltaY || 0) % 120);
const slides2 = x => { for (; x && x !== document.body; x = x.parentElement) if (x.scrollWidth > x.clientWidth + 1 && /auto|scroll/.test(getComputedStyle(x).overflowX)) return true; return false; };
const Pad = {
  g: null, wait: 0,
  /** What this gesture moves, decided at its first event: {x: {go(way), end(way)}, y: …}. */
  aim(at) {
    if (document.querySelector('dialog[open]') || Small.box) return {};
    if (Video.v) return {x: !slides2(at) && Video.drag(), y: Video.turn()};
    if (at.closest('.vol')) { let was = 0; return {y: {go: s => { Music.nudge((s - was) * .002); was = s; }}}; }
    return document.getElementById('now').hidden && S.token && !slides2(at) ? {x: this.page()} : {};
  },
  /** An arrow comes in from the edge; let go when it is white, and the page turns. */
  page() {
    const nav = window.navigation, to = s => s < 0 ? nav ? nav.canGoBack : location.hash.length > 2 : !!nav && nav.canGoForward;
    let e, side;
    return {
      go: s => {
        if (!to(s)) { if (e) e.style.opacity = 0; return; }
        if (!e || side !== s < 0) { if (e) e.remove(); side = s < 0; e = h('div', {className: 'pull round' + (side ? '' : ' on'), ariaHidden: true}, svg(side ? 'back' : 'fwd')); document.body.append(e); }
        const p = Math.min(1, Math.abs(s) / Logic.PULL);
        e.style.opacity = p; e.style.transform = `translateX(${(side ? 1 : -1) * p * 72}px)`; e.classList.toggle('ready', p === 1);
      },
      end: s => {
        if (e) { e.style.opacity = 0; setTimeout(() => e.remove(), 250); }
        if (Math.abs(s) >= Logic.PULL && to(s)) s < 0 ? history.back() : history.forward();
      },
    };
  },
  on(e) {
    if (e.ctrlKey || e.deltaMode) return;
    const g = Logic.pad(this.g, {x: e.deltaX, y: e.deltaY, t: e.timeStamp, notch: notch(e)});
    if (g !== this.g) { this.end(); this.g = g; g.to = this.aim(e.target); }
    const act = !g.over && g.to[g.axis];
    if (act) act.go(g.sum);
    clearTimeout(this.wait);
    if (g.coast) this.end(); else this.wait = setTimeout(() => this.end(), 120);
  },
  end() { const g = this.g; if (!g || g.over) return; g.over = true; const act = g.to[g.axis]; if (act && act.end) act.end(g.sum); },
};
addEventListener('wheel', e => Pad.on(e), {passive: true});
const targets = z => [...z.querySelectorAll('button,a[href],input,select,textarea')].filter(x => !x.disabled && x.tabIndex >= 0 && !x.closest('.row-head,[inert]') && x.getClientRects().length && getComputedStyle(x).visibility !== 'hidden');
function hop(x, up) {
  arrowed = true; x.focus({preventScroll: true});
  const was = [];
  for (let p = x.parentElement; p; p = p.parentElement) for (const way of ['scrollLeft', 'scrollTop']) { was.push([p, way, p[way]]); if (p[way] !== goal(p, way)) p[way] = goal(p, way); }
  x.scrollIntoView({block: up ? 'center' : 'nearest', inline: 'nearest', behavior: 'instant'}); // only to learn where to: nothing is drawn in between
  for (const [p, way, from] of was) { const to = p[way]; if (to !== from) { p[way] = from; glide(p, way, to); } }
  const page = document.getElementById('page'); if (page.contains(x)) spots[location.hash] = {n: targets(page).indexOf(x), t: x.textContent};
}
function arrows(e) {
  const k = e.key, up = k === 'ArrowUp' || k === 'ArrowDown', x = document.activeElement, one = id => document.getElementById(id), panel = [...document.querySelectorAll('dialog[open]')].pop(), film = !panel && Video.v;
  if (!/^Arrow/.test(k) || e.ctrlKey || e.altKey || e.metaKey || e.shiftKey || x.tagName === 'TEXTAREA' || !up && /^(INPUT|SELECT)$/.test(x.tagName) && !/^(checkbox|radio|button)$/.test(x.type)) return false;
  if (film && !up && (!arrowed || !Video.box.contains(x) || Video.box.classList.contains('idle'))) return false; // sideways still jumps 10 seconds
  const now = !one('now').hidden, zones = panel ? [panel] : film ? [Video.box] : now ? [one('now')] : [one('top'), one('page'), one('mini')], at = zones.findIndex(z => z.contains(x) && z !== x);
  if (at < 0) { // nothing chosen yet: the first thing in view
    const z = film ? null : zones[zones.length > 1 ? 1 : 0], l = film ? [Video.playB] : targets(z).filter(y => { const r = y.getBoundingClientRect(); return r.bottom > (zones.length > 1 ? 60 : 0) && r.top < innerHeight; });
    if (!l.length) return false;
    hop(l[0], false); return true;
  }
  const from = x.getBoundingClientRect(), pick = z => { const l = targets(z).filter(y => y !== x), i = Logic.near(from, l.map(y => y.getBoundingClientRect()), k); return l[i]; };
  let to = pick(zones[at]);
  if (!to && up) for (let i = at + (k === 'ArrowUp' ? -1 : 1); zones[i] && !to; i += k === 'ArrowUp' ? -1 : 1) if (!zones[i].hidden) to = pick(zones[i]);
  if (to) hop(to, up && at === 1);
  else if (film && k === 'ArrowUp') { arrowed = false; x.blur(); }
  else return !up; // at the end the page itself scrolls on
  return true;
}
addEventListener('keydown', e => {
  if (arrows(e)) { e.preventDefault(); if (Video.v) Video.wake(); return; }
  if ((e.ctrlKey || e.metaKey) && /^[-+=0]$/.test(e.key)) { e.preventDefault(); return size(e.key === '0' ? null : e.key === '-' ? -1 : 1); }
  if (document.querySelector('dialog[open]')) return; // Escape closes the panel by itself
  if (Small.box) { if (e.key === 'Escape') Small.close(); else if (e.key === ' ' && e.target.tagName !== 'BUTTON') Music.toggle(); else return; return e.preventDefault(); }
  if (/^(INPUT|SELECT|TEXTAREA)$/.test(e.target.tagName) && e.target.type !== 'range') return;
  const v = Video.v, m = v || Music.a;
  if (e.ctrlKey && e.key === 'f' || e.key === '/') { e.preventDefault(); location.hash = '#/search'; return; }
  if (e.key === ' ' && e.target.tagName !== 'BUTTON') { if (v) { if (!e.repeat) Video.holdStart(); } else if (Music.t) Music.toggle(); else return; }
  else if (!v && Music.t && e.ctrlKey && e.key === 'ArrowRight') Music.next(); else if (!v && Music.t && e.ctrlKey && e.key === 'ArrowLeft') Music.back();
  else if (v && e.target.type !== 'range' && e.key === 'ArrowLeft') Video.back(); else if (v && e.target.type !== 'range' && e.key === 'ArrowRight') Video.jump(opt('jump'));
  else if (e.key === '?') keys(); else if (v && e.key === 'n') Video.playNext(); else if (v && (e.key === '<' || e.key === '>')) Video.faster(e.key === '>' ? 1 : -1); else if (v && e.key === 'p') Video.pip(); else if (v && e.key === 'i') Video.stats();
  else if (v && e.key === 'c' && !e.ctrlKey && !e.metaKey && !e.altKey) Video.toggleSubs();
  else if (v && e.key === 'f') full(); else if (e.key === 'm') { const q = !m.muted; for (const x of [...Music.els, Music.air, Karaoke.a, v]) if (x) x.muted = q; }
  else if (!v && Music.t && !e.ctrlKey && (e.key === '+' || e.key === '-')) Music.nudge(e.key === '+' ? .05 : -.05); else if (!v && Music.t && !e.ctrlKey && e.key === 's') Music.mix(); else if (!v && Music.t && !e.ctrlKey && e.key === 'r') Music.repeat();
  else if (e.key === 'Escape') { if (v) { if (!document.fullscreenElement) Video.close(); } else if (!document.getElementById('now').hidden) Music.open(false); else if (arrowed && location.hash.length > 2 && location.hash !== '#/home') history.back(); else return; } else return;
  if (v) Video.wake();
  e.preventDefault();
});
// short press of the space bar: pause; held: double speed
addEventListener('keyup', e => {
  if (e.key !== ' ' || !Video.holding) return;
  const tap = !Video.held;
  Video.holdEnd(); Video.held = false;
  if (tap && Video.v) Video.toggle();
});
addEventListener('blur', () => Video.holdEnd());
