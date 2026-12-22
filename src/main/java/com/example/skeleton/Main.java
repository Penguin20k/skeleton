package com.example.skeleton;

import android.util.Log;

/** Точка входа DEX. Плагин вызывает initAndStart() и onUnload(). */
public final class Main {
    private static final String TAG = "DexSkeleton";
    private static boolean started;

    private Main() {
    }

    public static synchronized void initAndStart() {
        if (started) return;
        started = true;
        Log.d(TAG, "start");
        // Здесь ставить хуки
    }

    public static synchronized void onUnload() {
        if (!started) return;
        started = false;
        Log.d(TAG, "unload");
        // Здесь снимать хуки
    }
}
