'use strict';
/*
 * The loop, the one sign of everything that listens, thinks or answers: threads of light that become sparks while it thinks.
 * The maths is LoopLogic.java of the Android player, line for line (names and numbers kept, so a change there can be copied over);
 * only its fallback for old Android (`lines`) is left out. The drawing below does what KiLight.java does, with WebGL for drawVertices.
 */
const LoopLogic = (() => {
  const DONE = 0, LISTEN = 1, THINK = 2, ANSWER = 3, ERROR = 4, SIGN = 5, FLY = 6, TINY = 0, SMALL = 1, BIG = 2;
  const WRITTEN = .78, FLIGHT = 1.2, TAU = Math.PI * 2, THREADS = 12, CELLS = 120, NODES = CELLS + 1, DOTS = CELLS / 2, FINE = 5, SIDES = 16, RAYS = 24;
  const LINES = 1 + 2 * RAYS; // corners before the threads: the point of light
  const ROUNDX = Array.from({length: SIDES}, (_, k) => Math.cos(TAU * k / SIDES)), ROUNDY = Array.from({length: SIDES}, (_, k) => Math.sin(TAU * k / SIDES));
  const ORANGE = 0xFF6A2B, WHITE = 0xF0F0F2;
  /** java.util.Random.nextFloat(), so that the same sparks are white. */
  const random = seed => { let s = BigInt(seed) ^ 0x5DEECE66Dn; return () => { s = s * 0x5DEECE66Dn + 11n & (1n << 48n) - 1n; return Number(s >> 24n) / (1 << 24); }; };

  // ---------------------------------------------------------------- plain functions

  const clamp = (x) => { return x < 0 ? 0 : x > 1 ? 1 : x; };
  const mix = (a, b, f) => { return a + (b - a) * f; };
  const ease = (x) => { x = clamp(x); return x * x * (3 - 2 * x); };
  const out = (x) => { x = 1 - clamp(x); return 1 - x * x * x; };
  const inOut = (x) => { x = clamp(x); return x < .5 ? 4 * x * x * x : 1 - 4 * (1 - x) * (1 - x) * (1 - x); };
  const sin = (a) => { return Math.sin(a); };
  const cos = (a) => { return Math.cos(a); };
  /** Part of the way to a target that is covered in dt, whatever the frame rate. */
  const near = (dt, speed) => { return 1 - Math.exp(-dt * speed); };

  /** Orange turning white with `w`, `a` = how strong. */
  const ink = (w, a) => {
    let c = 0;
    for (let s = 0; s < 24; s += 8) c |= Math.trunc(mix(ORANGE >> s & 255, WHITE >> s & 255, w) + .5) << s;
    return (Math.trunc(clamp(a) * 255 + .5) << 24 | c) >>> 0;
  }

  // ---- the small sign, in parts of half its box

  /** A point of the 8, `f` 0..1 once round. It begins behind the crossing. */
  const signX = (f) => { return .80 * sin(TAU * f + TAU / 2); };
  const signY = (f) => { return -.40 * sin(2 * TAU * f); };
  /** The line leaves out this much at its beginning and its end, where it passes under itself. */
  const GAP = .062;
  /** Half the width of the line; the light is narrower, so that the line goes on beside it on a white button too. */
  const LINE = .09, LIGHT = .062;

  class Logic {
    constructor(size) {
      Object.assign(this, {state: DONE, since: 0, t: 0, age: 0, power: 0, near1: 0, flow: 0, twist: 0, spin: 0, shift: 0, loose: 0, ended: 1, toX: 0, toY: 0, toW: 0, corners: 0, used: 0, fine: 0, q: [0, 0, 0, 0], hash: []});
      for (const k of ['x', 'y', 'show', 'light', 'white', 'thick', 'fat']) this[k] = new Float32Array(NODES);
      for (const k of ['bx', 'by', 'bz', 'cx', 'cy', 'cz', 'breathe', 'rs', 'rc', 'ps', 'pc', 'melt', 'way_', 'wx', 'wy', 'hx', 'hy']) this[k] = [new Float32Array(NODES), new Float32Array(NODES)];
      this.size = size;
      let threads = this.size == TINY ? 0 : THREADS, all = threads == 0 ? 0 : LINES + threads * ((CELLS * FINE + 1) * 4 + DOTS * 2 * SIDES);
      this.xy = new Float32Array(2 * all);
      this.rgb = new Uint32Array(all);
      this.both = new Uint16Array(threads == 0 ? 0 : 3 * (3 * RAYS + threads * (CELLS * FINE * 6 + DOTS * (3 * SIDES - 2))));
      this.dots = new Uint16Array(threads == 0 ? 0 : 3 * (3 * RAYS + threads * DOTS * (3 * SIDES - 2)));
      if (threads > 0) this.index(this.dots, 0);
      this.tri = this.both;
      const rnd = random(7);
      for (let k = 0; k < DOTS * THREADS; k++) this.hash[k] = rnd();
    }

    /** Which corners make a triangle: the point of light, the threads in `rows` pieces each, the sparks. */
    index(to, rows) {
      this.tri = to;
      let n = 0, first = LINES + (rows == 0 ? 0 : THREADS * (rows + 1) * 4);
      for (let k = 0; k < RAYS; k++) {
        let a = 1 + k, b = 1 + (k + 1) % RAYS;
        this.tri[n++] = 0; this.tri[n++] = a; this.tri[n++] = b;
        n = this.quad(n, a, b, a + RAYS, b + RAYS);
      }
      for (let j = 0; j < THREADS; j++) for (let c = 0; c < rows; c++) for (let k = 0; k < 3; k++) {
        let a = LINES + (j * (rows + 1) + c) * 4 + k;
        n = this.quad(n, a, a + 1, a + 4, a + 5);
      }
      for (let c = 0; c < THREADS * DOTS; c++) {
        let a = first + c * 2 * SIDES;
        for (let k = 2; k < SIDES; k++) { this.tri[n++] = a; this.tri[n++] = (a + k - 1); this.tri[n++] = (a + k); }
        for (let k = 0; k < SIDES; k++) n = this.quad(n, a + k, a + (k + 1) % SIDES, a + k + SIDES, a + (k + 1) % SIDES + SIDES);
      }
    }

    quad(n, a, b, c, d) {
      this.tri[n++] = a; this.tri[n++] = b; this.tri[n++] = c;
      this.tri[n++] = b; this.tri[n++] = d; this.tri[n++] = c;
      return n;
    }

    // ---------------------------------------------------------------- one light

    /** The next state. Out of nothing it draws itself. */
    set(s) {
      if (s == this.state) return;
      if (this.gone()) { this.age = this.power = this.near1 = this.flow = this.twist = this.spin = this.shift = 0; this.loose = s == THINK ? 1 : 0; if (s == SIGN) this.age = 9; }
      if (!(this.state == ERROR && s == DONE)) this.ended = 0;
      this.state = s;
      this.since = 0;
    }

    /** Pours itself into a line of text: the line begins at (x, y), seen from the middle, and is w long. */
    fly(x, y, w) {
      if (this.state == FLY) return;
      this.set(FLY);
      this.toX = x;
      this.toY = y;
      this.toW = w;
    }

    /** How much of the line of text is written, 0..1. */
    written() { return this.state == FLY ? clamp(this.way(1) - 1) : 0; }

    gone() { return this.state == FLY ? this.since >= FLIGHT : (this.state == DONE || this.state == ERROR) && this.ended >= 1; }

    moving() { return !this.gone() && !(this.size == TINY && this.state == SIGN && this.since > .3); }

    /** How much of it is to be seen, 0..1. */
    shown() { return this.gone() ? 0 : (1 - this.ended) * (this.state == FLY ? 1 - ease((this.since - .9) / .3) : this.size == TINY ? ease(this.age / .2) : 1); }

    /** Where the light on the small sign is and how bright. */
    lightAt() { return ((GAP + .08 + this.shift) % 1 + 1) % 1; }
    lightShown() { return this.size != TINY ? 0 : this.shown() * (this.state == SIGN ? 1 - ease(this.since / .3) : this.state == ERROR || this.state == DONE ? 0 : 1); }
    /** The line passes under itself there. */
    under(f) { return ease((Math.min(f, 1 - f) - GAP) / .03); }

    /** `level` 0..1, may come in steps of any size at any time; only its smoothed course is shown. */
    step(dt, level) {
      this.t += dt;
      this.since += dt;
      this.age += dt;
      this.near1 += (level - this.near1) * near(dt, level > this.near1 ? 14 : 3.2);
      this.power += (this.near1 - this.power) * near(dt, 12);
      if (this.state == DONE || this.state == ERROR) this.ended = clamp(this.ended + dt / (this.state == DONE ? .3 : 1.1));
      let sparks = this.state == THINK || this.state == FLY;
      this.loose = clamp(this.loose + dt / (this.state == FLY ? .25 : .9) * (sparks ? 1 : -1));
      let k = ease(this.loose);
      this.flow += dt * (mix(.17, .40, k) + .16 * this.power);
      this.twist += dt * TAU * (mix(.136, .56, k) + .12 * this.power);
      this.spin += dt * mix(.34, 1.4, k);
      this.shift += this.size == TINY ? dt * (this.state == THINK ? .75 : .5) : dt * .20 * k;
    }

    /** The finished shape of this state at once (animations are switched off). */
    still() {
      if (this.state == FLY || this.state == DONE || this.state == ERROR) { this.ended = 1; this.since = 9; return; }
      this.age = this.since = 9;
      this.loose = this.state == THINK ? 1 : 0;
    }

    /** How far the place `s` of the opened band has come: 0 the loop, 1 the line begins, 2 its end. The end of the band leads. */
    way(s) { return (1 + s) * inOut((this.since - (1 - s) * .20) / WRITTEN); }

    /** Fills q: point and direction of the way into the line, a wide curve that arrives in the direction of the writing. */
    path(w) {
      if (w >= 1) { this.q[0] = this.toX + (w - 1) * this.toW; this.q[1] = this.toY; this.q[2] = 1; this.q[3] = 0; return; }
      let d = Math.sqrt(this.toX * this.toX + this.toY * this.toY), x1 = -.27 * d, y1 = .36 * d, x2 = this.toX - Math.min(1.3, .29 * d), y2 = this.toY + .02 * d, a = 1 - w;
      this.q[0] = 3 * a * a * w * x1 + 3 * a * w * w * x2 + w * w * w * this.toX;
      this.q[1] = 3 * a * a * w * y1 + 3 * a * w * w * y2 + w * w * w * this.toY;
      let dx = a * a * x1 + 2 * a * w * (x2 - x1) + w * w * (this.toX - x2), dy = a * a * y1 + 2 * a * w * (y2 - y1) + w * w * (this.toY - y2), l = Math.sqrt(dx * dx + dy * dy) + 1e-5;
      this.q[2] = dx / l;
      this.q[3] = dy / l;
    }

    /** What all threads share at each place along the band: its middle line, the direction across, the waves, the way of the flight. */
    band() {
      let k = ease(this.loose), curl = this.size == BIG ? inOut((this.age + .25) / 1.3) : inOut((this.age - .12) / 1.15), c = Math.max(.02, curl), turn = TAU * c;
      let radius = mix(1.16, .86, k), len = mix((this.size == BIG ? 3.9 : 5.4) * out(this.age / .4), TAU * radius, c), rho = len / turn, wide = mix(1, this.size == BIG ? 1 : 1.38, c);
      let f = TAU * this.flow, tilt = mix(this.size == BIG ? .92 + .12 * sin(.7 * this.t) : .60 + .17 * sin(.7 * this.t), 1 + .12 * sin(1.3 * this.t), k) * c, lean = .10 * sin(.5 * this.t + .4) * (1 - .4 * k);
      let ct = cos(tilt), st = sin(tilt), cl = cos(lean), sl = sin(lean), scale = this.size == BIG ? .48 : .91;
      for (let p = 0; p < 2; p++) for (let n = 0; n < NODES; n++) {
        let s = (n + p * .5) / CELLS, g = TAU * (s + this.shift), a = (s + this.shift - .5) * turn + this.spin * c * c, w1 = sin(g - f), w2 = sin(2 * g + .7 * f);
        let h = mix((this.size == BIG ? .40 : .44) + .07 * w2 + this.power * (.13 + .05 * w1), .44 + .04 * w1, k), tw = g + this.twist + mix(.55 * w1 + .25 * w2, .35 * w2, k);
        let sa = sin(a), ca = cos(a), hc = h * cos(tw), hs = h * sin(tw), up = (.10 + .16 * this.power) * w2 * (1 - k) * c;
        // middle and half width in space, already turned towards the viewer
        let mx = rho * sa * wide, mz = -rho * ca + rho * (1 - c), dx = hc * sa * wide, dz = -hc * ca, flat = ease(c * 1.4);
        mz *= flat;
        dz *= flat;
        let my = up * ct - mz * st, qy = hs * ct - dz * st;
        this.bz[p][n] = up * st + mz * ct;
        this.cz[p][n] = hs * st + dz * ct;
        this.bx[p][n] = (mx * cl - my * sl) * scale;
        this.by[p][n] = -(mx * sl + my * cl) * scale;
        this.cx[p][n] = (dx * cl - qy * sl) * scale;
        this.cy[p][n] = -(dx * sl + qy * cl) * scale;
        this.breathe[p][n] = 1 + .20 * sin(2 * g - f + 1.2);
        let r = 3 * g + f, z = g - 1.7 * f;
        this.rs[p][n] = sin(r); this.rc[p][n] = cos(r);
        this.ps[p][n] = sin(z); this.pc[p][n] = cos(z);
        this.melt[p][n] = .5 - .5 * cos(g - .6 * f); // a wave in which the threads fall apart and join again
        if (this.state != FLY) continue;
        let w = this.way_[p][n] = this.way(Math.min(1, s)), e = s * TAU * 1.25 + this.since * 5;
        this.path(w);
        this.wx[p][n] = this.q[0]; this.wy[p][n] = this.q[1];
        let half = .34 * (1 - ease((w - .45) / .5)) * cos(e) * mix(1, ease(s * 5), ease(w * 2)) * scale;
        this.hx[p][n] = -this.q[3] * half; this.hy[p][n] = this.q[2] * half;
      }
    }

    /** Fills the mesh for a light of radius r; `u`: one dp, `pix`: one pixel of the screen, both in the units of r. */
    mesh(r, u, pix) {
      this.corners = this.used = 0;
      if (this.size == TINY || this.gone()) return;
      this.band();
      let k = ease(this.loose), fade = this.shown(), grow = clamp(this.age * 4), closed = ease((this.age - 1.1) / .4);
      let dp = this.size == BIG ? 1.25 * Math.max(.4 * u, Math.min(u, r / 194)) : Math.max(.4 * u, Math.min(u, r / 80)); // in step with the size, otherwise the sparks run into each other
      this.glow(r, u, fade);
      let threads = this.loose < 1;
      let parts = Math.max(1, Math.min(FINE, Math.ceil((this.size == BIG ? 3.5 : 9.1) * r / CELLS / (5 * pix)))), rows = threads ? CELLS * parts : 0;
      if (threads && this.fine != parts) this.index(this.both, rows);
      if (threads) this.fine = parts;
      this.tri = threads ? this.both : this.dots;
      let first = LINES + (threads ? THREADS * (rows + 1) * 4 : 0), sparks = first;
      let round = this.age > 1.6 && this.state != FLY; // its ends have met
      for (let j = 0; j < THREADS; j++) {
        let p = j & 1;
        let v0 = j * 2 / (THREADS - 1) - 1, open = out((this.age - .35 - .3 * Math.abs(v0)) / 1.1), js = sin(1.7 * j), jc = cos(1.7 * j), os = sin(v0 * open), oc = cos(v0 * open);
        let rim = v0 * v0 * Math.abs(v0), pale = j % 5 == 2 ? .5 : 0, off = .04 * sin(2.4 * j);
        for (let n = 0; n < NODES; n++) {
          let a = (v0 * 1.06 * this.breathe[p][n] + .06 * (this.rs[p][n] * jc + this.rc[p][n] * js)) * open;
          let z = this.bz[p][n] + a * this.cz[p][n], s = 1 / (1 - .17 * z), px = (this.bx[p][n] * (1 + off) + a * this.cx[p][n]) * s, py = (this.by[p][n] * (1 + off) + a * this.cy[p][n]) * s, w = 0;
          if (this.state == FLY) {
            w = this.way_[p][n];
            let e = ease(w / .55);
            px = mix(px, this.wx[p][n] + v0 * this.hx[p][n], e);
            py = mix(py, this.wy[p][n] + v0 * this.hy[p][n], e);
          }
          this.x[n] = px * r;
          this.y[n] = py * r;
          let d = clamp(.5 + .42 * z), run = .5 + .5 * (this.pc[p][n] * oc + this.ps[p][n] * os), line = ease((w - .5) / .5);
          run *= run; run *= run; run *= run; // the shine that runs through
          let tail = this.state == FLY ? mix(1, .35 + .65 * n / CELLS, ease(w * 2) * (1 - line)) : 1;
          this.light[n] = mix(mix(.30 + .50 * d + .16 * rim + .9 * run, .30 + .85 * d + .5 * run, k), .55, line) * tail * fade * grow;
          this.white[n] = mix(clamp(1.35 * run * mix(.35, 1, d) + pale * (1 - k) * d), .2, line);
          this.thick[n] = Math.max(.7 * pix, mix(.45, .72, d) * (1 + .3 * run) * u); // half the core of a thread
          this.fat[n] = mix(mix(.95, 2.2, d) * (1 + .3 * run) * dp, 1.1 * u, line); // the radius of a spark
        }
        for (let n = 0; n < NODES; n++) {
          let m = ease(this.loose * 2 - this.melt[p][n]);
          this.show[n] = this.light[n] * (1 - m) * mix(clamp(Math.min(n, CELLS - n) / 6), 1, closed);
          if (m > .01 && n % 2 == 1) sparks = this.spark(sparks, n, this.hash[j * DOTS + (n >> 1)], m, pix);
        }
        if (threads) for (let n = 0; n < CELLS; n++) this.thread(n, round, parts, closed, pix);
      }
      this.corners = sparks;
      this.used = 3 * (3 * RAYS + THREADS * rows * 6 + (sparks - first) / (2 * SIDES) * (3 * SIDES - 2));
    }

    /** One cell of a thread as a smooth curve (Catmull-Rom) of `parts` pieces. */
    thread(n, round, parts, closed, pix) {
      let a = n > 0 ? n - 1 : round ? CELLS - 1 : 0, d = n < CELLS - 1 ? n + 2 : round ? 1 : CELLS;
      let x1 = this.x[n], y1 = this.y[n], x2 = this.x[n + 1], y2 = this.y[n + 1], vx = (x2 - this.x[a]) / 2, vy = (y2 - this.y[a]) / 2, wx = (this.x[d] - x1) / 2, wy = (this.y[d] - y1) / 2;
      let ax = 2 * (x1 - x2) + vx + wx, ay = 2 * (y1 - y2) + vy + wy, bx = 3 * (x2 - x1) - 2 * vx - wx, by = 3 * (y2 - y1) - 2 * vy - wy;
      for (let k = 0; k < (n == CELLS - 1 ? parts + 1 : parts); k++) {
        let f = k / parts, px = ((ax * f + bx) * f + vx) * f + x1, py = ((ay * f + by) * f + vy) * f + y1, dx = (3 * ax * f + 2 * bx) * f + vx, dy = (3 * ay * f + 2 * by) * f + vy;
        let l = Math.sqrt(dx * dx + dy * dy) + 1e-4, tip = mix(clamp(Math.min(n + f, CELLS - n - f) / 6), 1, closed), core = Math.max(0, mix(this.thick[n], this.thick[n + 1], f) * tip - pix / 2), edge = core + pix;
        let c = ink(mix(this.white[n], this.white[n + 1], f), mix(this.show[n], this.show[n + 1], f));
        dx /= l;
        dy /= l;
        this.corner(px + edge * dy, py - edge * dx, c & 0xFFFFFF);
        this.corner(px + core * dy, py - core * dx, c);
        this.corner(px - core * dy, py + core * dx, c);
        this.corner(px - edge * dy, py + edge * dx, c & 0xFFFFFF);
      }
    }

    /** One spark on a thread; `m` 0..1: grows out of it. Returns where the next one begins. */
    spark(at, n, own, m, pix) {
      let radius = mix(this.thick[n], this.fat[n] * (.7 + .6 * own), m), core = Math.max(0, radius - pix / 2), edge = core + pix;
      let c = ink(clamp(this.white[n] + (own > .86 ? .5 * m : 0)), this.light[n] * clamp(m * 3));
      for (let k = 0; k < SIDES; k++) {
        let a = at + k, b = a + SIDES;
        this.xy[2 * a] = this.x[n] + core * ROUNDX[k]; this.xy[2 * a + 1] = this.y[n] + core * ROUNDY[k]; this.rgb[a] = c;
        this.xy[2 * b] = this.x[n] + edge * ROUNDX[k]; this.xy[2 * b + 1] = this.y[n] + edge * ROUNDY[k]; this.rgb[b] = c & 0xFFFFFF;
      }
      return at + 2 * SIDES;
    }

    corner(px, py, c) { this.xy[2 * this.corners] = px; this.xy[2 * this.corners + 1] = py; this.rgb[this.corners++] = c; }

    /** The point of light it all begins with, and the one that leads the flight and writes. */
    glow(r, u, fade) {
      let px = 0, py = 0, a = this.size == BIG ? 0 : clamp(this.age * 12) * (1 - ease((this.age - .25) / .45));
      if (this.state == FLY) {
        let w = this.way(1);
        this.path(w);
        px = this.q[0] * r;
        py = this.q[1] * r;
        a = ease((w - .3) * 3) * fade;
      }
      let core = 7 * u, wide = 24 * u;
      this.corner(px, py, ink(1, a));
      for (let k = 0; k < RAYS; k++) this.corner(px + core * cos(TAU * k / RAYS), py + core * sin(TAU * k / RAYS), ink(0, .5 * a));
      for (let k = 0; k < RAYS; k++) this.corner(px + wide * cos(TAU * k / RAYS), py + wide * sin(TAU * k / RAYS), ink(0, 0));
    }
  }
  return Object.assign(Logic, {DONE, LISTEN, THINK, ANSWER, ERROR, SIGN, FLY, TINY, SMALL, BIG, signX, signY, GAP, LINE, LIGHT});
})();

// ------------------------------------------------------------------ drawing (KiLight.java): WebGL, premultiplied
/** A canvas with the loop. `level()`: loudness 0..1, 0 = nobody measures. It only runs while it is seen. */
function loopCanvas(size, state, level = () => 0) {
  const c = document.createElement('canvas'), l = new LoopLogic(size);
  c.className = 'loop'; c.setAttribute('aria-hidden', 'true');
  const tiny = size === LoopLogic.TINY, gl = tiny ? null : c.getContext('webgl', {premultipliedAlpha: true, antialias: true});
  let last = 0, seen = false, running = false, rest = false;
  const still = () => matchMedia('(prefers-reduced-motion: reduce)').matches;
  let pos, col, idx;
  if (gl) {
    const shader = (type, src) => { const s = gl.createShader(type); gl.shaderSource(s, src); gl.compileShader(s); return s; }, p = gl.createProgram();
    gl.attachShader(p, shader(gl.VERTEX_SHADER, 'attribute vec2 p;attribute vec4 c;uniform vec2 h;varying vec4 v;void main(){gl_Position=vec4(p.x/h.x,-p.y/h.y,0,1);v=vec4(c.rgb*c.a,c.a);}'));
    gl.attachShader(p, shader(gl.FRAGMENT_SHADER, 'precision mediump float;varying vec4 v;void main(){gl_FragColor=v;}'));
    gl.linkProgram(p); gl.useProgram(p);
    const attr = (name, n, type, norm) => { const b = gl.createBuffer(), a = gl.getAttribLocation(p, name); gl.bindBuffer(gl.ARRAY_BUFFER, b); gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, n, type, norm, 0, 0); return b; }; // the buffer stays tied to its attribute
    pos = attr('p', 2, gl.FLOAT, false); col = attr('c', 4, gl.UNSIGNED_BYTE, true);
    idx = gl.createBuffer(); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, idx);
    c.half = gl.getUniformLocation(p, 'h');
    gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
  }
  /** Points, 0xAARRGGBB colours and triangles. */
  function put(xy, argb, tri) {
    const rgba = new Uint8Array(argb.length * 4);
    for (let i = 0; i < argb.length; i++) { const v = argb[i]; rgba[4 * i] = v >>> 16; rgba[4 * i + 1] = v >>> 8; rgba[4 * i + 2] = v; rgba[4 * i + 3] = v >>> 24; }
    gl.bindBuffer(gl.ARRAY_BUFFER, pos); gl.bufferData(gl.ARRAY_BUFFER, xy, gl.STREAM_DRAW);
    gl.bindBuffer(gl.ARRAY_BUFFER, col); gl.bufferData(gl.ARRAY_BUFFER, rgba, gl.STREAM_DRAW);
    gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, tri, gl.STREAM_DRAW); gl.drawElements(gl.TRIANGLES, tri.length, gl.UNSIGNED_SHORT, 0);
  }
  function draw() {
    const box = c.getBoundingClientRect(), dpr = window.devicePixelRatio || 1, w = Math.round(box.width * dpr), h = Math.round(box.height * dpr);
    if (!gl && !tiny || !w || !h) return;
    if (c.width !== w || c.height !== h) { c.width = w; c.height = h; }
    if (tiny) return small(c.getContext('2d'), w, h);
    gl.viewport(0, 0, w, h); gl.uniform2f(c.half, w / 2, h / 2); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT);
    if (l.gone()) return;
    l.mesh(Math.min(w, h) * .45, dpr, 1); // one dp of the player = one CSS pixel
    put(l.xy.subarray(0, 2 * l.corners), l.rgb.subarray(0, l.corners), l.tri.subarray(0, l.used));
  }
  /** One line that crosses itself, and the light that runs on it while something happens. */
  function small(g, w, h) {
    const {signX, signY, GAP, LINE, LIGHT} = LoopLogic, half = Math.min(w, h) / 2, f = l.lightAt();
    g.setTransform(1, 0, 0, 1, 0, 0); g.clearRect(0, 0, w, h); g.translate(w / 2, h / 2);
    g.beginPath();
    for (let k = 0; k <= 72; k++) { const at = GAP + (1 - 2 * GAP) * k / 72; g.lineTo(signX(at) * half, signY(at) * half); }
    g.lineCap = g.lineJoin = 'round'; g.lineWidth = 2 * LINE * half; g.strokeStyle = '#FF6A2B'; g.globalAlpha = l.shown(); g.stroke();
    g.beginPath(); g.arc(signX(f) * half, signY(f) * half, LIGHT * half, 0, 7); g.fillStyle = '#F0F0F2'; g.globalAlpha = l.lightShown() * l.under(f); g.fill();
  }
  function frame(now) {
    if (!c.isConnected) { if (seen) { running = false; gl?.getExtension('WEBGL_lose_context')?.loseContext(); return; } return requestAnimationFrame(frame); }
    const visible = c.getClientRects().length && getComputedStyle(c).visibility !== 'hidden' && (!c.checkVisibility || c.checkVisibility({opacityProperty: true}));
    if (!visible) { last = 0; return setTimeout(() => requestAnimationFrame(frame), 500); }
    seen = true;
    if (still()) { l.still(); draw(); running = false; return; }
    l.step(!last || now - last > 400 ? .016 : Math.min(.1, (now - last) / 1000), level());
    last = now;
    draw();
    if (l.moving() && !(rest && l.since > 1.2)) requestAnimationFrame(frame); else running = false;
  }
  const wake = () => { if (!running) { running = true; last = 0; requestAnimationFrame(frame); } };
  c.set = s => { if (l.state === s) return; l.set(s); wake(); };
  /** Holds still (once the change is through) while nothing plays. */
  c.rest = on => { if (rest === on) return; rest = on; wake(); };
  c.logic = l;
  c.set(state);
  return c;
}
if (typeof module !== 'undefined') module.exports = LoopLogic;
