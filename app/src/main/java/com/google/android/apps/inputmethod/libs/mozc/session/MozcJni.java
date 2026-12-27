package com.google.android.apps.inputmethod.libs.mozc.session;

import android.util.Log;

/**
 * Exact JNI bridge class matching upstream google/mozc (src/android/jni/mozcjni.cc).
 * Package and class name MUST remain com.google.android.apps.inputmethod.libs.mozc.session.MozcJni
 * so libmozc.so's Java_com_google_android_apps_inputmethod_libs_mozc_session_MozcJni_initialize
 * symbol resolves and calls RegisterNatives for evalCommand, onPostLoad, and getDataVersion.
 */
public final class MozcJni {
    private static final String TAG = "MiniIme.MozcJni";

    private static volatile boolean sLibraryLoaded = false;
    private static volatile boolean sInitialized = false;
    private static volatile String sLastError = null;

    private MozcJni() {}

    /**
     * Loads libmozc.so, registers native methods, and initializes Mozc SessionHandler.
     * Safe to call multiple times. Returns true if native Mozc is ready.
     */
    public static synchronized boolean load(String userProfileDirectoryPath, String dataFilePath) {
        if (sInitialized) {
            return true;
        }
        try {
            if (!sLibraryLoaded) {
                System.loadLibrary("mozc");
                if (!initialize()) {
                    sLastError = "MozcJni.initialize() returned false";
                    Log.e(TAG, sLastError);
                    return false;
                }
                sLibraryLoaded = true;
            }
            boolean ok = onPostLoad(userProfileDirectoryPath, dataFilePath);
            if (!ok) {
                sLastError = "MozcJni.onPostLoad() returned false";
                Log.e(TAG, sLastError);
                return false;
            }
            sInitialized = true;
            sLastError = null;
            Log.i(TAG, "Native Mozc loaded successfully. dataVersion=" + safeGetDataVersion());
            return true;
        } catch (UnsatisfiedLinkError e) {
            sLastError = "libmozc.so not found (" + e.getMessage() + ")";
            Log.w(TAG, "Native Mozc unavailable, will use fallback engine: " + e.getMessage());
            return false;
        } catch (Throwable t) {
            sLastError = "Mozc load error: " + t.getMessage();
            Log.e(TAG, sLastError, t);
            return false;
        }
    }

    public static boolean isInitialized() {
        return sInitialized;
    }

    public static String getLastError() {
        return sLastError;
    }

    public static String safeGetDataVersion() {
        if (!sInitialized) {
            return "";
        }
        try {
            String version = getDataVersion();
            return version != null ? version : "";
        } catch (Throwable t) {
            return "";
        }
    }

    // Native symbol resolved directly by JNI name mangling in libmozc.so
    private static native boolean initialize();

    // Native methods bound dynamically by RegisterNatives inside initialize()
    public static native byte[] evalCommand(byte[] command);

    public static native boolean onPostLoad(String userProfileDirectoryPath, String dataFilePath);

    public static native String getDataVersion();
}
