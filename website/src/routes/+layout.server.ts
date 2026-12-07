import { latestRelease } from '#lib/server/release.ts';
import type { LayoutServerLoad } from './$types';

export const load: LayoutServerLoad = async () => ({ release: await latestRelease() });
