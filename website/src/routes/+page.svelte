<script lang="ts">
	// Home: the app's centered list on black.
	import { goto } from '$app/navigation';
	import { m } from '#lib/paraglide/messages.js';
	import { DISCORD, REPO, sections } from '#lib/content.ts';
	import { onAction } from '#lib/input.svelte.ts';
	import { sounds } from '#lib/sounds.svelte.ts';
	import { ui } from '#lib/ui.svelte.ts';
	import type { PageProps } from './$types';

	let { data }: PageProps = $props();

	const entries = $derived([
		...sections.map((s) => ({
			href: s.href,
			label: s.label(),
			aside: s.id === 'download' && data.release ? `v${data.release.version}` : ''
		})),
		{ href: REPO, label: m.nav_source(), aside: 'GitHub' },
		{ href: DISCORD, label: m.nav_discord(), aside: 'discord.gg' }
	]);

	const rows: HTMLAnchorElement[] = $state([]);

	function select(i: number, focus = true) {
		if (i < 0 || i >= entries.length || i === ui.homeIndex) return;
		ui.homeIndex = i;
		sounds.play('move');
		if (focus) {
			rows[i]?.focus({ preventScroll: true });
			rows[i]?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
		}
	}

	$effect(() =>
		onAction((action) => {
			switch (action) {
				case 'up':
					select(ui.homeIndex - 1);
					return true;
				case 'down':
					select(ui.homeIndex + 1);
					return true;
				case 'confirm':
				case 'right':
					sounds.play('select');
					rows[ui.homeIndex]?.click();
					return true;
				case 'next':
				case 'prev': {
					const i = action === 'next' ? 0 : sections.length - 1;
					ui.homeIndex = i;
					sounds.play('move');
					goto(sections[i].href);
					return true;
				}
			}
		})
	);
</script>

<div class="home">
	<div class="intro">
		<img src="/logo.png" alt="" width="96" height="96" />
		<div>
			<h1>EmuGo!</h1>
			<p class="dim">{m.tagline()}</p>
		</div>
	</div>

	<nav>
		<ul role="list">
			{#each entries as entry, i (entry.href)}
				<li>
					<a
						bind:this={rows[i]}
						class="pill row"
						class:active={i === ui.homeIndex}
						href={entry.href}
						aria-current={i === ui.homeIndex ? 'true' : undefined}
						onpointermove={(e) => e.pointerType === 'mouse' && select(i, false)}
						onfocus={() => select(i, false)}
						onclick={() => sounds.play('select')}
					>
						<span>{entry.label}</span>
						{#if entry.aside}<span class="dim aside">{entry.aside}</span>{/if}
					</a>
				</li>
			{/each}
		</ul>
	</nav>

	<p class="legal">{m.legal()} <br />{m.made_by()}</p>
</div>

<style>
	.home {
		display: flex;
		flex-direction: column;
		width: min(46.3vw, 100%);
		min-width: min(100%, 24em);
		max-height: 100%;
	}
	nav {
		min-height: 0;
		overflow-y: auto;
		scrollbar-width: none;
	}
	nav::-webkit-scrollbar {
		display: none;
	}
	@media (max-width: 899px) {
		.home {
			max-height: none;
		}
	}
	.intro {
		display: flex;
		align-items: center;
		gap: 0.8em;
		margin: 0 0 1.2em;
		padding-inline: 0.95em;
	}
	.intro img {
		width: 2.6em;
		height: 2.6em;
		border-radius: 22%;
	}
	.intro h1 {
		margin: 0;
		padding: 0;
	}
	.intro p {
		margin: 0.1em 0 0;
		font-size: 0.7em;
	}
	ul {
		margin: 0;
		padding: 0;
		list-style: none;
	}
	.row {
		display: flex;
		align-items: center;
		justify-content: space-between;
		height: 2.375em;
		padding: 0 0.95em;
	}
	.aside {
		font-size: 0.75em;
	}
	.legal {
		margin: 2.2em 0 0;
		padding-inline: 1.3em;
		color: #6f6f6d;
		font-size: 0.48em;
		line-height: 1.55;
	}
</style>
