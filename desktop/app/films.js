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
/** The episodes seen, the latest first, and everything started: asked once for all rows of a start page. */
let seenEps = null, started = null, news = {};
const latest = type => news[type] = news[type] || items(`includeItemTypes=${type}&${newest}`); // for the big pictures and for the row
const watched = () => seenEps = seenEps || api(`/Items?userId=${S.user}&recursive=true&includeItemTypes=Episode&filters=IsPlayed&limit=3000&enableImages=false&sortBy=DatePlayed&sortOrder=Descending`).then(r => r.Items);
/** Fresh episodes of series you have started, one per series. */
async function fresh() {
  const [l, heard] = await Promise.all([items('includeItemTypes=Episode&filters=IsUnplayed&isMissing=false&limit=300&' + SORT.Neu), watched()]);
  const mine = new Set(heard.map(e => e.SeriesId)), seen = new Set();
  return l.filter(e => mine.has(e.SeriesId) && !seen.has(e.SeriesId) && seen.add(e.SeriesId)).slice(0, 16);
}
async function because() {
  const s = (await items('includeItemTypes=Movie,Episode&filters=IsPlayed&sortBy=DatePlayed&sortOrder=Descending&limit=1'))[0];
  return s ? {title: `Weil du ${s.SeriesName || s.Name} gesehen hast`, list: (await api(`/Items/${s.SeriesId || s.Id}/Similar?userId=${S.user}&limit=20${FIELDS}`)).Items} : [];
}
/** `left`: what was not watched for more than 90 days, else what is going on. */
async function resume(left) {
  const [r, n, played] = await (started = started || Promise.all([api(`/UserItems/Resume?userId=${S.user}&limit=50&includeItemTypes=Movie,Episode${FIELDS}`).then(x => x.Items), api(`/Shows/NextUp?userId=${S.user}&limit=50&enableResumable=false${FIELDS.replace('fields=', 'fields=DateCreated,')}`).then(x => x.Items), watched()])), last = {};
  for (const e of played) last[e.SeriesId] = last[e.SeriesId] || e.UserData.LastPlayedDate || '';
  return Logic.merge(r, n, last, 16, Date.now(), left);
}
/** The next film of the smallest collection of films this one is in, or null. */
async function sequel(film) {
  const get = path => api(path, {raw: true}).then(r => r.Items); // raw: child mode must not make a mixed collection look like one of films
  const sets = await get(`/Items/${film.Id}/Collections?userId=${S.user}`).catch(e => { if (e.status !== 404) throw e; return get(`/Items?userId=${S.user}&recursive=true&includeItemTypes=BoxSet`); }); // older servers: look into all of them
  const next = Logic.sequel(film, await Promise.all(sets.map(s => get(`/Items?userId=${S.user}&parentId=${s.Id}`))));
  return next && (await Kids.filter([next]))[0] || null;
}
const some = 'sortBy=Random&limit=20&', newest = SORT.Neu + '&limit=20';
/** key: title, shape, loader, fewest titles to show it */
const ROWS = {
  resume: ['Weiterschauen', 'wide', () => resume(false), 1], later: ['Merkliste', 'poster', () => shows('filters=Likes&limit=40&' + SORT.Neu), 1], fresh: ['Neu in deinen Serien', 'wide', fresh, 1], because: ['Weil du … gesehen hast', 'poster', because, 3],
  topMovie: ['Top 10 Filme', 'poster rank', () => top10('movie'), 3], topShow: ['Top 10 Serien', 'poster rank', () => top10('tv'), 3], fav: ['Favoriten', 'poster', () => shows('filters=IsFavorite&limit=40&' + byName), 1],
  movies: ['Neu bei Filmen', 'poster', () => latest('Movie'), 3], series: ['Neu bei Serien', 'poster', () => latest('Series'), 3], best: ['Hoch bewertet', 'poster', () => shows('minCommunityRating=7.5&filters=IsUnplayed&' + some), 3],
  drama: ['Drama', 'poster', () => shows('genres=Drama&' + some), 3], action: ['Action', 'poster', () => shows('genres=' + q('Action|Action & Adventure') + '&' + some), 3], sets: ['Sammlungen', 'poster', () => items('includeItemTypes=BoxSet&sortBy=Random&limit=20'), 3], albums: ['Neue Alben', 'square', async () => items('includeItemTypes=MusicAlbum&' + newest + await musicScope()), 3],
  left: ['Liegen geblieben', 'wide', () => resume(true), 1],
};
/** The same for the overview of the music. */
const MUSIC_ROWS = {
  made: ['Für dich gemacht', () => strip('Für dich gemacht', [tile('DJ', 'Spielt und erzählt', ['#C0266B', '#5A2BD0'], () => Dj.open()), tile('Mix der Woche', 'Neu für dich', ['#1E8C6E', '#1E6BD0'], () => { location.hash = '#/mix/week'; }),
    tile('Mix zur Tageszeit', Logic.greeting(Taste.part()), ['#E0A82B', '#C0266B'], () => { location.hash = '#/mix/day'; }),
    ...Taste.rules().map(r => Object.assign(tile(r.name, Logic.ruleText(r), ['#2B5BE0', '#7A3BD6'], () => { location.hash = '#/mix/rule-' + r.id; }), {oncontextmenu: e => { e.preventDefault(); Taste.editRule(r); }})),
    tile('Auto-Playlist', 'Neu nach deinen Regeln', ['#3A3A40', '#5A6270'], () => Taste.editRule())])],
  mixes: ['Mixe', () => strip('Mixe', MIXES.map((m, k) => tile(m[0], m[1], m.slice(3), () => { location.hash = '#/mix/' + k; })))],
  past: ['Dein Verlauf', () => Past.strip()],
  heard: ['Zuletzt gehört', async scope => {
    const last = await songs('filters=IsPlayed&sortBy=DatePlayed&sortOrder=Descending&limit=60', scope), seen = new Set();
    return row('Zuletzt gehört', last.filter(t => t.AlbumId && !seen.has(t.AlbumId) && seen.add(t.AlbumId)).slice(0, 20).map(t => ({...t, Type: 'MusicAlbum', Id: t.AlbumId, Name: t.Album, ImageTags: {Primary: t.AlbumPrimaryImageTag}, UserData: {}})), 'square');
  }],
  fresh: ['Neu von deinen Künstlern', () => Fresh.box()],
  albums: ['Neue Alben', async scope => row('Neue Alben', await items('includeItemTypes=MusicAlbum&limit=24&' + SORT.Neu + scope), 'square')],
  lists: ['Deine Playlists', async () => row('Deine Playlists', await items('includeItemTypes=Playlist&limit=24&sortBy=DateLastContentAdded&sortOrder=Descending'), 'square')],
};
/** The user's order; rows that came with an update follow at the end. */
const rowOrder = (all, key) => { const o = (opt(key) || []).filter(k => all[k]); return [...o, ...Object.keys(all).filter(k => !o.includes(k))]; };
const rowOn = (k, off) => !(opt(off) || []).includes(k);
function rowPanel(title, all, key, off) {
  const box = h('div', {className: 'rows'}), d = panel(title, h('p', {}, 'Ausschalten, was du nicht brauchst, und mit den Pfeilen sortieren.'), box, h('div', {className: 'head'}, pill('Zurücksetzen', () => { put(key, []); put(off, []); draw(); }), pill('Fertig', () => d.close(), true)));
  const move = (k, by) => { const o = rowOrder(all, key), i = o.indexOf(k), n = i + by; if (n < 0 || n >= o.length) return; [o[i], o[n]] = [o[n], o[i]]; put(key, o); draw(); };
  const draw = () => box.replaceChildren(...rowOrder(all, key).map(k => { const c = h('input', {type: 'checkbox', className: 'switch', checked: rowOn(k, off), ariaLabel: all[k][0], onchange: () => put(off, c.checked ? opt(off).filter(x => x !== k) : [...(opt(off) || []), k])}); return h('div', {className: 'set'}, h('span', {}, all[k][0]), icon('up', 'Nach oben', () => move(k, -1)), icon('down', 'Nach unten', () => move(k, 1)), c); }));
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
/** Trailers, extras and theme songs, like "Bonusmaterial" on TV and phone. */
async function extras(i) {
  const of = (n, p) => n ? api(`/Items/${i.Id}/${p}?userId=${S.user}`).catch(() => []) : [];
  const [tr, l, t] = await Promise.all([of(i.LocalTrailerCount, 'LocalTrailers'), of(i.SpecialFeatureCount, 'SpecialFeatures'), api(`/Items/${i.Id}/ThemeSongs?userId=${S.user}&inheritFromParent=true`).then(r => r.Items, () => [])]);
  const own = {ImageTags: {}, AlbumId: i.SeriesId || i.Id, AlbumPrimaryImageTag: i.SeriesPrimaryImageTag || (i.ImageTags || {}).Primary}, list = t.map((x, k) => ({...x, ...(!(x.ImageTags || {}).Primary && own), Name: /^theme/i.test(x.Name) ? 'Titelmusik' + (t.length > 1 ? ' ' + (k + 1) : '') : x.Name, Artists: x.Artists && x.Artists.length ? x.Artists : [i.SeriesName || i.Name]}));
  const kind = {BehindTheScenes: 'Hinter den Kulissen', DeletedScene: 'Entfallene Szene', Featurette: 'Featurette', Interview: 'Interview', Clip: 'Clip', Scene: 'Szene'}, tile = (src, name, note, x, run) => h('button', {className: 'card wide still', onclick: run}, h('span', {className: 'pic'}, img(src)), h('b', {}, name), h('small', {}, note + ' · ' + Logic.time((x.RunTimeTicks || 0) / TICKS)));
  return [strip('Bonusmaterial', [...tr, ...l].map((x, k) => tile(wide(x) || backdrop(i), k < tr.length ? (tr.length > 1 ? 'Trailer ' + (k + 1) : 'Trailer') : x.Name, k < tr.length ? 'Trailer' : kind[x.ExtraType] || 'Bonus', x, () => Video.play(x, 0)))
    .concat(list.map((x, k) => tile(backdrop(i) || cover(x), x.Name, 'Titelmusik', x, () => { Theme.stop(); Music.start(list, k); }))))];
}
const laterB = i => { let on = !!(i.UserData || {}).Likes; const b = icon('clock', 'Merken', async () => { if (await setLater(i, !on)) set(!on); }), set = x => { on = x; b.classList.toggle('on', on); b.ariaPressed = String(on); }; set(on); return b; };
const chapterRow = i => {
  const l = Logic.chapters(i.Chapters), bare = [];
  if (l.length < 2) return null;
  const row = strip('Kapitel', l.map(c => {
    const cv = c.ImageTag ? null : h('canvas', {width: 320, hidden: true}), s = c.StartPositionTicks / TICKS;
    if (cv) bare.push([cv, s + 10]); // 10 s in: 0:00 is mostly black
    return h('button', {className: 'card wide still', onclick: () => Video.play(i, s)}, h('span', {className: 'pic'}, cv || img(`${S.server}/Items/${i.Id}/Images/Chapter/${c.k}?maxHeight=240&quality=80&tag=${c.ImageTag}`)), h('b', {}, c.Name), h('small', {}, Logic.time(s)));
  }));
  const f = bare.length && frames(i.Id, i.Trickplay); // no chapter picture on the server: the one from scrubbing, once the row is seen
  if (f) new IntersectionObserver(async (e, eye) => {
    if (!e.some(x => x.isIntersecting)) return;
    eye.disconnect();
    for (const [cv, s] of bare) if (cv.isConnected) await f.still(cv, s).catch(() => {});
    f.close();
  }).observe(row);
  return row;
};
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
  stop() { Sample.stop(false); this.at = ''; if (this.a) { this.a.pause(); this.a = null; } },
};
/** "Dein Jahr" as a full-screen story: the songs of the year play along, one question to answer, every song and title can be clicked. */
const Story = {
  open(y, r, heard) {
    this.close(); Music.pause(); Theme.stop(); clipOff();
    const some = k => (r.topSeries[k % (r.topSeries.length || 1)] || r.topFilms[0] || {}).id, songOf = id => heard.find(t => ((t.ArtistItems || [])[0] || {}).Id === id), tops = r.topSongs.slice(0, 5), arts = r.topArtists.slice(0, 5), hours = n => n < 90 ? [n, 'Minuten'] : [Math.round(n / 60), 'Stunden'];
    const count = (n, t, id) => { const b = win(h('b', {className: 'huge'}, '0'), id), t0 = performance.now(), f = () => { const p = Math.min(1, (performance.now() - t0) / 1400); b.textContent = Math.round(n * (1 - (1 - p) ** 3)).toLocaleString('de'); if (p < 1 && b.isConnected !== false) requestAnimationFrame(f); }; requestAnimationFrame(f); return [b, h('p', {}, t)]; };
    const list = (l, tap) => h('div', {className: 'ranks'}, ...l.map((x, k) => { const b = h('button', {onclick: e => { e.stopPropagation(); tap(x, b); }}, h('i', {}, k + 1), img(x.item ? poster(x.item) : ''), h('span', {}, h('b', {}, x.name), h('small', {}, x.note))); b.style.animationDelay = k * 90 + 'ms'; return b; }));
    const mix = () => { const l = r.topSongs.map(x => x.item); this.close(); Music.start(l, 0); };
    const play = (x, b) => { this.sound(x.item); b.parentNode.querySelectorAll('.on').forEach(o => o.classList.remove('on')); b.classList.add('on'); this.wait(20000); };
    /** A ranking over the whole window: the first fills it, a click on a small picture brings another one with its music. */
    const gallery = (kick, l, artist) => {
      const small = h('small'), name = h('div', {className: 'logo'}), note = h('p'), strip = h('div', {className: 'strip' + (artist ? ' round' : '')}, ...l.map((x, k) => h('button', {ariaLabel: x.name, title: x.name, onclick: e => { e.stopPropagation(); clearInterval(turn); pick(k, true); this.wait(15000); }}, img(x.item ? poster(x.item) : ''))));
      const pick = (k, sound) => {
        const x = l[k]; [...strip.children].forEach((b, n) => b.classList.toggle('on', n === k)); small.textContent = kick + (l.length > 1 ? '  ·  Platz ' + (k + 1) : ''); note.textContent = x.note;
        const word = h('b', {}, x.name); name.replaceChildren(word); this.scene(x.id, artist);
        if (!artist) { const i = h('img', {alt: x.name, src: `${S.server}/Items/${x.id}/Images/Logo?maxWidth=900`}); i.onload = () => word.replaceWith(i); }
        if (sound) artist ? this.sound(songOf(x.id)) : this.music(x.id);
      };
      let n = 0; const turn = setInterval(() => { if (!strip.isConnected || ++n >= l.length) return clearInterval(turn); pick(n); }, 15000 / l.length);
      pick(0); return [small, name, note, l.length > 1 && strip].filter(Boolean);
    };
    const win = (b, id) => { if (id) { b.classList.add('win'); b.style.backgroundImage = `linear-gradient(#ffffff55,#ffffff55),url("${S.server}/Items/${id}/Images/Backdrop?maxWidth=1280")`; } return b; }; // the picture moves inside the letters
    const series = r.topSeries.slice(0, 5), films = r.topFilms.slice(0, 5);
    const quiz = (question, l, right, answer) => { // guessing first
      const box = h('div', {className: 'guess'}), title = h('p', {}, 'Rate mal.');
      l = Logic.shuffle(l.slice(0, 4));
      box.append(...l.map(x => h('button', {onclick: e => { e.stopPropagation(); if (box.dataset.done) return; box.dataset.done = 1; [...box.children].forEach((b, k) => b.classList.add(l[k] === right ? 'right' : 'wrong')); title.textContent = (x === right ? 'Richtig! ' : 'Knapp daneben. ') + right.name + ': ' + right.note; answer(); this.wait(8000); }}, img(x.item ? poster(x.item) : ''), h('b', {}, x.name))));
      return [h('small', {}, question), box, title];
    };
    const [hm, um] = hours(r.music), [hw, uw] = hours(r.watch);
    this.pages = [
      {song: tops[0], make: () => [h('small', {}, 'Dein Jahr'), win(h('b', {className: 'huge'}, y), some(0)), h('p', {}, 'Lehn dich zurück. Die Musik kommt von dir.')]},
      r.music > 0 && {song: tops[1], make: () => [h('small', {}, 'So lange lief Musik'), ...count(hm, um + ' mit ' + r.songs + ' verschiedenen Liedern', some(2))]},
      arts.length > 2 && {quiz: true, make: () => quiz('Wen hast du am meisten gehört?', arts, arts[0], () => this.sound(songOf(arts[0].id)))}, // the answer plays
      arts.length > 0 && {full: true, item: songOf(arts[0].id), make: () => gallery('Deine Künstler', arts, true)},
      tops.length > 0 && {song: tops[0], long: true, make: () => [h('small', {}, 'Deine Lieder'), list(tops, play), h('p', {}, 'Tippe ein Lied an, dann läuft es.')]},
      r.watch > 0 && {song: tops[2], make: () => [h('small', {}, 'Und geschaut hast du'), ...count(hw, `${uw}: ${r.films} Filme und ${r.episodes} Folgen`, some(1))]},
      series.length > 0 && {full: true, title: series[0].id, make: () => gallery('Deine Serien', series)},
      films.length > 0 && {full: true, title: films[0].id, make: () => gallery('Deine Filme', films)},
      r.travel && {song: tops[1], make: () => [h('small', {}, 'Deine Zeitreise'), h('div', {className: 'travel'}, ...r.travel.map(t => { const f = h('figure', {}, h('img', {alt: '', src: `${S.server}/Items/${t.item.Id}/Images/Backdrop?maxWidth=1280&quality=88`, onerror() { this.remove(); }}), h('figcaption', {}, h('b', {className: 'huge'}, t.year), h('span', {}, t.item.Name))); return f; }))]},
      r.count > 0 && {song: tops[2], long: true, make: () => [h('small', {}, 'Deine Monate'), h('b', {className: 'head2'}, 'Am meisten im ' + new Date(2026, r.best).toLocaleDateString('de-DE', {month: 'long'})), h('div', {className: 'year'}, ...r.months.map((i, k) => { const b = h('figure', {className: k === r.best ? 'best' : i ? '' : 'none', title: i ? i.Name : ''}, i && img(poster(i)), h('figcaption', {}, new Date(2026, k).toLocaleDateString('de-DE', {month: 'short'}))); b.style.animationDelay = k * 70 + 'ms'; return b; }))]},
      {song: tops[0], last: true, make: () => [h('small', {}, 'Das war ' + y), h('b', {className: 'huge'}, 'Danke!'), h('div', {className: 'head'}, tops.length > 0 && pill('Deine Lieder als Mix hören', mix, true, 'play'), pill('Noch einmal', () => this.show(0)), pill('Schließen', () => this.close()))]},
    ].filter(Boolean);
    this.bars = h('div', {className: 'bars'}, ...this.pages.map(() => h('i', {}, h('u'))));
    this.stage = h('div', {className: 'stage'}); this.glow = h('div', {className: 'glow'}); this.back = h('div', {className: 'scene'});
    this.mute = icon(S.storyMute ? 'quiet' : 'loud', 'Ton an oder aus', e => { e.stopPropagation(); S.storyMute = !S.storyMute; save(); setIcon(this.mute, S.storyMute ? 'quiet' : 'loud', 'Ton an oder aus'); if (this.a) this.a.muted = !!S.storyMute; });
    this.box = h('div', {id: 'story', role: 'dialog', ariaLabel: 'Dein Jahr ' + y, onclick: e => this.show(this.at + (e.clientX < innerWidth / 3 ? -1 : 1))}, this.glow, this.back, this.bars, h('div', {className: 'tools'}, this.mute, icon('close', 'Schließen', e => { e.stopPropagation(); this.close(); })), this.stage);
    this.keys = e => { const k = e.key; if (k === 'Escape') this.close(); else if (k === 'ArrowRight') this.show(this.at + 1); else if (k === 'ArrowLeft') this.show(this.at - 1); else if (k !== ' ') return; e.preventDefault(); e.stopImmediatePropagation(); };
    addEventListener('keydown', this.keys, true); addEventListener('hashchange', this.gone = () => this.close(), {once: true});
    document.body.append(this.box); this.show(0);
  },
  show(k) {
    if (k >= this.pages.length || k < 0) return;
    const p = this.pages[this.at = k], t = p.item || p.song && p.song.item;
    [...this.bars.children].forEach((b, n) => { b.className = n < k ? 'past' : ''; });
    this.back.replaceChildren(); this.back.dataset.id = ''; this.box.classList.toggle('full', !!p.full);
    this.stage.replaceChildren(h('div', {className: 'page'}, ...p.make())); if (t) this.sound(t);
    if (p.title) this.music(p.title); // a title without its own music keeps the song
    clearTimeout(this.timer); if (!p.quiz && !p.last) this.wait(p.long || p.full ? 15000 : 8000);
  },
  wait(ms) { const b = this.bars.children[this.at]; b.style.setProperty('--t', ms + 'ms'); b.className = 'run'; clearTimeout(this.timer); this.timer = setTimeout(() => this.show(this.at + 1), ms); },
  /** One sharp picture over the whole window; the next one fades in over it. */
  scene(id, artist) {
    const box = this.back, src = k => `${S.server}/Items/${id}/Images/${k}?maxWidth=1920&quality=88`; if (!id || box.dataset.id === id) return; box.dataset.id = id;
    const bg = h('img', {alt: '', className: artist ? 'who' : '', src: src('Backdrop'), onerror() { if (artist && !this.again) { this.again = true; this.src = src('Primary'); } else this.remove(); }, onload: () => { if (box.dataset.id !== id) return; box.append(bg); setTimeout(() => { while (box.firstChild && box.firstChild !== bg) box.firstChild.remove(); }, 900); }});
  },
  async music(id) {
    const at = this.at, m = await api(`/Items/${id}/ThemeSongs?userId=${S.user}&inheritFromParent=true`).catch(() => null);
    if (this.box && this.at === at && m && m.Items[0]) this.sound({...m.Items[0], RunTimeTicks: 0}, true);
  },
  /** A song from its middle, faded in over the one before. */
  sound(t, title) {
    if (!t || this.playing === t.Id) return;
    this.fade(this.a); this.playing = t.Id;
    const a = this.a = new Audio(`${S.server}/Audio/${t.Id}/stream?static=true`), top = (S.volume ?? 1) * .6;
    a.muted = !!S.storyMute; a.volume = 0; a.currentTime = (t.RunTimeTicks || 0) / TICKS * .35; a.play().catch(() => {});
    const up = setInterval(() => { a.volume = Math.min(top, a.volume + top / 12); if (a.volume >= top || a !== this.a) clearInterval(up); }, 60);
    if (!title) this.glow.replaceChildren(img(poster(t)));
  },
  fade(a) { if (!a) return; const d = setInterval(() => { a.volume = Math.max(0, a.volume - .06); if (!a.volume) { a.pause(); a.removeAttribute('src'); clearInterval(d); } }, 50); },
  close() { if (!this.box) return; clearTimeout(this.timer); this.fade(this.a); this.a = this.playing = null; removeEventListener('keydown', this.keys, true); removeEventListener('hashchange', this.gone); this.back.replaceChildren(); this.box.remove(); this.box = null; },
};
const clipOff = () => document.querySelectorAll('#page .hero video').forEach(v => { v.pause(); v.remove(); });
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
    seenEps = started = null; news = {};
    const get = async k => { const [title, shape, load, min] = ROWS[k], r = await load().catch(() => []), l = r.list || r; return l.length >= min ? row(r.title || title, l, shape) : null; };
    const keys = rowOrder(ROWS, 'rows').filter(k => rowOn(k, 'hidden')), late = k => /^top/.test(k) && !topIds(k === 'topMovie' ? 'movie' : 'tv'), hole = {};
    const pool = Promise.all([latest('Movie'), latest('Series')]).then(l => { const top = l.flat().filter(i => (i.BackdropImageTags || []).length).sort(() => Math.random() - .5).slice(0, 7); return top.length && slides(top); });
    let hero, rows;
    if (arrowed || document.getElementById('page').dataset.at === location.hash) { // the cursor or the place on the page is kept: all at once
      [hero, ...rows] = await Promise.all([pool, ...keys.map(k => late(k) ? hole[k] = h('div') : get(k))]);
      for (const k in hole) get(k).then(e => e ? hole[k].replaceWith(e) : hole[k].remove()); // the internet may be slow: the page does not wait for it
    } else { // grey shapes at once, every row comes in when it is there
      const g = turn, seen = JSON.parse(localStorage.getItem('firefree-rows') || 'null'), full = [];
      hero = bones.hero();
      pool.then(e => e ? hero.replaceWith(e) : hero.remove(), e => { if (g === turn && S.token) document.getElementById('page').replaceChildren(troubled(e)); });
      rows = keys.map(k => { const s = !seen || seen.includes(k) ? bones.row(ROWS[k][0], ROWS[k][1]) : h('div'); full.push(get(k).then(e => { e ? s.replaceWith(e) : s.remove(); return e && k; })); return s; });
      Promise.all(full).then(l => localStorage.setItem('firefree-rows', JSON.stringify(l.filter(Boolean)))); // a row that was empty last time gets no shape
    }
    return [hero, Logic.season(new Date()) && h('a', {className: 'yearly', href: '#/year'}, h('b', {}, 'Dein Jahr'), h('small', {}, 'Was du gehört und gesehen hast')), ...rows];
  },

  async list(type, sort = 'Name', genre = '', open = '', more = '') {
    const film = type !== 'Series', set = type === 'BoxSet', by = {...SORT, Jahr: 'sortBy=ProductionYear,SortName&sortOrder=Descending', ...(film && {Länge: 'sortBy=Runtime,SortName&sortOrder=Descending'})}, go = (s, g, o, m = more) => { location.hash = `#/list/${type}/${s}/${encodeURIComponent(g)}/${o}` + (m && '/' + encodeURIComponent(m)); }, f = Object.fromEntries(new URLSearchParams(more));
    const [all, genres] = await Promise.all([items(`includeItemTypes=${type}&collapseBoxSetItems=false&${by[sort] || byName}${genre ? '&genres=' + q(Logic.genreRaw(genre).join('|')) : ''}${Logic.listFilter(open, f)}`), set ? [] : api(`/Genres?userId=${S.user}&includeItemTypes=${type}&${byName}`).then(r => r.Items, () => [])]);
    const pick = select(genre, [['', 'Alle Genres'], ...Logic.genres(genres).map(g => [g.name, g.name])], v => go(sort, v, open)); pick.ariaLabel = 'Genre';
    const list = f.fsk ? all.filter(i => Logic.allowed(+f.fsk, i)) : all, cards = grid(list, 'poster');
    const filter = () => {
      const now = {...f}, one = (key, title, l) => line(title, '', Object.assign(select(now[key] || '', [['', 'Alle'], ...l], v => { now[key] = v; }), {ariaLabel: title}));
      const d = panel('Filter', one('nur', 'Auswahl', [['angefangen', 'Angefangen'], ['4k', 'In 4K']]), one('ton', 'Tonspur', [['ger,deu', 'Deutsch'], ['eng', 'Englisch'], ['jpn', 'Japanisch']]), one('jahr', 'Jahrzehnt', decades()), one('fsk', 'Freigabe', Kids.LEVELS.slice(1).map(([a, t]) => [a, 'bis ' + t])),
        h('div', {className: 'head'}, pill('Anzeigen', () => { d.close(); go(sort, genre, open, String(new URLSearchParams(Object.entries(now).filter(x => x[1])))); }, true), more && pill('Zurücksetzen', () => { d.close(); go(sort, genre, open, ''); })));
    };
    return [h('div', {className: 'head'}, h('h1', {}, set ? 'Sammlungen' : film ? 'Filme' : 'Serien'), h('small', {}, list.length), ...(set ? [] : Object.keys(by).map(k => pill(k, () => go(k, genre, open), k === sort))), !set && pick, !set && pill('Ungesehen', () => go(sort, genre, open ? '' : 1), !!open), !set && pill('Filter', filter, !!more), sort === 'Name' && toLetter(list, cards),
      film && pill('Sammlungen', () => { location.hash = set ? '#/list/Movie' : '#/list/BoxSet'; }, set), !set && pill('Überrasch mich', () => surprise(type), null, 'shuffle')), cards];
  },

  async person(id) {
    const [p, l] = await Promise.all([api(`/Items/${id}?userId=${S.user}`), shows(`personIds=${id}&sortBy=ProductionYear&sortOrder=Descending`)]), born = p.PremiereDate && new Date(p.PremiereDate).getFullYear(), died = p.EndDate && new Date(p.EndDate).getFullYear();
    return [h('section', {className: 'album who'}, img(pic(id, 'Primary', (p.ImageTags || {}).Primary, 480)), h('div', {}, h('h1', {}, p.Name), h('p', {className: 'mute'}, [born && (died ? `${born} bis ${died}` : 'Geboren ' + born), (p.ProductionLocations || [])[0]].filter(Boolean).join(' · ')), h('p', {className: 'about'}, prose(p.Overview)))), h('h2', {}, 'In deiner Sammlung'), grid(l, 'poster')];
  },

  async year(y) {
    const now = new Date(); y = +y || Logic.year(now);
    const get = (type, n) => api(`/Items?userId=${S.user}&recursive=true&includeItemTypes=${type}&filters=IsPlayed&sortBy=DatePlayed&sortOrder=Descending&limit=${n}&enableImageTypes=Primary&imageTypeLimit=1`).then(r => r.Items);
    const [a, m, e] = await Promise.all([get('Audio', 6000), get('Movie', 1000), get('Episode', 5000)]), r = Logic.review([...a, ...m, ...e], y), hours = n => n < 90 ? n + ' Minuten' : Math.round(n / 60) + ' Stunden';
    const big = (n, t) => h('div', {}, h('b', {}, n), h('small', {}, t)), top = (title, l) => l.length ? h('section', {}, h('h2', {}, title), h('ol', {className: 'top'}, ...l.map(x => h('li', {}, h('button', {className: 'track hit', disabled: !x.id, onclick: () => open({Id: x.id})}, img(x.item ? poster(x.item) : ''), h('span', {className: 'tt'}, h('b', {}, x.name), h('small', {}, x.note))))))) : null;
    return [h('div', {className: 'head'}, h('h1', {}, 'Dein Jahr ' + y), pill(String(y - 1), () => { location.hash = '#/year/' + (y - 1); }), y < now.getFullYear() && pill(String(y + 1), () => { location.hash = '#/year/' + (y + 1); })),
      r.count > 0 && h('div', {className: 'head'}, pill('Rückblick mit Musik starten', () => Story.open(y, r, a), true, 'play')),
      r.count ? h('div', {className: 'big'}, big(hours(r.music), 'Musik gehört'), big(hours(r.watch), 'Filme und Serien geschaut'), big(r.songs, 'verschiedene Lieder'), big(r.films, 'Filme'), big(r.episodes, 'Folgen')) : h('p', {className: 'mute'}, 'Für dieses Jahr gibt es noch nichts zu erzählen.'),
      h('div', {className: 'columns'}, top('Lieder', r.topSongs), top('Künstler', r.topArtists), top('Serien', r.topSeries), top('Filme', r.topFilms)), h('small', {}, 'Geschätzt: Der Server merkt sich nur, wie oft und wann zuletzt etwas lief.')];
  },
});
