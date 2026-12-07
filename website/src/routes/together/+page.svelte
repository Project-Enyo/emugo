<script lang="ts">
	import { m } from '#lib/paraglide/messages.js';
	import { input } from '#lib/input.svelte.ts';
	import SplitView from '#lib/components/SplitView.svelte';

	const items = [
		{ title: m.t_nearby, detail: m.t_nearby_detail },
		{ title: m.t_online, detail: m.t_online_detail },
		{ title: m.t_same, detail: m.t_same_detail },
		{ title: m.t_gba, detail: m.t_gba_detail },
		{ title: m.t_wireless, detail: m.t_wireless_detail },
		{ title: m.t_gb, detail: m.t_gb_detail }
	];

	// An example code of eight presses, in the visitor's button layout.
	const code = $derived(
		input.layout === 'playstation'
			? ['✕', '○', '↑', '□', '←', '△', 'R1', 'L1']
			: input.layout === 'nintendo'
				? ['A', 'B', '↑', 'X', '←', 'Y', 'R', 'L']
				: ['A', 'B', '↑', 'X', '←', 'Y', 'RB', 'LB']
	);
</script>

<SplitView title={m.nav_together()} section="together" count={items.length} onconfirm={() => false}>
	{#snippet row(i)}
		<span>{items[i].title()}</span>
	{/snippet}
	{#snippet panel(i)}
		<p class="panel-title">{items[i].title()}</p>
		{#if i === 1}
			<div class="code" aria-hidden="true">
				{#each code as key, k (k)}<span>{key}</span>{/each}
			</div>
		{/if}
		<p class="panel-text">{items[i].detail()}</p>
		<p class="panel-text dim">{m.t_rules()}</p>
	{/snippet}
</SplitView>

<style>
	.code {
		display: flex;
		flex-wrap: wrap;
		gap: 0.45em;
		margin-bottom: 0.4em;
	}
	.code span {
		display: grid;
		place-items: center;
		width: 2.3em;
		height: 2.3em;
		border: 0.1em solid var(--fg);
		border-radius: 50%;
		font-weight: 700;
		font-size: 0.85em;
		animation: pop 0.3s ease-out backwards;
	}
	.code span:nth-child(n + 7) {
		width: auto;
		padding: 0 0.6em;
		border-radius: 0.5em;
	}
	.code span:nth-child(2) { animation-delay: 0.05s; }
	.code span:nth-child(3) { animation-delay: 0.1s; }
	.code span:nth-child(4) { animation-delay: 0.15s; }
	.code span:nth-child(5) { animation-delay: 0.2s; }
	.code span:nth-child(6) { animation-delay: 0.25s; }
	.code span:nth-child(7) { animation-delay: 0.3s; }
	.code span:nth-child(8) { animation-delay: 0.35s; }
	@keyframes pop {
		from {
			opacity: 0;
			scale: 0.6;
		}
	}
</style>
