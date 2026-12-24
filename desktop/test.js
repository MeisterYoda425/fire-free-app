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
  assert.equal(await L.first([bad, slow, good], 20), 'good'); assert.equal(await L.first([slow, bad], 20), 'slow');
  await assert.rejects(L.first([bad, bad], 20), /503/); await assert.rejects(L.first([key, good], 20), /key/);
  assert.deepEqual(L.identity('Heat (1995)'), {Name: 'Heat', Year: 1995}); assert.deepEqual(L.identity(' 1917 '), {Name: '1917'}); assert.deepEqual(L.identity('tt1375666'), {ProviderIds: {Imdb: 'tt1375666'}});
  for (const t of ['Movie', 'Series', 'Episode', 'Season']) assert(L.fields(L.itemSpec(t)).every(f => f.type === 'h' || f.key && f.label && f.type), t);
  assert(L.freeQuery('Jazz OR "x") bär').startsWith('(jazz or x bär) AND (')); assert.equal(L.freeKind('VBR MP3, 24bit Flac'), 'FLAC'); assert.equal(L.freeKind('Text'), '');
  assert.equal(L.freeArt({files: [{name: 'a.png', source: 'derivative', size: 9}, {name: 'b.jpg', source: 'original', size: '900'}, {name: 'Cover.jpg', source: 'original', size: '5'}]}), 'Cover.jpg'); assert.equal(L.freeArt(), undefined);
  assert(L.freeArtist('ProleteR April Showers').startsWith('(creator:"proleter april"^40 OR creator:"april showers"^40 OR creator:"proleter"^10')); assert.equal(L.freeArtist('jazz'), '');
  assert(L.freeHit('Jack Johnson Banana Pancakes', 'Jack Johnson', 'Banana Pancakes >')); assert(!L.freeHit('Jack Johnson', 'Jack Johnson', 'Jack')); assert(!L.freeHit('Jack Johnson Banana', 'Jack Johnson', 'Better Together'));
  assert.deepEqual(L.freeTracks([{name: 'b.mp3'}, {name: 'a.flac', format: '24bit Flac'}, {name: 'c.flac', format: 'Flac'}]).map(f => f.name), ['c.flac']);
  assert.equal(L.freeTitle({name: 'd/A_-_01_-_Song.ogg'}, 'a'), 'Song');
  console.log('logic ok');
})();
