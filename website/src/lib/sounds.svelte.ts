// EmuGo!'s interface sounds, rendered the same way as the app's Sounds.java: soft sine blips
// with a little second harmonic and short exponential decays.

export type Sound =
	| 'move'
	| 'select'
	| 'back'
	| 'open'
	| 'close'
	| 'toggleOn'
	| 'toggleOff'
	| 'launch'
	| 'connected'
	| 'disconnected'
	| 'shutter';

const STORAGE_KEY = 'emugo-sounds';

let context: AudioContext | null = null;
let master: GainNode | null = null;
const buffers = new Map<Sound, AudioBuffer>();
let shutter: Promise<AudioBuffer | null> | null = null;
let lastMove = 0;

let enabled = $state(true);

export const sounds = {
	get enabled() {
		return enabled;
	},
	/** Reads the saved choice; call once in the browser. */
	init() {
		enabled = localStorage.getItem(STORAGE_KEY) !== 'off';
	},
	toggle() {
		enabled = !enabled;
		localStorage.setItem(STORAGE_KEY, enabled ? 'on' : 'off');
		if (enabled) {
			unlock();
			play('toggleOn', true);
		}
	},
	play: (sound: Sound) => play(sound),
	unlock: () => unlock()
};

/** Browsers start audio suspended until the visitor clicks or presses a key. */
function unlock() {
	if (!enabled) return;
	if (!context) {
		const Ctor = window.AudioContext ?? (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
		if (!Ctor) return;
		context = new Ctor({ latencyHint: 'interactive' });
		master = context.createGain();
		master.gain.value = 0.8;
		master.connect(context.destination);
	}
	if (context.state === 'suspended') context.resume().catch(() => {});
}

function play(sound: Sound, force = false) {
	if (!enabled && !force) return;
	if (sound === 'move') {
		// Held D-pads repeat fast; a tick per row would turn into a buzz.
		const now = performance.now();
		if (now - lastMove < 45) return;
		lastMove = now;
	}
	unlock();
	if (!context || !master || context.state !== 'running') return;
	if (sound === 'shutter') {
		shutter ??= fetch('/shutter.ogg')
			.then((r) => r.arrayBuffer())
			.then((data) => context!.decodeAudioData(data))
			.catch(() => null);
		shutter.then((buffer) => buffer && start(buffer));
		return;
	}
	let buffer = buffers.get(sound);
	if (!buffer) {
		buffer = render(context, sound);
		buffers.set(sound, buffer);
	}
	start(buffer);
}

function start(buffer: AudioBuffer) {
	const source = context!.createBufferSource();
	source.buffer = buffer;
	source.connect(master!);
	source.start();
}

function render(ctx: AudioContext, sound: Sound): AudioBuffer {
	const rate = ctx.sampleRate;
	const seconds = (value: number) => Math.round(value * rate);

	// A tone: frequency glides from f0 to f1, volume decays exponentially after a 2 ms attack.
	const tone = (out: Float32Array, startAt: number, length: number, f0: number, f1: number, gain: number, decay: number) => {
		const n = Math.min(out.length - startAt, Math.round(length * rate));
		let phase = 0;
		for (let i = 0; i < n; i++) {
			const t = i / rate;
			const f = f0 + (f1 - f0) * (i / n);
			phase += (2 * Math.PI * f) / rate;
			const attack = Math.min(1, t / 0.002);
			const release = Math.min(1, (n - i) / (rate * 0.004));
			const envelope = attack * release * Math.exp(-t * decay);
			out[startAt + i] += gain * envelope * (Math.sin(phase) * 0.85 + Math.sin(phase * 2) * 0.15);
		}
	};

	let out: Float32Array;
	switch (sound) {
		case 'move':
			out = new Float32Array(seconds(0.03));
			tone(out, 0, 0.03, 1900, 1900, 0.16, 160);
			break;
		case 'select':
			out = new Float32Array(seconds(0.11));
			tone(out, 0, 0.05, 880, 880, 0.3, 50);
			tone(out, seconds(0.045), 0.065, 1320, 1320, 0.3, 45);
			break;
		case 'back':
			out = new Float32Array(seconds(0.1));
			tone(out, 0, 0.045, 1180, 1180, 0.26, 55);
			tone(out, seconds(0.04), 0.06, 790, 790, 0.26, 50);
			break;
		case 'open':
			out = new Float32Array(seconds(0.12));
			tone(out, 0, 0.12, 520, 980, 0.24, 22);
			break;
		case 'close':
			out = new Float32Array(seconds(0.12));
			tone(out, 0, 0.12, 980, 520, 0.24, 22);
			break;
		case 'toggleOn':
			out = new Float32Array(seconds(0.16));
			tone(out, 0, 0.08, 1046.5, 1046.5, 0.26, 35);
			tone(out, seconds(0.06), 0.1, 1568, 1568, 0.26, 30);
			break;
		case 'toggleOff':
			out = new Float32Array(seconds(0.16));
			tone(out, 0, 0.08, 1568, 1568, 0.24, 35);
			tone(out, seconds(0.06), 0.1, 1046.5, 1046.5, 0.24, 30);
			break;
		case 'connected':
			// A fifth, then the octave: settled and bright.
			out = new Float32Array(seconds(0.3));
			tone(out, 0, 0.12, 783.99, 783.99, 0.22, 22);
			tone(out, seconds(0.09), 0.2, 1174.66, 1174.66, 0.22, 16);
			tone(out, seconds(0.09), 0.2, 1567.98, 1567.98, 0.12, 16);
			break;
		case 'disconnected':
			// A falling glide that fades out, like a line going dead.
			out = new Float32Array(seconds(0.4));
			tone(out, 0, 0.4, 880, 330, 0.24, 7);
			break;
		case 'launch':
		default: {
			// C, E, G and the octave: a short rising arpeggio.
			out = new Float32Array(seconds(0.34));
			const notes = [523.25, 659.25, 783.99, 1046.5];
			notes.forEach((note, i) => tone(out, seconds(0.055 * i), 0.17, note, note, 0.22, 18));
			break;
		}
	}
	const buffer = ctx.createBuffer(1, out.length, rate);
	buffer.copyToChannel(out as Float32Array<ArrayBuffer>, 0);
	return buffer;
}
