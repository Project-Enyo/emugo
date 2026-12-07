import { LATEST, latestRelease } from '#lib/server/release.ts';
import type { RequestHandler } from './$types';

// SvelteKit's redirect() only allows same-site targets, so this answers with a plain 302.
export const GET: RequestHandler = async () => {
	const release = await latestRelease();
	return new Response(null, {
		status: 302,
		headers: { location: release?.apk ?? LATEST, 'cache-control': 'public, max-age=300' }
	});
};
