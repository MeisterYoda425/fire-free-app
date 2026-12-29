'use strict';
// Watching together through Jellyfin's SyncPlay. The rules for all devices are in the Bauauftrag ("Gemeinsam schauen"), the arithmetic is in logic.js.
// Windows only: the group speaks through the socket the shell holds; a browser would have to put the token into the socket's address.
const Group = {
  LOST: 'Verbindung zur Gruppe verloren. Du schaust allein weiter.', OUT: 'Du bist nicht mehr in der Gruppe. Du schaust allein weiter.',
  NO: 'Dein Konto darf nicht gemeinsam schauen. Wer den Server verwaltet, kann es beim Konto unter „SyncPlay“ erlauben.',
  id: '', chain: Promise.resolve(), clock: {offset: 0, ping: 0}, samples: [],

  can: () => !!shell && DEVICE === 'Windows',
  now() { return performance.timeOrigin + performance.now() + this.clock.offset; },

  // ---------------------------------------------------------------- to the server: one after the other, or a pause overtakes the jump before it
  post(what, body) { return this.chain = this.chain.catch(() => {}).then(() => api('/SyncPlay/' + what, {method: 'POST', body, signal: AbortSignal.timeout(10000)})); },
  send(what, body) {
    const id = this.id;
    if (id) this.post(what, body).catch(e => { if (this.id === id) this.alone(e.status === 403 ? this.OUT : this.LOST); });
  },
  async sample() {
    const here = () => performance.timeOrigin + performance.now(), a = here(), r = await api('/GetUtcTime', {signal: AbortSignal.timeout(10000)}), d = here();
    this.samples = [...this.samples.slice(-7), [a, Date.parse(r.RequestReceptionTime), Date.parse(r.ResponseTransmissionTime), d]];
    this.clock = Logic.serverClock(this.samples);
  },
  /** Only for the timing: one that fails is nothing, `beat` counts what really is away. */
  ping() { const id = this.id; if (id) this.post('Ping', {Ping: Math.round(this.clock.ping)}).catch(e => { if (this.id === id && e.status === 403) this.alone(this.OUT); }); },
  beat() {
    this.sample().then(() => { this.fails = 0; this.ping(); }, () => { if (this.id && ++this.fails > 2) this.alone(this.LOST); });
  },

  // ---------------------------------------------------------------- in and out
  /** Joins a group, or opens one for the running film. */
  async open(id) {
    if (this.id || this.hope) return;
    this.ghost = false;
    const film = Video.src && Video.item, stood = film && Video.v.paused;
    const joined = new Promise((ok, no) => { this.hope = {ok, no: said => no(Object.assign(new Error(said), {said}))}; });
    joined.catch(() => {});
    const late = setTimeout(() => this.hope && this.hope.no('Die Gruppe hat nicht geantwortet.'), 15000);
    try {
      this.samples = [];
      for (let i = 0; i < 4; i++) await this.sample();
      await this.post(id ? 'Join' : 'New', id ? {GroupId: id} : {GroupName: S.name || 'Fire Free'});
      await joined; // "Join" answers "fine" even when it is not: only the socket tells
    } catch (e) {
      this.post('Leave').catch(() => {});
      return toast(e.said || (e.status === 403 ? id ? this.NO : 'Dein Konto darf keine Gruppe erstellen, höchstens einer beitreten. Wer den Server verwaltet, kann das beim Konto unter „SyncPlay“ ändern.' : 'Die Gruppe ist gerade nicht erreichbar.'));
    } finally { clearTimeout(late); this.hope = null; }
    if (!film || Video.item !== film || id && this.state !== 'Idle') return;
    this.queue(film, Video.v.currentTime); // a new group is empty
    if (stood) this.pause();
  },
  /** `quiet`: the film ends or stands anyway. */
  leave(quiet) { if (!this.id) return; this.alone('', quiet); this.post('Leave').catch(() => {}); },
  /** Out of the group, whatever the reason: the film goes on as an ordinary one. */
  alone(text, quiet) {
    if (!this.id) return;
    const v = Video.v, on = quiet || !v || v.ended || this.loading ? null : this.going;
    this.id = this.entry = this.film = ''; this.aim = null; this.owe = this.loading = false; this.run = null;
    for (const t of [this.cmd, this.stalled, this.seekT]) clearTimeout(t);
    clearInterval(this.beatT); clearInterval(this.steerT);
    if (v) { v.playbackRate = 1; Video.faster(0); }
    if (on) v.play().catch(() => {}); else if (on === false) v.pause();
    if (text) toast(text);
    if (text === this.LOST) { this.ghost = true; this.away(); }
    this.draw();
  },
  /** Lost, but perhaps still a member for the server: then everybody waits for us after every jump. So "Leave" until it answers. */
  away() {
    clearTimeout(this.awayT);
    if (this.ghost && S.token) this.post('Leave').then(() => { this.ghost = false; }, e => { if (e.status) this.ghost = false; else if (this.ghost) this.awayT = setTimeout(() => this.away(), 5000); });
  },
  /** The shell lost the socket or has it again. */
  linked(on) {
    this.up = on;
    if (on) this.away(); else this.alone(this.LOST);
  },

  // ---------------------------------------------------------------- what the group says
  got(m) {
    if (m.type === 'GroupJoined') {
      if (!this.hope) return;
      Object.assign(this, {id: m.id, people: m.people, state: m.state, going: true, entry: '', film: '', last: '', sent: 0, fails: 0, goal: {at: 0, when: 0, play: false}});
      if (Video.v) Video.v.playbackRate = 1;
      this.beatT = setInterval(() => this.beat(), 10000); this.steerT = setInterval(() => this.steer(), 1000);
      this.hope.ok(); this.ping();
      return this.draw();
    }
    if (m.type === 'GroupDoesNotExist' || m.type === 'LibraryAccessDenied') return this.hope && this.hope.no(m.type === 'GroupDoesNotExist' ? 'Diese Gruppe gibt es nicht mehr.' : 'Dein Konto hat keinen Zugriff auf diesen Film.');
    if (m.type === 'NotInGroup') return this.alone(this.OUT);
    if (!this.id || m.id !== this.id) return;
    if (m.type === 'GroupLeft') return this.alone(this.OUT);
    if (m.type === 'UserJoined' || m.type === 'UserLeft') { toast(m.who + (m.type === 'UserJoined' ? ' schaut mit' : ' schaut nicht mehr mit')); return this.refresh(); }
    if (m.type === 'PlayQueue') return this.show(m);
    if (m.type === 'Command') return this.command(m);
    if (m.type !== 'StateUpdate') return;
    this.state = m.state;
    if (m.state === 'Playing' || m.state === 'Waiting' && m.reason === 'Unpause') this.going = true;
    else if (m.state === 'Paused' || m.state === 'Waiting' && m.reason === 'Pause') this.going = false;
    if (Video.v) Video.wake();
    this.draw();
  },
  async refresh() {
    const l = await api('/SyncPlay/List').catch(() => null), g = l && l.find(x => x.GroupId.replace(/-/g, '').toLowerCase() === this.id);
    if (g) { this.people = g.Participants; this.draw(); }
  },
  /** The film of the group: load it, or only go to the place if it is here already. */
  async show(m) {
    if (!m.item) return;
    const same = this.film === m.item && this.loading;
    this.entry = m.entry; this.film = m.item; this.goal = {at: m.at, when: 0, play: false}; this.aim = null; clearTimeout(this.cmd);
    if (same) return;
    if (Video.v && Video.src && Video.item.Id === m.item) { this.owe = true; return this.hold(); }
    const run = this.run = {}; this.loading = true;
    try {
      const item = (await api(`/Items?userId=${S.user}&ids=${m.item}${FIELDS}`)).Items[0]; // the age limit is applied by api()
      if (this.run !== run) return;
      if (!item) { this.leave(true); return toast('Dieser Film ist in deinem Profil nicht freigegeben.'); }
      await Video.play(item, m.at);
    } catch { if (this.run === run) { this.leave(true); toast('Der Film der Gruppe lässt sich nicht öffnen.'); } }
  },
  command(c) {
    if (c.entry !== this.entry || c.sent < this.sent || this.last === JSON.stringify(c)) return; // for another film, overtaken, or twice
    this.last = JSON.stringify(c); this.sent = c.sent; clearTimeout(this.cmd);
    const run = () => {
      this.aim = null; this.goal = {at: c.at, when: c.when, play: c.name === 'Unpause'};
      if (c.name === 'Seek') this.owe = true;
      this.goal.play ? this.start() : this.hold();
    }, wait = Logic.due(c, this.now()).wait;
    if (wait > 5) this.cmd = setTimeout(run, wait); else run();
  },

  // ---------------------------------------------------------------- the player follows
  spot() { return Logic.due({name: this.goal.play ? 'Unpause' : 'Pause', at: this.goal.at, when: this.goal.when}, this.now()).at; },
  freeze() { this.goal = {at: this.spot(), when: 0, play: false}; },
  place(t, near) { const v = Video.v; if (Math.abs(v.currentTime - t) > near) { this.calm = performance.now() + 3000; v.currentTime = Math.min(t, v.duration || t); } },
  start() {
    if (this.loading || !Video.v) return;
    this.owe = false; this.place(this.spot(), .3); Video.v.play().catch(() => {});
  },
  hold() {
    const v = Video.v; if (this.loading || !v) return;
    v.preload = 'auto'; v.pause(); v.playbackRate = 1; this.place(this.goal.at, .05); this.settle();
  },
  /** "Ready" goes out once for every time the group waits for us: sent without being asked, it is answered with a pause, for ever. */
  settle() {
    const v = Video.v; if (!this.id || !this.owe || this.loading || !v || v.seeking || v.readyState < 3 && !(v.duration - v.currentTime < 1)) return;
    this.owe = false; this.send('Ready', this.stand(false));
  },
  stand(playing) { return {When: new Date(this.now()).toISOString(), PositionTicks: Math.round(Video.v.currentTime * TICKS), IsPlaying: playing, PlaylistItemId: this.entry}; },
  watch(v) {
    v.addEventListener('waiting', () => this.stall(v));
    for (const e of ['seeked', 'canplay', 'playing']) v.addEventListener(e, () => { if (v === Video.v) this.settle(); });
  },
  /** Out of film for a moment is nobody's business; longer, and the others wait. After our own jump it may take a little more. */
  stall(v) {
    clearTimeout(this.stalled);
    this.stalled = setTimeout(() => {
      if (!this.id || v !== Video.v || !this.goal.play || this.owe || this.loading || v.paused || v.ended || v.readyState > 2) return;
      this.owe = true; this.freeze(); this.send('Buffering', this.stand(true)); v.pause(); this.settle();
    }, performance.now() < this.calm ? 3000 : 700);
  },
  /** Once a second: small differences by speed, large ones by a jump, but not one jump after the other. */
  steer() {
    const v = Video.v; if (!this.goal.play || this.loading || this.owe || !v || v.ended || v.seeking || v.readyState < 3 || this.now() < this.goal.when + 500) return;
    if (v.paused) return void v.play().catch(() => {});
    const d = Logic.drift(this.spot() - v.currentTime, v.playbackRate !== 1);
    if (d.jump && !(performance.now() < this.jumped + 10000)) { this.jumped = performance.now(); v.playbackRate = 1; return this.place(this.spot(), 0); }
    if (v.playbackRate !== d.rate) v.playbackRate = d.rate;
  },

  // ---------------------------------------------------------------- what someone does here goes to the group; the player acts when it answers
  /** Video.play asks: true if the group has to choose this title first. */
  takes(item, at) {
    if (!this.id) return false;
    if (this.film !== item.Id) { this.queue(item, at); return true; }
    if (!this.loading) { this.loading = true; this.freeze(); Video.v.playbackRate = 1; this.send('Buffering', this.stand(true)); } // the same once more, for another sound track
    return false;
  },
  loaded() { this.loading = false; this.owe = true; this.freeze(); this.hold(); },
  queue(item, at) { this.going = true; this.send('SetNewQueue', {PlayingQueue: [item.Id], PlayingItemPosition: 0, StartPositionTicks: Math.round((at || 0) * TICKS)}); },
  pause() { if (this.going) this.toggle(); },
  resume() { if (!this.going) this.toggle(); },
  /** Follows what the group wants, not whether the picture stands: while it waits, "play" would mean "do not wait". */
  toggle() { this.send(this.going ? 'Pause' : 'Unpause'); this.going = !this.going; this.draw(); },
  seek(t) {
    this.aim = Math.max(0, Math.min(t, Video.v.duration || t)); clearTimeout(this.seekT);
    this.seekT = setTimeout(() => { this.send('Seek', {PositionTicks: Math.round(this.aim * TICKS)}); this.seekT = setTimeout(() => { this.aim = null; }, 5000); }, 350); // several jumps are one
    Video.time();
  },

  // ---------------------------------------------------------------- what one sees
  button() { const b = icon('people', 'Gemeinsam schauen', () => this.panel()); b.hidden = !this.can(); return b; },
  draw() {
    const on = !!this.id;
    if (Video.v) {
      Video.mates.textContent = !on ? '' : this.state === 'Waiting' && this.going ? 'Warten, bis alle bereit sind …' : this.people.length > 1 ? this.people.length + ' schauen zusammen' : 'Gruppe offen';
      Video.rateB.hidden = on; Video.groupB.classList.toggle('on', on); Video.icon();
    }
    if (this.box && this.box.isConnected) this.fill();
  },
  panel() { this.box = h('div'); this.sheet = panel('Gemeinsam schauen', this.box); this.fill(); },
  async fill() {
    const box = this.box, note = t => h('p', {className: 'mute'}, t), go = id => { this.sheet.close(); this.open(id); };
    const rows = (...l) => h('div', {className: 'rows'}, ...l), foot = (t, f) => h('div', {className: 'head'}, pill(t, f));
    if (this.id) return box.replaceChildren(rows(...this.people.map(p => line(p, p === S.name ? 'Du' : ''))), note('Start, Pause und Springen gelten für alle.'), foot('Gruppe verlassen', () => { this.sheet.close(); this.leave(); }));
    if (!this.up) return box.replaceChildren(note('Gerade besteht keine Verbindung zum Server. Versuch es gleich noch einmal.'));
    box.replaceChildren(note('Gruppen werden gesucht …'));
    let l; try { l = await api('/SyncPlay/List'); } catch (e) { return box.replaceChildren(note(e.status === 403 ? this.NO : 'Die Gruppen konnten nicht geladen werden.')); }
    if (this.id) return this.fill();
    box.replaceChildren(rows(...l.map(g => line('Gruppe von ' + g.GroupName, 'Dabei: ' + g.Participants.join(', '), pill('Beitreten', () => go(g.GroupId))))),
      Video.src && Video.v ? foot('Gruppe erstellen', () => go()) : note((l.length ? '' : 'Gerade ist keine Gruppe offen. ') + 'Eine neue Gruppe erstellst du, während ein Film läuft.'));
  },
};
