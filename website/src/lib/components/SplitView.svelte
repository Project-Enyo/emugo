<script lang="ts">
	// The app's list-with-side-panel screen (Recent, a system's games): a list on the left with
	// one white pill, details of the selected entry on the right, its picture blurred behind.
	import type { Snippet } from 'svelte';
	import { onAction } from '#lib/input.svelte.ts';
	import { sounds } from '#lib/sounds.svelte.ts';
	import { ui, stepSection, goHome } from '#lib/ui.svelte.ts';

	type Props = {
		title: string;
		section: string;
		count: number;
		selected?: number;
		row: Snippet<[number, boolean]>;
		panel: Snippet<[number]>;
		/** Makes a row a link. */
		href?: (i: number) => string | undefined;
		/** Picture behind the list for a row. */
		backdrop?: (i: number) => string | null;
		/** Runs when a row that is not a link is chosen; returns false when it does nothing. */
		onconfirm?: (i: number) => boolean | void;
		/** Sound for following a row's link. */
		linkSound?: (i: number) => 'select' | 'launch';
		/** True while something on top (a viewer) takes the input. */
		paused?: boolean;
	};

	let {
		title,
		section,
		count,
		selected = $bindable(0),
		row,
		panel,
		href,
		backdrop,
		onconfirm,
		linkSound,
		paused = false
	}: Props = $props();

	const rows: HTMLElement[] = $state([]);

	$effect(() => {
		ui.backdrop = backdrop?.(selected) ?? null;
	});
	$effect(() => () => (ui.backdrop = null));

	function select(i: number, focus = true) {
		if (i < 0 || i >= count || i === selected) return;
		selected = i;
		sounds.play('move');
		if (focus) {
			rows[i]?.focus({ preventScroll: true });
			rows[i]?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
		}
	}

	function confirm(i: number) {
		const link = href?.(i);
		if (link) {
			sounds.play(linkSound?.(i) ?? 'select');
			rows[i]?.click();
			return;
		}
		if (onconfirm?.(i) !== false) sounds.play('select');
	}

	$effect(() =>
		onAction((action) => {
			if (paused) return false;
			switch (action) {
				case 'up':
					select(selected - 1);
					return true;
				case 'down':
					select(selected + 1);
					return true;
				case 'confirm':
					confirm(selected);
					return true;
				case 'back':
				case 'home':
					goHome();
					return true;
				case 'prev':
				case 'left':
					stepSection(section, -1);
					return true;
				case 'next':
				case 'right':
					stepSection(section, 1);
					return true;
			}
		})
	);

	function onclick(event: MouseEvent, i: number) {
		if (href?.(i)) {
			sounds.play(linkSound?.(i) ?? 'select');
			return; // the link itself navigates
		}
		event.preventDefault();
		if (i !== selected) {
			select(i, false);
			// On narrow screens the details open under the row; tapping it again does the action.
			if (matchMedia('(max-width: 899px)').matches) return;
		}
		confirm(i);
	}
</script>

<section class="split">
	<div class="list-side">
		<h1>{title}</h1>
		<ul class="list" role="list">
			{#each { length: count }, i (i)}
				{@const active = i === selected}
				<li>
					<svelte:element
						this={href?.(i) ? 'a' : 'button'}
						bind:this={rows[i]}
						href={href?.(i)}
						class="row pill"
						class:active
						aria-current={active ? 'true' : undefined}
						data-sveltekit-preload-data="tap"
						onpointermove={(e: PointerEvent) => e.pointerType === 'mouse' && select(i, false)}
						onfocus={() => select(i, false)}
						onclick={(e: MouseEvent) => onclick(e, i)}
						role={href?.(i) ? undefined : 'button'}
						tabindex="0"
					>
						{@render row(i, active)}
					</svelte:element>
					{#if active}
						<div class="inline-panel">{@render panel(i)}</div>
					{/if}
				</li>
			{/each}
		</ul>
	</div>
	<aside class="panel-side" aria-live="polite">
		{@render panel(selected)}
	</aside>
</section>

<style>
	.split {
		display: grid;
		grid-template-columns: minmax(0, 38fr) minmax(0, 56fr);
		/* One row of exactly the screen's height; an automatic one grows with a long list. */
		grid-template-rows: minmax(0, 1fr);
		gap: 6.5vw;
		width: 100%;
		height: 100%;
		padding: 0 2.1vw;
		align-items: start;
	}
	.list-side {
		display: flex;
		flex-direction: column;
		min-width: 0;
		max-height: 100%;
	}
	h1 {
		margin: 0 0 0.9em;
	}
	.list {
		margin: 0;
		padding: 0;
		list-style: none;
		flex: 1 1 auto;
		min-height: 0;
		overflow-y: auto;
		scrollbar-width: none;
		overscroll-behavior: contain;
	}
	.list::-webkit-scrollbar {
		display: none;
	}
	.row {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: 1em;
		width: 100%;
		min-height: 2.25em;
		padding: 0.35em 0.95em;
		text-align: start;
	}
	.panel-side {
		min-width: 0;
		max-height: 100%;
		padding-top: 0.15em;
		overflow: hidden;
	}
	/* Keep the picture short enough that its text stays on screen. */
	.panel-side :global(.shot) {
		width: auto;
		max-width: 100%;
		max-height: calc(100dvh - 19em);
	}
	.inline-panel {
		display: none;
	}

	@media (max-width: 899px) {
		.split {
			grid-template-columns: 1fr;
			grid-template-rows: auto;
			height: auto;
			padding: 0;
		}
		.list-side {
			max-height: none;
		}
		.list {
			max-height: none;
			overflow: visible;
		}
		.panel-side {
			display: none;
		}
		.inline-panel {
			display: block;
			padding: 0.8em 0.95em 1.4em;
		}
	}
</style>
