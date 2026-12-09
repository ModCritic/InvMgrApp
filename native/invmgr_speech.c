/*
 * InvMgr Android host layer: the speech recognizer behind Voice Command, on the phone.
 *
 * Voice Command fills Add Item from a spoken sentence. The words come from Moonshine, a speech
 * recognizer that runs on the phone, in libmoonshine.so, which the APK carries beside
 * libsubstrate.so. This file opens it with dlopen when Voice Command is switched on or first used,
 * instead of linking against it, so the app starts and runs whether or not it loads: a missing
 * library, model or matching version, or an Android too old for the library, makes Voice Command
 * unavailable and changes nothing else. Everything after opening is shared with the desktop, in
 * invmgr_moonshine.c.
 *
 * InvMgrActivity is the only caller, in Android's own VM, so the env below is always Dalvik's.
 * Its listening threads take turns and their calls never overlap: the microphone thread opens and
 * starts, the recognizer thread it then starts hands over sound and reads words, and the microphone
 * thread finishes once that thread has ended. The Settings switch also asks whether the library
 * opens, from the app's own thread, so opening it takes a lock.
 *
 *   nativeSpeechLibrary()             open the recognizer's library, once, without the model
 *   nativeSpeechOpen(assets, folder)  load the model from the APK, once
 *   nativeSpeechStart()               begin a sentence
 *   nativeSpeechAudio(pcm, n, rate)   hand over what the microphone recorded
 *   nativeSpeechText()                the words heard so far
 *   nativeSpeechVoiceEnd()            when the voice last stopped, as of that reading
 *   nativeSpeechFinish()              end the sentence and return its final words
 */
#include "invmgr_host.h"
#include "invmgr_moonshine.h"

#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdio.h>

void speech_log_error(const char *format, ...)
{
    va_list arguments;
    va_start(arguments, format);
    __android_log_vprint(ANDROID_LOG_ERROR, INVMGR_LOG_TAG, format, arguments);
    va_end(arguments);
}

static void *find_in_library(void *library, const char *name)
{
    return dlsym(library, name);
}

/*
 * The model's files, as the APK carries them in its assets. They are stored uncompressed, so each
 * one's buffer points straight into the APK as Android maps it, and Moonshine reads them in place
 * without copying. So they are never closed: the recognizer uses them for as long as the app runs.
 */
static AAsset *model_assets[SPEECH_MODEL_FILE_COUNT];
static jobject asset_manager_ref;

/* Closes whatever model files were opened, after a load that failed. */
static void close_model_files(void)
{
    for (size_t i = 0; i < SPEECH_MODEL_FILE_COUNT; i++) {
        if (model_assets[i] != NULL) {
            AAsset_close(model_assets[i]);
            model_assets[i] = NULL;
        }
    }
}

static pthread_mutex_t library_lock = PTHREAD_MUTEX_INITIALIZER;

/*
 * Opens libmoonshine.so, and with it the ONNX Runtime it needs, and takes Moonshine's functions
 * from it, the first time it works. 0 when they are ready; SPEECH_NO_LIBRARY when Android will not
 * load the library, SPEECH_WRONG_VERSION for a library of another version. A failure is tried
 * again on the next call, and says why in Android's log each time.
 */
static int open_library(void)
{
    pthread_mutex_lock(&library_lock);
    int result = 0;
    if (!speech_bound()) {
        void *library = dlopen("libmoonshine.so", RTLD_NOW | RTLD_LOCAL);
        if (library == NULL) {
            speech_log_error("Voice Command: no usable libmoonshine.so (%s)", dlerror());
            result = SPEECH_NO_LIBRARY;
        } else {
            result = speech_bind(library, find_in_library);
        }
    }
    pthread_mutex_unlock(&library_lock);
    return result;
}

/*
 * Whether the recognizer's library opens on this phone, without loading the model: 0, or what
 * open_library returns. Asked when Voice Command is switched on, before Android is asked for the
 * microphone, so a phone the recognizer cannot run on keeps Voice Command off instead.
 */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_android_InvMgrActivity_nativeSpeechLibrary(JNIEnv *env, jclass cls)
{
    (void) env; (void) cls;
    return open_library();
}

/*
 * Opens libmoonshine.so and loads the model from the folder of that name in the APK's assets. 0
 * when ready; -1 for no library, -2 for a library of another version, -3 for a model that is
 * missing or would not load.
 */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_android_InvMgrActivity_nativeSpeechOpen(JNIEnv *env, jclass cls,
                                                                  jobject assets, jstring folder)
{
    (void) cls;
    if (speech_loaded()) {
        return 0;
    }
    int opened = open_library();
    if (opened != 0) {
        return opened;
    }
    // The Java AssetManager behind the native one must stay alive as long as the files are open.
    if (asset_manager_ref == NULL) {
        asset_manager_ref = (*env)->NewGlobalRef(env, assets);
    }
    AAssetManager *manager = AAssetManager_fromJava(env, asset_manager_ref);
    const char *dir = (*env)->GetStringUTFChars(env, folder, NULL);
    if (manager == NULL || dir == NULL) {
        if (dir != NULL) {
            (*env)->ReleaseStringUTFChars(env, folder, dir);
        }
        return SPEECH_NO_MODEL;
    }
    const uint8_t *buffers[SPEECH_MODEL_FILE_COUNT];
    uint64_t sizes[SPEECH_MODEL_FILE_COUNT];
    for (size_t i = 0; i < SPEECH_MODEL_FILE_COUNT; i++) {
        char path[256];
        snprintf(path, sizeof path, "%s/%s", dir, SPEECH_MODEL_FILES[i]);
        model_assets[i] = AAssetManager_open(manager, path, AASSET_MODE_BUFFER);
        buffers[i] = model_assets[i] == NULL ? NULL : AAsset_getBuffer(model_assets[i]);
        sizes[i] = model_assets[i] == NULL ? 0 : (uint64_t) AAsset_getLength64(model_assets[i]);
        if (buffers[i] == NULL || sizes[i] == 0) {
            speech_log_error("Voice Command: the APK has no usable %s", path);
            (*env)->ReleaseStringUTFChars(env, folder, dir);
            close_model_files();
            return SPEECH_NO_MODEL;
        }
    }
    (*env)->ReleaseStringUTFChars(env, folder, dir);
    int loaded = speech_load(buffers, sizes);
    if (loaded != 0) {
        close_model_files();
    }
    return loaded;
}

JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_android_InvMgrActivity_nativeSpeechStart(JNIEnv *env, jclass cls)
{
    (void) env; (void) cls;
    return speech_start();
}

JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_android_InvMgrActivity_nativeSpeechAudio(JNIEnv *env, jclass cls,
                                                                   jshortArray pcm, jint count,
                                                                   jint sampleRate)
{
    (void) cls;
    return speech_audio(env, pcm, count, sampleRate);
}

JNIEXPORT jstring JNICALL
Java_com_modcritic_invmgr_android_InvMgrActivity_nativeSpeechText(JNIEnv *env, jclass cls)
{
    (void) cls;
    return speech_text(env);
}

JNIEXPORT jfloat JNICALL
Java_com_modcritic_invmgr_android_InvMgrActivity_nativeSpeechVoiceEnd(JNIEnv *env, jclass cls)
{
    (void) env; (void) cls;
    return speech_voice_end();
}

JNIEXPORT jstring JNICALL
Java_com_modcritic_invmgr_android_InvMgrActivity_nativeSpeechFinish(JNIEnv *env, jclass cls)
{
    (void) cls;
    return speech_finish(env);
}
