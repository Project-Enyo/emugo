<script lang="ts">
	import { m } from '#lib/paraglide/messages.js';
	import { OBTAINIUM, RELEASES } from '#lib/content.ts';
	import SplitView from '#lib/components/SplitView.svelte';
	import type { PageProps } from './$types';

	let { data }: PageProps = $props();
	const version = $derived(data.release ? `v${data.release.version}` : '');

	const items = $derived([
		{ title: m.dl_apk(), detail: m.dl_apk_detail({ version }), href: '/download/apk', aside: version },
		{ title: m.dl_obtainium(), detail: m.dl_obtainium_detail(), href: OBTAINIUM, aside: '' },
		{ title: m.dl_releases(), detail: m.dl_releases_detail(), href: RELEASES, aside: 'GitHub' }
	]);
</script>

<SplitView
	title={m.nav_download()}
	section="download"
	count={items.length}
	href={(i) => items[i].href}
	linkSound={(i) => (i === 0 ? 'launch' : 'select')}
>
	{#snippet row(i)}
		<span>{items[i].title}</span>
		{#if items[i].aside}<span class="dim aside">{items[i].aside}</span>{/if}
	{/snippet}
	{#snippet panel(i)}
		<div class="card">
			<img src="/logo.png" alt="" width="160" height="160" />
			<div>
				<p class="panel-title">EmuGo!</p>
				{#if version}<p class="dim small">{m.dl_latest()}: {version}</p>{/if}
				<p class="dim small">{m.dl_requirements()}</p>
			</div>
		</div>
		<p class="panel-text">{items[i].detail}</p>
		<p class="panel-text legal">{m.legal()}</p>
	{/snippet}
</SplitView>

<style>
	.aside {
		font-size: 0.75em;
	}
	.card {
		display: flex;
		align-items: center;
		gap: 1em;
	}
	.card img {
		width: 4.2em;
		height: 4.2em;
		border-radius: 22%;
	}
	.card .panel-title {
		display: block;
		margin: 0 0 0.25em;
	}
	.small {
		margin: 0.15em 0 0;
		font-size: 0.72em;
	}
	.legal {
		color: #7a7a78;
		font-size: 0.55em;
	}
</style>
