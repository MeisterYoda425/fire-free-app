'use strict'; // node desktop/test.js
const assert = require('assert'), L = require('./app/logic.js');
const m = (Id, Name, OriginalTitle) => ({Id, Name, OriginalTitle, Type: 'Movie'}), a = (Id, Name, Artist, Album) => ({Id, Name, Artists: [Artist], Album, Type: 'Audio'});
const ix = L.index([m('v1', 'Star Trek - Raumschiff Voyager', 'Star Trek: Voyager'), m('v2', 'Spider-Man: No Way Home'), m('v3', 'Interstellar'), m('v4', 'Raumschiff Enterprise - Das nächste Jahrhundert'),
  m('v5', 'Die Straße'), m('v6', 'Stop'), m('v7', 'Star Wars'), a('1', "Don't Stop Me Now", 'Queen', 'Jazz'), a('3', 'Halo', 'Beyoncé', ''), a('5', 'Numb', 'Linkin Park', 'Meteora'),
  a('6', 'Stop', 'Spice Girls', ''), a('7', 'Bohemian Rhapsody', 'Queen', ''), a('8', 'Thunderstruck', 'AC/DC', '')]);
const first = (q, t) => (L.search(ix, q, [t], 5)[0] || {}).Id;
for (const [q, id] of Object.entries({Voyger: 'v1', 'raumschif voyager': 'v1', 'star trek voyager': 'v1', spiderman: 'v2', 'spider man': 'v2', Interstelar: 'v3', intrest: 'v3', 'naechste jahrhundert': 'v4',
  strasse: 'v5', 'star wars': 'v7', 'star trek voyager serie': 'v1', zzzz: undefined, '': undefined})) assert.strictEqual(first(q, 'Movie'), id, q);
for (const [q, id] of Object.entries({'dont stop': '1', beyonce: '3', 'bohemain rapsody': '7', stop: '6', 'queen bohem': '7', acdc: '8'})) assert.strictEqual(first(q, 'Audio'), id, q);

// remote control: only known commands, ids must be GUIDs, never an address (cases of RemoteMsg.java)
{
  const G = '0123456789abcdef0123456789ABCDEF', D = '01234567-89ab-cdef-0123-456789abcdef', p = (MessageType, Data) => L.command(JSON.stringify({MessageType, Data}));
  assert.deepEqual(p('Play', {ItemIds: [G, 'x/../y', D], StartPositionTicks: 123456, PlayCommand: 'PlayNow', StartIndex: 1}), {kind: 'play', how: 'PlayNow', ids: [G.toLowerCase(), D.replace(/-/g, '')], ticks: 123456, index: 1});
  assert.equal(p('Play', {ItemIds: ['http://evil.example']}), null); assert.equal(p('Play', {ItemIds: [G], PlayCommand: 'PlayInstantMix'}), null);
  assert.equal(p('Playstate', {Command: 'Pause'}).name, 'Pause'); assert.equal(p('Playstate', {Command: 'Seek', SeekPositionTicks: 6e9}).ticks, 6e9); assert.equal(p('Playstate', {Command: 'Seek'}), null); assert.equal(p('Playstate', {Command: 'Format'}), null);
  const g = (Name, Arguments) => p('GeneralCommand', {Name, Arguments});
  assert.equal(g('SetVolume', {Volume: '40'}).value, 40); assert.equal(g('SetVolume', {Volume: '400'}), null); assert.equal(g('SetSubtitleStreamIndex', {Index: '-1'}).index, -1); assert.equal(g('SetAudioStreamIndex', {Index: '-1'}), null); assert.equal(g('SetAudioStreamIndex', {Index: 'abc'}), null);
  assert.equal(g('DisplayContent', {ItemId: D}).id, D.replace(/-/g, '')); assert.equal(g('DisplayContent', {ItemId: 'https://evil.example'}), null); assert.equal(g('TakeScreenshot'), null);
  for (const s of ['', 'x', '[]', '{}', 'null', '{"MessageType":"Play"}', '{"MessageType":"ForceKeepAlive","Data":60}', '{"MessageType":"Playstate","Data":[1]}']) assert.equal(L.command(s), null, s);
}
// volume commands, and when a stored film needs the server for other subtitles
assert.deepEqual(['Mute', 'Unmute', 'ToggleMute', 'VolumeUp', 'SetVolume'].map(n => L.muted(n, true)), [true, false, false, null, null]); assert.equal(L.muted('ToggleMute', false), true);
{
  const s = [{Index: 2, Type: 'Subtitle', DeliveryMethod: 'Encode'}, {Index: 3, Type: 'Subtitle', DeliveryMethod: 'External'}, {Index: 4, Type: 'Subtitle', DeliveryMethod: 'External'}];
  assert.deepEqual([[2, -1], [2, 3], [3, 2], [3, -1], [3, 4], [-1, 3], [2, 2], [2, null]].map(([a, b]) => L.needsServer(s, a, b)), [true, true, true, false, false, false, false, false]);
}
// podcasts (cases of PodcastLogic.java)
{
  const f = L.feed('<rss><channel><title>Mein &amp; Podcast</title><itunes:image href="http://x.example/i.jpg"/><item><title><![CDATA[Folge 1]]></title><guid>g1</guid><pubDate>Mon, 01 Jan 2024 10:00:00 +0000</pubDate><enclosure url="http://x.example/1.mp3?a=1&amp;b=2" type="audio/mpeg"/><itunes:duration>1:02:03</itunes:duration><description><![CDATA[<p>Hallo <b>Welt</b></p>]]></description></item><item><title>Folge 2</title><pubDate>Tue, 02 Jan 2024 10:00:00 GMT</pubDate><enclosure url=\'http://x.example/2.mp3\'/><itunes:duration>45:10</itunes:duration></item><item><title>Ohne Ton</title></item><item><title>Lokal</title><enclosure url="http://192.168.0.1/a.mp3"/></item></channel></rss>');
  assert.equal(f.title, 'Mein & Podcast'); assert.equal(f.image, 'http://x.example/i.jpg'); assert.deepEqual(f.episodes.map(e => e.title), ['Folge 2', 'Folge 1']);
  const e = f.episodes[1]; assert.deepEqual([e.key, e.url, e.sec, e.desc, e.date], ['g1', 'http://x.example/1.mp3?a=1&b=2', 3723, 'Hallo Welt', 1704103200000]); assert.equal(f.episodes[0].key, 'http://x.example/2.mp3');
  assert.equal(L.feed('kein xml').episodes.length, 0); assert.equal(L.feed(null).episodes.length, 0);
  for (const u of ['file:///c:/x', 'ftp://a.example/x', 'http://localhost/x', 'http://nas/x', 'http://127.0.0.1/', 'http://2130706433/', 'http://10.1.2.3/', 'http://172.20.0.1/', 'http://[::1]/', 'http://a.local/', 'javascript:alert(1)']) assert.equal(L.webUrl(u), '', u);
  assert.equal(L.webUrl('https://feeds.example.com/x.xml'), 'https://feeds.example.com/x.xml');
  assert.deepEqual([L.resumeAt(0, 100, false), L.resumeAt(60, 600, false), L.resumeAt(590, 600, false), L.resumeAt(60, 600, true), L.resumeAt(1860, 1800, false)], [0, 55, 0, 0, 1855]);
  assert(L.finished(580, 600)); assert(!L.finished(100, 600)); assert(!L.finished(100, 0));
}

const ep = (Id, SeriesId, d) => ({Id, SeriesId, UserData: {LastPlayedDate: d}});
assert.deepStrictEqual(L.merge([ep('r1', 'A', '2026-01-01'), ep('r2', undefined, '2026-01-05')], [ep('n1', 'A'), ep('n2', 'B')], {A: '2026-01-09', B: '2026-01-03'}, 9).map(i => i.Id), ['n1', 'r2', 'n2']);
assert.strictEqual(L.merge([ep('r1', 'A', 'x')], [ep('n1', 'A')], {A: 'x'}, 9)[0].Id, 'r1');
{ // left lying: more than 90 days, no date stays, a newer next episode keeps its series going
  const now = Date.parse('2026-12-28T12:00:00Z'), r = [ep('alt', undefined, '2026-09-01T00:00:00Z'), ep('knapp', undefined, '2026-09-29T13:00:00Z'), ep('ohne'), ep('r1', 'A', '2026-01-01T00:00:00Z')], n = [ep('n1', 'A'), ep('n2', 'B')], d = {A: '2026-12-20T00:00:00Z', B: '2026-02-01T00:00:00Z'}, ids = left => L.merge(r, n, d, 9, now, left).map(i => i.Id);
  assert.deepStrictEqual([ids(false), ids(true)], [['n1', 'knapp', 'ohne'], ['alt', 'n2']]); assert.strictEqual(L.merge(r, n, d, 1, now, true).length, 1);
  const came = DateCreated => L.merge([], [{...ep('n2', 'B'), DateCreated}], d, 9, now, true).length; // a new season after a long break is no longer left lying
  assert.deepStrictEqual([came('2026-12-01T00:00:00Z'), came('2025-12-01T00:00:00Z'), came(undefined)], [0, 1, 1]);
}
{ // the next film of a collection
  const f = (Id, PremiereDate, Type = 'Movie') => ({Id, PremiereDate, Type}), a = f('a', '2001-12-19'), b = f('b', '2002-12-18'), c = f('c', '2003-12-17'), x = f('x', '2002-01-01'), id = (i, ...s) => (L.sequel(i, s) || {}).Id;
  assert.deepStrictEqual([id(a, [c, b, a]), id(b, [c, b, a]), id(c, [c, b, a]), id(a, [a, x, b, c], [a, b, c]), id(a), id(a, [b, c])], ['b', 'c', undefined, 'b', undefined, undefined]);
  assert.deepStrictEqual([id(a, [a, b, f('s', '2002-01-01', 'Series')]), id(a, [a, b, f('o')]), id(a, [a, f('t', '2001-12-19')]), id(a, [a, b, f('s', '2002-01-01', 'Series')], [a, x, b, c])], [undefined, undefined, undefined, 'x']);
}
{ // ratings and genres as shown
  assert.deepStrictEqual(['FSK 12', 'FSK-16', 'DE-0', 'DE/18', 'fsk6', 'PG-13', 'R', 'TV-14', '12+', '12', 'FSK 13', null].map(L.fsk), ['FSK 12', 'FSK 16', 'FSK 0', 'FSK 18', 'FSK 6', '', '', '', '', '', '', '']);
  assert.deepStrictEqual(L.genreNames(['Sci-Fi & Fantasy', 'Science Fiction', 'magic', 'comedy', 'Komödie']), ['Fantasy', 'Science-Fiction', 'Komödie']); assert.deepStrictEqual([L.genreNames(['magic', 'Harem']), L.genreNames([])], [['magic', 'Harem'], []]);
  const g = ['Adventure', 'Abenteuer', 'Action & Adventure', 'magic'].map((Name, Id) => ({Name, Id})); assert.deepStrictEqual(L.genres(g), [{name: 'Abenteuer', ids: [0, 1, 2]}, {name: 'Action', ids: [2]}]); assert.deepStrictEqual(L.genres([g[3]]), [{name: 'magic', ids: [3]}]);
  assert.deepStrictEqual([L.genreRaw('Krieg'), L.genreRaw('Anime')], [['Krieg', 'War', 'Kriegsfilm', 'War & Politics', 'Krieg & Politik'], ['Anime']]);
  assert.deepStrictEqual(L.genreNames(['Romanze', 'Kriegsfilm', 'War & Politics', 'Krieg & Politik', 'Anime', 'Sports', 'Harem']), ['Romantik', 'Krieg', 'Anime', 'Sport']);
}
{ // the best hit
  const i = (Type, Name) => ({Type, Name}), top = (q, ...l) => (L.best(l, q) || {}).Name;
  assert.deepStrictEqual([['The Beatles', 'beatles'], ['Beyoncé', 'BEYONCE'], ['Sadeness', 'sade'], ['Das Boot', 'boot'], ['Paris, Texas', 'texas'], ['Der Kreuzzug', 'sade'], ['Ambassade', 'sade'], ['Die', 'die']].map(x => L.nameRank(...x)), [3, 3, 2, 3, 1, 0, 0, 3]);
  assert.strictEqual(top('sade', i('Episode', 'Der Kreuzzug'), i('Audio', 'Sadeness'), i('MusicArtist', 'Sade')), 'Sade'); assert.strictEqual(L.best([i('Audio', 'Queen'), i('Movie', 'The Queen'), i('MusicArtist', 'Queen')], 'queen').Type, 'MusicArtist');
  assert.strictEqual(L.best([i('MusicArtist', 'Star Wars Band'), i('Episode', 'Star Wars')], 'star wars').Type, 'Episode'); assert.deepStrictEqual([top('texas', i('Movie', 'Paris, Texas')), top('x')], [undefined, undefined]);
}
{ // missing episodes
  const now = Date.parse('2026-12-28'), e = (s, n, end, d = '2020-01-01') => ({ParentIndexNumber: s, IndexNumber: n, IndexNumberEnd: end, PremiereDate: d}), have = [e(1, 6), e(1, 8, 9), e(1, 11), e(0, 1)];
  const g = L.gaps([e(1, 10), e(1, 7), e(1, 7), e(1, 9), e(1, 6), e(0, 2), e(2, 1), e(1, 12, undefined, '2027-02-01'), e(1, 13, undefined, null), e(1)], have, now);
  assert.deepStrictEqual(g.map(x => x.IndexNumber), [10, 7]); assert.deepStrictEqual(L.withGaps(have.slice(0, 3), g).map(x => x.IndexNumber), [6, 7, 8, 10, 11]); assert.deepStrictEqual(L.withGaps(have.slice(3), g).length, 1);
}

const s = L.shuffle([1, 2, 3, 4, 5].map(i => ({Id: 's' + i})), ['s1', 's2']).map(i => i.Id);
assert.deepStrictEqual([...s].sort(), ['s1', 's2', 's3', 's4', 's5']); assert.deepStrictEqual(s.slice(3).sort(), ['s1', 's2']);

assert.strictEqual(L.noKey('/v/master.m3u8?ApiKey=abc&x=1'), '/v/master.m3u8?x=1'); assert.strictEqual(L.noKey('/v?x=1&api_key=abc'), '/v?x=1'); assert.strictEqual(L.noKey('/v?x=1&ApiKey=a&y=2'), '/v?x=1&y=2');
assert.strictEqual(L.noKey('/v?api_key=abc'), '/v');
{ // arrow keys: two rows of cards, the second one shifted
  const r = (left, top, w = 100, h = 50) => ({left, top, right: left + w, bottom: top + h}), l = [r(0, 0), r(110, 0), r(220, 0), r(60, 100), r(170, 100), r(0, 300)];
  assert.strictEqual(L.near(l[0], l.map((x, i) => i ? x : r(-999, -999)), 'ArrowRight'), 1); assert.strictEqual(L.near(l[2], l.slice(0, 2), 'ArrowLeft'), 1);
  assert.strictEqual(L.near(l[2], l, 'ArrowDown'), 4); assert.strictEqual(L.near(l[4], l, 'ArrowDown'), 5); assert.strictEqual(L.near(l[3], l, 'ArrowUp'), 1); assert.strictEqual(L.near(l[5], l, 'ArrowDown'), -1); assert.strictEqual(L.near(l[2], l.slice(3), 'ArrowRight'), -1);
}
{ const s = (Name, a, Id) => ({Type: 'Audio', Name, Artists: [a], Id}); assert.deepStrictEqual(L.extra([s('Hallo', 'X', 1)], [s('hallo', 'x', 2), s('Hallo', 'Y', 3), s('Neu', 'X', 4), s('Neu', 'X', 5)]).map(i => i.Id), [3, 4]); }
assert.deepStrictEqual(L.chapters([['Main', 0], ['Ending', 80], ['Ending', 80], ['Ending', 95], [, 120]].map(([Name, s]) => ({Name, StartPositionTicks: s * 1e7}))).map(c => [c.Name, c.k]), [['Main', 0], ['Ending', 1], ['Kapitel 5', 4]]); assert.deepStrictEqual(L.chapters(), []);
assert.deepStrictEqual(L.scene(undefined, 9.4), [9]); assert.deepStrictEqual(L.scene([9], 2), [2, 9]); assert.deepStrictEqual(L.scene([2, 9], 10), [2]);
{
  const s = (Index, Language, x) => ({Type: 'Subtitle', Index, Language, DeliveryMethod: 'External', ...x}), a = {Type: 'Audio', Index: 1, Language: 'eng'};
  assert.strictEqual(L.echo([a, s(2, 'eng', {DisplayTitle: 'Signs & Songs'}), s(3, 'ger'), s(4, 'eng')], 1).Index, 4);
  assert.strictEqual(L.echo([a, s(3, 'ger'), s(4, 'eng', {DeliveryMethod: 'Encode'})], 1).Index, 3); assert.strictEqual(L.echo([a, s(4, 'eng', {IsForced: true})], 1), null);
  const e = (Played, d) => ({Overview: 'x', UserData: {Played, LastPlayedDate: d}}), now = Date.parse('2026-12-23T00:00:00Z');
  assert.ok(L.recapDue(e(true, '2026-12-01T00:00:00Z'), now)); assert.ok(!L.recapDue(e(true, '2026-12-20T00:00:00Z'), now)); assert.ok(!L.recapDue(e(true), now)); assert.ok(!L.recapDue(undefined, now)); assert.ok(!L.recapDue(e(false, '2026-12-01T00:00:00Z'), now));
}
{
  const x = L.ass(['[Script Info]', 'PlayResX: 1000', 'PlayResY: 500', 'Format: Name, Fontsize, Alignment', 'Style: Oben,20,8', 'Style: Unten,20,2', '[Events]', 'Format: Layer, Start, End, Style, Text',
    'Dialogue: 0,0:01:02.50,0:01:04.00,Unten,{\\i1}Hallo{\\i0}, du\\Nda <3', 'Dialogue: 1,0:01:02.50,0:01:04.00,Unten,Hallo, du\\Nda <3', 'Dialogue: 0,0:00:01.00,0:00:02.00,Oben,Schild',
    'Dialogue: 0,0:00:03.00,0:00:04.00,Unten,{\\pos(500,250)}Mitte', 'Dialogue: 0,0:00:03.00,0:00:04.00,Unten,{\\p1}m 0 0 l 1 1', 'Comment: 0,0:00:03.00,0:00:04.00,Unten,nein'].join('\r\n'));
  assert.strictEqual(x, 'WEBVTT\n\n00:00:01.000 --> 00:00:02.000 line:5%\nSchild\n\n00:00:03.000 --> 00:00:04.000 line:50% position:50%\nMitte\n\n00:01:02.500 --> 00:01:04.000\nHallo, du\nda &lt;3\n');
}
const ma = L.m3u8('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS="hvc1.1,mp4a.40.2"\nmain.m3u8?ApiKey=q&a=1\n', 'http://h/videos/1/master.m3u8'); assert.deepStrictEqual([ma.codecs, ma.url], ['hvc1.1,mp4a.40.2', 'http://h/videos/1/main.m3u8?a=1']);
const me = L.m3u8('#EXTM3U\n#EXT-X-MAP:URI="hls1/main/-1.mp4?ApiKey=q"\n#EXTINF:6.0,\nhls1/main/0.mp4\n#EXTINF:3.5, nodesc\nhls1/main/1.mp4\n#EXT-X-ENDLIST', 'http://h/videos/1/main.m3u8');
assert.deepStrictEqual([me.init, me.segs.length, me.segs[1].start, me.duration], ['http://h/videos/1/hls1/main/-1.mp4', 2, 6, 9.5]);
assert.strictEqual(L.time(3725), '1:02:05'); assert.strictEqual(L.time(65.9), '1:05');
for (const [i, o] of Object.entries({'192.0.2.5:8096': 'http://192.0.2.5:8096', 'https://a.example/jelly/': 'https://a.example/jelly', 'http://a.example/web/index.html': 'http://a.example', ' ': '', 'http://': ''})) assert.strictEqual(L.server(i), o);
const st = [{Type: 'Audio', Index: 1, Language: 'ger', IsDefault: true}, {Type: 'Audio', Index: 2, Language: 'eng'}, {Type: 'Subtitle', Index: 3, Language: 'ger', IsForced: true}, {Type: 'Subtitle', Index: 4, Language: 'eng'}, {Type: 'Subtitle', Index: 5, Language: 'deu'}];
const tr = (audio, subs, subLang) => Object.values(L.tracks(st, {audio, subs, subLang}, 1, 4)).join();
assert.deepStrictEqual([tr('', '', ''), tr('en', '', ''), tr('ja', 'off', ''), tr('', 'forced', ''), tr('en', 'forced', ''), tr('', 'always', 'de'), tr('en', 'always', 'fr')], ['1,4', '2,4', '1,-1', '1,3', '2,-1', '1,5', '2,-1']);
// ---- music
assert.deepStrictEqual([L.gain({NormalizationGain: -6}, 'track').toFixed(3), L.gain({NormalizationGain: 3}, 'track'), L.gain({}, 'album'), L.gain({NormalizationGain: -6, AlbumNormalizationGain: -20}, 'album').toFixed(1), L.gain({NormalizationGain: -6}, ''), L.gain({NormalizationGain: -90}, 'track')], ['0.501', 1, 1, '0.1', 1, .05]);
for (let from = 0; from < 5; from++) for (let to = 0; to < 5; to++) for (let pos = 0; pos < 5; pos++) { const r = L.move([...'abcde'], pos, from, to); assert.strictEqual(r.list[r.pos], 'abcde'[pos]); assert.strictEqual(r.list[to], 'abcde'[from]); }
{ const u = ['a', 'b', 'c', 'd', 'e'], g = ['1', '2', '3', '4'].map((t, n) => ({n, t})); assert.deepEqual(L.fill(['a', 'b', 'a', 'c', 'd', 'e'], u, g), ['1', '2', '1', '3', '4', 'e']); assert.equal(L.fill(u, u, g.slice(1)), null); }
assert.deepEqual([L.sung(4, 5, 7), L.sung(6, 5, 7), L.sung(7, 5, 7), L.sung(5.1, 5, 5)], [0, .5, 1, 1]);
const cu = L.cues('Hallo du da', [{Position: 6, Start: 5}, {Position: 0, Start: 1, End: 4}, {Position: 9, Start: 8}, {Position: 40, Start: 9}]);
assert.deepStrictEqual(cu, [{text: 'Hallo ', start: 1, end: 4}, {text: 'du ', start: 5, end: 8}, {text: 'da', start: 8, end: 8}]);
const pool = Array.from({length: 60}, (_, i) => ({Id: 't' + i, Artists: ['a' + i % 8], Genres: [['Ambient', 'Pop', 'Rock'][i % 3]], RunTimeTicks: 4 * 6e8})), way = L.journey([...pool, pool[0], {Id: 'x', RunTimeTicks: 1e7}], 'Party', .85, 60, () => .5);
assert.strictEqual(way.length, 15); assert.strictEqual(new Set(way.map(t => t.Id)).size, 15); assert(way.every((t, i) => !i || t.Artists[0] !== way[i - 1].Artists[0])); assert(!way.some(t => t.Genres[0] === 'Ambient'));
assert.deepStrictEqual(L.journey([], 'Ruhig', .2, 30), []);

// ---- administration
const fl = L.fields('#Kopf\nA|An|b\nN|Zahl|i|-1..10\nT|Tage|i|1..99?\nP|Wahl|p|=Auto;x=Ix\nC|Liste|l');
assert.deepStrictEqual([fl.length, fl[0].type, fl[2].min, fl[2].nullable, fl[3].nullable, fl[4].options], [6, 'h', '-1', false, true, [['', 'Auto'], ['x', 'Ix']]]);
const v = (type, raw, was, key) => L.value({type, key}, raw, was);
assert.deepStrictEqual([v('i', '', 3), v('i', '-1', 3), v('d', '0.5', 1), v('l', ' a, ,b '), v('s', ' ', null), v('s', ' ', 'x'), v('p', '', 'x'), v('p', '', 5), v('p', '6', 5), v('p', '6', null, 'MaxParentalRating'), v('b', false, true)], [null, -1, 0.5, ['a', 'b'], null, '', '', null, 6, 6, false]);
assert.deepStrictEqual([L.newer('10.9.9', '10.11.0'), L.newer('1.2', '1.2.0'), L.newer('2.0', '1.9')], [true, false, false]);
assert.deepStrictEqual(['/a', 'C:\\x', '\\\\nas\\x', 'a/b', '/a/../b', ''].map(L.validPath), [true, true, true, false, false, false]);
assert.deepStrictEqual(['/a/b', '/a/b/', '/a', '/', 'C:\\x', 'C:\\'].map(L.parent), ['/a', '/a', '/', null, 'C:\\', null]);
assert.strictEqual(L.redact('x api_key=abc&y Token="q1" 0123456789abcdef0123456789abcdef z'), 'x api_key=***&y Token="***" ******** z');
assert.deepStrictEqual(['::ffff:10.0.0.5', '10.0.0.5:51234', 'fe80::1'].map(L.ip), ['10.0.0.5', '10.0.0.5', 'fe80::1']);
const H = 36e9, noon = new Date(2026, 11, 22, 12).getTime(), run = (t, last) => new Date(L.nextRun([t], noon, last)).toString().slice(0, 21); // 22.12.2026 is a Tuesday
assert.deepStrictEqual([run({Type: 'DailyTrigger', TimeOfDayTicks: 3 * H}), run({Type: 'DailyTrigger', TimeOfDayTicks: 13 * H}), run({Type: 'WeeklyTrigger', DayOfWeek: 'Monday', TimeOfDayTicks: 2 * H}), run({Type: 'IntervalTrigger', IntervalTicks: 6 * H}, noon)], ['Wed Dec 23 2026 03:00', 'Tue Dec 22 2026 13:00', 'Mon Dec 28 2026 02:00', 'Tue Dec 22 2026 18:00']);
assert.deepStrictEqual([L.nextRun([{Type: 'StartupTrigger'}], noon, NaN), L.nextRun([{Type: 'IntervalTrigger', IntervalTicks: H}], noon, NaN)], [0, 0]);
assert.deepStrictEqual([L.trigger({Type: 'WeeklyTrigger', DayOfWeek: 'Monday', TimeOfDayTicks: 2.5 * H}), L.trigger({Type: 'IntervalTrigger', IntervalTicks: 12 * H})], ['Wöchentlich Mo 02:30', 'Alle 12 Std.']);
assert.strictEqual(L.day('0001-01-01T00:00:00.0000000Z'), 'nie'); assert.strictEqual(L.day(undefined), 'nie'); assert.strictEqual(L.ago('2026-12-22T10:00:00.1234567Z'), Date.UTC(2026, 11, 22, 10));
// child mode and the review of the year
assert.deepEqual(['DE-12', 'FSK 16', 'PG-13', 'TV-MA', 'R', '16+', 'Ohne Altersbeschränkung', '', 'NR', 'DE-0'].map(L.age), [12, 16, 12, 18, 16, 16, 0, null, null, 0]);
assert(L.allowed(12, {Type: 'Movie', OfficialRating: 'DE-12'}) && !L.allowed(12, {Type: 'Movie', OfficialRating: 'DE-16'}) && !L.allowed(12, {Type: 'Movie'}) && L.allowed(12, {Type: 'Audio'}) && L.allowed(99, {Type: 'Movie'}));
assert(L.allowed(12, {Type: 'Episode'}, 6) && !L.allowed(12, {Type: 'Episode'}, 16) && !L.allowed(12, {Type: 'Episode'}, null));
{
  const u = (LastPlayedDate, PlayCount) => ({LastPlayedDate, PlayCount}), r = L.review([{Type: 'Audio', Name: 'a', Artists: ['X'], ArtistItems: [{Id: 'x', Name: 'X'}], RunTimeTicks: 18e8, UserData: u('2026-05-01T10:00:00Z', 4)}, {Type: 'Movie', Id: 'm', Name: 'F', RunTimeTicks: 600e8, UserData: u('2026-02-01T10:00:00Z', 9)}, {Type: 'Movie', Name: 'alt', RunTimeTicks: 600e8, UserData: u('2025-02-01T10:00:00Z', 1)}], 2026);
  assert.deepEqual([r.count, r.music, r.watch, r.topSongs[0].note, r.topArtists[0].note, r.topFilms[0].note], [2, 12, 300, '4-mal', '12 Minuten', '3-mal']);
  assert.equal(L.year(new Date(2027, 0, 5)), 2026); assert(L.season(new Date(2026, 11, 22)) && !L.season(new Date(2026, 5, 1)));
}
{ const at = (d, hh, mm) => new Date(2026, 11, d, hh, mm); // 21 December 2026 is a Monday
  assert(L.alarm('07:00', 'all', at(21, 7, 0)) && L.alarm('07:00', 'work', at(21, 7, 1)) && !L.alarm('07:00', 'work', at(21, 7, 2)) && !L.alarm('07:00', 'end', at(21, 7, 0)) && L.alarm('07:00', 'end', at(26, 7, 0)) && !L.alarm('', 'all', at(21, 0, 0)) && !L.alarm('07:00', 'all', at(21, 6, 59))); }
for (let i = 0; i < 30; i++) assert.equal(L.shuffle(['a', 'b', 'c', 'd', 'e'].map(Id => ({Id})), ['a', 'b', 'c']).map(x => x.Id)[4], 'a'); // the one heard last comes last
assert.equal(L.shuffle([{Id: 'a'}, {Id: 'b'}]).length, 2); // without a list of heard songs
{ // a line stays until its last word is over
  const l = L.hold([{at: 0, cues: [{Start: 0, End: 25}]}, {at: 2, cues: [{Start: 23, End: 44}]}, {at: 4, cues: []}, {at: 6, cues: [{Start: 61, End: 90}]}, {at: 6.5, cues: []}, {at: null, cues: []}], 10);
  assert.deepEqual(l.map(x => x.at), [0, 2.3, 4.4, 6, 8, null]);
}
(async () => { // the first good answer wins, a wrong key ends it
  const bad = async () => { throw Error('503'); }, slow = () => new Promise(r => setTimeout(r, 300, 'slow')), good = async () => 'good', key = async () => { throw Object.assign(Error('key'), {end: true}); };
  assert.equal(await L.firstGood([bad, slow, good], 20), 'good'); assert.equal(await L.firstGood([slow, bad], 20), 'slow');
  await assert.rejects(L.firstGood([bad, bad], 20), /503/); await assert.rejects(L.firstGood([key, good], 20), /key/);
  assert.deepEqual(L.identity('Heat (1995)'), {Name: 'Heat', Year: 1995}); assert.deepEqual(L.identity(' 1917 '), {Name: '1917'}); assert.deepEqual(L.identity('tt1375666'), {ProviderIds: {Imdb: 'tt1375666'}});
  for (const t of ['Movie', 'Series', 'Episode', 'Season', 'Audio']) assert(L.fields(L.itemSpec(t)).every(f => f.type === 'h' || f.key && f.label && f.type), t);
  assert(L.freeQuery('Jazz OR "x") bär').startsWith('(jazz or x bär) AND (')); assert.equal(L.freeKind('VBR MP3, 24bit Flac'), 'FLAC'); assert.equal(L.freeKind('Text'), '');
  assert.equal(L.freeArt({files: [{name: 'a.png', source: 'derivative', size: 9}, {name: 'b.jpg', source: 'original', size: '900'}, {name: 'Cover.jpg', source: 'original', size: '5'}]}), 'Cover.jpg'); assert.equal(L.freeArt(), undefined);
  assert(L.freeArtist('ProleteR April Showers').startsWith('(creator:"proleter april"^40 OR creator:"april showers"^40 OR creator:"proleter"^10')); assert.equal(L.freeArtist('jazz'), '');
  assert(L.freeHit('Jack Johnson Banana Pancakes', 'Jack Johnson', 'Banana Pancakes >')); assert(!L.freeHit('Jack Johnson', 'Jack Johnson', 'Jack')); assert(!L.freeHit('Jack Johnson Banana', 'Jack Johnson', 'Better Together'));
  assert.deepEqual(L.freeTracks([{name: 'b.mp3'}, {name: 'a.flac', format: '24bit Flac'}, {name: 'c.flac', format: 'Flac'}]).map(f => f.name), ['c.flac']);
  assert.equal(L.freeTitle({name: 'd/A_-_01_-_Song.ogg'}, 'a'), 'Song');
  { // visualizer: a tone shows up in its own place, silence stays flat, soft high notes count as much as loud low ones
  const db = (...p) => { const a = new Float32Array(1024).fill(p.length ? -120 : -Infinity); for (const [hz, v] of p) a[Math.round(hz * 2048 / 44100)] = v; return a; };
  assert.ok(L.bands(db(), 44100, 48, -50)[0].every(v => v === 0));
  for (const hz of [1000, 9000]) { const [o] = L.bands(db([hz, -20]), 44100, 48, -50), want = 48 * Math.log(hz / 45) / Math.log(14000 / 45); assert.ok(Math.abs(o.indexOf(Math.max(...o)) - want) < 3, hz); }
  const [o] = L.bands(db([108, -6], [5000, -26]), 44100, 48, -50); assert.ok(Math.max(...o.slice(0, 12)) > .2 && Math.max(...o.slice(36)) > .5);
  assert.deepEqual(L.hue(128, 128, 128), [0, 0]); assert.equal(L.hue(200, 20, 20)[0], 0); assert.equal(L.hue(20, 20, 200)[0], 240);
}
console.log('logic ok');
})();

// DJ, mixes, automatic playlists, film advisor, subtitles (the self-tests of TasteLogic.java and AiLogic.java)
{
  const h = {};
  for (let i = 0; i < 3; i++) L.noted(h, 'a', true, 100, 0);
  assert.equal(L.skipOf(h, 'a', 130), 1.5); assert.equal(L.skipOf(h, 'a', 100), 3);
  assert(L.rare(0) === 1 && L.rare(1) === 1 && L.rare(3) < .5 && L.rare(100) === .15);
  L.noted(h, 'a', false, 100, 2); assert.equal(L.skipOf(h, 'a', 100), 1.5);
  L.noted(h, 'b', false, 100, 2); L.noted(h, 'b', false, 101, 2); L.noted(h, 'c', false, 101, 0);
  assert.deepEqual(L.most(h, 2, 5), ['b', 'a']); assert.deepEqual(L.most(h, 3, 5), []);
  for (let i = 0; i < 4005; i++) L.noted(h, 'x' + i, false, 200, 1);
  assert(Object.keys(h).length === 4000 && !h.a);
  let held = 0;
  for (let d = 0; d < 1000; d++) { if (L.holdBack('song', 6, d)) held++; assert(!L.holdBack('song', 1, d)); }
  assert(held > 600 && held < 950, held);
  assert.deepEqual([7, 12, 19, 23, 2].map(L.dayPart), [0, 1, 2, 3, 3]);
  assert(L.week(4) === L.week(10) && L.week(10) + 1 === L.week(11));

  const c = [...Array(20)].map((_, i) => ({Id: 'x' + i, Name: 'x' + i, Artists: ['X'], Genres: ['Rap']})).concat([...Array(6)].map((_, i) => ({Id: 'y' + i, Name: 'y' + i, Artists: ['Y' + i], Genres: ['Pop']})));
  const got = L.pick(c, () => 1, 8, 2);
  assert(got.length === 8 && got.filter(x => x.Artists[0] === 'X').length === 2);
  assert.equal(L.pick(c.slice(0, 20), () => 1, 5, 2).length, 5);
  const aff = L.affinity(c.slice(0, 3));
  assert(L.tasteOf(aff, c[0]) === 3 && L.tasteOf(aff, c[25]) === 0);

  // Zuhause
  const dev = (id, raum, art, x) => ({id, raum, art, erreichbar: true, zustand: 'an', aktionen: ['an', 'aus'], ...x});
  const homeList = [dev('l', 'Bad', 'lampe', {an: true, helligkeit: 80.04}), dev('s', 'Bad', 'sensor', {aktionen: [], wert: '21.46', einheit: '°C'}), dev('x', 'Flur', 'schalter', {erreichbar: false, aktionen: []}), dev('m', 'Bad', 'schalter'), dev('h', '', 'heizung', {zustand: 'heizt', ist: 19.55, aktionen: ['soll']})];
  const ids = l => l.map(d => d.id).join(), parts = (l, known = [], bell) => { const p = L.home(l, known, bell); return [p.pills, p.lamps, p.heats, p.rest].map(ids).join('|'); };
  assert.equal(parts(homeList), '|l|h|m,s,x');
  assert.equal(parts(homeList, ['x', 's']), '|l|h|x,s,m'); // nothing changes its place while the page is open
  const tor = dev('g', '', 'rollladen', {name: 'Garagentor', heikel: true, zustand: 'offen', aktionen: ['zu']}), rollo = dev('r', '', 'rollladen', {name: 'Rollo', position: 0, aktionen: ['auf', 'zu', 'position']}), warm = dev('w', '', 'heizung', {name: 'W', soll: 21, soll_min: 5, soll_max: 30, schritt: .5, aktionen: ['soll']}), licht = dev('l', '', 'lampe', {name: 'L', an: true, helligkeit: 80, aktionen: ['an', 'aus', 'umschalten', 'helligkeit', 'farbe']});
  assert.equal(parts([...homeList, tor, dev('k', '', 'klingel', {aktionen: []})], [], true), '|l|h|g,m,s,x'); // open first; the bell has a picture of its own
  assert.deepEqual([tor, rollo, warm, licht, {...licht, an: false}, {...rollo, position: 40}, dev('s', '', 'schloss', {aktionen: ['abschliessen']})].map(L.homePress), ['zu', 'auf', '', 'aus', 'an', 'zu', 'abschliessen']);
  assert.deepEqual([tor, rollo, warm, licht, {...rollo, heikel: true}].map(L.homeTurns), [false, true, true, true, false]);
  assert.deepEqual([tor, dev('a', '', 'schloss', {zustand: 'verriegelt'}), dev('b', '', 'schloss', {zustand: 'entriegelt'}), dev('c', '', 'sensor', {an: true, zustand: 'Bewegung'})].map(L.homeLoud), [true, false, true, false]);
  assert.deepEqual([L.homeStep(licht, 1, 5), L.homeStep({...licht, helligkeit: 100}, 1, 5), L.homeStep({...licht, an: false}, 1, 10), L.homeStep({...licht, an: false}, -1, 10), L.homeStep(warm, -1, 5), L.homeStep(rollo, -1, 5)], [['helligkeit', 85], null, ['helligkeit', 10], null, ['soll', 20.5], null]);
  assert.deepEqual([[0, -100, false], [0, 100, false], [20, 0, false], [5, 100, true], [-5, 100, true]].map(a => L.dialPart(a[0], a[1], 100, a[2])), [.5, null, null, 1, 0]);
  assert.deepEqual([L.homeTurn(warm, .5), L.homeTurn(warm, .64), L.homeTurn(warm, 1), L.homeTurn(licht, 0), L.homeTurn(licht, .8), L.homeTurn(rollo, .33), L.homeTurn({...warm, soll_max: 5}, .2)], [['soll', 17.5], null, ['soll', 30], ['helligkeit', 1], null, ['position', 35], null]);
  assert.deepEqual([L.homeDone(licht, 'umschalten'), L.homeDone(rollo, 'auf'), L.homeDone(tor, 'zu'), L.homeDone(tor, 'stopp')], [{an: false, zustand: 'aus'}, {zustand: 'öffnet', position: 100}, {zustand: 'schließt'}, {}]);
  assert(L.sameColor('#44acff', '#3FA7FF') && !L.sameColor('#ff0000', '#3FA7FF') && !L.sameColor(null, '#3FA7FF'));
  assert.deepEqual([tor, licht, {...warm, erreichbar: false}, dev('f', '', 'sensor', {name: 'Fenster Bad'})].map(L.homeSign), ['garage', 'punkt', 'warnung', 'fenster']);
  assert.deepEqual(homeList.map(L.houseState), ['80 %', '21,5 °C', 'Nicht erreichbar', 'An', 'Heizt · jetzt 19,6 °C']);
  assert.deepEqual([{position: 0}, {position: 100}, {position: 41.26}].map(x => L.houseState(dev('r', '', 'rollladen', x))), ['Zu', 'Offen', '41,3 % offen']);
  assert.equal(L.houseState(dev('t', '', 'sensor', {wert: '', zustand: 'offen'})), 'Offen');
  assert.equal(parts([]), '|||');
  assert.equal(parts([...homeList, dev('gutenacht', 'Für die Nacht', 'nacht', {aktionen: ['gutenacht']})]), 'gutenacht|l|h|m,s,x');

  assert.deepEqual([[255, 0, 0], [0, 0, 200], [128, 128, 128]].map(c => L.lamp(...c)), ['#ff0000', '#0000ff', '#808080']);

  // episodes by themselves: the next ones after the last watched, in the space there is, and nothing of the user's is dropped
  const eps = [1, 2, 3, 4, 5, 6].map(k => ({id: 'e' + k, played: k === 2 || k === 3, size: 10})), stored = new Map([['e2', {auto: false, size: 10}], ['e3', {auto: true, size: 10}], ['e4', {auto: true, size: 10}]]);
  assert.deepEqual(L.smartPlan(eps, 3, stored, [], 20), {get: ['e5', 'e6'], drop: ['e3']}); // e2 came by hand and stays
  assert.deepEqual(L.smartPlan(eps, 3, stored, [], 5), {get: ['e5'], drop: ['e3']}); // only what fits, with the freed space
  assert.deepEqual(L.smartPlan(eps, 3, stored, ['e5'], 20), {get: ['e6'], drop: ['e3']}); // thrown out by hand: not again
  assert.deepEqual(L.smartPlan(eps, 0, new Map(), [], 99), {get: [], drop: []});
  assert.deepEqual(L.smartPlan(eps.map(e => ({...e, played: true})), 3, new Map(), [], 99), {get: [], drop: []});
  assert.deepEqual(L.smartPlan([], 3, new Map(), [], 99), {get: [], drop: []});

  // subtitles: the menu shows what is in the picture
  const pgs = [{Type: 'Subtitle', Index: 2, DeliveryMethod: 'Encode'}, {Type: 'Subtitle', Index: 3, DeliveryMethod: 'Encode'}, {Type: 'Subtitle', Index: 4, DeliveryMethod: 'External'}], burn = n => ({MediaStreams: pgs, TranscodingUrl: '/v/x.m3u8?SubtitleStreamIndex=' + n + '&SubtitleMethod=Encode'});
  assert.equal(L.seenSub(burn(2), 2), 2);
  assert.equal(L.seenSub(burn(3), -1), 3); // the server did as it liked
  assert.equal(L.seenSub(burn(-1), -1), -1);
  let asked = 0, waited = 0;
  for (; L.waitMs(asked) >= 0; asked++) waited += L.waitMs(asked);
  assert(L.waitMs(0) === 2000 && L.waitMs(3) === 16000 && waited > 9 * 6e4 && waited < 12 * 6e4);
  assert(L.earlyEnd(60, 200) && !L.earlyEnd(198, 200) && !L.earlyEnd(3, 12) && !L.earlyEnd(60, 0));
  assert.equal(L.seenSub({MediaStreams: pgs}, 2), -1); // the file as it is shows no pictures
  assert.equal(L.seenSub({MediaStreams: pgs, TranscodingUrl: '/v/x.m3u8?SubtitleStreamIndex=4&SubtitleMethod=External'}, 4), 4);
  assert.equal(L.seenSub({MediaStreams: pgs}, -1), -1);

  // the spring of the rows: arrives, never beyond, and keeps its speed when the goal moves
  let far = -500, speed = 0, top = 0;
  for (let k = 0; k < 60; k++) { [far, speed] = L.spring(far, speed, 1 / 60); assert.ok(far <= 0); if (k === 6) { const s = speed; [far, speed] = L.spring(far - 500, speed, 1 / 60); assert.ok(speed > s); } }
  assert.ok(Math.abs(far) < 1 && Math.abs(speed) < 10);

  // two fingers on the touchpad: the way counts, the run-out does not
  const glide = (l, axis = 'x', t0 = 0, g = null, notch = false) => { l.forEach((d, i) => { g = L.pad(g, {x: 0, y: 0, [axis]: d, t: t0 + i * 16, notch}); }); return g; };
  const flick = [5, 20, 30, 25, 21, 18, 15, 13, 11, 9, 8, 7, 6, 5, 4, 3, 2, 1], pull = [10, 30, 40, 40, 40, 45, 40, 30, 20, 12, 8, 5, 3, 1];
  assert.ok(glide(flick).coast && Math.abs(glide(flick).sum) < L.PULL); // a light flick turns no page, however far it would run out
  assert.ok(glide(pull).sum >= L.PULL && glide(pull).axis === 'x');
  assert.ok(glide(pull.map(d => -d)).sum <= -L.PULL);
  assert.equal(glide([100, 100, 100, 100], 'x', 0, null, true).axis, ''); // a mouse with a sideways wheel
  assert.ok(Math.abs(glide([40, 40, 40, 40, -40, -40, -40]).sum) < L.PULL); // pulled back: nothing
  let two = glide(pull); assert.equal(L.pad(two, {x: 2, y: 0, t: 14 * 16, notch: false}).n, 15); // the run-out belongs to it
  assert.equal(L.pad(two, {x: 40, y: 0, t: 15 * 16, notch: false}).n, 1); // again at once: a new one
  assert.equal(L.pad(glide(pull), {x: 5, y: 0, t: 5000, notch: false}).n, 1);
  assert.equal([[8, 7], [8, 7]].reduce((g, [x, y], i) => L.pad(g, {x, y, t: i * 16, notch: false}), null).axis, ''); // aslant: not clear yet
  assert.equal(glide(pull, 'y').axis, 'y');

  // watching together: messages, clock, moment of a command, small differences
  const G1 = '11111111-2222-3333-4444-555555555555', g1 = G1.replace(/-/g, ''), T = '2026-01-01T00:00:10.0000000Z', T0 = Date.parse(T);
  const grp = (Type, Data) => L.together(JSON.stringify({MessageType: 'SyncPlayGroupUpdate', Data: {GroupId: G1, Type, Data}}));
  assert.deepEqual(L.together(JSON.stringify({MessageType: 'SyncPlayCommand', Data: {GroupId: G1, PlaylistItemId: G1, When: T, PositionTicks: 25e6, Command: 'Unpause', EmittedAt: T}})), {type: 'Command', id: g1, name: 'Unpause', entry: g1, when: T0, at: 2.5, sent: T0});
  assert.deepEqual(grp('GroupJoined', {State: 'Idle', Participants: ['A', 'B']}), {type: 'GroupJoined', id: g1, state: 'Idle', people: ['A', 'B']});
  assert.deepEqual(grp('StateUpdate', {State: 'Waiting', Reason: 'Buffer'}), {type: 'StateUpdate', id: g1, state: 'Waiting', reason: 'Buffer'});
  assert.deepEqual(grp('PlayQueue', {Playlist: [{ItemId: G1, PlaylistItemId: G1}], PlayingItemIndex: 0, StartPositionTicks: 1e7}), {type: 'PlayQueue', id: g1, item: g1, entry: g1, at: 1});
  assert.equal(grp('PlayQueue', {Playlist: [], PlayingItemIndex: -1}).item, '');
  assert.equal(grp('UserJoined', 'A').type, 'UserJoined');
  for (const x of ['', '{', 'null', '{"MessageType":"SyncPlayCommand"}', '{"MessageType":"SyncPlayCommand","Data":{"Command":"Format"}}', '{"MessageType":"Play","Data":{}}']) assert.equal(L.together(x), null);
  assert.deepEqual(L.serverClock([[0, 5100, 5110, 210], [1000, 6010, 6010, 1020], [2000, 7300, 7300, 2400]]), {offset: 5000, ping: 10}); // the quick one, not the last
  assert.deepEqual(L.serverClock([]), {offset: 0, ping: 0});
  assert.deepEqual(L.due({name: 'Unpause', when: 1500, at: 60}, 1000), {wait: 500, at: 60});
  assert.deepEqual(L.due({name: 'Unpause', when: 1500, at: 60}, 3500), {wait: 0, at: 62}); // late: further on
  assert.deepEqual(L.due({name: 'Pause', when: 1500, at: 60}, 3500), {wait: 0, at: 60});
  assert.equal(L.due({name: 'Seek', when: 9500, at: 60}, 3500).wait, 0);
  assert.deepEqual([.05, -.05].map(x => L.drift(x).rate), [1, 1]);
  assert.equal(L.drift(.05, true).rate > 1, true);
  assert.deepEqual([L.drift(1).rate, L.drift(-1).rate, L.drift(1).jump, L.drift(3).jump, L.drift(-3).jump], [1.08, .92, false, true, true]);

  // settings on several devices: the later one wins, an old choice gives way, strange things are left alone
  const kinds = {fade: 0, subs: '', echo: true, rows: [], still: 4};
  assert.deepEqual(L.synced({fade: 4, subs: 'off', echo: false}, {fade: 50, subs: 10}, {fade: '40|6', subs: '20|"always"', echo: '5|true', rows: '7|["a"]', geheim: '9|1'}, kinds, 100),
    {take: {subs: 'always', echo: true, rows: ['a']}, when: {fade: 50, subs: 20, echo: 5, rows: 7}, send: {fade: '50|4'}});
  assert.deepEqual(L.synced({fade: 4}, undefined, {}, kinds, 100), {take: {}, when: {fade: 100}, send: {fade: '100|4'}});
  assert.deepEqual(L.synced({fade: 4}, {fade: 50}, {fade: '50|4'}, kinds, 100), {take: {}, when: {}, send: null});
  assert.deepEqual(L.synced({}, {}, {fade: '9|"x"', subs: 'kaputt', echo: '9|', still: '99999999999|2'}, kinds, 100), {take: {}, when: {}, send: null});
  assert.deepEqual(L.names(' A, der Erste ; B;; '), [{Name: 'A, der Erste'}, {Name: 'B'}]);

  // finding things: letters, filters, albums of others
  assert.deepEqual(L.letters(['   an education', '0000000086: eighty six', 'airwolf', 'alien', 'éclair', 'zorn', 'ähre', '東京'].map(SortName => ({SortName}))), [['#', 0], ['A', 2], ['E', 4], ['Z', 5]]);
  assert.deepEqual(L.letters([{Name: 'Ohne'}]), [['O', 0]]);
  assert.equal(L.listFilter('', {}), '');
  assert.equal(L.listFilter('1', {nur: 'angefangen', ton: 'ger,deu'}), '&filters=IsUnplayed,IsResumable&audioLanguages=ger%2Cdeu');
  assert.equal(L.listFilter('', {nur: '4k', jahr: '1990'}), '&is4K=true&years=1990,1991,1992,1993,1994,1995,1996,1997,1998,1999');
  assert.deepEqual(L.guestAlbums([{AlbumId: 'a'}, {AlbumId: 'b', Album: 'B', Id: 1}, {AlbumId: 'b', Album: 'B', Id: 2}, {}], [{Id: 'a'}]).map(a => [a.Id, a.Name, a.Type]), [['b', 'B', 'MusicAlbum']]);

  // songs that fit a playlist: never one that is in it, at most two per artist even when few are left, nothing skipped often, nothing unrelated
  const in3 = [c[0], c[1], {Id: 'q', Name: 'Q', Artists: ['Q'], Genres: ['Rock']}], twin = {...c[0], Id: 'twin'}, kin = {Id: 'k', Name: 'K', Artists: ['Kin'], Genres: ['Folk']};
  const fits = L.fitting(in3, [...c, twin, kin], ['Kin'], id => id === 'x2' ? 3 : 0).map(i => i.Id);
  assert(fits.length === 3 && fits.includes('k') && !fits.some(i => ['x0', 'x1', 'x2', 'twin'].includes(i) || i[0] === 'y'), fits);
  assert.deepEqual(L.fitting(in3, [c[25]], [], () => 0), []);

  // flowing order: closest tempo and key next, half and double tempo count, unmeasured songs last, the same song may be in twice
  const beat = (bpm, camelot) => ({bpm, tonart: camelot ? {camelot} : null}), song = Id => ({Id});
  const takt = new Map(Object.entries({a: beat(100, '8A'), b: beat(140, '2B'), c: beat(102, '8B'), d: beat(204, '8B'), e: beat(102, '3A'), f: beat(141), x: {bpm: null}}));
  const flow = s => (L.flowing([...s].map(song), takt) || []).map(i => i.Id).join('');
  assert.equal(flow('abcxdef'), 'acdebfx');
  assert.equal(flow('xbaz'), 'baxz'); // exactly half is enough
  assert.equal(flow('xbz'), '');
  assert.equal(flow(''), '');
  assert.equal(flow('aba'), 'aab');

  // new releases
  assert.deepEqual(L.topArtists([{Artists: ['A'], UserData: {PlayCount: 3}}, {Artists: ['B'], UserData: {PlayCount: 5}}, {Artists: ['A'], UserData: {PlayCount: 4}}, {}], 1), ['A']);
  const fan = (name, nb_fan) => ({name, nb_fan});
  assert.equal(L.sameArtist('Beyonce', [fan('Beyoncé', 9), fan('Beyoncé Tribute', 99)]).nb_fan, 9);
  assert.equal(L.sameArtist('Lena', [fan('Léna', 4387), fan('Lena', 239929)]).nb_fan, 239929);
  assert(!L.sameArtist('Sam', [fan('Sam', 900), fan('SAM', 100)]) && !L.sameArtist('!!!', [fan('???', 1)]) && !L.sameArtist('Ärzte', [fan('Die Ärzte', 1)]));
  assert(L.friday(7) + 1 === L.friday(8) && L.friday(8) === L.friday(14)); // day 7 is a Thursday
  const rel = (title, release_date, record_type) => ({id: title, title, release_date, record_type}), day = Date.UTC(2026, 11, 29) / 864e5;
  assert.deepEqual(L.releases('A', [rel('old', '2026-10-30', 'album'), rel('first', '2026-10-31', 'album'), rel('soon', '2027-01-08', 'album'), rel('mix', '2026-12-20', 'compile'), rel('s1', '2026-12-24', 'single'), rel('s2', '2026-12-01', 'ep'), rel('s3', '2026-12-02', 'single')], day).map(r => r.id), ['s1', 's3', 's2']);
  const mine = [{Type: 'Audio', Name: 'Neu (feat. B)', Artists: ['Á'], AlbumId: 'al1'}, {Type: 'MusicAlbum', Id: 'al2', Name: 'Platte', AlbumArtist: 'A'}];
  assert.deepEqual([['Neu', 'single'], ['Platte', 'album'], ['Neu', 'album'], ['Platte 2', 'album']].map(([name, kind]) => L.ownAlbum({name, kind, artist: 'A'}, mine)), ['al1', 'al2', '', '']);
  const DL = require('./app/djlogic.js');
  assert.equal(DL.intro({title: "On the Beach - Summer '88; 2019 Remaster", artist: 'Chris Rea'}), 'Das ist On the Beach von Chris Rea.');
  assert.equal(DL.intro({title: 'Stripped - Live at Rose Bowl, Pasadena, CA - June 18, 1988', artist: 'Depeche Mode'}), 'Das ist Stripped von Depeche Mode.');
  assert.equal(DL.intro({title: 'Alive', artist: 'X'}), 'Das ist Alive von X.');
  assert.equal(DL.intro({title: 'Tar Baby (2024 Remaster)', artist: ''}), 'Das ist Tar Baby.');
  const gg = L.genreGroups([{Id: '1', Name: 'Pop; Indie Rock'}, {Id: '2', Name: 'pop'}, {Id: '3', Name: 'x\u0019y'}, {Id: '4', Name: 'R&B/Soul'}, {Id: '5', Name: 'classic rock'}]);
  assert.deepEqual(gg.map(g => [g.name, g.ids.join()]), [['Classic rock', '5'], ['Indie Rock', '1'], ['Pop', '1,2'], ['R&B/Soul', '4']]);
  assert.equal(L.once([{Name: 'A', Artists: ['q']}, {Name: 'a', Artists: ['Q']}, {Name: 'a', Artists: ['z']}]).length, 2);

  const q = L.ruleQuery({genre: 'R&B', decade: 1990, favorite: true, old: false, count: 25});
  assert(q.startsWith('genres=R%26B&years=1990,1991,') && q.endsWith('&filters=IsFavorite&sortBy=Random&limit=25'), q);

  const g = ['Komödie', 'Drama', 'Horror', 'Science Fiction'], f = s => L.filmWish(s, g);
  let v = f('etwas Lustiges unter 90 Minuten');
  assert.deepEqual([v.genres, v.maxMin, v.type, v.unseen], [['Komödie'], 90, 0, false]);
  v = f('Horror Film aus den 90ern, noch nicht gesehen, unter 2 Stunden');
  assert.deepEqual([v.genres, v.yearFrom, v.yearTo, v.unseen, v.maxMin, v.type], [['Horror'], 1990, 1999, true, 120, 1]);
  assert.equal(f('ungesehene Science Fiction Serie ab 2010').yearFrom, 2010); assert.equal(f('Serie').type, 2); assert.equal(f('2000er').yearFrom, 2000);
  assert(!L.constrained(f('irgendwas Schönes')));
  const film = (min, played, genre, Type = 'Movie') => ({Type, RunTimeTicks: min * 6e8, ProductionYear: 2001, UserData: {Played: played}, Genres: [genre]}), k = f('Komödie unter 90 Minuten ungesehen');
  assert(L.fits(k, film(85, false, 'Komödie')));
  for (const x of [film(95, false, 'Komödie'), film(25, false, 'Komödie', 'Series'), film(85, true, 'Komödie'), film(85, false, 'Drama'), film(0, false, 'Komödie')]) assert(!L.fits(k, x));
  assert.deepEqual(L.picks([{n: 2}, {n: 9}, {n: -1}, {n: 2}, {n: '0'}, null, {n: 0}, {n: 1}], 3, 6).map(x => x.n), [2, 0, 1]);
  assert.equal(L.picks([{n: 0}, {n: 1}, {n: 2}], 3, 2).length, 2); assert.deepEqual(L.picks('x', 3, 6), []);

  const cues = L.vtt('WEBVTT\n\nNOTE x\n\n' + [...Array(10)].map((_, i) => `${i}\n00:00:${String(i).padStart(2, '0')}.000 --> 00:00:${String(i).padStart(2, '0')}.900 line:80%\n<i>z${i}</i>`).join('\n\n'));
  assert.deepEqual([cues.length, cues[3].start, cues[3].end, cues[3].text], [10, 3, 3.9, 'z3']);
  assert.deepEqual(L.upTo(cues, 3.5, 1000), ['z0', 'z1', 'z2', 'z3']); assert.deepEqual(L.upTo(cues, 3.5, 6), ['z2', 'z3']); assert.deepEqual(L.upTo(cues, -1, 100), []);
  const done = [false, false, false, false], order = [];
  for (let b; (b = L.nextBlock(cues, done, 4, 3)) >= 0; done[b] = true) order.push(b);
  assert.deepEqual(order, [1, 2, 3, 0]);
  assert.deepEqual(L.answers(2, [{n: 1, t: 'b'}, {n: 0, t: 'a'}]), ['a', 'b']);
  for (const x of [[{n: 0, t: 'a'}], [{n: 0, t: 'a'}, {n: 0, t: 'b'}], [{n: 0, t: 'a'}, {n: 2, t: 'b'}], 'x', [{n: 0, t: 'a'}, {n: 1, t: ' '}]]) assert.equal(L.answers(2, x), null);
  const s = (Language, IsForced, ext = true) => ({Type: 'Subtitle', Language, IsForced, DeliveryMethod: ext ? 'External' : 'Encode'});
  assert.equal(L.sourceSub([s('fre'), s('eng')]).Language, 'eng');
  assert.equal(L.sourceSub([s('eng'), s('ger', false, false)]), null);
  assert.equal(L.sourceSub([s('ger', true), s('eng')]).Language, 'eng');
  assert.equal(L.sourceSub([s('eng', false, false)]), null);
  console.log('dj and ai ok');
}
{
  assert.equal(L.apiBase('http://192.0.2.5:8096'), 'http://192.0.2.5:8095');
  assert.equal(L.apiBase('https://media.example.com/jellyfin'), 'https://media.example.com/firefree'); // never down to http by itself
  assert.equal(L.apiBase('http://[fd00::2]:8096'), 'http://[fd00::2]:8095');
  assert.equal(L.apiBase('https://m.example', 'api.example:9'), 'https://api.example:9');
  assert.equal(L.apiBase('https://m.example', 'http://192.0.2.5:8095/'), 'http://192.0.2.5:8095'); // typed: allowed
  for (const x of ['ftp://a', 'http://u:p@a', 'http://']) assert.equal(L.apiBase('http://m.example', x), '', x);
  assert.equal(L.apiBase(''), '');
  assert.deepEqual(L.follow(10, 5), {seek: 10, rate: 1}); assert.deepEqual(L.follow(10, 10.005), {seek: null, rate: 1});
  assert(L.follow(10.1, 10).rate > 1 && L.follow(10, 10.1).rate < 1 && L.follow(10.2, 10).rate <= 1.04);
  assert.equal(L.karaokeLabel({status: 'läuft'}), 'Karaoke: rechnet'); assert.equal(L.karaokeLabel({status: 'fehlt'}), 'Karaoke');
  assert.equal(L.monthShift('2026-01', -1), '2025-12'); assert.equal(L.monthShift('2026-12', 1), '2027-01');
  const p = (Id, Type) => ({Id, Type});
  assert.deepEqual(L.actors([p('a', 'GuestStar'), p('d', 'Director')], [p('b', 'Actor'), p('a', 'Actor')], null).map(x => x.Id), ['a', 'b']);
  console.log('server service ok');
}
{
  const x = {id: 'a', name: 'Film', jahr: 2000}, i = {Id: 'a', Type: 'Movie', Name: 'Film', ProductionYear: 2000, Path: '/m/a.mkv'};
  assert(L.sameTitle(x, 'Movie', i));
  for (const [k, v] of [['Name', 'Anderer'], ['ProductionYear', 1999], ['Type', 'Series'], ['Id', 'b']]) assert(!L.sameTitle(x, 'Movie', {...i, [k]: v}), k);
  assert(!L.sameTitle(x, 'Movie', null));
  const o = (Id, Path, more) => ({Id, Path, ...more});
  assert.deepEqual(L.otherCopies(i, [i, o('b', '/m/b.mkv'), null, o('c', '/M/A.mkv'), o('d', '/m/d.mkv', {LocationType: 'Virtual'}), o('e'), o('f', '/x.mkv', {MediaSources: [{Path: '\\m\\a.mkv'}]})]).map(c => c.Id), ['b']);
  assert.deepEqual(L.otherCopies(o('z'), [o('b', '/m/b.mkv')]), []); // unknown own file: nothing counts as a copy
  assert(L.ourService(401, {text: 'Anmeldung nötig'}));
  for (const [c, b] of [[404, {text: 'Anmeldung nötig'}], [401, {text: 'Unauthorized'}], [401, null], [200, {}]]) assert(!L.ourService(c, b));
  console.log('delete rules ok');
}
{
  assert.equal(L.spoken('Hallo du da', 0), 0); assert.equal(L.spoken('Hallo du da', .3), 5); assert.equal(L.spoken('Hallo du da', 1), 11); assert.equal(L.spoken('Hallo', .5), 5);
  assert.equal(L.peak(Float32Array.of(0, 0, 1, -1, .5, .5), 2), 1); assert.equal(L.peak(new Float32Array(0), 4), 0);
  // the loop: a rough check (nothing jumps, ends where it should); the exact one is comparing with LoopLogic.java (xy within .05 px, colours ±2)
  const P = require('./app/loop.js'), {LISTEN, THINK, ANSWER, ERROR, SIGN, DONE, TINY, BIG, SMALL} = P;
  for (const size of [SMALL, BIG]) {
    const l = new P(size);
    assert(l.gone() && !l.moving());
    for (const st of [LISTEN, THINK, ANSWER]) {
      l.set(st);
      let was = null;
      for (let i = 0; i < 200; i++) {
        l.step(1 / 60, st === ANSWER && i % 5 ? .6 : 0); l.mesh(100, 1.15, 1);
        assert(l.corners > 0 && Math.max(...l.tri.subarray(l.used - 3, l.used)) < l.corners, 'whole patches');
        if (st !== THINK) for (let k = 50; k < 5857; k += 4) { assert(Math.abs(l.xy[2 * k]) < 300); if (was && l.age > 1.6) assert(Math.hypot(l.xy[2 * k] - was[2 * k], l.xy[2 * k + 1] - was[2 * k + 1]) < 16, `jump ${size} ${st} ${i}`); }
        was = l.xy.slice();
      }
    }
    assert(l.tri.every(k => k < l.rgb.length));
    l.fly(-4, -2, 3); for (let i = 0; i < 80; i++) l.step(1 / 60, 0); assert(l.gone() && l.written() === 1, 'the flight ends');
  }
  const d = new P(TINY); d.set(SIGN); for (let i = 0; i < 30; i++) d.step(1 / 60, 0); assert(!d.moving() && d.lightShown() === 0, 'the sign rests');
  d.set(THINK); d.step(.3, 0); assert(d.moving() && d.lightShown() > 0); d.set(DONE); for (let i = 0; i < 30; i++) d.step(1 / 60, 0); assert(d.gone());

  // the DJ: what he understands (the same wishes as in TasteLogic.wishTest)
  const D = require('./app/djlogic.js'), gs = ['Rock', 'Pop', 'Jazz', 'Hip-Hop', 'Deutschrap', 'Blues', 'Soundtrack', 'R&B'], as = ['Chris Rea', 'Queen', 'Die Ärzte', 'Sade', 'Dire Straits', 'Rock Mafia'], p = s => D.parse(s, gs, as);
  for (const s of ['Musik mit dem Ton von Chris Rea', 'was so klingt wie Kriss Rea', 'ähnlich wie Chris Rea']) assert(p(s).like === 'Chris Rea' && D.has(p(s)) && !p(s).named, s);
  assert.deepEqual(D.steps({...p('Musik wie Chris Rea'), genres: ['Pop']}), [D.BY_ARTIST]);
  assert.deepEqual(D.kin([['Joe Cocker', 'dire straits', 'Unbekannt'], ['Sade', 'Queen'], ['Queen', 'Dire Straits']], as), ['Dire Straits', 'Queen']);
  assert(p('Musik wie Mark Knopfler').like === 'Mark Knopfler' && !D.has(p('Musik wie Mark Knopfler')));
  assert(p('wie in dem Film Blade Runner').film && p('spiel die Ärtzte').artists[0] === 'Die Ärzte' && p('spiel die Ärtzte').named);
  let x = p('Rock aus den 80ern ohne Queen'); assert.deepEqual([x.genres, x.from, x.to, x.without], [['Rock'], 1980, 1989, ['Queen']]);
  assert.deepEqual(D.steps(x), [D.BY_GENRE | D.BY_YEAR]); // never just any song of the eighties
  assert(p('kein Rap').without.includes('Hip-Hop') && p('was zum Autofahren').mood && p('r&b aus den neunzigern').from === 1990 && p('vor 1970').to === 1969);
  assert(D.empty(p('irgendwas')) && D.anything('spiel irgendwas') && D.asks('Wer ist Sade?') && !D.clear(p('Kennst du Queen?'), 'Kennst du Queen?'));
  const here = D.song({Id: 'h', Name: 'Lied', Artists: ['Queen'], Genres: ['Rock'], Album: 'Album', ProductionYear: 1984, UserData: {PlayCount: 12, LastPlayedDate: '2026-12-20T10:00:00Z'}});
  x = D.follow('mehr davon, aber älter', p('Rock aus den 80ern'), here, gs, as); assert.deepEqual([x.genres, x.from, x.to], [['Rock'], 1960, 1979]);
  x = D.follow('nicht den', p('Musik wie Queen'), here, gs, as); assert(x.without.includes('Queen') && !x.artists.includes('Queen') && x.genres[0] === 'Rock');
  assert(D.action('Pause') === D.PAUSE && D.action('mehr davon') === D.AGAIN && !D.action('Lösche alles') && D.asksSong('Was läuft gerade?'));
  // Gemini's answer: only what the library has, only known commands
  x = D.answer({art: 'musik', antwort: 'Gern. <b>', vorbild: 'Chris Rea', vorbild_ist_kuenstler: true, kuenstler: ['dire straits', 'Unbekannt', 'Queen'], ohne: ['Queen'], von: 1980, bis: 0}, gs, as);
  assert.deepEqual([x.wish.artists, x.wish.without, x.wish.from, x.wish.to, x.reply], [['Chris Rea', 'Dire Straits'], ['Queen'], 1980, 2029, 'Gern.']);
  assert(D.answer({art: 'steuerung', aktion: 'loeschen'}, gs, as) === null && D.answer(null, gs, as) === null && D.answer('x', gs, as) === null);
  const of = D.bag(); let was = '';
  for (let i = 0; i < 40; i++) { const s = D.lead('more', of); assert(s && s !== was); was = s; }
  assert(D.opening({...D.wish({like: 'Chris Rea', artists: ['Sade'], heard: true})}, D.BY_ARTIST, false, of).includes('Chris Rea') && D.sorry(D.wish({like: 'X', heard: true}), true, of).startsWith('X habe ich nicht'));
  assert(D.question('Hallo "du"', [], here, 2, 20443, gs, as).includes("'du'"));
  // a word to every song: only what the data say
  const day = 20445, old = {...here, title: 'Lied (Remastered 2011)', year: 2011};
  assert(D.dated(here) && !D.dated(old) && !D.line(old, day).includes('| 2011') && D.line(here, day).includes('über 10 Mal gehört'));
  const lines = new Set();
  for (let i = 0; i < 40; i++) for (const s of [here, old]) { const n = D.note(s, s === here ? old : here, day, of); assert(n && !/undefined|null/.test(n), n); lines.add(n); }
  assert(lines.size > 8);
  for (let kind = 0; kind < 6; kind++) for (let i = 0; i < 8; i++) assert(!/undefined|null/.test(D.announce(kind, [here, old], 2, day, of)));
  assert.deepEqual([D.told(0, 4), D.told(1, 7, 0), D.told(1, 7, .9), D.told(2, 6)], [[1, 2, 3], [3, 6], [2, 5], []]);
  const around = new Set();
  for (let i = 0; i < 200; i++) { const t = D.framed('Es erschien 1984.', i % 2 ? here : old, day, of); assert(t.includes('Es erschien 1984.') && !/undefined|null/.test(t) && D.speakable(t) === t, t); around.add(t); }
  assert(around.size > 8);
  // how much the DJ asks: six an hour, forty a day, never more by pressing again
  let asks = [], sent = 0;
  const ask = t => { const l = D.asked(asks, t); if (l) { asks = l; sent++; } };
  for (let i = 0; i < 30; i++) ask(1e12 + i * 1000);
  assert(sent === D.ASKS_HOUR && !D.asked(asks, 1e12 + 3599000) && D.asked(asks, 1e12 + 36e5));
  for (let t = 1e12 + 36e5; t < 1e12 + 864e5; t += 6e4) ask(t);
  assert(sent === D.ASKS_DAY && D.asked('x', 5).length === 1);
  // quotas, and several texts in one recording
  const now = 1798142400000, daily = '{"quotaId": "GenerateRequestsPerDayPerProjectPerModel-FreeTier", "quotaValue": "10"}', min = '{"quotaId":"PerMinute","quotaDimensions":{"model":"m"},"quotaValue":"3"}', late = ',{"retryDelay":"34.07s"}';
  assert.deepEqual(D.quota(min + late, now), {id: 'PerMinute', value: '3', day: false, from: now + 35000});
  x = D.quota(min + ',' + daily + late, now); assert(x.day && x.value === '10' && x.from === now + 12 * 36e5 + 6e4, String(x.from - now)); // 9:01 in Berlin
  assert.equal(D.quota('<html>', now).from, now + 60000);
  const talk = (...len) => len.flatMap((n, i) => Array(n).fill(i % 2 ? .02 : .6)), three = [92, 42, 67];
  assert.deepEqual(D.cuts(talk(40, 9, 60, 30, 50, 28, 75), three), [[0, 113], [137, 193], [215, 292]]);
  assert(!D.cuts(talk(100, 30, 50, 9, 75), three) && !D.cuts(talk(40, 28, 60, 30, 50, 28, 75), three) && !D.cuts(talk(20, 40, 80, 8, 50, 40, 75), three) && !D.cuts(Array(50).fill(0), three));
  assert.deepEqual(D.levels(Float32Array.from({length: 1920}, (_, i) => i < 960 ? .5 : 0), 24000), [1, 0]);
  console.log('dj and loop ok');
}
{ // stories.js, the same cases as StoryLogic.java
  const L = require('./app/stories.js'), t = 'Tolles Lied ist ein Lied der britischen Band The Beispiele aus ihrem Album Weit weg. Es erschien am 3. Mai 1984 als Single und wurde ein Erfolg.';
  assert.deepStrictEqual(['Heroes (Remastered 2017)', 'Jezebel - Live', "(I Can't Get No) Satisfaction", 'Stay (feat. X)', 'Umbrella feat. Jay-Z', '1999', 'Live', 'Mond (From Film 2 Score)'].map(L.plain), ['Heroes', 'Jezebel', "(I Can't Get No) Satisfaction", 'Stay', 'Umbrella', '1999', 'Live', 'Mond']);
  assert(L.fits('Tolles Lied (Lied)', t, 'Tolles Lied', 'Beispiele') && !L.fits('Tolles Lied', t, 'Tolles Lied', 'Andere') && !L.fits('Tolles Lied', t, 'Anderes', 'The Beispiele'));
  assert(L.fits('Eins / Zwei', 'Eins und Zwei sind zwei Lieder der Band The Beispiele, die gemeinsam als Single erschienen.', 'Zwei', 'The Beispiele'));
  assert(!L.fits('Weit weg (Album)', 'Weit weg ist das zweite Studioalbum der Band The Beispiele. Es wurde 1984 veröffentlicht und enthält die Single Tolles Lied.', 'Weit weg', 'The Beispiele'));
  assert(L.fits('The Beispiele', 'The Beispiele waren eine britische Rockband aus Leeds, die 1980 gegründet wurde.', '', 'The Beispiele') && !L.fits('Beispiele', 'Beispiele sind Einzelfälle, die etwas verdeutlichen und erklären sollen, zum Glück.', '', 'The Beispiele'));
  assert(L.year(t) === 1984 && L.year('Die Band kommt aus Leeds.') === 0 && L.shorten('Erster Satz hier. '.repeat(10), 100).endsWith('hier.') && L.shorten('Wort '.repeat(100), 90).length <= 92);
  const s = {title: 'Tolles Lied', artist: 'The Beispiele', song: t + ' Produziert hat es Nile Rodgers, es handelt von einer langen Reise.', about: '', year: 1984};
  const ok = 'Dieses Stück kam Anfang Mai 1984 als Single auf den Markt. Am Pult saß damals Nile Rodgers, und das Ergebnis lief ziemlich gut.', era = '1984 liefen in Los Angeles die Olympischen Spiele, und der erste Macintosh kam in die Läden.';
  assert.strictEqual(L.why('entstehung', ok, s), ''); assert.strictEqual(L.why('zeit', era, s), '');
  for (const [a, x, w] of [['entstehung', ok.replace('1984', '1985'), 'Zahl'], ['entstehung', ok.replace('Nile Rodgers', 'Brian Eno'), 'Name'], ['entstehung', ok.replace('Mai', 'Juli'), 'Name'], ['inhalt', 'Zu kurz.', 'Länge'], ['quatsch', ok, 'Länge'], ['inhalt', ok.repeat(4), 'Länge'],
    ['inhalt', 'Hier geht es um eine Fahrt, und zwar so: „eins zwei drei vier fünf sechs sieben“, sehr schön gemacht.', 'Zitat'], ['inhalt', 'Tolles Lied ist ein Lied der britischen Band The Beispiele aus ihrem Album, und das hört man.', 'abgeschrieben'],
    ['kuenstler', 'Die Band hatte damals viel Ärger, es ging um Drogen und um allerlei Streit im Studio.', 'heikel'], ['zeit', '1984 war viel los auf der Welt, und deswegen schrieb die Band genau dieses Lied damals auf.', 'Zusammenhang'],
    ['zeit', '<b>' + era, 'Zeichen'], ['zeit', era + '\u202e', 'Zeichen'], ['zeit', era + ' Mehr auf www.beispiel.example', 'Zeichen']]) assert.strictEqual(L.why(a, x, s), w, x);
  assert.deepStrictEqual(L.keep([{art: 'entstehung', text: ok}, {art: 'inhalt', text: ok}, null, {art: 'zeit', text: era}, {art: 'zeit', text: era}], s).map(x => x.art), ['entstehung', 'zeit']);
  // the ways to a story, with stand-ins for the service, Wikipedia and Gemini
  (async () => {
    await new Promise(ok => setTimeout(ok, 1500)); // the hedged call below measures real time
    const run = async (service, gemini, songs = ['a', 'b'], kept = {}) => {
      const store = {'dj-stories': kept}, seen = {gemini: 0, wiki: 0, posts: []}, g = {console: {warn() {}}, URLSearchParams, AbortSignal, Date, JSON, setTimeout: f => setTimeout(f, 0), S: {gemini: 'k'}, StoryLogic: L, DjLogic: require('./app/djlogic.js'),
        Dj: {may: () => true, hurried: () => false}, Taste: {read: (k, d) => store[k] || d, write: (k, v) => { store[k] = v; }},
        Ext: {json: async (p, o) => { seen.posts.push([p, o.body]); return service(p, o.body); }}, geminiAsk: async (m, p) => { seen.gemini++; return gemini(p); },
        fetch: async u => { seen.wiki++; const q = new URL(u).searchParams.get('gsrsearch'); assert(!u.includes('Bearer')); return {ok: true, json: async () => ({query: {pages: q.startsWith('intitle:"Tolles Lied"') ? [{title: 'Tolles Lied', extract: s.song}] : []}})}; }};
      const got = await require('vm').runInNewContext(require('fs').readFileSync(__dirname + '/app/stories.js', 'utf8').replace(/^const StoryLogic = [\s\S]*?^\}\)\(\);$/m, '').replace(/^if \(typeof module.*$/m, '') + '\nStories', g).get(songs.map(id => ({id, title: id === 'b' ? 'Tolles Lied' : 'Nichts', artist: 'The Beispiele'})), () => true);
      return {got: {...got}, store, ...seen};
    };
    const fail = status => () => { throw Object.assign(Error('x'), {status}); }, wrote = () => ({lieder: [{nr: 1, fassungen: [{art: 'zeit', text: era}]}]});
    // half of the block is there: one request for the rest, its answer handed over, the key never
    const half = (p, b) => p.endsWith('antwort') ? {lieder: {b: {text: 'neu'}}} : {lieder: {a: {text: 'alt'}}, offen: ['b'], auftrag: {id: 'x', lieder: ['b'], text: 'P', schema: {}}};
    let r = await run(half, wrote);
    assert.deepStrictEqual([r.got, r.gemini, r.wiki, r.posts[1][1].auftrag], [{a: 'alt', b: 'neu'}, 1, 0, 'x']); assert(!JSON.stringify(r.posts).includes('"k"') && JSON.parse(r.posts[1][1].antwort).lieder.length === 1);
    // reserved for another device: nothing is asked here
    let n = 0; r = await run(() => n++ ? {lieder: {b: {text: 'vom anderen'}}} : {lieder: {}, offen: ['b']}, wrote, ['b']);
    assert.deepStrictEqual([r.got, r.gemini], [{b: 'vom anderen'}, 0]);
    // 429: told to the service, one try, an hour of rest
    r = await run((p, b) => p.endsWith('antwort') ? {lieder: {}} : half(p, b), fail(429));
    assert(r.gemini === 1 && r.posts[1][1].verweigert && !r.posts[1][1].antwort && r.store['dj-rest'] > Date.now() && r.got.a === 'alt');
    // no service: Wikipedia, one request, kept; what has no article is not asked again; later it is handed over without Gemini
    r = await run(fail(404), wrote);
    assert.deepStrictEqual([r.got, r.gemini, Object.keys(r.store['dj-stories'])], [{b: era}, 1, ['a', 'b']]);
    const again = await run(fail(404), wrote, ['a', 'b'], r.store['dj-stories']); assert.deepStrictEqual([again.got, again.gemini, again.wiki], [{b: era}, 0, 0]);
    const late = await run(half, wrote, ['a', 'b'], r.store['dj-stories']); assert(late.gemini === 0 && late.posts[1][1].antwort.includes('Macintosh') && !late.store['dj-stories'].b);
    // some are kept, some are missing: one request, what is kept stays; refused, nothing is lost
    const two = (p, b) => p.endsWith('antwort') ? {lieder: {}} : {lieder: {}, offen: ['a', 'b'], auftrag: {id: 'x', lieder: ['a', 'b'], text: 'P', schema: {}}}, mixed = {b: {x: [{art: 'zeit', text: era}], n: 1}};
    r = await run(two, () => ({lieder: [{nr: 1, fassungen: []}, {nr: 2, fassungen: [{art: 'inhalt', text: 'anders'}]}]}), ['a', 'b'], mixed);
    assert(r.gemini === 1 && r.posts[1][1].antwort.includes('Macintosh') && !r.posts[1][1].antwort.includes('anders') && !r.store['dj-stories'].b);
    r = await run(two, fail(429), ['a', 'b'], {b: {x: [{art: 'zeit', text: era}], n: 1}}); assert(r.posts[1][1].verweigert && !r.posts[1][1].antwort && r.store['dj-stories'].b);
    r = await run(fail(403), wrote); assert(!r.gemini && !r.wiki); // switched off there
    console.log('stories ok');
  })().catch(e => { console.error(e); process.exitCode = 1; });
  assert(L.prompt([s, {title: 'A', artist: 'B', song: '', about: '', year: 0}]).includes('Lied 2: A | B | ohne zeit') && L.search('Tolles "Lied"', 'X', '') === 'intitle:"Tolles  Lied" "X"' && L.keep('x', s).length === 0);
}
(async () => { // the own voice speaks alone: asked again until it is there, and still the one when the service is out of reach
  const store = {}, answers = [{status: 202}, Object.assign(Error('x'), {status: 429}), {status: 200, arrayBuffer: async () => 0}];
  let service = () => ({bereit: true, stimme: 'v', saetze: {weiter: ['Los.'], wunsch: []}}), asked = 0;
  const V = require('vm').runInNewContext(require('fs').readFileSync(__dirname + '/app/dj.js', 'utf8') + '\nVoice', {console: {warn() {}}, Date, setTimeout: f => setTimeout(f, 0), opt: () => 'own', S: {}, save() {}, Logic: {peak: () => []}, Taste: {read: (k, d) => store[k] || d, write: (k, v) => { store[k] = v; }},
    Ext: {base: 'x', json: async () => service(), ask: async () => { asked++; const a = answers.shift(); if (a instanceof Error) throw a; return a; }}});
  V.audio = () => ({decodeAudioData: async () => ({duration: 1, sampleRate: 100, getChannelData: () => []})});
  assert.equal(await V.offered(), 'v'); assert.equal(V.fixed('weiter', (k, ...l) => l[0]), 'Los.'); assert.equal(V.fixed('wunsch', () => 'x') + V.fixed('', () => 'x'), '');
  assert.equal(await V.own('Satz', false, () => true), null); assert.equal((await V.own('Satz', true, () => true)).ms, 1000); assert.equal(asked, 3);
  assert.equal(await V.own('Vorbei', true, () => false), null); assert.equal(asked, 3);
  service = () => { throw Error('away'); }; V.offer = {}; assert.equal(await V.offered(), 'v');
  service = () => { throw Object.assign(Error('off'), {status: 403}); }; V.offer = {}; assert.equal(await V.offered(), '');
  console.log('own voice ok');
})().catch(e => { console.error(e); process.exit(1); });
(async () => { // the hedged Gemini call
  const after = (ms, v, bad) => s => new Promise((ok, no) => { const t = setTimeout(() => (bad ? no : ok)(v), ms); s.addEventListener('abort', () => { clearTimeout(t); aborted.push(v); }); });
  let aborted = [];
  assert.equal(await L.firstGood([after(100, 'a'), after(10, 'b')], 20), 'b'); assert.deepEqual(aborted, ['a', 'b']); // the second one joined and won, the first is aborted
  const t = Date.now(); assert.equal(await L.firstGood([after(5, {status: 500}, true), after(5, 'c')], 10000), 'c'); assert(Date.now() - t < 2000, 'a failure does not wait');
  await assert.rejects(L.firstGood([after(5, {status: 429}, true), after(5, {status: 500}, true)], 1), {status: 429});
  await assert.rejects(L.firstGood([after(5, {status: 403}, true), after(50, 'd')], 1), {status: 403});
  const c = new AbortController(); setTimeout(() => c.abort(), 5); await assert.rejects(L.firstGood([after(100, 'e')], 1, c.signal), /stopped/);
  console.log('quick gemini ok');
})().catch(e => { console.error(e); process.exit(1); });

// video: intro, recap and end credits; "ends at"; the file that a subtitle download brought
assert.deepStrictEqual(L.partAction('Intro', 'button', 90, 3000, false), {do: 'skip', go: false});
assert.deepStrictEqual(L.partAction('Recap', 'auto', 90, 3000, false), {do: 'skip', go: true});
assert.deepStrictEqual(L.partAction('Outro', 'auto', 3000, 3000, true), {do: 'next', go: true});
assert.deepStrictEqual(L.partAction('Outro', 'auto', 2800, 3000, true), {do: 'skip', go: true}); // a scene after the credits
assert.strictEqual(L.partAction('Outro', 'button', 3000, 3000, false), null);
assert.strictEqual(L.partAction('Outro', 'off', 3000, 3000, true), null);
assert.strictEqual(L.endsAt(new Date(2026, 0, 1, 22, 0).getTime(), 3600, 1.5), '22:40');
const stm = (Type, Index, o) => ({Type, Index, ...o}), old = [stm('Audio', 1, {DisplayTitle: 'DE'}), stm('Subtitle', 2, {IsExternal: true, Path: '/a.srt'})];
assert.deepStrictEqual(L.newSub(old, [stm('Subtitle', 0, {IsExternal: true, Path: '/b.srt'}), stm('Subtitle', 3, {IsExternal: true, Path: '/a.srt'}), stm('Audio', 2, {DisplayTitle: 'DE'})], 1), {sub: 0, audio: 2});
assert.strictEqual(L.newSub(old, old, 1), null);
console.log('video parts ok');
