<script lang="ts">
	import { m } from '#lib/paraglide/messages.js';
	import { DISCORD, REPO } from '#lib/content.ts';
	import SplitView from '#lib/components/SplitView.svelte';

	const steps = [
		{ title: m.s_install, detail: m.s_install_detail, href: '/download' },
		{ title: m.s_dump, detail: m.s_dump_detail },
		{ title: m.s_folder, detail: m.s_folder_detail, tree: true },
		{ title: m.s_layout, detail: m.s_layout_detail },
		{ title: m.s_bios, detail: m.s_bios_detail },
		{ title: m.s_play, detail: m.s_play_detail },
		{ title: m.nav_source, detail: m.src_detail, href: REPO, aside: 'GitHub' },
		{ title: m.nav_discord, detail: m.discord_detail, href: DISCORD, aside: 'Discord' }
	];
	const numbered = steps.length - 2; // the links at the end are not steps
</script>

<SplitView title={m.nav_start()} section="start" count={steps.length} href={(i) => steps[i].href} onconfirm={() => false}>
	{#snippet row(i)}
		<span>{#if i < numbered}<span class="num">{i + 1}</span>{/if}{steps[i].title()}</span>
		{#if steps[i].href}<span class="dim aside">{steps[i].aside ?? '›'}</span>{/if}
	{/snippet}
	{#snippet panel(i)}
		<p class="panel-title">{steps[i].title()}</p>
		{#if steps[i].tree}
			<pre>Games/
├── bios/
├── gb/  gba/  snes/  psx/  …
└── emugo/
    ├── settings.json
    ├── saves/
    ├── screenshots/
    └── cores/</pre>
		{/if}
		<p class="panel-text">{steps[i].detail()}</p>
	{/snippet}
</SplitView>

<style>
	.num {
		display: inline-block;
		min-width: 1.4em;
		opacity: 0.5;
		font-variant-numeric: tabular-nums;
	}
	.aside {
		font-size: 0.75em;
	}
	pre {
		margin: 0;
		padding: 0.9em 1.1em;
		border-radius: 0.55em;
		background: rgb(255 255 255 / 0.07);
		font-size: 0.66em;
		line-height: 1.5;
		overflow-x: auto;
	}
</style>
