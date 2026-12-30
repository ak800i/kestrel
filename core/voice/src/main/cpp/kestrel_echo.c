#include "kestrel_echo.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#include "arch.h"
#include "kiss_fftr.h"
#include "os_support.h"
#include "speex/speex_echo.h"
#include "speex/speex_preprocess.h"

#define RATE 16000
#define FRAME KESTREL_ECHO_FRAME

// The filter covers 300 ms: the room's echo after the direct sound.
#define TAIL 4800

// What the filter cannot predict, such as the loudspeaker's distortion, is lowered by at most 20 dB, and by at most 10 dB
// while a voice speaks, and noise that is not an echo by 1 dB. Without this a voice that the phone plays stays loud enough
// for the speech detector to join it to the owner's words, and with more of it the keyword spotter hears fewer names.
#define ECHO_SUPPRESS (-20)
#define ECHO_SUPPRESS_ACTIVE (-10)
#define NOISE_SUPPRESS (-1)

// The aligner compares the last second of the recording with the played sound up to a second before it, twice a second.
#define WINDOW 16384
#define FFT (2 * WINDOW)
#define BINS (FFT / 2 + 1)
#define HOP 8000

// The rings hold what the aligner and the resampler look back at.
#define RING 65536
#define MASK (RING - 1)

// Where the aligner puts the direct sound in the filter, in samples: a little after its start, for what comes before it.
#define PLACE 48.0

// The resampler: a sinc of TAPS samples in PHASES positions between two samples.
#define TAPS 32
#define PHASES 256

struct KestrelEcho {
    SpeexEchoState *filter;
    SpeexPreprocessState *rest;
    kiss_fftr_cfg forward, inverse;
    float played[RING], heard[RING];
    long long count;

    // How many samples before the newest one the filter's played sound is read, and by how much that grows each sample.
    double lag, slope;
    float sinc[PHASES + 1][TAPS];

    // The smoothed cross spectrum of the played sound, read at `lag`, and the recording.
    kiss_fft_cpx cross[BINS], a[BINS], b[BINS];
    float time[FFT], pair[FFT];
    int weight, aligned, strays;
    double step, stray;
    int since;

    float before, after;
};

KestrelEcho *kestrel_echo_create(void) {
    KestrelEcho *echo = calloc(1, sizeof(KestrelEcho));
    if (!echo) return NULL;
    int rate = RATE, on = 1, noise = NOISE_SUPPRESS, suppress = ECHO_SUPPRESS, active = ECHO_SUPPRESS_ACTIVE;
    echo->filter = speex_echo_state_init(FRAME, TAIL);
    echo->rest = speex_preprocess_state_init(FRAME, RATE);
    echo->forward = kiss_fftr_alloc(FFT, 0, NULL, NULL);
    echo->inverse = kiss_fftr_alloc(FFT, 1, NULL, NULL);
    if (!echo->filter || !echo->rest || !echo->forward || !echo->inverse) {
        kestrel_echo_destroy(echo);
        return NULL;
    }
    speex_echo_ctl(echo->filter, SPEEX_ECHO_SET_SAMPLING_RATE, &rate);
    speex_preprocess_ctl(echo->rest, SPEEX_PREPROCESS_SET_DENOISE, &on);
    speex_preprocess_ctl(echo->rest, SPEEX_PREPROCESS_SET_NOISE_SUPPRESS, &noise);
    speex_preprocess_ctl(echo->rest, SPEEX_PREPROCESS_SET_ECHO_SUPPRESS, &suppress);
    speex_preprocess_ctl(echo->rest, SPEEX_PREPROCESS_SET_ECHO_SUPPRESS_ACTIVE, &active);
    speex_preprocess_ctl(echo->rest, SPEEX_PREPROCESS_SET_ECHO_STATE, echo->filter);
    for (int p = 0; p <= PHASES; ++p) {
        for (int t = 0; t < TAPS; ++t) {
            double x = t - (TAPS / 2 - 1) - (double) p / PHASES;
            double window = 0.5 + 0.5 * cos(M_PI * x / (TAPS / 2));
            echo->sinc[p][t] = (float) (fabs(x) < 1e-9 ? 1.0 : fabs(x) >= TAPS / 2 ? 0.0 : sin(M_PI * x) / (M_PI * x) * window);
        }
    }
    echo->lag = TAPS;
    return echo;
}

void kestrel_echo_destroy(KestrelEcho *echo) {
    if (!echo) return;
    if (echo->rest) speex_preprocess_state_destroy(echo->rest);
    if (echo->filter) speex_echo_state_destroy(echo->filter);
    kiss_fftr_free(echo->forward);
    kiss_fftr_free(echo->inverse);
    free(echo);
}

// The played sound at `at`, a place between two samples of the ring.
static float played_at(const KestrelEcho *echo, double at) {
    long long whole = (long long) floor(at);
    if (whole < TAPS) return 0;
    const float *taps = echo->sinc[(int) lrint((at - (double) whole) * PHASES)];
    float sum = 0;
    for (int t = 0; t < TAPS; ++t) sum += taps[t] * echo->played[(whole + t - (TAPS / 2 - 1)) & MASK];
    return sum;
}

static void forget(KestrelEcho *echo) {
    memset(echo->cross, 0, sizeof echo->cross);
    echo->weight = 0;
    echo->strays = 0;
}

// Finds how much later than PLACE the played sound comes in the recording, or returns 0 when it is not clear.
static int find(KestrelEcho *echo, double *late) {
    long long end = echo->count;
    float loud = 0;
    memset(echo->time, 0, sizeof echo->time);
    for (int i = 0; i < WINDOW; ++i) echo->time[WINDOW + i] = echo->heard[(end - WINDOW + i) & MASK];
    // As the filter gets it, with the drift taken out, so that the window has one place and not a blur of them.
    for (int i = 0; i < FFT; ++i) {
        double at = (double) (end - FFT + i) - (echo->lag - echo->slope * (FFT - i));
        echo->pair[i] = (double) end - at > RING - TAPS ? 0 : played_at(echo, at);
        loud += echo->pair[i] * echo->pair[i];
    }
    // Below -70 dBFS nothing plays.
    if (loud / FFT < 1e-7f) return 0;
    kiss_fftr(echo->forward, echo->pair, echo->a);
    kiss_fftr(echo->forward, echo->time, echo->b);
    // The windows before were read before the aligner's last step, so their spectrum turns with it.
    double turn = 2 * M_PI * echo->step / FFT;
    echo->step = 0;
    for (int k = 0; k < BINS; ++k) {
        float c = (float) cos(turn * k), s = (float) sin(turn * k);
        float old_re = echo->cross[k].r * c - echo->cross[k].i * s;
        float old_im = echo->cross[k].r * s + echo->cross[k].i * c;
        float re = echo->b[k].r * echo->a[k].r + echo->b[k].i * echo->a[k].i;
        float im = echo->b[k].i * echo->a[k].r - echo->b[k].r * echo->a[k].i;
        echo->cross[k].r = 0.7f * old_re + re;
        echo->cross[k].i = 0.7f * old_im + im;
        // Every frequency counts alike, whatever the music's spectrum, which makes one sharp peak.
        float size = sqrtf(echo->cross[k].r * echo->cross[k].r + echo->cross[k].i * echo->cross[k].i) + 1e-20f;
        echo->a[k].r = echo->cross[k].r / size;
        echo->a[k].i = echo->cross[k].i / size;
    }
    if (++echo->weight < 2) return 0;
    kiss_fftri(echo->inverse, echo->a, echo->time);
    // A place before the filter's start wraps around to the end.
    int best = 0;
    float most = 0, power = 0;
    for (int i = 0; i < FFT; ++i) {
        power += echo->time[i] * echo->time[i];
        if (fabsf(echo->time[i]) > most && (i < WINDOW || i >= FFT - WINDOW / 2)) {
            most = fabsf(echo->time[i]);
            best = i;
        }
    }
    if (most < 9 * sqrtf(power / FFT)) return 0;
    float l = fabsf(echo->time[(best + FFT - 1) % FFT]), r = fabsf(echo->time[(best + 1) % FFT]);
    double place = best + 0.5 * (l - r) / (l - 2 * most + r);
    if (best >= WINDOW) place -= FFT;
    *late = place - PLACE;
    return 1;
}

static void align(KestrelEcho *echo) {
    double late;
    if (!find(echo, &late)) return;
    if (echo->aligned && fabs(late) < 4) {
        // Follows a drifting clock: the place at once, the speed slowly.
        echo->strays = 0;
        echo->step = 0.3 * late;
        echo->lag += echo->step;
        echo->slope += 0.04 * late / HOP;
        if (fabs(echo->slope) > 5e-4) echo->slope = 0;
        return;
    }
    // The first time, or a jump. It counts when two windows agree, because a voice can hide the sound for one.
    int agrees = echo->strays > 0 && fabs(late - echo->stray) < 2;
    echo->stray = late;
    echo->strays = agrees ? echo->strays + 1 : 1;
    if (echo->strays < 2) return;
    // A place that would need sound from after now is out of reach: the recording is ahead of the played sound.
    double lag = echo->lag + late;
    echo->lag = lag < TAPS ? TAPS : lag;
    // After a jump the filter fits again as it is. What it learned before the first alignment fits nothing.
    if (!echo->aligned) speex_echo_state_reset(echo->filter);
    echo->aligned = 1;
    forget(echo);
}

static short to16(float sample) {
    float scaled = sample * 32768.0f;
    return (short) lrintf(scaled > 32767 ? 32767 : scaled < -32768 ? -32768 : scaled);
}

void kestrel_echo_process(KestrelEcho *echo, const float *played, float *heard) {
    spx_int16_t play[FRAME], record[FRAME], clean[FRAME];
    for (int i = 0; i < FRAME; ++i) {
        echo->played[(echo->count + i) & MASK] = played[i];
        echo->heard[(echo->count + i) & MASK] = heard[i];
    }
    echo->count += FRAME;
    for (int i = 0; i < FRAME; ++i) {
        play[i] = to16(played_at(echo, (double) (echo->count - FRAME + i) - echo->lag));
        echo->lag += echo->slope;
        if (echo->lag < TAPS) echo->lag = TAPS;
        record[i] = to16(heard[i]);
    }
    speex_echo_cancellation(echo->filter, record, play, clean);
    speex_preprocess_run(echo->rest, clean);
    float before = 0, after = 0;
    for (int i = 0; i < FRAME; ++i) {
        before += heard[i] * heard[i];
        heard[i] = clean[i] / 32768.0f;
        after += heard[i] * heard[i];
    }
    echo->before += 0.01f * (before - echo->before);
    echo->after += 0.01f * (after - echo->after);
    echo->since += FRAME;
    if (echo->since >= HOP) {
        echo->since -= HOP;
        align(echo);
    }
}

void kestrel_echo_state(const KestrelEcho *echo, KestrelEchoState *state) {
    state->aligned = echo->aligned;
    state->delay_ms = (float) ((echo->lag + PLACE) * 1000 / RATE);
    state->drift_ppm = (float) (-echo->slope * 1e6);
    state->reduction_db = 10 * log10f((echo->before + 1e-9f) / (echo->after + 1e-9f));
}
