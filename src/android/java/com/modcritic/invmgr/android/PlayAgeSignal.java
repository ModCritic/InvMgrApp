package com.modcritic.invmgr.android;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Asks Google Play for the user's age range, once per install, where a law requires the app to ask.
 *
 * <p>From January 1, 2027, California's Digital Age Assurance Act (Civil Code section 1798.501(d))
 * requires every app in an app store to request an age signal when it is downloaded onto and
 * launched from a device, and Alabama's App Store Accountability Act (section 9(a)(4)) requires the
 * same at download. Neither has an exception for an app that collects nothing. InvMgr has nothing
 * that depends on age, so the answer is not used, kept or logged: asking is the whole duty.
 *
 * <p><b>Nothing appears on screen.</b> The app asks only where Google Play reports that sharing
 * the age range is mandatory ({@link #MANDATORY_SHARING}); there Play shows no prompt of its own,
 * and any checking of the user's age happens in the Play Store app. Asked anywhere else, the same
 * call can make Play show a prompt asking the user to share their age, which is why it is not made
 * there, and California forbids asking when not required (section 1798.501(e)).
 *
 * <p><b>Only the Google Play build carries Google's library</b> ({@code
 * com.google.android.play:age-signals}). The build for GitHub Releases leaves it out, and there
 * this class finds nothing and does nothing. That is why it reaches the library by name instead of
 * importing it: one source compiles into both builds, and the GitHub build holds no Google code.
 * The names below are those of library version 0.0.6.
 *
 * <p>The library talks only to the Play Store app on the phone, never to the network itself, and
 * needs Android 7.0 or later, so on Android 5 and 6 this does nothing.
 */
final class PlayAgeSignal {

    private static final String TAG = "InvMgr";

    /** Where the library's classes live. */
    private static final String LIBRARY = "com.google.android.play.agesignals.";

    /** ApplicableAgeFeature.MANDATORY_SHARING: Play must share the age range where this user is. */
    private static final int MANDATORY_SHARING = 1;

    /** AgeSignalsStatus.SHARED and NOT_SHARED: the request is answered either way. */
    private static final int SHARED = 1;
    private static final int NOT_SHARED = 2;

    /** The oldest Android the library runs on; its own manifest says 24. */
    private static final int LOWEST_SDK = 24;

    /** How long one call to the Play Store may take before this gives up until the next launch. */
    private static final long WAIT_SECONDS = 30;

    /**
     * Marks the request as made for this install. In the app's private folder, which Android
     * empties when the app is uninstalled, so a new install asks again, as the laws want.
     */
    private static final String ASKED_FILE = "age-signal-requested";

    private PlayAgeSignal() {
    }

    /**
     * Starts the request on a thread of its own, if this build carries the library, the phone runs
     * Android 7.0 or later, and this install has not asked yet. Returns at once.
     */
    static void requestIfTheLawRequires(Activity activity) {
        if (Build.VERSION.SDK_INT < LOWEST_SDK) {
            return;
        }
        Class<?> factory;
        try {
            factory = Class.forName(LIBRARY + "AgeSignalsManagerFactory");
        } catch (ClassNotFoundException e) {
            return;    // the GitHub build, which carries no Google code
        }
        File asked = new File(activity.getFilesDir(), ASKED_FILE);
        if (asked.exists()) {
            return;
        }
        Thread thread = new Thread(() -> request(activity, factory, asked), "InvMgr age signal");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * The request itself: where Play says sharing is mandatory, ask for access and then for the
     * signal, and mark it done once Play has answered. Anything that goes wrong, such as a phone
     * without the Play Store, leaves it to the next launch. Only the outcome is logged, never an
     * age.
     */
    private static void request(Activity activity, Class<?> factory, File asked) {
        try {
            Object manager = factory.getMethod("create", Context.class)
                    .invoke(null, activity.getApplicationContext());
            Class<?> managerType = Class.forName(LIBRARY + "AgeSignalsManager");

            Object features = await(call(managerType, "getApplicableAgeFeatures", manager,
                    build("ApplicableAgeFeaturesRequest", null)));
            Set<?> applicable = (Set<?>) Class.forName(LIBRARY + "ApplicableAgeFeaturesResult")
                    .getMethod("features").invoke(features);
            if (applicable == null || !applicable.contains(MANDATORY_SHARING)) {
                return;    // no law requires it where this user is; asked again next launch
            }

            Object access = await(call(managerType, "requestAgeSignalsAccess", manager,
                    build("AgeSignalsAccessRequest", activity)));
            Integer status = (Integer) Class.forName(LIBRARY + "AgeSignalsAccessResult")
                    .getMethod("ageSignalsStatus").invoke(access);
            if (status != null && status == SHARED) {
                await(call(managerType, "checkAgeSignals", manager, build("AgeSignalsRequest", null)));
            }
            if (status != null && (status == SHARED || status == NOT_SHARED)) {
                if (!asked.createNewFile() && !asked.exists()) {
                    throw new IOException("could not write " + asked);
                }
                Log.i(TAG, "Age signal: requested from Google Play");
            } else {
                // VERIFICATION_REQUIRED: the user has not verified their age in the Play Store
                // app yet. Nothing to do here; the next launch asks again.
                Log.i(TAG, "Age signal: Google Play has no verified age yet");
            }
        } catch (InvocationTargetException e) {
            Log.w(TAG, "Age signal: not requested this time: " + e.getCause());
        } catch (ReflectiveOperationException | RuntimeException | IOException e) {
            Log.w(TAG, "Age signal: not requested this time: " + e);
        }
    }

    /**
     * {@code <type>.builder()...build()}, with the activity set when there is one. The methods are
     * looked up on the library's public types, since the objects themselves are of its hidden ones.
     */
    private static Object build(String type, Activity activity) throws ReflectiveOperationException {
        Class<?> builderType = Class.forName(LIBRARY + type + "$Builder");
        Object builder = Class.forName(LIBRARY + type).getMethod("builder").invoke(null);
        if (activity != null) {
            builder = builderType.getMethod("setActivity", Activity.class).invoke(builder, activity);
        }
        return builderType.getMethod("build").invoke(builder);
    }

    /** One of the manager's three methods, whose one argument is the request {@code build} made. */
    private static Object call(Class<?> managerType, String name, Object manager, Object request)
            throws ReflectiveOperationException {
        for (Method method : managerType.getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == 1) {
                return method.invoke(manager, request);
            }
        }
        throw new NoSuchMethodException(name);
    }

    /** Waits for a Google Task's result, here on this class's own thread, never the UI's. */
    private static Object await(Object task) throws ReflectiveOperationException {
        Class<?> taskType = Class.forName("com.google.android.gms.tasks.Task");
        return Class.forName("com.google.android.gms.tasks.Tasks")
                .getMethod("await", taskType, long.class, TimeUnit.class)
                .invoke(null, task, WAIT_SECONDS, TimeUnit.SECONDS);
    }
}
