package com.fongmi.android.tv.download;

import java.util.LinkedHashMap;
import java.util.Map;

public class DownloadTask {

    public static final int STATUS_QUEUED = 0;
    public static final int STATUS_RUNNING = 1;
    public static final int STATUS_PAUSED = 2;
    public static final int STATUS_DONE = 3;
    public static final int STATUS_ERROR = 4;

    public String id;
    public String sourceKey;
    public String sourceFlag;
    public String sourceEpisodeUrl;
    public String title;
    public String episodeName;
    public String poster;
    public boolean local;
    public String resolvedUrl;
    public Map<String, String> headers = new LinkedHashMap<>();
    public String filePath;
    public String fileName;
    public long totalBytes;
    public long downloadedBytes;
    public transient long speed;
    public int threadCount = 8;
    public boolean hls;
    public boolean rangeSupported;
    public int totalSegments;
    public int doneSegments;
    public int status = STATUS_QUEUED;
    public String error;
    public long createdAt;
    public long updatedAt;

    public boolean isRunning() {
        return status == STATUS_RUNNING;
    }

    public boolean isQueued() {
        return status == STATUS_QUEUED;
    }

    public boolean isPaused() {
        return status == STATUS_PAUSED;
    }

    public boolean isDone() {
        return status == STATUS_DONE;
    }

    public boolean isError() {
        return status == STATUS_ERROR;
    }

    public boolean isActive() {
        return status == STATUS_QUEUED || status == STATUS_RUNNING;
    }

    public int progressPercent() {
        if (status == STATUS_DONE) return 100;
        if (hls) {
            if (totalSegments <= 0) return 0;
            int value = (int) (doneSegments * 100L / totalSegments);
            return Math.max(0, Math.min(status == STATUS_DONE ? 100 : 99, value));
        }
        if (totalBytes <= 0) return 0;
        int value = (int) (downloadedBytes * 100L / totalBytes);
        return Math.max(0, Math.min(status == STATUS_DONE ? 100 : 99, value));
    }

    public boolean hasKnownProgress() {
        if (isDone()) return true;
        if (hls) return totalSegments > 0;
        return totalBytes > 0;
    }

    public String displayTitle() {
        String name = safe(title);
        String episode = safe(episodeName);
        if (name.isEmpty()) return episode.isEmpty() ? safe(fileName) : episode;
        if (episode.isEmpty() || episode.equals(name)) return name;
        return name + " · " + episode;
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) bytes = 0;
        if (bytes < 1024) return bytes + "B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(java.util.Locale.getDefault(), "%.1fKB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(java.util.Locale.getDefault(), "%.1fMB", mb);
        return String.format(java.util.Locale.getDefault(), "%.2fGB", mb / 1024.0);
    }

    public static String safe(String value) {
        return value == null ? "" : value.trim();
    }
}