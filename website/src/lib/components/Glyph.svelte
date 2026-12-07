<script lang="ts">
	import { input } from '#lib/input.svelte.ts';

	type Button = 'confirm' | 'back' | 'sections' | 'sound';
	let { button }: { button: Button } = $props();

	// What the button is called on the device the visitor last used.
	const label = $derived.by(() => {
		if (input.device === 'gamepad') {
			const ps = input.layout === 'playstation';
			const nintendo = input.layout === 'nintendo';
			switch (button) {
				case 'confirm':
					return ps ? '✕' : 'A';
				case 'back':
					return ps ? '○' : 'B';
				case 'sections':
					return ps ? 'L1 R1' : nintendo ? 'L R' : 'LB RB';
				case 'sound':
					return ps ? 'SHARE' : nintendo ? '−' : 'VIEW';
			}
		}
		switch (button) {
			case 'confirm':
				return 'ENTER';
			case 'back':
				return 'ESC';
			case 'sections':
				return 'Q E';
			case 'sound':
				return 'M';
		}
	});
	const round = $derived(input.device === 'gamepad' && (button === 'confirm' || button === 'back'));
</script>

{#each label.split(' ') as part (part)}
	<span class="glyph" class:round>{part}</span>
{/each}

<style>
	.glyph {
		display: inline-grid;
		place-items: center;
		min-width: 2.1em;
		height: 1.7em;
		padding: 0 0.45em;
		border: 0.12em solid currentColor;
		border-radius: 0.45em;
		font-size: 0.62em;
		font-weight: 700;
		letter-spacing: 0.02em;
		line-height: 1;
	}
	.glyph + .glyph {
		margin-left: 0.2em;
	}
	.round {
		width: 1.75em;
		min-width: 0;
		height: 1.75em;
		padding: 0;
		border-radius: 50%;
		font-size: 0.8em;
	}
</style>
