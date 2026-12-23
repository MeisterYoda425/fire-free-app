'use strict';
// Films and series: rows of the start page, lists with filters, people, trailers, child mode, the review of the year
const video = 'includeItemTypes=Movie,Series', shows = q => items(`${video}&${q}`);

// ------------------------------------------------------------------ child mode (the rules of the phone, RatingFilter.java)
const Kids = {
  LEVELS: [[99, 'Alle'], [0, 'FSK 0'], [6, 'FSK 6'], [12, 'FSK 12'], [16, 'FSK 16'], [18, 'FSK 18']],
  get max() { return opt('age'); },
  /** Age of every series: episodes without an own rating take it. */
  ages() { return this.map = this.map || api(`/Items?userId=${S.user}&recursive=true&includeItemTypes=Series&enableImages=false`, {raw: true}).then(r => new Map(r.Items.map(i => [i.Id, Logic.age(i.OfficialRating)])), () => { this.map = null; return new Map(); }); },
  async filter(list) {
    const ages = list.some(i => i.SeriesId) ? await this.ages() : null;
    return list.filter(i => Logic.allowed(this.max, i, ages && ages.get(i.SeriesId)));
  },
  // shortcut: the PIN lies readable in this app's storage; it stops children, not someone with developer tools
  pin(title, run, fresh = !S.pin) { enter(title, {type: 'password', hint: '4 Ziffern', max: 4, yes: 'Weiter', check: t => !/^\d{4}$/.test(t) ? 'Die PIN hat genau 4 Ziffern.' : !fresh && t !== S.pin ? 'Das ist nicht die richtige PIN.' : ''}, run); },
  set(v) {
    const go = () => { S.top = {}; put('age', v); pages.ix = null; route(); };
    if (v > this.max && S.pin) return this.pin('PIN eingeben', go);
    if (v < 99 && !S.pin) return this.pin('Neue PIN festlegen', t => { S.pin = t; go(); });
    go();
  },
  change() { this.pin('Bisherige PIN', () => this.pin('Neue PIN festlegen', t => { S.pin = t; save(); toast('Die PIN ist geändert.'); }, true)); },
};

// ------------------------------------------------------------------ rows of the start page
/** Today's list, if it is already here. */
const topIds = kind => { const c = (S.top || {})[kind]; return c && Date.now() - c.at < 864e5 ? c.ids : null; };
/** What the world watches this week and you have: TMDB with the key stored on the server, as on the phone. */
async function top10(kind) {
  const mine = await items(`includeItemTypes=${kind === 'movie' ? 'Movie' : 'Series'}&collapseBoxSetItems=false&fields=ProviderIds`), by = new Map(mine.map(i => [String((i.ProviderIds || {}).Tmdb || ''), i]));
  by.delete('');
  let ids = topIds(kind);
  if (!ids) {
    const key = ((await api(`/DisplayPreferences/firefree?userId=${S.user}&client=firefree`)).CustomPrefs || {}).tmdbKey;
    if (!key) return [];
    const long = key.length > 40, get = (p, x = '') => fetch(`https://api.themoviedb.org/3/${p}?${x}${long ? '' : '&api_key=' + q(key)}`, {signal: AbortSignal.timeout(8000), headers: long ? {Authorization: 'Bearer ' + key} : {}}).then(r => { if (!r.ok) throw 0; return r.json(); });
    ids = (await Promise.all([1, 2, 3].map(n => get(`trending/${kind}/week`, 'page=' + n)))).flatMap(r => r.results.map(x => String(x.id))).filter((x, k, l) => by.has(x) && l.indexOf(x) === k);
    if (ids.length < 10) { // a home library rarely has this week's releases: fill up with its own titles by today's popularity
      const rest = [...by.keys()].filter(x => !ids.includes(x)), pop = [];
      await Promise.all(Array.from({length: 8}, async () => { for (let x; (x = rest.pop());) { const r = await get(`${kind}/${x}`).catch(() => null); if (r) pop.push([x, r.popularity || 0]); } }));
      ids.push(...pop.sort((a, b) => b[1] - a[1]).map(x => x[0]));
    }
    ids = ids.slice(0, 20); S.top = {...S.top, [kind]: {at: Date.now(), ids}}; save();
  }
  return ids.map(x => by.get(x)).filter(Boolean).slice(0, 10);
}
/** Fresh episodes of series you have started, one per series. */
async function fresh() {
  const [l, heard] = await Promise.all([items('includeItemTypes=Episode&filters=IsUnplayed&isMissing=false&limit=300&' + SORT.Neu), items('includeItemTypes=Episode&filters=IsPlayed&limit=3000&enableImages=false&sortBy=DatePlayed&sortOrder=Descending')]);
  const mine = new Set(heard.map(e => e.SeriesId)), seen = new Set();
  return l.filter(e => mine.has(e.SeriesId) && !seen.has(e.SeriesId) && seen.add(e.SeriesId)).slice(0, 16);
}
async function because() {
  const s = (await items('includeItemTypes=Movie,Episode&filters=IsPlayed&sortBy=DatePlayed&sortOrder=Descending&limit=1'))[0];
  return s ? {title: `Weil du ${s.SeriesName || s.Name} gesehen hast`, list: (await api(`/Items/${s.SeriesId || s.Id}/Similar?userId=${S.user}&limit=20${FIELDS}`)).Items} : [];
}
async function resume() {
  const [r, n, played] = await Promise.all([api(`/UserItems/Resume?userId=${S.user}&limit=16&includeItemTypes=Movie,Episode${FIELDS}`).then(x => x.Items), api(`/Shows/NextUp?userId=${S.user}&limit=16&enableResumable=false${FIELDS}`).then(x => x.Items),
    items('includeItemTypes=Episode&filters=IsPlayed&sortBy=DatePlayed&sortOrder=Descending&limit=60&enableImages=false')]), last = {};
  for (const e of played) last[e.SeriesId] = last[e.SeriesId] || e.UserData.LastPlayedDate || '';
  return Logic.merge(r, n, last, 16);
}
const some = 'sortBy=Random&limit=20&', newest = SORT.Neu + '&limit=20';
/** key: title, shape, loader, fewest titles to show it */
const ROWS = {
  resume: ['Weiterschauen', 'wide', resume, 1], later: ['Später ansehen', 'poster', () => shows('filters=Likes&limit=40&' + SORT.Neu), 1], fresh: ['Neu in deinen Serien', 'wide', fresh, 1], because: ['Weil du … gesehen hast', 'poster', because, 3],
  topMovie: ['Top 10 Filme', 'poster rank', () => top10('movie'), 3], topShow: ['Top 10 Serien', 'poster rank', () => top10('tv'), 3], fav: ['Favoriten', 'poster', () => shows('filters=IsFavorite&limit=40&' + byName), 1],
  movies: ['Neu bei Filmen', 'poster', () => items('includeItemTypes=Movie&' + newest), 3], series: ['Neu bei Serien', 'poster', () => items('includeItemTypes=Series&' + newest), 3], best: ['Hoch bewertet', 'poster', () => shows('minCommunityRating=7.5&filters=IsUnplayed&' + some), 3],
  drama: ['Drama', 'poster', () => shows('genres=Drama&' + some), 3], action: ['Action', 'poster', () => shows('genres=' + q('Action|Action & Adventure') + '&' + some), 3], sets: ['Sammlungen', 'poster', () => items('includeItemTypes=BoxSet&sortBy=Random&limit=20'), 3], albums: ['Neue Alben', 'square', async () => items('includeItemTypes=MusicAlbum&' + newest + await musicScope()), 3],
};
/** The user's order; rows that came with an update follow at the end. */
const rowOrder = () => { const o = (opt('rows') || []).filter(k => ROWS[k]); return [...o, ...Object.keys(ROWS).filter(k => !o.includes(k))]; };
const rowOn = k => !(opt('hidden') || []).includes(k);
function rowPanel() {
  const box = h('div', {className: 'rows'}), d = panel('Reihen der Startseite', h('p', {}, 'Ausschalten, was du nicht brauchst, und mit den Pfeilen sortieren.'), box, h('div', {className: 'head'}, pill('Zurücksetzen', () => { put('rows', []); put('hidden', []); draw(); }), pill('Fertig', () => d.close(), true)));
  const move = (k, by) => { const o = rowOrder(), i = o.indexOf(k), n = i + by; if (n < 0 || n >= o.length) return; [o[i], o[n]] = [o[n], o[i]]; put('rows', o); draw(); };
  const draw = () => box.replaceChildren(...rowOrder().map(k => { const c = h('input', {type: 'checkbox', className: 'switch', checked: rowOn(k), ariaLabel: ROWS[k][0], onchange: () => put('hidden', c.checked ? opt('hidden').filter(x => x !== k) : [...(opt('hidden') || []), k])}); return h('div', {className: 'set'}, h('span', {}, ROWS[k][0]), icon('up', 'Nach oben', () => move(k, -1)), icon('down', 'Nach unten', () => move(k, 1)), c); }));
  draw();
}

// ------------------------------------------------------------------ single film or series
const circle = p => h('button', {className: 'card person', onclick: () => { location.hash = '#/person/' + p.Id; }}, h('span', {className: 'pic'}, img(pic(p.Id, 'Primary', p.PrimaryImageTag, 240))), h('b', {}, p.Name), h('small', {}, p.Role || {Director: 'Regie', Writer: 'Drehbuch', Producer: 'Produktion', Composer: 'Musik'}[p.Type] || ''));
const castRow = i => { const l = (i.People || []).filter((p, k, a) => a.findIndex(x => x.Id === p.Id) === k).slice(0, 24); return l.length ? strip('Besetzung und Team', l.map(circle)) : null; };
/** Trailer on the server first; else the link, which opens in the normal browser. */
async function trailer(i) {
  const l = i.LocalTrailerCount ? await api(`/Items/${i.Id}/LocalTrailers?userId=${S.user}`).catch(() => []) : [], far = (i.RemoteTrailers || []).find(t => /^https:\/\//.test(t.Url));
  l[0] ? Video.play(l[0], 0) : far ? h('a', {href: far.Url, target: '_blank', rel: 'noopener'}).click() : toast('Es gibt keinen Trailer.');
}
const trailerB = i => (i.LocalTrailerCount || (i.RemoteTrailers || []).length) ? pill('Trailer', () => trailer(i)) : null;
/** Extras and theme songs, like "Bonusmaterial" on the phone. */
async function extras(i) {
  const [l, t] = await Promise.all([i.SpecialFeatureCount ? api(`/Items/${i.Id}/SpecialFeatures?userId=${S.user}`).catch(() => []) : [], api(`/Items/${i.Id}/ThemeSongs?userId=${S.user}&inheritFromParent=true`).then(r => r.Items, () => [])]);
  const own = {ImageTags: {}, AlbumId: i.SeriesId || i.Id, AlbumPrimaryImageTag: i.SeriesPrimaryImageTag || (i.ImageTags || {}).Primary}, list = t.map((x, k) => ({...x, ...(!(x.ImageTags || {}).Primary && own), Name: /^theme/i.test(x.Name) ? 'Titelmusik' + (t.length > 1 ? ' ' + (k + 1) : '') : x.Name, Artists: x.Artists && x.Artists.length ? x.Artists : [i.SeriesName || i.Name]}));
  return [row('Extras', l, 'wide still'), strip('Titelmusik', list.map((x, k) => h('button', {className: 'card square', onclick: () => { Theme.stop(); Music.start(list, k); }}, h('span', {className: 'pic'}, img(cover(x))), h('b', {}, x.Name), h('small', {}, Logic.time((x.RunTimeTicks || 0) / TICKS)))))];
}
const laterB = i => { let on = !!(i.UserData || {}).Likes; const b = icon('clock', 'Später ansehen', async () => { if (await setLater(i, !on)) set(!on); }), set = x => { on = x; b.classList.toggle('on', on); b.ariaPressed = String(on); }; set(on); return b; };
const chapterRow = i => (i.Chapters || []).length > 1 ? strip('Kapitel', i.Chapters.map((c, k) => h('button', {className: 'card wide still', onclick: () => Video.play(i, c.StartPositionTicks / TICKS)}, h('span', {className: 'pic'}, img(c.ImageTag ? `${S.server}/Items/${i.Id}/Images/Chapter/${k}?maxHeight=240&quality=80&tag=${c.ImageTag}` : '')), h('b', {}, c.Name || 'Kapitel ' + (k + 1)), h('small', {}, Logic.time(c.StartPositionTicks / TICKS))))) : null;
function fileInfo(i) {
  const m = (i.MediaSources || [])[0] || {}, of = t => (m.MediaStreams || []).filter(s => s.Type === t), v = of('Video')[0], names = t => of(t).map(s => s.DisplayTitle || s.Language).join('\n');
  const l = [['Bild', v && [`${v.Width} × ${v.Height}`, (v.Codec || '').toUpperCase(), v.VideoRangeType, v.BitDepth && v.BitDepth + ' Bit'].filter(Boolean).join(' · ')], ['Ton', names('Audio')], ['Untertitel', names('Subtitle')], ['Bitrate', m.Bitrate && (m.Bitrate / 1e6).toFixed(1).replace('.', ',') + ' Mbit/s'], ['Dateigröße', m.Size && (m.Size / 1073741824).toFixed(2).replace('.', ',') + ' GB'],
    ['Originaltitel', i.OriginalTitle !== i.Name && i.OriginalTitle], ['Studio', (i.Studios || []).map(s => s.Name).slice(0, 4).join(', ')], ['Hinzugefügt', i.DateCreated && new Date(i.DateCreated).toLocaleDateString('de')]];
  panel(i.Name, h('div', {className: 'rows info'}, ...l.filter(x => x[1]).map(([n, x]) => h('div', {className: 'set'}, h('span', {}, n), h('span', {className: 'val'}, x)))));
}
/** Theme of a film or series, quietly, while its page is open. */
const Theme = {
  async play(i) {
    this.stop();
    if (!opt('theme') || !Music.a.paused || Video.v) return;
    const at = this.at = location.hash, r = await api(`/Items/${i.Id}/ThemeSongs?userId=${S.user}&inheritFromParent=true`).catch(() => null), t = r && r.Items[0];
    if (!t || this.at !== at || location.hash !== at || Video.v || !Music.a.paused) return;
    this.a = new Audio(`${S.server}/Audio/${t.Id}/stream?static=true`); this.a.volume = (S.volume ?? 1) * .35; this.a.play().catch(() => {});
  },
  stop() { this.at = ''; if (this.a) { this.a.pause(); this.a = null; } },
};
/** Trailer behind the title, once the page has been open for a moment. */
async function clip(i) {
  const at = location.hash, l = opt('clip') && i.LocalTrailerCount ? await api(`/Items/${i.Id}/LocalTrailers?userId=${S.user}`).catch(() => []) : [];
  if (!l[0]) return;
  await new Promise(r => setTimeout(r, 1500));
  const box = document.querySelector('#page .hero');
  if (location.hash !== at || !box || Video.v || scrollY > 200) return;
  const v = h('video', {muted: !opt('clipSound') || !Music.a.paused, volume: S.volume ?? 1, playsInline: true, onended() { this.remove(); }, onerror() { this.remove(); }, onplaying() { this.classList.add('on'); }, src: `${S.server}/Videos/${l[0].Id}/stream?static=true&mediaSourceId=${l[0].Id}`});
  box.firstChild.after(v); v.play().catch(() => v.remove());
  const t = setInterval(() => { if (!v.isConnected || Video.v) { v.pause(); v.remove(); clearInterval(t); } }, 500);
}
/** The key lies on the server (display preferences), so all devices of this user share it. */
const tmdbKey = () => enter('TMDB-Schlüssel', {note: 'Für die Top 10 der Woche. Den kostenlosen Schlüssel gibt es bei themoviedb.org unter Einstellungen, API. Er liegt auf deinem Server und gilt für alle deine Geräte. Leer lassen löscht ihn.', type: 'password', max: 400, empty: true}, async k => {
  const path = `/DisplayPreferences/firefree?userId=${S.user}&client=firefree`, d = await api(path).catch(() => null);
  if (!d) return failed();
  d.CustomPrefs = {...d.CustomPrefs, tmdbKey: k.trim()};
  if (await change('POST', path, 'Gespeichert', d)) { S.top = {}; save(); }
});
async function surprise(type) {
  const l = await items(`includeItemTypes=${type}&filters=IsUnplayed&sortBy=Random&limit=200`).catch(() => null); // many: child mode takes some out
  l && l.length ? open(l[0]) : toast(l ? 'Du hast schon alles gesehen.' : 'Der Server antwortet nicht.');
}

Object.assign(pages, {
  async home() {
    const get = async k => { const [title, shape, load, min] = ROWS[k], r = await load().catch(() => []), l = r.list || r; return l.length >= min ? row(r.title || title, l, shape) : null; };
    const keys = rowOrder().filter(rowOn), late = k => /^top/.test(k) && !topIds(k === 'topMovie' ? 'movie' : 'tv'), hole = {};
    const [pool, ...rows] = await Promise.all([Promise.all([items('includeItemTypes=Movie&' + newest), items('includeItemTypes=Series&' + newest)]), ...keys.map(k => late(k) ? hole[k] = h('div') : get(k))]);
    for (const k in hole) get(k).then(e => e ? hole[k].replaceWith(e) : hole[k].remove()); // the internet may be slow: the page does not wait for it
    const top = pool.flat().filter(i => (i.BackdropImageTags || []).length).sort(() => Math.random() - .5).slice(0, 7);
    return [top.length && slides(top), Logic.season(new Date()) && h('a', {className: 'yearly', href: '#/year'}, h('b', {}, 'Dein Jahr'), h('small', {}, 'Was du gehört und gesehen hast')), ...rows];
  },

  async list(type, sort = 'Name', genre = '', open = '') {
    const film = type !== 'Series', set = type === 'BoxSet', by = {...SORT, Jahr: 'sortBy=ProductionYear,SortName&sortOrder=Descending'}, go = (s, g, o) => { location.hash = `#/list/${type}/${s}/${encodeURIComponent(g)}/${o}`; };
    const [list, genres] = await Promise.all([items(`includeItemTypes=${type}&collapseBoxSetItems=false&${by[sort] || byName}${genre ? '&genres=' + q(genre) : ''}${open ? '&filters=IsUnplayed' : ''}`), set ? [] : api(`/Genres?userId=${S.user}&includeItemTypes=${type}&${byName}`).then(r => r.Items, () => [])]);
    const pick = select(genre, [['', 'Alle Genres'], ...genres.map(g => [g.Name, g.Name])], v => go(sort, v, open)); pick.ariaLabel = 'Genre';
    return [h('div', {className: 'head'}, h('h1', {}, set ? 'Sammlungen' : film ? 'Filme' : 'Serien'), h('small', {}, list.length), ...(set ? [] : Object.keys(by).map(k => pill(k, () => go(k, genre, open), k === sort))), !set && pick, !set && pill('Ungesehen', () => go(sort, genre, open ? '' : 1), !!open),
      film && pill('Sammlungen', () => { location.hash = set ? '#/list/Movie' : '#/list/BoxSet'; }, set), !set && pill('Überrasch mich', () => surprise(type), null, 'shuffle')), grid(list, 'poster')];
  },

  async person(id) {
    const [p, l] = await Promise.all([api(`/Items/${id}?userId=${S.user}`), shows(`personIds=${id}&sortBy=ProductionYear&sortOrder=Descending`)]), born = p.PremiereDate && new Date(p.PremiereDate).getFullYear(), died = p.EndDate && new Date(p.EndDate).getFullYear();
    return [h('section', {className: 'album who'}, img(pic(id, 'Primary', (p.ImageTags || {}).Primary, 480)), h('div', {}, h('h1', {}, p.Name), h('p', {className: 'mute'}, [born && (died ? `${born} bis ${died}` : 'Geboren ' + born), (p.ProductionLocations || [])[0]].filter(Boolean).join(' · ')), h('p', {className: 'about'}, p.Overview || ''))), h('h2', {}, 'In deiner Sammlung'), grid(l, 'poster')];
  },

  async year(y) {
    const now = new Date(); y = +y || Logic.year(now);
    const get = (type, n) => api(`/Items?userId=${S.user}&recursive=true&includeItemTypes=${type}&filters=IsPlayed&sortBy=DatePlayed&sortOrder=Descending&limit=${n}&enableImageTypes=Primary&imageTypeLimit=1`).then(r => r.Items);
    const [a, m, e] = await Promise.all([get('Audio', 6000), get('Movie', 1000), get('Episode', 5000)]), r = Logic.review([...a, ...m, ...e], y), hours = n => n < 90 ? n + ' Minuten' : Math.round(n / 60) + ' Stunden';
    const big = (n, t) => h('div', {}, h('b', {}, n), h('small', {}, t)), top = (title, l) => l.length ? h('section', {}, h('h2', {}, title), h('ol', {className: 'top'}, ...l.map(x => h('li', {}, h('button', {className: 'track hit', disabled: !x.id, onclick: () => open({Id: x.id})}, img(x.item ? poster(x.item) : ''), h('span', {className: 'tt'}, h('b', {}, x.name), h('small', {}, x.note))))))) : null;
    return [h('div', {className: 'head'}, h('h1', {}, 'Dein Jahr ' + y), pill(String(y - 1), () => { location.hash = '#/year/' + (y - 1); }), y < now.getFullYear() && pill(String(y + 1), () => { location.hash = '#/year/' + (y + 1); })),
      r.count ? h('div', {className: 'big'}, big(hours(r.music), 'Musik gehört'), big(hours(r.watch), 'Filme und Serien geschaut'), big(r.songs, 'verschiedene Lieder'), big(r.films, 'Filme'), big(r.episodes, 'Folgen')) : h('p', {className: 'mute'}, 'Für dieses Jahr gibt es noch nichts zu erzählen.'),
      h('div', {className: 'columns'}, top('Lieder', r.topSongs), top('Künstler', r.topArtists), top('Serien', r.topSeries), top('Filme', r.topFilms)), h('small', {}, 'Geschätzt: Der Server merkt sich nur, wie oft und wann zuletzt etwas lief.')];
  },
});
