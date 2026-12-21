package com.fongmi.android.tv.utils;

import android.content.Context;

/** Diagnostics uploader disabled for release builds. */
public final class CrashReportUploader {

    private CrashReportUploader() {
    }

    public static void onStart(Context context) {
    }

    public static void onCrash(Context context, String crashText) {
    }
}