// Butterscotch's video playback with Android's own decoders. The game has two short films: one with
// sound (chapter 3) and one that loops without (chapter 5).
#include "video.h"

#include "gettime.h"
#include "log.h"
#include "utils.h"

#include <fcntl.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define SOFTWARE_AVC "c2.android.avc.decoder"
#define PLANAR 19 // COLOR_FormatYUV420Planar; the others that decoders use have U and V in turns
#define WAIT_US 10000

typedef struct {
    int file;
    AMediaExtractor* extractor;
    AMediaCodec* codec;
    bool inputDone;
} Track;

typedef struct {
    Track track;
    uint8_t* pixels;
    int32_t width, height;
    int32_t stride, sliceHeight, color, left, top;
    double length, frameLength;
    ssize_t waiting; // a decoded picture whose time has not come, or -1
    size_t waitingOffset;
    double waitingTime;
    double shownTime;
    double soundTime;    // negative: no sound that leads
    uint64_t startNanos; // 0: starts with the next update
    bool hasPicture, finished, paused, loop;
} AndroidVideo;

// ===[ Files and decoders ]===

static void closeTrack(Track* track) {
    if (track->codec != nullptr) {
        AMediaCodec_stop(track->codec);
        AMediaCodec_delete(track->codec);
    }
    if (track->extractor != nullptr) AMediaExtractor_delete(track->extractor);
    if (track->file >= 0) close(track->file);
    memset(track, 0, sizeof(*track));
    track->file = -1;
}

/** Opens the first track whose type starts with kind. The caller deletes *format. */
static bool openTrack(Track* track, const char* path, const char* kind, AMediaFormat** format) {
    memset(track, 0, sizeof(*track));
    *format = nullptr;
    track->file = open(path, O_RDONLY | O_CLOEXEC);
    struct stat info;
    if (track->file < 0 || fstat(track->file, &info) != 0) goto failed;
    track->extractor = AMediaExtractor_new();
    if (track->extractor == nullptr
        || AMediaExtractor_setDataSourceFd(track->extractor, track->file, 0, info.st_size) != AMEDIA_OK)
        goto failed;
    size_t count = AMediaExtractor_getTrackCount(track->extractor);
    for (size_t i = 0; i < count; i++) {
        AMediaFormat* found = AMediaExtractor_getTrackFormat(track->extractor, i);
        const char* type = nullptr;
        if (AMediaFormat_getString(found, AMEDIAFORMAT_KEY_MIME, &type) && strncmp(type, kind, strlen(kind)) == 0) {
            // Android's own decoder first: its pictures look the same on every device, and these are small.
            if (strcmp(type, "video/avc") == 0) track->codec = AMediaCodec_createCodecByName(SOFTWARE_AVC);
            if (track->codec == nullptr) track->codec = AMediaCodec_createDecoderByType(type);
            if (track->codec == nullptr) {
                AMediaFormat_delete(found);
                goto failed;
            }
            if (AMediaExtractor_selectTrack(track->extractor, i) != AMEDIA_OK
                || AMediaCodec_configure(track->codec, found, nullptr, nullptr, 0) != AMEDIA_OK
                || AMediaCodec_start(track->codec) != AMEDIA_OK) {
                AMediaFormat_delete(found);
                goto failed;
            }
            *format = found;
            return true;
        }
        AMediaFormat_delete(found);
    }
failed:
    closeTrack(track);
    return false;
}

/** Hands the decoder as much of the file as it takes right now. */
static void feed(Track* track) {
    while (!track->inputDone) {
        ssize_t index = AMediaCodec_dequeueInputBuffer(track->codec, 0);
        if (index < 0) return;
        size_t capacity = 0;
        uint8_t* buffer = AMediaCodec_getInputBuffer(track->codec, (size_t) index, &capacity);
        ssize_t size = buffer == nullptr ? -1 : AMediaExtractor_readSampleData(track->extractor, buffer, capacity);
        if (size < 0) {
            track->inputDone = true;
            AMediaCodec_queueInputBuffer(track->codec, (size_t) index, 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
        } else {
            int64_t time = AMediaExtractor_getSampleTime(track->extractor);
            AMediaCodec_queueInputBuffer(track->codec, (size_t) index, 0, (size_t) size, time < 0 ? 0 : (uint64_t) time, 0);
            AMediaExtractor_advance(track->extractor);
        }
    }
}

// ===[ Pictures ]===

static void readFormat(AndroidVideo* v) {
    AMediaFormat* format = AMediaCodec_getOutputFormat(v->track.codec);
    if (format == nullptr) return;
    int32_t value, right, bottom;
    v->stride = AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_STRIDE, &value) && value >= v->width ? value : v->width;
    v->sliceHeight = AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_SLICE_HEIGHT, &value) && value >= v->height ? value : v->height;
    v->color = AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_COLOR_FORMAT, &value) ? value : PLANAR;
    if (!AMediaFormat_getRect(format, "crop", &v->left, &v->top, &right, &bottom)) v->left = v->top = 0;
    AMediaFormat_delete(format);
}

static inline uint8_t clamp8(int32_t value) {
    return value < 0 ? 0 : value > 255 ? 255 : (uint8_t) value;
}

/** YUV as in television, BT.709 for the high-resolution film and BT.601 for the other, to RGBA. */
static bool convert(AndroidVideo* v, const uint8_t* yuv, size_t size) {
    const int32_t left = v->left & ~1, top = v->top & ~1;
    const bool planar = v->color == PLANAR;
    const size_t chromaStart = (size_t) v->stride * v->sliceHeight;
    const int32_t chromaStride = planar ? (v->stride + 1) / 2 : v->stride;
    const int32_t chromaHeight = (v->sliceHeight + 1) / 2;
    const size_t vStart = planar ? chromaStart + (size_t) chromaStride * chromaHeight : chromaStart + 1;
    const int32_t step = planar ? 1 : 2;
    const int32_t lastRow = (top + v->height - 1) / 2, lastColumn = (left + v->width - 1) / 2;
    if (top + v->height > v->sliceHeight || left + v->width > v->stride
        || vStart + (size_t) lastRow * chromaStride + (size_t) lastColumn * step >= size)
        return false;
    const bool hd = v->height >= 720;
    const int32_t rv = hd ? 459 : 409, gu = hd ? 55 : 100, gv = hd ? 136 : 208, bu = hd ? 541 : 516;
    uint8_t* out = v->pixels;
    for (int32_t y = 0; y < v->height; y++) {
        const uint8_t* luma = yuv + (size_t) (top + y) * v->stride + left;
        const size_t row = (size_t) ((top + y) / 2) * chromaStride + (size_t) (left / 2) * step;
        const uint8_t *cb = yuv + chromaStart + row, *cr = yuv + vStart + row;
        for (int32_t x = 0; x < v->width; x++, out += 4) {
            const int32_t l = 298 * (luma[x] - 16) + 128, c = x / 2 * step;
            const int32_t u = cb[c] - 128, w = cr[c] - 128;
            out[0] = clamp8((l + rv * w) >> 8);
            out[1] = clamp8((l - gu * u - gv * w) >> 8);
            out[2] = clamp8((l + bu * u) >> 8);
            out[3] = 255;
        }
    }
    return true;
}

/** Waits for the next decoded picture; false at the end of the film or if the decoder is stuck. */
static bool nextPicture(AndroidVideo* v) {
    for (int tries = 0; v->waiting < 0 && tries < 100; tries++) {
        feed(&v->track);
        AMediaCodecBufferInfo info;
        ssize_t index = AMediaCodec_dequeueOutputBuffer(v->track.codec, &info, WAIT_US);
        if (index == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            readFormat(v);
        } else if (index >= 0) {
            bool end = (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0;
            if (info.size > 0) {
                v->waiting = index;
                v->waitingOffset = (size_t) info.offset;
                v->waitingTime = info.presentationTimeUs / 1e6;
                return true; // the end comes again by itself or as an empty buffer
            }
            AMediaCodec_releaseOutputBuffer(v->track.codec, (size_t) index, false);
            if (end) return false;
        } else if (index != AMEDIACODEC_INFO_TRY_AGAIN_LATER && index != AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
            return false;
        }
    }
    return v->waiting >= 0;
}

static bool takePicture(AndroidVideo* v, bool show) {
    size_t size = 0;
    uint8_t* buffer = show ? AMediaCodec_getOutputBuffer(v->track.codec, (size_t) v->waiting, &size) : nullptr;
    if (v->stride == 0) readFormat(v);
    bool shown = buffer != nullptr && size > v->waitingOffset
        && convert(v, buffer + v->waitingOffset, size - v->waitingOffset);
    AMediaCodec_releaseOutputBuffer(v->track.codec, (size_t) v->waiting, false);
    v->waiting = -1;
    v->shownTime = v->waitingTime;
    if (shown) v->hasPicture = true;
    return shown;
}

static bool rewindVideo(AndroidVideo* v) {
    if (AMediaCodec_flush(v->track.codec) != AMEDIA_OK
        || AMediaExtractor_seekTo(v->track.extractor, 0, AMEDIAEXTRACTOR_SEEK_CLOSEST_SYNC) != AMEDIA_OK)
        return false;
    v->track.inputDone = false;
    v->waiting = -1;
    v->shownTime = 0;
    v->startNanos = 0;
    return true;
}

// ===[ Butterscotch's side ]===

static AndroidVideo* video(VideoDecoder* decoder) {
    return (AndroidVideo*) decoder->impl;
}

static bool androidInit(void) {
    return true;
}

static void androidQuit(MAYBE_UNUSED VideoDecoder* decoder) {}

static void androidClose(VideoDecoder* decoder) {
    AndroidVideo* v = video(decoder);
    closeTrack(&v->track);
    free(v->pixels);
    memset(v, 0, sizeof(*v));
    v->track.file = -1;
    v->waiting = -1;
    v->soundTime = -1;
}

static bool androidOpen(VideoDecoder* decoder, const char* path) {
    AndroidVideo* v = video(decoder);
    androidClose(decoder);
    AMediaFormat* format;
    if (!openTrack(&v->track, path, "video/", &format)) return false;
    int64_t length;
    int32_t rate;
    if (!AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_WIDTH, &v->width)
        || !AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_HEIGHT, &v->height))
        v->width = v->height = 0;
    v->length = AMediaFormat_getInt64(format, AMEDIAFORMAT_KEY_DURATION, &length) ? length / 1e6 : 0;
    v->frameLength = 1.0 / (AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_FRAME_RATE, &rate) && rate > 0 ? rate : 30);
    AMediaFormat_delete(format);
    if (v->width <= 0 || v->height <= 0 || v->width > 4096 || v->height > 4096) {
        androidClose(decoder);
        return false;
    }
    v->pixels = (uint8_t*) safeCalloc((size_t) v->width * v->height, 4);
    return true;
}

/** Butterscotch plays the sound of a film from a WAV file, like any other sound. */
static bool androidExtractAudio(MAYBE_UNUSED VideoDecoder* decoder, Runner* runner, const char* path) {
    Track track;
    AMediaFormat* format;
    if (!openTrack(&track, path, "audio/", &format)) return false;
    int32_t rate = 0, channels = 0;
    AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate);
    AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &channels);
    AMediaFormat_delete(format);
    char* wavPath = runner->fileSystem->vtable->resolvePath(runner->fileSystem, "butterscotch_video_extract.wav");
    FILE* wav = fopen(wavPath, "wb");
    free(wavPath);
    uint8_t header[44] = {0};
    uint32_t written = 0;
    bool ok = wav != nullptr && fwrite(header, sizeof(header), 1, wav) == 1;
    for (int idle = 0; ok && idle < 100;) {
        feed(&track);
        AMediaCodecBufferInfo info;
        ssize_t index = AMediaCodec_dequeueOutputBuffer(track.codec, &info, WAIT_US);
        if (index == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            AMediaFormat* output = AMediaCodec_getOutputFormat(track.codec);
            AMediaFormat_getInt32(output, AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate);
            AMediaFormat_getInt32(output, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &channels);
            AMediaFormat_delete(output);
        } else if (index >= 0) {
            size_t size;
            uint8_t* buffer = AMediaCodec_getOutputBuffer(track.codec, (size_t) index, &size);
            if (buffer != nullptr && info.size > 0) {
                ok = fwrite(buffer + info.offset, (size_t) info.size, 1, wav) == 1;
                written += (uint32_t) info.size;
            }
            AMediaCodec_releaseOutputBuffer(track.codec, (size_t) index, false);
            if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) break;
            idle = 0;
        } else {
            idle++;
        }
    }
    closeTrack(&track);
    if (wav == nullptr) return false;
    ok = ok && written > 0 && rate > 0 && channels > 0;
    if (ok) {
        const uint32_t riff = 36 + written, chunk = 16, bytes = (uint32_t) (rate * channels * 2);
        const uint16_t pcm = 1, count = (uint16_t) channels, frame = (uint16_t) (channels * 2), bits = 16;
        memcpy(header, "RIFF", 4);
        memcpy(header + 4, &riff, 4);
        memcpy(header + 8, "WAVEfmt ", 8);
        memcpy(header + 16, &chunk, 4);
        memcpy(header + 20, &pcm, 2);
        memcpy(header + 22, &count, 2);
        memcpy(header + 24, &rate, 4);
        memcpy(header + 28, &bytes, 4);
        memcpy(header + 32, &frame, 2);
        memcpy(header + 34, &bits, 2);
        memcpy(header + 36, "data", 4);
        memcpy(header + 40, &written, 4);
        ok = fseek(wav, 0, SEEK_SET) == 0 && fwrite(header, sizeof(header), 1, wav) == 1;
    }
    return fclose(wav) == 0 && ok;
}

static bool androidIsRunning(VideoDecoder* decoder) {
    return video(decoder)->track.codec != nullptr && !video(decoder)->finished;
}

static bool androidIsPaused(VideoDecoder* decoder) {
    return video(decoder)->paused;
}

static void androidPause(VideoDecoder* decoder) {
    video(decoder)->paused = true;
}

static void androidResume(VideoDecoder* decoder) {
    video(decoder)->paused = false;
    video(decoder)->startNanos = 0;
}

static void androidSetLoop(VideoDecoder* decoder, bool loop) {
    video(decoder)->loop = loop;
}

static void androidSetMasterClock(VideoDecoder* decoder, double seconds) {
    video(decoder)->soundTime = seconds;
}

static int32_t androidUpdate(VideoDecoder* decoder) {
    AndroidVideo* v = video(decoder);
    if (v->track.codec == nullptr || v->finished) return VIDEO_FRAME_NONE;
    if (v->paused) return VIDEO_FRAME_HELD;
    const uint64_t now = nowNanos();
    if (v->startNanos == 0) v->startNanos = now - (uint64_t) (v->shownTime * 1e9);
    double time = v->soundTime >= 0 ? v->soundTime : (now - v->startNanos) / 1e9;
    // Without sound, a long pause such as EmuGo!'s menu does not skip a part of the film.
    if (v->soundTime < 0 && time > v->shownTime + 0.5) {
        v->startNanos = now - (uint64_t) ((v->shownTime + v->frameLength) * 1e9);
        time = v->shownTime + v->frameLength;
    }
    bool shown = false;
    while (true) {
        if (!nextPicture(v)) {
            if (v->loop && v->hasPicture && rewindVideo(v) && nextPicture(v)) {
                takePicture(v, true);
                return VIDEO_FRAME_LOOPED;
            }
            v->finished = true;
            break;
        }
        if (v->hasPicture && v->waitingTime > time) break;
        // Skips a picture whose successor is due as well.
        shown = takePicture(v, !v->hasPicture || v->waitingTime + v->frameLength > time) || shown;
        if (!v->hasPicture) {
            logError("The video has pictures in an unknown format (%d)\n", v->color);
            v->finished = true;
            break;
        }
    }
    return shown ? VIDEO_FRAME_READY : VIDEO_FRAME_HELD;
}

static void androidDraw(VideoDecoder* decoder, Runner* runner, int32_t surface) {
    AndroidVideo* v = video(decoder);
    if (v->pixels == nullptr || runner->renderer->vtable->surfaceUploadPixels == nullptr) return;
    runner->renderer->vtable->surfaceUploadPixels(runner->renderer, surface, v->width, v->height, v->pixels);
}

static double androidDuration(VideoDecoder* decoder) {
    return video(decoder)->length;
}

static double androidPosition(VideoDecoder* decoder) {
    return video(decoder)->shownTime;
}

static int32_t androidWidth(VideoDecoder* decoder) {
    return video(decoder)->width;
}

static int32_t androidHeight(VideoDecoder* decoder) {
    return video(decoder)->height;
}

static VideoDecoderVtable androidVideo = {
    .init = androidInit,
    .quit = androidQuit,
    .open = androidOpen,
    .close = androidClose,
    .extractAudio = androidExtractAudio,
    .isRunning = androidIsRunning,
    .isPaused = androidIsPaused,
    .pause = androidPause,
    .resume = androidResume,
    .setLoop = androidSetLoop,
    .setMasterClock = androidSetMasterClock,
    .update = androidUpdate,
    .draw = androidDraw,
    .duration = androidDuration,
    .position = androidPosition,
    .width = androidWidth,
    .height = androidHeight,
};

VideoDecoder* VideoDecoder_createBackend(void) {
    VideoDecoder* decoder = (VideoDecoder*) safeCalloc(1, sizeof(VideoDecoder));
    AndroidVideo* v = (AndroidVideo*) safeCalloc(1, sizeof(AndroidVideo));
    v->track.file = -1;
    v->waiting = -1;
    v->soundTime = -1;
    decoder->vtable = &androidVideo;
    decoder->impl = v;
    return decoder;
}
