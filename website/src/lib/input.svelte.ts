// Keyboard and gamepad input, mapped to the launcher's few actions.
//
// Gamepads use the browser's standard mapping, which names buttons by position: 0 is the
// bottom face button, 1 the right one. EmuGo! confirms with the button labelled A, which is
// the bottom one on Xbox-style pads and the right one on Nintendo pads, so the layout is
// detected from the pad's name and vendor id.

import { sounds } from './sounds.svelte';

export type Action = 'up' | 'down' | 'left' | 'right' | 'confirm' | 'back' | 'prev' | 'next' | 'home' | 'sound';
export type Layout = 'xbox' | 'playstation' | 'nintendo' | 'generic';
export type Device = 'keyboard' | 'pointer' | 'gamepad';

type Handler = (action: Action) => boolean | void;

const REPEAT_DELAY = 380;
const REPEAT_RATE = 110;
const STICK = 0.55;

let device = $state<Device>('pointer');
let layout = $state<Layout>('generic');
let toast = $state<{ text: string; key: number } | null>(null);

const handlers: Handler[] = [];
const held = new Map<string, number>(); // action key -> next repeat time
const pressed = new Set<string>();
let polling = false;
let toastTimer: ReturnType<typeof setTimeout> | undefined;

export const input = {
	get device() {
		return device;
	},
	get layout() {
		return layout;
	},
	get toast() {
		return toast;
	},
	usePointer() {
		device = 'pointer';
	}
};

/** Detects the face-button layout from a pad's id, e.g. "Xbox Wireless Controller (STANDARD GAMEPAD Vendor: 045e Product: 0b13)". */
export function detectLayout(id: string): Layout {
	const s = id.toLowerCase();
	if (/045e|xbox|xinput|x-box/.test(s)) return 'xbox';
	if (/057e|nintendo|pro controller|joy-con|joycon/.test(s)) return 'nintendo';
	if (/054c|dualsense|dualshock|playstation|sony|wireless controller/.test(s)) return 'playstation';
	return 'generic';
}

export function layoutName(l: Layout, fallback: string) {
	return { xbox: 'Xbox', playstation: 'PlayStation', nintendo: 'Nintendo', generic: fallback }[l];
}

/**
 * Registers a handler for the current page. The newest handler gets each action first; it
 * returns true when it used it. A fallback handler (the root layout's) goes last instead.
 * Returns the function that removes it again.
 */
export function onAction(handler: Handler, fallback = false) {
	if (fallback) handlers.push(handler);
	else handlers.unshift(handler);
	return () => {
		const i = handlers.indexOf(handler);
		if (i >= 0) handlers.splice(i, 1);
	};
}

function dispatch(action: Action) {
	for (const handler of [...handlers]) if (handler(action)) return;
}

function showToast(text: string) {
	toast = { text, key: Date.now() };
	clearTimeout(toastTimer);
	toastTimer = setTimeout(() => (toast = null), 2600);
}

const KEYS: Record<string, Action> = {
	ArrowUp: 'up',
	ArrowDown: 'down',
	ArrowLeft: 'left',
	ArrowRight: 'right',
	w: 'up',
	s: 'down',
	a: 'left',
	d: 'right',
	Enter: 'confirm',
	' ': 'confirm',
	Escape: 'back',
	Backspace: 'back',
	q: 'prev',
	e: 'next',
	PageUp: 'prev',
	PageDown: 'next',
	Home: 'home',
	m: 'sound'
};

/** Starts listening; call once from the root layout in the browser. */
export function startInput(messages: { connected: (name: string) => string; disconnected: (name: string) => string; generic: string }) {
	const onKey = (event: KeyboardEvent) => {
		if (event.ctrlKey || event.metaKey || event.altKey) return;
		const target = event.target as HTMLElement | null;
		if (target?.closest('input, textarea, select, [contenteditable]')) return;
		const action = KEYS[event.key.length === 1 ? event.key.toLowerCase() : event.key];
		if (!action) {
			if (event.key === 'Tab') device = 'keyboard';
			return;
		}
		event.preventDefault();
		device = 'keyboard';
		sounds.unlock();
		dispatch(action);
	};
	const onPointer = (event: PointerEvent) => {
		if (event.pointerType) device = 'pointer';
		sounds.unlock();
	};
	const onConnect = (event: GamepadEvent) => {
		layout = detectLayout(event.gamepad.id);
		device = 'gamepad';
		sounds.play('connected');
		showToast(messages.connected(layoutName(layout, messages.generic)));
		startPolling();
	};
	const onDisconnect = (event: GamepadEvent) => {
		const name = layoutName(detectLayout(event.gamepad.id), messages.generic);
		sounds.play('disconnected');
		showToast(messages.disconnected(name));
		if (!navigator.getGamepads().some(Boolean)) device = 'pointer';
	};

	window.addEventListener('keydown', onKey);
	window.addEventListener('pointerdown', onPointer, { passive: true });
	window.addEventListener('gamepadconnected', onConnect);
	window.addEventListener('gamepaddisconnected', onDisconnect);
	// A pad that was connected before the page loaded only shows up after its first press.
	if (navigator.getGamepads?.().some(Boolean)) startPolling();

	return () => {
		window.removeEventListener('keydown', onKey);
		window.removeEventListener('pointerdown', onPointer);
		window.removeEventListener('gamepadconnected', onConnect);
		window.removeEventListener('gamepaddisconnected', onDisconnect);
		polling = false;
	};
}

function startPolling() {
	if (polling) return;
	polling = true;
	const tick = (now: number) => {
		if (!polling) return;
		const pads = navigator.getGamepads().filter((p): p is Gamepad => !!p && p.connected);
		if (pads.length === 0) {
			polling = false;
			held.clear();
			pressed.clear();
			return;
		}
		const active = new Set<string>();
		for (const pad of pads) readPad(pad, active);
		for (const key of active) {
			const action = key.split(':')[1] as Action;
			const repeats = action === 'up' || action === 'down' || action === 'left' || action === 'right';
			if (!pressed.has(key)) {
				pressed.add(key);
				held.set(key, now + REPEAT_DELAY);
				fire(action, key);
			} else if (repeats && now >= (held.get(key) ?? Infinity)) {
				held.set(key, now + REPEAT_RATE);
				fire(action, key);
			}
		}
		for (const key of [...pressed]) {
			if (!active.has(key)) {
				pressed.delete(key);
				held.delete(key);
			}
		}
		requestAnimationFrame(tick);
	};
	requestAnimationFrame(tick);
}

function fire(action: Action, key: string) {
	const index = Number(key.split(':')[0]);
	const pad = navigator.getGamepads()[index];
	if (pad) layout = detectLayout(pad.id);
	device = 'gamepad';
	sounds.unlock();
	dispatch(action);
}

function readPad(pad: Gamepad, active: Set<string>) {
	const b = (i: number) => !!pad.buttons[i]?.pressed;
	const x = pad.axes[0] ?? 0;
	const y = pad.axes[1] ?? 0;
	const nintendo = detectLayout(pad.id) === 'nintendo';
	const add = (action: Action) => active.add(`${pad.index}:${action}`);
	if (b(12) || y < -STICK) add('up');
	if (b(13) || y > STICK) add('down');
	if (b(14) || x < -STICK) add('left');
	if (b(15) || x > STICK) add('right');
	if (b(nintendo ? 1 : 0)) add('confirm');
	if (b(nintendo ? 0 : 1)) add('back');
	if (b(4) || b(6)) add('prev');
	if (b(5) || b(7)) add('next');
	if (b(8)) add('sound');
	if (b(9) || b(16)) add('home');
}
