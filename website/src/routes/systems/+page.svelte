<script lang="ts">
	import { m } from '#lib/paraglide/messages.js';
	import { systems } from '#lib/content.ts';
	import SplitView from '#lib/components/SplitView.svelte';
</script>

<SplitView title={m.nav_systems()} section="systems" count={systems.length} onconfirm={() => false}>
	{#snippet row(i)}
		<span class="name">{systems[i].name}</span>
	{/snippet}
	{#snippet panel(i)}
		{@const s = systems[i]}
		<p class="panel-title">{s.name}</p>
		<dl>
			<dt>{m.sys_folder()}</dt>
			<dd>
				{#each s.folders as folder (folder)}<code>{folder}</code>{/each}
			</dd>
			{#if s.core}
				<dt>{m.sys_core()}</dt>
				<dd>{s.core}</dd>
			{/if}
			{#if s.apps || s.noApp}
				<dt>{m.sys_app()}</dt>
				<dd>{s.apps ? s.apps.join(', ') : m.sys_none_yet()}</dd>
			{/if}
		</dl>
		<p class="panel-text">{m.sys_intro()}</p>
	{/snippet}
</SplitView>

<style>
	.name {
		overflow: hidden;
		white-space: nowrap;
		text-overflow: ellipsis;
	}
	dl {
		display: grid;
		grid-template-columns: auto 1fr;
		gap: 0.75em 2em;
		margin: 0;
		font-size: 0.9em;
	}
	dt {
		color: var(--dim);
	}
	dd {
		margin: 0;
		display: flex;
		flex-wrap: wrap;
		gap: 0.35em;
	}
	code {
		padding: 0.05em 0.45em;
		border-radius: 0.35em;
		background: rgb(255 255 255 / 0.1);
		font-size: 0.85em;
	}
</style>
