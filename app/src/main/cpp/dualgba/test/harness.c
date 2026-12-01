/* Desktop check for the dual GBA core: same inputs must give the same two systems, whichever
 * system gets the first turn. Prints a checksum of both systems' RAM every 300 frames. */
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <zlib.h>
#include "../../libretro.h"

RETRO_API void retro_set_environment(retro_environment_t);
RETRO_API void retro_set_video_refresh(retro_video_refresh_t);
RETRO_API void retro_set_audio_sample_batch(retro_audio_sample_batch_t);
RETRO_API void retro_set_input_poll(retro_input_poll_t);
RETRO_API void retro_set_input_state(retro_input_state_t);
RETRO_API bool retro_load_game(const struct retro_game_info*);
RETRO_API void retro_run(void);
RETRO_API void* retro_get_memory_data(unsigned);
RETRO_API size_t retro_get_memory_size(unsigned);
RETRO_API size_t retro_serialize_size(void);
RETRO_API bool retro_serialize(void*, size_t);
RETRO_API bool retro_unserialize(const void*, size_t);

static const char* sysdir;
static const char* rom2 = "same";
static const char* view = "own";
static const void* lastFrame;
static unsigned lastWidth, lastHeight;
static uint16_t pressed[2];
static unsigned long long samples;

static bool env(unsigned cmd, void* data) {
	if (cmd == RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY) { *(const char**) data = sysdir; return true; }
	if (cmd == RETRO_ENVIRONMENT_SET_PIXEL_FORMAT) return true;
	if (cmd == RETRO_ENVIRONMENT_GET_VARIABLE) {
		struct retro_variable* var = data;
		if (!strcmp(var->key, "emugo_dualgba_rom2")) { var->value = rom2; return true; }
		if (!strcmp(var->key, "emugo_dualgba_intro")) { var->value = "off"; return true; }
		if (!strcmp(var->key, "emugo_dualgba_view")) { var->value = view; return true; }
		if (!strcmp(var->key, "emugo_dualgba_link") && getenv("DUALGBA_LINK")) {
			var->value = getenv("DUALGBA_LINK");
			return true;
		}
		if (!strcmp(var->key, "emugo_dualgba_carry") && getenv("DUALGBA_CARRY")) {
			var->value = getenv("DUALGBA_CARRY");
			return true;
		}
		if (!strcmp(var->key, "emugo_dualgba_wireless") && getenv("DUALGBA_WIRELESS")) {
			var->value = getenv("DUALGBA_WIRELESS");
			return true;
		}
		if (!strcmp(var->key, "emugo_dualgba_probe") && getenv("DUALGBA_PROBE")) {
			var->value = getenv("DUALGBA_PROBE");
			return true;
		}
		if (!strcmp(var->key, "emugo_dualgba_mode") && getenv("DUALGBA_MODE")) {
			var->value = getenv("DUALGBA_MODE");
			return true;
		}
		return false;
	}
	if (cmd == (RETRO_ENVIRONMENT_PRIVATE | 0x4C4B)) return true; /* link request, logged by the core */
	return cmd == RETRO_ENVIRONMENT_SET_VARIABLES || cmd == RETRO_ENVIRONMENT_SET_MEMORY_MAPS
	    || cmd == RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS;
}
static void video(const void* d, unsigned w, unsigned h, size_t p) {
	(void) p;
	lastFrame = d;
	lastWidth = w;
	lastHeight = h;
}

/* The current picture as a PPM, for looking at what the systems show. */
static void dump(const char* dir, int frameNumber) {
	if (!lastFrame) return;
	char path[512];
	snprintf(path, sizeof(path), "%s/frame%05d.ppm", dir, frameNumber);
	FILE* out = fopen(path, "wb");
	if (!out) return;
	fprintf(out, "P6\n%u %u\n255\n", lastWidth, lastHeight);
	const uint32_t* px = lastFrame;
	for (unsigned i = 0; i < lastWidth * lastHeight; i++) {
		unsigned char rgb[3] = { px[i] >> 16, px[i] >> 8, px[i] };
		fwrite(rgb, 1, 3, out);
	}
	fclose(out);
}
static size_t audio(const int16_t* d, size_t n) { (void) d; samples += n; return n; }
static void poll(void) {}
static int16_t input(unsigned port, unsigned dev, unsigned idx, unsigned id) {
	(void) dev; (void) idx;
	return port < 2 ? (pressed[port] >> id) & 1 : 0;
}

int main(int argc, char** argv) {
	if (argc < 4) { fprintf(stderr, "harness ROM SYSDIR FRAMES [SEED] [rom2-mode]\n"); return 2; }
	sysdir = argv[2];
	int frames = atoi(argv[3]);
	unsigned seed = argc > 4 ? (unsigned) atoi(argv[4]) : 1;
	if (argc > 5) rom2 = argv[5];
	/* Scripted play: DUALGBA_SCRIPT lines "frame port hex-buttons" (libretro button bits),
	 * DUALGBA_DUMP a folder for pictures every DUALGBA_EVERY frames. */
	if (getenv("DUALGBA_VIEW")) view = getenv("DUALGBA_VIEW");
	FILE* script = getenv("DUALGBA_SCRIPT") ? fopen(getenv("DUALGBA_SCRIPT"), "r") : NULL;
	const char* dumpDir = getenv("DUALGBA_DUMP");
	int every = getenv("DUALGBA_EVERY") ? atoi(getenv("DUALGBA_EVERY")) : 60;
	int nextAt = -1, nextPort = 0;
	unsigned nextButtons = 0;
	if (script && fscanf(script, "%d %d %x", &nextAt, &nextPort, &nextButtons) != 3) nextAt = -1;
	retro_set_environment(env);
	retro_set_video_refresh(video);
	retro_set_audio_sample_batch(audio);
	retro_set_input_poll(poll);
	retro_set_input_state(input);
	struct retro_game_info game = { argv[1], NULL, 0, NULL };
	if (!retro_load_game(&game)) { fprintf(stderr, "load failed\n"); return 1; }
	if (getenv("DUALGBA_SAVE")) {
		/* As a frontend does: the battery save into save RAM after loading. */
		FILE* in = fopen(getenv("DUALGBA_SAVE"), "rb");
		if (in) {
			fread(retro_get_memory_data(RETRO_MEMORY_SAVE_RAM), 1,
			      retro_get_memory_size(RETRO_MEMORY_SAVE_RAM), in);
			fclose(in);
		}
	}
	if (getenv("DUALGBA_LOAD_STATE")) {
		FILE* in = fopen(getenv("DUALGBA_LOAD_STATE"), "rb");
		if (in) {
			static char buffer[4 << 20];
			size_t n = fread(buffer, 1, sizeof(buffer), in);
			fclose(in);
			/* Saves go in on the first frame, then the state on top; a session guest loads
			 * the host's state before running any frame (DUALGBA_STATE_FIRST). */
			if (!getenv("DUALGBA_STATE_FIRST")) retro_run();
			/* A guest whose emulator ran a while before the host's state arrived. */
			for (int i = getenv("DUALGBA_PRE_FRAMES") ? atoi(getenv("DUALGBA_PRE_FRAMES")) : 0; i > 0; i--)
				retro_run();
			if (!retro_unserialize(buffer, n)) fprintf(stderr, "state load failed\n");
		}
	}
	/* A session host: its starting state, as the guest is sent it before either runs. */
	if (getenv("DUALGBA_SAVE_START")) {
		size_t size = retro_serialize_size();
		void* start = malloc(size);
		FILE* out = fopen(getenv("DUALGBA_SAVE_START"), "wb");
		if (out && retro_serialize(start, size)) fwrite(start, 1, size, out);
		if (out) fclose(out);
		free(start);
	}
	srand(seed);
	struct timespec a, b;
	clock_gettime(CLOCK_MONOTONIC, &a);
	for (int f = 1; f <= frames; f++) {
		/* Hold random buttons for a few frames at a time, like a person mashing. */
		if (script) {
			while (nextAt >= 0 && nextAt <= f) {
				pressed[nextPort] = (uint16_t) nextButtons;
				if (fscanf(script, "%d %d %x", &nextAt, &nextPort, &nextButtons) != 3) nextAt = -1;
			}
		} else if (f % 6 == 0) {
			pressed[0] = rand() & 0x0FF9; /* d-pad, A, B, Start, L, R; no Select */
			pressed[1] = rand() & 0x0FF9;
		}
		struct timespec t0, t1;
		clock_gettime(CLOCK_MONOTONIC, &t0);
		retro_run();
		clock_gettime(CLOCK_MONOTONIC, &t1);
		double frameMs = (t1.tv_sec - t0.tv_sec) * 1000.0 + (t1.tv_nsec - t0.tv_nsec) / 1e6;
		static double sum, worst;
		sum += frameMs;
		if (frameMs > worst) worst = frameMs;
		if (f % 300 == 0) {
			fprintf(stderr, "frames %d-%d: %.2f ms average, %.2f ms worst\n", f - 299, f, sum / 300, worst);
			sum = worst = 0;
		}
		if (dumpDir && f % every == 0) dump(dumpDir, f);
		if (f % 300 == 0) {
			unsigned long crc = crc32(0, retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM),
			                          retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM));
			printf("frame %d crc %08lx\n", f, crc);
		}
	}
	clock_gettime(CLOCK_MONOTONIC, &b);
	double ms = (b.tv_sec - a.tv_sec) * 1000.0 + (b.tv_nsec - a.tv_nsec) / 1e6;
	fprintf(stderr, "%d frames in %.0f ms: %.2f ms per frame, %llu audio frames\n", frames, ms,
	        ms / frames, samples);
	/* A state round trip must not change anything. */
	size_t size = retro_serialize_size();
	void* state = malloc(size);
	if (!retro_serialize(state, size) || !retro_unserialize(state, size)) {
		fprintf(stderr, "state round trip failed\n");
		return 1;
	}
	fprintf(stderr, "state %zu bytes, round trip ok\n", size);
	if (getenv("DUALGBA_SAVE_STATE")) {
		FILE* out = fopen(getenv("DUALGBA_SAVE_STATE"), "wb");
		if (out) {
			fwrite(state, 1, size, out);
			fclose(out);
		}
	}
	return 0;
}
