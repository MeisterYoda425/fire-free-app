'use strict';
// ------------------------------------------------------------------ small helpers. Server text only ever goes in as text, never as HTML.
function h(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) if (v != null) k in e ? e[k] = v : e.setAttribute(k, v);
  e.append(...kids.filter(k => k || k === 0));
  return e;
}
const ICONS = {play: 'M7 4v16l13-8z', pause: 'M6 4h4v16H6zM14 4h4v16h-4z', next: 'M5 4v16l10-8zM17 4h3v16h-3z', prev: 'M19 4v16L9 12zM4 4h3v16H4z', back: 'M15 4l-8 8 8 8 2-2-6-6 6-6z', down: 'M4 9l8 8 8-8-2-2-6 6-6-6z',
  search: 'M10 3a7 7 0 1 0 4.2 12.6L19.6 21 21 19.6l-5.4-5.4A7 7 0 0 0 10 3zm0 2a5 5 0 1 1 0 10 5 5 0 0 1 0-10z', full: 'M4 4h6v2H6v4H4zM14 4h6v6h-2V6h-4zM4 14h2v4h4v2H4zM18 14h2v6h-6v-2h4z',
  shuffle: 'M16 4l5 4-5 4V9h-2l-7 9H3v-2h3l7-9h3zM3 6h4l3 3-1.500 2L6 8H3zM16 12l5 4-5 4v-3h-3l-2.500-2.500 1.500-2L14 15h2z', heart: 'M12 21C5 15 3 12 3 8.500A4.500 4.500 0 0 1 12 6a4.500 4.500 0 0 1 9 2.500C21 12 19 15 12 21z', check: 'M9 19l-6-6 2-2 4 4L19 5l2 2z',
  back10: 'M11 5V1L5 6l6 5V7a6 6 0 1 1-6 6H3a8 8 0 1 0 8-8z', fwd10: 'M13 5V1l6 5-6 5V7a6 6 0 1 0 6 6h2a8 8 0 1 1-8-8z', out: 'M4 4h9v2H6v12h7v2H4zM15 7l5 5-5 5v-4H9v-2h6z'};
function svg(name) {
  const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'), p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  s.setAttribute('viewBox', '0 0 24 24'); s.setAttribute('aria-hidden', 'true'); p.setAttribute('d', ICONS[name]); s.append(p);
  return s;
}
const icon = (name, label, onclick) => h('button', {className: 'round', title: label, ariaLabel: label, onclick}, svg(name));
const setIcon = (b, name, label) => { b.replaceChildren(svg(name)); if (label) b.title = b.ariaLabel = label; };
const fillBar = b => b.style.setProperty('--p', (100 * (b.value - b.min) / (b.max - b.min || 1)) + '%');
let toastT;
function toast(s) { const t = document.getElementById('toast'); t.textContent = s; t.className = 'on'; clearTimeout(toastT); toastT = setTimeout(() => { t.className = ''; }, 5000); }

// ------------------------------------------------------------------ server
const S = JSON.parse(localStorage.getItem('firefree') || '{}'); // server, token, user, name, device, volume, heard
const save = () => localStorage.setItem('firefree', JSON.stringify(S));
if (!S.device) { S.device = [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join(''); save(); }
const DEVICE = /Windows/.test(navigator.userAgent) ? 'Windows' : /iPhone/.test(navigator.userAgent) ? 'iPhone' : /iPad/.test(navigator.userAgent) ? 'iPad' : /Mac/.test(navigator.userAgent) ? 'Mac' : 'Desktop';
const auth = () => `MediaBrowser Client="Fire Free Desktop", Device="${DEVICE}", DeviceId="${S.device}", Version="0.1.0"` + (S.token ? `, Token="${S.token}"` : '');

async function api(path, {method = 'GET', body, server = S.server} = {}) {
  const r = await fetch(server + path, {method, headers: {Authorization: auth(), ...(body && {'Content-Type': 'application/json'})}, body: body && JSON.stringify(body)});
  if (r.status === 401 && S.token) { S.token = ''; save(); route(); }
  if (!r.ok) throw Object.assign(new Error('HTTP ' + r.status), {status: r.status});
  const t = await r.text();
  return t ? JSON.parse(t) : null;
}
const FIELDS = '&fields=Overview,Genres,OriginalTitle,ChildCount&enableImageTypes=Primary,Backdrop,Thumb,Logo&imageTypeLimit=1';
const items = async q => (await api(`/Items?userId=${S.user}&recursive=true${FIELDS}&${q}`)).Items;

/** Like Jf.musicScope: only the real music library, without the store of the playlist songs. */
let scoped;
const musicScope = () => scoped = scoped || api(`/UserViews?userId=${S.user}`).then(r => {
  const music = r.Items.filter(v => v.CollectionType === 'music'), keep = music.filter(v => !/playlist/i.test(v.Name));
  return keep.length === 1 && music.length > 1 ? '&parentId=' + keep[0].Id : '';
}).catch(() => { scoped = null; return ''; });

const pic = (id, type, tag, height) => id && tag ? `${S.server}/Items/${id}/Images/${type}?maxHeight=${height}&quality=85&tag=${tag}` : '';
const poster = i => (i.ImageTags || {}).Primary ? pic(i.Id, 'Primary', i.ImageTags.Primary, 480) : pic(i.AlbumId, 'Primary', i.AlbumPrimaryImageTag, 480);
const cover = (i, n = 480) => i.AlbumPrimaryImageTag ? pic(i.AlbumId, 'Primary', i.AlbumPrimaryImageTag, n) : pic(i.Id, 'Primary', (i.ImageTags || {}).Primary, n);
const backdrop = i => (i.BackdropImageTags || []).length ? pic(i.Id, 'Backdrop', i.BackdropImageTags[0], 1080) : pic(i.ParentBackdropItemId, 'Backdrop', (i.ParentBackdropImageTags || [])[0], 1080);
const wide = i => i.Type === 'Episode' ? pic(i.Id, 'Primary', (i.ImageTags || {}).Primary, 320) || backdrop(i) : pic(i.Id, 'Thumb', (i.ImageTags || {}).Thumb, 320) || backdrop(i);
const img = src => src ? h('img', {src, alt: '', loading: 'lazy', decoding: 'async', onerror() { this.style.visibility = 'hidden'; }}) : h('span', {className: 'noimg'});

// ------------------------------------------------------------------ cards, rows, lists
const at = i => ((i.UserData || {}).PlaybackPositionTicks || 0) / TICKS;
const open = i => { location.hash = '#/item/' + i.Id; };
const sub = i => i.Type === 'Episode' ? `S${i.ParentIndexNumber ?? '?'} F${i.IndexNumber ?? '?'} · ${i.Name}` : i.Type === 'MusicAlbum' ? i.AlbumArtist || '' : i.Type === 'MusicArtist' ? 'Künstler' : i.Type === 'Playlist' ? 'Playlist' : String(i.ProductionYear || '');

function card(i, shape) {
  const pct = (i.UserData || {}).PlayedPercentage, big = shape === 'wide';
  const b = h('button', {className: 'card ' + shape, onclick: () => big && i.Type !== 'Series' ? Video.play(i, at(i)) : open(i)},
    h('span', {className: 'pic'}, img(big ? wide(i) : poster(i)), pct > 0 && h('span', {className: 'prog'}, bar(pct)), !pct && (i.UserData || {}).Played && h('span', {className: 'seen', title: 'Gesehen'}, svg('check'))),
    h('b', {}, i.SeriesName && i.Type === 'Episode' ? i.SeriesName : i.Name), h('small', {}, sub(i)));
  if (big) b.ariaLabel = (i.SeriesName ? i.SeriesName + ', ' : '') + i.Name + ' abspielen';
  return b;
}
function bar(pct) { const s = h('i'); s.style.width = pct + '%'; return s; }

function row(title, list, shape) {
  if (!list || !list.length) return null;
  const s = h('div', {className: 'scroll'}, ...list.map(i => card(i, shape)));
  // a mouse has no sideways wheel: arrows at the title
  const by = d => s.scrollBy({left: d * s.clientWidth * .8, behavior: 'smooth'});
  return h('section', {className: 'row'}, h('div', {className: 'row-head'}, h('h2', {}, title), icon('back', 'Zurückblättern', () => by(-1)), icon('play', 'Weiterblättern', () => by(1))), s);
}

/** Long lists: 120 cards at a time, more when the end comes into view. */
function grid(list, shape) {
  const g = h('div', {className: 'grid ' + shape}), end = h('div');
  let n = 0;
  const more = () => { end.before(...list.slice(n, n += 120).map(i => card(i, shape))); if (n >= list.length) { eye.disconnect(); end.remove(); } };
  const eye = new IntersectionObserver(e => e.some(x => x.isIntersecting) && more(), {rootMargin: '800px'});
  g.append(end); more(); if (end.isConnected || n < list.length) eye.observe(end);
  return list.length ? g : h('p', {className: 'mute'}, 'Hier ist noch nichts.');
}
const trackRow = (t, onclick, n) => h('button', {className: 'track', onclick}, n != null ? h('span', {className: 'n'}, n) : img(cover(t, 80)), h('span', {className: 'tt'}, h('b', {}, t.Name), h('small', {}, (t.Artists || []).join(', '))), h('span', {className: 'time'}, Logic.time((t.RunTimeTicks || 0) / TICKS)));
const pill = (label, onclick, on, ic) => h('button', {className: 'pill' + (on ? ' on' : ''), ariaPressed: on == null ? null : String(!!on), onclick}, ic && svg(ic), label);
const meta = i => [i.ProductionYear, i.OfficialRating, i.RunTimeTicks && i.Type !== 'Series' && Math.round(i.RunTimeTicks / TICKS / 60) + ' Min.', i.CommunityRating && '★ ' + i.CommunityRating.toFixed(1).replace('.', ','), (i.Genres || []).slice(0, 3).join(', ')].filter(Boolean).join(' · ');

// ------------------------------------------------------------------ pages: each returns its elements
const byName = 'sortBy=SortName', SORT = {Name: byName, Neu: 'sortBy=DateCreated&sortOrder=Descending', Bewertung: 'sortBy=CommunityRating&sortOrder=Descending'};
const pages = {
  async home() {
    const scope = await musicScope();
    const [resume, next, played, movies, series, albums] = await Promise.all([
      api(`/UserItems/Resume?userId=${S.user}&limit=16&includeItemTypes=Movie,Episode${FIELDS}`).then(r => r.Items),
      api(`/Shows/NextUp?userId=${S.user}&limit=16&enableResumable=false${FIELDS}`).then(r => r.Items),
      items('includeItemTypes=Episode&filters=IsPlayed&sortBy=DatePlayed&sortOrder=Descending&limit=60&enableImages=false'),
      items('includeItemTypes=Movie&limit=20&' + SORT.Neu), items('includeItemTypes=Series&limit=20&' + SORT.Neu), items('includeItemTypes=MusicAlbum&limit=20&' + SORT.Neu + scope)]);
    const last = {};
    for (const e of played) last[e.SeriesId] = last[e.SeriesId] || e.UserData.LastPlayedDate || '';
    const top = [...movies, ...series].filter(i => (i.BackdropImageTags || []).length), hero = top[Math.floor(Math.random() * top.length)];
    return [hero && heroBox(hero, [pill('Ansehen', () => open(hero), true, 'play')]), row('Weiterschauen', Logic.merge(resume, next, last, 16), 'wide'),
      row('Neu bei Filmen', movies, 'poster'), row('Neu bei Serien', series, 'poster'), row('Neue Alben', albums, 'square')];
  },

  async list(type, sort = 'Name') {
    const list = await items(`includeItemTypes=${type}&collapseBoxSetItems=false&${SORT[sort] || byName}`);
    return [h('div', {className: 'head'}, h('h1', {}, type === 'Movie' ? 'Filme' : 'Serien'), h('small', {}, list.length), ...Object.keys(SORT).map(k => pill(k, () => { location.hash = `#/list/${type}/${k}`; }, k === sort))), grid(list, 'poster')];
  },

  async music(tab = 'Alben') {
    const tabs = {Alben: 'MusicAlbum', Playlists: 'Playlist', Künstler: ''}, scope = await musicScope(), u = `/Artists/AlbumArtists?userId=${S.user}&${byName}${scope}`;
    tab = tab in tabs ? tab : 'Alben';
    const list = tabs[tab] ? await items(`includeItemTypes=${tabs[tab]}&${byName}${tab === 'Alben' ? scope : ''}`) : (await api(u)).Items;
    return [h('div', {className: 'head'}, h('h1', {}, 'Musik'), h('small', {}, list.length), ...Object.keys(tabs).map(k => pill(k, () => { location.hash = '#/music/' + encodeURIComponent(k); }, k === tab)),
      pill('Alles mischen', async () => { const l = await items('includeItemTypes=Audio&sortBy=Random&limit=300' + scope).catch(() => null); l ? Music.start(l, 0, true) : toast('Der Server antwortet nicht.'); }, null, 'shuffle')), grid(list, 'square')];
  },

  async search() {
    const scope = await musicScope();
    const out = h('div'), box = h('input', {type: 'search', className: 'field', placeholder: 'Filme, Serien, Musik', ariaLabel: 'Suche', value: S.term || '', oninput: () => run()});
    let ix, n = 0;
    const load = Promise.all([items('includeItemTypes=Movie,Series&collapseBoxSetItems=false'), items('includeItemTypes=MusicAlbum,Audio' + scope), items('includeItemTypes=Playlist'), api(`/Artists/AlbumArtists?userId=${S.user}${scope}`).then(r => r.Items.map(i => ({...i, Type: 'MusicArtist'})))])
      .then(l => { ix = pages.ix = Logic.index(l.flat()); run(); }, () => out.replaceChildren(h('p', {className: 'mute'}, 'Der Server antwortet nicht.')));
    const run = () => {
      const q = S.term = box.value.trim(), g = ++n;
      if (!q) return out.replaceChildren();
      if (!ix) return out.replaceChildren(h('p', {className: 'mute'}, 'Suche wird vorbereitet'));
      const find = (t, k) => Logic.search(ix, q, t, k), songs = find(['Audio'], 12);
      const r = [row('Filme und Serien', find(['Movie', 'Series'], 20), 'poster'), songs.length && h('section', {}, h('h2', {}, 'Lieder'), ...songs.map((t, i) => trackRow(t, () => Music.start(songs, i)))),
        row('Alben und Playlists', find(['MusicAlbum', 'Playlist'], 20), 'square'), row('Künstler', find(['MusicArtist'], 20), 'square')].filter(Boolean);
      const eps = h('div');
      out.replaceChildren(...(r.length ? r : [h('p', {className: 'mute'}, 'Keine Treffer.')]), eps);
      if (q.length > 2) setTimeout(async () => { // episodes: too many for the index, the server looks for them
        if (g !== n) return;
        const e = await items(`includeItemTypes=Episode&isMissing=false&limit=16&searchTerm=${encodeURIComponent(q)}`).catch(() => []);
        if (g === n && e.length) { eps.replaceChildren(row('Folgen', e, 'wide')); if (!r.length) out.firstChild.hidden = true; }
      }, 300);
    };
    if (pages.ix) { ix = pages.ix; run(); } // the last one at once, the fresh one when it is here
    setTimeout(() => box.focus());
    return [box, out];
  },

  async item(id) {
    const i = await api(`/Items/${id}?userId=${S.user}`), u = i.UserData || {};
    const flag = (label, ic, on, path) => { const b = pill(label, async () => { on = !on; b.classList.toggle('on', on); b.ariaPressed = String(on); try { await api(`${path}/${id}?userId=${S.user}`, {method: on ? 'POST' : 'DELETE'}); } catch { on = !on; b.classList.toggle('on', on); b.ariaPressed = String(on); toast('Das hat nicht geklappt.'); } }, on, ic); return b; };
    const fav = flag('Favorit', 'heart', !!u.IsFavorite, '/UserFavoriteItems'), seen = flag('Gesehen', 'check', !!u.Played, '/UserPlayedItems');
    if (['MusicAlbum', 'Playlist'].includes(i.Type)) {
      const l = i.Type === 'Playlist' ? (await api(`/Playlists/${id}/Items?userId=${S.user}`)).Items : await items(`parentId=${id}&includeItemTypes=Audio&sortBy=ParentIndexNumber,IndexNumber,SortName`);
      return [album(i, sub(i), l, fav), h('div', {className: 'tracks'}, ...l.map((t, k) => trackRow(t, () => Music.start(l, k), i.Type === 'Playlist' ? null : t.IndexNumber || k + 1)))];
    }
    if (i.Type === 'MusicArtist') {
      const [l, songs] = await Promise.all([items(`albumArtistIds=${id}&includeItemTypes=MusicAlbum&sortBy=ProductionYear&sortOrder=Descending`), items(`artistIds=${id}&includeItemTypes=Audio&${byName}&limit=500`)]);
      return [album(i, 'Künstler', songs, fav), grid(l, 'square'), h('h2', {}, 'Lieder'), h('div', {className: 'tracks'}, ...songs.map((t, k) => trackRow(t, () => Music.start(songs, k))))];
    }
    if (i.Type === 'Series') {
      const [eps, next] = await Promise.all([api(`/Shows/${id}/Episodes?userId=${S.user}&isMissing=false${FIELDS}`).then(r => r.Items), api(`/Shows/NextUp?userId=${S.user}&seriesId=${id}&limit=1`).then(r => r.Items[0])]);
      const now = next || eps.find(e => !e.UserData.Played) || eps[0], box = h('div', {className: 'episodes'}), seasons = [...new Set(eps.map(e => e.SeasonId))], tabs = h('div', {className: 'head'});
      const show = s => {
        tabs.replaceChildren(...seasons.map(x => { const e = eps.find(y => y.SeasonId === x); return pill(e.SeasonName || 'Staffel ' + e.ParentIndexNumber, () => show(x), x === s); }));
        box.replaceChildren(...eps.filter(e => e.SeasonId === s).map(e => h('button', {className: 'episode', onclick: () => Video.play(e, at(e))}, h('span', {className: 'pic'}, img(wide(e)), e.UserData.PlayedPercentage > 0 && h('span', {className: 'prog'}, bar(e.UserData.PlayedPercentage)), e.UserData.Played && h('span', {className: 'seen'}, svg('check'))),
          h('span', {}, h('b', {}, `${e.IndexNumber ?? ''}. ${e.Name}`), h('small', {}, Math.round((e.RunTimeTicks || 0) / TICKS / 60) + ' Min.'), h('p', {}, e.Overview || '')))));
      };
      if (now) show(now.SeasonId);
      return [heroBox(i, [now && pill(`${at(now) ? 'Fortsetzen' : 'Abspielen'} · S${now.ParentIndexNumber ?? '?'} F${now.IndexNumber ?? '?'}`, () => Video.play(now, at(now)), true, 'play'), fav, seen]), tabs, box];
    }
    if (i.Type === 'BoxSet') return [heroBox(i, [fav]), grid(await items(`parentId=${id}&${byName}`), 'poster')];
    const like = await api(`/Items/${id}/Similar?userId=${S.user}&limit=14${FIELDS}`).then(r => r.Items, () => []);
    return [heroBox(i, [pill(at(i) ? 'Fortsetzen ab ' + Logic.time(at(i)) : 'Abspielen', () => Video.play(i, at(i)), true, 'play'), at(i) > 0 && pill('Von vorn', () => Video.play(i, 0)), fav, seen]), row('Ähnliche Titel', like, 'poster')];
  },
};

function heroBox(i, buttons) {
  const logo = pic(i.Id, 'Logo', (i.ImageTags || {}).Logo, 220);
  return h('section', {className: 'hero'}, img(backdrop(i)), h('div', {}, logo ? h('h1', {}, h('img', {src: logo, alt: i.Name})) : h('h1', {}, i.Name), h('p', {className: 'mute'}, meta(i)), h('p', {className: 'text'}, i.Overview || ''), h('div', {className: 'head'}, ...buttons)));
}
const album = (i, line, songs, fav) => h('section', {className: 'album'}, img(cover(i, 480)), h('div', {}, h('h1', {}, i.Name), h('p', {}, line), h('p', {className: 'mute'}, [i.ProductionYear, songs.length + ' Titel'].filter(Boolean).join(' · ')),
  h('div', {className: 'head'}, pill('Abspielen', () => Music.start(songs, 0), true, 'play'), pill('Zufall', () => Music.start(songs, 0, true), null, 'shuffle'), fav)));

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
const TABS = [['Start', '#/home'], ['Filme', '#/list/Movie'], ['Serien', '#/list/Series'], ['Musik', '#/music'], ['Suche', '#/search']];
let turn = 0;
async function route() {
  const page = document.getElementById('page'), top = document.getElementById('top'), g = ++turn, [, name = 'home', ...arg] = location.hash.split('/').map(decodeURIComponent);
  Music.open(false);
  const signed = !!(S.server && S.token);
  top.replaceChildren(h('a', {className: 'logo', href: '#/home'}, 'fire free'), ...(signed ? [h('nav', {}, ...TABS.map(([t, u]) => h('a', {href: u, ariaCurrent: (location.hash || '#/home').startsWith(u) ? 'page' : null}, t))),
    icon('out', (S.name || '') + ' abmelden', async () => { await api('/Sessions/Logout', {method: 'POST'}).catch(() => {}); S.token = ''; pages.ix = scoped = null; Music.pause(); save(); route(); })] : []));
  if (!signed) { page.replaceChildren(login()); return; }
  const old = page.dataset.at === location.hash ? scrollY : 0;
  if (!old) page.replaceChildren(h('div', {className: 'spin'}));
  try {
    const el = await (Object.hasOwn(pages, name) && typeof pages[name] === 'function' ? pages[name] : pages.home)(...arg);
    if (g !== turn) return;
    page.replaceChildren(...el.filter(Boolean)); page.dataset.at = location.hash; scrollTo(0, old);
  } catch (e) {
    if (g === turn && S.token) page.replaceChildren(h('div', {className: 'empty'}, h('h2', {}, e.status ? 'Das ließ sich nicht laden' : 'Keine Verbindung zum Server'), h('p', {className: 'mute'}, e.status ? e.message : S.server), pill('Erneut versuchen', route, true)));
  }
}
addEventListener('hashchange', () => { if (Video.v) Video.close(); else route(); });
addEventListener('pagehide', () => { if (Video.src) fetch(S.server + '/Sessions/Playing/Stopped', {method: 'POST', keepalive: true, headers: {Authorization: auth(), 'Content-Type': 'application/json'}, body: JSON.stringify(Video.state())}); });
addEventListener('keydown', e => {
  if (/^(INPUT|SELECT|TEXTAREA)$/.test(e.target.tagName) && e.target.type !== 'range') return;
  const v = Video.v, m = v || Music.a;
  if (e.ctrlKey && e.key === 'f' || e.key === '/') { e.preventDefault(); location.hash = '#/search'; return; }
  if (e.key === ' ' && e.target.tagName !== 'BUTTON') { if (v) Video.toggle(); else if (Music.t) Music.toggle(); else return; }
  else if (v && e.target.type !== 'range' && e.key === 'ArrowLeft') v.currentTime -= 10; else if (v && e.target.type !== 'range' && e.key === 'ArrowRight') v.currentTime += 10;
  else if (v && e.key === 'f') full(); else if (e.key === 'm') m.muted = !m.muted;
  else if (e.key === 'Escape') { if (v) { if (!document.fullscreenElement) Video.close(); } else Music.open(false); } else return;
  if (v) Video.wake();
  e.preventDefault();
});
route();
