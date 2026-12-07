import { goto } from '$app/navigation';
import { sections } from './content';
import { sounds } from './sounds.svelte';

/** What the launcher shows behind the list, like a game's banner in the app. */
export const ui = $state({ backdrop: null as string | null, homeIndex: 0 });

/** Steps to the previous or next section, as L and R do. */
export function stepSection(current: string, direction: -1 | 1) {
	const i = sections.findIndex((s) => s.id === current);
	const next = sections[(i + direction + sections.length) % sections.length];
	ui.homeIndex = sections.indexOf(next);
	sounds.play('move');
	goto(next.href);
}

export function goHome() {
	sounds.play('back');
	goto('/');
}
