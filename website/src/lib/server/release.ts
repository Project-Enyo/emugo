import { RELEASES } from '#lib/content.ts';
export const LATEST = `${RELEASES}/latest`;

export type Release = { version: string; tag: string; apk: string } | null;

/**
 * Finds the newest release from where github.com/…/releases/latest redirects to, which has no
 * API rate limit. Release APKs are named EmuGo-<version>.apk. Cached at the edge for 10 minutes.
 */
export async function latestRelease(fetcher: typeof fetch = fetch): Promise<Release> {
	try {
		const response = await fetcher(LATEST, {
			redirect: 'manual',
			headers: { 'user-agent': 'emugo-website' },
			// Cloudflare caches the redirect itself; ignored outside Workers.
			cf: { cacheTtl: 600, cacheEverything: true }
		} as RequestInit);
		const location = response.headers.get('location') ?? '';
		const tag = location.match(/\/releases\/tag\/([^/?#]+)/)?.[1];
		if (!tag) return null;
		const version = decodeURIComponent(tag).replace(/^v/, '');
		return { version, tag, apk: `${RELEASES}/download/${tag}/EmuGo-${version}.apk` };
	} catch {
		return null;
	}
}
