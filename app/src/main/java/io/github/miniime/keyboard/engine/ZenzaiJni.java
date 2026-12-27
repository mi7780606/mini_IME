package io.github.miniime.keyboard.engine;

import androidx.annotation.Nullable;

/**
 * JNI bridge for on-device Zenzai AI Kana-Kanji conversion powered by llama.cpp (libzenzai_llama.so).
 * Gracefully handles absence of the native library so the rest of Mini IME continues working seamlessly.
 */
public final class ZenzaiJni {

    private static volatile boolean attemptedLoad = false;
    private static volatile boolean libraryLoaded = false;
    @Nullable
    private static volatile String lastError = null;

    private ZenzaiJni() {}

    public static synchronized boolean ensureLoaded() {
        if (attemptedLoad) {
            return libraryLoaded;
        }
        attemptedLoad = true;
        try {
            System.loadLibrary("zenzai_llama");
            libraryLoaded = true;
            lastError = null;
        } catch (UnsatisfiedLinkError e) {
            libraryLoaded = false;
            lastError = "libzenzai_llama.so が未配置です（GitHub Actions または scripts/build_llama_zenzai.sh でビルド可能）";
        } catch (Throwable t) {
            libraryLoaded = false;
            lastError = t.getMessage();
        }
        return libraryLoaded;
    }

    public static boolean isLibraryLoaded() {
        return libraryLoaded;
    }

    @Nullable
    public static String getLastError() {
        return lastError;
    }

    public static native boolean nativeLoadModel(String modelPath, int threads, int contextSize);

    public static native void nativeUnloadModel();

    public static native boolean nativeSetThreads(int threads);

    /**
     * Dynamically adjusts inference threads on the loaded context if supported by the native library.
     * Falls back to returning false on older prebuilt binaries so caller can reload cleanly.
     */
    public static boolean trySetThreads(int threads) {
        if (!libraryLoaded) {
            return false;
        }
        try {
            return nativeSetThreads(threads);
        } catch (UnsatisfiedLinkError ignored) {
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    public static native byte[] nativeConvert(byte[] promptUtf8, int maxTokens, long generation);

    public static native void nativeSetLatestGeneration(long generation);

    public static native void nativeForceAbort();

    /**
     * Lock-free epoch bump interrupting ALL in-flight/waiting inferences (including diagnostics)
     * before model unload/reload. Safe on older prebuilt binaries that do not export this symbol.
     */
    public static void tryForceAbort() {
        if (!libraryLoaded) {
            return;
        }
        try {
            nativeForceAbort();
        } catch (UnsatisfiedLinkError ignored) {
        } catch (Throwable ignored) {
        }
    }

    public static native String nativeGetBackendInfo();

    @Nullable
    public static native String nativeGetLastDiag();
}
