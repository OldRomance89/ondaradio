'use strict';

/*
 * Volume uniforme per la versione Windows: stesso algoritmo dell'app Android (AutoGain).
 * Misura il livello medio, alza le radio deboli e abbassa quelle forti (max ±12 dB) in modo
 * graduale; un limitatore finale evita la distorsione. Il volume scelto dall'utente viene
 * applicato dopo, così non interferisce con la misura.
 */
class Leveler {
  constructor() {
    this.ctx = null;
    this.enabled = true;
    this.volume = 0.8;
    this.levelDb = NaN;
    this.blocks = 0;
    this.timer = 0;
  }

  /** Collega l'elemento audio al grafo Web Audio (da chiamare dopo un clic dell'utente). */
  attach(audioEl) {
    if (this.ctx) {
      if (this.ctx.state === 'suspended') this.ctx.resume().catch(() => {});
      return true;
    }
    try {
      const ctx = new AudioContext();
      const source = ctx.createMediaElementSource(audioEl);
      this.analyser = ctx.createAnalyser();
      this.analyser.fftSize = 2048;
      this.agc = ctx.createGain();
      this.limiter = ctx.createDynamicsCompressor();
      this.limiter.threshold.value = -3;
      this.limiter.knee.value = 3;
      this.limiter.ratio.value = 20;
      this.limiter.attack.value = 0.003;
      this.limiter.release.value = 0.15;
      this.output = ctx.createGain();
      source.connect(this.analyser);
      this.analyser.connect(this.agc);
      this.agc.connect(this.limiter);
      this.limiter.connect(this.output);
      this.output.connect(ctx.destination);
      this.buffer = new Float32Array(this.analyser.fftSize);
      this.ctx = ctx;
      this.setVolume(this.volume);
      this.timer = setInterval(() => this.tick(), 50);
      return true;
    } catch (_) {
      return false;
    }
  }

  /** Nuova stazione: si riparte da guadagno neutro e ci si adatta in fretta. */
  reset() {
    this.levelDb = NaN;
    this.blocks = 0;
    if (this.agc) this.agc.gain.setTargetAtTime(1, this.ctx.currentTime, 0.05);
  }

  setEnabled(on) {
    this.enabled = on;
    if (!on && this.agc) this.agc.gain.setTargetAtTime(1, this.ctx.currentTime, 0.1);
    if (on) this.reset();
  }

  setVolume(v) {
    this.volume = v;
    if (this.output) this.output.gain.setTargetAtTime(v, this.ctx.currentTime, 0.02);
  }

  /** true se all'ingresso del grafo arriva solo silenzio digitale (tutti campioni a zero). */
  isSilent() {
    if (!this.ctx || this.ctx.state !== 'running') return true;
    this.analyser.getFloatTimeDomainData(this.buffer);
    for (let i = 0; i < this.buffer.length; i++) if (this.buffer[i] !== 0) return false;
    return true;
  }

  tick() {
    if (!this.enabled || !this.ctx || this.ctx.state !== 'running') return;
    this.analyser.getFloatTimeDomainData(this.buffer);
    let sum = 0;
    for (let i = 0; i < this.buffer.length; i++) sum += this.buffer[i] * this.buffer[i];
    const rms = Math.sqrt(sum / this.buffer.length);
    const db = rms > 0 ? 20 * Math.log10(rms) : -120;
    this.blocks++;
    if (db < Leveler.SILENCE_DB) return; // pausa o silenzio: non si adatta

    let tau = 4.0;
    if (this.blocks < 40) tau = 0.4;
    else if (!Number.isNaN(this.levelDb) && db > this.levelDb) tau = 1.5;
    const alpha = 1 - Math.exp(-0.05 / tau);
    this.levelDb = Number.isNaN(this.levelDb) ? db : this.levelDb + alpha * (db - this.levelDb);

    const desiredDb = Math.min(Leveler.MAX_BOOST, Math.max(Leveler.MAX_CUT, Leveler.TARGET_DB - this.levelDb));
    this.agc.gain.setTargetAtTime(10 ** (desiredDb / 20), this.ctx.currentTime, 0.05);
  }
}
Leveler.TARGET_DB = -18;
Leveler.MAX_BOOST = 12;
Leveler.MAX_CUT = -12;
Leveler.SILENCE_DB = -50;

window.Leveler = Leveler;
