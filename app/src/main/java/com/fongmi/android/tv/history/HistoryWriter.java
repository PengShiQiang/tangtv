package com.fongmi.android.tv.history;

import android.util.Log;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.download.DownloadManager;

/**
 * 观看记录写入的统一入口。
 * <p>
 * 1. 任何异常都不向调用方抛出，避免打断播放或下载模块的流程；
 * 2. {@link History#save()} 因删除墓碑（tombstone）或异常没有真正落库时，直接补写一条记录，
 *    保证“看过就一定有历史”。
 */
public final class HistoryWriter {

    private static final String TAG = "HistoryWriter";

    private HistoryWriter() {
    }

    /** 写入一条历史并在返回前确认已经落库。 */
    public static boolean save(History history) {
        if (history == null) return false;
        String key = history.getKey();
        int cid = history.getCid();
        Throwable error = null;
        try {
            history.save();
            if (exists(cid, key)) return true;
        } catch (Throwable e) {
            error = e;
            Log.w(TAG, "history.save failed key=" + key, e);
        }
        try {
            AppDatabase.get().getHistoryDao().insertOrUpdate(history);
            if (exists(cid, key)) {
                log(error == null
                        ? "历史记录 save() 未落库，已直接补写：" + history.getVodName()
                        : "历史记录 save() 异常，已直接补写：" + history.getVodName() + " (" + error + ")");
                return true;
            }
        } catch (Throwable e) {
            Log.w(TAG, "history direct insert failed key=" + key, e);
            log("历史记录写入失败：" + history.getVodName() + " (" + e + ")");
        }
        return false;
    }

    private static boolean exists(int cid, String key) {
        try {
            return AppDatabase.get().getHistoryDao().find(cid, key) != null;
        } catch (Throwable e) {
            Log.w(TAG, "history verify failed key=" + key, e);
            return false;
        }
    }

    private static void log(String message) {
        try {
            DownloadManager.get().log(message);
        } catch (Throwable ignored) {
        }
    }
}