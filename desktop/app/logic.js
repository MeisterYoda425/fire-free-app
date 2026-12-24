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

  function wordQ(q, ws) {
    const cap = q.length >= 8 ? 2 : q.length >= 4 ? 1 : 0;
    let best = 0;
    for (const w of ws) {
      if (w === q) return 100;
      let s = 0;
      if (w.startsWith(q)) s = 80;
      else if (q.length >= 3 && w.includes(q)) s = 50;
      else if (cap && w.length >= 3) {
        const d = dist(q, w, cap);
        s = d <= cap ? 50 - 10 * d : q.length >= 5 && w.length > q.length && dist(q, w.slice(0, q.length), 1) <= 1 ? 20 : 0;
      }
      if (s > best) best = s;
    }
    return best;
  }

  /** Search entry of a Jellyfin item; `name` overrides the title (original title of a film). */
  function entry(item, name) {
    const n = name || item.Name || '', artist = item.Type === 'Audio' ? (item.Artists || [])[0] || item.AlbumArtist || '' : item.Type === 'MusicAlbum' ? item.AlbumArtist || '' : '';
    return {item, nw: words(n), aw: words(artist), alw: item.Type === 'Audio' ? words(item.Album) : [], nj: key(n), aj: key(artist), plays: Math.min((item.UserData || {}).PlayCount || 0, 50)};
  }

  function index(items) {
    const out = [];
    for (const i of items) {
      out.push(entry(i));
      if (i.OriginalTitle && i.OriginalTitle !== i.Name) out.push(entry(i, i.OriginalTitle));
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
    const times = k => k === 1 ? '1-mal' : k + '-mal', artist = i => (i.ArtistItems || [])[0] || {};
    const face = i => i.Type === 'Episode' ? {Id: i.SeriesId, Name: i.SeriesName, ImageTags: {Primary: i.SeriesPrimaryImageTag}} : i.Type === 'Audio' && i.AlbumId ? {Id: i.AlbumId, Name: i.Album, ImageTags: {Primary: i.AlbumPrimaryImageTag}} : i;
    const months = Array.from({length: 12}, () => new Map()), total = Array(12).fill(0);
    for (const i of l) { const m = new Date(i.UserData.LastPlayedDate).getMonth(), f = face(i), e = months[m].get(f.Id) || {item: f, min: 0}, t = Math.max(1, (i.RunTimeTicks || 0) / 6e8); e.min += t; total[m] += t; months[m].set(f.Id, e); }
    const dated = [...films, ...eps].filter(i => i.ProductionYear > 1900).sort((a, b) => a.ProductionYear - b.ProductionYear), old = dated[0], young = dated[dated.length - 1];
    return {months: months.map(m => ([...m.values()].sort((a, b) => b.min - a.min)[0] || {}).item), best: total.indexOf(Math.max(...total)), travel: old && young.ProductionYear - old.ProductionYear >= 10 ? [old, young].map(i => ({year: i.ProductionYear, item: face(i)})) : null,
      count: l.length, music: sum(songs), watch: sum(films) + sum(eps), songs: songs.length, films: films.length, episodes: eps.length,
      topSongs: group(songs, i => i.AlbumId, i => i.Name + (i.Artists && i.Artists[0] ? ' – ' + i.Artists[0] : ''), i => i, n, times), topArtists: group(songs, i => artist(i).Id, i => artist(i).Name, i => i, min, k => k + ' Minuten'),
      topSeries: group(eps, i => i.SeriesId, i => i.SeriesName, i => ({Id: i.SeriesId, ImageTags: {Primary: i.SeriesPrimaryImageTag}}), () => 1, k => k === 1 ? '1 Folge' : k + ' Folgen'), topFilms: group(films, i => i.Id, i => i.Name, i => i, n, times)};
  }

  function merge(resume, next, played, limit) {
    const best = new Map();
    const add = (item, date, started) => {
      const k = item.SeriesId || item.Id, old = best.get(k);
      if (!old || date > old.date || date === old.date && started && !old.started) best.set(k, {item, date, started});
    };
    for (const i of resume) add(i, (i.UserData || {}).LastPlayedDate || '', true);
    for (const i of next) add(i, played[i.SeriesId] || '', false);
    return [...best.values()].sort((a, b) => a.date < b.date ? 1 : a.date > b.date ? -1 : 0).slice(0, limit).map(c => c.item);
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
  const extra = (have, more) => { const k = i => ((i.Name || '') + '|' + ((i.Artists || [])[0] || '')).toLowerCase(), seen = new Set(have.filter(i => i.Type === 'Audio').map(k)); return more.filter(i => !seen.has(k(i)) && seen.add(k(i))); };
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
  const itemSpec = type => '#\nName|Titel|s\nOriginalTitle|Originaltitel|s\nOverview|Beschreibung|s\n'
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
  return {near, extra, chapters, scene, echo, recapDue, ass, freeArt, freeQuery, freeArtist, freeHit, freeTracks, freeTitle, freeKind, hold, first, fill, alarm, age, allowed, season, year, review, key, words, dist, index, search, merge, shuffle, noKey, m3u8, time, server, tracks, ago, day, fields, itemSpec, identity, value, newer, validPath, parent, redact, ip, trigger, nextRun, transcode, activity, gain, move, cues, sung, journey, MOODS};
})();
if (typeof module !== 'undefined') module.exports = Logic;
