'use strict';
// The DJ's voice (DjVoice.java) and his page (DjView.java). What he chooses and says is in taste.js.
const Voice = {
  NAME: 'Laomedeia', STYLE: 'confident, charismatic radio host, clear full voice, slightly low pitch, lively and upbeat pace, a little playful', MODELS: ['gemini-3.8-flash-lite-tts', 'gemini-3.8-flash-tts'],
  made: new Map(), uncut: 0, line: Promise.resolve(), ctx: null, source: null,
  audio() { if (!this.ctx) { this.ctx = new AudioContext(); this.ear = this.ctx.createAnalyser(); this.ear.fftSize = 1024; this.ear.connect(this.ctx.destination); Out.apply(this.ctx); } this.ctx.resume(); return this.ctx; },
  // which model may not be asked before when, kept over a restart: a used up day must not be tried again
  mark: () => [...S.gemini].reduce((h, c) => Math.imul(h, 31) + c.charCodeAt(0) | 0, 7), // tells one key from another, says nothing about it
  holds() { const h = Taste.read('voice-holds', {}), key = this.mark(); return h.key === key ? h : {key}; },
  hold(model, from, day) { Taste.write('voice-holds', {...this.holds(), [model]: {from, day}}); },
  /** Why the voice is gone for longer, once per time; '' = it is not, or that was said. */
  why() {
    if (!S.gemini) return '';
    const h = this.holds(), l = this.MODELS.map(m => h[m] || {from: 0}), one = l.reduce((a, b) => a.from <= b.from ? a : b);
    if (one.from < Date.now() + 3e5 || h.told === one.from) return '';
    Taste.write('voice-holds', {...h, told: one.from});
    return one.day ? `Die KI-Stimme hat für heute ihr Gratis-Kontingent verbraucht, ab ${new Date(one.from).toLocaleTimeString('de', {hour: '2-digit', minute: '2-digit'})} Uhr wieder.` : 'Google nimmt den Gemini-Schlüssel für die KI-Stimme gerade nicht an.';
  },
  offer: {},
  /** Which voice the user's own service has, '' for none (or when Gemini's is chosen). A yes holds ten minutes, a no one minute. Only out of reach: the
   *  last answer holds for a day, the listener does not hear somebody else meanwhile. */
  async offered() {
    if (opt('djVoice') !== 'own') return '';
    if (this.offer.base === Ext.base && Date.now() < this.offer.until) return this.offer.voice;
    const base = Ext.base, last = Taste.read('dj-own', {}); // {v, at}
    const o = await Ext.json('/api/stimme').catch(e => e.status === 403 || e.status === 404 ? {} : null), voice = o ? o.bereit ? String(o.stimme) : '' : Date.now() - last.at < 864e5 ? last.v : '';
    if (o) Taste.write('dj-own', {v: voice, at: Date.now()});
    this.offer = {base, voice, lines: (o || {}).saetze || {}, until: Date.now() + (voice ? 600000 : 60000)};
    if (voice && !S.djOwnSeen) { S.djOwnSeen = true; save(); }
    return voice;
  },
  /** A sentence without names that the own voice can say at once, '' for none. */
  fixed(cue, of) { const l = cue && (this.offer.lines || {})[cue]; return l && l.length ? of('own ' + cue, ...l) : ''; },
  /** One text in that voice, or null. It takes longer than the sound lasts: `wait` asks again until it is spoken or no longer `wanted`. */
  async own(text, wait, wanted) {
    const id = 'own' + this.offer.voice + text;
    if (this.made.has(id)) return this.made.get(id);
    for (const end = Date.now() + 12e5; wanted() && Date.now() < end;) { // nothing waits longer than a few songs
      try {
        const r = await Ext.ask('/api/stimme', {method: 'POST', body: {text}, wait: 30000});
        if (r.status !== 202) {
          const b = await this.audio().decodeAudioData(await r.arrayBuffer());
          return this.keep(id, {buf: b, ms: b.duration * 1000, top: Logic.peak(b.getChannelData(0), Math.round(b.sampleRate * .04))});
        }
      } catch (e) { if (e.status !== 429) { console.warn('DJ own voice', e.status || e.name); return null; } }
      if (!wait) return null;
      await new Promise(ok => setTimeout(ok, 5000));
    }
    return null;
  },
  keep(id, clip) { this.made.set(id, clip); while (this.made.size > 16) this.made.delete(this.made.keys().next().value); return clip; },
  /**
   * Sentences as sound, all in one request, because only about ten a day and model are free; null for each without one (no key, quota,
   * refused, too slow, not to be cut). `urgent`: the music already plays, so no waiting for the next minute.
   * One request at a time. Only the sentences go to Google.
   */
  async make(texts, urgent, wanted = () => true) {
    const run = this.line.then(() => this.speak(texts, urgent, wanted)).catch(() => texts.map(() => null));
    this.line = run;
    return run;
  },
  async speak(texts, urgent, wanted) {
    const id = t => this.NAME + t, out = texts.map(t => this.made.get(id(t)) || null);
    let open = texts.map((t, i) => i).filter(i => texts[i] && !out[i]);
    if (!S.gemini || !open.length) return out;
    if (this.uncut > 1) open = open.slice(0, 1); // this voice makes no clear pauses: better one sentence than none
    for (let round = 0; round < 3; round++) {
      let soon = Infinity;
      for (let i = 0; i < this.MODELS.length; i++) {
        const model = this.MODELS[i], from = (this.holds()[model] || {from: 0}).from;
        if (!wanted()) return out;
        if (from > Date.now()) { soon = Math.min(soon, from); continue; }
        try {
          const buf = await this.ask(model, open.map(k => texts[k]).join('\n<short pause> <short pause> <short pause>\n'), urgent), data = buf.getChannelData(0), lv = DjLogic.levels(data, buf.sampleRate);
          const at = open.length === 1 ? [[0, lv.length]] : DjLogic.cuts(lv, open.map(k => texts[k].length));
          if (open.length > 1) this.uncut = at ? 0 : this.uncut + 1;
          if (!at) { console.warn('DJ voice: not cut, pauses', DjLogic.gaps(lv).slice(0, open.length + 2).map(g => (g[1] - g[0]) * DjLogic.STEP)); return out; } // never the wrong words to a song
          open.forEach((k, n) => {
            const step = Math.round(buf.sampleRate * DjLogic.STEP / 1000), part = data.slice(at[n][0] * step, at[n][1] * step), b = this.audio().createBuffer(1, part.length, buf.sampleRate);
            b.copyToChannel(part, 0);
            out[k] = this.keep(id(texts[k]), {buf: b, ms: b.duration * 1000, top: Logic.peak(part, Math.round(b.sampleRate * .04))});
          });
          return out;
        } catch (e) {
          const no = e.status === 401 || e.status === 403 || e.end;
          if (no) for (const m of this.MODELS) this.hold(m, Date.now() + 36e5, false);
          else if (e.status === 429) {
            const q = DjLogic.quota(e.body, Date.now());
            this.hold(model, q.from, q.day); soon = Math.min(soon, q.from);
            console.warn('DJ voice', model, 429, q.id, q.value, Math.round((q.from - Date.now()) / 1000) + ' s');
          }
          else console.warn('DJ voice', model, e.status || e.name);
          if (no || urgent && !e.status) return out; // too slow once: no time for a second try
        }
      }
      if (urgent || soon - Date.now() > 9e4) return out;
      await new Promise(ok => setTimeout(ok, Math.max(500, soon - Date.now()))); // the minute's quota: there is time, the song before still plays
    }
    return out;
  },
  async ask(model, text, urgent) {
    const r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {method: 'POST', signal: AbortSignal.timeout(urgent ? 9000 : 30000 + 60 * text.length), headers: {'Content-Type': 'application/json', 'x-goog-api-key': S.gemini},
      body: JSON.stringify({contents: [{role: 'user', parts: [{text, speech_metadata: {style: this.STYLE}}]}], generationConfig: {responseModalities: ['AUDIO'], speechConfig: {voiceConfig: {voice: this.NAME}}}})});
    if (!r.ok) { const body = await r.text(); throw Object.assign(Error('HTTP'), {status: r.status, body, end: body.includes('API_KEY_INVALID')}); }
    const data = atob((await r.json()).candidates[0].content.parts[0].inlineData.data);
    return this.audio().decodeAudioData(Uint8Array.from(data, c => c.charCodeAt(0)).buffer);
  },
  play(clip, end) {
    this.stop();
    const s = this.source = this.audio().createBufferSource();
    s.buffer = clip.buf; s.connect(this.ear); this.clip = clip; this.began = this.ctx.currentTime;
    s.onended = () => { if (this.source === s) { this.source = null; end(); } };
    s.start();
  },
  stop() { const s = this.source; this.source = null; if (s) { try { s.stop(); } catch { /* not started */ } s.disconnect(); } },
  part() { return this.source ? Math.min(1, (this.ctx.currentTime - this.began) / this.clip.buf.duration) : 1; },
  /** Loudness right now, 0..1, from the analyser; quiet recordings count as much as loud ones. */
  level() {
    if (!this.source) return 0;
    const d = this.wave = this.wave || new Float32Array(this.ear.fftSize);
    this.ear.getFloatTimeDomainData(d);
    return Math.min(1, Logic.peak(d, d.length) / (this.clip.top || 1));
  },
};

// ------------------------------------------------------------------ the page: his light, what he says, the song and what can be asked of him
const DjPage = {
  page() {
    if (!Dj.s) Dj.start();
    const title = h('small', {}), lit = h('span'), rest = h('span', {className: 'rest'}), said = h('p', {className: 'said', role: 'status', ariaLive: 'polite'}, lit, rest);
    const light = loopCanvas(LoopLogic.BIG, LoopLogic.THINK, () => Voice.level());
    const art = h('span', {className: 'cover'}), name = h('b', {}), artist = h('small', {});
    const play = icon('pause', 'Pause', () => Music.toggle()), next = icon('next', 'Nächstes Lied', () => Music.next());
    const song = h('div', {className: 'djsong'}, h('button', {className: 'song', title: 'Player öffnen', onclick: () => Music.open(true)}, art, h('span', {}, name, artist)), play, next);
    const wish = h('input', {className: 'field', maxLength: 200, placeholder: 'Sag mir etwas, z. B. Musik mit dem Klang von Chris Rea', ariaLabel: 'Wunsch an den DJ'});
    // Dictation: quieter music so that he is understood, and what was said goes off by itself after a pause
    let heard = 0, listening = false;
    const deaf = () => { clearTimeout(heard); if (listening) { listening = false; mic.classList.remove('on'); if (!Dj.speaking) Dj.fade(1); } };
    const wait = ms => { clearTimeout(heard); heard = setTimeout(() => { if (wish.value.trim()) form.requestSubmit(); else deaf(); }, ms); };
    const mic = icon('mic', 'Sprechen', () => { Dj.hush(); wish.value = ''; wish.focus(); listening = true; mic.classList.add('on'); Dj.fade(.16); wait(12000); shell.postMessage('dictate'); });
    mic.type = 'button'; // otherwise it would send the empty form
    wish.addEventListener('input', () => { if (listening) wait(2200); });
    wish.addEventListener('blur', deaf);
    const form = h('form', {onsubmit: e => { e.preventDefault(); const said = wish.value; wish.value = ''; if (listening) { deaf(); wish.blur(); } if (said.trim()) Dj.wish(said); }}, wish, shell && mic, h('button', {className: 'pill on'}, 'Senden'));
    const voice = pill('', () => { S.djSilent = !S.djSilent; save(); if (S.djSilent) Dj.hush(); sync(); });
    const box = h('section', {className: 'dj'}, h('div', {className: 'djhead'}, h('h1', {}, 'DJ'), title), said, light, song,
      form,
      h('small', {className: 'mute'}, shell ? 'Das Mikrofon startet das Diktat von Windows.' : DEVICE === 'Windows' ? 'Sprechen statt tippen: ins Feld klicken und Windows-Taste + H drücken.' : 'Sprechen statt tippen: die Diktierfunktion deines Geräts benutzen.'),
      h('div', {className: 'head'}, pill('Mehr davon', () => Dj.again()), pill('Andere Richtung', () => Dj.other(false)), DUCKS && voice, pill('Beenden', () => Dj.stop())));
    let shown = false, was = '', id = '', lastLit = -1;
    const sync = () => {
      if (box.isConnected) shown = true; else if (shown) return clearInterval(timer); else return;
      const s = Dj.s;
      if (Dj.text && !Dj.speaking && !Dj.pending && Date.now() - Dj.at0 > Dj.OLD) { Dj.show(''); if (s) s.title = ''; } // "Die Nacht gehört uns" is not true any more in the morning
      if (!s) { clearInterval(timer); if (location.hash === '#/dj') location.hash = '#/music'; return; } // it closes when the DJ ends
      const t = Music.t, ours = s.started && t, playing = !Music.a.paused;
      title.textContent = s.title || '';
      voice.textContent = S.djSilent ? 'Stimme aus' : 'Stimme an';
      song.style.visibility = ours ? '' : 'hidden';
      if (ours) {
        if (t.Id !== id) { id = t.Id; name.textContent = t.Name; artist.textContent = by(t); art.replaceChildren(img(cover(t, 120))); }
        if (play.dataset.on !== String(playing)) { play.dataset.on = playing; setIcon(play, playing ? 'pause' : 'play', playing ? 'Pause' : 'Abspielen'); }
      }
      if (Dj.text !== was) { was = Dj.text; said.dataset.len = was.length < 90 ? 'short' : was.length < 190 ? 'mid' : 'long'; lastLit = -1; }
      const n = Logic.spoken(was, Dj.part());
      if (n !== lastLit) { lastLit = n; lit.textContent = was.slice(0, n); rest.textContent = was.slice(n); }
      const busy = Dj.pending && !Dj.speaking;
      light.set(busy ? LoopLogic.THINK : LoopLogic.ANSWER);
      light.rest(!playing && !Dj.speaking && !busy);
    };
    const timer = setInterval(sync, 80);
    return [box];
  },
};
