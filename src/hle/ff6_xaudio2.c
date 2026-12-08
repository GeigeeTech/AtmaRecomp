/*
 * XAudio2 2.7 for FF6's software mixer. The game submits one PCM source voice
 * and refills it from OnBufferEnd. A writer thread feeds those buffers to AAudio;
 * a second thread runs the x86 OnBufferEnd callback under the guest machine lock.
 *
 * Two threads, because the callback must wait for the machine: the game thread holds it for a
 * whole frame, and a scene change or a menu opening makes frames of 100-400 ms. A writer that also
 * ran the callback stopped feeding AAudio while it waited, so the music broke up even with
 * buffers queued. Now the writer keeps playing what is queued, and the game thread lets the
 * callback in during long frames (ff6_yield_machine, from loop back-edges and slow shims), so the
 * mixer keeps the queue filled.
 */
#include <aaudio/AAudio.h>
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "ff6_boot.h"
#include "ff6_hle.h"
#include "guest_alloc.h"

#define XA_INVALID_CALL 0x88960001u
#define XA_DEVICE_INVALIDATED 0x88960004u
#define OUT_OF_MEMORY 0x8007000Eu
#define QUEUE_SIZE 64
#define WRITE_TIMEOUT_NS 40000000L

typedef struct {
    unsigned char *pcm;
    int frames;
    uint32_t context;
    bool shaped;                /* muted or faded in (shape), once */
} audio_buffer;

typedef struct {
    pthread_mutex_t lock;
    pthread_cond_t changed;
    pthread_t worker;
    pthread_t caller;               /* runs OnBufferEnd for the buffers in `ended` */
    pthread_cond_t ended_changed;
    bool caller_started;
    unsigned ended_head, ended_count;
    uint32_t ended[QUEUE_SIZE];     /* contexts of buffers written out, waiting for OnBufferEnd */
    AAudioStream *stream;
    uint32_t object;
    uint32_t callback;
    int frame_bytes;
    bool running;
    bool engine_running;
    bool closing;
    bool failed;
    bool writing;
    bool draining;
    bool flush_device;
    int written;
    unsigned head;
    unsigned count;
    audio_buffer queue[QUEUE_SIZE];
} source_voice;

static source_voice *source;
static uint32_t engine, master, engine_callback;
static bool engine_running;

/* Silence while the launcher's autoload drives the title behind its "Loading your save" cover
 * (src/hle/ff6_sdl2.c): the player hears nothing until the save is up. Then the sound fades in
 * over FADE_FRAMES. Each buffer is shaped once, as the writer takes it, so what was queued while
 * muted stays silent and what follows fades in. */
#define FADE_FRAMES 9600                    /* 0.3 s at the game's 32 kHz */
static atomic_int g_muted;
static int g_fade = FADE_FRAMES;            /* writer thread: frames into the fade-in */

void ff6_audio_mute(int on) {
    atomic_store(&g_muted, on);
}

/* FF6_VOLUME: the launcher's Game volume, percent of the game's own mix (100 leaves it alone);
 * the in-game settings change it while playing (ff6_audio_volume), from the next buffer on. */
static atomic_int g_volume = -1;

static int volume(void) {
    int v = atomic_load(&g_volume);
    if (v < 0) {
        const char *e = getenv("FF6_VOLUME");
        int want = e && *e ? atoi(e) : 100;
        if (want < 0 || want > 100) want = 100;
        if (atomic_compare_exchange_strong(&g_volume, &v, want) && want != 100)
            ff6_log("XAudio2: game volume %d%%", want);
        v = atomic_load(&g_volume);
    }
    return v;
}

void ff6_audio_volume(int percent) {
    if (percent < 0 || percent > 100) return;
    atomic_store(&g_volume, percent);
    ff6_log("XAudio2: game volume %d%% (in-game settings)", percent);
}

/* The writer owns AAudio. Either the settings sheet or Android can pause it independently. */
enum { AUDIO_PAUSE_MENU = 1, AUDIO_PAUSE_ANDROID = 2 };
static atomic_int g_audio_pause;

static void set_pause_reason(int reason, int on) {
    if (on) atomic_fetch_or(&g_audio_pause, reason);
    else atomic_fetch_and(&g_audio_pause, ~reason);
}

void ff6_audio_pause(int on) {
    set_pause_reason(AUDIO_PAUSE_MENU, on);
}

void ff6_audio_background(int on) {
    set_pause_reason(AUDIO_PAUSE_ANDROID, on);
}

static void shape(unsigned char *pcm, int frames, int frame_bytes) {
    if (atomic_load(&g_muted)) {
        memset(pcm, 0, (size_t)frames * (size_t)frame_bytes);
        g_fade = 0;
        return;
    }
    int level = volume();
    if (level == 100 && g_fade >= FADE_FRAMES) return;
    int16_t *sample = (int16_t *)pcm;
    int channels = frame_bytes / 2;
    for (int f = 0; f < frames; f++) {
        /* gain in 1/65536: the volume, times the fade while it runs */
        int64_t gain = (int64_t)level * 65536 / 100;
        if (g_fade < FADE_FRAMES) gain = gain * g_fade++ / FADE_FRAMES;
        for (int c = 0; c < channels; c++) {
            int16_t *v = &sample[f * channels + c];
            *v = (int16_t)(*v * gain / 65536);
        }
    }
}

static void finish_buffer(source_voice *voice, uint32_t context) {
    mach_enter();
    if (source == voice && voice->callback) {
        uint32_t vtable = MEM32(voice->callback);
        uint32_t args[] = {voice->callback, context};
        hle_call_guest(MEM32(vtable + 4 * 4), 2, args);  /* OnBufferEnd */
    }
    mach_leave();
}

/* Threads blocked on the machine that the game thread should let in during a long frame: the
 * OnBufferEnd caller. */
static atomic_int g_machine_waiters;

/* The game thread, holding the machine (lifted loops every RECOMP_YIELD_EVERY back-edges, and some
 * slow shims): if the audio callback is waiting, give the machine up until it has it, then take
 * it back (after the callback). A Windows thread could be preempted anywhere, so the game expects
 * its audio callback to run in the middle of a frame. */
void ff6_yield_machine(void) {
    if (!atomic_load_explicit(&g_machine_waiters, memory_order_relaxed)) return;
    int depth = mach_release_all();
    if (!depth) return;
    struct timespec start, now;
    clock_gettime(CLOCK_MONOTONIC, &start);
    while (atomic_load(&g_machine_waiters)) {
        sched_yield();
        clock_gettime(CLOCK_MONOTONIC, &now);
        if ((now.tv_sec - start.tv_sec) * 1000000000L + (now.tv_nsec - start.tv_nsec) > 2000000L) break;
    }
    mach_reacquire(depth);
}

/* Run OnBufferEnd for every written-out buffer, oldest first. The caller holds the machine. */
static void deliver_ended(source_voice *voice) {
    for (;;) {
        pthread_mutex_lock(&voice->lock);
        if (!voice->ended_count) {
            pthread_mutex_unlock(&voice->lock);
            return;
        }
        uint32_t context = voice->ended[voice->ended_head];
        voice->ended_head = (voice->ended_head + 1) % QUEUE_SIZE;
        voice->ended_count--;
        pthread_mutex_unlock(&voice->lock);
        finish_buffer(voice, context);
    }
}

static void *call_back(void *arg) {
    source_voice *voice = arg;
    pthread_mutex_lock(&voice->lock);
    while (!voice->closing) {
        if (!voice->ended_count) {
            pthread_cond_wait(&voice->ended_changed, &voice->lock);
            continue;
        }
        pthread_mutex_unlock(&voice->lock);
        atomic_fetch_add(&g_machine_waiters, 1);
        mach_enter();
        atomic_fetch_sub(&g_machine_waiters, 1);
        deliver_ended(voice);          /* popped only while holding the machine: in order with flushes */
        mach_leave();
        pthread_mutex_lock(&voice->lock);
    }
    pthread_mutex_unlock(&voice->lock);
    mach_thread_cleanup();
    return NULL;
}

/* Underruns (AAudio's xrun count), for the log: when the music broke up and how much was queued. */
static void report_underruns(source_voice *voice) {
    static int32_t seen;
    static int logged;
    int32_t xruns = AAudioStream_getXRunCount(voice->stream);
    if (xruns <= seen) return;
    seen = xruns;
    if (logged < 20 || xruns % 50 == 0) {
        logged++;
        int queued = 0;
        for (unsigned i = 0; i < voice->count; i++) queued += voice->queue[(voice->head + i) % QUEUE_SIZE].frames;
        ff6_log("XAudio2: underrun (%d so far): %u buffers, %d ms queued, %u callbacks waiting", (int)xruns,
                voice->count, queued * 1000 / AAudioStream_getSampleRate(voice->stream), voice->ended_count);
    }
}

static void *write_audio(void *arg) {
    source_voice *voice = arg;
    bool started = false, reported_pcm = false;
    aaudio_result_t result = AAUDIO_OK;
    pthread_mutex_lock(&voice->lock);
    while (!voice->closing) {
        if (voice->draining) {
            pthread_cond_wait(&voice->changed, &voice->lock);
            continue;
        }
        int pause = atomic_load(&g_audio_pause);
        bool paused = pause != 0;
        bool active = voice->running && voice->engine_running && !paused;
        if (started && (!active || voice->flush_device)) {
            result = AAudioStream_requestPause(voice->stream);
            if (result != AAUDIO_OK) break;
            started = false;
            if (pause & AUDIO_PAUSE_ANDROID) ff6_log("XAudio2: stream paused for Android");
        }
        if (voice->flush_device) {
            voice->flush_device = false;
            aaudio_stream_state_t state = AAudioStream_getState(voice->stream);
            if (state == AAUDIO_STREAM_STATE_PAUSING)
                AAudioStream_waitForStateChange(voice->stream, state, &state, WRITE_TIMEOUT_NS);
            if (state == AAUDIO_STREAM_STATE_PAUSED) {
                result = AAudioStream_requestFlush(voice->stream);
                if (result != AAUDIO_OK) break;
            }
        }
        if (active && !started) {
            aaudio_stream_state_t state = AAudioStream_getState(voice->stream);
            if (state == AAUDIO_STREAM_STATE_PAUSING || state == AAUDIO_STREAM_STATE_FLUSHING) {
                AAudioStream_waitForStateChange(voice->stream, state, &state, WRITE_TIMEOUT_NS);
                continue;
            }
            result = AAudioStream_requestStart(voice->stream);
            if (result != AAUDIO_OK) break;
            started = true;
        }
        if (!active || !voice->count) {
            if (paused || started) {            /* Android's pause reasons can change without a buffer */
                struct timespec until;
                clock_gettime(CLOCK_REALTIME, &until);
                until.tv_nsec += 20 * 1000 * 1000;
                if (until.tv_nsec >= 1000000000L) {
                    until.tv_sec++;
                    until.tv_nsec -= 1000000000L;
                }
                pthread_cond_timedwait(&voice->changed, &voice->lock, &until);
            } else {
                pthread_cond_wait(&voice->changed, &voice->lock);
            }
            continue;
        }
        audio_buffer *buffer = &voice->queue[voice->head];
        const unsigned char *pcm = buffer->pcm + voice->written * voice->frame_bytes;
        int remaining = buffer->frames - voice->written;
        voice->writing = true;
        pthread_mutex_unlock(&voice->lock);
        if (!buffer->shaped) {                  /* the writer owns the PCM while writing */
            shape(buffer->pcm, buffer->frames, voice->frame_bytes);
            buffer->shaped = true;
        }
        result = AAudioStream_write(voice->stream, pcm, remaining, WRITE_TIMEOUT_NS);
        if (result > 0 && !reported_pcm) {
            for (int i = 0; i < result * voice->frame_bytes; i++) {
                if (pcm[i]) {
                    ff6_log("XAudio2: wrote non-silent PCM to AAudio");
                    reported_pcm = true;
                    break;
                }
            }
        }
        pthread_mutex_lock(&voice->lock);
        voice->writing = false;
        if (voice->draining) pthread_cond_broadcast(&voice->changed);
        if (result < 0) break;
        report_underruns(voice);
        voice->written += result;
        if (voice->written != buffer->frames) continue;
        voice->ended[(voice->ended_head + voice->ended_count) % QUEUE_SIZE] = buffer->context;
        voice->ended_count++;
        pthread_cond_signal(&voice->ended_changed);
        free(buffer->pcm);
        *buffer = (audio_buffer){0};
        voice->head = (voice->head + 1) % QUEUE_SIZE;
        voice->count--;
        voice->written = 0;
    }
    if (result < 0) {
        voice->failed = true;
        ff6_log("XAudio2: AAudio output failed: %s", AAudio_convertResultToText(result));
    }
    pthread_mutex_unlock(&voice->lock);
    if (result < 0) {
        mach_enter();
        if (source == voice && engine_callback) {
            uint32_t vtable = MEM32(engine_callback);
            uint32_t args[] = {engine_callback, XA_DEVICE_INVALIDATED};
            hle_call_guest(MEM32(vtable + 2 * 4), 2, args);  /* OnCriticalError */
        }
        mach_leave();
    }
    mach_thread_cleanup();
    return NULL;
}

static uint32_t open_audio(source_voice *voice, int sample_rate, int channels) {
    AAudioStreamBuilder *builder;
    aaudio_result_t result = AAudio_createStreamBuilder(&builder);
    if (result != AAUDIO_OK) {
        ff6_log("XAudio2: allocating AAudio stream builder failed: %s", AAudio_convertResultToText(result));
        return XA_DEVICE_INVALIDATED;
    }
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(builder, channels);
    AAudioStreamBuilder_setSampleRate(builder, sample_rate);
    result = AAudioStreamBuilder_openStream(builder, &voice->stream);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK) {
        ff6_log("XAudio2: opening AAudio output failed: %s", AAudio_convertResultToText(result));
        return XA_DEVICE_INVALIDATED;
    }
    if (AAudioStream_getSampleRate(voice->stream) != sample_rate ||
        AAudioStream_getChannelCount(voice->stream) != channels ||
        AAudioStream_getFormat(voice->stream) != AAUDIO_FORMAT_PCM_I16) {
        ff6_log("XAudio2: AAudio did not accept %d Hz, %d-channel PCM16", sample_rate, channels);
        return XA_DEVICE_INVALIDATED;
    }
    ff6_log("XAudio2: AAudio output opened at %d Hz, %d-channel PCM16", sample_rate, channels);
    return 0;
}

static void free_voice(source_voice *voice) {
    if (voice->stream) AAudioStream_close(voice->stream);
    for (unsigned i = 0; i < QUEUE_SIZE; i++) free(voice->queue[i].pcm);
    pthread_cond_destroy(&voice->changed);
    pthread_cond_destroy(&voice->ended_changed);
    pthread_mutex_destroy(&voice->lock);
    guest_free(GPTR(voice->object));
    free(voice);
}

static uint32_t make_object(const char *interface, const win32hle_shim *methods, unsigned count,
                            uint32_t *vtable) {
    uint32_t *obj = guest_malloc(sizeof *obj);
    if (!obj) return 0;
    if (!*vtable) {
        uint32_t *slots = guest_malloc(count * sizeof *slots);
        if (!slots) {
            guest_free(obj);
            return 0;
        }
        for (unsigned i = 0; i < count; i++) {
            if (methods[i].name) {
                const win32hle_shim shim[] = {methods[i], {0, 0}};
                win32hle_register(shim);
                slots[i] = hle_resolve(methods[i].name);
            } else {
                char name[64];
                snprintf(name, sizeof name, "%s[%u]", interface, i);
                slots[i] = hle_resolve_or_stub(strdup(name));
            }
        }
        *vtable = GVA(slots);
    }
    *obj = *vtable;
    return GVA(obj);
}

static void source_destroy(void) {
    source_voice *voice = source;
    if (voice && A32(0) == voice->object) {
        source = NULL;
        pthread_mutex_lock(&voice->lock);
        voice->closing = true;
        pthread_cond_signal(&voice->changed);
        pthread_cond_signal(&voice->ended_changed);
        pthread_mutex_unlock(&voice->lock);
        int depth = mach_release_all();
        pthread_join(voice->worker, NULL);
        if (voice->caller_started) pthread_join(voice->caller, NULL);
        mach_reacquire(depth);
        free_voice(voice);
    }
    RETV(1);
}

static uint32_t set_voice_running(bool running) {
    source_voice *voice = source;
    if (!voice || A32(0) != voice->object || A32(1) || A32(2)) return XA_INVALID_CALL;
    pthread_mutex_lock(&voice->lock);
    voice->running = running;
    bool failed = voice->failed;
    pthread_cond_signal(&voice->changed);
    pthread_mutex_unlock(&voice->lock);
    return failed ? XA_DEVICE_INVALIDATED : 0;
}

static void source_start(void) { RET(set_voice_running(true), 3); }
static void source_stop(void)  { RET(set_voice_running(false), 3); }

static void source_submit(void) {
    source_voice *voice = source;
    const uint32_t *b = GPTR(A32(1));
    if (!voice || A32(0) != voice->object || !b || A32(2)) RET(XA_INVALID_CALL, 3);
    /* FF6 submits whole, unlooped PCM buffers. The software mixer handles loops. */
    if (!b[1] || b[1] > (16u << 20) || b[1] % voice->frame_bytes || !b[2] ||
        b[0] || b[3] || b[4] || b[5] || b[6] || b[7]) {
        ff6_log("XAudio2: unsupported source buffer (flags 0x%X, %u bytes)", b[0], b[1]);
        RET(XA_INVALID_CALL, 3);
    }
    unsigned char *pcm = malloc(b[1]);
    if (!pcm) RET(OUT_OF_MEMORY, 3);
    memcpy(pcm, GPTR(b[2]), b[1]);
    pthread_mutex_lock(&voice->lock);
    uint32_t status = voice->failed ? XA_DEVICE_INVALIDATED : voice->count == QUEUE_SIZE ? XA_INVALID_CALL : 0;
    if (!status) {
        unsigned tail = (voice->head + voice->count) % QUEUE_SIZE;
        voice->queue[tail] = (audio_buffer){pcm, (int)(b[1] / voice->frame_bytes), b[8]};
        voice->count++;
        static unsigned submits, most;
        if (voice->count > most) most = voice->count;
        if (++submits == 600)
            ff6_log("XAudio2: the game submits %u-frame buffers, up to %u queued so far", b[1] / voice->frame_bytes, most);
        pthread_cond_signal(&voice->changed);
    }
    pthread_mutex_unlock(&voice->lock);
    if (status) free(pcm);
    RET(status, 3);
}

static void source_flush(void) {
    source_voice *voice = source;
    if (!voice || A32(0) != voice->object) RET(XA_INVALID_CALL, 1);
    uint32_t contexts[QUEUE_SIZE];
    unsigned removed = 0;
    pthread_mutex_lock(&voice->lock);
    voice->draining = true;
    /* The writer owns the PCM until the bounded AAudio write returns. It signals
     * here before trying to acquire the machine lock for any guest callback. */
    while (voice->writing) pthread_cond_wait(&voice->changed, &voice->lock);
    unsigned keep = voice->running && voice->written ? 1u : 0u;
    for (unsigned i = keep; i < voice->count; i++) {
        audio_buffer *buffer = &voice->queue[(voice->head + i) % QUEUE_SIZE];
        contexts[removed++] = buffer->context;
        free(buffer->pcm);
        *buffer = (audio_buffer){0};
    }
    voice->count = keep;
    if (!keep) voice->written = 0;
    if (!voice->running) voice->flush_device = true;
    voice->draining = false;
    pthread_cond_broadcast(&voice->changed);
    pthread_mutex_unlock(&voice->lock);
    deliver_ended(voice);               /* the buffers already played come first */
    for (unsigned i = 0; i < removed; i++) finish_buffer(voice, contexts[i]);
    RET(0, 1);
}

static const win32hle_shim source_methods[29] = {
    [18] = {"IXAudio2SourceVoice!DestroyVoice", source_destroy},
    [19] = {"IXAudio2SourceVoice!Start", source_start},
    [20] = {"IXAudio2SourceVoice!Stop", source_stop},
    [21] = {"IXAudio2SourceVoice!SubmitSourceBuffer", source_submit},
    [22] = {"IXAudio2SourceVoice!FlushSourceBuffers", source_flush},
};

static void create_source(void) {
    uint32_t *out = GPTR(A32(1));
    uint32_t format = A32(2);
    if (!out) RET(XA_INVALID_CALL, 8);
    *out = 0;
    if (source || !master || !format || A32(6) || A32(7)) RET(XA_INVALID_CALL, 8);
    const uint8_t pcm_guid[] = {1, 0, 0, 0, 0, 0, 0x10, 0, 0x80, 0, 0, 0xaa, 0, 0x38, 0x9b, 0x71};
    unsigned tag = MEM16(format);
    unsigned channels = MEM16(format + 2);
    unsigned rate = MEM32(format + 4);
    bool pcm16 = tag == 1 || (tag == 0xfffe && MEM16(format + 16) >= 22 &&
                              !memcmp(GPTR(format + 24), pcm_guid, sizeof pcm_guid));
    if (!pcm16 || channels < 1 || channels > 2 || rate < 8000 || rate > 192000 ||
        MEM16(format + 14) != 16 || MEM16(format + 12) != channels * 2) {
        ff6_log("XAudio2: unsupported source format 0x%X (%u Hz, %u channels)", tag, rate, channels);
        RET(XA_INVALID_CALL, 8);
    }
    static uint32_t vtable;
    source_voice *voice = calloc(1, sizeof *voice);
    if (!voice) RET(OUT_OF_MEMORY, 8);
    voice->object = make_object("IXAudio2SourceVoice", source_methods, 29, &vtable);
    if (!voice->object) {
        free(voice);
        RET(OUT_OF_MEMORY, 8);
    }
    pthread_mutex_init(&voice->lock, NULL);
    pthread_cond_init(&voice->changed, NULL);
    pthread_cond_init(&voice->ended_changed, NULL);
    voice->frame_bytes = channels * 2;
    voice->callback = A32(5);
    voice->engine_running = engine_running;
    uint32_t status = open_audio(voice, (int)rate, (int)channels);
    if (!status && pthread_create(&voice->caller, NULL, call_back, voice)) {
        ff6_log("XAudio2: could not start the callback thread");
        status = OUT_OF_MEMORY;
    }
    if (!status) voice->caller_started = true;
    if (!status && pthread_create(&voice->worker, NULL, write_audio, voice)) {
        ff6_log("XAudio2: could not start the AAudio writer");
        status = OUT_OF_MEMORY;
    }
    if (status) {
        if (voice->caller_started) {
            pthread_mutex_lock(&voice->lock);
            voice->closing = true;
            pthread_cond_signal(&voice->ended_changed);
            pthread_mutex_unlock(&voice->lock);
            pthread_join(voice->caller, NULL);
        }
        free_voice(voice);
        RET(status, 8);
    }
    source = voice;
    *out = voice->object;
    RET(0, 8);
}

static void master_destroy(void) {
    if (master && A32(0) == master) {
        guest_free(GPTR(master));
        master = 0;
    }
    RETV(1);
}

static void create_master(void) {
    static const win32hle_shim methods[19] = {
        [18] = {"IXAudio2MasteringVoice!DestroyVoice", master_destroy},
    };
    static uint32_t vtable;
    uint32_t *out = GPTR(A32(1));
    if (!out) RET(XA_INVALID_CALL, 7);
    *out = 0;
    if (master || A32(5) || A32(6)) RET(XA_INVALID_CALL, 7);
    master = make_object("IXAudio2MasteringVoice", methods, 19, &vtable);
    *out = master;
    RET(master ? 0 : OUT_OF_MEMORY, 7);
}

static void engine_release(void) {
    if (engine && A32(0) == engine && !source && !master) {
        guest_free(GPTR(engine));
        engine = 0;
        engine_callback = 0;
        RET(0, 1);
    }
    RET(1, 1);
}

static void device_count(void) {
    if (!A32(1)) RET(XA_INVALID_CALL, 2);
    MEM32(A32(1)) = 1;  /* Android's current default output */
    RET(0, 2);
}

static void set_engine_running(bool running) {
    engine_running = running;
    if (source) {
        pthread_mutex_lock(&source->lock);
        source->engine_running = running;
        pthread_cond_signal(&source->changed);
        pthread_mutex_unlock(&source->lock);
    }
}

static void engine_init(void)  { set_engine_running(true); RET(0, 3); }
static void engine_start(void) { set_engine_running(true); RET(0, 1); }
static void engine_stop(void)  { set_engine_running(false); RETV(1); }
/* FF6's processing-pass callbacks are empty. Its PCM refill is a voice callback. */
static void engine_register(void) {
    if (!A32(1) || (engine_callback && engine_callback != A32(1))) RET(XA_INVALID_CALL, 2);
    engine_callback = A32(1);
    RET(0, 2);
}
static void engine_unregister(void) {
    if (engine_callback == A32(1)) engine_callback = 0;
    RETV(2);
}

uint32_t ff6_xaudio2_create(uint32_t *out) {
    static const win32hle_shim methods[16] = {
        [2] = {"IXAudio2!Release", engine_release},
        [3] = {"IXAudio2!GetDeviceCount", device_count},
        [5] = {"IXAudio2!Initialize", engine_init},
        [6] = {"IXAudio2!RegisterForCallbacks", engine_register},
        [7] = {"IXAudio2!UnregisterForCallbacks", engine_unregister},
        [8] = {"IXAudio2!CreateSourceVoice", create_source},
        [10] = {"IXAudio2!CreateMasteringVoice", create_master},
        [11] = {"IXAudio2!StartEngine", engine_start},
        [12] = {"IXAudio2!StopEngine", engine_stop},
    };
    static uint32_t vtable;
    if (engine) return XA_INVALID_CALL;
    engine = make_object("IXAudio2", methods, 16, &vtable);
    *out = engine;
    return engine ? 0 : OUT_OF_MEMORY;
}
