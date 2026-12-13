package com.opencheps;

import android.app.Application;

import com.opencheps.util.DebugLog;

/** Starts the persistent debug log and records crashes before the process dies. */
public class OpenChepsApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        DebugLog.init(getFilesDir());
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try { DebugLog.crash(t, e); } catch (Throwable ignored) {}
            if (previous != null) previous.uncaughtException(t, e);
        });
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        DebugLog.add("onLowMemory: Android is short of memory");
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) DebugLog.add("onTrimMemory level " + level);
    }
}
