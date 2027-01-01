/* SDL's sound output for the ports: AAudio, without SDL's Java side. SDL's own thread fills the
 * buffer and waits here while the game is paused. */
#include "SDL_internal.h"

#include <pthread.h>

#include "SDL_audio.h"
#include "SDL_timer.h"
#include "audio/SDL_audio_c.h"
#include "audio/SDL_sysaudio.h"

#include "port.h"

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t changed = PTHREAD_COND_INITIALIZER;
static bool paused, ending; /* guarded by lock */

void port_audio_pause(bool value) {
    pthread_mutex_lock(&lock);
    paused = value;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
}

void port_audio_end(void) {
    pthread_mutex_lock(&lock);
    ending = true;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
}

static SDL_atomic_t quiet;
void port_audio_quiet(bool value) { SDL_AtomicSet(&quiet, value); }

#ifndef EMUGO_OFFSCREEN
#include <aaudio/AAudio.h>

#define _THIS SDL_AudioDevice *this

struct SDL_PrivateAudioData {
    AAudioStream *stream;
    Uint8 *buffer;
    int frame_size;
    bool silent; /* for good */
};

/* Asks for exactly what SDL agreed on with the game; Android converts where needed. */
static aaudio_result_t open_stream(_THIS) {
    AAudioStreamBuilder *builder;
    aaudio_result_t result = AAudio_createStreamBuilder(&builder);
    if (result != AAUDIO_OK) return result;
    AAudioStreamBuilder_setSampleRate(builder, this->spec.freq);
    AAudioStreamBuilder_setChannelCount(builder, this->spec.channels);
    AAudioStreamBuilder_setFormat(builder, this->spec.format == AUDIO_S16SYS ? AAUDIO_FORMAT_PCM_I16
                                                                            : AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setBufferCapacityInFrames(builder, this->spec.samples * 4);
    AAudioStream *stream = NULL;
    result = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK) return result;
    AAudioStream_setBufferSizeInFrames(stream, this->spec.samples * 2);
    result = AAudioStream_requestStart(stream);
    if (result != AAUDIO_OK) {
        AAudioStream_close(stream);
        return result;
    }
    this->hidden->stream = stream;
    return AAUDIO_OK;
}

static void close_stream(_THIS) {
    if (!this->hidden->stream) return;
    AAudioStream_requestStop(this->hidden->stream);
    AAudioStream_close(this->hidden->stream);
    this->hidden->stream = NULL;
}

static int open_device(_THIS, const char *name) {
    this->hidden = SDL_calloc(1, sizeof(*this->hidden));
    if (!this->hidden) return SDL_OutOfMemory();
    if (this->spec.format != AUDIO_S16SYS) this->spec.format = AUDIO_F32SYS;
    if (this->spec.channels > 2) this->spec.channels = 2;
    aaudio_result_t result = open_stream(this);
    if (result != AAUDIO_OK) return SDL_SetError("AAudio: %s", AAudio_convertResultToText(result));
    SDL_CalculateAudioSpec(&this->spec);
    this->hidden->frame_size = this->spec.channels * SDL_AUDIO_BITSIZE(this->spec.format) / 8;
    this->hidden->buffer = SDL_calloc(1, this->spec.size);
    return this->hidden->buffer ? 0 : SDL_OutOfMemory();
}

static void close_device(_THIS) {
    close_stream(this);
    SDL_free(this->hidden->buffer);
    SDL_free(this->hidden);
}

static Uint8 *device_buffer(_THIS) { return this->hidden->buffer; }

/* Before the game is asked for the next piece. */
static void wait_device(_THIS) {
    pthread_mutex_lock(&lock);
    if ((paused || ending) && !this->hidden->silent) {
        if (this->hidden->stream) AAudioStream_requestPause(this->hidden->stream);
        while (paused && !ending) pthread_cond_wait(&changed, &lock);
        /* What is left in the stream stays there when the game ends. */
        if (ending) this->hidden->silent = true;
        else if (this->hidden->stream) AAudioStream_requestStart(this->hidden->stream);
    }
    pthread_mutex_unlock(&lock);
}

static void play_device(_THIS) {
    int frames = this->spec.samples, done = 0;
    if (SDL_AtomicGet(&quiet)) SDL_memset(this->hidden->buffer, 0, this->spec.size);
    if (this->hidden->silent) {
        SDL_Delay(frames * 1000 / this->spec.freq); /* the game may still wait for its sound */
        return;
    }
    while (done < frames && !SDL_AtomicGet(&this->shutdown)) {
        /* The stream ends when headphones come or go: open it anew on the output there is now. */
        aaudio_result_t n = !this->hidden->stream ? AAUDIO_ERROR_DISCONNECTED
            : AAudioStream_write(this->hidden->stream, this->hidden->buffer + done * this->hidden->frame_size,
                                 frames - done, 200 * 1000000LL);
        if (n > 0) {
            done += n;
        } else {
            if (n < 0) {
                close_stream(this);
                if (open_stream(this) != AAUDIO_OK) SDL_Delay(100);
            }
            /* Without an output the sound goes on unheard, as games wait for it. */
            if (!this->hidden->stream || n == 0) return;
        }
    }
}

static SDL_bool init_audio(SDL_AudioDriverImpl *impl) {
    impl->OpenDevice = open_device;
    impl->CloseDevice = close_device;
    impl->GetDeviceBuf = device_buffer;
    impl->WaitDevice = wait_device;
    impl->PlayDevice = play_device;
    impl->OnlyHasDefaultOutputDevice = SDL_TRUE;
    return SDL_TRUE;
}

/* SDL_audio.c looks for it under this name. */
AudioBootStrap aaudio_bootstrap = {"emugo", "EmuGo! port sound", init_audio, SDL_FALSE};
#endif
