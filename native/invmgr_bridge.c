/*
 * InvMgr Android host layer: the door the application knocks on.
 *
 * Every other file here carries events from Android INTO JavaFX. This one goes the other
 * way: the app asks Android a question and gets an answer back.
 *
 * There are three questions:
 *
 *   1. What has the phone taken of the screen, and how much is the keyboard using?
 *      ui/SystemInsets used to ship Android's published 24 dip status bar as a constant,
 *      because the documented way to read the real one was a GPL-licensed library this app
 *      may not link. Owning the Activity makes it a plain framework call.
 *   2. Which keyboard should the next text field raise? A number field is supposed to get
 *      the dial pad and was getting the full keyboard.
 *   3. Where should this file be saved, or which one should be opened? JavaFX's FileChooser
 *      throws on this platform, so Save, Load and Export were all dead.
 *
 * ⚠⚠ THERE ARE TWO VIRTUAL MACHINES IN THIS PROCESS AND THIS FILE STANDS BETWEEN THEM.
 *
 * This is the trap that cost a device test on 2026-09-03, and it produces a symptom that
 * points nowhere near the cause: GetStaticMethodID returns NULL for a method that is
 * demonstrably in the APK, with the right name, static, and the right signature.
 *
 *   - The APPLICATION runs inside the GraalVM native image. It has its own JNI
 *     implementation, and the JNIEnv handed to the functions below is ITS env.
 *   - The ACTIVITY runs in Dalvik, Android's VM. invmgr_vm points at that one.
 *
 * They share nothing. A Dalvik class reference means nothing to GraalVM's env, and an
 * object created by one cannot be returned to the other. So:
 *
 *   - Talking to the Activity uses invmgr_attach_current_thread(), which is a DALVIK env.
 *     Never the `env` argument. invmgr_launcher.c's call_activity_void does the same and is
 *     the pattern to copy.
 *   - A value coming back has to be COPIED across rather than passed. Below, the five ints
 *     are read out of Dalvik's array and put into a fresh one made with the image's env.
 *
 * ⚠ HOW THESE GET LINKED, because it looks like it should need configuration and does not.
 *
 * native-image compiles a `native` method in application code into a call to the ordinary
 * JNI symbol for it, left undefined, and the linker resolves it against this file. Nothing
 * has to be added to jniconfig; the generated one does not mention OpenJFX's own
 * TextFieldSkinAndroid.showSoftwareKeyboard either, and that has worked since this project
 * replaced Gluon's Android host code with its own.
 *
 * The consequence is that the Java name IS the contract. Renaming AndroidBridge, moving it
 * to another package, or changing a signature breaks the LINK, not the compile.
 */

#include "invmgr_host.h"

#include <android/log.h>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, INVMGR_LOG_TAG, __VA_ARGS__)

/* top, right, bottom, left, keyboard. Must match AndroidBridge's own indices. */
#define INSET_COUNT 5

/*
 * Looked up per call rather than cached in JNI_OnLoad.
 *
 * Deliberate: these run when the app starts, when a dialog opens or when the phone turns,
 * not per frame, and a cached jmethodID is one more thing to invalidate for no measurable
 * gain. `env` here must be Dalvik's; see the file comment.
 */
static jmethodID activity_static_method(JNIEnv *dalvik, const char *name, const char *signature)
{
    if (invmgr_activity_class == NULL) {
        LOGE("%s asked for before the activity was ready", name);
        return NULL;
    }
    jmethodID method = (*dalvik)->GetStaticMethodID(dalvik, invmgr_activity_class, name, signature);
    if (method == NULL) {
        (*dalvik)->ExceptionClear(dalvik);
        LOGE("InvMgrActivity has no static %s%s", name, signature);
    }
    return method;
}

/*
 * Five numbers in real pixels: top, right, bottom, left, keyboard.
 *
 * Returns NULL when the Activity cannot answer yet, which happens before its view is
 * attached to a window. The app treats that as "ask again later" and falls back to the
 * arithmetic ui/SystemInsets has always used.
 */
JNIEXPORT jintArray JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeInsets(JNIEnv *image, jclass cls)
{
    (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return NULL;
    }

    jmethodID method = activity_static_method(dalvik, "systemInsets", "()[I");
    if (method == NULL) {
        return NULL;
    }

    jobject reported = (*dalvik)->CallStaticObjectMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
        return NULL;
    }
    if (reported == NULL) {
        return NULL;                    /* the window is not attached yet; not an error */
    }

    jint values[INSET_COUNT];
    jsize length = (*dalvik)->GetArrayLength(dalvik, (jarray) reported);
    if (length != INSET_COUNT) {
        LOGE("the activity reported %d insets, expected %d", (int) length, INSET_COUNT);
        (*dalvik)->DeleteLocalRef(dalvik, reported);
        return NULL;
    }
    (*dalvik)->GetIntArrayRegion(dalvik, (jintArray) reported, 0, INSET_COUNT, values);
    (*dalvik)->DeleteLocalRef(dalvik, reported);

    /* Across the boundary: a fresh array belonging to the image, never Dalvik's. */
    jintArray answer = (*image)->NewIntArray(image, INSET_COUNT);
    if (answer == NULL) {
        return NULL;
    }
    (*image)->SetIntArrayRegion(image, answer, 0, INSET_COUNT, values);
    return answer;
}

/*
 * Which keyboard the next text field should raise. The numbers are JavaFX's own ordering
 * and the Activity maps them; see InvMgrActivity.setKeyboardType.
 */
JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeSetKeyboardType(JNIEnv *image, jclass cls, jint type)
{
    (void) image; (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }

    jmethodID method = activity_static_method(dalvik, "setKeyboardType", "(I)V");
    if (method == NULL) {
        return;
    }

    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method, type);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }
}


/* ---- Strings across the boundary ---------------------------------------------------
 *
 * A Java String belongs to whichever VM made it, so one cannot be handed from the image to
 * Dalvik or back. Both directions go through a plain C buffer. See the file comment.
 *
 * The copies are why these take a length-unbounded string and are called once per user
 * action rather than per frame: a room's save file is the largest thing this app holds as
 * text, and it is copied twice on the way through here.
 */

/* Image string -> Dalvik string. Returns NULL for NULL, which callers pass straight on. */
static jstring to_dalvik(JNIEnv *image, JNIEnv *dalvik, jstring from)
{
    if (from == NULL) {
        return NULL;
    }
    const char *utf = (*image)->GetStringUTFChars(image, from, NULL);
    if (utf == NULL) {
        return NULL;
    }
    jstring to = (*dalvik)->NewStringUTF(dalvik, utf);
    (*image)->ReleaseStringUTFChars(image, from, utf);
    return to;
}

/* Dalvik string -> image string. */
static jstring to_image(JNIEnv *image, JNIEnv *dalvik, jstring from)
{
    if (from == NULL) {
        return NULL;
    }
    const char *utf = (*dalvik)->GetStringUTFChars(dalvik, from, NULL);
    if (utf == NULL) {
        return NULL;
    }
    jstring to = (*image)->NewStringUTF(image, utf);
    (*dalvik)->ReleaseStringUTFChars(dalvik, from, utf);
    return to;
}

/* Asks the Activity for a static String it is holding, and brings it back across. */
static jstring take_activity_string(JNIEnv *image, const char *name)
{
    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return NULL;
    }
    jmethodID method = activity_static_method(dalvik, name, "()Ljava/lang/String;");
    if (method == NULL) {
        return NULL;
    }
    jstring held = (jstring) (*dalvik)->CallStaticObjectMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
        return NULL;
    }
    jstring answer = to_image(image, dalvik, held);
    if (held != NULL) {
        (*dalvik)->DeleteLocalRef(dalvik, held);
    }
    return answer;
}

JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeRequestSaveFile(JNIEnv *image, jclass cls,
                                                                 jstring name, jstring mime,
                                                                 jstring content)
{
    (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }
    jmethodID method = activity_static_method(dalvik, "requestSaveFile",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (method == NULL) {
        return;
    }

    jstring dalvikName = to_dalvik(image, dalvik, name);
    jstring dalvikMime = to_dalvik(image, dalvik, mime);
    jstring dalvikContent = to_dalvik(image, dalvik, content);

    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method,
                                    dalvikName, dalvikMime, dalvikContent);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }

    if (dalvikName != NULL)    { (*dalvik)->DeleteLocalRef(dalvik, dalvikName); }
    if (dalvikMime != NULL)    { (*dalvik)->DeleteLocalRef(dalvik, dalvikMime); }
    if (dalvikContent != NULL) { (*dalvik)->DeleteLocalRef(dalvik, dalvikContent); }
}

JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeRequestOpenFile(JNIEnv *image, jclass cls,
                                                                 jstring mime)
{
    (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }
    jmethodID method = activity_static_method(dalvik, "requestOpenFile", "(Ljava/lang/String;)V");
    if (method == NULL) {
        return;
    }

    jstring dalvikMime = to_dalvik(image, dalvik, mime);
    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method, dalvikMime);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }
    if (dalvikMime != NULL) {
        (*dalvik)->DeleteLocalRef(dalvik, dalvikMime);
    }
}

/* Hands a web address to InvMgrActivity.openLink, which gives it to Android as an
 * ACTION_VIEW intent. The same one-string shape as nativeRequestOpenFile above. */
JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeOpenLink(JNIEnv *image, jclass cls, jstring url)
{
    (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }
    jmethodID method = activity_static_method(dalvik, "openLink", "(Ljava/lang/String;)V");
    if (method == NULL) {
        return;
    }

    jstring dalvikUrl = to_dalvik(image, dalvik, url);
    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method, dalvikUrl);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }
    if (dalvikUrl != NULL) {
        (*dalvik)->DeleteLocalRef(dalvik, dalvikUrl);
    }
}

/* Hands a feedback message to the phone's mail app, through InvMgrActivity.composeEmail.
 * Three strings, the same shape as nativeRequestSaveFile. */
JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeComposeEmail(JNIEnv *image, jclass cls,
                                                              jstring to, jstring subject,
                                                              jstring body)
{
    (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }
    jmethodID method = activity_static_method(dalvik, "composeEmail",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (method == NULL) {
        return;
    }

    jstring dalvikTo = to_dalvik(image, dalvik, to);
    jstring dalvikSubject = to_dalvik(image, dalvik, subject);
    jstring dalvikBody = to_dalvik(image, dalvik, body);

    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method,
                                    dalvikTo, dalvikSubject, dalvikBody);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }

    if (dalvikTo != NULL)      { (*dalvik)->DeleteLocalRef(dalvik, dalvikTo); }
    if (dalvikSubject != NULL) { (*dalvik)->DeleteLocalRef(dalvik, dalvikSubject); }
    if (dalvikBody != NULL)    { (*dalvik)->DeleteLocalRef(dalvik, dalvikBody); }
}

/* Hides or shows the phone's status and navigation bars, through
 * InvMgrActivity.setSystemBarsHidden. A plain boolean, so nothing needs converting between the
 * two VMs on the way. */
JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeSetSystemBarsHidden(JNIEnv *image, jclass cls,
                                                                    jboolean hidden)
{
    (void) image;
    (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }
    jmethodID method = activity_static_method(dalvik, "setSystemBarsHidden", "(Z)V");
    if (method == NULL) {
        return;
    }
    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method, hidden);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }
}

/* How far the picker has got. The numbers are InvMgrActivity's FILE_ constants. */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeFileState(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return 0;
    }
    jmethodID method = activity_static_method(dalvik, "fileState", "()I");
    if (method == NULL) {
        return 0;
    }
    jint state = (*dalvik)->CallStaticIntMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
        return 0;
    }
    return state;
}

JNIEXPORT jstring JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeTakeFileText(JNIEnv *image, jclass cls)
{
    (void) cls;
    return take_activity_string(image, "takeFileText");
}

JNIEXPORT jstring JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeTakeFileError(JNIEnv *image, jclass cls)
{
    (void) cls;
    return take_activity_string(image, "takeFileError");
}


/* How many times the keypad's Next key has been pressed. See InvMgrActivity. */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeNextFieldRequests(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return 0;
    }
    jmethodID method = activity_static_method(dalvik, "nextFieldRequests", "()I");
    if (method == NULL) {
        return 0;
    }
    jint count = (*dalvik)->CallStaticIntMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
        return 0;
    }
    return count;
}


/* Raise the keyboard again. See AndroidBridge.showKeyboard for why that is ever needed. */
JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeShowKeyboard(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;

    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }
    jmethodID method = activity_static_method(dalvik, "showIME", "()V");
    if (method == NULL) {
        return;
    }
    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }
}

/*
 * Voice Command. The Activity records and runs the speech recognizer itself (invmgr_speech.c);
 * these only start and stop it and fetch where it has got to, like the file picker above.
 */

/* Calls one of the Activity's static methods that takes nothing and returns nothing. */
static void activity_void(const char *name)
{
    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return;
    }
    jmethodID method = activity_static_method(dalvik, name, "()V");
    if (method == NULL) {
        return;
    }
    (*dalvik)->CallStaticVoidMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
    }
}

/* Calls one of the Activity's static methods that takes nothing and returns an int, or 0. */
static jint activity_int(const char *name)
{
    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return 0;
    }
    jmethodID method = activity_static_method(dalvik, name, "()I");
    if (method == NULL) {
        return 0;
    }
    jint value = (*dalvik)->CallStaticIntMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
        return 0;
    }
    return value;
}

/* A finger moved the caret in a text box: the keyboard's word in progress is over. */
JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeCaretMovedByTouch(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    activity_void("caretMovedByTouch");
}

JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeMicrophoneState(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    return activity_int("microphoneState");
}

/* Whether the speech recognizer's library opens on this phone: 1 if so, 0 if not or on failure. */
JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeRecognizerLoads(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    return activity_int("recognizerLoads");
}

JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeRequestMicrophone(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    activity_void("requestMicrophone");
}

JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeStartListening(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    activity_void("startListening");
}

JNIEXPORT void JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeStopListening(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    activity_void("stopListening");
}

JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeListeningState(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    return activity_int("speechState");
}

/* The words so far. Unlike the file picker's text, reading them leaves them in place. */
JNIEXPORT jstring JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeHeardText(JNIEnv *image, jclass cls)
{
    (void) cls;
    return take_activity_string(image, "speechText");
}

JNIEXPORT jint JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeMillisSinceVoice(JNIEnv *image, jclass cls)
{
    (void) image; (void) cls;
    return activity_int("millisSinceVoice");
}

/* The Activity's recent sound levels, copied across into an array the app's VM owns. */
JNIEXPORT jintArray JNICALL
Java_com_modcritic_invmgr_ui_AndroidBridge_nativeAudioLevels(JNIEnv *image, jclass cls)
{
    (void) cls;
    JNIEnv *dalvik = invmgr_attach_current_thread();
    if (dalvik == NULL) {
        return NULL;
    }
    jmethodID method = activity_static_method(dalvik, "audioLevels", "()[I");
    if (method == NULL) {
        return NULL;
    }
    jobject reported = (*dalvik)->CallStaticObjectMethod(dalvik, invmgr_activity_class, method);
    if ((*dalvik)->ExceptionCheck(dalvik)) {
        (*dalvik)->ExceptionDescribe(dalvik);
        (*dalvik)->ExceptionClear(dalvik);
        return NULL;
    }
    if (reported == NULL) {
        return NULL;
    }
    jsize length = (*dalvik)->GetArrayLength(dalvik, (jarray) reported);
    jint values[64];
    if (length > 64) {
        length = 64;
    }
    (*dalvik)->GetIntArrayRegion(dalvik, (jintArray) reported, 0, length, values);
    (*dalvik)->DeleteLocalRef(dalvik, reported);
    jintArray answer = (*image)->NewIntArray(image, length);
    if (answer != NULL) {
        (*image)->SetIntArrayRegion(image, answer, 0, length, values);
    }
    return answer;
}

