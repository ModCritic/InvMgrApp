/*
 * InvMgr's speech recognizer calls, shared by the phone and the desktop.
 *
 * Voice Command fills Add Item from a spoken sentence. The words come from Moonshine, a speech
 * recognizer that runs on the device itself. Each platform opens Moonshine's library its own way
 * (the phone in invmgr_speech.c, the desktop in desktop-native/invmgr_voice.c) and hands it to
 * speech_bind; from there every call is the same everywhere, and lives in invmgr_moonshine.c:
 * load the model, begin a sentence, hand over sound, read the words so far, and finish.
 *
 * One sentence at a time, and the calls never overlap: the caller's listening threads take turns.
 */
#ifndef INVMGR_MOONSHINE_H
#define INVMGR_MOONSHINE_H

#include <jni.h>
#include <stdbool.h>
#include <stdint.h>

/* The model's files, by name, in the order speech_load takes their contents. */
#define SPEECH_MODEL_FILE_COUNT 8
extern const char *const SPEECH_MODEL_FILES[SPEECH_MODEL_FILE_COUNT];

/* What speech_bind and speech_load return, besides 0 for success. */
#define SPEECH_NO_LIBRARY (-1)
#define SPEECH_WRONG_VERSION (-2)
#define SPEECH_NO_MODEL (-3)

/* Finds a function by name in a library the platform opened, or returns NULL. */
typedef void *(*speech_lookup)(void *library, const char *name);

/* Written by each platform: where an error message goes. Messages never hold what was said. */
void speech_log_error(const char *format, ...);

/*
 * Takes Moonshine's functions from library through lookup. 0 when every function is there and
 * the library is the interface version this code reads; SPEECH_NO_LIBRARY or
 * SPEECH_WRONG_VERSION otherwise, and then nothing is kept.
 */
int speech_bind(void *library, speech_lookup lookup);

/* Whether speech_bind has succeeded, and whether speech_load has. */
bool speech_bound(void);
bool speech_loaded(void);

/*
 * Loads the model from the contents of its files, one buffer per name in SPEECH_MODEL_FILES.
 * Moonshine reads the buffers in place for as long as it runs, so they must stay valid for the
 * life of the process. 0, or SPEECH_NO_MODEL.
 */
int speech_load(const uint8_t *const buffers[SPEECH_MODEL_FILE_COUNT],
                const uint64_t sizes[SPEECH_MODEL_FILE_COUNT]);

/* Begins a sentence. 0 when listening can start. */
jint speech_start(void);

/* Hands over count 16-bit samples recorded at sample_rate; Moonshine resamples as it needs to. */
jint speech_audio(JNIEnv *env, jshortArray pcm, jint count, jint sample_rate);

/* The words heard so far in this sentence, one line per stretch of speech, or NULL. */
jstring speech_text(JNIEnv *env);

/*
 * When the voice last stopped, in seconds from the sentence's start, as of the latest speech_text:
 * -2 if nobody has spoken yet, -1 if someone still is.
 */
jfloat speech_voice_end(void);

/* Ends the sentence: Moonshine reads the last of the sound, and these are its final words. */
jstring speech_finish(JNIEnv *env);

#endif
