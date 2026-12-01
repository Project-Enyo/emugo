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
	probeMode = mode;
#ifdef DUALGBA_TEST
	fprintf(stderr, "link probe: frame %u mode %d%s\n", now, mode,
	        mode == GBA_SIO_MULTI && probeFromBios ? " (BIOS)" : "");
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
}

/* After each frame: asks the frontend once per wait for a partner. */
static void probeCheck(void) {
	uint32_t now = frameNow();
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
		{ "emugo_dualgba_probe", "Link screen detection; slow|fast" },
		{ "emugo_dualgba_carry", "State for a link session; now|entry" },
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
	bool ok = mCoreLoadStateNamed(players[0].core, state, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	state->close(state);
	if (log_cb) {
		log_cb(ok ? RETRO_LOG_INFO : RETRO_LOG_WARN, "dual GBA: %s the linked game alone\n",
		       ok ? "continues" : "could not continue");
	}
	probeResumed();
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
		bool ok = mCoreLoadStateNamed(players[i].core, state, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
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
		attachCable();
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
		players[0].core->setPeripheral(players[0].core, mPERIPH_GBA_LINK_PORT, &probe);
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
		players[0].core->setPeripheral(players[0].core, mPERIPH_GBA_LINK_PORT, NULL);
	} else {
		detachCable();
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
	if (solo) {
		players[0].core->runFrame(players[0].core);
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
	detachCable();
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
	attachCable();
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
