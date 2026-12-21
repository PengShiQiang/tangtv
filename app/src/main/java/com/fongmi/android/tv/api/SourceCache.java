package com.fongmi.android.tv.api;

import android.text.TextUtils;

import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;

import java.io.File;
import java.nio.charset.StandardCharsets;

/**
 * 点播/直播源配置与直播频道内容的本地缓存。
 *
 * <p>启动时先读本地缓存立刻渲染，再由后台任务静默拉取最新内容刷新缓存；
 * 刷新内容与缓存一致时不再重复解析和刷新界面。
 */
public final class SourceCache {

    private static final String DIR = "source_cache";

    private SourceCache() {
    }

    private static File file(String key) {
        return Path.files(DIR + File.separator + Util.md5(key) + ".cache");
    }

    public static String read(String key) {
        if (TextUtils.isEmpty(key)) return "";
        try {
            File file = file(key);
            return Path.exists(file) ? Path.read(file) : "";
        } catch (Throwable e) {
            return "";
        }
    }

    public static void write(String key, String data) {
        if (TextUtils.isEmpty(key) || TextUtils.isEmpty(data)) return;
        try {
            Path.write(file(key), data.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    public static void delete(String key) {
        if (TextUtils.isEmpty(key)) return;
        try {
            File file = file(key);
            if (file.exists()) file.delete();
        } catch (Throwable ignored) {
        }
    }
}