<script lang="ts">
	import { m } from '#lib/paraglide/messages.js';
	import { features, shotLabels, shotUrl } from '#lib/content.ts';
	import SplitView from '#lib/components/SplitView.svelte';
	import Viewer from '#lib/components/Viewer.svelte';

	let selected = $state(0);
	let viewing = $state<number | null>(null);
	const pictures = $derived(features.map((f) => ({ src: shotUrl(f.shot), label: shotLabels[f.shot]() })));
</script>

<SplitView
	title={m.nav_features()}
	section="features"
	count={features.length}
	bind:selected
	backdrop={(i) => shotUrl(features[i].shot)}
	onconfirm={(i) => {
		viewing = i;
	}}
	paused={viewing !== null}
>
	{#snippet row(i)}
		<span>{features[i].title()}</span>
	{/snippet}
	{#snippet panel(i)}
		<p class="panel-title">{features[i].title()}</p>
		<button class="zoom" onclick={() => (viewing = i)} aria-label={shotLabels[features[i].shot]()}>
			<img class="shot" src={shotUrl(features[i].shot)} alt={shotLabels[features[i].shot]()} width="1600" height="900" />
		</button>
		<p class="panel-text">{features[i].detail()}</p>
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
