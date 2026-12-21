package com.fongmi.android.tv.utils;

import android.content.Context;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Lightweight per-process startup breadcrumb trail.
 * Previous run's trail is kept as diag_startup.prev.log and uploaded on next launch.
 */
public final class StartupTrace {

    private static final Object LOCK = new Object();
    private static File current;
    private static long processStart;
    private static SimpleDateFormat fmt;

    private StartupTrace() {
    }

    public static void begin(Context context) {
        current = null;
    }

    public static void mark(String text) {
    }

    private static void appendLocked(String line) {
        try {
            String stamp = fmt == null ? "" : fmt.format(new Date()) + " ";
            try (FileWriter writer = new FileWriter(current, true)) {
                writer.append(stamp).append(line);
            }
        } catch (Throwable ignored) {
        }
    }

    public static File previousFile(Context context) {
        try {
            return new File(context.getApplicationContext().getFilesDir(), "diag_startup.prev.log");
        } catch (Throwable ignored) {
            return null;
        }
    }
}