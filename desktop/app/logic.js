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
  function shuffle(list, heard, rnd = Math.random) {
    const a = [...list];
    for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(rnd() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; }
    return [...a.filter(t => !heard.includes(t.Id)), ...a.filter(t => heard.includes(t.Id))];
  }

  /** The address without the token: it travels in the header only. */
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
  return {key, words, dist, index, search, merge, shuffle, noKey, m3u8, time, server, tracks};
})();
if (typeof module !== 'undefined') module.exports = Logic;
