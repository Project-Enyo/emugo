/* EmuGo! dual GBA: two Game Boy Advance systems joined by a link cable, in one libretro core.
 *
 * Built on mGBA (MPL-2.0). Both systems run on the calling thread, a short slice at a time,
 * with mGBA's lockstep coordinator as the cable between them. Everything follows emulated
 * time, so every device running this core with the same inputs computes the same two systems.
 * EmuGo! runs it in network lockstep, each player seeing their own system.
 *
 * Player 1's system is the cable's primary. Port 0 drives player 1, port 1 player 2.
 *
 * Solo mode runs a single system, as an ordinary GBA core with plain mGBA save states. A probe on
 * its link port notices when the game reaches for a cable, and tells the frontend, which can then
 * start a linked session from the running game.
 *
 * Files in the system directory:
 *   gba_bios.bin          the BIOS for both systems (needed for a system without a cartridge)
 *   dualgba_rom2.gba      player 2's cartridge, when it differs from player 1's
 *   dualgba_other.sav     the save of the system that is not this device's player
 *   dualgba_state1.st,
 *   dualgba_state2.st     linked mode: a system starts from this mGBA state instead of power-on
 *                         (a running game carried into a link session)
 *
 * Options:
 *   emugo_dualgba_mode    linked (two systems) or solo (one, with the link probe)
 *   emugo_dualgba_player  1 or 2: whose picture and sound this device gets, and whose save is
 *                         the frontend's save RAM
 *   emugo_dualgba_view    own, or both side by side (two players on one device)
 *   emugo_dualgba_rom2    same, file (dualgba_rom2.gba) or none (boots the BIOS: single-pak)
 *   emugo_dualgba_clock   seconds since 1970 when the game clock starts; it then runs with the
 *                         emulated time, the same on every device
 *   emugo_dualgba_intro   on: the BIOS boot animation plays when a BIOS is present
 */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE /* as mGBA itself is built: its headers use GNU extensions */
#endif
#include <mgba/flags.h>

#include <mgba/core/config.h>
#include <mgba/core/core.h>
#include <mgba/core/interface.h>
#include <mgba/core/log.h>
#include <mgba/core/lockstep.h>
#include <mgba/core/serialize.h>
#include <mgba/gba/core.h>
#include <mgba/gba/interface.h>
#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/io.h>
#include <mgba/internal/gba/sio.h>
#include <mgba/internal/gba/sio/lockstep.h>
#include <mgba-util/audio-buffer.h>
#include <mgba-util/vfs.h>

#include <stdarg.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "../libretro.h"

#define W GBA_VIDEO_HORIZONTAL_PIXELS
#define H GBA_VIDEO_VERTICAL_PIXELS
#define SAVE_MAX GBA_SIZE_FLASH1M
#define RAM_SIZE (GBA_SIZE_EWRAM + GBA_SIZE_IWRAM)
#define OUTPUT_RATE 65536
#define AUDIO_MAX 4096 /* stereo frames per video frame, with room to spare */
/* Frontend extension: the game reached for the link cable (data: unsigned, the signal kind). */
#define EMUGO_ENVIRONMENT_LINK_REQUEST (RETRO_ENVIRONMENT_PRIVATE | 0x4C4B)

static retro_environment_t environ_cb;
static retro_video_refresh_t video_cb;
static retro_audio_sample_batch_t audio_batch_cb;
static retro_input_poll_t poll_cb;
static retro_input_state_t input_cb;

struct CableUser {
	struct mLockstepUser d;
	int index;
};

struct Player {
	struct mCore* core;
	void* save;
	struct GBASIOLockstepDriver cable;
	struct CableUser user;
	bool asleep;
	int16_t* audio;
	size_t audioSize;
};

static struct Player players[2];
static int count; /* systems running: 1 solo, 2 linked */
static bool solo;
static bool cableAttached;
/* Linked systems carried in from running games count frames from different points. */
static int32_t frameOffset[2];
static struct GBASIOLockstepCoordinator coordinator;
static bool loaded, deferred;
static int localPlayer; /* 0 or 1 */
static bool bothViews;
static uint32_t* frame; /* W x H, or 2W x H side by side */
static uint32_t hidden[W * H]; /* the other player's picture, which nobody sees */
static uint32_t shown[2 * W * H]; /* the picture handed to the frontend, in its colour order */
static uint32_t targetFrame;
static uint8_t ramView[2 * RAM_SIZE]; /* both systems' work RAM, for the desync check */
static char systemDir[4096];
static int firstChoice; /* which system gets the first turn; tests swap it */
static int16_t resampled[2][AUDIO_MAX * 2];
#define MIX_QUEUE (AUDIO_MAX * 2)
static int16_t mixQueue[2][MIX_QUEUE * 2];
static int mixQueued[2];

static const int keymap[] = {
	RETRO_DEVICE_ID_JOYPAD_A,     RETRO_DEVICE_ID_JOYPAD_B,    RETRO_DEVICE_ID_JOYPAD_SELECT,
	RETRO_DEVICE_ID_JOYPAD_START, RETRO_DEVICE_ID_JOYPAD_RIGHT, RETRO_DEVICE_ID_JOYPAD_LEFT,
	RETRO_DEVICE_ID_JOYPAD_UP,    RETRO_DEVICE_ID_JOYPAD_DOWN, RETRO_DEVICE_ID_JOYPAD_R,
	RETRO_DEVICE_ID_JOYPAD_L,
};

static const char* option(const char* key, const char* fallback) {
	struct retro_variable var = { key, NULL };
	if (environ_cb && environ_cb(RETRO_ENVIRONMENT_GET_VARIABLE, &var) && var.value) {
		return var.value;
	}
	return fallback;
}

/* Files come through the frontend's file layer when it has one: on Android, EmuGo! serves
 * borrowed games and the host's BIOS from memory, which the system does not let a core open
 * by path. Each file is read whole and handed to mGBA from memory. */
static struct retro_vfs_interface* vfs;
static void* loadedFiles[8];
static int loadedCount;

static struct VFile* openWhole(const char* path) {
	void* data = NULL;
	size_t size = 0;
	if (vfs) {
		struct retro_vfs_file_handle* file =
		    vfs->open(path, RETRO_VFS_FILE_ACCESS_READ, RETRO_VFS_FILE_ACCESS_HINT_NONE);
		if (!file) {
			return NULL;
		}
		int64_t length = vfs->size(file);
		if (length > 0 && length <= 64 * 1024 * 1024) {
			data = malloc((size_t) length);
			size = data && vfs->read(file, data, (uint64_t) length) == length ? (size_t) length : 0;
		}
		vfs->close(file);
	} else {
		FILE* file = fopen(path, "rb");
		if (!file) {
			return NULL;
		}
		fseek(file, 0, SEEK_END);
		long length = ftell(file);
		fseek(file, 0, SEEK_SET);
		if (length > 0 && length <= 64 * 1024 * 1024) {
			data = malloc((size_t) length);
			size = data && fread(data, 1, (size_t) length, file) == (size_t) length ? (size_t) length : 0;
		}
		fclose(file);
	}
	if (!size || loadedCount >= (int) (sizeof(loadedFiles) / sizeof(*loadedFiles))) {
		free(data);
		return NULL;
	}
	loadedFiles[loadedCount++] = data;
	return VFileFromMemory(data, size);
}

static void systemPath(char* out, size_t size, const char* name) {
	snprintf(out, size, "%s/%s", systemDir, name);
}

/* ---- mGBA's messages: only problems, through the frontend's log ---- */

static retro_log_printf_t log_cb;

static void logMessage(struct mLogger* logger, int category, enum mLogLevel level,
                       const char* format, va_list args) {
	(void) logger;
	if (!(level & (mLOG_FATAL | mLOG_ERROR)) || !log_cb) {
		return;
	}
	char message[512];
	vsnprintf(message, sizeof(message), format, args);
	log_cb(level == mLOG_FATAL ? RETRO_LOG_ERROR : RETRO_LOG_WARN, "dual GBA %s: %s\n",
	       mLogCategoryName(category), message);
}

static struct mLogger logger = { .log = logMessage };

/* ---- The cable: mGBA asks a system to wait while it is ahead of the other ---- */

static struct CableUser* cableUser(struct mLockstepUser* user) {
	return (struct CableUser*) ((char*) user - offsetof(struct CableUser, d));
}

static void userSleep(struct mLockstepUser* user) {
	players[cableUser(user)->index].asleep = true;
}

static void userWake(struct mLockstepUser* user) {
	players[cableUser(user)->index].asleep = false;
}

static int userRequestedId(struct mLockstepUser* user) {
	return cableUser(user)->index;
}

/* ---- Solo: the link probe ----
 * Behaves like a port with nothing plugged in, but notices a game waiting for another GBA: on a
 * link screen a game puts the port into multiplayer mode and keeps it there, polling for a
 * partner. Measured on real games: Mario Kart's link screen does exactly that; Mario & Luigi,
 * Pokemon Emerald and Drill Dozer touch the port at boot in other modes; Super Mario Advance's
 * title listens in multiplayer mode for a few seconds right after boot. Hence: multiplayer mode
 * held for 3 seconds, not in the first 20 seconds of a game, once per wait. */
#define PROBE_HOLD 180          /* frames in multiplayer mode before asking */
#define PROBE_QUIET_START 1200  /* frames after start that never ask (boot-time listening) */
#define PROBE_REARM 300         /* frames out of multiplayer mode before asking again */
static struct GBASIODriver probe;
static int probeMode = -1;
static uint32_t probeModeSince, probeLeftAt;
static bool probeReported;
/* Control writes since the port went into multiplayer mode. A link screen for another GBA with
 * its own cartridge writes once and then waits (Mario Kart's Multi-Pak Link); one that sends the
 * game to a GBA without a cartridge keeps writing every frame, looking for it (Single-Pak Link). */
static uint32_t probeModeWrites;
/* Games known to the frontend ask at once: they use multiplayer mode only on their link
 * screens (Mario Kart, measured). Ten frames tell the two kinds of screen apart. */
static bool probeFast;
#define PROBE_FAST_HOLD 10
/* The BIOS boot animation listens in multiplayer mode too, for a game sent over the cable; a
 * mode the BIOS's own code set is never a game's link screen. */
static bool probeFromBios;
/* A game carried into a session from its link screen had looked for the cable before it was
 * there and would not see the other GBA (Mario Kart checks once, as the screen opens). With
 * fast detection, the state from the start of each frame is kept, and the one from the frame
 * the link screen opened in is held: carried instead, the game opens its link screen again
 * with the cable in. */
static struct VFile* frameStartState;
static struct VFile* entryState;
static bool entryValid;
#define LINK_REQUEST_CARTRIDGE 1
#define LINK_REQUEST_NO_CARTRIDGE 2
#define LINK_REQUEST_WIRELESS 3
/* Games looking for a Wireless Adapter: they reset it through general-purpose mode and talk to
 * it in 32-bit normal mode. Pokemon Emerald does so at boot and on its main menu too; only a
 * check made while its overworld runs comes from a wireless counter. The frontend names where
 * the game keeps its current screen routine and the overworld's (emugo_dualgba_wireless, as
 * "IWRAM offset=routine" in hex, such as 22C4=08085E79). */
static uint32_t wirelessAt, wirelessScreen;
/* And where its script engine keeps its status (2: no script): entering a Pokemon Center makes
 * Emerald look for wireless players by itself, a counter's check runs inside its talk script. */
static uint32_t wirelessScriptAt;
static bool wirelessScript;
static bool wirelessAsked;

static uint32_t frameNow(void) {
	return players[0].core ? players[0].core->frameCounter(players[0].core) : 0;
}

static void probeSetMode(struct GBASIODriver* driver, enum GBASIOMode mode) {
	(void) driver;
	uint32_t now = frameNow();
	if (mode == GBA_SIO_MULTI && probeMode != GBA_SIO_MULTI) {
		probeModeSince = now;
		probeModeWrites = 0;
		struct GBA* gba = players[0].core ? players[0].core->board : NULL;
		probeFromBios = gba && gba->cpu && (uint32_t) gba->cpu->gprs[ARM_PC] < GBA_SIZE_BIOS;
		if (probeFast && !probeFromBios && frameStartState && frameStartState->size(frameStartState) > 0) {
			struct VFile* held = entryState;
			entryState = frameStartState;
			frameStartState = held;
			entryValid = true;
		}
	} else if (mode != GBA_SIO_MULTI && probeMode == GBA_SIO_MULTI) {
		probeLeftAt = now;
		entryValid = false;
	}
	if (mode == GBA_SIO_NORMAL_32 && wirelessScreen && players[0].core) {
		struct GBA* g = players[0].core->board;
		uint32_t screen;
		memcpy(&screen, (uint8_t*) g->memory.iwram + wirelessAt, 4);
		bool talking = !wirelessScript || ((uint8_t*) g->memory.iwram)[wirelessScriptAt] != 2;
		if (screen == wirelessScreen && talking) {
			wirelessAsked = true;
		}
	}
	probeMode = mode;
#ifdef DUALGBA_TEST
	fprintf(stderr, "link probe: frame %u mode %d%s\n", now, mode,
	        mode == GBA_SIO_MULTI && probeFromBios ? " (BIOS)" : "");
	if (getenv("DUALGBA_PEEK") && players[0].core) {
		struct GBA* g = players[0].core->board;
		uint32_t at = (uint32_t) strtoul(getenv("DUALGBA_PEEK"), NULL, 16) & (GBA_SIZE_IWRAM - 1);
		uint32_t word;
		memcpy(&word, (uint8_t*) g->memory.iwram + at, 4);
		fprintf(stderr, "  iwram %05x = %08x\n", at, word);
	}
#endif
}

/* Multiplayer mode goes through the probe, which answers as mGBA does for an empty port. */
static bool probeHandlesMode(struct GBASIODriver* driver, enum GBASIOMode mode) {
	(void) driver;
	return mode == GBA_SIO_MULTI;
}

static uint32_t probeWrites, probeWriteSecond;

static uint16_t probeWriteSIOCNT(struct GBASIODriver* driver, uint16_t value) {
	(void) driver;
	probeWrites++;
	probeModeWrites++;
#ifdef DUALGBA_TEST
	uint32_t second = frameNow() / 60;
	if (second != probeWriteSecond) {
		fprintf(stderr, "link probe: second %u: %u control writes, last %04x\n", probeWriteSecond,
		        probeWrites, value);
		probeWrites = 0;
		probeWriteSecond = second;
	}
#endif
	return GBASIOMultiplayerFillReady(value);
}

static int probeConnected(struct GBASIODriver* driver) {
	(void) driver;
	return 0;
}

static void probeReset(void) {
	probeMode = -1;
	probeModeSince = probeLeftAt = 0;
	probeReported = false;
	probeModeWrites = 0;
	probeFromBios = false;
	entryValid = false;
	wirelessAsked = false;
}

/* After each frame: asks the frontend once per wait for a partner. */
static void probeCheck(void) {
	uint32_t now = frameNow();
	if (wirelessAsked) {
		/* One check is a few mode changes in a row: one question. */
		wirelessAsked = false;
		unsigned kind = LINK_REQUEST_WIRELESS;
#ifdef DUALGBA_TEST
		fprintf(stderr, "link probe: frame %u LINK REQUEST kind %u (wireless)\n", now, kind);
#endif
		if (log_cb) {
			log_cb(RETRO_LOG_INFO, "dual GBA: the game is looking for a Wireless Adapter\n");
		}
		environ_cb(EMUGO_ENVIRONMENT_LINK_REQUEST, &kind);
		return;
	}
	if (probeMode != GBA_SIO_MULTI) {
		if (probeReported && (probeFast || now - probeLeftAt >= PROBE_REARM)) {
			probeReported = false;
		}
		return;
	}
	uint32_t hold = probeFast ? PROBE_FAST_HOLD : PROBE_HOLD;
	if (probeReported || probeFromBios || now - probeModeSince < hold) {
		return;
	}
	if (!probeFast && now < PROBE_QUIET_START) {
		return;
	}
	probeReported = true;
	/* Every frame in a send loop writes at least once; a waiting screen hardly ever. */
	unsigned kind = probeModeWrites >= hold / 2 ? LINK_REQUEST_NO_CARTRIDGE
	                                            : LINK_REQUEST_CARTRIDGE;
#ifdef DUALGBA_TEST
	fprintf(stderr, "link probe: frame %u LINK REQUEST kind %u (%u writes)\n", now, kind,
	        probeModeWrites);
#endif
	if (log_cb) {
		log_cb(RETRO_LOG_INFO, "dual GBA: the game is waiting for a link cable\n");
	}
	environ_cb(EMUGO_ENVIRONMENT_LINK_REQUEST, &kind);
}

/* ---- Solo: rumble cartridges (Drill Dozer) ---- */
static struct mRumbleIntegrator rumble;
static retro_set_rumble_state_t rumbleState;

static void setRumble(struct mRumbleIntegrator* integrator, float level) {
	(void) integrator;
	if (!rumbleState) {
		return;
	}
	rumbleState(0, RETRO_RUMBLE_STRONG, (uint16_t) (level * 0xFFFF));
	rumbleState(0, RETRO_RUMBLE_WEAK, (uint16_t) (level * 0xFFFF));
}

/* ---- Solo: memory for RetroAchievements, as mGBA's own libretro port maps it ---- */
static void setupMemoryMap(void) {
	struct GBA* gba = players[0].core->board;
	static struct retro_memory_descriptor descs[11];
	memset(descs, 0, sizeof(descs));
	size_t romSize = gba->memory.romSize + (gba->memory.romSize & 1);
	size_t saveSize = gba->memory.savedata.type == GBA_SAVEDATA_AUTODETECT
	                      ? 0 : GBASavedataSize(&gba->memory.savedata);
	descs[0] = (struct retro_memory_descriptor) { .ptr = gba->memory.iwram, .start = GBA_BASE_IWRAM,
	                                              .len = GBA_SIZE_IWRAM, .select = 0xFF000000 };
	descs[1] = (struct retro_memory_descriptor) { .ptr = gba->memory.wram, .start = GBA_BASE_EWRAM,
	                                              .len = GBA_SIZE_EWRAM, .select = 0xFF000000 };
	descs[2] = (struct retro_memory_descriptor) { .ptr = saveSize ? players[0].save : NULL,
	                                              .start = GBA_BASE_SRAM, .len = saveSize };
	descs[3] = (struct retro_memory_descriptor) { .flags = RETRO_MEMDESC_CONST,
	                                              .ptr = gba->memory.rom, .start = GBA_BASE_ROM0,
	                                              .len = romSize };
	descs[4] = (struct retro_memory_descriptor) { .flags = RETRO_MEMDESC_CONST,
	                                              .ptr = gba->memory.rom, .start = GBA_BASE_ROM1,
	                                              .len = romSize };
	descs[5] = (struct retro_memory_descriptor) { .flags = RETRO_MEMDESC_CONST,
	                                              .ptr = gba->memory.rom, .start = GBA_BASE_ROM2,
	                                              .len = romSize };
	descs[6] = (struct retro_memory_descriptor) { .flags = RETRO_MEMDESC_CONST,
	                                              .ptr = gba->memory.bios, .start = GBA_BASE_BIOS,
	                                              .len = GBA_SIZE_BIOS };
	descs[7] = (struct retro_memory_descriptor) { .ptr = gba->video.vram, .start = GBA_BASE_VRAM,
	                                              .len = GBA_SIZE_VRAM, .select = 0xFF000000 };
	descs[8] = (struct retro_memory_descriptor) { .ptr = gba->video.palette,
	                                              .start = GBA_BASE_PALETTE_RAM,
	                                              .len = GBA_SIZE_PALETTE_RAM, .select = 0xFF000000 };
	descs[9] = (struct retro_memory_descriptor) { .ptr = &gba->video.oam, .start = GBA_BASE_OAM,
	                                              .len = GBA_SIZE_OAM, .select = 0xFF000000 };
	descs[10] = (struct retro_memory_descriptor) { .ptr = gba->memory.io, .start = GBA_BASE_IO,
	                                               .len = GBA_SIZE_IO };
	struct retro_memory_map map = { descs, sizeof(descs) / sizeof(*descs) };
	environ_cb(RETRO_ENVIRONMENT_SET_MEMORY_MAPS, &map);
	bool yes = true;
	environ_cb(RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS, &yes);
}

/* ---- libretro ---- */

RETRO_API unsigned retro_api_version(void) {
	return RETRO_API_VERSION;
}

RETRO_API void retro_set_environment(retro_environment_t cb) {
	environ_cb = cb;
	static const struct retro_variable vars[] = {
		{ "emugo_dualgba_mode", "Mode; linked|solo" },
		{ "emugo_dualgba_link", "Link; cable|wireless" },
		{ "emugo_dualgba_probe", "Link screen detection; slow|fast" },
		{ "emugo_dualgba_carry", "State for a link session; now|entry" },
		{ "emugo_dualgba_wireless", "Wireless counter detection; off" },
		{ "emugo_dualgba_player", "Player; 1|2" },
		{ "emugo_dualgba_view", "View; own|both" },
		{ "emugo_dualgba_rom2", "Player 2 cartridge; same|file|none" },
		{ "emugo_dualgba_clock", "Clock start; 1767225600" },
		{ "emugo_dualgba_intro", "Boot intro; on|off" },
		{ NULL, NULL },
	};
	cb(RETRO_ENVIRONMENT_SET_VARIABLES, (void*) vars);
	struct retro_log_callback logging;
	if (cb(RETRO_ENVIRONMENT_GET_LOG_INTERFACE, &logging)) {
		log_cb = logging.log;
	}
	mLogSetDefaultLogger(&logger);
}

RETRO_API void retro_set_video_refresh(retro_video_refresh_t cb) {
	video_cb = cb;
}
RETRO_API void retro_set_audio_sample(retro_audio_sample_t cb) {
	(void) cb;
}
RETRO_API void retro_set_audio_sample_batch(retro_audio_sample_batch_t cb) {
	audio_batch_cb = cb;
}
RETRO_API void retro_set_input_poll(retro_input_poll_t cb) {
	poll_cb = cb;
}
RETRO_API void retro_set_input_state(retro_input_state_t cb) {
	input_cb = cb;
}
RETRO_API void retro_set_controller_port_device(unsigned port, unsigned device) {
	(void) port;
	(void) device;
}

RETRO_API void retro_init(void) {}
RETRO_API void retro_deinit(void) {}

RETRO_API void retro_get_system_info(struct retro_system_info* info) {
	memset(info, 0, sizeof(*info));
	info->library_name = "EmuGo! dual GBA";
	info->library_version = "1.0 (mGBA c4fe856)";
	info->valid_extensions = "gba|agb|bin";
	info->need_fullpath = true;
}

RETRO_API void retro_get_system_av_info(struct retro_system_av_info* info) {
	memset(info, 0, sizeof(*info));
	unsigned width = bothViews ? 2 * W : W;
	info->geometry.base_width = width;
	info->geometry.base_height = H;
	info->geometry.max_width = 2 * W;
	info->geometry.max_height = H;
	info->geometry.aspect_ratio = (float) width / H;
	struct mCore* core = players[0].core;
	info->timing.fps = core ? core->frequency(core) / (double) core->frameCycles(core) : 59.7275;
	/* Fixed: games change the GBA's own rate as they run (32768 Hz at boot, often 65536 later). */
	info->timing.sample_rate = OUTPUT_RATE;
}

static bool setupPlayer(int index, struct VFile* rom, struct VFile* bios, bool intro) {
	struct Player* player = &players[index];
	struct mCore* core = GBACoreCreate();
	if (!core) {
		return false;
	}
	player->core = core;
	mCoreInitConfig(core, NULL);
	core->init(core);
	struct mCoreOptions opts = {
		.useBios = bios != NULL,
		/* Without a cartridge the BIOS itself is the program: it waits for a game by cable. */
		.skipBios = rom != NULL && !intro,
		.volume = 0x100,
	};
	mCoreConfigLoadDefaults(&core->config, &opts);
	mCoreLoadConfig(core);

	if (bothViews) {
		core->setVideoBuffer(core, (mColor*) (frame + index * W), 2 * W);
	} else {
		core->setVideoBuffer(core, (mColor*) (index == localPlayer ? frame : hidden), W);
	}
	core->setAudioBufferSize(core, AUDIO_MAX);
	player->audioSize = AUDIO_MAX;
	player->audio = calloc(AUDIO_MAX * 2, sizeof(int16_t));

	player->save = malloc(SAVE_MAX);
	memset(player->save, 0xFF, SAVE_MAX);

	if (rom && !core->loadROM(core, rom)) {
		return false;
	}
	if (bios) {
		core->loadBIOS(core, bios, 0);
	}

	if (solo) {
		/* An ordinary GBA: the cartridge clock follows this device's clock. */
		mRumbleIntegratorInit(&rumble);
		rumble.setRumble = setRumble;
		core->setPeripheral(core, mPERIPH_RUMBLE, &rumble);
		return true;
	}
	/* The game clock starts at the same moment on every device and runs with emulated time. */
	core->rtc.override = RTC_FAKE_EPOCH;
	core->rtc.value = strtoll(option("emugo_dualgba_clock", "1767225600"), NULL, 10) * 1000LL;

	player->user.index = index;
	player->user.d.sleep = userSleep;
	player->user.d.wake = userWake;
	player->user.d.requestedId = userRequestedId;
	player->user.d.playerIdChanged = NULL;
	GBASIOLockstepDriverCreate(&player->cable, &player->user.d);
	return true;
}

/* ---- Linked over the air: two Wireless Adapters ----
 * Each system gets an emulated GBA Wireless Adapter instead of the cable; the two adapters reach
 * each other directly, so the "radio" is just this file. The adapter speaks 32-bit normal mode:
 * a reset through general-purpose mode, a "NINTENDO" handshake, then commands (0x9966 LL CC and
 * LL words) answered by 0x996600(CC+0x80) and the answer's words. While the game waits for data
 * (commands 0x25, 0x27, 0x37) the adapter drives the clock instead and wakes the game itself.
 * Written from Nintendo's own adapter library as decompiled in pokeemerald and from the protocol
 * documentation of gba-link-connection and gpSP. Its state is part of the session's state, so
 * both devices of a session keep identical adapters. */
enum {
	AIR_RESET, AIR_HANDSHAKE, AIR_WAITCMD, AIR_WAITDATA, AIR_RESPCMD, AIR_RESPDATA, AIR_RESPERR,
	AIR_RESPERR2, AIR_WAITEVENT, AIR_WAITRESP
};
enum { RADIO_IDLE, RADIO_HOST, RADIO_CLIENT };
#define AIR_QUEUE 4

struct AirPacket {
	uint32_t length; /* bytes */
	uint8_t data[92];
};

/* Plain data only: it is copied into and out of states as it is. */
struct Adapter {
	uint32_t comstate, radio, count, previous, plen, cmd, error;
	uint32_t buf[255];
	uint32_t response;        /* the answer to the transfer under way */
	uint32_t timeoutFrames, retransmits;
	uint64_t waitUntil, retransmitUntil;
	uint32_t devid;           /* this adapter's ID while hosting or connected */
	uint32_t peerDevid;       /* host: its client's ID */
	uint32_t broadcast[6];
	uint32_t txLength;
	uint32_t tx[23];
	struct AirPacket rx[AIR_QUEUE];
	uint32_t rxCount;
	uint32_t ids;             /* IDs handed out, for the next one */
	/* The word under way: mGBA's states keep no transfer in flight, so the adapter times its
	 * transfers itself and a state carries the one under way. */
	uint32_t transferPending;
	uint64_t transferAt;
};

struct AdapterDriver {
	struct GBASIODriver d;
	int index;
	struct mTimingEvent transferDone;
};

static bool wireless;
static struct Adapter air[2];
static struct AdapterDriver adapterDrivers[2];
static bool adaptersAttached;

static struct Adapter* peerOf(int index) {
	return &air[1 - index];
}

static uint64_t cpuTime(int index) {
	struct GBA* gba = players[index].core->board;
	return mTimingGlobalTime(&gba->timing);
}

static void airReset(struct Adapter* a) {
	uint32_t ids = a->ids;
	memset(a, 0, sizeof(*a));
	a->ids = ids;
	a->timeoutFrames = 32;
	a->retransmits = 4;
}

/* IDs differ between the two adapters and from one session to the next, never zero. */
static uint32_t airNewId(int index) {
	struct Adapter* a = &air[index];
	a->ids++;
	return 0x1000 | ((index * 0x400 + a->ids * 0x73 + frameNow()) & 0x7FFF);
}

static void airQueue(struct Adapter* to, const uint32_t* words, uint32_t length) {
	if (to->rxCount >= AIR_QUEUE || length > sizeof(to->rx[0].data)) {
		return;
	}
	struct AirPacket* p = &to->rx[to->rxCount++];
	p->length = length;
	for (uint32_t i = 0; i < length; i++) {
		p->data[i] = words[i / 4] >> (8 * (i & 3));
	}
}

static void airDrop(struct Adapter* a) {
	memmove(&a->rx[0], &a->rx[1], sizeof(a->rx[0]) * (AIR_QUEUE - 1));
	memset(&a->rx[AIR_QUEUE - 1], 0, sizeof(a->rx[0]));
	a->rxCount--;
}

static uint32_t airWord(const uint8_t* bytes) {
	return bytes[0] | (bytes[1] << 8) | (bytes[2] << 16) | ((uint32_t) bytes[3] << 24);
}

/* The other adapter goes back to idle: its partner left. */
static void airPartingOf(int index) {
	struct Adapter* peer = peerOf(index);
	if (peer->radio == RADIO_CLIENT) {
		peer->radio = RADIO_IDLE;
		peer->devid = 0;
		peer->rxCount = 0;
	} else if (peer->radio == RADIO_HOST) {
		peer->peerDevid = 0;
		peer->rxCount = 0;
	}
}

/* A whole command is in: the number of answer words, or -1 for an error answer. */
static int airCommand(int index) {
	struct Adapter* a = &air[index];
	struct Adapter* peer = peerOf(index);
	uint32_t* buf = a->buf;
	uint32_t n = 0;
	switch (a->cmd) {
	case 0x10: /* hello */
	case 0x3D: /* end of setup */
	case 0x1C: /* start reading broadcasts */
		return 0;
	case 0x17: /* timeout in frames and retransmissions */
		if (a->plen) {
			a->timeoutFrames = buf[0] & 0xFF;
			a->retransmits = (buf[0] >> 8) & 0xFF;
		}
		return 0;
	case 0x11: /* signal strength per slot */
		buf[0] = a->radio == RADIO_HOST ? (a->peerDevid ? 0xFF : 0)
		         : a->radio == RADIO_CLIENT ? 0xFF : 0;
		return 1;
	case 0x12: /* version */
		buf[0] = 0x00830117;
		return 1;
	case 0x13: /* status: own ID, slots, state */
		buf[0] = a->radio == RADIO_HOST ? (1u << 24) | a->devid
		         : a->radio == RADIO_CLIENT ? (5u << 24) | (1u << 16) | a->devid : 0;
		return 1;
	case 0x14: /* slots in use */
		if (a->radio != RADIO_HOST) {
			return 0;
		}
		buf[n++] = a->peerDevid ? 1 : 0;
		if (a->peerDevid) {
			buf[n++] = a->peerDevid;
		}
		return n;
	case 0x16: /* what to broadcast while hosting */
		if (a->plen == 6) {
			memcpy(a->broadcast, buf, sizeof(a->broadcast));
		}
		return 0;
	case 0x1D: /* broadcasts heard */
	case 0x1E:
		if (peer->radio == RADIO_HOST && !peer->peerDevid) {
			buf[n++] = peer->devid;
			memcpy(&buf[n], peer->broadcast, sizeof(peer->broadcast));
			n += 6;
		}
		return n;
	case 0x19: /* start hosting */
		if (a->radio == RADIO_CLIENT) {
			return -1;
		}
		if (a->radio == RADIO_IDLE) {
			a->devid = airNewId(index);
			a->peerDevid = 0;
			a->rxCount = 0;
			a->radio = RADIO_HOST;
		}
		return 0;
	case 0x1A: /* clients connected so far */
		if (a->radio != RADIO_HOST) {
			return -1;
		}
		if (a->peerDevid) {
			buf[n++] = a->peerDevid;
		}
		return n;
	case 0x1B: /* stop accepting clients */
		if (a->radio != RADIO_HOST) {
			return -1;
		}
		if (!a->peerDevid) {
			a->radio = RADIO_IDLE;
		}
		return 0;
	case 0x1F: /* connect to the host with this ID */
		if (a->radio == RADIO_HOST) {
			return -1;
		}
		if (peer->radio == RADIO_HOST && !peer->peerDevid && peer->devid == (buf[0] & 0xFFFF)) {
			a->devid = airNewId(index);
			a->radio = RADIO_CLIENT;
			a->rxCount = 0;
			peer->peerDevid = a->devid;
			peer->rxCount = 0;
		}
		return 0;
	case 0x20: /* connection under way? */
		if (a->radio == RADIO_HOST) {
			return -1;
		}
		buf[0] = a->radio == RADIO_CLIENT ? a->devid : 0x02000000;
		return 1;
	case 0x21: /* connection done */
		if (a->radio == RADIO_HOST) {
			return -1;
		}
		buf[0] = a->radio == RADIO_CLIENT ? a->devid : 0x01000000;
		return 1;
	case 0x24: /* send */
	case 0x25: /* send and wait */
		if (a->plen) {
			a->txLength = a->radio == RADIO_HOST ? buf[0] & 0x7F : (buf[0] >> 8) & 0x1F;
			uint32_t words = a->plen - 1 < 23 ? a->plen - 1 : 23;
			memcpy(a->tx, &buf[1], words * 4);
		}
		/* fall through */
	case 0x37: /* send the last data again, then wait */
		if (a->radio == RADIO_HOST && a->peerDevid) {
			airQueue(peer, a->tx, a->txLength <= 90 ? a->txLength : 90);
		} else if (a->radio == RADIO_CLIENT && peer->radio == RADIO_HOST
		           && peer->peerDevid == a->devid) {
			airQueue(peer, a->tx, a->txLength <= 16 ? a->txLength : 16);
		} else if (a->radio == RADIO_IDLE) {
			return -1;
		}
		return 0;
	case 0x26: /* receive */
		if (a->radio == RADIO_HOST) {
			buf[n++] = 0;
			if (a->rxCount) {
				uint32_t length = a->rx[0].length;
				buf[0] = length << 8;
				for (uint32_t i = 0; i < (length + 3) / 4; i++) {
					buf[n++] = airWord(&a->rx[0].data[i * 4]);
				}
				airDrop(a);
			}
			return n;
		}
		if (a->radio == RADIO_CLIENT) {
			uint32_t length = a->rxCount ? a->rx[0].length : 0;
			buf[n++] = length;
			for (uint32_t i = 0; i < (length + 3) / 4; i++) {
				buf[n++] = airWord(&a->rx[0].data[i * 4]);
			}
			if (a->rxCount) {
				airDrop(a);
			}
			return n;
		}
		return 0;
	case 0x27: /* wait for data */
		return 0;
	case 0x30: /* disconnect */
		if (a->radio == RADIO_CLIENT || (a->radio == RADIO_HOST && (buf[0] & 1) && a->plen)) {
			airPartingOf(index);
			if (a->radio == RADIO_CLIENT) {
				a->radio = RADIO_IDLE;
				a->devid = 0;
			} else {
				a->peerDevid = 0;
			}
			a->rxCount = 0;
		}
		return 0;
	default:
#ifdef DUALGBA_TEST
		fprintf(stderr, "adapter %d: unknown command %02x\n", index + 1, a->cmd);
#endif
		return 0;
	}
}

static void airFinishCommand(int index) {
	struct Adapter* a = &air[index];
	int answer = airCommand(index);
#ifdef DUALGBA_TEST
	if (getenv("DUALGBA_AIRLOG")) {
		fprintf(stderr, "adapter %d: frame %u command %02x (%u words) -> %d, radio %u\n", index + 1,
		        players[index].core->frameCounter(players[index].core), a->cmd, a->plen, answer,
		        a->radio);
	}
#endif
	a->count = 0;
	if (answer < 0) {
		a->comstate = AIR_RESPERR;
		a->error = 1;
	} else {
		a->comstate = AIR_RESPCMD;
		a->plen = (uint32_t) answer;
	}
}

/* One 32-bit transfer with the game as clock master: what the adapter answers to sent. */
static uint32_t airTransfer(int index, uint32_t sent) {
	struct Adapter* a = &air[index];
	uint32_t answer = 0x80000000;
	switch (a->comstate) {
	case AIR_RESET:
		answer = 0;
		if ((sent & 0xFFFF) == 0x494E) {
			a->comstate = AIR_HANDSHAKE;
		}
		break;
	case AIR_HANDSHAKE:
		answer = (sent << 16) | (~a->previous & 0xFFFF);
		if (sent == 0xB0BB8001) {
			a->comstate = AIR_WAITCMD;
		}
		break;
	case AIR_WAITCMD:
		if ((sent >> 16) == 0x9966) {
			a->plen = (sent >> 8) & 0xFF;
			a->cmd = sent & 0xFF;
			a->count = 0;
			if (a->plen) {
				a->comstate = AIR_WAITDATA;
			} else {
				airFinishCommand(index);
			}
		}
		break;
	case AIR_WAITDATA:
		a->buf[a->count++] = sent;
		if (a->count >= a->plen) {
			airFinishCommand(index);
		}
		break;
	case AIR_RESPCMD:
		answer = 0x99660080 | a->cmd | (a->plen << 8);
		if (a->cmd == 0x25 || a->cmd == 0x27 || a->cmd == 0x37) {
			/* Now the adapter drives the clock until it has something to say. */
			a->comstate = AIR_WAITEVENT;
			uint64_t now = cpuTime(index);
			a->waitUntil = now + (uint64_t) a->timeoutFrames * VIDEO_TOTAL_LENGTH;
			a->retransmitUntil = now + (uint64_t) a->retransmits * VIDEO_TOTAL_LENGTH / 6;
		} else {
			a->comstate = a->plen ? AIR_RESPDATA : AIR_WAITCMD;
		}
		break;
	case AIR_RESPDATA:
		answer = a->buf[a->count++];
		if (a->count >= a->plen) {
			a->comstate = AIR_WAITCMD;
		}
		break;
	case AIR_RESPERR:
		answer = 0x996601EE;
		a->comstate = AIR_RESPERR2;
		break;
	case AIR_RESPERR2:
		answer = a->error;
		a->comstate = AIR_WAITCMD;
		break;
	default:
		break;
	}
#ifdef DUALGBA_TEST
	if (getenv("DUALGBA_AIRLOG") && atoi(getenv("DUALGBA_AIRLOG")) > 1) {
		fprintf(stderr, "adapter %d: sent %08x -> %08x (state %u)\n", index + 1, sent, answer,
		        a->comstate);
	}
#endif
	a->previous = sent;
	return answer;
}

static int adapterIndex(struct GBASIODriver* driver) {
	return ((struct AdapterDriver*) driver)->index;
}

static bool adapterHandlesMode(struct GBASIODriver* driver, enum GBASIOMode mode) {
	(void) driver;
	return mode == GBA_SIO_NORMAL_32 || mode == GBA_SIO_NORMAL_8 || mode == GBA_SIO_GPIO;
}

static int adapterConnected(struct GBASIODriver* driver) {
	(void) driver;
	return 1;
}

/* A pulse on SD in general-purpose mode resets the adapter. */
static uint16_t adapterWriteRCNT(struct GBASIODriver* driver, uint16_t value) {
	uint16_t old = driver->p->rcnt;
#ifdef DUALGBA_TEST
	if (getenv("DUALGBA_AIRLOG") && atoi(getenv("DUALGBA_AIRLOG")) > 1) {
		fprintf(stderr, "adapter %d: rcnt %04x -> %04x (mode %d)\n", adapterIndex(driver) + 1, old,
		        value, driver->p->mode);
	}
#endif
	if (driver->p->mode == GBA_SIO_GPIO && (value & 0x20) && !(old & 0x02)) {
		airReset(&air[adapterIndex(driver)]);
	}
	return value;
}

static uint32_t airTransfer(int index, uint32_t sent);

static uint32_t sentWord(struct GBASIO* sio) {
	uint16_t* io = sio->p->memory.io;
	return io[GBA_REG(SIODATA32_LO)] | ((uint32_t) io[GBA_REG(SIODATA32_HI)] << 16);
}

static void adapterSchedule(struct AdapterDriver* self, int32_t cycles) {
	struct GBA* gba = self->d.p->p;
	mTimingDeschedule(&gba->timing, &self->transferDone);
	mTimingSchedule(&gba->timing, &self->transferDone, cycles);
	air[self->index].transferPending = 1;
	air[self->index].transferAt = mTimingGlobalTime(&gba->timing) + (uint64_t) cycles;
}

static void adapterTransferDone(struct mTiming* timing, void* context, uint32_t cyclesLate) {
	(void) timing;
	struct AdapterDriver* driver = context;
	air[driver->index].transferPending = 0;
	driver->d.p->siocnt |= 0x0004; /* busy with the word, until the game raises SO */
	GBASIONormal32FinishTransfer(driver->d.p, air[driver->index].response, cyclesLate);
}

/* SI is the adapter's busy line: low when it is ready for the next word. */
static uint16_t adapterWriteSIOCNT(struct GBASIODriver* driver, uint16_t value) {
	uint16_t old = driver->p->siocnt;
	/* Armed as slave and then switched to the game's own clock: on a GBA that starts the
	 * transfer (Nintendo's adapter library does this), while mGBA only starts one when the start
	 * bit itself goes up. */
	if ((value & 0x0080) && (old & 0x0080) && (value & 0x0001) && !(old & 0x0001)
	    && driver->p->mode == GBA_SIO_NORMAL_32) {
		struct AdapterDriver* self = (struct AdapterDriver*) driver;
		air[self->index].response = airTransfer(self->index, sentWord(driver->p));
		adapterSchedule(self, GBASIOTransferCycles(GBA_SIO_NORMAL_32, value, 1));
	}
	value = (value & ~0x0004) | (old & 0x0004);
	if (value & 0x0001) {
		if ((value & 0x0008) && !(old & 0x0008)) {
			value &= ~0x0004;
		}
	} else {
		if ((value & 0x0008) && !(old & 0x0008)) {
			value |= 0x0004;
		}
		if (!(value & 0x0008) && (old & 0x0008)) {
			value &= ~0x0004;
		}
	}
	return value;
}

/* The game starts a transfer: as clock master the answer is ready at once; as slave it waits
 * for the adapter (adapterUpdate). */
static bool adapterStart(struct GBASIODriver* driver) {
	int index = adapterIndex(driver);
	struct GBASIO* sio = driver->p;
	if (!(sio->siocnt & 0x0001)) {
		return false;
	}
	air[index].response = airTransfer(index, sentWord(sio));
	adapterSchedule((struct AdapterDriver*) driver,
	                GBASIOTransferCycles(GBA_SIO_NORMAL_32, sio->siocnt, 1));
	return false;
}

/* After each word the adapter is busy (SI high) until the game raises SO: Nintendo's library
 * waits for exactly that handshake before it goes on. */
static uint32_t adapterFinish32(struct GBASIODriver* driver) {
	driver->p->siocnt |= 0x0004;
	return air[adapterIndex(driver)].response;
}

static uint8_t adapterFinish8(struct GBASIODriver* driver) {
	driver->p->siocnt |= 0x0004;
	return (uint8_t) air[adapterIndex(driver)].response;
}

static bool airDataWaiting(const struct Adapter* a) {
	return (a->radio == RADIO_HOST || a->radio == RADIO_CLIENT) && a->rxCount > 0;
}

/* Between slices: an adapter waiting for an event answers the game when one has come. */
static void adapterUpdate(int index) {
	struct Adapter* a = &air[index];
	struct GBA* gba = players[index].core->board;
	struct GBASIO* sio = &gba->sio;
	if (sio->mode != GBA_SIO_NORMAL_32) {
		return;
	}
	if (a->comstate == AIR_WAITEVENT && !(sio->siocnt & 0x0001)) {
		uint64_t now = cpuTime(index);
		a->count = 0;
		if (a->radio == RADIO_IDLE) {
			a->buf[0] = 0x99660129; /* disconnected */
			a->buf[1] = 0xF;
			a->buf[2] = 0x80000000;
			a->plen = 3;
			a->comstate = AIR_WAITRESP;
		} else if (airDataWaiting(a)) {
			a->buf[0] = 0x99660028; /* data came in */
			a->buf[1] = 0x80000000;
			a->plen = 2;
			a->comstate = AIR_WAITRESP;
		} else if (a->radio == RADIO_HOST && now >= a->retransmitUntil) {
			a->buf[0] = 0x99660128; /* no answer from the clients */
			a->buf[1] = 0x00000F0F;
			a->buf[2] = 0x80000000;
			a->plen = 3;
			a->comstate = AIR_WAITRESP;
		} else if (now >= a->waitUntil) {
			a->buf[0] = 0x99660027; /* timed out */
			a->buf[1] = 0x80000000;
			a->plen = 2;
			a->comstate = AIR_WAITRESP;
		}
	}
	if (a->comstate == AIR_WAITRESP && !(sio->siocnt & 0x000C) && (sio->siocnt & 0x0080)) {
		uint32_t word = a->buf[a->count++];
		if (a->count >= a->plen) {
			a->comstate = AIR_WAITCMD;
		}
		GBASIONormal32FinishTransfer(sio, word, 0);
	}
}

/* Solo, for a game with a wireless counter: the probe for multiplayer mode, a Wireless Adapter
 * with nobody in range for the rest. With an adapter the game never sees one vanish: after a
 * wireless session it finds its partner gone, as when a friend walks away, instead of a link
 * error; and its counters work, just with nobody there until a session brings someone. */
static bool soloAdapter;

static void soloSetMode(struct GBASIODriver* driver, enum GBASIOMode mode) {
	probeSetMode(driver, mode);
}

static bool soloHandlesMode(struct GBASIODriver* driver, enum GBASIOMode mode) {
	return probeHandlesMode(driver, mode) || adapterHandlesMode(driver, mode);
}

static int soloConnected(struct GBASIODriver* driver) {
	return driver->p->mode == GBA_SIO_MULTI ? probeConnected(driver) : adapterConnected(driver);
}

static uint16_t soloWriteSIOCNT(struct GBASIODriver* driver, uint16_t value) {
	return driver->p->mode == GBA_SIO_MULTI ? probeWriteSIOCNT(driver, value)
	                                        : adapterWriteSIOCNT(driver, value);
}

static bool soloStart(struct GBASIODriver* driver) {
	return driver->p->mode == GBA_SIO_MULTI ? true : adapterStart(driver);
}

/* A game loaded into a lone adapter (continuing after a session, a resume, a suspend point)
 * already did its handshake: the adapter is ready for commands, with nobody in range. A game
 * waiting for the adapter to speak hears that its partner is gone. */
static void soloAdapterResumed(void) {
	if (!soloAdapter) {
		return;
	}
	struct GBA* gba = players[0].core->board;
	uint32_t ids = air[0].ids;
	airReset(&air[0]);
	air[0].ids = ids;
	air[0].comstate = AIR_WAITCMD;
	if (gba->sio.mode == GBA_SIO_NORMAL_32 && !(gba->sio.siocnt & 0x0001)) {
		air[0].comstate = AIR_WAITEVENT;
		air[0].waitUntil = air[0].retransmitUntil = 0;
	}
	mTimingDeschedule(&gba->timing, &adapterDrivers[0].transferDone);
}

static void attachSoloAdapter(void) {
	struct AdapterDriver* driver = &adapterDrivers[0];
	memset(driver, 0, sizeof(*driver));
	driver->index = 0;
	driver->d.setMode = soloSetMode;
	driver->d.handlesMode = soloHandlesMode;
	driver->d.connectedDevices = soloConnected;
	driver->d.writeRCNT = adapterWriteRCNT;
	driver->d.writeSIOCNT = soloWriteSIOCNT;
	driver->d.start = soloStart;
	driver->d.finishNormal32 = adapterFinish32;
	driver->d.finishNormal8 = adapterFinish8;
	driver->transferDone.context = driver;
	driver->transferDone.callback = adapterTransferDone;
	driver->transferDone.name = "Wireless Adapter transfer";
	driver->transferDone.priority = 0x80;
	memset(air, 0, sizeof(air));
	airReset(&air[0]);
	airReset(&air[1]);
	players[0].core->setPeripheral(players[0].core, mPERIPH_GBA_LINK_PORT, &driver->d);
	soloAdapter = true;
}

static void attachAdapters(void) {
	for (int i = 0; i < 2; i++) {
		struct AdapterDriver* driver = &adapterDrivers[i];
		memset(driver, 0, sizeof(*driver));
		driver->index = i;
		driver->d.handlesMode = adapterHandlesMode;
		driver->d.connectedDevices = adapterConnected;
		driver->d.writeRCNT = adapterWriteRCNT;
		driver->d.writeSIOCNT = adapterWriteSIOCNT;
		driver->d.start = adapterStart;
		driver->d.finishNormal32 = adapterFinish32;
		driver->d.finishNormal8 = adapterFinish8;
		driver->transferDone.context = driver;
		driver->transferDone.callback = adapterTransferDone;
		driver->transferDone.name = "Wireless Adapter transfer";
		driver->transferDone.priority = 0x80;
		players[i].core->setPeripheral(players[i].core, mPERIPH_GBA_LINK_PORT, &driver->d);
		/* A word under way when the state was saved finishes as it would have. */
		if (air[i].transferPending) {
			uint64_t now = cpuTime(i);
			adapterSchedule(driver, air[i].transferAt > now ? (int32_t) (air[i].transferAt - now) : 0);
		}
	}
	adaptersAttached = true;
}

static void detachAdapters(void) {
	if (!adaptersAttached) {
		return;
	}
	for (int i = 0; i < 2; i++) {
		struct GBA* gba = players[i].core->board;
		mTimingDeschedule(&gba->timing, &adapterDrivers[i].transferDone);
		players[i].core->setPeripheral(players[i].core, mPERIPH_GBA_LINK_PORT, NULL);
	}
	adaptersAttached = false;
}

static void attachCable(void) {
	GBASIOLockstepCoordinatorInit(&coordinator);
	for (int i = 0; i < 2; i++) {
		GBASIOLockstepCoordinatorAttach(&coordinator, &players[i].cable);
		players[i].core->setPeripheral(players[i].core, mPERIPH_GBA_LINK_PORT, &players[i].cable.d);
	}
	/* Games carried in may already be in a link mode. The cable takes each port's mode over
	 * silently when it is plugged in, but the other GBA only learns a mode from a change: each
	 * port is switched to general-purpose mode and back, the events a game itself would cause. */
	for (int i = 0; i < 2; i++) {
		struct GBA* gba = players[i].core->board;
		enum GBASIOMode mode = gba->sio.mode;
#ifdef DUALGBA_TEST
		fprintf(stderr, "cable: player %d port mode %d, frame %u\n", i + 1, (int) mode,
		        players[i].core->frameCounter(players[i].core));
#endif
		if (players[i].cable.d.setMode && (int) mode >= 0 && mode != GBA_SIO_GPIO) {
			players[i].cable.d.setMode(&players[i].cable.d, GBA_SIO_GPIO);
			players[i].cable.d.setMode(&players[i].cable.d, mode);
		}
		/* Which GBA is the parent and each one's ID are live lines on real hardware, but mGBA
		 * computes them when the game writes the control register; a game waiting on its link
		 * screen only reads it. They are set as the next write would now set them. */
		if (mode == GBA_SIO_MULTI) {
			gba->sio.siocnt = GBASIOMultiplayerSetId(gba->sio.siocnt, i);
			gba->sio.siocnt = GBASIOMultiplayerSetSlave(gba->sio.siocnt, i != 0);
		}
	}
	cableAttached = true;
}

/* Unplugged: each system's port empty again, the cable's bookkeeping gone. */
static void detachCable(void) {
	if (!cableAttached) {
		return;
	}
	for (int i = 0; i < 2; i++) {
		players[i].core->setPeripheral(players[i].core, mPERIPH_GBA_LINK_PORT, NULL);
		GBASIOLockstepCoordinatorDetach(&coordinator, &players[i].cable);
	}
	GBASIOLockstepCoordinatorDeinit(&coordinator);
	cableAttached = false;
}

/* The link between the two systems, whichever it is. */
static void plugIn(void) {
	if (wireless) {
		attachAdapters();
	} else {
		attachCable();
	}
}

static void unplug(void) {
	if (wireless) {
		detachAdapters();
	} else {
		detachCable();
	}
}

static void syncFrameOffsets(void) {
	for (int i = 0; i < count; i++) {
		frameOffset[i] = (int32_t) (players[i].core->frameCounter(players[i].core) - targetFrame);
	}
}

static void loadStartStates(void);

/* After the probe's state: a game resumed on its link screen was not just opened there. */
static void probeResumed(void) {
	probeReset();
	struct GBA* gba = players[0].core->board;
	probeMode = gba->sio.mode;
	probeReported = probeMode == GBA_SIO_MULTI;
	probeLeftAt = frameNow();
}

/* Solo after a link session: this device's system as the session left it, save included. */
static void loadSoloStart(void) {
	char path[4096];
	systemPath(path, sizeof(path), "dualgba_solo.st");
	struct VFile* state = openWhole(path);
	if (!state) {
		return;
	}
	/* Back on this device's clock: the session's clock setting stays behind. */
	bool ok = mCoreLoadStateNamed(players[0].core, state, SAVESTATE_SAVEDATA);
	state->close(state);
	if (log_cb) {
		log_cb(ok ? RETRO_LOG_INFO : RETRO_LOG_WARN, "dual GBA: %s the linked game alone\n",
		       ok ? "continues" : "could not continue");
	}
	probeResumed();
	soloAdapterResumed();
}

/* A session guest is sent the host's state before it runs a frame: the cable goes in after that
 * state, as the host plugged its own in after its systems' start states. The cable's own
 * bookkeeping is not part of a state; plugged in at another moment, it never matched the host's
 * and both waited for each other forever. */
static bool cableAfterState;

/* The saves go in on the first frame, as in mGBA's own libretro port: the frontend fills the
 * save RAM only after loading the game. */
static void loadSaves(void) {
	char path[4096];
	systemPath(path, sizeof(path), "dualgba_other.sav");
	struct VFile* other = solo ? NULL : openWhole(path);
	if (other) {
		size_t size = (size_t) other->size(other);
		other->read(other, players[1 - localPlayer].save, size < SAVE_MAX ? size : SAVE_MAX);
		other->close(other);
	}
	for (int i = 0; i < count; i++) {
		struct VFile* save = VFileFromMemory(players[i].save, SAVE_MAX);
		if (!players[i].core->loadSave(players[i].core, save)) {
			save->close(save);
		}
	}
	deferred = false;
	if (solo) {
		setupMemoryMap();
		loadSoloStart();
	} else {
		loadStartStates();
	}
}

/* Linked: a system whose game was already running starts from that game's state, save included;
 * the cable goes in afterwards, onto both systems as they now are. */
static void loadStartStates(void) {
	for (int i = 0; i < 2; i++) {
		char path[4096];
		snprintf(path, sizeof(path), "%s/dualgba_state%d.st", systemDir, i + 1);
		struct VFile* state = openWhole(path);
		if (!state) {
			continue;
		}
		/* Without its clock setting: a game played alone reads this device's clock, and two
		 * devices' clocks never agree to the millisecond. The session's own clock stays. */
		bool ok = mCoreLoadStateNamed(players[i].core, state, SAVESTATE_SAVEDATA);
		state->close(state);
#ifdef DUALGBA_TEST
		fprintf(stderr, "start state %d: %s\n", i + 1, ok ? "loaded" : "FAILED");
#endif
		if (log_cb) {
			log_cb(ok ? RETRO_LOG_INFO : RETRO_LOG_WARN, "dual GBA: player %d %s its running game\n",
			       i + 1, ok ? "continues" : "could not continue");
		}
	}
	targetFrame = players[0].core->frameCounter(players[0].core);
	syncFrameOffsets();
	if (!cableAfterState) {
		plugIn();
	}
}

RETRO_API bool retro_load_game(const struct retro_game_info* game) {
	if (!game || !game->path) {
		return false;
	}
	struct retro_vfs_interface_info vfsInfo = { 1, NULL };
	vfs = environ_cb(RETRO_ENVIRONMENT_GET_VFS_INTERFACE, &vfsInfo) ? vfsInfo.iface : NULL;
	const char* dir = NULL;
	if (environ_cb(RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY, &dir) && dir) {
		snprintf(systemDir, sizeof(systemDir), "%s", dir);
	} else {
		snprintf(systemDir, sizeof(systemDir), ".");
	}
	enum retro_pixel_format format = RETRO_PIXEL_FORMAT_XRGB8888;
	if (!environ_cb(RETRO_ENVIRONMENT_SET_PIXEL_FORMAT, &format)) {
		return false;
	}
	solo = strcmp(option("emugo_dualgba_mode", "linked"), "solo") == 0;
	struct retro_rumble_interface rumbleInterface = { NULL };
	rumbleState = environ_cb(RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE, &rumbleInterface)
	                  ? rumbleInterface.set_rumble_state : NULL;
	count = solo ? 1 : 2;
	localPlayer = !solo && strcmp(option("emugo_dualgba_player", "1"), "2") == 0 ? 1 : 0;
	bothViews = !solo && strcmp(option("emugo_dualgba_view", "own"), "both") == 0;
	bool intro = strcmp(option("emugo_dualgba_intro", "on"), "on") == 0;
	const char* rom2Mode = option("emugo_dualgba_rom2", "same");
	wireless = !solo && strcmp(option("emugo_dualgba_link", "cable"), "wireless") == 0;
	memset(air, 0, sizeof(air));
	airReset(&air[0]);
	airReset(&air[1]);

	frame = calloc((size_t) 2 * W * H, sizeof(uint32_t));
	char path[4096];
	systemPath(path, sizeof(path), "gba_bios.bin");
	struct VFile* bios1 = openWhole(path);
	struct VFile* bios2 = openWhole(path);

	struct VFile* rom1 = openWhole(game->path);
	struct VFile* rom2 = NULL;
	if (solo) {
		if (!rom1 || !setupPlayer(0, rom1, bios1, intro)) {
			return false;
		}
		players[0].core->reset(players[0].core);
		memset(&probe, 0, sizeof(probe));
		probe.setMode = probeSetMode;
		probe.handlesMode = probeHandlesMode;
		probe.connectedDevices = probeConnected;
		probe.writeSIOCNT = probeWriteSIOCNT;
		probeReset();
		probeFast = strcmp(option("emugo_dualgba_probe", "slow"), "fast") == 0;
		unsigned at = 0, screen = 0, script = 0;
		int fields = sscanf(option("emugo_dualgba_wireless", ""), "%x=%x,%x", &at, &screen, &script);
		wirelessScript = false;
		if (fields >= 2 && at + 4 <= GBA_SIZE_IWRAM) {
			wirelessAt = at;
			wirelessScreen = screen;
			wirelessScript = fields == 3 && script < GBA_SIZE_IWRAM;
			wirelessScriptAt = script;
		} else {
			wirelessAt = wirelessScreen = 0;
		}
		if (wirelessScreen) {
			attachSoloAdapter();
		} else {
			soloAdapter = false;
			players[0].core->setPeripheral(players[0].core, mPERIPH_GBA_LINK_PORT, &probe);
		}
		targetFrame = frameNow();
		frameOffset[0] = 0;
		loaded = true;
		deferred = true;
		return true;
	}
	if (strcmp(rom2Mode, "file") == 0) {
		systemPath(path, sizeof(path), "dualgba_rom2.gba");
		rom2 = openWhole(path);
	} else if (strcmp(rom2Mode, "none") != 0) {
		rom2 = openWhole(game->path);
	}
	/* A system without a cartridge waits in the BIOS to be sent a game: that needs the BIOS. */
	if (!rom1 || (!rom2 && !bios2)) {
		return false;
	}
	if (!setupPlayer(0, rom1, bios1, intro) || !setupPlayer(1, rom2, bios2, intro)) {
		return false;
	}
	for (int i = 0; i < 2; i++) {
		players[i].core->reset(players[i].core);
	}
	/* The cable goes in once the saves and any start states are in (loadSaves, first frame). */
	cableAttached = false;
	targetFrame = players[0].core->frameCounter(players[0].core);
	frameOffset[0] = frameOffset[1] = 0;
#ifdef DUALGBA_TEST
	firstChoice = getenv("DUALGBA_ORDER") && atoi(getenv("DUALGBA_ORDER")) == 1;
#endif
	mixQueued[0] = mixQueued[1] = 0;
	loaded = true;
	deferred = true;
	return true;
}

RETRO_API bool retro_load_game_special(unsigned type, const struct retro_game_info* info,
                                      size_t count) {
	(void) type;
	(void) info;
	(void) count;
	return false;
}

RETRO_API void retro_unload_game(void) {
	if (!loaded) {
		return;
	}
	if (solo) {
		if (soloAdapter) {
			struct GBA* gba = players[0].core->board;
			mTimingDeschedule(&gba->timing, &adapterDrivers[0].transferDone);
		}
		players[0].core->setPeripheral(players[0].core, mPERIPH_GBA_LINK_PORT, NULL);
		soloAdapter = false;
	} else {
		unplug();
	}
	for (int i = 0; i < count; i++) {
		mCoreConfigDeinit(&players[i].core->config);
		players[i].core->deinit(players[i].core);
		free(players[i].save);
		free(players[i].audio);
	}
	memset(players, 0, sizeof(players));
	if (frameStartState) {
		frameStartState->close(frameStartState);
		entryState->close(entryState);
		frameStartState = entryState = NULL;
	}
	entryValid = false;
	for (int i = 0; i < loadedCount; i++) {
		free(loadedFiles[i]);
	}
	loadedCount = 0;
	free(frame);
	frame = NULL;
	loaded = false;
}

RETRO_API void retro_reset(void) {
	for (int i = 0; i < count; i++) {
		players[i].core->reset(players[i].core);
		players[i].asleep = false;
	}
	targetFrame = players[0].core->frameCounter(players[0].core);
}

/* Both systems run to the end of the next frame, a slice at a time. The cable puts a system to
 * sleep while it is ahead, and the other one runs meanwhile. When only a sleeper is left before
 * the frame ends, the system that already finished runs on into the next frame to wake it. */
static void runBothFrames(void) {
	++targetFrame;
	if (solo && soloAdapter) {
		/* In slices, so the adapter answers within a slice. */
		uint32_t frame = players[0].core->frameCounter(players[0].core);
		for (long slices = 0; slices < 4000000
		     && players[0].core->frameCounter(players[0].core) == frame; ++slices) {
			players[0].core->runLoop(players[0].core);
			adapterUpdate(0);
		}
		return;
	}
	if (solo) {
		players[0].core->runFrame(players[0].core);
		return;
	}
	if (wireless) {
		/* Over the air: whichever system is behind in time runs a slice, so each adapter hears
		 * the other one within a slice. */
		for (long slices = 0; slices < 4000000; ++slices) {
			bool behind[2];
			for (int i = 0; i < 2; i++) {
				behind[i] = players[i].core->frameCounter(players[i].core) < targetFrame + frameOffset[i];
			}
			if (!behind[0] && !behind[1]) {
				return;
			}
			int next = !behind[0] ? 1 : !behind[1] ? 0 : (cpuTime(0) <= cpuTime(1) ? 0 : 1);
			players[next].core->runLoop(players[next].core);
			adapterUpdate(next);
			adapterUpdate(1 - next);
		}
		return;
	}
	for (long slices = 0; slices < 4000000; ++slices) {
		bool behind[2];
		for (int i = 0; i < 2; i++) {
			/* Systems carried in from running games count frames from different points. */
			behind[i] = players[i].core->frameCounter(players[i].core) < targetFrame + frameOffset[i];
		}
		if (!behind[0] && !behind[1]) {
			return;
		}
		int next = -1;
		for (int k = 0; k < 2 && next < 0; k++) {
			int i = (k + firstChoice) & 1;
			if (behind[i] && !players[i].asleep) {
				next = i;
			}
		}
		for (int k = 0; k < 2 && next < 0; k++) {
			int i = (k + firstChoice) & 1;
			if (!players[i].asleep) {
				next = i;
			}
		}
		if (next < 0) {
			/* Both asleep cannot happen with a working cable; never hang the game. */
			players[0].asleep = players[1].asleep = false;
			next = behind[0] ? 0 : 1;
		}
		players[next].core->runLoop(players[next].core);
	}
}



/* This frame's sound at OUTPUT_RATE, from the rate the game runs the GBA's sound at now. */
static int drainAudio(int index) {
	struct Player* player = &players[index];
	struct mAudioBuffer* buffer = player->core->getAudioBuffer(player->core);
	int available = mAudioBufferAvailable(buffer);
	if (available > (int) player->audioSize) {
		available = (int) player->audioSize;
	}
	int count = available > 0 ? mAudioBufferRead(buffer, player->audio, available) : 0;
	unsigned rate = player->core->audioSampleRate(player->core);
	if (count <= 0 || !rate) {
		return 0;
	}
	int out = (int) ((int64_t) count * OUTPUT_RATE / rate);
	if (out > AUDIO_MAX) {
		out = AUDIO_MAX;
	}
	int16_t* dest = resampled[index];
	for (int i = 0; i < out; i++) {
		/* Linear between the two nearest input samples. */
		int64_t position = (int64_t) i * count * 65536 / out;
		int at = (int) (position >> 16), next = at + 1 < count ? at + 1 : at;
		int weight = (int) (position & 0xFFFF);
		for (int channel = 0; channel < 2; channel++) {
			int a = player->audio[at * 2 + channel], b = player->audio[next * 2 + channel];
			dest[i * 2 + channel] = (int16_t) (a + (((b - a) * weight) >> 16));
		}
	}
	return out;
}

RETRO_API void retro_run(void) {
	if (!loaded) {
		return;
	}
	if (deferred) {
		loadSaves();
	}
	if (solo && probeFast && probeMode != GBA_SIO_MULTI) {
		if (!frameStartState) {
			frameStartState = VFileMemChunk(NULL, 0);
			entryState = VFileMemChunk(NULL, 0);
		}
		frameStartState->truncate(frameStartState, 0);
		frameStartState->seek(frameStartState, 0, SEEK_SET);
		mCoreSaveStateNamed(players[0].core, frameStartState, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	}
	poll_cb();
	for (int port = 0; port < count; port++) {
		uint32_t keys = 0;
		for (size_t i = 0; i < sizeof(keymap) / sizeof(*keymap); ++i) {
			keys |= (uint32_t) (!!input_cb(port, RETRO_DEVICE_JOYPAD, 0, keymap[i])) << i;
		}
		players[port].core->setKeys(players[port].core, keys);
	}
	runBothFrames();
	unsigned width = bothViews ? 2 * W : W;
	/* mGBA's 32-bit pixels are red, green, blue from the low byte up; libretro's XRGB8888 has
	 * blue there. Converted into a picture of its own: mGBA's must stay as mGBA left it, since
	 * not every line is drawn anew every frame. */
	for (size_t i = 0; i < (size_t) width * H; i++) {
		uint32_t pixel = frame[i];
		shown[i] = 0xFF000000 | ((pixel >> 16) & 0xFF) | (pixel & 0xFF00) | ((pixel & 0xFF) << 16);
	}
	video_cb(shown, width, H, width * sizeof(uint32_t));

	if (solo) {
		probeCheck();
	}
#ifdef DUALGBA_TEST
	if (getenv("DUALGBA_IWRAM_AT") && getenv("DUALGBA_IWRAM_FILE")
	    && frameNow() == (uint32_t) atoi(getenv("DUALGBA_IWRAM_AT"))) {
		FILE* f = fopen(getenv("DUALGBA_IWRAM_FILE"), "wb");
		if (f) {
			struct GBA* g = players[0].core->board;
			fwrite(g->memory.iwram, 1, GBA_SIZE_IWRAM, f);
			fclose(f);
		}
	}
#endif
	int counts[2] = { drainAudio(0), solo ? 0 : drainAudio(1) };
	if (!audio_batch_cb) {
		return;
	}
	if (!bothViews) {
		if (counts[localPlayer] > 0) {
			audio_batch_cb(resampled[localPlayer], counts[localPlayer]);
		}
		return;
	}
	/* Two players on one device hear both systems. The two seldom deliver exactly the same
	 * number of samples in a frame, so each goes into a queue and only what both have is mixed;
	 * padding the shorter one with silence made a little gap every frame (a gurgling sound). */
	for (int i = 0; i < 2; i++) {
		int room = MIX_QUEUE - mixQueued[i];
		int add = counts[i] < room ? counts[i] : room;
		memcpy(mixQueue[i] + mixQueued[i] * 2, resampled[i], (size_t) add * 2 * sizeof(int16_t));
		mixQueued[i] += add;
	}
	int count = mixQueued[0] < mixQueued[1] ? mixQueued[0] : mixQueued[1];
	for (int i = 0; i < count * 2; i++) {
		resampled[0][i] = (int16_t) ((mixQueue[0][i] + mixQueue[1][i]) / 2);
	}
	for (int i = 0; i < 2; i++) {
		mixQueued[i] -= count;
		memmove(mixQueue[i], mixQueue[i] + count * 2, (size_t) mixQueued[i] * 2 * sizeof(int16_t));
	}
	if (count > 0) {
		audio_batch_cb(resampled[0], count);
	}
}

/* ---- States: the frame, then both systems with their saves ---- */

static struct VFile* stateOf(int index) {
	struct VFile* vf = VFileMemChunk(NULL, 0);
	mCoreSaveStateNamed(players[index].core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	return vf;
}

RETRO_API size_t retro_serialize_size(void) {
	if (!loaded) {
		return 0;
	}
	if (deferred) {
		loadSaves();
	}
	if (solo) {
		/* Solo: a plain mGBA state, as the downloaded mGBA core writes it. */
		struct VFile* vf = stateOf(0);
		size_t size = vf->size(vf);
		vf->close(vf);
		return size + 64 * 1024;
	}
	size_t total = 4;
	for (int i = 0; i < 2; i++) {
		struct VFile* vf = stateOf(i);
		total += 4 + vf->size(vf);
		vf->close(vf);
	}
	if (wireless) {
		total += 4 + sizeof(air);
	}
	/* Room for a state that grows a little, such as one with a save written meanwhile. */
	return total + 64 * 1024;
}

static void put32(uint8_t* out, uint32_t value) {
	out[0] = value;
	out[1] = value >> 8;
	out[2] = value >> 16;
	out[3] = value >> 24;
}

static uint32_t get32(const uint8_t* in) {
	return in[0] | (in[1] << 8) | (in[2] << 16) | ((uint32_t) in[3] << 24);
}

RETRO_API bool retro_serialize(void* data, size_t size) {
	if (!loaded) {
		return false;
	}
	if (deferred) {
		loadSaves();
	}
	uint8_t* out = data;
	memset(out, 0, size);
	if (solo) {
		/* For a link session (emugo_dualgba_carry entry): the game as its link screen opened. */
		bool entry = entryValid && probeMode == GBA_SIO_MULTI
		             && strcmp(option("emugo_dualgba_carry", "now"), "entry") == 0;
		struct VFile* vf = entry ? entryState : stateOf(0);
		size_t length = vf->size(vf);
		bool fits = length <= size;
		if (fits) {
			vf->seek(vf, 0, SEEK_SET);
			vf->read(vf, out, length);
		}
		if (!entry) {
			vf->close(vf);
		} else if (log_cb) {
			log_cb(RETRO_LOG_INFO, "dual GBA: carried as the link screen opened\n");
		}
		return fits;
	}
	size_t used = 4;
	put32(out, targetFrame);
	for (int i = 0; i < 2; i++) {
		struct VFile* vf = stateOf(i);
		size_t length = vf->size(vf);
		if (used + 4 + length > size) {
			vf->close(vf);
			return false;
		}
		put32(out + used, (uint32_t) length);
		vf->seek(vf, 0, SEEK_SET);
		vf->read(vf, out + used + 4, length);
		vf->close(vf);
		used += 4 + length;
	}
	if (wireless) {
		if (used + 4 + sizeof(air) > size) {
			return false;
		}
		put32(out + used, (uint32_t) sizeof(air));
		memcpy(out + used + 4, air, sizeof(air));
	}
	return true;
}

RETRO_API bool retro_unserialize(const void* data, size_t size) {
	if (!loaded || size < 12) {
		return false;
	}
	if (deferred) {
		cableAfterState = !solo;
		loadSaves();
	}
	if (solo) {
		struct VFile* vf = VFileFromConstMemory(data, size);
		bool ok = mCoreLoadStateNamed(players[0].core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
		vf->close(vf);
		/* A game resumed on its link screen was not just opened there: it asks again once it
		 * leaves that screen and comes back. */
		probeResumed();
		soloAdapterResumed();
		return ok;
	}
	const uint8_t* in = data;
	size_t used = 4;
	/* The cable's bookkeeping is not part of a state: unplugged, both systems loaded, plugged in
	 * again, as the host plugged its cable in after its systems' start states. A cable left in
	 * across the load never matched the host's, and both devices waited for each other. */
	cableAfterState = false;
	/* Both lengths checked before anything is touched. */
	size_t first = used + 4 <= size ? get32(in + used) : size;
	size_t second = used + 4 + first + 4 <= size ? get32(in + used + 4 + first) : size;
	if (used + 4 + first + 4 + second > size) {
		return false;
	}
	unplug();
	bool ok = true;
	for (int i = 0; i < 2 && ok; i++) {
		size_t length = get32(in + used);
		struct VFile* vf = VFileFromConstMemory(in + used + 4, length);
		ok = mCoreLoadStateNamed(players[i].core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
		vf->close(vf);
		used += 4 + length;
	}
	if (ok) {
		targetFrame = get32(in);
	}
	syncFrameOffsets();
	players[0].asleep = players[1].asleep = false;
	/* The adapters as they were, when the state has them. */
	if (wireless && ok && used + 4 <= size && get32(in + used) == sizeof(air)
	    && used + 4 + sizeof(air) <= size) {
		memcpy(air, in + used + 4, sizeof(air));
	}
	plugIn();
	return ok;
}

RETRO_API void retro_cheat_reset(void) {}
RETRO_API void retro_cheat_set(unsigned index, bool enabled, const char* code) {
	(void) index;
	(void) enabled;
	(void) code;
}

RETRO_API unsigned retro_get_region(void) {
	return RETRO_REGION_NTSC;
}

RETRO_API void* retro_get_memory_data(unsigned id) {
	if (!loaded) {
		return NULL;
	}
	switch (id) {
	case RETRO_MEMORY_SAVE_RAM:
		return players[localPlayer].save;
	case RETRO_MEMORY_SYSTEM_RAM:
		if (solo) {
			return ((struct GBA*) players[0].core->board)->memory.wram;
		}
		/* Both systems, so a desync in either one shows. */
		for (int i = 0; i < 2; i++) {
			struct GBA* gba = players[i].core->board;
			memcpy(ramView + i * RAM_SIZE, gba->memory.wram, GBA_SIZE_EWRAM);
			memcpy(ramView + i * RAM_SIZE + GBA_SIZE_EWRAM, gba->memory.iwram, GBA_SIZE_IWRAM);
		}
		return ramView;
	default:
		return NULL;
	}
}

RETRO_API size_t retro_get_memory_size(unsigned id) {
	if (!loaded) {
		return 0;
	}
	switch (id) {
	case RETRO_MEMORY_SAVE_RAM: {
		struct GBA* gba = players[localPlayer].core->board;
		return gba->memory.savedata.type == GBA_SAVEDATA_AUTODETECT
		           ? SAVE_MAX
		           : GBASavedataSize(&gba->memory.savedata);
	}
	case RETRO_MEMORY_SYSTEM_RAM:
		return solo ? GBA_SIZE_EWRAM : sizeof(ramView);
	default:
		return 0;
	}
}
