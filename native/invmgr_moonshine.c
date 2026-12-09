/*
 * InvMgr's speech recognizer calls, shared by the phone and the desktop: see invmgr_moonshine.h.
 */
#include "invmgr_moonshine.h"

#include <stddef.h>
#include <stdlib.h>
#include <string.h>

/*
 * The parts of Moonshine's C interface used here, declared rather than included so its header
 * need not be copied into this project. They follow moonshine-c-api.h at interface version 30000
 * (Moonshine 0.1.6). A transcript's lines are read out of an array, so their layout has to match
 * the library's exactly; speech_bind refuses a library reporting any other version.
 */
#define MOONSHINE_INTERFACE_VERSION 30000
#define MOONSHINE_SMALL_STREAMING 4

struct moonshine_line {
    const char *text;
    const float *audio_data;
    size_t audio_data_count;
    float start_time;
    float duration;
    uint64_t id;
    int8_t is_complete;
    int8_t is_updated;
    int8_t is_new;
    int8_t has_text_changed;
    int8_t have_speakers_changed;
    const void *speaker_spans;
    uint64_t speaker_span_count;
    uint32_t last_transcription_latency_ms;
    const void *words;
    uint64_t word_count;
};

struct moonshine_transcript {
    struct moonshine_line *lines;
    uint64_t line_count;
};

const char *const SPEECH_MODEL_FILES[SPEECH_MODEL_FILE_COUNT] = {
    "adapter.ort", "cross_kv.ort", "decoder_kv.ort", "encoder.ort",
    "frontend.model.ort", "frontend.weights.ort", "streaming_config.json", "tokenizer.bin",
};

static struct {
    int32_t (*get_version)(void);
    const char *(*error_to_string)(int32_t error);
    int32_t (*load)(const char *const *filenames, const uint8_t *const *memory, const uint64_t *sizes,
                    uint64_t file_count, uint32_t arch, const void *options, uint64_t option_count,
                    int32_t version);
    int32_t (*create_stream)(int32_t transcriber, uint32_t flags);
    int32_t (*free_stream)(int32_t transcriber, int32_t stream);
    int32_t (*start_stream)(int32_t transcriber, int32_t stream);
    int32_t (*stop_stream)(int32_t transcriber, int32_t stream);
    int32_t (*add_audio)(int32_t transcriber, int32_t stream, const float *audio, uint64_t length,
                         int32_t sample_rate, uint32_t flags);
    int32_t (*transcribe)(int32_t transcriber, int32_t stream, uint32_t flags,
                          struct moonshine_transcript **out);
} moonshine;

static bool bound;
static int32_t transcriber = -1;
static int32_t stream = -1;

/*
 * When the speaker last stopped, in seconds of this sentence's sound, as of the latest reading:
 * VOICE_NONE before any speech, VOICE_GOING while the last line is still being spoken. Moonshine
 * splits speech into lines with a voice detector (Silero), and a line counts as complete once the
 * detector, averaging over half a second, decides the voice has stopped.
 */
#define VOICE_NONE (-2.0f)
#define VOICE_GOING (-1.0f)
static float voice_end = VOICE_NONE;

static void note_voice_end(const struct moonshine_transcript *transcript)
{
    if (transcript == NULL || transcript->line_count == 0) {
        voice_end = VOICE_NONE;
        return;
    }
    const struct moonshine_line *last = &transcript->lines[transcript->line_count - 1];
    voice_end = last->is_complete ? last->start_time + last->duration : VOICE_GOING;
}

int speech_bind(void *library, speech_lookup lookup)
{
    if (bound) {
        return 0;
    }
    // A function's address arrives as a plain pointer. Copying it through the pointer's own
    // storage, rather than casting, is the conversion POSIX itself recommends for dlsym.
    *(void **) &moonshine.get_version = lookup(library, "moonshine_get_version");
    *(void **) &moonshine.error_to_string = lookup(library, "moonshine_error_to_string");
    *(void **) &moonshine.load = lookup(library, "moonshine_load_transcriber_from_memory_files");
    *(void **) &moonshine.create_stream = lookup(library, "moonshine_create_stream");
    *(void **) &moonshine.free_stream = lookup(library, "moonshine_free_stream");
    *(void **) &moonshine.start_stream = lookup(library, "moonshine_start_stream");
    *(void **) &moonshine.stop_stream = lookup(library, "moonshine_stop_stream");
    *(void **) &moonshine.add_audio = lookup(library, "moonshine_transcribe_add_audio_to_stream");
    *(void **) &moonshine.transcribe = lookup(library, "moonshine_transcribe_stream");
    if (!(moonshine.get_version && moonshine.error_to_string && moonshine.load
            && moonshine.create_stream && moonshine.free_stream && moonshine.start_stream
            && moonshine.stop_stream && moonshine.add_audio && moonshine.transcribe)) {
        speech_log_error("Voice Command: the Moonshine library is missing a function");
        return SPEECH_NO_LIBRARY;
    }
    int32_t version = moonshine.get_version();
    if (version != MOONSHINE_INTERFACE_VERSION) {
        speech_log_error("Voice Command: the Moonshine library is interface version %d, this app reads %d",
                         version, MOONSHINE_INTERFACE_VERSION);
        return SPEECH_WRONG_VERSION;
    }
    bound = true;
    return 0;
}

bool speech_bound(void)
{
    return bound;
}

bool speech_loaded(void)
{
    return transcriber >= 0;
}

int speech_load(const uint8_t *const buffers[SPEECH_MODEL_FILE_COUNT],
                const uint64_t sizes[SPEECH_MODEL_FILE_COUNT])
{
    if (!bound) {
        return SPEECH_NO_LIBRARY;
    }
    if (transcriber >= 0) {
        return 0;
    }
    int32_t loaded = moonshine.load(SPEECH_MODEL_FILES, buffers, sizes, SPEECH_MODEL_FILE_COUNT,
                                    MOONSHINE_SMALL_STREAMING, NULL, 0, MOONSHINE_INTERFACE_VERSION);
    if (loaded < 0) {
        speech_log_error("Voice Command: the model would not load: %s", moonshine.error_to_string(loaded));
        return SPEECH_NO_MODEL;
    }
    transcriber = loaded;
    return 0;
}

/*
 * The transcript's lines joined with line breaks, as a Java string. Moonshine starts a new line
 * where its voice detector heard a pause, and the Java that reads the sentence needs to know where
 * those were: "Fifty" and "three" on two lines are two numbers, and on one line they are 53.
 * Moonshine keeps the transcript.
 */
static jstring words_of(JNIEnv *env, struct moonshine_transcript *transcript)
{
    size_t length = 0;
    for (uint64_t i = 0; transcript != NULL && i < transcript->line_count; i++) {
        if (transcript->lines[i].text != NULL) {
            length += strlen(transcript->lines[i].text) + 1;
        }
    }
    char *joined = calloc(length + 1, 1);
    if (joined == NULL) {
        return NULL;
    }
    for (uint64_t i = 0; transcript != NULL && i < transcript->line_count; i++) {
        const char *text = transcript->lines[i].text;
        if (text != NULL && text[0] != '\0') {
            if (joined[0] != '\0') {
                strcat(joined, "\n");
            }
            strcat(joined, text);
        }
    }
    jstring words = (*env)->NewStringUTF(env, joined);
    free(joined);
    return words;
}

jint speech_start(void)
{
    if (transcriber < 0) {
        return -1;
    }
    if (stream >= 0) {
        moonshine.free_stream(transcriber, stream);
    }
    voice_end = VOICE_NONE;
    stream = moonshine.create_stream(transcriber, 0);
    if (stream < 0 || moonshine.start_stream(transcriber, stream) != 0) {
        speech_log_error("Voice Command: could not start a stream");
        stream = -1;
        return -1;
    }
    return 0;
}

jint speech_audio(JNIEnv *env, jshortArray pcm, jint count, jint sample_rate)
{
    if (stream < 0 || count <= 0) {
        return -1;
    }
    float *audio = malloc((size_t) count * sizeof(float));
    if (audio == NULL) {
        return -1;
    }
    jshort *samples = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (samples == NULL) {
        free(audio);
        return -1;
    }
    for (jint i = 0; i < count; i++) {
        audio[i] = samples[i] / 32768.0f;
    }
    (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
    int32_t added = moonshine.add_audio(transcriber, stream, audio, (uint64_t) count, sample_rate, 0);
    free(audio);
    return added;
}

jstring speech_text(JNIEnv *env)
{
    struct moonshine_transcript *transcript = NULL;
    if (stream < 0 || moonshine.transcribe(transcriber, stream, 0, &transcript) != 0) {
        return NULL;
    }
    note_voice_end(transcript);
    return words_of(env, transcript);
}

jfloat speech_voice_end(void)
{
    return voice_end;
}

jstring speech_finish(JNIEnv *env)
{
    if (stream < 0) {
        return NULL;
    }
    struct moonshine_transcript *transcript = NULL;
    jstring words = NULL;
    if (moonshine.stop_stream(transcriber, stream) == 0
            && moonshine.transcribe(transcriber, stream, 0, &transcript) == 0) {
        words = words_of(env, transcript);
    }
    moonshine.free_stream(transcriber, stream);
    stream = -1;
    return words;
}
