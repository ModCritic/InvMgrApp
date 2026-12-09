/*
 * The speech recognizer behind Voice Command, on the desktop (Linux and Windows).
 *
 * Voice Command fills Add Item from a spoken sentence, and the words come from Moonshine, a speech
 * recognizer that runs on this computer. The app's Java, in DesktopVoice, copies Moonshine's
 * library and the ONNX Runtime library it runs on out of the jar into a folder of its own, loads
 * this small library, and hands it the path to Moonshine and then the model's files one at a time.
 * Everything after opening the library is shared with the phone, in native/invmgr_moonshine.c.
 *
 * Moonshine is opened by path at run time rather than linked, for the same reason as on the
 * phone: a missing or broken library makes Voice Command unavailable and nothing else. On Windows
 * it also decides where Moonshine's own needs are looked for: in Moonshine's folder, then in
 * Windows' own, with anything the process already loaded used as it is (Java brings some of
 * Microsoft's C++ runtime with it, and a second copy of a runtime in one process is asking for
 * trouble).
 *
 * DesktopVoice's listening threads are the only callers, and they take turns as on the phone.
 *
 *   nativeOpen(path)                 open Moonshine's library from that path, once
 *   nativeModelFile(name, bytes)     keep a copy of one of the model's files
 *   nativeLoad()                     load the model from the files kept
 *   nativeStart(), nativeAudio(pcm, n, rate), nativeText(), nativeVoiceEnd(), nativeFinish()
 *                                    as on the phone: see invmgr_moonshine.h
 */
#include "invmgr_moonshine.h"

#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#else
#include <dlfcn.h>
#endif

void speech_log_error(const char *format, ...)
{
    va_list arguments;
    va_start(arguments, format);
    fputs("InvMgr: ", stderr);
    vfprintf(stderr, format, arguments);
    fputc('\n', stderr);
    fflush(stderr);
    va_end(arguments);
}

#ifdef _WIN32
static void *find_in_library(void *library, const char *name)
{
    return (void *) GetProcAddress((HMODULE) library, name);
}

/* Opens the library at path (UTF-16), looking for what it needs beside it and then in Windows. */
static void *open_library(JNIEnv *env, jstring path)
{
    jsize length = (*env)->GetStringLength(env, path);
    wchar_t *wide = calloc((size_t) length + 1, sizeof(wchar_t));
    if (wide == NULL) {
        return NULL;
    }
    (*env)->GetStringRegion(env, path, 0, length, (jchar *) wide);
    HMODULE library = LoadLibraryExW(wide, NULL,
            LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
    if (library == NULL) {
        speech_log_error("Voice Command: Windows would not load the Moonshine library (error %lu)",
                         (unsigned long) GetLastError());
    }
    free(wide);
    return library;
}
#else
static void *find_in_library(void *library, const char *name)
{
    return dlsym(library, name);
}

/*
 * Opens the library at path. It finds ONNX Runtime beside it by itself: the build marks it to
 * look in its own folder ($ORIGIN) for what it needs.
 */
static void *open_library(JNIEnv *env, jstring path)
{
    const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
    if (utf == NULL) {
        return NULL;
    }
    void *library = dlopen(utf, RTLD_NOW | RTLD_LOCAL);
    if (library == NULL) {
        speech_log_error("Voice Command: could not load the Moonshine library (%s)", dlerror());
    }
    (*env)->ReleaseStringUTFChars(env, path, utf);
    return library;
}
#endif

/*
 * The model's files, copied out of the Java arrays they arrive in. Moonshine reads them in place
 * for as long as it runs, so once the model has loaded they are kept for the life of the app.
 */
static uint8_t *model_files[SPEECH_MODEL_FILE_COUNT];
static uint64_t model_sizes[SPEECH_MODEL_FILE_COUNT];

static void free_model_files(void)
{
    for (size_t i = 0; i < SPEECH_MODEL_FILE_COUNT; i++) {
        free(model_files[i]);
        model_files[i] = NULL;
        model_sizes[i] = 0;
    }
}

/* Opens Moonshine's library at path. 0, or SPEECH_NO_LIBRARY or SPEECH_WRONG_VERSION. */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeOpen(JNIEnv *env, jclass cls, jstring path)
{
    (void) cls;
    if (speech_bound()) {
        return 0;
    }
    void *library = open_library(env, path);
    if (library == NULL) {
        return SPEECH_NO_LIBRARY;
    }
    return speech_bind(library, find_in_library);
}

/* Keeps a copy of the model file called name. 0, or -1 for a name not in the model, or no memory. */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeModelFile(JNIEnv *env, jclass cls, jstring name,
                                                          jbyteArray bytes)
{
    (void) cls;
    if (speech_loaded()) {
        return 0;
    }
    const char *utf = (*env)->GetStringUTFChars(env, name, NULL);
    if (utf == NULL) {
        return -1;
    }
    int index = -1;
    for (int i = 0; i < SPEECH_MODEL_FILE_COUNT; i++) {
        if (strcmp(utf, SPEECH_MODEL_FILES[i]) == 0) {
            index = i;
        }
    }
    (*env)->ReleaseStringUTFChars(env, name, utf);
    if (index < 0) {
        return -1;
    }
    jsize length = (*env)->GetArrayLength(env, bytes);
    uint8_t *copy = malloc(length > 0 ? (size_t) length : 1);
    if (copy == NULL) {
        speech_log_error("Voice Command: no memory for %s", SPEECH_MODEL_FILES[index]);
        return -1;
    }
    (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *) copy);
    free(model_files[index]);
    model_files[index] = copy;
    model_sizes[index] = (uint64_t) length;
    return 0;
}

/* Loads the model from the files kept. 0, or SPEECH_NO_LIBRARY or SPEECH_NO_MODEL. */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeLoad(JNIEnv *env, jclass cls)
{
    (void) env; (void) cls;
    if (speech_loaded()) {
        return 0;
    }
    for (size_t i = 0; i < SPEECH_MODEL_FILE_COUNT; i++) {
        if (model_files[i] == NULL || model_sizes[i] == 0) {
            speech_log_error("Voice Command: the model's %s was never handed over", SPEECH_MODEL_FILES[i]);
            return SPEECH_NO_MODEL;
        }
    }
    int loaded = speech_load((const uint8_t *const *) model_files, model_sizes);
    if (loaded != 0) {
        free_model_files();
    }
    return loaded;
}

JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeStart(JNIEnv *env, jclass cls)
{
    (void) env; (void) cls;
    return speech_start();
}

JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeAudio(JNIEnv *env, jclass cls, jshortArray pcm,
                                                      jint count, jint sampleRate)
{
    (void) cls;
    return speech_audio(env, pcm, count, sampleRate);
}

JNIEXPORT jstring JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeText(JNIEnv *env, jclass cls)
{
    (void) cls;
    return speech_text(env);
}

JNIEXPORT jfloat JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeVoiceEnd(JNIEnv *env, jclass cls)
{
    (void) env; (void) cls;
    return speech_voice_end();
}

JNIEXPORT jstring JNICALL
Java_com_modcritic_invmgr_ui_DesktopVoice_nativeFinish(JNIEnv *env, jclass cls)
{
    (void) cls;
    return speech_finish(env);
}
