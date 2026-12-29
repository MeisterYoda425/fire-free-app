'use strict';
// Menus on songs, albums and films, playlists, mixes, the sound journey, radio stations and "play on another device"
const failed = () => toast('Das hat nicht geklappt.'), q = encodeURIComponent, TRACKS = '&fields=Genres,Chapters';
const songs = (query, scope = '') => api(`/Items?userId=${S.user}&recursive=true&includeItemTypes=Audio${TRACKS}&${query}${scope}`).then(r => r.Items);
/** Runs a change on the server; true when it worked. */
const change = async (method, path, ok, body) => { try { const r = await api(path, {method, body}); if (ok) toast(ok); return r || true; } catch { failed(); return false; } };

/** The songs of an album, artist or playlist. */
const tracksOf = i => i.Type === 'Playlist' ? api(`/Playlists/${i.Id}/Items?userId=${S.user}${TRACKS}`).then(r => r.Items.filter(t => t.Type === 'Audio')) : i.Type === 'MusicArtist' ? songs(`artistIds=${i.Id}&limit=500&${byName}`) : i.Type === 'Audio' ? Promise.resolve([i]) : songs(`parentId=${i.Id}&sortBy=ParentIndexNumber,IndexNumber,SortName`);
async function setFav(i, on) { if (await change(on ? 'POST' : 'DELETE', `/UserFavoriteItems/${i.Id}?userId=${S.user}`, on ? 'Zu Favoriten hinzugefügt' : 'Aus Favoriten entfernt')) i.UserData = {...i.UserData, IsFavorite: on}; }
const favRow = i => { const on = !!(i.UserData || {}).IsFavorite; return [on ? 'Aus Favoriten entfernen' : 'Zu Favoriten hinzufügen', () => setFav(i, !on)]; };
async function radio(i) {
  toast('Radio wird gestartet …');
  const r = await api(`/Items/${i.Id}/InstantMix?userId=${S.user}&limit=100${TRACKS}`).catch(() => null);
  r && r.Items.length ? Music.start(r.Items, 0) : toast('Dafür gibt es kein Radio.');
}
const trackActions = t => [t.Type === 'MusicVideo' && ['Video ansehen', () => { const l = Music.list.filter(x => x.Type === 'MusicVideo'), k = l.indexOf(t); if (Music.t === t) Music.pause(); Video.queue(k < 0 ? [t] : l, Math.max(0, k)); }], ['Als Nächstes abspielen', () => Music.add([t], true)], ['Zur Warteschlange hinzufügen', () => Music.add([t])], t.AlbumId && ['Zum Album', () => open({Id: t.AlbumId})],
  ...(t.ArtistItems || []).slice(0, 4).map(a => [t.ArtistItems.length > 1 ? 'Zu ' + a.Name : 'Zum Künstler', () => open(a)]), favRow(t), ['Zur Playlist hinzufügen', () => toPlaylist([t.Id])], ['Radio starten', () => radio(t)], Offline.row([t]), Admin.is && t.Type === 'Audio' && ['Angaben bearbeiten', () => Admin.details(t)]];
/** Specials only if there is nothing else, as on the TV. */
async function anyEpisode(id) {
  const l = await episodes(id).catch(() => null); if (!l) return failed();
  const real = l.filter(e => e.ParentIndexNumber > 0), pool = real.length ? real : l;
  pool.length ? Video.play(pool[Math.floor(Math.random() * pool.length)], 0) : toast('Hier ist noch keine Folge.');
}
/** Menu of anything with a cover: right click on a card, or the dots on its page. */
async function itemMenu(i) {
  const edit = await Admin.allowed() && ['Bearbeiten', () => Admin.edit(i)];
  const u = i.UserData || {}, music = /^(MusicAlbum|MusicArtist|Playlist)$/.test(i.Type), all = f => async () => { const l = await tracksOf(i).catch(() => null); l ? f(l) : failed(); };
  if (i.Type === 'Audio') return menu(i.Name, by(i), trackActions(i));
  if (music) return menu(i.Name, sub(i), [['Abspielen', all(l => Music.start(l, 0))], ['Zufällig abspielen', all(l => Music.start(l, 0, true))], ['Als Nächstes abspielen', all(l => Music.add(l, true))], ['Zur Warteschlange hinzufügen', all(l => Music.add(l))],
    favRow(i), i.Type !== 'Playlist' && ['Zur Playlist hinzufügen', all(l => toPlaylist(l.map(t => t.Id)))], ['Offline speichern', all(l => Offline.add(l))], ['Radio starten', () => radio(i)], i.Type !== 'Playlist' && edit,
    i.Type === 'Playlist' && edit && ['Bild ändern', () => Admin.pictures(i)],
    i.Type === 'Playlist' && ['Umbenennen', () => enter('Playlist umbenennen', {value: i.Name, yes: 'Umbenennen'}, async n => { if (await change('POST', '/Playlists/' + i.Id, 'Umbenannt', {Name: n})) route(); })],
    i.Type === 'Playlist' && ['Playlist löschen', () => ask(`„${i.Name}“ löschen?`, 'Die Playlist wird vom Server gelöscht. Die Lieder selbst bleiben. Das lässt sich nicht rückgängig machen.', 'Löschen', async () => { if (await change('DELETE', '/Items/' + i.Id, 'Playlist gelöscht')) { pages.ix = null; location.hash.includes(i.Id) ? location.hash = '#/music/Playlists' : route(); } }), 'bad']]);
  if (!/^(Movie|Series|Episode|MusicVideo|Video|BoxSet)$/.test(i.Type)) return open(i);
  if (i.Type === 'BoxSet') return edit ? menu(i.Name, 'Sammlung', [['Öffnen', () => open(i)], edit]) : open(i);
  const seen = on => async () => { if (await change(on ? 'POST' : 'DELETE', `/UserPlayedItems/${i.Id}?userId=${S.user}`, on ? 'Als gesehen markiert' : 'Als ungesehen markiert')) route(); };
  menu(i.SeriesName || i.Name, i.SeriesName ? sub(i) : String(i.ProductionYear || ''), [[at(i) ? 'Fortsetzen' : 'Abspielen', () => playNow(i)], at(i) > 0 && ['Von vorn', () => Video.play(i, 0)], i.Type === 'Series' && ['Zufällige Folge', () => anyEpisode(i.Id)], i.Type !== 'MusicVideo' && ['Details', () => open(i.Type === 'Episode' ? {Id: i.SeriesId} : i)],
    favRow(i), /^(Movie|Series)$/.test(i.Type) && [u.Likes ? 'Von der Merkliste nehmen' : 'Merken', async () => { if (await setLater(i, !u.Likes)) route(); }], u.Played ? ['Als ungesehen markieren', seen(false)] : ['Als gesehen markieren', seen(true)],
    at(i) > 0 && ['Aus Weiterschauen entfernen', async () => { if (await change('POST', `/UserItems/${i.Id}/UserData?userId=${S.user}`, 'Aus Weiterschauen entfernt', {PlaybackPositionTicks: 0})) route(); }],
    i.Type === 'Series' ? Auto.row(i) : Films.row(i), i.Type !== 'Series' && ['Abspielen auf …', () => Remote.pick([i.Id], at(i))], edit && /^(Movie|Series)$/.test(i.Type) && ['Zur Sammlung hinzufügen', () => toCollection(i)],
    edit && i.inSet && ['Aus dieser Sammlung nehmen', () => ask(`„${i.Name}“ herausnehmen?`, `Der Titel verschwindet für alle Benutzer aus „${i.inSet.Name}“. Er selbst bleibt auf dem Server.`, 'Herausnehmen', async () => { if (await change('DELETE', `/Collections/${i.inSet.Id}/Items?ids=${i.Id}`, 'Herausgenommen')) route(); }), 'bad'], edit]);
}
/** "Merkliste" is Jellyfin's like, as on phone and TV. */
const setLater = (i, on) => change(on ? 'POST' : 'DELETE', `/UserItems/${i.Id}/Rating?userId=${S.user}${on ? '&likes=true' : ''}`, on ? 'Gemerkt' : 'Von der Merkliste genommen');

async function toCollection(i) {
  const l = await items(`includeItemTypes=BoxSet&${byName}`).catch(() => null); if (!l) return failed();
  menu('Zur Sammlung hinzufügen', i.Name, [['Neue Sammlung', () => enter('Neue Sammlung', {hint: 'Name der Sammlung', yes: 'Erstellen'}, n => change('POST', `/Collections?name=${encodeURIComponent(n)}&ids=${i.Id}`, `„${n}“ erstellt`)), 'ok'],
    ...l.map(b => [b.Name, () => change('POST', `/Collections/${b.Id}/Items?ids=${i.Id}`, `Zu „${b.Name}“ hinzugefügt`)])]);
}
async function toPlaylist(ids) {
  const fresh = () => enter('Neue Playlist', {hint: 'Name der Playlist', yes: 'Erstellen'}, async n => { const r = await change('POST', '/Playlists', null, {Name: n, UserId: S.user, MediaType: 'Audio', Ids: ids.slice(0, 100)}); if (r && await into(r.Id, ids.slice(100))) { pages.ix = null; toast(`„${n}“ erstellt`); if (location.hash.includes('Playlists')) route(); } });
  const into = async (id, l) => { for (let k = 0; k < l.length; k += 100) if (!await change('POST', `/Playlists/${id}/Items?userId=${S.user}&ids=${l.slice(k, k + 100)}`)) return false; return true; };
  if (!ids.length) return fresh();
  const l = await items('includeItemTypes=Playlist&sortBy=DateLastContentAdded&sortOrder=Descending').catch(() => null);
  if (!l) return failed();
  menu('Zur Playlist hinzufügen', '', [['Neue Playlist', fresh, 'ok'], ...l.map(p => [p.Name, async () => { if (await into(p.Id, ids)) toast(`Zu „${p.Name}“ hinzugefügt`); }])]);
}
async function trackInfo(t) {
  const i = await api(`/Items/${t.Id}?userId=${S.user}`).catch(() => null), m = i && (i.MediaSources || [])[0], a = m && m.MediaStreams.find(s => s.Type === 'Audio');
  if (!i) return failed();
  const l = [['Album', i.Album], ['Jahr', i.ProductionYear], ['Genre', (i.Genres || []).join(', ')], ['Dauer', Logic.time((i.RunTimeTicks || 0) / TICKS)], ['Format', a && a.Codec.toUpperCase()], ['Bitrate', a && a.BitRate && Math.round(a.BitRate / 1000) + ' kbit/s'], ['Abtastrate', a && a.SampleRate && (a.SampleRate / 1000).toString().replace('.', ',') + ' kHz' + (a.BitDepth ? ' · ' + a.BitDepth + ' Bit' : '')], ['Kanäle', a && a.Channels], ['Dateigröße', m && m.Size && (m.Size / 1048576).toFixed(1).replace('.', ',') + ' MB'], ['Wiedergaben', (i.UserData || {}).PlayCount]];
  panel(i.Name, h('div', {className: 'rows'}, ...l.filter(x => x[1]).map(([n, v]) => h('div', {className: 'set'}, h('span', {}, n), h('span', {className: 'val'}, v)))));
}
const sleepMenu = () => menu('Einschlaftimer', sleep.end ? `Hält am Ende des ${sleep.end === 'album' ? 'Albums' : 'Titels'} an` : sleep.min ? `Hält in ${Math.ceil((sleep.at - Date.now()) / 60000)} Min. an` : 'Hält Musik und Video an', [['Ende des Titels', () => { sleep(0); sleep.end = true; toast('Pausiert am Ende des Titels'); }], !Video.v && Music.t && Music.t.AlbumId && ['Ende des Albums', () => { sleep(0); sleep.end = 'album'; toast('Pausiert am Ende des Albums'); }], ...[15, 30, 45, 60, 90].map(m => [m + ' Minuten', () => { sleep(m); toast(`Pausiert in ${m} Minuten`); }]), (sleep.min || sleep.end) && ['Timer ausschalten', () => { sleep(0); toast('Der Timer ist aus.'); }, 'bad']]);

// ------------------------------------------------------------------ mixes (the same as on the phone, PhoneAlbum.java)
const decade = y => ['years=' + Array.from({length: 10}, (_, k) => y + k) + '&sortBy=Random&limit=100'];
const MIXES = [['Lieblingssongs', 'Deine Favoriten', 'filters=IsFavorite&sortBy=DateCreated&sortOrder=Descending&limit=500', '#7A3BD6', '#E07ACF'], ['Meistgehört', 'Deine Dauerbrenner', 'filters=IsPlayed&sortBy=PlayCount&sortOrder=Descending&limit=100', '#E0503A', '#F2A65A'], ['Neu hinzugefügt', 'Frisch in deiner Sammlung', 'sortBy=DateCreated&sortOrder=Descending&limit=100', '#1E8C6E', '#7ED6B5'],
  ['Nie gehört', 'Entdecke deine eigene Musik', 'filters=IsUnplayed&sortBy=Random&limit=100', '#2B5BE0', '#8FB0F5'], ['Zufallsmix', '100 Lieder, jedes Mal neu', 'sortBy=Random&limit=100', '#8A2BE0', '#E07ACF'], ['Vergessene Perlen', 'Lange nicht mehr gehört', 'filters=IsPlayed&sortBy=DatePlayed&sortOrder=Ascending&limit=100', '#5A6270', '#B8C0CC'],
  ['60er', 'Sechziger-Mix', ...decade(1960), '#C97A1E', '#F0C36A'], ['70er', 'Siebziger-Mix', ...decade(1970), '#B5562B', '#E8A06A'], ['80er', 'Achtziger-Mix', ...decade(1980), '#D02E7A', '#6A3BD6'], ['90er', 'Neunziger-Mix', ...decade(1990), '#1E9AD0', '#7A3BD6'], ['2000er', 'Nullerjahre-Mix', ...decade(2000), '#2BB07A', '#1E6BD0'], ['2010er', 'Zehnerjahre-Mix', ...decade(2010), '#E0A82B', '#E0503A'], ['2020er', 'Das Neueste', ...decade(2020), '#00A8A8', '#8A2BE0']];
const tile = (name, note, [a, b], run) => { const e = h('button', {className: 'tile', onclick: run}, h('b', {}, name), h('small', {}, note)); e.style.background = `linear-gradient(135deg,${a},${b})`; return e; };
const strip = (title, list) => list.length ? h('section', {className: 'row'}, h('h2', {}, title), h('div', {className: 'scroll tiles'}, ...list)) : null;

const dur = l => { const m = Math.round(l.reduce((x, t) => x + (t.RunTimeTicks || 0), 0) / TICKS / 60); return m ? length(m) : ''; };
let dragged = -1; // the row being dragged
/** Makes a song row movable with the mouse; `move(from, to)` runs on the drop. */
const dragRow = (e, i, move) => Object.assign(e, {draggable: true, ondragstart: x => { dragged = i; x.dataTransfer.effectAllowed = 'move'; }, ondragover: x => { x.preventDefault(); e.classList.add('over'); }, ondragleave: () => e.classList.remove('over'), ondrop: x => { x.preventDefault(); e.classList.remove('over'); if (dragged >= 0) move(dragged, i); dragged = -1; }});
const trackList = (l, numbered, extra, from) => h('div', {className: 'tracks'}, ...l.map((t, k) => trackRow(t, () => from ? Music.playFrom(from, l, k) : Music.start(l, k), numbered ? t.IndexNumber || k + 1 : null, extra && extra(t))));

/** Remembers how a playlist is shuffled; its button on an open page follows. */
const keepMode = (id, m) => { if (!id) return; S.mixOf = {...S.mixOf, [id]: m}; save(); dispatchEvent(new Event('ff-mode')); };
/** Like Spotify's: in order, shuffled, Smart Shuffle. Applies at once when the playlist is playing. */
function modeButton(id) {
  const NAMES = ['Zufall aus', 'Zufall an', 'Smart Shuffle: passende Lieder kommen dazu'], now = () => (S.mixOf || {})[id] || 0;
  const b = icon('shuffle', '', () => { const m = (now() + 1) % 3; keepMode(id, m); if (Music.source === id && Music.t) Music.setMode(m); toast(NAMES[m]); });
  const draw = () => { setIcon(b, now() === 2 ? 'smart' : 'shuffle', NAMES[now()]); b.classList.toggle('on', now() > 0); };
  const follow = () => b.isConnected ? draw() : removeEventListener('ff-mode', follow);
  draw(); addEventListener('ff-mode', follow);
  return b;
}

/** Sheet for the sound journey: mood, energy, decades, length. */
function journeyPanel() {
  const w = {mood: 'Gute Laune', min: 60, years: new Set()}, moods = Object.keys(Logic.MOODS), power = h('input', {type: 'range', min: 0, max: 100, value: 65, ariaLabel: 'Energie', oninput: () => fillBar(power)});
  const chips = (list, on, run) => { const b = h('div', {className: 'head'}); const draw = () => b.replaceChildren(...list.map(([v, t]) => pill(t, () => { run(v); draw(); }, on(v)))); draw(); return b; };
  fillBar(power);
  const d = panel('Klang-Reise', h('p', {}, 'Stellt aus deiner Musik eine Reise zusammen, die langsam Fahrt aufnimmt.'),
    h('h3', {}, 'Stimmung'), chips(moods.map(m => [m, m]), m => w.mood === m, m => { w.mood = m; power.value = Logic.MOODS[m][0] * 100; fillBar(power); }), h('h3', {}, 'Energie'), h('div', {className: 'line'}, 'Sanft', power, 'Kraftvoll'),
    h('h3', {}, 'Zeitraum'), chips([1960, 1970, 1980, 1990, 2000, 2010, 2020].map(y => [y, (y < 2000 ? y - 1900 : y) + 'er']), y => w.years.has(y), y => w.years.has(y) ? w.years.delete(y) : w.years.add(y)), h('h3', {}, 'Länge'), chips([[30, '30 Min.'], [60, '1 Std.'], [120, '2 Std.']], m => w.min === m, m => { w.min = m; }),
    h('div', {className: 'head'}, pill('Reise starten', async () => {
      d.close(); toast('Klang-Reise wird zusammengestellt …');
      const y = [...w.years].flatMap(x => Array.from({length: 10}, (_, k) => x + k)), pool = await songs('sortBy=Random&limit=600' + (y.length ? '&years=' + y : ''), await musicScope()).catch(() => null);
      if (!pool) return failed();
      const l = Logic.journey(pool, w.mood, power.value / 100, w.min);
      if (l.length < 5) return toast('Dazu gibt es nicht genug Musik. Wähle weniger Zeiträume.');
      Music.start(l, 0); Music.journey = true;
    }, true, 'play')));
}

// ------------------------------------------------------------------ radio stations (radio-browser.info, the open list the phone uses too)
const station = s => ({Id: s.stationuuid, Type: 'Radio', url: s.url_resolved || s.url, Name: s.name.trim(), Artists: [[s.countrycode, s.tags.split(',').slice(0, 2).join(', ')].filter(Boolean).join(' · ')]});
function radioPage() {
  const out = h('div'), box = h('input', {type: 'search', className: 'field', placeholder: 'Sender suchen, z. B. Jazz oder NDR', ariaLabel: 'Sender suchen'}), favs = () => S.stations || [];
  const line = t => { const b = trackRow(t, () => Music.start([t], 0), null, [[favs().some(x => x.Id === t.Id) ? 'Aus Favoriten entfernen' : 'Zu Favoriten hinzufügen', () => { S.stations = favs().some(x => x.Id === t.Id) ? favs().filter(x => x.Id !== t.Id) : [...favs(), t]; save(); show(); }]], true); return b; };
  let found = [], wait, n = 0;
  const show = () => out.replaceChildren(...[favs().length && h('section', {}, h('h2', {}, 'Deine Sender'), ...favs().map(line)), h('section', {}, h('h2', {}, box.value.trim() ? 'Gefunden' : 'Beliebt in Deutschland'), ...(found.length ? found.map(line) : [h('p', {className: 'mute'}, 'Keine Sender gefunden.')]))].filter(Boolean));
  const find = async () => {
    const g = ++n, t = box.value.trim();
    try {
      const get = x => fetch('https://all.api.radio-browser.info/json/stations/search?order=clickcount&reverse=true&limit=60&hidebroken=true&' + x, {signal: AbortSignal.timeout(12000)}).then(r => r.json());
      const l = (t ? await Promise.all([get('name=' + q(t)), get('tag=' + q(t.toLowerCase()))]) : [await get('countrycode=DE')]).flat(), seen = new Set();
      if (g !== n) return;
      found = l.filter(s => s.name.trim() && !/\.(m3u8?|pls)(\?|$)/i.test(s.url_resolved || s.url) && !seen.has(s.stationuuid) && seen.add(s.stationuuid)).map(station);
    } catch { if (g !== n) return; found = []; toast('Die Senderliste ist gerade nicht erreichbar.'); }
    show();
  };
  box.oninput = () => { clearTimeout(wait); wait = setTimeout(find, 350); };
  find();
  return [box, out];
}

// ------------------------------------------------------------------ another device plays, this one is the remote control
const Remote = {
  devices: () => api(`/Sessions?controllableByUserId=${S.user}&activeWithinSeconds=960`).then(l => l.filter(s => s.SupportsRemoteControl && s.DeviceId !== S.device)),
  async pick(ids, from = 0, then) {
    const l = await this.devices().catch(() => null);
    if (!l) return failed();
    menu('Abspielen auf …', l.length ? '' : 'Gerade ist kein anderes Gerät erreichbar. Öffne Fire Free oder Jellyfin auf dem Gerät.', l.map(s => [`${s.DeviceName} · ${s.Client}`, async () => {
      if (!await change('POST', `/Sessions/${s.Id}/Playing?playCommand=PlayNow&itemIds=${ids}&startPositionTicks=${Math.round(from * TICKS)}`, 'Wird gestartet …')) return;
      if (then) then();
      this.show(s.Id);
    }]));
  },
  async choose(all) {
    const l = await this.devices().catch(() => null);
    if (!l) return failed();
    if (l.length === 1 && !all) return this.show(l[0].Id);
    menu('Fernbedienung', l.length ? '' : 'Gerade ist kein anderes Gerät erreichbar.', l.map(s => [`${s.DeviceName} · ${s.NowPlayingItem ? s.NowPlayingItem.Name : 'es läuft nichts'}`, () => this.show(s.Id)]));
  },
  show(id) {
    const send = (path, body) => change('POST', `/Sessions/${id}/${path}`, null, body), cmd = (Name, Arguments = {}) => send('Command', {Name, Arguments});
    // what the device does, guessed between two reports; right after a click its old report does not count
    let at = 0, since = 0, run = 0, paused = true, item = null, mine = 0, held = false, tick = 0;
    const now = () => performance.now(), pos = () => Math.min(run, at + (paused ? 0 : (now() - since) / 1000)), set = x => { at = Math.max(0, Math.min(run, x)); since = now(); mine = now() + 2500; draw(); };
    let later, louder, fr = null;
    const still = h('canvas', {width: 512, hidden: true});
    const seek = x => { set(x); clearTimeout(later); later = setTimeout(() => send('Playing/Seek?seekPositionTicks=' + Math.round(at * TICKS)), 250); }; // several quick clicks are one jump
    const toggle = () => { if (!item) return; const to = !paused; set(pos()); paused = to; draw(); send('Playing/' + (to ? 'Pause' : 'Unpause')); };
    const art = h('div', {className: 'pic'}), name = h('h3'), sub = h('p'), t0 = h('span', {className: 'time'}), t1 = h('span', {className: 'time'}), go = icon('play', 'Abspielen oder Pause', toggle), tracks = h('div', {className: 'line'});
    go.classList.add('go');
    const bar = h('input', {type: 'range', min: 0, max: 1, step: 'any', value: 0, ariaLabel: 'Position', oninput: () => { held = true; fillBar(bar); t0.textContent = Logic.time(bar.value * run); if (fr) fr.at(still, bar.value * run); }, onchange: () => { held = false; if (fr) setTimeout(() => { if (!held && fr) { fr.rest(); still.hidden = true; } }, 1500); seek(bar.value * run); }});
    const vol = h('input', {type: 'range', min: 0, max: 100, value: 50, ariaLabel: 'Lautstärke', oninput: () => { fillBar(vol); mine = now() + 2500; clearTimeout(louder); louder = setTimeout(() => cmd('SetVolume', {Volume: vol.value}), 150); }});
    const keys = h('div', {className: 'keys'}, icon('prev', 'Zurück', () => send('Playing/PreviousTrack')), icon('back10', '10 Sekunden zurück', () => seek(pos() - 10)), go, icon('fwd10', '10 Sekunden vor', () => seek(pos() + 10)), icon('next', 'Weiter', () => send('Playing/NextTrack')));
    // arrows for the TV: by themselves while nothing plays, else on demand
    let can = false, arrows = false;
    const way = (n, label, k) => { const b = icon(n, label, () => cmd(k)); b.classList.add(k); return b; };
    const pad = h('div', {className: 'pad', hidden: true}, way('up', 'Hoch', 'MoveUp'), way('up', 'Links', 'MoveLeft'), h('button', {className: 'ok', onclick: () => cmd('Select')}, 'OK'), way('up', 'Rechts', 'MoveRight'), way('up', 'Runter', 'MoveDown'), h('button', {className: 'pill Back', onclick: () => cmd('Back')}, 'Zurück'),
      h('button', {className: 'pill Text', title: 'Text für den Fernseher eintippen', onclick: () => enter('Am Fernseher eintippen', {hint: 'z. B. ein Filmtitel', max: 200, yes: 'Senden'}, t => cmd('SendString', {String: t}))}, 'Text'));
    const here = pill('Hierher holen', async () => { // goes on where the other device is
      const i = item, t = pos(); if (!i) return;
      const x = await api(`/Items/${i.Id}?userId=${S.user}`).catch(() => null); if (!x) return toast('Das hat nicht geklappt.');
      send('Playing/Stop'); d.close();
      if (i.MediaType === 'Video') Video.play(x, t); else { Music.start([x], 0); Music.a.currentTime = t; }
    });
    const cross = pill('Steuerkreuz', () => { arrows = !arrows; shape(); }), shape = () => { const on = can && (arrows || !item); pad.hidden = !on; art.hidden = !item || on; cross.hidden = !can || !item; cross.classList.toggle('on', on); };
    const d = panel('Fernbedienung', pad, art, name, sub, h('div', {className: 'line'}, t0, bar, t1), keys, h('div', {className: 'line center'}, icon('quiet', 'Leiser', () => cmd('VolumeDown')), vol, h('span', {className: 'mute'}, 'Lautstärke'), icon('loud', 'Lauter', () => cmd('VolumeUp'))), tracks,
      h('div', {className: 'head'}, cross, here, pill('Anderes Gerät', async () => { d.close(); this.choose(true); }), pill('Stopp', () => send('Playing/Stop')), pill('Fertig', () => d.close(), true)));
    d.classList.add('remote');
    d.onkeydown = e => {
      const f = {' ': toggle, ArrowLeft: () => seek(pos() - 10), ArrowRight: () => seek(pos() + 10), ArrowUp: () => cmd('VolumeUp'), ArrowDown: () => cmd('VolumeDown')}[e.key];
      const k = !pad.hidden && {ArrowLeft: 'MoveLeft', ArrowRight: 'MoveRight', ArrowUp: 'MoveUp', ArrowDown: 'MoveDown', Backspace: 'Back'}[e.key];
      if (k && !/INPUT|SELECT/.test(e.target.tagName)) { e.preventDefault(); e.stopPropagation(); return cmd(k); }
      if (!f || !item || /INPUT|SELECT/.test(e.target.tagName)) return;
      e.preventDefault(); e.stopPropagation(); f();
    };
    const draw = () => {
      setIcon(go, paused ? 'play' : 'pause');
      if (held) return;
      bar.value = run ? pos() / run : 0; fillBar(bar);
      t0.textContent = run ? Logic.time(pos()) : ''; t1.textContent = run ? Logic.time(run) : '';
    };
    const pick = (label, kind, command, cur, none) => {
      const l = (item.MediaStreams || []).filter(x => x.Type === kind);
      return l.length > (none ? 0 : 1) && h('select', {ariaLabel: label, title: label, onchange() { mine = now() + 2500; cmd(command, {Index: this.value}); }}, none && h('option', {value: -1}, 'Ohne Untertitel'), ...l.map(x => h('option', {value: x.Index, selected: x.Index === cur}, x.DisplayTitle || x.Language || label)));
    };
    const look = async () => {
      const l = await api('/Sessions?controllableByUserId=' + S.user).catch(() => null);
      if (!d.isConnected) return;
      const s = l && l.find(x => x.Id === id), n = s && s.NowPlayingItem || null, p = s && s.PlayState || {}, key = n && [n.Id, p.AudioStreamIndex, p.SubtitleStreamIndex].join();
      if (!l) { sub.textContent = 'Der Server antwortet gerade nicht.'; return; }
      const other = (n && n.Id) !== (item && item.Id);
      item = n;
      if (other || !d.dataset.on) {
        d.dataset.on = 1; mine = 0;
        art.replaceChildren(...n ? [img(n.Type === 'Audio' ? cover(n, 400) : n.BackdropImageTags && n.BackdropImageTags.length ? pic(n.Id, 'Backdrop', n.BackdropImageTags[0], 800) : pic(n.Id, 'Primary', (n.ImageTags || {}).Primary, 800))] : []);
        if (fr) fr.close();
        fr = null; still.hidden = true; art.append(still);
        if (n && n.Type !== 'Audio') api(`/Items/${n.Id}?userId=${S.user}`).then(x => { if (item && item.Id === n.Id && d.isConnected) { fr = frames(n.Id, x.Trickplay); if (fr) fr.all(pos); } }).catch(() => {});
        art.classList.toggle('square', !!n && n.Type === 'Audio');
        for (const b of [...keys.children, bar]) b.disabled = !n;
        here.hidden = !n || n.Type === 'TvChannel';
      }
      can = !!s && (s.SupportedCommands || (s.Capabilities || {}).SupportedCommands || []).includes('MoveUp'); shape();
      name.textContent = !s ? 'Nicht mehr erreichbar' : n ? n.Name : 'Es läuft nichts';
      sub.textContent = [n && (n.SeriesName ? `${n.SeriesName} · S${n.ParentIndexNumber} E${n.IndexNumber}` : (n.Artists || []).join(', ')), s && s.DeviceName].filter(Boolean).join(' · ');
      run = n && n.RunTimeTicks / TICKS || 0;
      if (key !== tracks.dataset.key && now() > mine) { tracks.dataset.key = key; tracks.replaceChildren(...(n ? [pick('Tonspur', 'Audio', 'SetAudioStreamIndex', p.AudioStreamIndex), pick('Untertitel', 'Subtitle', 'SetSubtitleStreamIndex', p.SubtitleStreamIndex, true)] : []).filter(Boolean)); }
      if (now() > mine) {
        const x = (p.PositionTicks || 0) / TICKS;
        if (paused !== !!p.IsPaused || paused || x !== tick || other) { const age = (Date.now() - Date.parse(s.LastPlaybackCheckIn)) / 1000; at = x + (!p.IsPaused && age > 0 && age < 15 ? age : 0); since = now(); } // the same report again is old news: keep counting
        tick = x; paused = !n || !!p.IsPaused;
        vol.hidden = p.VolumeLevel == null;
        if (p.VolumeLevel != null && document.activeElement !== vol) { vol.value = p.VolumeLevel; fillBar(vol); }
      }
      draw();
    };
    const a = setInterval(look, 1500), b = setInterval(draw, 250);
    d.addEventListener('close', () => { clearInterval(a); clearInterval(b); if (fr) fr.close(); });
    look(); fillBar(vol); draw();
  },
};

// ------------------------------------------------------------------ all songs: sortable columns, filters, loaded page by page
/** The decades back to 1950. */
const decades = () => { const now = Math.floor(new Date().getFullYear() / 10); return Array.from({length: now - 194}, (_, k) => String((now - k) * 10)).map(t => [t, t + 'er']); };
const Songs = {
  COLS: {Titel: ['tt', 'Name'], Künstler: ['al', 'AlbumArtist,Album,ParentIndexNumber,IndexNumber'], Album: ['al', 'Album,ParentIndexNumber,IndexNumber'], Jahr: ['yr', 'ProductionYear'], Gehört: ['pl', 'PlayCount'], Dauer: ['time', 'Runtime'], Neu: ['', 'DateCreated']},
  term: '', genre: '', only: '', years: '', lib: '', sort: 'Titel', down: false, // kept while the app runs
  CHOICE: ['Album', 'Jahr', 'Gehört', 'Dauer'], // the columns that can be put away
  query() {
    const y = +this.years, order = this.COLS[this.sort][1] + (this.sort === 'Titel' ? '' : ',SortName');
    return `sortBy=${order}&sortOrder=${this.down ? 'Descending' : 'Ascending'}` + (this.term && '&searchTerm=' + q(this.term)) + (this.genre && '&genres=' + q(this.genre)) + (this.only && '&filters=' + this.only) + (y ? '&years=' + Array.from({length: 10}, (_, k) => y + k) : '');
  },
};
async function songPage(scope) {
  const PAGE = 200, where = () => Songs.lib && scope, kinds = [['', 'Alle Genres']];
  api(`/MusicGenres?userId=${S.user}&${byName}`).then(r => { kinds.push(...Logic.genreGroups(r.Items).map(g => [g.raw.join('|'), g.name])); genre.show(); }, () => {}); // the songs do not wait for them
  const count = h('small', {}), body = h('div', {className: 'tracks cols'}), top = h('div', {className: 'cols-head'}), end = h('div');
  let l = [], total = 0, run = 0, busy = null;
  const more = () => busy = busy || (async () => {
    const g = run, r = await api(`/Items?userId=${S.user}&recursive=true&includeItemTypes=Audio${TRACKS}&${Songs.query()}&startIndex=${l.length}&limit=${PAGE}${where()}`).catch(() => null);
    if (g !== run) return;
    busy = null;
    if (!r) { count.textContent = 'Der Server antwortet nicht.'; return; }
    if (!l.length) body.replaceChildren(end);
    const from = l.length; l = l.concat(r.Items); total = r.TotalRecordCount;
    count.textContent = total + (total === 1 ? ' Lied' : ' Lieder');
    end.before(...r.Items.map((t, k) => line(t, from + k)));
    if (!r.Items.length || l.length >= total) eye.disconnect(); else { eye.unobserve(end); eye.observe(end); } // asks again when the end is still in view
  })();
  /** The rest of the list for the queue, after the first n songs. */
  const onward = n => { const query = Songs.query(), lib = where(); return async () => { const r = await songs(`${query}&startIndex=${n}&limit=${PAGE}`, lib); n += r.length; return r; }; };
  const line = (t, k) => {
    const row = trackRow(t, async () => { if (k > l.length - 50 && l.length < total) await more(); Music.start(l, k); if (l.length < total) Music.feed = onward(l.length); });
    row.querySelector('.tt').after(h('span', {className: 'al'}, t.Album || ''), h('span', {className: 'yr'}, t.ProductionYear || ''), h('span', {className: 'pl'}, (t.UserData || {}).PlayCount || ''));
    return row;
  };
  const eye = new IntersectionObserver(e => e.some(x => x.isIntersecting) && more(), {rootMargin: '800px'});
  const hide = () => { for (const e of [top, body]) for (const c of Songs.CHOICE) e.classList.toggle('no-' + Songs.COLS[c][0], (S.colsOff || []).includes(c)); };
  const columns = () => panel('Spalten', h('div', {className: 'rows'}, ...Songs.CHOICE.map(c => {
    const box = h('input', {type: 'checkbox', className: 'switch', checked: !(S.colsOff || []).includes(c), onchange: () => { S.colsOff = Songs.CHOICE.filter(x => x === c ? !box.checked : (S.colsOff || []).includes(x)); save(); hide(); if (!box.checked && Songs.sort === c) by('Titel', false); }});
    return h('label', {className: 'set'}, h('span', {}, c), box); // `line` is a song row here
  })));
  const start = () => {
    run++; busy = null; l = []; count.textContent = ''; eye.disconnect();
    top.replaceChildren(...['Titel', 'Album', 'Jahr', 'Gehört', 'Dauer'].map(c => h('button', {className: Songs.COLS[c][0], ariaPressed: String(Songs.sort === c), onclick: () => by(c, Songs.sort === c ? !Songs.down : c === 'Jahr' || c === 'Gehört')}, c, Songs.sort === c && (Songs.down ? ' ↓' : ' ↑'))));
    more();
  };
  const by = (c, down) => { Songs.sort = c; Songs.down = down; start(); };
  const pick = (key, label, list) => { // a pill like all the others, its menu holds the choices
    const b = pill('', () => menu(label, '', list.map(([v, t]) => [t, () => { Songs[key] = v; show(); start(); }, v === Songs[key] && 'ok'])));
    const show = () => { b.textContent = Songs[key] ? list.find(x => x[0] === Songs[key])?.[1] || Songs[key] : label; b.classList.toggle('on', !!Songs[key]); };
    show();
    return Object.assign(b, {show});
  };
  const genre = pick('genre', 'Genre', kinds), whole = mix => async () => { const a = await songs((mix ? Songs.query().replace(/sortBy=[^&]*/, 'sortBy=Random') : Songs.query()) + '&limit=1000', where()).catch(() => null); if (!a || !a.length) return toast(a ? 'Keine Lieder gefunden.' : 'Der Server antwortet nicht.'); Music.start(a, 0, mix); if (!mix && a.length === 1000) Music.feed = onward(1000); };
  let wait = 0;
  hide();
  const find = h('input', {className: 'field', type: 'search', value: Songs.term, placeholder: 'In Liedern suchen', ariaLabel: 'In Liedern suchen', oninput: () => { clearTimeout(wait); wait = setTimeout(() => { Songs.term = find.value.trim(); start(); }, 300); }});
  start();
  return [h('div', {className: 'head song-filter'}, pill('Abspielen', whole(false), true, 'play'), pill('Zufall', whole(true), null, 'shuffle'), find, count), h('div', {className: 'head'}, genre, pick('years', 'Jahrzehnt', [['', 'Alle Jahre'], ...decades()]),
    pick('only', 'Auswahl', [['', 'Alle Lieder'], ['IsFavorite', 'Favoriten'], ['IsUnplayed', 'Noch nie gehört'], ['IsPlayed', 'Schon gehört']]), scope && pick('lib', 'Bibliothek', [['', 'Alle Lieder'], ['album', 'Nur Alben']]), pill('Zuletzt hinzugefügt', () => by('Neu', true)), pill('Nach Künstler', () => by('Künstler', false)), pill('Spalten', columns)), top, body];
}

// ------------------------------------------------------------------ several songs at once: Ctrl or Shift and a click
const Picked = {
  last: null, bar: null,
  rows: () => [...document.querySelectorAll('.track.picked')],
  toggle(row) { row.classList.toggle('picked'); this.last = row; this.draw(); },
  click(row, e) {
    if (touched() && this.rows().length) { this.toggle(row); return true; } // the first one comes from the menu
    if (!e.ctrlKey && !e.metaKey && !e.shiftKey) { this.clear(); return false; }
    const all = [...row.parentNode.children].filter(x => x.song), a = all.indexOf(this.last), b = all.indexOf(row);
    if (e.shiftKey && a >= 0) all.slice(Math.min(a, b), Math.max(a, b) + 1).forEach(x => x.classList.add('picked')); else row.classList.toggle('picked');
    this.last = row; this.draw();
    return true;
  },
  clear() { this.rows().forEach(x => x.classList.remove('picked')); this.last = null; this.draw(); },
  draw() {
    const n = this.rows().length, songs = () => this.rows().map(x => x.song), then = f => () => { f(songs()); this.clear(); };
    if (this.bar) this.bar.remove();
    this.bar = n ? h('div', {className: 'picks', role: 'status'}, h('b', {}, n + ' markiert'), pill('Abspielen', then(l => Music.start(l, 0)), true, 'play'), pill('Als Nächstes', then(l => Music.add(l, true))), pill('Warteschlange', then(l => Music.add(l))), pill('Zur Playlist', then(l => toPlaylist(l.map(t => t.Id))), null, 'plus'), icon('close', 'Auswahl aufheben', () => this.clear())) : null;
    if (n) document.body.append(this.bar);
  },
};
addEventListener('hashchange', () => Picked.clear());
