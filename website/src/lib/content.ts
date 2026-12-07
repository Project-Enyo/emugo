import { m } from '#lib/paraglide/messages.js';
import { getLocale } from '#lib/paraglide/runtime.js';

export const REPO = 'https://github.com/Project-Enyo/emugo';
export const RELEASES = `${REPO}/releases`;
export const DISCORD = 'https://discord.gg/ceuAqCYRRm';
export const OBTAINIUM =
	'https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.emugo.frontend%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FProject-Enyo%2Femugo%22%2C%22author%22%3A%22Project%20Enyo%22%2C%22name%22%3A%22EmuGo%21%22%7D';

/** The sections in the order Home lists them; L and R step through them. */
export const sections = [
	{ id: 'download', href: '/download', label: () => m.nav_download() },
	{ id: 'features', href: '/features', label: () => m.nav_features() },
	{ id: 'screenshots', href: '/screenshots', label: () => m.nav_screenshots() },
	{ id: 'systems', href: '/systems', label: () => m.nav_systems() },
	{ id: 'together', href: '/together', label: () => m.nav_together() },
	{ id: 'start', href: '/start', label: () => m.nav_start() }
] as const;

export type Shot = 'home' | 'recent' | 'library' | 'games' | 'select' | 'pause' | 'settings' | 'kirby' | 'drilldozer';

/** Interface screenshots exist in both languages; gameplay ones are the same for both. */
export function shotUrl(shot: Shot) {
	if (shot === 'kirby' || shot === 'drilldozer') return `/shots/game-${shot}.webp`;
	return `/shots/${getLocale() === 'de' ? 'de' : 'en'}-${shot}.webp`;
}

export const shotLabels: Record<Shot, () => string> = {
	home: m.shot_home,
	recent: m.shot_recent,
	library: m.shot_library,
	games: m.shot_games,
	select: m.shot_select,
	pause: m.shot_pause,
	settings: m.shot_settings,
	kirby: m.shot_kirby,
	drilldozer: m.shot_drilldozer
};

export const features: { title: () => string; detail: () => string; shot: Shot }[] = [
	{ title: m.f_launcher, detail: m.f_launcher_detail, shot: 'home' },
	{ title: m.f_recent, detail: m.f_recent_detail, shot: 'recent' },
	{ title: m.f_artwork, detail: m.f_artwork_detail, shot: 'games' },
	{ title: m.f_select, detail: m.f_select_detail, shot: 'select' },
	{ title: m.f_builtin, detail: m.f_builtin_detail, shot: 'kirby' },
	{ title: m.f_pause, detail: m.f_pause_detail, shot: 'pause' },
	{ title: m.f_borders, detail: m.f_borders_detail, shot: 'drilldozer' },
	{ title: m.f_settings, detail: m.f_settings_detail, shot: 'settings' }
];

export type System = { name: string; folders: string[]; core?: string; apps?: string[]; noApp?: boolean };

// From the README's systems table.
export const systems: System[] = [
	{ name: 'Game Boy, Game Boy Color', folders: ['gb', 'gbc'], core: 'Gambatte' },
	{ name: 'Game Boy Advance', folders: ['gba'], core: 'mGBA' },
	{ name: 'NES', folders: ['nes'], core: 'Nestopia' },
	{ name: 'Super Nintendo', folders: ['snes'], core: 'Snes9x' },
	{ name: 'Nintendo 64', folders: ['n64'], core: 'parallel_n64', apps: ['Mupen64Plus FZ'] },
	{ name: 'Nintendo DS', folders: ['nds'], apps: ['melonDS'] },
	{ name: '3DS', folders: ['3ds'], apps: ['Azahar'] },
	{ name: 'GameCube, Wii', folders: ['gc', 'wii'], apps: ['Dolphin'] },
	{ name: 'Wii U', folders: ['wiiu'], apps: ['Cemu'] },
	{ name: 'Switch', folders: ['switch'], apps: ['Eden'] },
	{ name: 'Virtual Boy', folders: ['virtualboy'], core: 'Beetle VB' },
	{ name: 'Pokémon Mini', folders: ['pokemini'], core: 'PokeMini' },
	{ name: 'Game & Watch', folders: ['gameandwatch'], core: 'Handheld Electronic (GW)' },
	{
		name: 'Genesis, Master System, Game Gear, SG-1000',
		folders: ['genesis', 'mastersystem', 'gamegear', 'sg-1000'],
		core: 'Genesis Plus GX'
	},
	{ name: 'Sega CD', folders: ['segacd'], core: 'Genesis Plus GX' },
	{ name: 'Sega 32X', folders: ['sega32x'], core: 'PicoDrive' },
	{ name: 'Saturn', folders: ['saturn'], apps: ['Yaba Sanshiro 2'] },
	{ name: 'Dreamcast', folders: ['dreamcast'], apps: ['Redream', 'Flycast'] },
	{ name: 'PlayStation', folders: ['psx'], core: 'PCSX ReARMed', apps: ['DuckStation'] },
	{ name: 'PSP', folders: ['psp'], apps: ['PPSSPP'] },
	{ name: 'PS2', folders: ['ps2'], apps: ['NetherSX2'] },
	{ name: 'PS3', folders: ['ps3'], apps: ['aPS3e', 'RPCSX'] },
	{ name: 'PS Vita', folders: ['psvita'], apps: ['Vita3K'] },
	{ name: 'Xbox 360', folders: ['xbox360'], apps: ['aX360e'] },
	{ name: 'Xbox', folders: ['xbox'], noApp: true },
	{ name: 'PC Engine, PC Engine CD', folders: ['pcengine', 'pcenginecd'], core: 'Beetle PCE Fast' },
	{ name: 'Neo Geo Pocket (Color)', folders: ['ngp', 'ngpc'], core: 'Beetle NeoPop' },
	{ name: 'WonderSwan (Color)', folders: ['wonderswan', 'wonderswancolor'], core: 'Beetle Cygne' },
	{
		name: 'Atari 2600, 7800, Lynx',
		folders: ['atari2600', 'atari7800', 'atarilynx'],
		core: 'Stella 2014, ProSystem, Handy'
	},
	{ name: 'ColecoVision', folders: ['colecovision'], core: 'Gearcoleco' },
	{ name: 'MSX', folders: ['msx'], core: 'blueMSX' },
	{
		name: 'Arcade, Neo Geo, CPS1–CPS3',
		folders: ['arcade', 'fbneo', 'neogeo', 'cps1', 'cps2', 'cps3'],
		core: 'FinalBurn Neo'
	},
	{ name: 'DOS', folders: ['dos'], core: 'DOSBox Pure' },
	{ name: 'ScummVM', folders: ['scummvm'], core: 'ScummVM', apps: ['ScummVM'] }
];
