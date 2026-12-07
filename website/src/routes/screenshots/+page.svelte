<script lang="ts">
	import { m } from '#lib/paraglide/messages.js';
	import { shotLabels, shotUrl, type Shot } from '#lib/content.ts';
	import { sounds } from '#lib/sounds.svelte.ts';
	import SplitView from '#lib/components/SplitView.svelte';
	import Viewer from '#lib/components/Viewer.svelte';

	const shots: Shot[] = ['home', 'recent', 'library', 'games', 'select', 'kirby', 'pause', 'drilldozer', 'settings'];
	let selected = $state(0);
	let viewing = $state<number | null>(null);
	const pictures = $derived(shots.map((s) => ({ src: shotUrl(s), label: shotLabels[s]() })));

	function open(i: number) {
		viewing = i;
		sounds.play('shutter');
		return false; // the shutter is the sound
	}
</script>

<SplitView
	title={m.nav_screenshots()}
	section="screenshots"
	count={shots.length}
	bind:selected
	backdrop={(i) => shotUrl(shots[i])}
	onconfirm={open}
	paused={viewing !== null}
>
	{#snippet row(i)}
		<span>{shotLabels[shots[i]]()}</span>
	{/snippet}
	{#snippet panel(i)}
		<p class="panel-title">{shotLabels[shots[i]]()}</p>
		<button class="zoom" onclick={() => open(i)} aria-label={shotLabels[shots[i]]()}>
			<img class="shot" src={shotUrl(shots[i])} alt={shotLabels[shots[i]]()} width="1600" height="900" />
		</button>
		<p class="panel-text dim">{m.shot_caption()}</p>
	{/snippet}
</SplitView>

{#if viewing !== null}
	<Viewer {pictures} bind:index={viewing} onclose={() => (selected = viewing ?? selected, viewing = null)} />
{/if}

<style>
	.zoom {
		display: block;
		width: 100%;
		padding: 0;
		cursor: zoom-in;
	}
</style>
