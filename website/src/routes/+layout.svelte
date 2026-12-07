<script lang="ts">
	import '@fontsource/nunito/400.css';
	import '@fontsource/nunito/700.css';
	import { onMount } from 'svelte';
	import { page } from '$app/state';
	import { m } from '#lib/paraglide/messages.js';
	import { getLocale, setLocale } from '#lib/paraglide/runtime.js';
	import { input, onAction, startInput } from '#lib/input.svelte.ts';
	import { sounds } from '#lib/sounds.svelte.ts';
	import { ui } from '#lib/ui.svelte.ts';
	import Glyph from '#lib/components/Glyph.svelte';
	import type { LayoutProps } from './$types';

	let { children }: LayoutProps = $props();

	let time = $state('');
	const home = $derived(page.url.pathname === '/');

	onMount(() => {
		sounds.init();
		const stop = startInput({
			connected: (name) => m.controller_connected({ name }),
			disconnected: (name) => m.controller_disconnected({ name }),
			generic: m.controller_generic()
		});
		const off = onAction((action) => {
			if (action !== 'sound') return false;
			toggleSound();
			return true;
		}, true);
		const clock = () =>
			(time = new Intl.DateTimeFormat(getLocale(), { hour: '2-digit', minute: '2-digit' }).format(new Date()));
		clock();
		const timer = setInterval(clock, 5000);
		return () => {
			stop();
			off();
			clearInterval(timer);
		};
	});

	function toggleSound() {
		if (sounds.enabled) sounds.play('toggleOff');
		sounds.toggle();
	}

	function switchLanguage() {
		sounds.play('select');
		setLocale(getLocale() === 'de' ? 'en' : 'de');
	}
</script>

<svelte:head>
	<title>{m.meta_title()}</title>
	<meta name="description" content={m.meta_description()} />
	<meta property="og:title" content="EmuGo!" />
	<meta property="og:description" content={m.meta_description()} />
	<meta property="og:image" content="{page.url.origin}/shots/{getLocale() === 'de' ? 'de' : 'en'}-recent.webp" />
	<meta property="og:type" content="website" />
	<meta name="twitter:card" content="summary_large_image" />
</svelte:head>

<div class="backdrop" aria-hidden="true">
	{#key ui.backdrop}
		{#if ui.backdrop}<img src={ui.backdrop} alt="" />{/if}
	{/key}
</div>

<div class="screen">
	<header class="status">
		{#if !home}
			<a class="brand" href="/" aria-label={m.back_home()} onclick={() => sounds.play('back')}>
				<img src="/logo.png" alt="" width="40" height="40" />EmuGo!
			</a>
		{/if}
		<div class="tray">
			<button class="tray-button" onclick={switchLanguage} title={m.switch_language_label()} lang={getLocale() === 'de' ? 'en' : 'de'}>
				{m.switch_language()}
			</button>
			<button
				class="tray-button icon"
				onclick={toggleSound}
				aria-pressed={sounds.enabled}
				title={sounds.enabled ? m.sound_on() : m.sound_off()}
				aria-label={sounds.enabled ? m.sound_on() : m.sound_off()}
			>
				<svg viewBox="0 0 24 24" aria-hidden="true">
					<path d="M4 9.5v5h3.5L12 19V5L7.5 9.5z" fill="currentColor" />
					{#if sounds.enabled}
						<path d="M15.5 8.5a5 5 0 0 1 0 7M18 6a8.5 8.5 0 0 1 0 12" />
					{:else}
						<path d="M16 9.5l5 5m0-5l-5 5" />
					{/if}
				</svg>
			</button>
			<span class="clock">{time}</span>
		</div>
	</header>

	<main>
		{@render children()}
	</main>

	<footer class="hints" class:show={input.device !== 'pointer'}>
		<span><Glyph button="confirm" />{m.hint_select()}</span>
		{#if !home}<span><Glyph button="back" />{m.hint_back()}</span>
			<span><Glyph button="sections" />{m.hint_sections()}</span>{/if}
		<span><Glyph button="sound" />{m.hint_sound()}</span>
	</footer>
</div>

{#key input.toast?.key}
	{#if input.toast}
		<div class="toast" role="status">{input.toast.text}</div>
	{/if}
{/key}

<style>
	:global {
		:root {
			--bg: #060606;
			--fg: #f5f5f3;
			--pill: #f5f5f3;
			--on-pill: #111;
			--dim: #9b9b9b;
			color-scheme: dark;
		}
		*,
		*::before,
		*::after {
			box-sizing: border-box;
		}
		html {
			background: var(--bg);
			color: var(--fg);
			font-family: 'Nunito', system-ui, sans-serif;
			font-size: clamp(15px, min(1.5vw, 2.55vh), 34px);
			-webkit-font-smoothing: antialiased;
			-webkit-tap-highlight-color: transparent;
		}
		body {
			margin: 0;
			min-height: 100dvh;
		}
		h1 {
			font-size: 1.27em;
			font-weight: 700;
			line-height: 1.2;
			padding-inline: 0.75em;
		}
		a {
			color: inherit;
		}
		button {
			font: inherit;
			color: inherit;
			background: none;
			border: 0;
			cursor: pointer;
		}
		/* The selection pill: the one bright thing on screen. */
		.pill {
			color: var(--fg);
			text-decoration: none;
			border-radius: 999px;
			outline: none;
			transition:
				background-color 0.09s ease-out,
				color 0.09s ease-out;
		}
		.pill.active {
			background: var(--pill);
			color: var(--on-pill);
		}
		.pill.active .dim {
			color: #3d3d3d;
		}
		.pill:focus-visible {
			box-shadow: 0 0 0 0.12em var(--bg), 0 0 0 0.24em var(--pill);
		}
		.dim {
			color: var(--dim);
		}
		.shot {
			display: block;
			width: 100%;
			height: auto;
			aspect-ratio: 16 / 9;
			object-fit: cover;
			border-radius: 0.55em;
			background: #111;
			box-shadow: 0 1em 3em rgb(0 0 0 / 0.45);
		}
		.panel-text {
			margin: 1.1em 0 0;
			color: #cfcfcd;
			font-size: 0.82em;
			line-height: 1.5;
			max-width: 38em;
		}
		.panel-title {
			margin: 0 0 0.9em;
			font-size: 1.27em;
			font-weight: 700;
			line-height: 1.2;
		}
		@media (max-width: 899px) {
			.panel-title {
				display: none;
			}
		}
		@media (prefers-reduced-motion: reduce) {
			* {
				animation: none !important;
				transition: none !important;
				scroll-behavior: auto !important;
			}
		}
	}

	.backdrop {
		position: fixed;
		inset: 0;
		z-index: -1;
		overflow: hidden;
		background: var(--bg);
	}
	.backdrop img {
		position: absolute;
		inset: -6%;
		width: 112%;
		height: 112%;
		object-fit: cover;
		filter: blur(28px) saturate(1.15) brightness(0.34);
		animation: fade-in 0.35s ease-out;
	}
	@keyframes fade-in {
		from {
			opacity: 0;
		}
	}

	/* Like the app, the screen itself never scrolls on wide screens: lists scroll inside it. */
	.screen {
		display: grid;
		grid-template-rows: auto minmax(0, 1fr) auto;
		height: 100dvh;
		overflow: hidden;
		padding: 0 1.1em;
	}
	.status {
		display: flex;
		align-items: center;
		gap: 1em;
		height: 4.6em;
		font-size: 0.72em;
	}
	.brand {
		display: flex;
		align-items: center;
		gap: 0.5em;
		font-weight: 700;
		font-size: 1.2em;
		text-decoration: none;
	}
	.brand img {
		width: 1.6em;
		height: 1.6em;
		border-radius: 22%;
	}
	.tray {
		display: flex;
		align-items: center;
		gap: 1.1em;
		margin-left: auto;
		color: #d9d9d7;
	}
	.tray-button {
		padding: 0.25em 0.6em;
		border-radius: 999px;
	}
	.tray-button:hover,
	.tray-button:focus-visible {
		background: rgb(255 255 255 / 0.12);
		outline: none;
	}
	.tray-button.icon {
		display: grid;
		place-items: center;
		padding: 0.25em;
	}
	.tray svg {
		width: 1.45em;
		height: 1.45em;
		fill: none;
		stroke: currentColor;
		stroke-width: 1.8;
		stroke-linecap: round;
	}
	.clock {
		min-width: 2.8em;
		color: var(--dim);
		font-variant-numeric: tabular-nums;
	}
	main {
		display: flex;
		align-items: flex-start;
		justify-content: center;
		min-width: 0;
		min-height: 0;
		padding-top: 1.6em;
	}
	.hints {
		display: flex;
		align-items: center;
		gap: 1.6em;
		height: 3.4em;
		font-size: 0.7em;
		font-weight: 700;
		color: #bdbdbb;
		visibility: hidden;
	}
	.hints.show {
		visibility: visible;
	}
	.hints span {
		display: inline-flex;
		align-items: center;
		gap: 0.5em;
	}
	@media (hover: hover) {
		.hints {
			visibility: visible;
		}
	}
	@media (max-width: 899px) {
		.hints:not(.show) {
			display: none;
		}
		/* Phones scroll the page: details open under each entry there. */
		.screen {
			height: auto;
			min-height: 100dvh;
			overflow: visible;
		}
		main {
			padding-top: 0.6em;
			padding-bottom: 2em;
		}
	}
	.toast {
		position: fixed;
		top: 1.2em;
		left: 50%;
		translate: -50% 0;
		z-index: 60;
		padding: 0.55em 1.2em;
		border-radius: 999px;
		background: var(--pill);
		color: var(--on-pill);
		font-size: 0.75em;
		font-weight: 700;
		box-shadow: 0 0.6em 2em rgb(0 0 0 / 0.5);
		animation: drop 2.6s ease-in-out forwards;
	}
	@keyframes drop {
		0% {
			opacity: 0;
			translate: -50% -60%;
		}
		8%,
		85% {
			opacity: 1;
			translate: -50% 0;
		}
		100% {
			opacity: 0;
		}
	}
</style>
