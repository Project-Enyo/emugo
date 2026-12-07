<script lang="ts">
	// A full-screen picture, like the app's screenshot viewer: left and right step through the
	// pictures, B or A closes it again.
	import { onAction } from '#lib/input.svelte.ts';
	import { sounds } from '#lib/sounds.svelte.ts';

	type Props = {
		pictures: { src: string; label: string }[];
		index: number;
		onclose: () => void;
	};
	let { pictures, index = $bindable(), onclose }: Props = $props();
	let dialog: HTMLDivElement;

	function step(direction: number) {
		const next = index + direction;
		if (next < 0 || next >= pictures.length) return;
		index = next;
		sounds.play('move');
	}

	function close() {
		sounds.play('close');
		onclose();
	}

	$effect(() => {
		dialog.focus();
		return onAction((action) => {
			if (action === 'left' || action === 'up' || action === 'prev') step(-1);
			else if (action === 'right' || action === 'down' || action === 'next') step(1);
			else if (action === 'back' || action === 'confirm' || action === 'home') close();
			else return false;
			return true;
		});
	});
</script>

<div
	class="viewer"
	role="dialog"
	aria-modal="true"
	aria-label={pictures[index].label}
	tabindex="-1"
	bind:this={dialog}
	onclick={close}
	onkeydown={() => {}}
>
	<img src={pictures[index].src} alt={pictures[index].label} />
	<p>{pictures[index].label} <span>{index + 1} / {pictures.length}</span></p>
</div>

<style>
	.viewer {
		position: fixed;
		inset: 0;
		z-index: 50;
		display: grid;
		grid-template-rows: 1fr auto;
		place-items: center;
		gap: 0.6em;
		padding: 3vh 3vw 2vh;
		background: rgb(0 0 0 / 0.94);
		outline: none;
		animation: fade 0.16s ease-out;
		cursor: zoom-out;
	}
	img {
		max-width: 100%;
		max-height: 100%;
		min-height: 0;
		border-radius: 0.6em;
		object-fit: contain;
	}
	p {
		margin: 0;
		font-size: 0.8em;
	}
	span {
		color: var(--dim);
		margin-left: 0.6em;
	}
	@keyframes fade {
		from {
			opacity: 0;
		}
	}
</style>
