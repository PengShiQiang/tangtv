package com.fongmi.android.tv.utils;

/**
 * Thread-scoped switch for plugin identity compatibility.
 *
 * <p>Only remote spider execution runs with the official package-name/signature view.
 * Application startup, UI, file sharing and AndroidX components keep the real app identity
 * so they cannot be disturbed by the compatibility wrapper.
 */
public final class CompatScope {

    private static final InheritableThreadLocal<Boolean> ACTIVE = new InheritableThreadLocal<>();

    private CompatScope() {
    }

    public static boolean isActive() {
        return Boolean.TRUE.equals(ACTIVE.get());
    }

    public interface Body<T> {
        T call() throws Exception;
    }

    public static <T> T call(Body<T> body) throws Exception {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(Boolean.TRUE);
        try {
            return body.call();
        } finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }
}