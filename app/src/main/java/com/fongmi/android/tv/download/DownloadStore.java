package com.fongmi.android.tv.download;

import com.fongmi.android.tv.App;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DownloadStore {

    private final File file;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public DownloadStore(File baseDir) {
        File dir = new File(baseDir, "downloads");
        if (!dir.exists()) dir.mkdirs();
        this.file = new File(dir, "tasks.json");
    }

    public List<DownloadTask> load() {
        try {
            if (!file.exists()) return new ArrayList<>();
            String json = new String(readAll(file), StandardCharsets.UTF_8);
            if (json.trim().isEmpty()) return new ArrayList<>();
            DownloadTask[] data = App.gson().fromJson(json, DownloadTask[].class);
            List<DownloadTask> list = new ArrayList<>();
            if (data != null) {
                for (DownloadTask task : data) {
                    if (task != null && task.id != null) list.add(task);
                }
            }
            return list;
        } catch (Throwable e) {
            return new ArrayList<>();
        }
    }

    public void saveAsync(String json) {
        executor.execute(() -> write(json));
    }

    private synchronized void write(String json) {
        FileOutputStream out = null;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(file.getAbsolutePath() + ".tmp");
            out = new FileOutputStream(tmp, false);
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.close();
            out = null;
            if (file.exists()) file.delete();
            if (!tmp.renameTo(file)) {
                out = new FileOutputStream(file, false);
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.close();
                out = null;
                tmp.delete();
            }
        } catch (Throwable ignored) {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignoredClose) {
                }
            }
        }
    }

    private byte[] readAll(File target) throws Exception {
        InputStream in = null;
        try {
            in = new FileInputStream(target);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toByteArray();
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}