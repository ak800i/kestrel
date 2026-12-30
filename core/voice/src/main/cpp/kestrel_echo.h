// Kestrel's echo canceller (design spec, section 8.11): SpeexDSP's adaptive filter, and in front of it an aligner that finds
// where the played sound lies in the recording and follows it, because that filter alone finds no echo that comes later
// than its length and loses one whose clock drifts. Plain C, so that the JNI layer and the measurements on a PC run the
// same code. Mono, 16 kHz, samples between -1 and 1.
#ifndef KESTREL_ECHO_H_
#define KESTREL_ECHO_H_

// The samples of one frame, 20 ms.
#define KESTREL_ECHO_FRAME 320

typedef struct KestrelEcho KestrelEcho;

typedef struct {
    // Whether the aligner has found the played sound in the recording, and how much later it comes there, in milliseconds.
    int aligned;
    float delay_ms;
    // How much faster the played sound's clock runs than the recording's, in millionths.
    float drift_ppm;
    // How much the recording's level fell in the last seconds, in decibels.
    float reduction_db;
} KestrelEchoState;

// A canceller without a history, or NULL without memory for it. The caller destroys it.
KestrelEcho *kestrel_echo_create(void);

// Takes one frame of `played`, what the phone played, and one of `heard`, what its microphone recorded at about the same
// time or up to a second later, and removes the first from the second in place. One thread at a time.
void kestrel_echo_process(KestrelEcho *echo, const float *played, float *heard);

void kestrel_echo_state(const KestrelEcho *echo, KestrelEchoState *state);

void kestrel_echo_destroy(KestrelEcho *echo);

#endif  // KESTREL_ECHO_H_
