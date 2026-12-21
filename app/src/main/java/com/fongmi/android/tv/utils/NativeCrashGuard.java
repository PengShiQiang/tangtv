package com.fongmi.android.tv.utils;

import android.content.Context;

import java.io.File;

/** Installs a native signal handler that appends native crash backtraces to logs/crash_native.log. */
public final class NativeCrashGuard {

    private static boolean installed;

    private NativeCrashGuard() {
    }

    public static synchronized void install(Context context) {
        if (installed || context == null) return;
        installed = true;
        try {
            Context app = context.getApplicationContext();
            File base = app.getExternalFilesDir(null);
            if (base == null) base = app.getFilesDir();
            if (base == null) return;
            File dir = new File(base, "logs");
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, "crash_native.log");
            System.loadLibrary("crashsig");
            nativeInstall(file.getAbsolutePath());
        } catch (Throwable ignored) {
        }
    }

    private static native void nativeInstall(String path);
}