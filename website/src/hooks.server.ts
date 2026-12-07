import type { Handle } from '@sveltejs/kit/hooks';
import { cookieMaxAge, cookieName, getTextDirection } from '#lib/paraglide/runtime.js';
import { paraglideMiddleware } from '#lib/paraglide/server.js';

// The locale never sits in the URL (see the strategy in vite.config.ts), so the request
// paraglide hands back is the same one; SvelteKit 3 keeps event.request read-only anyway.
export const handle: Handle = ({ event, resolve }) =>
	paraglideMiddleware(event.request, async ({ locale }) => {
		const response = await resolve(event, {
			transformPageChunk: ({ html }) =>
				html.replace('%paraglide.lang%', locale).replace('%paraglide.dir%', getTextDirection(locale))
		});
		// Pin the language the server picked from Accept-Language, so the browser, which would
		// otherwise ask navigator.languages, renders the same one when it hydrates.
		if (!event.cookies.get(cookieName) && response.headers.get('content-type')?.startsWith('text/html')) {
			response.headers.append(
				'set-cookie',
				`${cookieName}=${locale}; Path=/; Max-Age=${cookieMaxAge}; SameSite=Lax`
			);
		}
		return response;
	});
