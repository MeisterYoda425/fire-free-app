'use strict';
// Rules shared with the Android player (SearchIndex.java, PhoneNextUp.java, AudioLogic.java). No DOM in here: test.js runs it in node.
const Logic = (() => {
  const fold = s => (s || '').normalize('NFD').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
  /** Folded for searching: ß = ss and ä/ae, ö/oe, ü/ue are the same. */
  const key = s => fold((s || '').replace(/ß/g, 'ss')).replace(/ae/g, 'a').replace(/oe/g, 'o').replace(/ue/g, 'u');
  const words = s => (s || '').split(/[^\p{L}\p{N}'’\p{M}]+/u).map(key).filter(Boolean);

  /** Edit distance where swapping two neighbours counts 1; cap + 1 when larger than cap. */
  function dist(a, b, cap) {
    if (Math.abs(a.length - b.length) > cap) return cap + 1;
    let p2 = null, p = Array.from({length: b.length + 1}, (_, j) => j);
    for (let i = 1; i <= a.length; i++) {
      const c = [i];
      for (let j = 1; j <= b.length; j++) {
        c[j] = Math.min(p[j] + 1, c[j - 1] + 1, p[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
        if (i > 1 && j > 1 && a[i - 1] === b[j - 2] && a[i - 2] === b[j - 1]) c[j] = Math.min(c[j], p2[j - 2] + 1);
      }
      p2 = p; p = c;
    }
    return Math.min(p[b.length], cap + 1);
  }

  const known = new Map(); // typed word -> word of the library -> how well it fits: thousands of songs share their artists' and albums' words, and the next letter leaves the words before it alone
  function wordQ(q, ws) {
    const cap = q.length >= 8 ? 2 : q.length >= 4 ? 1 : 0;
    let best = 0, fits = cap && known.get(q);
    if (cap && !fits) { if (known.size > 9) known.clear(); known.set(q, fits = new Map()); }
    for (const w of ws) {
      if (w === q) return 100;
      let s = cap ? fits.get(w) : 0;
      if (cap && s != null) { if (s > best) best = s; continue; }
      s = 0;
      if (w.startsWith(q)) s = 80;
      else if (q.length >= 3 && w.includes(q)) s = 50;
      else if (cap && w.length >= 3) {
        const d = dist(q, w, cap);
        s = d <= cap ? 50 - 10 * d : q.length >= 5 && w.length > q.length && dist(q, w.slice(0, q.length), 1) <= 1 ? 20 : 0;
      }
      if (cap) fits.set(w, s);
      if (s > best) best = s;
    }
    return best;
  }

  /** Search entry of a Jellyfin item; `name` overrides the title (original title of a film). */
  function entry(item, name, words, key) {
    const n = name || item.Name || '', artist = item.Type === 'Audio' ? (item.Artists || [])[0] || item.AlbumArtist || '' : item.Type === 'MusicAlbum' ? item.AlbumArtist || '' : '';
    return {item, nw: words(n), aw: words(artist), alw: item.Type === 'Audio' ? words(item.Album) : [], nj: key(n), aj: key(artist), plays: Math.min((item.UserData || {}).PlayCount || 0, 50)};
  }

  function index(items) {
    const out = [], once = (f, m = new Map()) => t => { let r = m.get(t); if (r === undefined) m.set(t, r = f(t)); return r; }, w = once(words), k = once(key); // the same artists and albums again and again
    for (const i of items) {
      out.push(entry(i, '', w, k));
      if (i.OriginalTitle && i.OriginalTitle !== i.Name) out.push(entry(i, i.OriginalTitle, w, k));
    }
    return out;
  }

  function score(qw, e, miss) {
    const qf = qw.join('');
    let sum = 0;
    for (const q of qw) {
      const s = Math.max(wordQ(q, e.nw) * 10, wordQ(q, e.aw) * 7, wordQ(q, e.alw) * 5);
      if (!s && --miss < 0) {
        const j = qf.length < 4 ? 0 : e.nj === qf ? 1500 : e.nj.startsWith(qf) ? 950 : e.aj === qf ? 700 : qf.length >= 6 && e.nj.includes(qf) ? 480 : 0;
        return j && j + e.plays;
      }
      sum += s;
    }
    return sum / qw.length + (e.nj === qf ? 600 : e.nj.startsWith(qf) ? 200 : 0) + e.plays;
  }

  /** Best items first. If nothing fits all of three or more words, one may be wrong. Typo matches go when something fits much better. */
  function search(ix, query, types, limit) {
    const qw = words(query);
    if (!qw.length) return [];
    let hit = [];
    for (let miss = 0; miss <= (qw.length >= 3 ? 1 : 0) && !hit.length; miss++)
      for (const e of ix) if (types.includes(e.item.Type)) { const s = score(qw, e, miss); if (s > 0) hit.push([s, e.item]); }
    hit.sort((a, b) => b[0] - a[0]);
    const seen = new Set();
    return hit.filter(([s, i]) => s * 2 >= hit[0][0] && !seen.has(i.Id) && seen.add(i.Id)).slice(0, limit).map(h => h[1]);
  }

  /** "Weiterschauen": started items and next episodes in one row, one per series, the newer one wins. played: series id -> last watched. */
  /** Age bucket (0, 6, 12, 16, 18) of an official rating, null for none or unreadable. */
  /** The rating to show: only a German one, always written the same; others are not converted. Child mode keeps reading the original. */
  const fsk = rating => { const m = /^(?:FSK[ -]?|DE[-/])(0|6|12|16|18)$/i.exec(String(rating || '').trim()); return m ? 'FSK ' + m[1] : ''; };
  /** The genres of films and series as shown, with the names they may have on the server. */
  const GENRES = {Action: ['Action & Adventure'], Abenteuer: ['Adventure', 'Action & Adventure'], Animation: [], Komödie: ['Comedy'], Krimi: ['Crime'], Dokumentation: ['Documentary', 'Dokumentarfilm'], Drama: [], Familie: ['Family'], Fantasy: ['Sci-Fi & Fantasy'], Historie: ['History'], Horror: [], Musik: ['Music'], Mystery: [],
    Romantik: ['Romance', 'Romanze', 'Liebesfilm'], 'Science-Fiction': ['Sci-Fi', 'Science Fiction', 'Sci-Fi & Fantasy'], Thriller: [], Krieg: ['War', 'Kriegsfilm', 'War & Politics', 'Krieg & Politik'], Western: [], Kinder: ['Kids', 'Children'], Reality: [], Anime: [], Sport: ['Sports']};
  const genreRaw = name => [name, ...(GENRES[name] || [])];
  /** Server genres [{Name, Id}] as [{name, ids}]: each once, unknown ones only if nothing else is left. */
  function genres(list) {
    const low = s => s.toLowerCase(), out = Object.keys(GENRES).map(name => { const raw = genreRaw(name).map(low); return {name, ids: list.filter(g => raw.includes(low(g.Name))).map(g => g.Id)}; }).filter(g => g.ids.length);
    return out.length ? out.sort((a, b) => a.name.localeCompare(b.name, 'de')) : list.map(g => ({name: g.Name, ids: [g.Id]}));
  }
  /** The same for the names of one title, in the title's order. */
  function genreNames(names) {
    const known = names.flatMap(n => Object.keys(GENRES).filter(g => genreRaw(g).some(r => r.toLowerCase() === n.toLowerCase())));
    return [...new Set(known.length ? known : names)];
  }

  /** How well a name fits what was typed: 3 the same, 2 begins with it, 1 a word begins with it, 0 else. Case, accents and a leading article do not count. */
  function nameRank(name, query) {
    const bare = s => s.trim().replace(/^(the|der|die|das)\s+(?=\S)/i, ''), n = key(bare(name || '')), q = key(bare(query));
    return !q ? 0 : n === q ? 3 : n.startsWith(q) ? 2 : words(name).some((w, k, l) => l.slice(k).join('').startsWith(q)) ? 1 : 0;
  }
  const KIND = ['MusicArtist', 'Movie', 'Series', 'MusicAlbum', 'Audio', 'Playlist', 'Episode'];
  /** The one hit to show large, or null: its name is what was typed or begins with it. */
  function best(list, query) {
    let top = null, rank = 1;
    for (const i of list) { const r = nameRank(i.Name, query); if (r > rank || top && r === rank && KIND.indexOf(i.Type) < KIND.indexOf(top.Type)) { top = i; rank = r; } }
    return top;
  }

  function age(rating) {
    const r = String(rating || '').trim().toUpperCase(), known = {G: 0, 'TV-Y': 0, 'TV-G': 0, ALL: 0, U: 0, 'TV-Y7': 6, PG: 6, 'TV-PG': 6, 'PG-13': 12, 'TV-14': 16, R: 16, 'NC-17': 18, 'TV-MA': 18, X: 18, XXX: 18};
    if (r in known) return known[r];
    if (/OHNE.*ALTER/.test(r)) return 0;
    const m = r.match(/\d{1,2}/);
    return m ? [0, 6, 12, 16, 18].find(a => +m[0] <= a) ?? 18 : null;
  }
  /** May this title be shown? Music, people and lists always; a title without any rating never while a limit is set. */
  function allowed(max, i, series) {
    if (max >= 99 || !/^(Movie|Series|Episode|Season|Video|Trailer|MusicVideo|Program|Recording)$/.test(i.Type)) return true;
    const a = age(i.OfficialRating) ?? series ?? null;
    return a !== null && a <= max;
  }
  /** Does the alarm ring now? time 'HH:MM', days all/work/end; two minutes of grace, in case the computer was busy. */
  function alarm(time, days, now) {
    if (!/^\d\d:\d\d$/.test(time || '')) return false;
    const w = now.getDay(), late = now.getHours() * 60 + now.getMinutes() - time.slice(0, 2) * 60 - time.slice(3);
    return late >= 0 && late < 2 && (days === 'work' ? w > 0 && w < 6 : days === 'end' ? w === 0 || w === 6 : true);
  }
  const season = d => d.getMonth() === 11 || d.getMonth() === 0, year = d => d.getMonth() ? d.getFullYear() : d.getFullYear() - 1;
  /** Review of a year from play counts and the last date; counts are capped, because they cover all years. */
  function review(list, y) {
    const l = list.filter(i => new Date((i.UserData || {}).LastPlayedDate || 0).getFullYear() === y), n = i => Math.min(Math.max(1, i.UserData.PlayCount || 1), {Movie: 3, Episode: 2}[i.Type] || 200), min = i => (i.RunTimeTicks || 0) / 6e8 * n(i);
    const of = t => l.filter(i => i.Type === t), songs = of('Audio'), films = of('Movie'), eps = of('Episode'), sum = x => Math.round(x.reduce((a, i) => a + min(i), 0));
    const group = (x, id, name, item, count, unit) => { const m = new Map(); for (const i of x) { const k = name(i); if (!k) continue; const e = m.get(k) || {name: k, id: id(i), item: item(i), n: 0}; e.n += count(i); m.set(k, e); } return [...m.values()].sort((a, b) => b.n - a.n).slice(0, 5).map(e => ({...e, note: unit(Math.round(e.n))})); };
    const times = k => k === 1 ? '1-mal' : k + '-mal', artist = i => (i.ArtistItems || [])[0] || (i.AlbumArtists || [])[0] || {};
    const face = i => i.Type === 'Episode' ? {Id: i.SeriesId, Name: i.SeriesName, ImageTags: {Primary: i.SeriesPrimaryImageTag}} : i.Type === 'Audio' && i.AlbumId ? {Id: i.AlbumId, Name: i.Album, ImageTags: {Primary: i.AlbumPrimaryImageTag}} : i;
    const months = Array.from({length: 12}, () => new Map()), total = Array(12).fill(0);
    for (const i of l) { const m = new Date(i.UserData.LastPlayedDate).getMonth(), f = face(i), e = months[m].get(f.Id) || {item: f, min: 0}, t = Math.max(1, (i.RunTimeTicks || 0) / 6e8); e.min += t; total[m] += t; months[m].set(f.Id, e); }
    const dated = [...films, ...eps].filter(i => i.ProductionYear > 1900).sort((a, b) => a.ProductionYear - b.ProductionYear), old = dated[0], young = dated[dated.length - 1];
    return {months: months.map(m => ([...m.values()].sort((a, b) => b.min - a.min)[0] || {}).item), best: total.indexOf(Math.max(...total)), travel: old && young.ProductionYear - old.ProductionYear >= 10 ? [old, young].map(i => ({year: i.ProductionYear, item: face(i)})) : null,
      count: l.length, music: sum(songs), watch: sum(films) + sum(eps), songs: songs.length, films: films.length, episodes: eps.length,
      topSongs: group(songs, i => i.AlbumId, i => i.Name + (artistOf(i) && ' – ' + artistOf(i)), i => i, n, times), topArtists: group(songs, i => artist(i).Id, i => artist(i).Name, i => i, min, k => k + ' Minuten'),
      topSeries: group(eps, i => i.SeriesId, i => i.SeriesName, i => ({Id: i.SeriesId, ImageTags: {Primary: i.SeriesPrimaryImageTag}}), () => 1, k => k === 1 ? '1 Folge' : k + ' Folgen'), topFilms: group(films, i => i.Id, i => i.Name, i => i, n, times)};
  }

  /** Not watched for more than 90 days. Still going on: no date known, or the next episode itself only came in these 90 days (a new season after a long break). */
  const idle = ({date, item}, now) => { const old = d => now - Date.parse(d) > 90 * 864e5; return old(date) && (!item.DateCreated || old(item.DateCreated)); };
  /** With `now`: only what is going on, or (`left`) only what was left lying. */
  function merge(resume, next, played, limit, now, left = false) {
    const best = new Map();
    const add = (item, date, started) => {
      const k = item.SeriesId || item.Id, old = best.get(k);
      if (!old || date > old.date || date === old.date && started && !old.started) best.set(k, {item, date, started});
    };
    for (const i of resume) add(i, (i.UserData || {}).LastPlayedDate || '', true);
    for (const i of next) add(i, played[i.SeriesId] || '', false);
    return [...best.values()].filter(c => !now || idle(c, now) === left).sort((a, b) => a.date < b.date ? 1 : a.date > b.date ? -1 : 0).slice(0, limit).map(c => c.item);
  }

  /** The film after this one by release date, in the smallest collection that holds only films; null if a date is missing. sets: the contents of its collections. */
  function sequel(film, sets) {
    const l = sets.filter(s => s.some(i => i.Id === film.Id) && s.every(i => i.Type === 'Movie')).sort((a, b) => a.length - b.length)[0] || [], day = i => Date.parse(i.PremiereDate);
    if (l.some(i => isNaN(day(i)))) return null;
    const from = day(l.find(i => i.Id === film.Id) || {});
    return l.filter(i => day(i) > from).sort((a, b) => day(a) - day(b))[0] || null;
  }
  /** Episodes the server knows but does not have: aired, no extras, not the second half of a double episode, only in seasons of which something is there. */
  const gaps = (missing, eps, now) => missing.filter(m => m.ParentIndexNumber > 0 && m.IndexNumber != null && Date.parse(m.PremiereDate) < now && eps.some(e => e.ParentIndexNumber === m.ParentIndexNumber)
    && !eps.some(e => e.ParentIndexNumber === m.ParentIndexNumber && e.IndexNumber != null && e.IndexNumber <= m.IndexNumber && m.IndexNumber <= (e.IndexNumberEnd ?? e.IndexNumber)))
    .filter((m, k, l) => l.findIndex(x => x.ParentIndexNumber === m.ParentIndexNumber && x.IndexNumber === m.IndexNumber) === k); // listed twice by the server: shown once
  /** The episodes of one season with its gaps in their places. */
  function withGaps(list, holes) {
    const out = [...list], n = (list[0] || {}).ParentIndexNumber;
    for (const g of holes.filter(g => g.ParentIndexNumber === n).sort((a, b) => a.IndexNumber - b.IndexNumber)) { const k = out.findIndex(e => e.IndexNumber > g.IndexNumber); out.splice(k < 0 ? out.length : k, 0, g); }
    return out;
  }

  /** Random order; songs heard lately come after all others. */
  function shuffle(list, heard = [], rnd = Math.random) {
    const a = [...list];
    for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(rnd() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; }
    const age = new Map(heard.map((id, i) => [id, i])), known = a.filter(t => age.has(t.Id)).map(t => age.get(t.Id)).sort((x, y) => x - y), mid = known[known.length >> 1]; // heard: the latest first
    const rank = t => !age.has(t.Id) ? 0 : age.get(t.Id) >= mid && age.get(t.Id) > known[0] ? 1 : 2;
    return a.sort((x, y) => rank(x) - rank(y));
  }

  /** The address without the token: it travels in the header only. */
  /** ASS subtitles as WebVTT: text, line breaks and rough place; colours and effects are dropped, so the server does not have to burn them in. */
  function ass(text) {
    const lines = text.split(/\r?\n/), pick = k => +((lines.find(l => l.startsWith(k + ':')) || '').split(':')[1]) || 0, H = pick('PlayResY') || 288, W = pick('PlayResX') || 384;
    const top = new Set(), seen = new Set(), out = [], cell = (l, f) => { const p = l.slice(l.indexOf(':') + 1).split(','); return [...p.slice(0, f.length - 1), p.slice(f.length - 1).join(',')].map(x => x.trim()); };
    const sec = t => t.split(':').reduce((a, x) => a * 60 + +x, 0), stamp = s => new Date(Math.round(s * 1000)).toISOString().slice(11, 23);
    let f = [], sf = [];
    for (const l of lines) {
      if (l.startsWith('Format:')) { f = cell(l, Array(99)).filter(Boolean); if (f.includes('Alignment')) sf = f; }
      else if (l.startsWith('Style:') && sf.length) { const c = cell(l, sf); if (+c[sf.indexOf('Alignment')] >= 7) top.add(c[sf.indexOf('Name')]); }
      else if (l.startsWith('Dialogue:') && f.includes('Text')) {
        const c = cell(l, f), raw = c[f.indexOf('Text')], a = sec(c[f.indexOf('Start')]), b = sec(c[f.indexOf('End')]);
        if (/\\p[1-9]/.test(raw) || !(b > a)) continue; // a drawing
        const t = raw.replace(/\{[^}]*\}/g, '').replace(/\\N/g, '\n').replace(/\\[nh]/g, ' ').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').split('\n').map(x => x.trim()).filter(Boolean).join('\n');
        const at = raw.match(/\\(?:pos|move)\(\s*([\d.-]+)\s*,\s*([\d.-]+)/), an = raw.match(/\\an(\d)/), pc = (x, n) => Math.round(Math.min(90, Math.max(5, x / n * 100)));
        const head = `${stamp(a)} --> ${stamp(b)}` + (at ? ` line:${pc(at[2], H)}% position:${pc(at[1], W)}%` : (an ? +an[1] >= 7 : top.has(c[f.indexOf('Style')])) ? ' line:5%' : '');
        if (t && !seen.has(head + t)) { seen.add(head + t); out.push([a, head + '\n' + t]); } // layers of the same text
      }
    }
    return 'WEBVTT\n\n' + out.sort((x, y) => x[0] - y[0]).map(x => x[1]).join('\n\n') + '\n';
  }
  const noKey = u => u.replace(/([?&])(api_?key|token)=[^&]*/gi, '$1').replace(/\?&+/, '?').replace(/&&+/g, '&').replace(/[?&]$/, '');

  /** Master playlist -> {codecs, url}; media playlist -> {init, segs: [{url, start, end}], duration}. */
  function m3u8(text, base) {
    const lines = text.split(/\r?\n/), abs = u => noKey(new URL(u, base).href), segs = [];
    let codecs = '', url = '', init = '', t = 0, d = 0;
    for (const l of lines) {
      if (l.startsWith('#EXT-X-STREAM-INF')) codecs = codecs || (l.match(/CODECS="([^"]*)"/) || [])[1] || '';
      else if (l.startsWith('#EXT-X-MAP')) init = abs(l.match(/URI="([^"]*)"/)[1]);
      else if (l.startsWith('#EXTINF:')) d = parseFloat(l.slice(8));
      else if (l && l[0] !== '#') { if (d) { segs.push({url: abs(l), start: t, end: t += d}); d = 0; } else url = url || abs(l); }
    }
    return {codecs, url, init, segs, duration: t};
  }

  const time = s => { s = Math.max(0, Math.floor(s || 0)); const h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, z = String(s % 60).padStart(2, '0'); return h ? `${h}:${String(m).padStart(2, '0')}:${z}` : `${m}:${z}`; };

  /** What the user typed -> server address, or '' when it is none. */
  function server(s) {
    s = (s || '').trim();
    if (!s) return '';
    try { const u = new URL(/^https?:\/\//i.test(s) ? s : 'http://' + s); return (u.origin + u.pathname).replace(/\/(web\/?.*)?$/, ''); } catch { return ''; }
  }
  const CODES = {de: 'deu ger', en: 'eng', ja: 'jpn', fr: 'fra fre', es: 'spa', it: 'ita', tr: 'tur', ar: 'ara'};
  const speaks = (s, lang) => { const l = String(s.Language || '').toLowerCase().split('-')[0]; return l === lang || (CODES[lang] || '').split(' ').includes(l); };
  /** Audio and subtitle track for the settings; '' keeps what the server chose. */
  function tracks(streams, want, audio, sub) {
    const of = type => streams.filter(s => s.Type === type), best = l => l.find(s => s.IsDefault) || l[0];
    const a = want.audio && best(of('Audio').filter(s => speaks(s, want.audio)));
    if (a) audio = a.Index;
    if (!want.subs) return {audio, sub};
    if (want.subs === 'off') return {audio, sub: -1};
    const heard = of('Audio').find(s => s.Index === audio) || {}, forced = want.subs === 'forced';
    let l = of('Subtitle').filter(s => !!s.IsForced === forced);
    if (want.subLang) l = l.filter(s => speaks(s, want.subLang));
    else if (forced) l = l.filter(s => s.Language === heard.Language);
    return {audio, sub: l.length ? best(l).Index : -1};
  }

  /** Arrow keys: index of the box next to `a` in a direction, -1 = none. Sideways stays in the row; up and down take the nearest row, there the closest box. */
  function near(a, boxes, key) {
    const side = key === 'ArrowLeft' || key === 'ArrowRight', back = key === 'ArrowLeft' || key === 'ArrowUp', [s, e, t, b] = side ? ['left', 'right', 'top', 'bottom'] : ['top', 'bottom', 'left', 'right'];
    const l = boxes.map((r, i) => ({i, r, gap: back ? a[s] - r[e] : r[s] - a[e], off: Math.abs((r[t] + r[b]) - (a[t] + a[b]))})).filter(x => x.gap > -4 && (!side || Math.min(a[b], x.r[b]) - Math.max(a[t], x.r[t]) > 2));
    if (!l.length) return -1;
    const first = l.reduce((x, y) => y.gap < x.gap ? y : x);
    return side ? first.i : l.filter(x => x.r.top < first.r.bottom && x.r.bottom > first.r.top).reduce((x, y) => y.off < x.off ? y : x).i;
  }

  /** Remembered scenes (seconds, in order); within 5 s of a mark the same click takes it away again. */
  // songs of the playlist store that the music library does not have already
  const extra = (have, more) => { const k = i => ((i.Name || '') + '|' + ((i.Artists || [])[0] || i.AlbumArtist || '')).toLowerCase(), seen = new Set(have.filter(i => i.Type === 'Audio').map(k)); return more.filter(i => !seen.has(k(i)) && seen.add(k(i))); };
  // without repeats of the chapter before (same name or same second); k = place in the server's list, its pictures need it
  const chapters = l => (l || []).reduce((o, c, k) => { const p = o.at(-1), s = x => Math.floor(x.StartPositionTicks / 1e7), n = c.Name || 'Kapitel ' + (k + 1);
    if (!p || p.Name !== n && s(p) !== s(c)) o.push({...c, Name: n, k}); return o; }, []);
  const scene = (l, t) => { const rest = (l || []).filter(x => Math.abs(x - t) >= 5); return rest.length < (l || []).length ? rest : [...rest, Math.round(t)].sort((a, b) => a - b); };
  /** Subtitle for "Was hat er gesagt?": full text in the spoken language, else German. */
  function echo(streams, audio) {
    const heard = streams.find(s => s.Type === 'Audio' && s.Index === audio) || {}, l = streams.filter(s => s.Type === 'Subtitle' && s.DeliveryMethod === 'External' && !s.IsForced && !/sign|song|forc|erzwungen/i.test((s.Title || '') + (s.DisplayTitle || '')));
    return l.find(s => heard.Language && s.Language === heard.Language) || l.find(s => speaks(s, 'de')) || null;
  }
  /** "Zuletzt passiert": the episode before was seen two weeks ago or longer. */
  /** The server is away: pause before asking again (n = questions so far), -1 after about ten minutes. As on Android. */
  const waitMs = n => n < 4 ? 2000 * 2 ** n : n < 24 ? 30000 : -1;
  /** A song "ended" well before its known length: the connection dropped. */
  const earlyEnd = (at, length) => length > 15 && length - at > 5;
  const recapDue = (e, now) => { const u = (e || {}).UserData || {}; return !!(u.Played && e.Overview && now - Date.parse(u.LastPlayedDate) >= 14 * 864e5); };

  // ---- music
  /** Loudness: volume 0.05..1 from Jellyfin's gain in dB; loud songs get quieter, quiet ones stay (AudioLogic.gainFactor). mode: '' off, 'track', 'album' */
  function gain(t, mode) {
    const a = t.NormalizationGain, b = t.AlbumNormalizationGain, db = mode === 'album' ? b ?? a : a ?? b;
    return mode && db != null && isFinite(db) ? Math.max(.05, Math.min(1, 10 ** (db / 20))) : 1;
  }
  /** Moves an entry of the queue; the playing one stays the playing one. */
  function move(list, pos, from, to) {
    const l = [...list], now = l[pos], [x] = l.splice(from, 1);
    l.splice(to, 0, x);
    return {list: l, pos: from === pos ? to : pos + (from < pos && to >= pos ? -1 : from > pos && to <= pos ? 1 : 0)};
  }
  /** Splits a line at its word times; every character lands in exactly one part. */
  /** Gemini's answers (by number in `uniq`) for every line; a few missing ones stay as sung, null when more than a fifth is missing. */
  // the first good answer: the next try starts when one fails or after `wait` ms without an answer, the earlier ones keep running; an error with `end` stops it
  const first = (tries, wait) => new Promise((ok, no) => {
    let next = 0, open = 0, timer;
    const go = last => {
      clearTimeout(timer);
      if (next >= tries.length) return open || no(last);
      open++;
      tries[next++]().then(v => { clearTimeout(timer); next = tries.length; ok(v); }, e => { open--; if (e.end) { next = tries.length; no(e); } else go(e); });
      if (next < tries.length) timer = setTimeout(go, wait);
    };
    go();
  });

  const fill = (lines, uniq, got) => {
    const m = new Map(got.filter(x => x && uniq[x.n] !== undefined && String(x.t || '').trim()).map(x => [uniq[x.n], String(x.t)]));
    return m.size * 5 < uniq.length * 4 ? null : lines.map(l => m.get(l) ?? l);
  };
  /** How much of a word is sung at this moment, 0 to 1. */
  const sung = (at, start, end) => at <= start ? 0 : at >= end ? 1 : (at - start) / (end - start);
  /** Many files start a line a moment before the last word above is over: that line stays, at most to the new line's first word, 1.5 s or the line after. */
  function hold(lines, ticks) {
    const start = lines.map(l => l.at);
    for (let i = 1; i < lines.length; i++) {
      const last = lines[i - 1].cues.at(-1), first = lines[i].cues[0];
      if (start[i] == null || !last || !last.End) continue;
      lines[i].at = Math.max(start[i], Math.min(last.End / ticks, start[i] + 1.5, first && first.Start != null ? first.Start / ticks : 1 / 0, start[i + 1] ?? 1 / 0));
    }
    return lines;
  }
  function cues(text, list) {
    const c = list.filter(x => x.Start != null && x.Position < text.length).sort((a, b) => a.Position - b.Position);
    return c.map((x, i) => ({text: text.slice(i ? x.Position : 0, i + 1 < c.length ? c[i + 1].Position : text.length), start: x.Start, end: x.End ?? (c[i + 1] || x).Start}));
  }
  // Klang-Reise (JourneyLogic.java): Jellyfin knows no tempo, so the energy of a song is guessed from its genres and year
  const LOW = /ambient|klass|classic|piano|new age|chill|lounge|folk|acoustic|akust|soundtrack|score|singer|jazz|blues|instrumental/, MID = /pop|soul|funk|disco|reggae|indie|r&b|country|schlager|latin|world|ska/, HIGH = /rock|hip|rap|dance|electro|house|techno|punk|metal|edm|trance|drum|hard/;
  const MOODS = {Ruhig: [.2, /ambient|klass|classic|piano|chill|lounge|folk|acoustic|akust|new age|jazz|instrumental|soundtrack/], Fokus: [.3, /ambient|klass|classic|instrumental|electro|jazz|piano|soundtrack|post|chill|lo-?fi/], 'Gute Laune': [.65, /pop|funk|disco|reggae|soul|dance|latin|schlager|ska|country/],
    Party: [.85, /dance|hip|rap|pop|electro|house|disco|techno|r&b|latin/], Melancholie: [.3, /blues|folk|indie|singer|soul|alternative|acoustic|akust|klass|piano|goth/], Workout: [.9, /rock|metal|hip|rap|dance|electro|punk|house|techno|drum/]};
  function energy(genres, year) {
    const g = genres.toLowerCase(), l = [[LOW, .2], [MID, .55], [HIGH, .85]].filter(x => x[0].test(g)).map(x => x[1]);
    return Math.max(0, Math.min(1, (l.length ? l.reduce((a, b) => a + b) / l.length : .5) + (year > 0 && year < 1970 ? -.08 : year >= 2010 ? .04 : 0)));
  }
  /** Songs for a mood, about `minutes` long, as a rising and falling arc of energy; no artist twice in a row if it can be avoided. */
  function journey(pool, mood, peak, minutes, rnd = Math.random) {
    const seen = new Set(), all = pool.map(t => { const min = (t.RunTimeTicks || 0) / 6e8, g = (t.Genres || []).join(' '), e = energy(g, t.ProductionYear || 0); return {t, min, e, by: (t.Artists || [])[0] || t.AlbumArtist || '', score: (MOODS[mood][1].test(g.toLowerCase()) ? .6 : 0) + 1 - 1.5 * Math.abs(e - peak) + .25 * rnd()}; })
      .filter(c => c.min >= .5 && c.min <= 15 && !seen.has(c.t.Id) && seen.add(c.t.Id)).sort((a, b) => b.score - a.score);
    const pick = [], per = {}, cap = Math.max(2, Math.floor(minutes / 12));
    let sum = 0;
    for (const pass of [0, 1]) for (const c of all) { if (sum >= minutes) break; if (pick.includes(c) || !pass && (per[c.by] || 0) >= cap) continue; per[c.by] = (per[c.by] || 0) + 1; pick.push(c); sum += c.min; }
    const out = [], left = [...pick];
    while (left.length) {
      const f = pick.length < 2 ? 1 : out.length / (pick.length - 1), want = Math.max(0, Math.min(1, peak - .2 * (1 - Math.min(1, f / .6)) - .1 * Math.max(0, (f - .8) / .2))), last = out[out.length - 1];
      const cost = c => Math.abs(c.e - want) + (last ? .5 * Math.abs(c.e - last.e) + (c.by === last.by ? 10 : 0) : 0);
      out.push(...left.splice(left.indexOf(left.reduce((a, b) => cost(b) < cost(a) ? b : a)), 1));
    }
    const clash = l => l.filter((c, i) => i && c.by === l[i - 1].by).length;
    for (let i = 1; i < out.length; i++) if (out[i].by === out[i - 1].by) { // two of one artist left at the end: find a place where the second fits
      const n = clash(out), rest = out.filter((_, k) => k !== i), k = [...rest, 0].findIndex((_, k) => clash([...rest.slice(0, k), out[i], ...rest.slice(k)]) < n);
      if (k >= 0) out.splice(0, out.length, ...rest.slice(0, k), out[i], ...rest.slice(k));
    }
    return out.map(c => c.t);
  }

  // ---- server administration (AdminLogic.java)
  /** Jellyfin date (UTC, up to 7 decimals) -> ms, NaN when there is none; `day` shows it as "17.12., 14:05". */
  const ago = iso => iso && !iso.startsWith('0001') ? Date.parse(iso.slice(0, 19) + 'Z') : NaN;
  const day = iso => { const t = ago(iso); return isNaN(t) ? 'nie' : new Date(t).toLocaleString('de-DE', {day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit'}); };
  /** "key|label|type|extra" per line, "#Title" = heading. extra: i/d "min..max" ("?" = may be empty), p/m "value=Name;value=Name". */
  function fields(spec) {
    return spec.split('\n').map(l => {
      if (l[0] === '#') return {type: 'h', label: l.slice(1)};
      const [key, label, type, x = ''] = l.split('|'), f = {key, label, type};
      if (/[id]/.test(type)) { const m = x.match(/^(-?\d+)\.\.(\d+)(\??)$/); Object.assign(f, {min: m[1], max: m[2], nullable: !!m[3]}); } else f.options = x ? x.split(';').map(o => { const k = o.indexOf('='); return [o.slice(0, k), o.slice(k + 1)]; }) : [];
      return f;
    });
  }
  /** Fields of one title (AdminLogic.itemSpec). */
  const itemSpec = type => type === 'Audio' ? '#\nName|Titel|s\nartistText|Künstler, mit ; getrennt|s\nalbumArtistText|Album-Künstler, mit ; getrennt|s\nAlbum|Album|s\nParentIndexNumber|CD|i|0..999?\nIndexNumber|Nummer|i|0..9999?\nProductionYear|Jahr|i|1000..2200?\nGenres|Genres, mit Komma getrennt|l\nLockData|Vor Überschreiben schützen|b'
    : '#\nName|Titel|s\nOriginalTitle|Originaltitel|s\nOverview|Beschreibung|s\n'
    + (type === 'Episode' ? 'ParentIndexNumber|Staffel|i|0..9999?\nIndexNumber|Folge|i|0..99999?\n' : type === 'Season' ? 'IndexNumber|Staffel|i|0..9999?\n' : '')
    + 'ProductionYear|Jahr|i|1800..2200?\nCommunityRating|Bewertung (0 bis 10)|d|0..10?\nOfficialRating|Altersfreigabe|s\n'
    + (type === 'Series' ? 'Status|Status|p|=Unbekannt;Continuing=Läuft noch;Ended=Beendet\n' : '') + 'Genres|Genres, mit Komma getrennt|l\nTags|Schlagwörter, mit Komma getrennt|l\nLockData|Vor Überschreiben schützen|b';
  /** "Titel (2010)" or "tt1375666" -> the server's search terms. */
  function identity(text) {
    const t = text.trim(), m = t.match(/^(.+?)\s*\((\d{4})\)$/);
    return /^tt\d{5,10}$/.test(t) ? {ProviderIds: {Imdb: t}} : m ? {Name: m[1], Year: +m[2]} : {Name: t};
  }
  /** Value of a form control -> value for the server; `was` is what the server had. */
  function value(f, raw, was) {
    if (f.type === 'i' || f.type === 'd') return raw === '' ? null : +raw;
    if (f.type === 'l') return raw.split(',').map(x => x.trim()).filter(Boolean);
    if (f.type === 's') return raw.trim() || (was == null ? null : '');
    if (f.type === 'p') return raw === '' ? (typeof was === 'string' ? '' : null) : typeof was === 'number' || f.key === 'MaxParentalRating' ? +raw : raw;
    return raw;
  }
  const newer = (have, cand) => { const n = s => String(s || '').split('.').map(x => parseInt(x) || 0), a = n(have), b = n(cand); for (let i = 0; i < Math.max(a.length, b.length); i++) if ((a[i] || 0) !== (b[i] || 0)) return (b[i] || 0) > (a[i] || 0); return false; };
  const validPath = p => /^(\/|[a-z]:[\\/]|\\\\)/i.test(p) && !/[\x00-\x1f]/.test(p) && !p.split(/[\\/]/).includes('..');
  /** Folder above ("/a/b" -> "/a", "/a" -> "/"), null at the top. */
  function parent(p) {
    const t = p.replace(/(.)[\\/]+$/, '$1'), k = Math.max(t.lastIndexOf('/'), t.lastIndexOf('\\'));
    return t === '/' || k < 0 || /^[a-z]:[\\/]?$/i.test(t) ? null : k === 0 ? '/' : /^[a-z]:$/i.test(t.slice(0, k)) ? t.slice(0, k + 1) : t.slice(0, k);
  }
  /** Hides tokens, api keys and passwords in a log. */
  const redact = s => s.replace(/(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])|((?:api_?key|token|password|pw)"?\s*[=:]\s*"?)[^\s",&;]+/gi, (_, k) => k ? k + '***' : '********');
  const ip = s => { s = (s || '').replace(/^::ffff:/, ''); return /^[^:]+:\d+$/.test(s) ? s.split(':')[0] : s; };
  const DAYS = {Sunday: 'So', Monday: 'Mo', Tuesday: 'Di', Wednesday: 'Mi', Thursday: 'Do', Friday: 'Fr', Saturday: 'Sa'}, MIN = 6e8; // ticks
  function trigger(t) {
    const m = Math.floor((t.TimeOfDayTicks || 0) / MIN), at = String(Math.floor(m / 60)).padStart(2, '0') + ':' + String(m % 60).padStart(2, '0'), iv = Math.floor((t.IntervalTicks || 0) / MIN);
    return {DailyTrigger: 'Täglich um ' + at, WeeklyTrigger: `Wöchentlich ${DAYS[t.DayOfWeek] || '?'} ${at}`, StartupTrigger: 'Beim Start', IntervalTrigger: iv && iv % 60 === 0 ? `Alle ${iv / 60} Std.` : `Alle ${iv} Min.`}[t.Type] || t.Type;
  }
  /** Next run of a task in ms, 0 when unknown. `last` = end of the run before. */
  function nextRun(triggers, now, last) {
    const l = triggers.map(t => {
      if (t.Type === 'IntervalTrigger') return last + t.IntervalTicks / 1e4;
      if (!/^(Daily|Weekly)Trigger$/.test(t.Type)) return NaN;
      for (let i = 0; i < 8; i++) { const d = new Date(now); d.setDate(d.getDate() + i); d.setHours(0, Math.floor((t.TimeOfDayTicks || 0) / MIN), 0, 0); if (d > now && (t.Type === 'DailyTrigger' || Object.keys(DAYS)[d.getDay()] === t.DayOfWeek)) return +d; }
      return NaN;
    }).filter(x => x > 0);
    return l.length ? Math.min(...l) : 0;
  }
  const WHY = {ContainerNotSupported: 'Container', VideoCodecNotSupported: 'Video-Codec', AudioCodecNotSupported: 'Audio-Codec', SubtitleCodecNotSupported: 'Untertitel', ContainerBitrateExceedsLimit: 'Bitrate', VideoBitrateNotSupported: 'Bitrate', AudioBitrateNotSupported: 'Bitrate', VideoProfileNotSupported: 'Video-Profil', VideoLevelNotSupported: 'Video-Profil', AudioChannelsNotSupported: 'Audio-Kanäle', DirectPlayError: 'Wiedergabefehler'};
  function transcode(t) {
    if (!t || !t.VideoCodec && !t.AudioCodec) return '';
    const c = (direct, codec) => direct ? 'direkt' : (codec || '?').toUpperCase(), r = [].concat(t.TranscodeReasons || []).map(x => WHY[x] || x), hw = t.HardwareAccelerationType;
    return `Transcodierung: Video ${c(t.IsVideoDirect, t.VideoCodec)} · Audio ${c(t.IsAudioDirect, t.AudioCodec)}` + (t.Bitrate ? ` · ${(t.Bitrate / 1e6).toFixed(1).replace('.', ',')} Mbit/s` : '') + (hw && hw !== 'none' ? ' · ' + hw.toUpperCase() : '') + (r.length ? '\nGrund: ' + r.join(', ') : '');
  }
  const activity = (f, e) => { const t = e.Type || ''; return f === 'Fehler' ? /^(Error|Critical|Fatal|Warning)$/.test(e.Severity) || /Failed|Locked/.test(t) : f === 'Anmeldungen' ? /^(Authentication|Session)|Locked/.test(t) : f === 'Wiedergabe' ? t.includes('Playback') : true; };
  const FREE = ' AND (collection:etree OR (collection:netlabels AND licenseurl:*creativecommons*)) AND NOT collection:stream_only AND NOT access-restricted-item:true';
  const freePlain = s => String(s || '').toLowerCase().replace(/['’`]/g, '').replace(/[^\p{L}\p{N}]+/gu, ' ').trim(); // also keeps operators out
  /** What is asked for at the Internet Archive: only released concerts and Creative Commons albums. */
  const freeQuery = q => `(${freePlain(q)})` + FREE;
  /** Song names are often missing in the archive's index: the first or last words may be the artist. */
  function freeArtist(q) {
    const w = freePlain(q).split(' '), l = [];
    for (let n = Math.min(3, w.length - 1); n > 0; n--) for (const from of [0, w.length - n]) l.push(`creator:"${w.slice(from, from + n).join(' ')}"^${n * n * 10}`);
    return l.length ? `(${l.join(' OR ')})` + FREE : '';
  }
  /** Is this the song that was typed? What the artist does not explain has to stand in the title. */
  function freeHit(q, artist, title) {
    const a = freePlain(artist).split(' '), t = freePlain(title).split(' '), rest = freePlain(q).split(' ').filter(w => !a.includes(w));
    return rest.length > 0 && rest.every(w => t.includes(w));
  }
  /** Song name; without one the file name, freed of artist and number. */
  function freeTitle(f, artist) {
    if (f.title) return f.title;
    let s = f.name.split('/').pop().replace(/\.[^.]*$/, '').replace(/_/g, ' ').replace(/ +/g, ' ').trim();
    if (artist && s.toLowerCase().startsWith(artist.toLowerCase() + ' - ')) s = s.slice(artist.length + 3);
    return s.replace(/^\d{1,3}( - |\. ?| )/, '').trim() || s;
  }
  /** The songs of an item in its best format, in order; the same choice as tracks() in freemusic.py. */
  function freeTracks(files) {
    for (const e of ['flac', 'wav', 'aif aiff', 'm4a', 'opus', 'ogg', 'mp3', 'aac', 'wma']) {
      const l = files.filter(f => e.split(' ').includes(f.name.split('.').pop().toLowerCase())), small = l.filter(f => !/^(24|64kbps)/i.test(f.format || ''));
      if (l.length) return (small.length ? small : l).sort((x, y) => x.name < y.name ? -1 : 1);
    }
    return [];
  }
  /** Best format in the archive's list, '' without music. */
  const freeKind = f => (['FLAC', 'WAV', 'AIFF', 'lossless', 'M4A', 'Opus', 'OGG', 'MP3', 'AAC', 'WMA'].find(k => f.toLowerCase().includes(k.toLowerCase())) || '').replace('lossless', 'M4A');
  /** Name of an item's own big front picture (derivatives are wave forms), or undefined. */
  const freeArt = m => (((m || {}).files || []).filter(f => /\.(jpe?g|png)$/i.test(f.name) && f.source === 'original' && !/thumb|spectrogram/i.test(f.name) && +f.size > 0 && +f.size < 1e7)
    .sort((a, b) => /cover|front|folder/i.test(b.name) - /cover|front|folder/i.test(a.name) || b.size - a.size)[0] || {}).name;
  // ------------------------------------------------------------------ what Jellyfin sends over the socket (like RemoteMsg.java): everything unknown or odd is null, ids must be GUIDs, never an address
  const guid = s => typeof s === 'string' && /^([0-9a-f]{32}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i.test(s) ? s.replace(/-/g, '').toLowerCase() : '';
  const whole = v => typeof v === 'number' && Number.isFinite(v) || typeof v === 'string' && /^\s*-?\d+\s*$/.test(v) ? Math.trunc(+v) : NaN;
  /** "Automatisch laden" of one series. `eps` in order: {id, played, size}; keeps the next `n` unwatched after the last watched one.
      `have`: id -> {auto, size} of what is stored or on its way; `no`: thrown out by hand; `room`: bytes left. Only what came by itself is ever dropped. */
  function smartPlan(eps, n, have, no, room) {
    const drop = eps.filter(e => e.played && (have.get(e.id) || {}).auto).map(e => e.id), get = [];
    for (const id of drop) room += have.get(id).size || 0;
    for (const e of eps.slice(eps.findLastIndex(e => e.played) + 1).slice(0, n)) {
      if (have.has(e.id) || no.includes(e.id)) continue;
      if (e.size > room) break;
      room -= e.size; get.push(e.id);
    }
    return {get, drop};
  }

  /** Two fingers on a touchpad, known only by its wheel events. Takes the gesture so far (or null) and an event {x, y, t, notch: a step of a mouse wheel}, returns the gesture:
      `axis` once the direction is clear, `sum` the way on it without the run-out (`coast`), `n` 1 for the first event of a new one. A mouse never gets an axis. */
  function pad(g, {x, y, t, notch}) {
    const v = Math.max(Math.abs(x), Math.abs(y));
    if (!g || t - g.t > 120 || g.coast && v > g.v * 2.5 + 4) g = {n: 0, x: 0, y: 0, v: 0, fall: 0, axis: '', sum: 0, touch: false, coast: false}; // faster again: the fingers are back
    g.n++; g.t = t; g.touch = g.touch || !notch;
    g.fall = v < g.v ? g.fall + 1 : v > g.v ? 0 : g.fall; g.v = v;
    if (g.fall > 4) g.coast = true; // slower and slower: the fingers are off
    if (g.coast || !g.touch) return g;
    g.x += x; g.y += y;
    const a = Math.abs(g.x), b = Math.abs(g.y);
    if (!g.axis && a + b >= 12) g.axis = a > 2 * b ? 'x' : b > 2 * a ? 'y' : '';
    if (g.axis) g.sum = g[g.axis];
    return g;
  }
  const PULL = 200; // this far sideways goes a page back or on

  /** A step of a spring that comes to rest without swinging back: how far it still is and how fast it goes, `dt` seconds later. */
  const spring = (far, speed, dt, k = 11) => { const a = speed + k * far, e = Math.exp(-k * dt); return [(far + a * dt) * e, (speed - k * a * dt) * e]; };

  // ------------------------------------------------------------------ watching together (Jellyfin's SyncPlay). Rules for all devices: Bauauftrag, "Gemeinsam schauen"
  const when = s => { const t = typeof s === 'string' ? Date.parse(s) : NaN; return t > 0 ? t : 0; };
  /** A message about a group; null if it is something else. Times in ms of the server's clock, places in seconds. */
  function together(json) {
    let m;
    try { m = JSON.parse(json); } catch { return null; }
    const d = m && m.Data; if (!d || typeof d !== 'object') return null;
    const id = guid(d.GroupId), sec = v => Math.max(0, whole(v) || 0) / 1e7;
    if (m.MessageType === 'SyncPlayCommand')
      return ['Unpause', 'Pause', 'Stop', 'Seek'].includes(d.Command) ? {type: 'Command', id, name: d.Command, entry: guid(d.PlaylistItemId), when: when(d.When), at: sec(d.PositionTicks), sent: when(d.EmittedAt)} : null;
    if (m.MessageType !== 'SyncPlayGroupUpdate' || typeof d.Type !== 'string') return null;
    const x = d.Data && typeof d.Data === 'object' ? d.Data : {}, r = {type: d.Type, id};
    if (typeof d.Data === 'string') return {...r, who: d.Data};
    if (d.Type === 'GroupJoined') return {...r, state: x.State, people: (Array.isArray(x.Participants) ? x.Participants : []).map(String)};
    if (d.Type === 'StateUpdate') return {...r, state: x.State, reason: x.Reason};
    if (d.Type === 'PlayQueue') { const e = (Array.isArray(x.Playlist) ? x.Playlist : [])[whole(x.PlayingItemIndex)] || {}; return {...r, item: guid(e.ItemId), entry: guid(e.PlaylistItemId), at: sec(x.StartPositionTicks)}; }
    return r;
  }
  /** Server clock minus ours, and the way there. From samples [sent, received there, answered there, back here]: the quickest one tells it best. */
  function serverClock(samples) {
    const way = s => s[3] - s[0] - (s[2] - s[1]), s = samples.reduce((a, b) => !a || way(b) < way(a) ? b : a, null);
    return s ? {offset: (s[1] - s[0] + s[2] - s[3]) / 2, ping: Math.max(0, way(s) / 2)} : {offset: 0, ping: 0};
  }
  /** A command at `now` (server clock): how long to wait and where the film is then. One that comes late starts further on. */
  const due = (c, now) => ({wait: c.name === 'Seek' ? 0 : Math.max(0, c.when - now), at: c.at + (c.name === 'Unpause' ? Math.max(0, now - c.when) / 1000 : 0)});
  /** `behind` seconds: nothing, a slightly different speed (at most 8 %, nobody hears it), or a jump. `fixing`: already on it, then until it fits. */
  function drift(behind, fixing) {
    const a = Math.abs(behind);
    return a > 2 ? {jump: true, rate: behind > 0 ? 1.08 : .92} : {jump: false, rate: a < (fixing ? .03 : .1) ? 1 : 1 + Math.max(-.08, Math.min(.08, behind / 4))};
  }

  function command(json) {
    let m;
    try { m = JSON.parse(json); } catch { return null; }
    if (!m || typeof m !== 'object') return null;
    const d = m.Data && typeof m.Data === 'object' && !Array.isArray(m.Data) ? m.Data : {};
    if (m.MessageType === 'Play') {
      const how = d.PlayCommand || 'PlayNow', ids = (Array.isArray(d.ItemIds) ? d.ItemIds : []).map(guid).filter(Boolean).slice(0, 200), ticks = whole(d.StartPositionTicks), at = whole(d.StartIndex);
      if (!['PlayNow', 'PlayNext', 'PlayLast'].includes(how) || !ids.length) return null;
      return {kind: 'play', how, ids, ticks: ticks > 0 ? ticks : 0, index: at > 0 && at < ids.length ? at : 0};
    }
    if (m.MessageType === 'Playstate') {
      const name = d.Command;
      if (name === 'Seek') { const ticks = whole(d.SeekPositionTicks); return ticks >= 0 ? {kind: 'state', name, ticks} : null; }
      return ['Stop', 'Pause', 'Unpause', 'PlayPause', 'NextTrack', 'PreviousTrack', 'Rewind', 'FastForward'].includes(name) ? {kind: 'state', name} : null;
    }
    if (m.MessageType !== 'GeneralCommand') return null;
    const a = d.Arguments && typeof d.Arguments === 'object' ? d.Arguments : {};
    if (['VolumeUp', 'VolumeDown', 'Mute', 'Unmute', 'ToggleMute'].includes(d.Name)) return {kind: 'volume', name: d.Name};
    if (d.Name === 'SetVolume') { const value = whole(a.Volume); return value >= 0 && value <= 100 ? {kind: 'volume', name: d.Name, value} : null; }
    if (d.Name === 'SetAudioStreamIndex' || d.Name === 'SetSubtitleStreamIndex') { const index = whole(a.Index), sub = d.Name === 'SetSubtitleStreamIndex'; return index >= (sub ? -1 : 0) && index <= 1000 ? {kind: sub ? 'sub' : 'audio', index} : null; }
    if (d.Name === 'DisplayContent') { const id = guid(a.ItemId); return id ? {kind: 'show', id} : null; }
    return null;
  }

  /** Mute, Unmute, ToggleMute: the new state; null for the other volume commands. */
  const muted = (name, now) => name === 'ToggleMute' ? !now : name === 'Mute' ? true : name === 'Unmute' ? false : null;
  /** A stored film has picture subtitles burned in (or lacks them): changing from or to such a track needs the server. */
  /** The subtitles really seen: the server says in its address which track it draws into the picture; one of pictures that it does not draw is not there. */
  function seenSub(src, wanted) {
    const q = new URLSearchParams((src.TranscodingUrl || '').split('?')[1]), s = src.MediaStreams.find(s => s.Type === 'Subtitle' && s.Index === wanted);
    if (/^encode$/i.test(q.get('SubtitleMethod')) && +q.get('SubtitleStreamIndex') >= 0) return +q.get('SubtitleStreamIndex');
    return s && s.DeliveryMethod !== 'Encode' ? wanted : -1;
  }
  function needsServer(streams, stored, wanted) {
    if (wanted == null || wanted === stored) return false;
    return [stored, wanted].some(i => streams.some(s => s.Index === i && s.Type === 'Subtitle' && s.DeliveryMethod !== 'External'));
  }

  // ------------------------------------------------------------------ podcasts (like PodcastLogic.java): a small tolerant reader, feeds are often not well formed
  /** Only web addresses that do not name this machine or the home network. (Names that resolve there are refused by the shell for feeds.)
   *  shortcut: pictures and sound are loaded by the page itself, a public name that resolves to an internal address gets a plain GET there (no sign-in, nothing read back). */
  function webUrl(u) {
    try {
      const x = new URL(u), host = x.hostname.replace(/\.$/, '');
      if (!/^https?:$/.test(x.protocol) || !host.includes('.') || /\.(local|localhost|lan|home|internal|arpa)$/i.test(host) || host[0] === '[') return '';
      const n = /^(\d+)\.(\d+)\.\d+\.\d+$/.exec(host), [a, b] = n ? [+n[1], +n[2]] : [];
      return n && (a === 0 || a === 10 || a === 127 || a >= 224 || a === 169 && b === 254 || a === 172 && b >= 16 && b < 32 || a === 192 && b === 168 || a === 100 && b >= 64 && b < 128) ? '' : x.href;
    } catch { return ''; }
  }
  const entity = s => s.replace(/&(#x[0-9a-f]+|#\d+|lt|gt|quot|apos|nbsp|amp);/gi, (all, e) => e[0] === '#' ? String.fromCodePoint(Math.min(0x10FFFF, parseInt(e.slice(e[1] === 'x' || e[1] === 'X' ? 2 : 1), e[1] === 'x' || e[1] === 'X' ? 16 : 10))) : {lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ', amp: '&'}[e.toLowerCase()]);
  const tag = (s, name) => { const m = new RegExp(`<${name}(?:\\s[^>]*)?>([\\s\\S]*?)</${name}>`).exec(s), v = m ? m[1].trim() : ''; return v.startsWith('<![CDATA[') ? v.slice(9).replace(/\]\]>[\s\S]*$/, '').trim() : entity(v); };
  const attr = (s, name) => { const m = new RegExp(`\\b${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)')`, 'i').exec(s); return m ? entity(m[1] ?? m[2]) : ''; };
  const seconds = s => { const t = String(s || '').trim().split(':').reduce((a, p) => a * 60 + (p.trim() === '' ? NaN : +p), 0); return t > 0 ? Math.floor(t) : 0; };
  function feed(xml) {
    const parts = String(xml || '').split(/<item(?=[\s>/])/), head = parts.shift() || '';
    const image = attr((/<itunes:image[^>]*>/i.exec(head) || [''])[0], 'href') || tag((/<image[\s>][\s\S]*?<\/image>/.exec(head) || [''])[0], 'url');
    const episodes = parts.slice(0, 150).map(p => {
      const it = p.split('</item>')[0], url = webUrl(attr((/<enclosure\b[^>]*>/i.exec(it) || [''])[0], 'url'));
      return {key: tag(it, 'guid') || url, title: tag(it, 'title'), url, date: Date.parse(tag(it, 'pubDate')) || 0, sec: seconds(tag(it, 'itunes:duration')),
        desc: entity((tag(it, 'description') || tag(it, 'itunes:summary')).replace(/<[^>]*>/g, ' ')).replace(/\s+/g, ' ').trim()};
    }).filter(e => e.url && e.title);
    return {title: tag(head, 'title'), image: webUrl(image), episodes: episodes.sort((a, b) => b.date - a.date)};
  }
  /** Where to go on, in seconds: from the start when heard or nearly over; 5 s are repeated. */
  const resumeAt = (pos, dur, played) => played || !(pos >= 10) || dur > pos && dur - pos < 30 ? 0 : pos - 5;
  const finished = (pos, dur) => dur > 0 && pos <= dur && dur - pos < 30;

  /** Visualizer (AudioLogic.Spectrum): levels 0..1 in even musical steps, 45 Hz to 14 kHz, from decibels per FFT line; [levels, new peak]. */
  const bands = (db, rate, n, peak) => {
    const span = 14000 / 45, at = f => 45 * span ** f * db.length * 2 / rate, oct = Math.log2(span);
    const out = Array.from({length: n}, (_, b) => {
      const lo = at(b / n), hi = at((b + 1) / n); let v = -200;
      if (hi - lo < 1) { const m = (lo + hi) / 2, k = Math.floor(m); v = db[k] + (db[k + 1] - db[k]) * (m - k); } else for (let k = Math.ceil(lo); k <= hi && k < db.length; k++) v = Math.max(v, db[k]);
      return (Number.isFinite(v) ? v : -200) + 4 * oct * b / n; // music falls by about 4 dB per octave
    });
    const top = Math.max(-50, ...out, peak - .03);
    return [out.map(v => Math.max(0, (v - top + 36) / 36) ** 1.4), top];
  };
  /** Hue and saturation (%) of a colour for the visualizer; a grey cover stays grey. */
  const hue = (r, g, b) => {
    const x = Math.max(r, g, b), d = x - Math.min(r, g, b);
    if (!d) return [0, 0];
    const t = x === r ? (g - b) / d : x === g ? 2 + (b - r) / d : 4 + (r - g) / d, s = d / x;
    return [Math.round((t * 60 + 360) % 360), s < .08 ? Math.round(s * 100) : Math.max(45, Math.round(s * 100))];
  };
  /** That colour for a lamp, full instead of muddy, as #rrggbb. */
  const lamp = (r, g, b) => {
    const [t, s] = hue(r, g, b), f = n => { const k = (n + t / 30) % 12; return Math.round(255 * (.5 - s / 200 * Math.max(-1, Math.min(k - 3, 9 - k, 1)))).toString(16).padStart(2, '0'); };
    return '#' + f(0) + f(8) + f(4);
  };
  // ------------------------------------------------------------------ DJ, mixes, automatic playlists (TasteLogic.java)
  /** The server's genres as a person knows them: "Pop; Rock" counts for both, spellings are one, broken tags are left out. */
  const genreGroups = list => {
    const m = new Map();
    for (const g of list) {
      const raw = g.Name || '';
      if (/[\p{C}\uFFFD]/u.test(raw)) continue;
      for (const part of raw.split(/[;,]/).map(x => x.trim()).filter(Boolean)) {
        const k = part.toLowerCase(), e = m.get(k) || {name: part, ids: [], raw: []};
        if (part !== k) e.name = part;
        if (!e.raw.includes(raw)) { e.raw.push(raw); e.ids.push(g.Id); }
        m.set(k, e);
      }
    }
    return [...m.values()].map(e => ({...e, name: e.name[0].toUpperCase() + e.name.slice(1)})).sort((a, b) => a.name.localeCompare(b.name, 'de'));
  };
  /** One song once, also when two libraries have it (SearchIndex.Net.songKey). */
  const once = list => { const seen = new Set(); return list.filter(i => { const k = ((i.Name || '') + '|' + ((i.Artists || [])[0] || i.AlbumArtist || '')).toLowerCase(); return !seen.has(k) && seen.add(k); }); };
  // the history: {id: [skip, skipDay, plays per time of day x4, last day]}, the one touched last comes last
  const MAX_SONGS = 4000;
  const skipOf = (h, id, day) => { const x = h[id]; return !x || x[0] <= 0 ? 0 : x[0] * .5 ** (Math.max(0, day - x[1]) / 30); };
  /** A song left the player: `skipped` = pushed away within 30 s, else heard for a while (forgives half). */
  function noted(h, id, skipped, day, part) {
    const s = skipOf(h, id, day), x = h[id] || [0, 0, 0, 0, 0, 0, 0];
    delete h[id];
    if (!skipped) x[2 + part]++;
    x[0] = Math.round((skipped ? s + 1 : s / 2) * 100) / 100; x[1] = x[6] = day;
    h[id] = x;
    const ids = Object.keys(h);
    ids.slice(0, Math.max(0, ids.length - MAX_SONGS)).forEach(i => { delete h[i]; });
    return h;
  }
  /** The songs heard most at this time of day; ties: the one heard last first. */
  const most = (h, part, n) => Object.keys(h).filter(i => h[i][2 + part] > 0).reverse().sort((a, b) => h[b][2 + part] - h[a][2 + part]).slice(0, n);
  const rare = skip => skip <= 1.2 ? 1 : Math.max(.15, 1.2 / skip);
  /** Shuffle: whether an often skipped song goes behind the others today (the same answer all day). */
  function holdBack(id, skip, day) {
    let x = 0;
    for (const c of id + ':' + day) x = Math.imul(x, 31) + c.charCodeAt(0) | 0;
    x ^= x >>> 16; x = Math.imul(x, 0x45d9f3b); x ^= x >>> 16;
    return (x % 1000 + 1000) % 1000 >= rare(skip) * 1000;
  }
  const dayPart = hour => hour >= 5 && hour < 11 ? 0 : hour >= 11 && hour < 17 ? 1 : hour >= 17 && hour < 22 ? 2 : 3;
  const greeting = part => ['Guten Morgen', 'Hallo', 'Guten Abend', 'Noch wach'][part];
  /** Week number that changes on Monday (local day 0 = Thursday 1.1.1970). */
  const week = day => Math.floor((day + 3) / 7);
  const artistOf = i => (i.Artists || [])[0] || i.AlbumArtist || '';
  /** How much artists and genres show up among liked songs, 0..1. */
  function affinity(liked) {
    const a = new Map(), g = new Map(), add = (m, k) => m.set(k, (m.get(k) || 0) + 1);
    for (const i of liked) { add(a, artistOf(i)); (i.Genres || []).forEach(x => add(g, x)); }
    for (const m of [a, g]) { const top = Math.max(...m.values()); for (const [k, v] of m) m.set(k, v / top); }
    return {a, g};
  }
  const tasteOf = (aff, i) => 2 * (aff.a.get(artistOf(i)) || 0) + Math.max(0, ...(i.Genres || []).map(x => aff.g.get(x) || 0));
  /** n songs by weighted chance, at most perArtist of one artist while others are left, not two of one artist in a row when that can be helped. */
  function pick(list, weight, n, perArtist, rnd = Math.random) {
    const l = [...new Map(once(list).map(i => [i.Id, i])).values()].map(i => [Math.log(1 - rnd()) / Math.max(1e-6, weight(i)), i]).sort((x, y) => y[0] - x[0]).map(x => x[1]);
    const out = [], over = [], per = new Map();
    for (const i of l) {
      if (out.length >= n) break;
      const c = (per.get(artistOf(i)) || 0) + 1;
      per.set(artistOf(i), c); (c <= perArtist ? out : over).push(i);
    }
    out.push(...over.slice(0, Math.max(0, n - out.length)));
    const mixed = [];
    let before = null;
    while (out.length) {
      let k = 0;
      while (k < out.length - 1 && artistOf(out[k]) === before) k++;
      const [i] = out.splice(k, 1);
      before = artistOf(i); mixed.push(i);
    }
    return mixed;
  }

  const songKey = i => ((i.Name || '') + '|' + artistOf(i)).toLowerCase();
  /** "Passt dazu": up to n songs of `pool` that are not in `list` but share an artist or genre with it, or are by one of `kin` (similar artists).
   *  At most two per artist, even when that leaves fewer than n; nothing that is skipped often. `skip`: id -> how often lately. */
  function fitting(list, pool, kin, skip, n = 10, rnd = Math.random) {
    const aff = affinity(list), ids = new Set(list.map(i => i.Id)), names = new Set(list.map(songKey)), near = new Set(kin), per = new Map();
    const fit = i => tasteOf(aff, i) + (near.has(artistOf(i)) ? 1.5 : 0);
    const l = pool.filter(i => !ids.has(i.Id) && !names.has(songKey(i)) && rare(skip(i.Id)) === 1 && fit(i) > 0);
    return pick(l, i => (.05 + fit(i)) ** 2, l.length, 2, rnd).filter(i => { const c = (per.get(artistOf(i)) || 0) + 1; per.set(artistOf(i), c); return c <= 2; }).slice(0, n);
  }

  /** How badly b follows a (measurements of /api/takt): about 1 per 6 % of tempo, .5 per step on the circle of fifths. Half and double tempo go together, but the same tempo is better. */
  function jump(a, b) {
    const r = Math.abs(Math.log2(b.bpm / a.bpm)), half = Math.abs(r - 1) < r, key = k => k && /^(\d+)([AB])$/.exec(k.camelot || ''), x = key(a.tonart), y = key(b.tonart);
    const steps = Math.abs((x || [])[1] - (y || [])[1]);
    return 12 * (half ? Math.abs(r - 1) : r) + (half ? .5 : 0) + (x && y ? .5 * (Math.min(steps, 12 - steps) + (x[2] !== y[2])) : 1.5);
  }
  /** "Fließend": from the first song on always the one that follows best; songs without a tempo go to the end in their old order (the first measured one leads then).
   *  `takt`: id -> measurement. null when more than half are not measured. */
  function flowing(list, takt) {
    const has = i => (takt.get(i.Id) || {}).bpm > 0, left = list.filter(has), out = left.splice(0, 1);
    if (!out.length || (left.length + 1) * 2 < list.length) return null;
    while (left.length) {
      const from = takt.get(out[out.length - 1].Id);
      let best = 0, least = Infinity;
      left.forEach((i, k) => { const c = jump(from, takt.get(i.Id)); if (c < least) { least = c; best = k; } });
      out.push(...left.splice(best, 1));
    }
    return [...out, ...list.filter(i => !has(i))];
  }

  /** The n artists with the most plays. */
  function topArtists(list, n) {
    const m = new Map();
    for (const i of list) if (artistOf(i)) m.set(artistOf(i), (m.get(artistOf(i)) || 0) + ((i.UserData || {}).PlayCount || 0));
    return [...m].sort((a, b) => b[1] - a[1]).slice(0, n).map(x => x[0]);
  }
  /** Deezer's artist of exactly this name (case and accents aside). Several of that name: only one with ten times the fans of the next, else none. */
  function sameArtist(name, hits) {
    const k = fold(name), l = hits.filter(a => k && fold(a.name) === k).sort((a, b) => b.nb_fan - a.nb_fan);
    return l.length && (l.length === 1 || l[0].nb_fan >= 10 * l[1].nb_fan) ? l[0] : null;
  }
  /** Number of the week that begins on Friday, when new music comes out (local day 0 = Thursday 1.1.1970). */
  const friday = day => Math.floor((day - 1) / 7);
  const isoDay = day => new Date(day * 864e5).toISOString().slice(0, 10);
  /** One artist's albums, EPs and singles of the last 60 days, the three newest (radio shows come out weekly). Deezer sorts by kind first, not by date. */
  const releases = (artist, list, day) => list.filter(r => /^(album|ep|single)$/.test(r.record_type) && r.release_date > isoDay(day - 60) && r.release_date <= isoDay(day))
    .sort((a, b) => b.release_date.localeCompare(a.release_date)).slice(0, 3).map(r => ({id: r.id, name: r.title, artist, date: r.release_date, kind: r.record_type, pic: r.cover_medium}));
  const plainTitle = s => fold(String(s || '').replace(/[([](feat|ft)\b[^)\]]*[)\]]/gi, ''));
  /** The album of the own library that holds this release (`own`: albums and songs), or ''. */
  function ownAlbum(r, own) {
    const l = own.filter(i => plainTitle(r.name) && plainTitle(i.Name) === plainTitle(r.name) && [...(i.Artists || []), i.AlbumArtist, ...(i.AlbumArtists || []).map(a => a.Name)].some(a => a && fold(a) === fold(r.artist)));
    return (l.find(i => i.Type === 'MusicAlbum') || {}).Id || (r.kind === 'album' ? '' : (l.find(i => i.AlbumId) || {}).AlbumId) || '';
  }

  const years = (from, to) => Array.from({length: Math.max(0, Math.min(30, to - from + 1))}, (_, k) => from + k).join(',');

  /** An automatic playlist's rule as a server query. */
  function ruleQuery(r) {
    const filters = [r.favorite && 'IsFavorite', r.old && 'IsPlayed'].filter(Boolean).join(',');
    return (r.genre ? 'genres=' + encodeURIComponent(r.genre) + '&' : '') + (r.decade ? 'years=' + years(r.decade, r.decade + 9) + '&' : '') + (filters ? 'filters=' + filters + '&' : '') +
      (r.old ? 'sortBy=DatePlayed&sortOrder=Ascending' : 'sortBy=Random') + '&limit=' + r.count;
  }
  const ruleText = r => [r.genre, r.decade && r.decade + 'er', r.favorite && 'Favoriten', r.old && 'Lange nicht gehört', r.count + ' Titel'].filter(Boolean).join(' · ');

  // ------------------------------------------------------------------ film advisor, questions, translated subtitles (AiLogic.java)
  const ALIASES = [['lustig|witzig|zum lachen|komisch', 'komödie', 'comedy'], ['spannend|nervenkitzel', 'thriller'], ['gruselig|gruslig|unheimlich|grusel', 'horror'], ['romantisch|romanze|liebesfilm', 'liebesfilm', 'romance', 'romanze'],
    ['zeichentrick|animiert|anime', 'animation', 'anime'], ['traurig|zum weinen|bewegend', 'drama'], ['doku', 'dokumentarfilm', 'documentary', 'doku'], ['krimi', 'krimi', 'crime'], ['sci-fi|scifi|weltraum', 'science fiction', 'sci-fi'],
    ['action', 'action', 'action & adventure'], ['abenteuer', 'abenteuer', 'adventure'], ['kinder|familie', 'familie', 'family', 'kids']];
  const wholeWord = (s, alternatives) => new RegExp(`(^|[^\\p{L}])(${alternatives})(?![\\p{L}])`, 'u').test(s);
  /** The advisor without a key: genre names, "unter N Minuten", "90er", "ab 2010", "ungesehen", film / Serie. */
  function filmWish(text, genres) {
    const w = {genres: [], words: [], minMin: 0, maxMin: 0, yearFrom: 0, yearTo: 0, type: 0, unseen: false}, s = String(text || '').toLowerCase();
    for (const g of genres) if (wholeWord(s, g.toLowerCase().replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) w.genres.push(g);
    for (const [asked, ...is] of ALIASES) if (new RegExp(`(^|[^\\p{L}])(${asked})`, 'u').test(s)) for (const g of genres) if (is.includes(g.toLowerCase()) && !w.genres.includes(g)) w.genres.push(g);
    for (const m of s.matchAll(/(unter|weniger als|höchstens|maximal|max\.?|bis( zu)?|über|mindestens|mehr als|länger als)\s*(\d{1,3}|einer|eineinhalb|anderthalb|zwei)\s*(minuten|min(?![a-z])|stunden?|std(?![a-z])|h(?![a-z]))/g)) {
      const n = m[3], v = n === 'einer' ? 1 : n === 'zwei' ? 2 : /^\d+$/.test(n) ? +n : 1.5, min = Math.round(m[4].startsWith('min') ? v : v * 60);
      if (/^(über|mindestens|mehr als|länger als)$/.test(m[1])) w.minMin = min; else w.maxMin = min;
    }
    let m = /(^|[^\d\p{L}])(19|20)?(\d0)er/u.exec(s);
    if (m) { w.yearFrom = (m[2] ? +m[2] * 100 : +m[3] >= 30 ? 1900 : 2000) + +m[3]; w.yearTo = w.yearFrom + 9; }
    m = /(^|[^\p{L}])(ab|seit|nach|vor)\s+((19|20)\d\d)(?!\d)/u.exec(s);
    if (m) { const y = +m[3]; if (m[2] === 'vor') w.yearTo = y - 1; else w.yearFrom = m[2] === 'nach' ? y + 1 : y; }
    w.unseen = s.includes('ungesehen') || /(nicht|nie)(?![a-z]).{0,20}(gesehen|geschaut)|noch nicht kenn/.test(s);
    const series = wholeWord(s, 'serie|serien'), film = wholeWord(s, 'film|filme');
    w.type = series === film ? 0 : film ? 1 : 2;
    return w;
  }
  const constrained = w => !!(w.genres.length || w.words.length || w.minMin || w.maxMin || w.yearFrom || w.yearTo || w.type || w.unseen);
  const inGenres = (w, list) => list.filter(g => w.genres.some(x => x.toLowerCase() === g.toLowerCase())).length;
  /** Whether a title satisfies the wish. A series' length is one episode, so a length limit alone means films. */
  function fits(w, i) {
    const series = i.Type === 'Series', minutes = Math.floor((i.RunTimeTicks || 0) / 6e8), year = i.ProductionYear || 0;
    if (w.type === 1 && series || w.type === 2 && !series) return false;
    if ((w.maxMin || w.minMin) && (series && w.type !== 2 || minutes <= 0 || w.maxMin && minutes > w.maxMin || minutes < w.minMin)) return false;
    if ((w.yearFrom || w.yearTo) && (!year || year < w.yearFrom || w.yearTo && year > w.yearTo)) return false;
    if (w.unseen && (i.UserData || {}).Played) return false;
    return !w.genres.length || inGenres(w, i.Genres || []) > 0;
  }
  const filmScore = (w, i) => { const s = `${i.Name} ${i.Overview || ''}`.toLowerCase(); return w.words.filter(k => k.length > 2 && s.includes(k.toLowerCase())).length * 2 + inGenres(w, i.Genres || []); };
  /** Gemini's picks: only numbers that are candidates, each once, at most `max`. */
  const picks = (got, count, max) => { const seen = new Set(); return (Array.isArray(got) ? got : []).filter(x => x && Number.isInteger(x.n) && x.n >= 0 && x.n < count && !seen.has(x.n) && seen.add(x.n)).slice(0, max); };

  /** WebVTT as [{start, end, text}] in seconds, without tags. */
  function vtt(text) {
    const sec = t => t.split(':').reduce((a, x) => a * 60 + parseFloat(x.replace(',', '.')), 0), out = [];
    for (const block of String(text).replace(/\r/g, '').split(/\n\n+/)) {
      const lines = block.split('\n'), k = lines.findIndex(l => l.includes('-->'));
      if (k < 0) continue;
      const [a, b] = lines[k].split('-->'), t = lines.slice(k + 1).join('\n').replace(/<[^>]*>/g, '').trim();
      if (t) out.push({start: sec(a.trim()), end: sec(b.trim().split(/\s+/)[0]), text: t});
    }
    return out.sort((x, y) => x.start - y.start);
  }
  /** The lines that started until `pos`, the newest up to `max` characters, oldest first. Nothing after `pos`. */
  function upTo(cues, pos, max) {
    const out = [];
    let chars = 0;
    for (let i = cues.length - 1; i >= 0; i--) {
      if (cues[i].start > pos) continue;
      if ((chars += cues[i].text.length + 1) > max) break;
      out.unshift(cues[i].text);
    }
    return out;
  }
  /** The next block still to translate: the one playing at `pos` first, then those after it, then the earlier ones; -1 = all done. */
  function nextBlock(cues, done, pos, size) {
    let at = 0;
    while (at < cues.length - 1 && cues[at].end < pos) at++;
    for (let i = 0; i < done.length; i++) { const b = (Math.floor(at / size) + i) % done.length; if (!done[b]) return b; }
    return -1;
  }
  /** The answers [{n, t}] in line order; null unless every line 0..count-1 came exactly once with text. */
  function answers(count, got) {
    if (!Array.isArray(got) || got.length !== count) return null;
    const out = new Array(count);
    for (const x of got) {
      if (!x || !Number.isInteger(x.n) || x.n < 0 || x.n >= count || out[x.n] !== undefined || typeof x.t !== 'string' || !x.t.trim()) return null;
      out[x.n] = x.t.trim();
    }
    return out;
  }
  const german = lang => /^(ger|deu|de)([-_].*)?$/i.test(lang || '');
  /** The subtitle track to translate from (English preferred); null = there is German already, or no text track. */
  function sourceSub(streams) {
    let best = null;
    for (const s of streams.filter(x => x.Type === 'Subtitle')) {
      if (!s.IsForced && german(s.Language)) return null;
      if (s.IsForced || s.DeliveryMethod !== 'External') continue;
      if (!best || /^en/i.test(s.Language || '') && !/^en/i.test(best.Language || '')) best = s;
    }
    return best;
  }

  // ---- the server's own service (server/appapi.py)
  /** Its address: the typed one, else port 8095 on Jellyfin's machine, with https /firefree behind the same reverse proxy (the service only speaks http). Without a scheme it keeps Jellyfin's, so https only becomes http when typed. */
  function apiBase(server, own) {
    try {
      const u = new URL(server);
      if (!own || !own.trim()) return u.protocol === 'https:' ? u.origin + '/firefree' : `${u.protocol}//${u.hostname}:8095`;
      const t = own.trim(), o = new URL(t.includes('://') ? t : u.protocol + '//' + t);
      return /^https?:$/.test(o.protocol) && !o.username ? o.origin + o.pathname.replace(/\/+$/, '') : '';
    } catch { return ''; }
  }
  // "Zuhause" (GET /api/zuhause)
  /** The settings of two devices as one: for each key the later choice wins, a choice from before the exchange (no time) gives way. `theirs`: {key: "time|json"}.
      Gives what to take over, the times, and what to send (null: nothing). Values of a kind this app does not know are left alone. */
  function synced(set, at, theirs, kinds, now) {
    const take = {}, when = {}, send = {}, kind = v => Array.isArray(v) ? 'list' : typeof v;
    for (const k of Object.keys(kinds)) {
      let far = null;
      try { const [, t, v] = theirs[k].match(/^(\d+)\|(.*)$/s); far = {t: +t, v: JSON.parse(v)}; } catch { /* nothing there */ }
      if (far && (kind(far.v) !== kind(kinds[k]) || far.t > now + 864e5)) far = null;
      const mine = (at || {})[k] || 0;
      if (far && far.t > mine) { take[k] = far.v; when[k] = far.t; }
      else if (k in (set || {}) && (!far || mine > far.t)) { when[k] = mine || now; send[k] = when[k] + '|' + JSON.stringify(set[k]); }
    }
    return {take, when, send: Object.keys(send).length ? send : null};
  }
  /** Artists as typed; the names themselves may hold commas. */
  const names = s => s.split(';').map(x => x.trim()).filter(Boolean).map(Name => ({Name}));
  /** [letter, place of its first title] of a list sorted by name; everything before A is „#“. */
  function letters(list) {
    const m = new Map();
    list.forEach((i, k) => { const c = (i.SortName || i.Name || '').normalize('NFD').charAt(0).toUpperCase(), l = /[A-Z]/.test(c) ? c : '#'; if (!m.has(l)) m.set(l, k); });
    return [...m];
  }
  /** The server's part of the filters of a film list; `f`: {jahr, ton, nur} from the address. The age is checked here, the server knows only exact ratings. */
  function listFilter(fresh, f) {
    const l = [fresh && 'IsUnplayed', f.nur === 'angefangen' && 'IsResumable'].filter(Boolean), y = +f.jahr;
    return (l.length ? '&filters=' + l : '') + (f.nur === '4k' ? '&is4K=true' : '') + (y ? '&years=' + Array.from({length: 10}, (_, k) => y + k) : '') + (f.ton ? '&audioLanguages=' + encodeURIComponent(f.ton) : '');
  }
  /** The albums of others an artist can be heard on, from the artist's songs: the server's own answer to that has gaps. */
  function guestAlbums(songs, own) {
    const mine = new Set(own.map(a => a.Id));
    return [...new Map(songs.filter(t => t.AlbumId && !mine.has(t.AlbumId)).map(t => [t.AlbumId, {Id: t.AlbumId, Type: 'MusicAlbum', Name: t.Album, AlbumArtist: t.AlbumArtist, AlbumId: t.AlbumId, AlbumPrimaryImageTag: t.AlbumPrimaryImageTag, UserData: {}}])).values()];
  }
  const short = n => String(Math.round(n * 10) / 10).replace('.', ',');
  /** Open, unlocked or running: stands white and at the top. */
  function homeLoud(d) {
    const z = d.zustand || '';
    if (!d.erreichbar) return false;
    if (d.art === 'rollladen') return !!d.heikel && (d.position == null ? /^(offen|öffnet)$/i.test(z) : d.position > 0);
    if (d.art === 'schloss') return /^(entriegelt|offen|klemmt|unlocked|open|jammed)/i.test(z);
    return d.art === 'schalter' ? !!d.an : d.art === 'sensor' && !!d.an && !/^(an|bewegung|jemand da|anwesend|läuft)$/i.test(z);
  }
  /** What a click does; '' = nothing to switch. */
  function homePress(d) {
    const can = a => d.aktionen.includes(a), shut = d.position == null ? !/^(offen|öffnet)$/i.test(d.zustand || '') : +d.position === 0;
    if (can('umschalten') || can('an') && can('aus')) return can('an') && can('aus') ? d.an ? 'aus' : 'an' : 'umschalten';
    return shut && can('auf') ? 'auf' : ['zu', 'auf', 'abschliessen', 'gutenacht'].find(can) || '';
  }
  /** Has something to turn. What needs a question can only be opened and closed. */
  const homeTurns = d => !d.heikel && (d.aktionen.includes('helligkeit') || d.aktionen.includes('farbe') || d.aktionen.includes('soll') && d.soll != null || d.aktionen.includes('position') && d.position != null);
  /** The parts of the page. Devices stand by room as the service sends them, without a room last; what is open comes first in the house. `known`: ids as they stand already, nothing changes its place. */
  function home(list, known, bell) {
    const rooms = [...new Set(list.map(d => d.raum).filter(Boolean))], at = new Map(known.map((id, k) => [id, k])), by = d => d.raum ? rooms.indexOf(d.raum) : 9999;
    const rank = d => d.art === 'lampe' || d.art === 'heizung' ? by(d) : !d.erreichbar ? 3 : homeLoud(d) ? 0 : homePress(d) ? 1 : 2;
    const l = [...list].sort((a, b) => (at.get(a.id) ?? 99999) - (at.get(b.id) ?? 99999) || rank(a) - rank(b)), ring = d => d.art === 'klingel' || d.klasse === 'doorbell';
    return {pills: l.filter(d => d.art === 'nacht'), lamps: l.filter(d => d.art === 'lampe'), heats: l.filter(d => d.art === 'heizung'), rest: l.filter(d => !/^(nacht|lampe|heizung)$/.test(d.art) && !(ring(d) && (bell || !d.zustand)))};
  }
  /** The device as it will be: shown at once. */
  function homeDone(d, aktion, wert) {
    const both = {auf: 100, zu: 0}[aktion];
    return {an: {an: true, zustand: 'an'}, aus: {an: false, zustand: 'aus'}, umschalten: {an: !d.an, zustand: d.an ? 'aus' : 'an'}, helligkeit: {an: true, helligkeit: wert}, farbe: {an: true, farbe: wert}, soll: {soll: wert}, position: {position: wert}}[aktion]
      || (both == null ? {} : {zustand: both ? 'öffnet' : 'schließt', ...(d.position != null && {position: both})});
  }
  /** [action, value] for one step up (1) or down (-1), `percent` wide; null = nothing (more) to change. */
  function homeStep(d, dir, percent) {
    const can = a => d.aktionen.includes(a), to = (a, from, by, lo, hi) => { const v = Math.max(lo, Math.min(hi, Math.round((from + by) * 10) / 10)); return v === from ? null : [a, v]; };
    if (can('helligkeit')) return !d.an && dir < 0 ? null : to('helligkeit', d.an ? d.helligkeit ?? 50 : 0, dir * percent, 1, 100);
    if (can('soll') && d.soll != null) return to('soll', +d.soll, dir * (d.schritt > 0 ? d.schritt : .5) * Math.max(1, Math.floor(percent / 10)), d.soll_min ?? 5, d.soll_max ?? 30);
    return can('position') && d.position != null ? to('position', +d.position, dir * percent, 0, 100) : null;
  }
  /** Where on the dial (0 to 1) a pointer is, from its middle; null = not on the ring, or in the gap below. Once held it may wander. */
  function dialPart(x, y, rad, held) {
    const r = Math.hypot(x, y), a = (Math.atan2(y, x) * 180 / Math.PI - 135 + 720) % 360;
    if (held ? r < rad * .3 : r < rad - 34 || r > rad + 30) return null;
    return a <= 270 ? a / 270 : !held ? null : a < 315 ? 1 : 0;
  }
  /** What that place means for this device; null = it stands there already. */
  function homeTurn(d, part) {
    const can = a => d.aktionen.includes(a), lo = d.soll_min ?? 5, hi = d.soll_max ?? 30, s = d.schritt > 0 ? d.schritt : .5;
    if (d.art === 'heizung') { const v = Math.round(Math.max(lo, Math.min(hi, Math.round((lo + part * (hi - lo)) / s) * s)) * 10) / 10; return can('soll') && hi > lo && v !== d.soll ? ['soll', v] : null; }
    if (can('position')) { const v = Math.round(part * 20) * 5; return v === d.position ? null : ['position', v]; }
    const v = Math.max(1, Math.round(part * 100));
    return can('helligkeit') && !(d.an && v === d.helligkeit) ? ['helligkeit', v] : null;
  }
  const rgb = c => [1, 3, 5].map(k => parseInt(c.slice(k, k + 2), 16));
  /** Lamps report their colour back a little differently. */
  const sameColor = (a, b) => /^#[0-9a-f]{6}$/i.test(a || '') && rgb(a).reduce((s, x, k) => s + Math.abs(x - rgb(b)[k]), 0) < 48;
  function homeSign(d) {
    const n = d.name.toLowerCase(), u = d.einheit || '', k = d.klasse || '';
    if (!d.erreichbar) return 'warnung';
    if (d.art === 'schloss' || d.art === 'alarm') return d.art === 'alarm' ? 'schild' : 'schloss';
    if (d.art === 'klingel' || k === 'doorbell' || n.includes('klingel')) return 'klingel';
    if (/^(garage_door|garage|gate)$/.test(k) || /^(rollladen|schalter)$/.test(d.art) && d.heikel) return 'garage';
    if (d.art === 'rollladen' || d.art === 'schalter') return d.art === 'schalter' ? 'stecker' : 'rollladen';
    if (/^(window|door|opening)$/.test(k) || /fenster|tür/.test(n)) return 'fenster';
    if (/^(humidity|moisture)$/.test(k) || n.includes('feucht')) return 'tropfen';
    return u.startsWith('°') ? 'thermometer' : /^(k?Wh?|V|A)$/.test(u) ? 'blitz' : 'punkt';
  }
  /** What a device says about itself, in the same words as on the television. */
  function houseState(d) {
    const own = (d.zustand || '').replace(/^./, c => c.toUpperCase()), has = v => v != null && v !== '' && isFinite(v);
    if (!d.erreichbar) return 'Nicht erreichbar';
    if (d.art === 'lampe' && d.an && has(d.helligkeit)) return short(d.helligkeit) + ' %';
    if (d.art === 'heizung' && has(d.ist)) return [own, 'jetzt ' + short(d.ist) + ' °C'].filter(Boolean).join(' · ');
    if (d.art === 'rollladen' && has(d.position)) return +d.position === 0 ? 'Zu' : +d.position === 100 ? 'Offen' : short(d.position) + ' % offen';
    return has(d.wert) ? [short(d.wert), d.einheit].filter(Boolean).join(' ') : own;
  }
  /** Keeps the karaoke track with the song: a big gap is jumped, a small one caught up by speed. */
  const follow = (main, other) => { const d = main - other; return Math.abs(d) > .25 ? {seek: main, rate: 1} : {seek: null, rate: Math.abs(d) < .012 ? 1 : 1 + Math.max(-.04, Math.min(.04, d * .5))}; };
  const karaokeLabel = st => ({wartet: 'Karaoke: wartet', 'läuft': 'Karaoke: rechnet', fertig: 'Karaoke'})[(st || {}).status] || 'Karaoke';
  const monthShift = (month, by) => { const [y, m] = month.split('-').map(Number), d = new Date(Date.UTC(y, m - 1 + by, 1)); return d.toISOString().slice(0, 7); };
  /** Who plays: actors and guests of the episode first, then of the show; each once. */
  const actors = (...lists) => { const seen = new Set(); return lists.flatMap(l => l || []).filter(p => /^(Actor|GuestStar)$/.test(p.Type) && !seen.has(p.Id) && seen.add(p.Id)).slice(0, 30); };

  // ---- deleting from the reports, which are up to an hour old
  /** Is the fresh item still the one that was clicked? */
  const sameTitle = (x, type, i) => !!i && i.Id === x.id && i.Type === type && (i.Name || '') === x.name && (!x.jahr || i.ProductionYear === x.jahr);
  const files = i => [i.Path, ...(i.MediaSources || []).map(m => m.Path)].filter(Boolean).map(p => p.replace(/\\/g, '/').toLowerCase());
  /** The copies that stay when `target` goes: other entries with their own file. None: it must not be deleted. */
  const otherCopies = (target, others) => { const mine = files(target); return !mine.length ? [] : others.filter(o => o && o.Id !== target.Id && o.LocationType !== 'Virtual' && files(o).length && !files(o).some(f => mine.includes(f))); };
  /** The one answer of the server's own service that needs no sign-in (server/appapi.py). */
  const ourService = (status, body) => status === 401 && !!body && body.text === 'Anmeldung nötig';

  /** How many characters of a sentence are lit when `part` (0..1) of it is spoken: whole words. */
  const spoken = (s, part) => { if (part >= 1) return s.length; if (part <= 0) return 0; const i = s.indexOf(' ', Math.round(part * s.length)); return i < 0 ? s.length : i; };

  /** The loudest stretch of `step` samples (root mean square): what "loud" means for this recording. */
  const peak = (samples, step) => { let top = 0; for (let i = 0; i < samples.length; i += step) { let sum = 0, n = Math.min(step, samples.length - i); for (let k = 0; k < n; k++) sum += samples[i + k] ** 2; top = Math.max(top, Math.sqrt(sum / n)); } return top; };

  /**
   * The first good answer of `tries` (each gets an abort signal): the next one starts after `after` ms, or at once when all running ones
   * failed; the others are aborted. An error with `end` or status 403 ends it for all. When all fail: the last error, a 429 first.
   */
  const firstGood = (tries, after, signal) => new Promise((done, fail) => {
    const stops = [];
    let started = 0, failed = 0, timer, last, over = false;
    const finish = (f, v) => { if (over) return; over = true; clearTimeout(timer); if (signal) signal.removeEventListener('abort', gone); stops.forEach(c => c.abort()); f(v); };
    const gone = () => finish(fail, Error('stopped'));
    const next = () => {
      if (over || started >= tries.length) return;
      clearTimeout(timer);
      const c = new AbortController();
      stops.push(c);
      tries[started++](c.signal).then(v => finish(done, v), e => {
        if (over) return;
        if (e.end || e.status === 403) return finish(fail, e);
        if (!last || last.status !== 429) last = e;
        if (++failed === tries.length) finish(fail, last); else if (failed === started) next();
      });
      if (started < tries.length) timer = setTimeout(next, after);
    };
    if (signal && signal.aborted) return gone();
    if (signal) signal.addEventListener('abort', gone);
    next();
  });

  /** What to offer inside a skippable part: 'skip' (to its end), 'next' (the next episode) or null; `go` = do it unasked. `end`, `d`: seconds. */
  function partAction(type, mode, end, d, next) {
    if (mode === 'off') return null;
    const go = mode === 'auto';
    if (type === 'Intro' || type === 'Recap') return {do: 'skip', go};
    if (type !== 'Outro') return null;
    if (d - end > 10) return {do: 'skip', go}; // a scene after the credits
    return next ? {do: 'next', go} : null;
  }
  /** "22:41": when the rest (seconds) is over at this speed. */
  const endsAt = (now, left, rate) => { const t = new Date(now + Math.max(0, left) / (rate || 1) * 1000); return [t.getHours(), t.getMinutes()].map(n => String(n).padStart(2, '0')).join(':'); };
  /** After a subtitle download: index of the new file and of the same sound track in the fresh list; null while it is not there. */
  function newSub(before, after, audio) {
    const key = s => s.Path || [s.DisplayTitle, s.Codec].join(), had = before.filter(s => s.Type === 'Subtitle' && s.IsExternal).map(key);
    const s = after.filter(s => s.Type === 'Subtitle' && s.IsExternal).find(s => { const k = had.indexOf(key(s)); if (k < 0) return true; had.splice(k, 1); });
    if (!s) return null;
    const a = before.find(x => x.Type === 'Audio' && x.Index === audio), same = a && after.find(x => x.Type === 'Audio' && x.DisplayTitle === a.DisplayTitle && x.Language === a.Language);
    return {sub: s.Index, audio: same ? same.Index : undefined};
  }

  return {fold, waitMs, earlyEnd, spring, seenSub, smartPlan, pad, PULL, together, serverClock, due, drift, synced, names, lamp, letters, listFilter, guestAlbums, short, home, homeLoud, homePress, homeTurns, homeDone, homeStep, homeTurn, homeSign, dialPart, sameColor, houseState, fitting, flowing, topArtists, sameArtist, friday, isoDay, releases, ownAlbum, fsk, genres, genreNames, genreRaw, nameRank, best, sequel, gaps, withGaps, partAction, endsAt, newSub, bands, hue, near, extra, chapters, scene, echo, recapDue, ass, freeArt, freeQuery, freeArtist, freeHit, freeTracks, freeTitle, freeKind, hold, first, fill, alarm, age, allowed, season, year, review, key, words, dist, index, search, merge, shuffle, noKey, m3u8, time, server, tracks, ago, day, fields, itemSpec, identity, value, newer, validPath, parent, redact, ip, trigger, nextRun, transcode, activity, gain, move, cues, sung, journey, MOODS, command, muted, needsServer, webUrl, feed, resumeAt, finished, genreGroups, once, noted, skipOf, most, rare, holdBack, dayPart, greeting, week, artistOf, affinity, tasteOf, pick, years, ruleQuery, ruleText, filmWish, constrained, fits, filmScore, picks, vtt, upTo, nextBlock, answers, german, sourceSub, apiBase, follow, karaokeLabel, monthShift, actors, sameTitle, otherCopies, ourService, spoken, peak, firstGood};
})();
if (typeof module !== 'undefined') module.exports = Logic;
