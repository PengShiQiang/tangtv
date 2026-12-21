package com.fongmi.android.tv.download;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class DownloadGroup {

    public String key;
    public String title;
    public String poster;
    public boolean local;
    public long updatedAt;
    public final List<DownloadTask> tasks = new ArrayList<>();
    public final List<DownloadTask> allTasks = new ArrayList<>();

    public int doneCount() {
        int count = 0;
        for (DownloadTask task : tasks) if (task.isDone()) count++;
        return count;
    }

    public int activeCount() {
        int count = 0;
        for (DownloadTask task : tasks) if (task.isActive()) count++;
        return count;
    }

    public boolean hasActive() {
        return activeCount() > 0;
    }

    public int progressPercent() {
        if (tasks.isEmpty()) return 0;
        int sum = 0;
        for (DownloadTask task : tasks) sum += task.isDone() ? 100 : task.progressPercent();
        return sum / tasks.size();
    }

    public boolean hasKnownProgress() {
        for (DownloadTask task : tasks) {
            if (task.isActive() && !task.hasKnownProgress()) return false;
        }
        return true;
    }

    public long speed() {
        long speed = 0;
        for (DownloadTask task : tasks) if (task.isActive()) speed += Math.max(0, task.speed);
        return speed;
    }

    public long downloadedBytes() {
        long bytes = 0;
        for (DownloadTask task : tasks) bytes += Math.max(0, task.downloadedBytes);
        return bytes;
    }

    public long totalBytes() {
        long bytes = 0;
        for (DownloadTask task : tasks) if (task.totalBytes > 0) bytes += task.totalBytes;
        return bytes;
    }

    public static String keyOf(DownloadTask task) {
        if (task == null) return "";
        String title = DownloadTask.safe(task.title).replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return (task.local ? "local|" : "online|") + title;
    }

    private static String episodeKey(DownloadTask task) {
        if (task == null) return "";
        if (task.local) {
            String path = DownloadTask.safe(task.filePath);
            return path.isEmpty() ? "id:" + DownloadTask.safe(task.id) : "path:" + path;
        }
        String episode = DownloadTask.safe(task.episodeName).replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return episode.isEmpty() ? "id:" + DownloadTask.safe(task.id) : "ep:" + episode;
    }

    private static int score(DownloadTask task) {
        if (task == null) return Integer.MIN_VALUE;
        int progress = task.isDone() ? 100 : task.progressPercent();
        if (task.isDone()) return 10000 + progress;
        if (task.isError()) return progress;
        int state = task.isRunning() ? 50 : task.isQueued() ? 20 : task.isPaused() ? 10 : 0;
        return 1000 + progress + state;
    }

    public static List<DownloadGroup> from(List<DownloadTask> tasks) {
        Map<String, DownloadGroup> map = new LinkedHashMap<>();
        if (tasks != null) {
            for (DownloadTask task : tasks) {
                String key = keyOf(task);
                DownloadGroup group = map.get(key);
                if (group == null) {
                    group = new DownloadGroup();
                    group.key = key;
                    group.title = DownloadTask.safe(task.title);
                    group.poster = DownloadTask.safe(task.poster);
                    group.local = task.local;
                    group.updatedAt = task.updatedAt;
                    map.put(key, group);
                }
                if (DownloadTask.safe(group.poster).isEmpty() && !DownloadTask.safe(task.poster).isEmpty()) {
                    group.poster = task.poster;
                }
                group.updatedAt = Math.max(group.updatedAt, task.updatedAt);
                group.allTasks.add(task);
                mergeTask(group, task);
            }
        }
        List<DownloadGroup> groups = new ArrayList<>(map.values());
        Collections.sort(groups, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        for (DownloadGroup group : groups) {
            Collections.sort(group.tasks, (a, b) -> Long.compare(a.createdAt, b.createdAt));
            Collections.sort(group.allTasks, (a, b) -> Long.compare(a.createdAt, b.createdAt));
        }
        return groups;
    }

    private static void mergeTask(DownloadGroup group, DownloadTask task) {
        String episode = episodeKey(task);
        for (int i = 0; i < group.tasks.size(); i++) {
            DownloadTask existing = group.tasks.get(i);
            if (!episode.equals(episodeKey(existing))) continue;
            if (score(task) > score(existing)) group.tasks.set(i, task);
            return;
        }
        group.tasks.add(task);
    }
}