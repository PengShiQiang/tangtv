package com.fongmi.android.tv.utils;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.github.catvod.crawler.SpiderDebug;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Date;

/**
 * Keeps plugin/network callback threads from taking down the whole process.
 *
 * <p>Remote dex/jar spiders and OkHttp callbacks sometimes throw uncaught exceptions when a
 * proxy is flaky. Those background exceptions are logged and swallowed. Main-thread crashes
 * are still forwarded to the previously installed handler (CustomActivityOnCrash) so real
 * application errors keep their normal crash screen.
 *
 * <p>Crash stacks and long main-thread stalls are also appended to
 * Android/data/com.silent.android.tangtv/files/logs/crash.log for field diagnosis.
 */
public final class CrashGuard {

    private static final String TAG = "CrashGuard";
    private static boolean installed;
    private static volatile Context appContext;
    private static final Object LOOP_LOCK = new Object();
    private static long mainMessageStartAt;
    private static long lastAnrDumpAt;
    private static String mainMessageDesc;

    private CrashGuard() {
    }

    public static synchronized void install() {
        install(null);
    }

    public static synchronized void install(Context context) {
        if (context != null) appContext = context.getApplicationContext();
        if (installed) return;
        installed = true;
        NativeCrashGuard.install(appContext);
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            log(thread, throwable);
            boolean main = thread != null && Looper.getMainLooper() != null && thread == Looper.getMainLooper().getThread();
            if (main) {
                if (previous != null) {
                    try {
                        previous.uncaughtException(thread, throwable);
                        return;
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    android.os.Process.killProcess(android.os.Process.myPid());
                } catch (Throwable ignored) {
                }
            }
            // Background thread: swallow instead of killing the process.
        });
        installAnrWatchdog();
    }

    private static void log(Thread thread, Throwable throwable) {
        try {
            String name = thread == null ? "unknown" : thread.getName();
            Log.e(TAG, "uncaught exception on thread=" + name, throwable);
            SpiderDebug.log("crash-guard", "caught uncaught exception thread=%s type=%s message=%s", name, throwable.getClass().getName(), String.valueOf(throwable.getMessage()));
            SpiderDebug.log("crash-guard", throwable);
        } catch (Throwable ignored) {
        }
        String crashText = "";
        try {
            StringWriter sw = new StringWriter();
            throwable.printStackTrace(new PrintWriter(sw));
            String name = thread == null ? "unknown" : thread.getName();
            crashText = "\n==== " + new Date() + " crash thread=" + name + " ====\n" + sw;
            writeLog("crash.log", crashText);
        } catch (Throwable ignored) {
        }
    }

    private static void installAnrWatchdog() {
        try {
            Looper.getMainLooper().setMessageLogging(line -> {
                if (line == null) return;
                long now = SystemClock.uptimeMillis();
                synchronized (LOOP_LOCK) {
                    if (line.startsWith(">>>>>")) {
                        if (mainMessageStartAt == 0) {
                            mainMessageStartAt = now;
                            mainMessageDesc = line;
                        }
                    } else if (line.startsWith("<<<<<")) {
                        mainMessageStartAt = 0;
                        mainMessageDesc = null;
                    }
                }
            });
        } catch (Throwable ignored) {
            return;
        }
        Thread watchdog = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
                long start;
                String desc;
                synchronized (LOOP_LOCK) {
                    start = mainMessageStartAt;
                    desc = mainMessageDesc;
                }
                long now = SystemClock.uptimeMillis();
                if (start <= 0 || now - start < 4000) continue;
                synchronized (LOOP_LOCK) {
                    if (now - lastAnrDumpAt < 10000) continue;
                    lastAnrDumpAt = now;
                }
                try {
                    Thread main = Looper.getMainLooper().getThread();
                    StringBuilder sb = new StringBuilder();
                    sb.append("\n==== ").append(new Date()).append(" main thread busy ")
                            .append(now - start).append("ms ====\n");
                    sb.append(desc == null ? "" : desc).append('\n');
                    for (StackTraceElement element : main.getStackTrace()) {
                        sb.append("\tat ").append(element).append('\n');
                    }
                    writeLog("crash.log", sb.toString());
                } catch (Throwable ignored) {
                }
            }
        }, "anr-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private static void writeLog(String name, String text) {
        try {
            Context ctx = appContext;
            if (ctx == null) return;
            File base = ctx.getExternalFilesDir(null);
            if (base == null) base = ctx.getFilesDir();
            if (base == null) return;
            File dir = new File(base, "logs");
            if (!dir.exists() && !dir.mkdirs()) return;
            File file = new File(dir, name);
            if (file.length() > 256 * 1024) {
                File old = new File(dir, name + ".old");
                if (old.exists()) old.delete();
                file.renameTo(old);
            }
            try (FileWriter writer = new FileWriter(file, true)) {
                writer.append(text);
            }
        } catch (Throwable ignored) {
        }
    }
}