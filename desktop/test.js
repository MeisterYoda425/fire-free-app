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

const ep = (Id, SeriesId, d) => ({Id, SeriesId, UserData: {LastPlayedDate: d}});
assert.deepStrictEqual(L.merge([ep('r1', 'A', '2026-01-01'), ep('r2', undefined, '2026-01-05')], [ep('n1', 'A'), ep('n2', 'B')], {A: '2026-01-09', B: '2026-01-03'}, 9).map(i => i.Id), ['n1', 'r2', 'n2']);
assert.strictEqual(L.merge([ep('r1', 'A', 'x')], [ep('n1', 'A')], {A: 'x'}, 9)[0].Id, 'r1');

const s = L.shuffle([1, 2, 3, 4, 5].map(i => ({Id: 's' + i})), ['s1', 's2']).map(i => i.Id);
assert.deepStrictEqual([...s].sort(), ['s1', 's2', 's3', 's4', 's5']); assert.deepStrictEqual(s.slice(3).sort(), ['s1', 's2']);

assert.strictEqual(L.noKey('/v/master.m3u8?ApiKey=abc&x=1'), '/v/master.m3u8?x=1'); assert.strictEqual(L.noKey('/v?x=1&api_key=abc'), '/v?x=1'); assert.strictEqual(L.noKey('/v?x=1&ApiKey=a&y=2'), '/v?x=1&y=2');
assert.strictEqual(L.noKey('/v?api_key=abc'), '/v');
const ma = L.m3u8('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS="hvc1.1,mp4a.40.2"\nmain.m3u8?ApiKey=q&a=1\n', 'http://h/videos/1/master.m3u8'); assert.deepStrictEqual([ma.codecs, ma.url], ['hvc1.1,mp4a.40.2', 'http://h/videos/1/main.m3u8?a=1']);
const me = L.m3u8('#EXTM3U\n#EXT-X-MAP:URI="hls1/main/-1.mp4?ApiKey=q"\n#EXTINF:6.0,\nhls1/main/0.mp4\n#EXTINF:3.5, nodesc\nhls1/main/1.mp4\n#EXT-X-ENDLIST', 'http://h/videos/1/main.m3u8');
assert.deepStrictEqual([me.init, me.segs.length, me.segs[1].start, me.duration], ['http://h/videos/1/hls1/main/-1.mp4', 2, 6, 9.5]);
assert.strictEqual(L.time(3725), '1:02:05'); assert.strictEqual(L.time(65.9), '1:05');
for (const [i, o] of Object.entries({'192.0.2.5:8096': 'http://192.0.2.5:8096', 'https://a.example/jelly/': 'https://a.example/jelly', 'http://a.example/web/index.html': 'http://a.example', ' ': '', 'http://': ''})) assert.strictEqual(L.server(i), o);
const st = [{Type: 'Audio', Index: 1, Language: 'ger', IsDefault: true}, {Type: 'Audio', Index: 2, Language: 'eng'}, {Type: 'Subtitle', Index: 3, Language: 'ger', IsForced: true}, {Type: 'Subtitle', Index: 4, Language: 'eng'}, {Type: 'Subtitle', Index: 5, Language: 'deu'}];
const tr = (audio, subs, subLang) => Object.values(L.tracks(st, {audio, subs, subLang}, 1, 4)).join();
assert.deepStrictEqual([tr('', '', ''), tr('en', '', ''), tr('ja', 'off', ''), tr('', 'forced', ''), tr('en', 'forced', ''), tr('', 'always', 'de'), tr('en', 'always', 'fr')], ['1,4', '2,4', '1,-1', '1,3', '2,-1', '1,5', '2,-1']);
console.log('logic ok');
